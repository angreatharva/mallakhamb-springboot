package com.mallakhamb.platform.audit;

import com.mallakhamb.platform.access.CompetitionScope;
import com.mallakhamb.platform.access.limits.NodeIp;
import com.mallakhamb.platform.json.JsJson;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.security.auth.Principal;
import com.mallakhamb.platform.web.CorrelationIdFilter;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * audit.middleware.js {@code auditOperation(operation, getDetails)} with {@code req.audit}: an admin's or super admin's
 * 2xx answer recorded as {@code operation}, with the request's path, URL, address and user agent. Node writes it after
 * the response, and a failed write is only logged; so here.
 */
@Component
public class AuditOperation {

    private static final Logger log = LoggerFactory.getLogger(AuditOperation.class);
    private static final Set<String> ADMINS = Set.of("admin", "superadmin");

    private final AuditLogs audit;
    private final Clock clock;

    public AuditOperation(AuditLogs audit, Clock clock) {
        this.audit = audit;
        this.clock = clock;
    }

    /** {@code req.audit(operation, { ...getDetails(req, data), statusCode, success })} after a 2xx answer. */
    public void record(HttpServletRequest request, String operation, Map<String, ?> details, int statusCode) {
        Principal p = Principal.of(request);
        if (p == null || p.id() == null || !ADMINS.contains(p.userType())) {
            return;
        }
        String userAgent = request.getHeader("User-Agent");
        String ip = NodeIp.of(request);
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("operation", operation);
        entry.put("timestamp", JsJson.isoString(clock.millis()));
        entry.put("correlationId", CorrelationIdFilter.of(request));
        Object userId = java.util.Objects.requireNonNull(p.id());
        entry.put("userId", JsValues.string(userId));
        entry.put("userType", p.userType());
        Object competitionId = CompetitionScope.competitionId(request);
        if (!JsValues.truthy(competitionId)) {
            competitionId = p.user().get("currentCompetition");
        }
        if (competitionId != null) {
            entry.put("competitionId", JsValues.string(competitionId));
        }
        entry.put("ip", ip);
        if (userAgent != null) {
            entry.put("userAgent", userAgent);
        }
        entry.put("method", request.getMethod());
        entry.put("path", routerPath(request.getRequestURI()));
        entry.put("url", CorrelationIdFilter.originalUrl(request));
        details.forEach((k, v) -> {
            if (v != null) {
                entry.put(k, v);
            }
        });
        entry.put("statusCode", statusCode);
        entry.put("success", true);
        Object resourceId = firstTruthy(details.get("resourceId"), details.get("competitionId"), details.get("userId"));
        try {
            audit.logAction(
                    new AuditLogs.Entry(
                            userId,
                            p.userType(),
                            operation,
                            JsValues.truthy(details.get("resourceType"))
                                    ? JsValues.string(details.get("resourceType"))
                                    : "API",
                            resourceId == null ? "system" : JsValues.string(resourceId),
                            entry),
                    ip,
                    userAgent);
        } catch (RuntimeException e) {
            log.error("Failed to save audit log to database: {}", e.getClass().getSimpleName());
        }
    }

    /** {@code req.path} inside the router mounted at {@code /api[/v1]/<router>}. */
    static String routerPath(String uri) {
        String rest = uri.startsWith("/api/v1/") ? uri.substring(7) : uri.startsWith("/api/") ? uri.substring(4) : uri;
        int slash = rest.indexOf('/', 1);
        return slash < 0 ? "/" : rest.substring(slash);
    }

    private static @Nullable Object firstTruthy(@Nullable Object... values) {
        for (Object v : values) {
            if (JsValues.truthy(v)) {
                return v;
            }
        }
        return null;
    }
}
