package com.mallakhamb.platform.cache;

import com.mallakhamb.platform.config.AppProperties;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

/**
 * cache.service.js {@code CacheService}, the one in-process cache: a value per key with an expiry ({@code ttl} seconds,
 * else {@code cache.ttl}), the least recently read key evicted at {@code cache.maxSize}, and {@code deletePattern},
 * whose {@code *} is any run of characters (the rest is read as a regular expression, as Node builds it). Time is the
 * injected {@link Clock}, so a frozen twin-run clock never expires an entry, as Node's never does.
 *
 * <p>Ported as written rather than on Caffeine (MIGRATION-STATUS K86): what a read after a write shows depends on
 * these exact keys, expiries and pattern deletes. Values are shared, never copied: callers store what they will not
 * change.
 */
@Component
public class NodeCache {

    private final Clock clock;
    private final AppProperties.Cache config;
    private final Map<String, Object> cache = new LinkedHashMap<>();
    private final Map<String, Long> ttls = new LinkedHashMap<>();
    /** {@code accessOrder}: a key's last read or write; a Map keeps a key's first position when it is set again. */
    private final Map<String, Long> accessOrder = new LinkedHashMap<>();

    public NodeCache(Clock clock, AppProperties props) {
        this.clock = clock;
        this.config = props.cache();
    }

    /** {@code get(key)}: the value, or null when absent or expired (an expired key is deleted). */
    public synchronized @Nullable Object get(String key) {
        if (!cache.containsKey(key)) {
            return null;
        }
        Long ttl = ttls.get(key);
        if (ttl != null && ttl != 0 && clock.millis() > ttl) {
            delete(key);
            return null;
        }
        accessOrder.put(key, clock.millis());
        return cache.get(key);
    }

    /** {@code set(key, value, ttl)}: {@code ttl} in seconds; null takes {@code cache.ttl} when that is set. */
    public synchronized void set(String key, Object value, @Nullable Integer ttlSeconds) {
        if (cache.size() >= config.maxSize() && !cache.containsKey(key)) {
            evictLru();
        }
        cache.put(key, value);
        accessOrder.put(key, clock.millis());
        if (ttlSeconds != null) {
            ttls.put(key, clock.millis() + ttlSeconds * 1000L);
        } else if (config.ttl() != 0) {
            ttls.put(key, clock.millis() + config.ttl() * 1000L);
        }
    }

    /** {@code delete(key)}: whether the key was there. */
    public synchronized boolean delete(String key) {
        boolean existed = cache.containsKey(key);
        cache.remove(key);
        ttls.remove(key);
        accessOrder.remove(key);
        return existed;
    }

    /** {@code deletePattern(pattern)}: {@code new RegExp('^' + pattern.replace(/\*}{@code /g, '.*') + '$')}. */
    public synchronized int deletePattern(String pattern) {
        Pattern regex = Pattern.compile("^" + pattern.replace("*", ".*") + "$");
        List<String> keys = new ArrayList<>();
        for (String key : cache.keySet()) {
            if (regex.matcher(key).find()) {
                keys.add(key);
            }
        }
        keys.forEach(this::delete);
        return keys.size();
    }

    /** {@code wrap(key, fn, ttl)}: the cached value, else {@code fn()} stored and returned. */
    public Object wrap(String key, Supplier<Object> fn, @Nullable Integer ttlSeconds) {
        Object cached = get(key);
        if (cached != null) {
            return cached;
        }
        Object result = fn.get();
        set(key, result, ttlSeconds);
        return result;
    }

    /** {@code clear()}. */
    public synchronized void clear() {
        cache.clear();
        ttls.clear();
        accessOrder.clear();
    }

    /** {@code evictLRU()}: the first key with the oldest time. */
    private void evictLru() {
        String oldest = null;
        long oldestTime = Long.MAX_VALUE;
        for (Map.Entry<String, Long> e : accessOrder.entrySet()) {
            if (e.getValue() < oldestTime) {
                oldestTime = e.getValue();
                oldest = e.getKey();
            }
        }
        if (oldest != null) {
            delete(oldest);
        }
    }
}
