package com.mallakhamb.platform.metrics;

import com.mallakhamb.platform.config.AppProperties;
import com.mongodb.event.CommandFailedEvent;
import com.mongodb.event.CommandListener;
import com.mongodb.event.CommandStartedEvent;
import com.mongodb.event.CommandSucceededEvent;
import com.mongodb.event.ConnectionCheckOutFailedEvent;
import com.mongodb.event.ConnectionCheckOutStartedEvent;
import com.mongodb.event.ConnectionCheckedInEvent;
import com.mongodb.event.ConnectionCheckedOutEvent;
import com.mongodb.event.ConnectionClosedEvent;
import com.mongodb.event.ConnectionCreatedEvent;
import com.mongodb.event.ConnectionPoolListener;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import org.bson.BsonValue;
import org.springframework.boot.mongodb.autoconfigure.MongoClientSettingsBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * registry.js {@code mongo.attach}: the driver's pool events always, its command events only with
 * {@code DB_MONITOR_COMMANDS=true} (connection.js).
 */
@Configuration(proxyBeanMethods = false)
class MongoMetrics {

    /** Handshake, auth and session housekeeping: not application work. */
    private static final Set<String> IGNORED = Set.of(
            "hello",
            "ismaster",
            "isMaster",
            "ping",
            "saslStart",
            "saslContinue",
            "endSessions",
            "buildInfo",
            "getnonce",
            "authenticate");

    @Bean
    MongoClientSettingsBuilderCustomizer mongoMetricsListeners(Metrics metrics, AppProperties properties) {
        return builder -> {
            builder.applyToConnectionPoolSettings(pool -> pool.addConnectionPoolListener(pool(metrics)));
            if (properties.database().monitorCommands()) {
                builder.addCommandListener(commands(metrics));
            }
        };
    }

    static ConnectionPoolListener pool(Metrics metrics) {
        return new ConnectionPoolListener() {
            @Override
            public void connectionCreated(ConnectionCreatedEvent event) {
                metrics.poolConnection(1);
            }

            @Override
            public void connectionClosed(ConnectionClosedEvent event) {
                metrics.poolConnection(-1);
            }

            @Override
            public void connectionCheckOutStarted(ConnectionCheckOutStartedEvent event) {
                metrics.poolWaiting(1);
            }

            @Override
            public void connectionCheckedOut(ConnectionCheckedOutEvent event) {
                metrics.poolWaiting(-1);
                metrics.poolCheckedOut(1);
            }

            @Override
            public void connectionCheckOutFailed(ConnectionCheckOutFailedEvent event) {
                metrics.poolWaiting(-1);
                // the Node driver's reason strings
                metrics.poolCheckoutFailed(
                        switch (event.getReason()) {
                            case TIMEOUT -> "timeout";
                            case POOL_CLOSED -> "poolClosed";
                            case CONNECTION_ERROR -> "connectionError";
                            default -> "other";
                        });
            }

            @Override
            public void connectionCheckedIn(ConnectionCheckedInEvent event) {
                metrics.poolCheckedOut(-1);
            }
        };
    }

    static CommandListener commands(Metrics metrics) {
        // requestId -> collection: the finish events do not repeat the command
        Map<Integer, String> inFlight = new ConcurrentHashMap<>();
        return new CommandListener() {
            @Override
            public void commandStarted(CommandStartedEvent event) {
                String name = event.getCommandName();
                if (IGNORED.contains(name)) {
                    return;
                }
                BsonValue value = event.getCommand().get("getMore".equals(name) ? "collection" : name);
                if (value != null
                        && value.isString()
                        && !value.asString().getValue().isEmpty()) {
                    inFlight.put(event.getRequestId(), value.asString().getValue());
                }
            }

            @Override
            public void commandSucceeded(CommandSucceededEvent event) {
                finish(event.getCommandName(), event.getRequestId(), true, event.getElapsedTime(TimeUnit.NANOSECONDS));
            }

            @Override
            public void commandFailed(CommandFailedEvent event) {
                finish(event.getCommandName(), event.getRequestId(), false, event.getElapsedTime(TimeUnit.NANOSECONDS));
            }

            private void finish(String name, int requestId, boolean ok, long nanos) {
                if (IGNORED.contains(name)) {
                    return;
                }
                String collection = inFlight.remove(requestId);
                metrics.mongoCommand(name, collection == null ? "none" : collection, ok, nanos / 1e9);
            }
        };
    }
}
