package com.mallakhamb.platform.access.limits;

import java.time.Clock;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;

/**
 * One express-rate-limit 8.7.0 limiter with its own MemoryStore, as each {@code rateLimit()} call in Node has: a
 * fixed window per key from its first hit, {@code standardHeaders: true} (draft-6 RateLimit headers, Retry-After on a
 * refusal), a skip rule, and a hit the caller can give back (unless the window has turned) for a
 * limiter that skips successful or failed requests.
 */
public final class NodeRateLimiter {

    /** What a request looks like to the limiter. */
    public interface Request {
        String ip();

        @Nullable Object body();

        /** The user id for the per-user limiter (resolved and cached per request), or null. */
        @Nullable String userId();

        /** The route the limiter is mounted on (Node: {@code req.route.path}), for the account limiters' keys. */
        String routePath();
    }

    /** A counted request: its headers, whether it is refused, and how to give the hit back. */
    public record Hit(
            Map<String, String> headers,
            boolean refused,
            @Nullable Runnable giveBack) {}

    private static final class Client {
        long hits;
        long resetAt;
    }

    private final String name;
    private final long windowMs;
    private final int max;
    private final Function<Request, @Nullable String> key;
    private final boolean returnsHits;
    private final String message;
    private final String code;
    private final Clock clock;
    private final Map<String, Client> store = new ConcurrentHashMap<>();
    private long lastSweep;

    /**
     * @param key the bucket for a request, or null to skip it (Node's {@code skip}: no headers, not counted)
     * @param returnsHits a hit can be given back: by the caller, when the response is one the limiter does not count
     *     ({@code skipSuccessfulRequests} or {@code skipFailedRequests})
     */
    public NodeRateLimiter(
            String name,
            long windowMs,
            int max,
            Function<Request, @Nullable String> key,
            boolean returnsHits,
            String message,
            String code,
            Clock clock) {
        this.name = name;
        this.windowMs = windowMs;
        this.max = max;
        this.key = key;
        this.returnsHits = returnsHits;
        this.message = message;
        this.code = code;
        this.clock = clock;
    }

    public String name() {
        return name;
    }

    /** The limiter's 429 body (its handler: {@code res.status(429).json({ success: false, error: { message, code } })}). */
    public Map<String, Object> refusalBody() {
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("message", message);
        error.put("code", code);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("success", false);
        body.put("error", error);
        return body;
    }

    /** Counts the request; null when it is skipped. */
    public @Nullable Hit hit(Request request) {
        String k = key.apply(request);
        if (k == null) {
            return null;
        }
        long now = clock.millis();
        sweep(now);
        long hits;
        long resetAt;
        Client client = store.computeIfAbsent(k, x -> {
            Client c = new Client();
            c.resetAt = now + windowMs;
            return c;
        });
        synchronized (client) {
            if (client.resetAt <= now) {
                client.hits = 0;
                client.resetAt = now + windowMs;
            }
            client.hits++;
            hits = client.hits;
            resetAt = client.resetAt;
        }
        long resetSeconds = Math.max(0, (long) Math.ceil((resetAt - now) / 1000.0));
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("RateLimit-Policy", max + ";w=" + (long) Math.ceil(windowMs / 1000.0));
        headers.put("RateLimit-Limit", Integer.toString(max));
        headers.put("RateLimit-Remaining", Long.toString(Math.max(max - hits, 0)));
        headers.put("RateLimit-Reset", Long.toString(resetSeconds));
        boolean refused = hits > max;
        if (refused) {
            headers.put("Retry-After", Long.toString(resetSeconds));
        }
        Runnable giveBack = returnsHits ? () -> giveBack(client, resetAt) : null;
        return new Hit(headers, refused, giveBack);
    }

    /** {@code decrementKey}: not after the window has turned. */
    private void giveBack(Client client, long resetAt) {
        if (clock.millis() >= resetAt) {
            return;
        }
        synchronized (client) {
            if (client.hits > 0) {
                client.hits--;
            }
        }
    }

    /** Node's MemoryStore forgets idle clients after a window or two; this does it once a window. */
    private void sweep(long now) {
        if (now - lastSweep < windowMs) {
            return;
        }
        lastSweep = now;
        for (Iterator<Map.Entry<String, Client>> it = store.entrySet().iterator(); it.hasNext(); ) {
            Client c = it.next().getValue();
            synchronized (c) {
                if (c.resetAt <= now) {
                    it.remove();
                }
            }
        }
    }
}
