package com.mallakhamb.platform.cache;

import static org.assertj.core.api.Assertions.assertThat;

import com.mallakhamb.platform.config.AppPropertiesReader;
import com.mallakhamb.platform.config.NodeEnv;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** cache.service.js: expiry strictly after the ttl, least recently read evicted at maxSize, {@code *} patterns. */
class NodeCacheTest {

    /** A clock the test moves by hand. */
    private static final class Tick extends Clock {
        long now = 1_000_000;

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return Instant.ofEpochMilli(now);
        }
    }

    private final Tick clock = new Tick();

    private NodeCache cache(String maxSize, String ttl) {
        return new NodeCache(
                clock,
                AppPropertiesReader.read(new NodeEnv(Map.of(
                        "MONGODB_URI",
                        "mongodb://test",
                        "JWT_SECRET",
                        "x".repeat(32),
                        "CACHE_MAX_SIZE",
                        maxSize,
                        "CACHE_TTL_SECONDS",
                        ttl))));
    }

    @Test
    void expiresOnlyAfterTheTtl() {
        NodeCache c = cache("10", "300");
        c.set("own", "a", 10);
        c.set("default", "b", null);
        clock.now += 10_000;
        assertThat(c.get("own")).isEqualTo("a");
        clock.now += 1;
        assertThat(c.get("own")).isNull();
        assertThat(c.delete("own")).isFalse();
        clock.now += 289_999; // 300 s after the set
        assertThat(c.get("default")).isEqualTo("b");
        clock.now += 1;
        assertThat(c.get("default")).isNull();
    }

    @Test
    void noTtlNeverExpires() {
        NodeCache c = cache("10", "0");
        c.set("k", "v", null);
        clock.now += 365L * 24 * 3600 * 1000;
        assertThat(c.get("k")).isEqualTo("v");
    }

    @Test
    void evictsTheLeastRecentlyRead() {
        NodeCache c = cache("2", "0");
        c.set("a", 1, null);
        clock.now++;
        c.set("b", 2, null);
        clock.now++;
        c.get("a");
        clock.now++;
        c.set("c", 3, null);
        assertThat(c.get("b")).isNull();
        assertThat(c.get("a")).isEqualTo(1);
        assertThat(c.get("c")).isEqualTo(3);
    }

    @Test
    void settingAnExistingKeyEvictsNothing() {
        NodeCache c = cache("2", "0");
        c.set("b", 2, null);
        clock.now++;
        c.set("a", 1, null);
        c.set("a", 3, null); // b is the oldest, and stays
        assertThat(c.get("a")).isEqualTo(3);
        assertThat(c.get("b")).isEqualTo(2);
    }

    @Test
    void evictsTheFirstKeyOnATie() {
        NodeCache c = cache("2", "0");
        c.set("a", 1, null);
        c.set("b", 2, null);
        c.set("c", 3, null);
        assertThat(c.get("a")).isNull();
        assertThat(c.get("b")).isEqualTo(2);
    }

    @Test
    void deletesByPattern() {
        NodeCache c = cache("10", "0");
        c.set("teams:coach:1:{}", 1, null);
        c.set("teams:coach:2:{}", 2, null);
        c.set("team:1", 3, null);
        c.set("old:teams:coach:3:{}", 4, null);
        assertThat(c.deletePattern("teams:coach:*")).isEqualTo(2);
        assertThat(c.get("old:teams:coach:3:{}")).isEqualTo(4);
        assertThat(c.get("team:1")).isEqualTo(3);
        assertThat(c.get("teams:coach:1:{}")).isNull();
    }
}
