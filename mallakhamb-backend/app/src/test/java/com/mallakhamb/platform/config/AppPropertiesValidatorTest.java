package com.mallakhamb.platform.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/** Node's {@code ConfigManager.validate()}: messages copied from config/config-manager.js. */
class AppPropertiesValidatorTest {

    private static final String SECRET = "x".repeat(32);

    private static List<String> problems(String... kv) {
        Map<String, String> env = new HashMap<>(Map.of("MONGODB_URI", "mongodb://h/db", "JWT_SECRET", SECRET));
        for (int i = 0; i < kv.length; i += 2) {
            env.put(kv[i], kv[i + 1]);
        }
        return AppPropertiesValidator.problems(AppPropertiesReader.read(new NodeEnv(env)));
    }

    @Test
    void nodesDefaultsInDevelopmentPass() {
        assertThat(problems()).isEmpty();
    }

    @Test
    void eachRuleHasNodesMessage() {
        assertThat(problems("JWT_SECRET", "short")).containsExactly("JWT_SECRET must be at least 32 characters long");
        assertThat(problems("PORT", "70000")).containsExactly("PORT must be between 1 and 65535");
        assertThat(problems("DB_POOL_MIN", "-1")).containsExactly("DB_POOL_MIN must be non-negative");
        assertThat(problems("DB_POOL_MIN", "20", "DB_POOL_MAX", "5"))
                .containsExactly("DB_POOL_MAX must be greater than or equal to DB_POOL_MIN");
        assertThat(problems("DB_CONNECT_TIMEOUT", "999")).containsExactly("DB_CONNECT_TIMEOUT must be at least 1000ms");
        assertThat(problems("DB_SOCKET_TIMEOUT", "5")).containsExactly("DB_SOCKET_TIMEOUT must be at least 1000ms");
        assertThat(problems("BCRYPT_ROUNDS", "9"))
                .containsExactly("BCRYPT_ROUNDS should be between 10 and 15 for security and performance");
        assertThat(problems("OTP_LENGTH", "9")).containsExactly("OTP_LENGTH should be between 4 and 8");
        assertThat(problems("OTP_EXPIRY_MINUTES", "0")).containsExactly("OTP_EXPIRY_MINUTES must be at least 1");
        assertThat(problems("DISCOUNT_CODE_ENABLED", "true"))
                .containsExactly("DISCOUNT_CODE must be set when DISCOUNT_CODE_ENABLED is true");
        assertThat(problems("EMAIL_PROVIDER", "resend", "EMAIL_CAPTURE", "true"))
                .containsExactly(
                        "EMAIL_CAPTURE=true is only for EMAIL_PROVIDER=none (the lifecycle check); it would copy"
                                + " real mail into the database");
    }

    @Test
    void productionRules() {
        List<String> p = problems("NODE_ENV", "production", "EMAIL_PROVIDER", "resend");
        assertThat(p)
                .containsExactly(
                        "RESEND_API_KEY is required when using resend provider",
                        "CORS_ORIGINS must be configured in production");
        assertThat(problems("NODE_ENV", "production", "CORS_ORIGINS", "https://a", "EMAIL_PROVIDER", "none"))
                .containsExactly("EMAIL_PROVIDER=none is only allowed on a throw-away database (name ending in"
                        + " \"_e2e\"); this one is \"db\"");
        assertThat(problems(
                        "NODE_ENV", "production",
                        "CORS_ORIGINS", "https://a",
                        "EMAIL_PROVIDER", "none",
                        "MONGODB_URI", "mongodb+srv://u:p@h/twin%5Ftest_e2e?retryWrites=true"))
                .isEmpty();
    }

    @Test
    void theMessageListsEveryProblemAsNodeDoes() {
        Map<String, String> env = Map.of("MONGODB_URI", "mongodb://h/db", "JWT_SECRET", "short", "PORT", "0");
        assertThatThrownBy(() -> AppPropertiesValidator.validate(AppPropertiesReader.read(new NodeEnv(env))))
                .hasMessage("""
                        Configuration validation failed:
                          - JWT_SECRET must be at least 32 characters long
                          - PORT must be between 1 and 65535""");
    }

    @Test
    void aMissingRequiredVariableStopsTheReadWithNodesMessage() {
        assertThatThrownBy(() -> AppPropertiesReader.read(new NodeEnv(Map.of("MONGODB_URI", "mongodb://h/db"))))
                .hasMessage("Required environment variable JWT_SECRET is not set");
    }

    @Test
    void databaseNameDecodesLikeDecodeUriComponent() {
        assertThat(AppPropertiesValidator.databaseName("mongodb://h:1/a%20b+c?x=1"))
                .isEqualTo("a b+c");
        assertThat(AppPropertiesValidator.databaseName("mongodb://h")).isEmpty();
    }

    @SpringBootApplication
    static class Empty {}

    @Test
    void theContextRefusesToStartOnBadConfiguration() {
        SpringApplication app = new SpringApplication(Empty.class, AppPropertiesConfig.class);
        app.setWebApplicationType(WebApplicationType.NONE);
        assertThatThrownBy(() -> app.run("--JWT_SECRET=short", "--spring.main.banner-mode=off"))
                .rootCause()
                .hasMessageContaining("JWT_SECRET must be at least 32 characters long");
    }
}
