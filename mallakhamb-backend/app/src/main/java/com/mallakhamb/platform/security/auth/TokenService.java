package com.mallakhamb.platform.security.auth;

import java.time.Clock;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * Node's access tokens (services/auth/token.service.js): {@code generateToken}, {@code verifyToken} (jsonwebtoken's
 * errors become Node's three messages), and {@code rotateTokenIfNeeded} (a token 12 hours old is re-issued, unless the
 * sign-in itself is 30 days old). The same JWT_SECRET means tokens cross between Node and Java.
 */
public final class TokenService {

    /** {@code verifyToken}'s refusal: an AuthenticationError ({@code AUTHENTICATION_ERROR}) with Node's text. */
    public static final class InvalidToken extends Exception {
        private static final long serialVersionUID = 1L;

        InvalidToken(String message) {
            super(message, null, false, false);
        }
    }

    static final long ROTATION_THRESHOLD_MS = 12L * 60 * 60 * 1000;
    static final long MAX_SESSION_MS = 30L * 24 * 60 * 60 * 1000;

    private final JwtCodec codec;
    private final String expiresIn;
    private final Clock clock;

    public TokenService(String secret, String expiresIn, Clock clock) {
        this.codec = new JwtCodec(secret);
        this.expiresIn = expiresIn;
        this.clock = clock;
    }

    private long nowSeconds() {
        return Math.floorDiv(clock.millis(), 1000L);
    }

    /**
     * {@code generateToken(userId, userType, competitionId, { issuedAt, authTime })}: claims userId, userType,
     * competitionId (when given), iat (when given), auth_time; then jsonwebtoken sets iat (in place, or appended) and
     * appends exp from JWT_EXPIRES_IN.
     */
    public String generate(
            String userId,
            String userType,
            @Nullable String competitionId,
            @Nullable Long issuedAt,
            @Nullable Long authTime) {
        Map<String, Object> payload = JwtCodec.claims();
        payload.put("userId", userId);
        payload.put("userType", userType);
        if (competitionId != null && !competitionId.isEmpty()) {
            payload.put("competitionId", competitionId);
        }
        if (issuedAt != null && issuedAt != 0) {
            payload.put("iat", issuedAt);
        }
        payload.put("auth_time", authTime != null && authTime != 0 ? authTime : nowSeconds());
        long timestamp = issuedAt != null && issuedAt != 0 ? issuedAt : nowSeconds();
        payload.put("iat", timestamp);
        Double exp = timespan(expiresIn, timestamp);
        if (exp == null) {
            throw new IllegalStateException(
                    "\"expiresIn\" should be a number of seconds or string representing a timespan");
        }
        payload.put("exp", exp);
        return codec.sign(payload);
    }

    /** {@code verifyToken(token)}: the decoded payload, or Node's refusal. */
    public @Nullable Object verify(@Nullable Object token) throws InvalidToken {
        try {
            return codec.verify(token, nowSeconds());
        } catch (JwtCodec.Failure f) {
            throw new InvalidToken(
                    switch (f.kind()) {
                        case TOKEN_EXPIRED -> "Token has expired";
                        case JSON_WEB_TOKEN -> "Invalid token";
                        case NOT_BEFORE, OTHER -> "Token verification failed";
                    });
        }
    }

    /** {@code rotateTokenIfNeeded(decoded)}: a new token, or null. */
    public @Nullable String rotateIfNeeded(Map<?, ?> decoded) {
        if (!(decoded.get("iat") instanceof Number iat) || !truthy(iat)) {
            return null;
        }
        if (clock.millis() - iat.doubleValue() * 1000 < ROTATION_THRESHOLD_MS) {
            return null;
        }
        Number authTime = decoded.get("auth_time") instanceof Number t && truthy(t) ? t : iat;
        if (clock.millis() - authTime.doubleValue() * 1000 >= MAX_SESSION_MS) {
            return null;
        }
        Object competition = decoded.get("competitionId");
        return generate(
                String.valueOf(decoded.get("userId")),
                String.valueOf(decoded.get("userType")),
                competition instanceof String c && !c.isEmpty() ? c : null,
                null,
                (long) authTime.doubleValue());
    }

    private static boolean truthy(Number n) {
        return n.doubleValue() != 0 && !Double.isNaN(n.doubleValue());
    }

    // ---- ms 2.0.0, as jsonwebtoken's timespan uses it ---------------------------------------------------------------

    private static final Pattern MS = Pattern.compile(
            "^((?:\\d+)?\\.?\\d+) *(milliseconds?|msecs?|ms|seconds?|secs?|s|minutes?|mins?|m|hours?|hrs?|h|days?|d|years?|yrs?|y)?$",
            Pattern.CASE_INSENSITIVE);

    /** {@code timespan(expiresIn, timestamp)}: {@code Math.floor(timestamp + ms(expiresIn) / 1000)}, or null. */
    static @Nullable Double timespan(String expiresIn, long timestamp) {
        Double ms = ms(expiresIn);
        return ms == null ? null : Math.floor(timestamp + ms / 1000);
    }

    static @Nullable Double ms(String str) {
        if (str.isEmpty() || str.length() > 100) {
            return null;
        }
        Matcher m = MS.matcher(str);
        if (!m.matches()) {
            return null;
        }
        double n = Double.parseDouble(m.group(1));
        String type = m.group(2) == null ? "ms" : m.group(2).toLowerCase(Locale.ROOT);
        double s = 1000;
        double min = s * 60;
        double h = min * 60;
        double d = h * 24;
        return switch (type) {
            case "years", "year", "yrs", "yr", "y" -> n * d * 365.25;
            case "days", "day", "d" -> n * d;
            case "hours", "hour", "hrs", "hr", "h" -> n * h;
            case "minutes", "minute", "mins", "min", "m" -> n * min;
            case "seconds", "second", "secs", "sec", "s" -> n * s;
            default -> n; // milliseconds, msecs, ms
        };
    }
}
