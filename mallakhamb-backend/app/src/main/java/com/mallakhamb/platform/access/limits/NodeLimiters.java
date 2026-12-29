package com.mallakhamb.platform.access.limits;

import com.mallakhamb.platform.json.JsStrings;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * The limiters Node creates (middleware/security.middleware.js), one instance each, named as route-security.json's
 * chains name them: createApp's {@code auth} (per IP), {@code user} (per signed-in user) and {@code judgeLogin} (per
 * judge username), on when RATE_LIMIT_ENABLED; the account-guess limiters ({@code account.failedLogin},
 * {@code account.resetRequest}, {@code account.resetGuess}), on when ACCOUNT_RATE_LIMIT_ENABLED; and the per-user
 * limiters the coach, walk-in and auth routes make for themselves ({@code user@coach.routes},
 * {@code user@walk-in.routes}, {@code user@auth.routes}), always on. Limits per NODE_ENV are Node's {@code RATE_LIMIT_CONFIG}.
 */
public final class NodeLimiters {

    private static final long MIN = 60_000L;

    /** {@code RATE_LIMIT_CONFIG[nodeEnv]} (development for anything else): window and max for auth and user. */
    record Limits(long windowMs, int auth, int user) {
        static Limits of(String nodeEnv) {
            return switch (nodeEnv) {
                case "production" -> new Limits(15 * MIN, 10, 200);
                case "staging" -> new Limits(15 * MIN, 30, 500);
                case "test" -> new Limits(MIN, 10_000, 10_000);
                default -> new Limits(MIN, 200, 2000);
            };
        }
    }

    private final Map<String, NodeRateLimiter> limiters = new LinkedHashMap<>();
    private final boolean rateLimitEnabled;
    private final boolean accountLimitEnabled;

    public NodeLimiters(String nodeEnv, boolean rateLimitEnabled, boolean accountLimitEnabled, Clock clock) {
        this.rateLimitEnabled = rateLimitEnabled;
        this.accountLimitEnabled = accountLimitEnabled;
        Limits l = Limits.of(nodeEnv);
        add(new NodeRateLimiter(
                "auth",
                l.windowMs(),
                l.auth(),
                r -> NodeIp.key(r.ip()),
                false,
                "Too many authentication attempts, please try again later",
                "AUTH_RATE_LIMIT_EXCEEDED",
                clock));
        for (String name : new String[] {"user", "user@coach.routes", "user@walk-in.routes", "user@auth.routes"}) {
            add(new NodeRateLimiter(
                    name,
                    l.windowMs(),
                    l.user(),
                    NodeRateLimiter.Request::userId,
                    false,
                    "Too many requests from this account, please try again later",
                    "USER_RATE_LIMIT_EXCEEDED",
                    clock));
        }
        add(new NodeRateLimiter(
                "judgeLogin",
                l.windowMs(),
                l.auth(),
                NodeLimiters::judgeKey,
                false,
                "Too many login attempts for this account, please try again later",
                "AUTH_RATE_LIMIT_EXCEEDED",
                clock));
        add(account(
                "failedLogin",
                "login",
                15 * MIN,
                10,
                true,
                "Too many failed sign-in attempts for this account. Please wait 15 minutes and try again.",
                clock));
        add(account(
                "resetRequest",
                "reset-request",
                60 * MIN,
                5,
                false,
                "Too many reset codes requested for this account. Please wait an hour and try again.",
                clock));
        add(account(
                "resetGuess",
                "reset-guess",
                15 * MIN,
                10,
                true,
                "Too many wrong codes for this account. Please wait 15 minutes and request a new code.",
                clock));
    }

    private void add(NodeRateLimiter limiter) {
        limiters.put(limiter.name(), limiter);
    }

    private static NodeRateLimiter account(
            String prop, String name, long windowMs, int max, boolean failedOnly, String message, Clock clock) {
        return new NodeRateLimiter(
                "account." + prop,
                windowMs,
                max,
                r -> {
                    String id = accountIdentifier(r.body());
                    return id.isEmpty() ? null : name + ":" + r.routePath() + ":" + id;
                },
                failedOnly,
                message,
                "AUTH_RATE_LIMIT_EXCEEDED",
                clock);
    }

    /** The limiter a chain step names, or null when it is switched off. */
    public @Nullable NodeRateLimiter get(String name) {
        NodeRateLimiter limiter = limiters.get(name);
        if (limiter == null) {
            throw new IllegalStateException("unknown limiter " + name);
        }
        if (name.contains("@")) {
            return limiter; // made by a route file itself: not behind any switch
        }
        if (name.startsWith("account.")) {
            return accountLimitEnabled ? limiter : null;
        }
        return rateLimitEnabled ? limiter : null;
    }

    public boolean knows(String name) {
        return limiters.containsKey(name);
    }

    /** {@code judgeLoginIdentifier}: body.email || body.username, trimmed and lower-cased; else the IP. */
    static String judgeKey(NodeRateLimiter.Request r) {
        Object body = r.body();
        Object raw = null;
        if (body instanceof Map<?, ?> m) {
            raw = truthy(m.get("email")) ? m.get("email") : m.get("username");
        }
        String id = raw instanceof String s ? JsStrings.trim(s).toLowerCase(Locale.ROOT) : "";
        return id.isEmpty() ? "judge-ip:" + NodeIp.key(r.ip()) : "judge:" + id;
    }

    /** {@code accountIdentifier}: identifier ?? email ?? loginId ?? username, trimmed, lower-cased, 254 at most. */
    static String accountIdentifier(@Nullable Object body) {
        if (!(body instanceof Map<?, ?> m)) {
            return "";
        }
        Object raw = null;
        for (String k : new String[] {"identifier", "email", "loginId", "username"}) {
            if (m.get(k) != null) {
                raw = m.get(k);
                break;
            }
        }
        if (!(raw instanceof String s)) {
            return "";
        }
        String id = JsStrings.trim(s).toLowerCase(Locale.ROOT);
        return id.length() > 254 ? id.substring(0, 254) : id;
    }

    private static boolean truthy(@Nullable Object v) {
        return com.mallakhamb.platform.json.JsValues.truthy(v);
    }
}
