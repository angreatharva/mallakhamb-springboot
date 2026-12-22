package com.mallakhamb.platform.time;

import com.mallakhamb.platform.random.RandomInts;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/**
 * The one {@link Clock}: code takes it by injection and never calls {@code Instant.now()} or
 * {@code System.currentTimeMillis()} itself, so the twin-run can run Java on Node's fake clock.
 *
 * <p>Twin-run only: {@code TWINRUN_CLOCK_START} (an ISO instant) starts the clock there and lets it run with real
 * time, as tools/node/twinrun/clock-preload.js does for Node; with {@code TWINRUN_CLOCK_FROZEN=true} it never moves.
 * It is refused unless {@code MONGODB_URI} is a {@code twin_test_*} database on 127.0.0.1, so a real deployment can
 * never run on a fake clock.
 */
@Configuration(proxyBeanMethods = false)
public class ClockConfig {

    static final Pattern TWIN_DB =
            Pattern.compile("^mongodb://127\\.0\\.0\\.1(:\\d+)?/twin_test_[A-Za-z0-9_]+(\\?.*)?$");

    @Bean
    Clock clock(Environment env) {
        return clockFor(
                env.getProperty("TWINRUN_CLOCK_START"),
                env.getProperty("TWINRUN_CLOCK_FROZEN"),
                env.getProperty("MONGODB_URI"),
                Clock.systemUTC());
    }

    /** {@code TWINRUN_SEED}: the twin-run's seeded random draws (RandomInts), under the same database guard. */
    @Bean
    TwinrunRandom twinrunRandom(Environment env) {
        String seed = env.getProperty("TWINRUN_SEED");
        if (seed == null || seed.isBlank()) {
            RandomInts.seed(null);
            return new TwinrunRandom(false);
        }
        String mongoUri = env.getProperty("MONGODB_URI");
        if (mongoUri == null || !TWIN_DB.matcher(mongoUri).matches()) {
            throw new IllegalStateException(
                    "TWINRUN_SEED is for the twin-run only: MONGODB_URI must be a twin_test_* database on 127.0.0.1");
        }
        RandomInts.seed((int) Long.parseLong(seed.trim()));
        return new TwinrunRandom(true);
    }

    /** Whether RandomInts draws the twin-run's seeded sequence. */
    record TwinrunRandom(boolean seeded) {}

    static Clock clockFor(@Nullable String start, @Nullable String frozen, @Nullable String mongoUri, Clock system) {
        if (start == null || start.isBlank()) {
            return system;
        }
        if (mongoUri == null || !TWIN_DB.matcher(mongoUri).matches()) {
            throw new IllegalStateException(
                    "TWINRUN_CLOCK_START is for the twin-run only: MONGODB_URI must be a twin_test_* database on 127.0.0.1");
        }
        Instant at = Instant.parse(start);
        if ("true".equals(frozen)) {
            return Clock.fixed(at, java.time.ZoneOffset.UTC);
        }
        return Clock.offset(system, Duration.between(system.instant(), at));
    }
}
