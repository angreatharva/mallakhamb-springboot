package com.mallakhamb.platform.audit;

import com.mallakhamb.platform.json.JsValues;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.bson.Document;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * correction.service.js {@code record(...)}: a correction written to the audit log as History reads it, with the
 * field diff ({@code diff}, {@code plain}) and the undo values. A record that cannot be saved is logged, never thrown:
 * the change itself already happened. Undo from History is I6h.
 */
@Component
public class Corrections {

    /** correction.service.js MIN_REASON. */
    public static final int MIN_REASON = 5;

    /** team-admin.service.js {@code personName(p)}: first and last name, else {@code name}, else "Unknown". */
    public static String personName(@Nullable Map<String, Object> p) {
        if (p == null) {
            return "Unknown";
        }
        List<String> parts = new ArrayList<>();
        for (String k : List.of("firstName", "lastName")) {
            if (JsValues.truthy(p.get(k))) {
                parts.add(JsValues.string(p.get(k)));
            }
        }
        String joined = String.join(" ", parts);
        if (!joined.isEmpty()) {
            return joined;
        }
        return JsValues.truthy(p.get("name")) ? JsValues.string(p.get("name")) : "Unknown";
    }

    /** correction.service.js {@code requireReason(reason)}: trimmed, at least 5 characters, at most 500 kept. */
    public static String requireReason(@Nullable Object reason) {
        String text = com.mallakhamb.platform.json.JsStrings.trim(
                com.mallakhamb.platform.json.JsValues.truthy(reason)
                        ? com.mallakhamb.platform.json.JsValues.string(reason)
                        : "");
        if (text.length() < MIN_REASON) {
            throw com.mallakhamb.platform.error.ApiException.of(
                    com.mallakhamb.platform.error.ErrorCode.VALIDATION_ERROR,
                    "Give a reason (at least " + MIN_REASON + " characters)",
                    Map.of());
        }
        return text.length() > 500 ? text.substring(0, 500) : text;
    }

    private static final Logger log = LoggerFactory.getLogger(Corrections.class);

    private final AuditLogs audit;
    private final java.util.function.Function<Object, @Nullable Document> adminById;

    @org.springframework.beans.factory.annotation.Autowired
    public Corrections(
            AuditLogs audit,
            org.springframework.data.mongodb.core.MongoTemplate mongo,
            com.mallakhamb.platform.mongo.MongooseCompat compat) {
        this(audit, id -> compat.findById(mongo.getDb(), "Admin", id, null));
    }

    Corrections(AuditLogs audit, java.util.function.Function<Object, @Nullable Document> adminById) {
        this.audit = audit;
        this.adminById = adminById;
    }

    /**
     * Who made the correction. {@code type} is {@code "admin"} for a meet Admin; anything else (a super admin, and,
     * as Node has it, a main coach removing a co-coach: F44) is recorded as {@code superadmin}.
     */
    public record Actor(
            Object id, @Nullable String name, @Nullable String type) {}

    /** An owner's undo: the old values put back through its own edit, as a new correction ({@code registerUndo}). */
    @FunctionalInterface
    public interface Undoer {
        @Nullable Object undo(Actor actor, String id, Map<String, Object> values, String reason);
    }

    private final Map<String, Undoer> undoers = new java.util.concurrent.ConcurrentHashMap<>();

    /** {@code registerUndo(entity, fn)}: the owning service, at its construction. */
    public void registerUndo(String entity, Undoer fn) {
        undoers.put(entity, fn);
    }

    /** The undo registered for an entity, or null. */
    @Nullable Undoer undoerFor(@Nullable Object entity) {
        return entity instanceof String s ? undoers.get(s) : null;
    }

    /** correction.service.js SECRET_FIELDS: reported as changed, never with values. */
    static final java.util.Set<String> SECRET_FIELDS = java.util.Set.of(
            "password", "defaultPassword", "resetPasswordToken", "resetPasswordExpires", "otp", "otpExpires");

    /** {@code record({ actor, entity, entityId, action, label, reason, competitionId, extra })}: no field changes. */
    public @Nullable Document record(
            Actor actor,
            String entity,
            Object entityId,
            String action,
            @Nullable String label,
            @Nullable Object reason,
            @Nullable Object competitionId,
            Map<String, ?> extra) {
        return record(actor, entity, entityId, action, label, reason, null, null, null, false, competitionId, extra);
    }

    /**
     * {@code record({ actor, entity, entityId, action, label, reason, before, after, fields, undoable, competitionId,
     * extra })}: the field diff of {@code before} and {@code after} (over {@code fields}, else both objects' keys), an
     * undo of the old values when asked for and nothing secret changed, the actor's name (looked up when not given).
     */
    public @Nullable Document record(
            Actor actor,
            String entity,
            Object entityId,
            String action,
            @Nullable String label,
            @Nullable Object reason,
            @Nullable Map<String, ?> before,
            @Nullable Map<String, ?> after,
            @Nullable List<String> fields,
            boolean undoable,
            @Nullable Object competitionId,
            Map<String, ?> extra) {
        List<Map<String, Object>> changes = before != null || after != null ? diff(before, after, fields) : List.of();
        Map<String, Object> undo = null;
        if (undoable && !changes.isEmpty() && changes.stream().noneMatch(c -> c.containsKey("secret"))) {
            undo = new LinkedHashMap<>();
            for (Map<String, Object> c : changes) {
                undo.put((String) c.get("field"), c.get("from"));
            }
        }
        Object actorName = actor.name() != null && !actor.name().isEmpty() ? actor.name() : actorName(actor.id());
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("correction", true);
        details.put("entity", entity);
        details.put("label", label == null || label.isEmpty() ? null : label);
        details.put("reason", com.mallakhamb.platform.json.JsValues.truthy(reason) ? reason : null);
        details.put("changes", changes);
        details.put("undo", undo);
        details.put("competition", competitionId == null ? null : String.valueOf(competitionId));
        details.put("actorName", actorName);
        details.putAll(extra);
        try {
            return audit.logAction(new AuditLogs.Entry(
                    actor.id(),
                    "admin".equals(actor.type()) ? "admin" : "superadmin",
                    action,
                    entity,
                    String.valueOf(entityId),
                    details));
        } catch (RuntimeException e) {
            log.error(
                    "Correction record could not be saved (action={}, entity={}): {}", action, entity, e.getMessage());
            return null;
        }
    }

    /** {@code _actorName(id)}: the admin's name, or null (no admin, an error). */
    private @Nullable Object actorName(@Nullable Object id) {
        if (id == null) {
            return null;
        }
        try {
            Document admin = adminById.apply(id);
            return admin != null && com.mallakhamb.platform.json.JsValues.truthy(admin.get("name"))
                    ? admin.get("name")
                    : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** {@code diff(before, after, fields)}: compared as JSON of their plain values; secrets with no values. */
    static List<Map<String, Object>> diff(
            @Nullable Map<String, ?> before, @Nullable Map<String, ?> after, @Nullable List<String> fields) {
        java.util.Collection<String> keys;
        if (fields != null) {
            keys = fields;
        } else {
            java.util.LinkedHashSet<String> all = new java.util.LinkedHashSet<>();
            if (before != null) {
                all.addAll(before.keySet());
            }
            if (after != null) {
                all.addAll(after.keySet());
            }
            keys = all;
        }
        List<Map<String, Object>> changes = new java.util.ArrayList<>();
        for (String field : keys) {
            Object from = plain(before == null ? null : before.get(field));
            Object to = plain(after == null ? null : after.get(field));
            if (com.mallakhamb.platform.json.JsJson.stringify(from)
                    .equals(com.mallakhamb.platform.json.JsJson.stringify(to))) {
                continue;
            }
            Map<String, Object> c = new LinkedHashMap<>();
            c.put("field", field);
            if (SECRET_FIELDS.contains(field)) {
                c.put("secret", true);
            } else {
                c.put("from", from);
                c.put("to", to);
            }
            changes.add(c);
        }
        return changes;
    }

    /** correction.service.js {@code plain(value)}: dates as ISO strings, ids as hex, arrays and objects through. */
    static @Nullable Object plain(@Nullable Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof java.util.Date d) {
            return com.mallakhamb.platform.json.JsJson.isoString(d.getTime());
        }
        if (value instanceof org.bson.types.ObjectId o) {
            return o.toHexString();
        }
        if (value instanceof List<?> l) {
            List<Object> out = new java.util.ArrayList<>();
            l.forEach(v -> out.add(plain(v)));
            return out;
        }
        if (value instanceof Map<?, ?> m) {
            Map<String, Object> out = new LinkedHashMap<>();
            m.forEach((k, v) -> out.put(String.valueOf(k), plain(v)));
            return out;
        }
        return value;
    }
}
