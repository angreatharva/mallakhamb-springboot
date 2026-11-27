package com.mallakhamb.platform.time;

import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The one {@link Clock}: code takes it by injection and never calls {@code Instant.now()} or
 * {@code System.currentTimeMillis()} itself, so the twin-run can run Java on Node's fake clock.
 */
@Configuration(proxyBeanMethods = false)
public class ClockConfig {

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }
}
