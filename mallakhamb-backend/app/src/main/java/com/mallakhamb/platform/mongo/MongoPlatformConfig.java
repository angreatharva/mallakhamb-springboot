package com.mallakhamb.platform.mongo;

import com.mallakhamb.platform.config.AppProperties;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.mongodb.autoconfigure.MongoClientSettingsBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.mongodb.core.MongoTemplate;

/**
 * The connection as Node's DatabaseConnection makes it (infrastructure/database/connection.js), and step 4 of Node's
 * startup (scripts/startup.js): report Node's migration log (step 3; Java runs none, ADR-008), create the model
 * collections (Mongoose {@code autoCreate}), reconcile indexes (step 4), and refuse to start if one could not be built.
 *
 * <p>Node does all of this before {@code server.listen} (startup.js {@code main}: "Not ready. Nothing was started.").
 * So it runs when the singletons are built, which is before the embedded web server starts (and, in an external
 * Tomcat, before the context is marked started), never as an {@code ApplicationRunner}, which runs after it serves.
 *
 * <p>{@code mallakhamb.mongo.reconcile-indexes} (default true, as {@code npm start}) is Node's {@code --no-indexes}:
 * tests and the Tomcat smoke, which have no database, turn it off.
 */
@Configuration(proxyBeanMethods = false)
public class MongoPlatformConfig {

    private static final Logger log = LoggerFactory.getLogger(MongoPlatformConfig.class);

    /** Pool and timeouts from Node's variables; heartbeat every 10 s, as Node sets it. */
    @Bean
    MongoClientSettingsBuilderCustomizer nodeConnectionSettings(AppProperties properties) {
        AppProperties.Database db = properties.database();
        return builder -> builder.applyToConnectionPoolSettings(pool ->
                        pool.minSize(db.poolSize().min()).maxSize(db.poolSize().max()))
                .applyToClusterSettings(
                        cluster -> cluster.serverSelectionTimeout(db.timeouts().connection(), TimeUnit.MILLISECONDS))
                .applyToSocketSettings(
                        socket -> socket.readTimeout(db.timeouts().socket(), TimeUnit.MILLISECONDS))
                .applyToServerSettings(server -> server.heartbeatFrequency(10_000, TimeUnit.MILLISECONDS));
    }

    /** Every write goes through it (mongodb-conventions). */
    @Bean
    MongooseCompat mongooseCompat(java.time.Clock clock) {
        return MongooseCompat.load(clock);
    }

    @Bean
    IndexCatalog indexCatalog() {
        return IndexCatalog.load();
    }

    @Bean
    SmartInitializingSingleton indexReconciliation(
            MongoTemplate mongo,
            IndexCatalog catalog,
            @Value("${mallakhamb.mongo.reconcile-indexes:true}") boolean enabled) {
        return () -> {
            if (!enabled) {
                return;
            }
            List<String> migrations = MigrationLog.report(MigrationLog.read(mongo.getDb(), MigrationLog.known()));
            log.atInfo().log("Migrations\n{}", String.join("\n", migrations));
            MongooseCollections.ensure(mongo.getDb(), catalog);
            List<IndexReconciler.Result> results = IndexReconciler.reconcileAll(mongo.getDb(), catalog, true);
            String report = String.join("\n", IndexReconciler.format(results, true));
            log.atInfo().log("Indexes\n{}", report);
            if (!IndexReconciler.ready(results)) {
                throw new IllegalStateException("Not ready: an index could not be built\n" + report);
            }
        };
    }
}
