package com.mallakhamb.platform.audit;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.bson.Document;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * correction.service.js {@code record(...)}: a correction written to the audit log as History reads it. Ported for a
 * correction with no field changes (no {@code before}/{@code after}: {@code changes: []}, {@code undo: null}); the
 * field diff comes with the super-admin corrections (I6g/I6h). A record that cannot be saved is logged, never thrown:
 * the change itself already happened.
 */
@Component
public class Corrections {

    private static final Logger log = LoggerFactory.getLogger(Corrections.class);

    private final AuditLogs audit;

    public Corrections(AuditLogs audit) {
        this.audit = audit;
    }

    /**
     * Who made the correction. {@code type} is {@code "admin"} for a meet Admin; anything else (a super admin, and,
     * as Node has it, a main coach removing a co-coach: F44) is recorded as {@code superadmin}.
     */
    public record Actor(
            Object id, @Nullable String name, @Nullable String type) {}

    /** {@code record({ actor, entity, entityId, action, label, reason, competitionId, extra })} with no changes. */
    public @Nullable Document record(
            Actor actor,
            String entity,
            Object entityId,
            String action,
            @Nullable String label,
            @Nullable String reason,
            @Nullable Object competitionId,
            Map<String, ?> extra) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("correction", true);
        details.put("entity", entity);
        details.put("label", label == null || label.isEmpty() ? null : label);
        details.put("reason", reason == null || reason.isEmpty() ? null : reason);
        details.put("changes", List.of());
        details.put("undo", null);
        details.put("competition", competitionId == null ? null : String.valueOf(competitionId));
        details.put("actorName", actor.name() == null || actor.name().isEmpty() ? null : actor.name());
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
}
