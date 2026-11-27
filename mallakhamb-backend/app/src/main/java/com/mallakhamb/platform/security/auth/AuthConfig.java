package com.mallakhamb.platform.security.auth;

import com.mallakhamb.platform.access.AccessInterceptor;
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
    SessionRevocations sessionRevocations(MongoTemplate mongo, Clock clock) {
        return new SessionRevocations(
                SessionRevocations.mongo(mongo.getDb().getCollection("sessionrevocations")), clock);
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
    WebMvcConfigurer accessInterceptor(Authenticator authenticator) {
        return new WebMvcConfigurer() {
            @Override
            public void addInterceptors(InterceptorRegistry registry) {
                registry.addInterceptor(new AccessInterceptor(authenticator));
            }
        };
    }
}
