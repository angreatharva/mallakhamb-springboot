package com.mallakhamb.platform.security.auth;

import com.mallakhamb.platform.config.AppProperties;
import java.time.Clock;
import java.util.List;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Fallback;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** Node's token service, logout list and {@code authenticate}, and the route guards that use them. */
@Configuration(proxyBeanMethods = false)
public class AuthConfig {

    @Bean
    TokenService tokenService(AppProperties properties, Clock clock) {
        return new TokenService(properties.jwt().secret(), properties.jwt().expiresIn(), clock);
    }

    @Bean
    SessionRevocations sessionRevocations(
            MongoTemplate mongo, com.mallakhamb.platform.mongo.MongooseCompat compat, Clock clock) {
        return new SessionRevocations(SessionRevocations.mongo(mongo.getDb(), compat), clock);
    }

    /** Used only while no other UserDirectory exists (the identity module's replaces it). */
    @Bean
    @Fallback
    UserDirectory mongoUserDirectory(MongoTemplate mongo) {
        return new MongoUserDirectory(mongo.getDb());
    }

    @Bean
    Authenticator authenticator(
            TokenService tokens,
            SessionRevocations revocations,
            UserDirectory users,
            List<SessionExtension> extensions,
            Clock clock,
            AppProperties properties) {
        return new Authenticator(
                tokens,
                revocations,
                users,
                extensions,
                clock,
                properties.server().nodeEnv());
    }

    @Bean
    com.mallakhamb.platform.access.RouteChains routeChains() {
        return com.mallakhamb.platform.access.RouteChains.load();
    }

    /** Used only while no module provides the competitions (the competition module may). */
    @Bean
    @Fallback
    com.mallakhamb.platform.access.CompetitionLock.Competitions mongoCompetitions(MongoTemplate mongo) {
        return new com.mallakhamb.platform.access.MongoCompetitions(mongo.getDb());
    }

    /** Node's limiters, each with its own store, switched as Node switches them (K59). */
    @Bean
    com.mallakhamb.platform.access.RateLimits nodeRateLimits(
            TokenService tokens, Clock clock, AppProperties properties) {
        return new com.mallakhamb.platform.access.limits.ServletRateLimits(
                new com.mallakhamb.platform.access.limits.NodeLimiters(
                        properties.server().nodeEnv(),
                        properties.security().rateLimitEnabled(),
                        properties.security().accountRateLimitEnabled(),
                        clock),
                tokens);
    }

    @Bean
    WebMvcConfigurer accessInterceptor(
            Authenticator authenticator,
            com.mallakhamb.platform.access.RouteChains chains,
            com.mallakhamb.platform.access.CompetitionLock.Competitions competitions,
            com.mallakhamb.platform.access.RateLimits limits,
            Clock clock,
            AppProperties properties) {
        java.util.function.Predicate<String> features = feature -> switch (feature) {
            case "coachPaperForm" -> properties.features().coachPaperForm();
            default -> throw new IllegalStateException("unknown feature gate " + feature);
        };
        // every gate Node's routes use must be known here, so a new one fails at start, not on a request
        java.util.Set<String> known = java.util.Set.of("coachPaperForm");
        chains.all()
                .forEach(r -> r.steps().stream()
                        .filter(s -> s.step().equals("featureGate"))
                        .filter(s -> !known.contains(String.valueOf(s.option("feature"))))
                        .findAny()
                        .ifPresent(s -> {
                            throw new IllegalStateException(
                                    r.operationId() + ": unknown feature gate " + s.option("feature"));
                        }));
        chains.all()
                .forEach(r -> r.steps().stream()
                        .filter(s -> s.step().equals("limiter"))
                        .filter(s -> !limits.knows(String.valueOf(s.option("limiter"))))
                        .findAny()
                        .ifPresent(s -> {
                            throw new IllegalStateException(
                                    r.operationId() + ": unknown limiter " + s.option("limiter"));
                        }));
        var interceptor = new com.mallakhamb.platform.access.AccessInterceptor(
                authenticator,
                chains,
                new com.mallakhamb.platform.access.CompetitionLock(competitions, clock),
                limits,
                features);
        return new WebMvcConfigurer() {
            @Override
            public void addInterceptors(InterceptorRegistry registry) {
                registry.addInterceptor(interceptor);
            }
        };
    }
}
