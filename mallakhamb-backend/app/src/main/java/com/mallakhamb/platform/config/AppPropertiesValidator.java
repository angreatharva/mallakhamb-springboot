package com.mallakhamb.platform.config;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Node's {@code ConfigManager.validate()} (config/config-manager.js): the same checks, in the same order, with the
 * same messages, and the same refusal to start ({@code Configuration validation failed:} and one {@code   - } line per
 * problem).
 */
public final class AppPropertiesValidator {

    private AppPropertiesValidator() {}

    /** Returns {@code p} unchanged, or throws {@link InvalidConfigurationException} listing every problem. */
    public static AppProperties validate(AppProperties p) {
        List<String> errors = problems(p);
        if (!errors.isEmpty()) {
            throw new InvalidConfigurationException("Configuration validation failed:\n"
                    + errors.stream().map(e -> "  - " + e).collect(Collectors.joining("\n")));
        }
        return p;
    }

    static List<String> problems(AppProperties p) {
        List<String> errors = new ArrayList<>();
        boolean production = "production".equals(p.server().nodeEnv());
        if (p.database().uri().isEmpty()) {
            errors.add("MONGODB_URI is required");
        }
        String secret = p.jwt().secret();
        if (secret.isEmpty()) {
            errors.add("JWT_SECRET is required");
        }
        if (!secret.isEmpty() && secret.length() < 32) { // JS length: UTF-16 units, as String.length()
            errors.add("JWT_SECRET must be at least 32 characters long");
        }
        if (p.server().port() < 1 || p.server().port() > 65535) {
            errors.add("PORT must be between 1 and 65535");
        }
        if (p.database().poolSize().min() < 0) {
            errors.add("DB_POOL_MIN must be non-negative");
        }
        if (p.database().poolSize().max() < p.database().poolSize().min()) {
            errors.add("DB_POOL_MAX must be greater than or equal to DB_POOL_MIN");
        }
        if (p.database().timeouts().connection() < 1000) {
            errors.add("DB_CONNECT_TIMEOUT must be at least 1000ms");
        }
        if (p.database().timeouts().socket() < 1000) {
            errors.add("DB_SOCKET_TIMEOUT must be at least 1000ms");
        }
        if (p.security().bcryptRounds() < 10 || p.security().bcryptRounds() > 15) {
            errors.add("BCRYPT_ROUNDS should be between 10 and 15 for security and performance");
        }
        if (p.security().otpLength() < 4 || p.security().otpLength() > 8) {
            errors.add("OTP_LENGTH should be between 4 and 8");
        }
        if (p.security().otpExpiry() < 1) {
            errors.add("OTP_EXPIRY_MINUTES must be at least 1");
        }
        AppProperties.Email email = p.email();
        switch (email.provider()) {
            case "nodemailer" -> {
                if ((email.nodemailer().user().isEmpty()
                                || email.nodemailer().password().isEmpty())
                        && production) {
                    errors.add("EMAIL_USER and EMAIL_PASS are required when using nodemailer provider");
                }
            }
            case "resend" -> {
                if (email.resend().apiKey().isEmpty() && production) {
                    errors.add("RESEND_API_KEY is required when using resend provider");
                }
            }
            case "gmail-api" -> {
                AppProperties.Email.GmailApi g = email.gmailApi();
                boolean missing = g.clientId().isEmpty()
                        || g.clientSecret().isEmpty()
                        || g.refreshToken().isEmpty()
                        || g.user().isEmpty();
                if (missing && production) {
                    errors.add("GMAIL_CLIENT_ID, GMAIL_CLIENT_SECRET, GMAIL_REFRESH_TOKEN and EMAIL_USER are required"
                            + " when using gmail-api provider");
                }
            }
            default -> {
                // Node checks only these three providers here; "none" is handled below, anything else passes.
            }
        }
        if (email.capture() && !"none".equals(email.provider())) {
            errors.add("EMAIL_CAPTURE=true is only for EMAIL_PROVIDER=none (the lifecycle check); it would copy real"
                    + " mail into the database");
        }
        if ("none".equals(email.provider())) {
            String db = databaseName(p.database().uri());
            if (production && !db.endsWith("_e2e")) {
                errors.add("EMAIL_PROVIDER=none is only allowed on a throw-away database (name ending in \"_e2e\");"
                        + " this one is \"" + (db.isEmpty() ? "(none in MONGODB_URI)" : db) + "\"");
            }
        }
        if (p.payments().discount().enabled() && p.payments().discount().code().isEmpty()) {
            errors.add("DISCOUNT_CODE must be set when DISCOUNT_CODE_ENABLED is true");
        }
        if (production && p.server().corsOrigins().isEmpty()) {
            errors.add("CORS_ORIGINS must be configured in production");
        }
        return errors;
    }

    private static final Pattern DB_NAME = Pattern.compile("^mongodb(?:\\+srv)?://[^/]+/([^?]*)");

    /** Node's {@code ConfigManager.databaseName}: the path of the URI, {@code decodeURIComponent}-ed ("+" stays). */
    static String databaseName(String uri) {
        Matcher m = DB_NAME.matcher(uri);
        return m.find() ? URLDecoder.decode(m.group(1).replace("+", "%2B"), StandardCharsets.UTF_8) : "";
    }

    /** Node throws a plain {@code Error} here and the process exits; Spring refuses to start the context. */
    public static final class InvalidConfigurationException extends IllegalStateException {
        private static final long serialVersionUID = 1L;

        InvalidConfigurationException(String message) {
            super(message);
        }
    }
}
