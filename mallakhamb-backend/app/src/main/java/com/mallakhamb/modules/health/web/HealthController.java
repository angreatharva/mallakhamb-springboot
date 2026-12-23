package com.mallakhamb.modules.health.web;

import com.mallakhamb.modules.notification.api.Notifications;
import com.mallakhamb.platform.access.Capability;
import com.mallakhamb.platform.access.Requires;
import com.mallakhamb.platform.config.AppProperties;
import com.mallakhamb.platform.json.JsJson;
import com.mallakhamb.platform.metrics.MetricsToken;
import com.mallakhamb.platform.web.ApiController;
import com.mallakhamb.platform.web.ApiRoutes;
import com.mongodb.ConnectionString;
import java.lang.management.ManagementFactory;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Stream;
import org.bson.Document;
import org.jspecify.annotations.Nullable;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;

/**
 * health.routes.js and health.controller.js (health-monitor.js): the probes and the health report, and
 * routes/index.js {@code /health-legacy}. No envelope. A caller with the metrics token gets the full report, everyone
 * else each check's status only.
 */
@ApiController
class HealthController {

    private static final long EMAIL_CACHE_MS = 5 * 60 * 1000;

    private final MongoTemplate mongo;
    private final Notifications notifications;
    private final Clock clock;
    private final MemoryCheck memory;
    private final AppProperties properties;
    private final long startedAt;
    private String emailStatus = "healthy";
    private long emailCheckedAt = Long.MIN_VALUE;

    HealthController(
            MongoTemplate mongo,
            Notifications notifications,
            Clock clock,
            MemoryCheck memory,
            AppProperties properties) {
        this.mongo = mongo;
        this.notifications = notifications;
        this.clock = clock;
        this.memory = memory;
        this.properties = properties;
        this.startedAt = clock.millis();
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

    /** {@code checkDatabase()}: a ping answers. */
    private Map<String, Object> database() {
        long start = System.currentTimeMillis();
        Map<String, Object> out = new LinkedHashMap<>();
        try {
            mongo.getDb().runCommand(new Document("ping", 1));
        } catch (RuntimeException e) {
            out.put("status", "unhealthy");
            out.put("message", e.getMessage());
            out.put("state", "disconnected");
            out.put("error", e.getMessage());
            return out;
        }
        out.put("status", "healthy");
        out.put("message", "Database connected");
        out.put("state", "connected");
        String host =
                new ConnectionString(properties.database().uri()).getHosts().get(0);
        out.put("host", host.replaceFirst(":\\d+$", ""));
        out.put("name", mongo.getDb().getName());
        out.put("responseTime", System.currentTimeMillis() - start);
        out.put("connections", Map.of("current", 0)); // Node reads a pool field its driver no longer has
        return out;
    }

    /** {@code checkEmailService()}, the provider's answer cached five minutes: unverified is degraded. */
    private synchronized Map<String, Object> email() {
        long at = clock.millis();
        if (emailCheckedAt == Long.MIN_VALUE || at - emailCheckedAt >= EMAIL_CACHE_MS) {
            emailStatus = "healthy".equals(notifications.status()) ? "healthy" : "degraded";
            emailCheckedAt = at;
        }
        boolean healthy = "healthy".equals(emailStatus);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", emailStatus);
        out.put("configured", true);
        out.put("healthy", healthy);
        out.put("provider", properties.email().provider());
        out.put("checkedAt", JsJson.isoString(emailCheckedAt));
        if (!healthy) {
            out.put("message", "Email provider unreachable or credentials rejected");
        }
        return out;
    }

    private static String duration(long seconds) {
        long days = seconds / 86400;
        long hours = seconds % 86400 / 3600;
        long minutes = seconds % 3600 / 60;
        return (days > 0 ? days + "d " : "") + (hours > 0 ? hours + "h " : "") + (minutes > 0 ? minutes + "m " : "")
                + seconds % 60 + "s";
    }

    /** {@code getUptime()}. */
    private Map<String, Object> uptime() {
        long application = (clock.millis() - startedAt) / 1000;
        long process = ManagementFactory.getRuntimeMXBean().getUptime() / 1000;
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("application", duration(application));
        out.put("applicationSeconds", application);
        out.put("process", duration(process));
        out.put("processSeconds", process);
        out.put("startTime", JsJson.isoString(startedAt));
        return out;
    }

    /**
     * {@code getProcessInfo()}, with Node's names: {@code nodeVersion} is the Java runtime version, and the JDK does not
     * split CPU time, so all of it reads as {@code user}.
     */
    private Map<String, Object> process() {
        String os = System.getProperty("os.name");
        String arch = System.getProperty("os.arch");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("pid", ProcessHandle.current().pid());
        out.put("nodeVersion", System.getProperty("java.runtime.version"));
        out.put("platform", os.startsWith("Windows") ? "win32" : os.startsWith("Mac") ? "darwin" : "linux");
        out.put("arch", "aarch64".equals(arch) ? "arm64" : "amd64".equals(arch) ? "x64" : arch);
        long cpu = ProcessHandle.current()
                .info()
                .totalCpuDuration()
                .map(d -> d.toNanos() / 1000)
                .orElse(0L);
        out.put("cpuUsage", Map.of("user", cpu, "system", 0));
        out.put("environment", properties.server().nodeEnv());
        return out;
    }

    /** {@code publicSummary}'s check: its status alone (uptime and process carry none, so they read as {}). */
    private static Map<String, Object> statusOf(Map<?, ?> check) {
        Map<String, Object> m = new LinkedHashMap<>();
        if (check.containsKey("status")) {
            m.put("status", check.get("status"));
        }
        return m;
    }

    private boolean trusted(@Nullable String authorization) {
        return MetricsToken.matches(authorization, properties.observability().metricsTokens());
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
    ResponseEntity<Map<String, Object>> ready(
            @RequestHeader(name = "Authorization", required = false) @Nullable String authorization) {
        Map<String, Object> db = database();
        boolean ready = "healthy".equals(db.get("status"));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", ready ? "ready" : "not_ready");
        out.put("timestamp", now());
        out.put("checks", Map.of("database", trusted(authorization) ? db : statusOf(db)));
        return ResponseEntity.status(ready ? 200 : 503).body(out);
    }

    @GetMapping(ApiRoutes.HEALTH)
    @Requires(Capability.PUBLIC)
    ResponseEntity<Map<String, Object>> health(
            @RequestHeader(name = "Authorization", required = false) @Nullable String authorization) {
        long start = System.currentTimeMillis();
        Map<String, Map<String, Object>> checks = new LinkedHashMap<>();
        checks.put("database", database());
        checks.put("memory", memory.report());
        checks.put("email", email());
        checks.put("uptime", uptime());
        checks.put("process", process());
        boolean healthy = Stream.of("database", "memory", "email")
                .map(c -> java.util.Objects.requireNonNull(checks.get(c)).get("status"))
                .allMatch(s -> "healthy".equals(s) || "degraded".equals(s));
        boolean full = trusted(authorization);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", healthy ? "healthy" : "unhealthy");
        out.put("timestamp", now());
        if (full) {
            out.put("uptime", (clock.millis() - startedAt) / 1000);
            out.put("duration", System.currentTimeMillis() - start);
        } else {
            checks.replaceAll((name, check) -> statusOf(check));
        }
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
