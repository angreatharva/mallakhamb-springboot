package com.mallakhamb.modules.health.web;

import com.mallakhamb.modules.notification.api.Notifications;
import com.mallakhamb.platform.access.Capability;
import com.mallakhamb.platform.access.Requires;
import com.mallakhamb.platform.json.JsJson;
import com.mallakhamb.platform.web.ApiController;
import com.mallakhamb.platform.web.ApiRoutes;
import java.lang.management.ManagementFactory;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.Map;
import org.bson.Document;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;

/**
 * health.routes.js and health.controller.js (health-monitor.js): the probes and the public health summary, and
 * routes/index.js {@code /health-legacy}. No envelope. Only the public summary is ported: the full report needs the
 * metrics token, which no caller sends (shortcut: the trusted full report is not ported, port it with metrics).
 */
@ApiController
class HealthController {

    private static final long EMAIL_CACHE_MS = 5 * 60 * 1000;

    private final MongoTemplate mongo;
    private final Notifications notifications;
    private final Clock clock;
    private final MemoryCheck memory;
    private String emailStatus = "healthy";
    private long emailCheckedAt = Long.MIN_VALUE;

    HealthController(MongoTemplate mongo, Notifications notifications, Clock clock, MemoryCheck memory) {
        this.mongo = mongo;
        this.notifications = notifications;
        this.clock = clock;
        this.memory = memory;
    }

    private String now() {
        return JsJson.isoString(clock.millis());
    }

    /** {@code liveness()}: alive, with whole seconds of uptime. */
    private Map<String, Object> liveness() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", "alive");
        out.put("timestamp", now());
        out.put("uptime", ManagementFactory.getRuntimeMXBean().getUptime() / 1000);
        return out;
    }

    /** {@code checkDatabase()}'s status: a ping answers. */
    private String database() {
        try {
            mongo.getDb().runCommand(new Document("ping", 1));
            return "healthy";
        } catch (RuntimeException e) {
            return "unhealthy";
        }
    }

    /** {@code checkEmailService()}'s status, the provider's answer cached five minutes: unverified is degraded. */
    private synchronized String email() {
        long at = clock.millis();
        if (emailCheckedAt == Long.MIN_VALUE || at - emailCheckedAt >= EMAIL_CACHE_MS) {
            emailStatus = "healthy".equals(notifications.status()) ? "healthy" : "degraded";
            emailCheckedAt = at;
        }
        return emailStatus;
    }

    private static Map<String, Object> status(String s) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("status", s);
        return m;
    }

    @GetMapping(ApiRoutes.HEALTH_LIVE)
    @Requires(Capability.PUBLIC)
    Map<String, Object> live() {
        return liveness();
    }

    @GetMapping(ApiRoutes.HEALTH_PING)
    @Requires(Capability.PUBLIC)
    ResponseEntity<Map<String, Object>> ping() {
        return ResponseEntity.ok().header("Cache-Control", "no-store").body(liveness());
    }

    @GetMapping(ApiRoutes.HEALTH_READY)
    @Requires(Capability.PUBLIC)
    ResponseEntity<Map<String, Object>> ready() {
        String db = database();
        Map<String, Object> checks = new LinkedHashMap<>();
        checks.put("database", status(db));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", "healthy".equals(db) ? "ready" : "not_ready");
        out.put("timestamp", now());
        out.put("checks", checks);
        return ResponseEntity.status("healthy".equals(db) ? 200 : 503).body(out);
    }

    /** {@code health()} through {@code publicSummary}: uptime and process carry no status, so they read as {}. */
    @GetMapping(ApiRoutes.HEALTH)
    @Requires(Capability.PUBLIC)
    ResponseEntity<Map<String, Object>> health() {
        Map<String, Object> checks = new LinkedHashMap<>();
        checks.put("database", status(database()));
        checks.put("memory", status(memory.status()));
        checks.put("email", status(email()));
        checks.put("uptime", new LinkedHashMap<>());
        checks.put("process", new LinkedHashMap<>());
        boolean healthy = checks.values().stream()
                .limit(3)
                .map(c -> ((Map<?, ?>) c).get("status"))
                .allMatch(s -> "healthy".equals(s) || "degraded".equals(s));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", healthy ? "healthy" : "unhealthy");
        out.put("timestamp", now());
        out.put("checks", checks);
        return ResponseEntity.status(healthy ? 200 : 503).body(out);
    }

    @GetMapping(ApiRoutes.HEALTH_LEGACY)
    @Requires(Capability.PUBLIC)
    Map<String, Object> legacy() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("message", "Sports Event API is running!");
        out.put("timestamp", now());
        return out;
    }
}
