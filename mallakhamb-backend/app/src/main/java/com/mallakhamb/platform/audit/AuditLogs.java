package com.mallakhamb.platform.audit;

import com.mallakhamb.platform.mongo.MongooseCompat;
import java.util.LinkedHashMap;
import java.util.Map;
import org.bson.Document;
import org.jspecify.annotations.Nullable;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Component;

/**
 * audit-log.repository.js {@code logAction(data)}: one AuditLog document (collection {@code auditlogs}; {@code createdAt}
 * only). Shared by every module that records who decided or changed something.
 */
@Component
public class AuditLogs {

    private final MongoTemplate mongo;
    private final MongooseCompat compat;

    public AuditLogs(MongoTemplate mongo, MongooseCompat compat) {
        this.mongo = mongo;
        this.compat = compat;
    }

    /** One entry: who ({@code adminId}, {@code adminType}), what ({@code action} on {@code resource}), and details. */
    public record Entry(
            Object adminId,
            String adminType,
            String action,
            String resource,
            @Nullable String resourceId,
            @Nullable Map<String, ?> details) {}

    /** {@code logAction(data)}: {@code create(data)}; throws as the insert does. */
    public Document logAction(Entry entry) {
        return logAction(entry, null, null);
    }

    /** {@link #logAction(Entry)} with the request's {@code ipAddress} and {@code userAgent} (absent when null). */
    public Document logAction(Entry entry, @Nullable String ipAddress, @Nullable String userAgent) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("adminId", entry.adminId());
        data.put("adminType", entry.adminType());
        data.put("action", entry.action());
        data.put("resource", entry.resource());
        if (entry.resourceId() != null) {
            data.put("resourceId", entry.resourceId());
        }
        if (entry.details() != null) {
            data.put("details", entry.details());
        }
        if (ipAddress != null) {
            data.put("ipAddress", ipAddress);
        }
        if (userAgent != null) {
            data.put("userAgent", userAgent);
        }
        return compat.insertOne(mongo.getDb(), "AuditLog", data);
    }
}
