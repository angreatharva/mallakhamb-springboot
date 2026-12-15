package com.mallakhamb.modules.identity.application;

import com.mallakhamb.modules.identity.domain.BcryptJs;
import com.mallakhamb.modules.identity.infrastructure.UserAccounts;
import com.mallakhamb.platform.audit.Corrections;
import com.mallakhamb.platform.error.ApiException;
import com.mallakhamb.platform.error.ErrorCode;
import com.mallakhamb.platform.json.JsStrings;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.mongo.MongooseCompat;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.jspecify.annotations.Nullable;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Service;

/**
 * The super admin's admin and coach tables (super-admin.service.js {@code getAllAdmins}, {@code createAdmin},
 * {@code updateAdmin}, {@code deleteAdmin}, {@code getAllCoaches}, {@code updateCoachStatus}). Every change is a
 * correction ({@link Corrections}). Held to {@code contract/superadmins.json} (K77).
 */
@Service
public class SuperAdminService {

    /** ONLY_ONE_OWNER. */
    static final String ONLY_ONE_OWNER = "There is only one Super Admin. Hand ownership over on the server with"
            + " scripts/createSuperAdmin.js --transfer-to <email>.";

    private final MongoTemplate mongo;
    private final MongooseCompat compat;
    private final UserAccounts accounts;
    private final RegistrationService registrations;
    private final Corrections corrections;

    public SuperAdminService(
            MongoTemplate mongo,
            MongooseCompat compat,
            UserAccounts accounts,
            RegistrationService registrations,
            Corrections corrections) {
        this.mongo = mongo;
        this.compat = compat;
        this.accounts = accounts;
        this.registrations = registrations;
        this.corrections = corrections;
        // bootstrap.js withSuperAdminUndo: an admin edit undone from History through updateAdmin
        corrections.registerUndo("admin", (actor, id, values, reason) -> {
            Map<String, Object> payload = new LinkedHashMap<>(values);
            payload.put("reason", reason);
            return updateAdmin(id, payload, actor.id());
        });
    }

    private static ApiException invalid(String message) {
        return ApiException.of(ErrorCode.VALIDATION_ERROR, message, Map.of());
    }

    /** Mongoose's cast of an {@code _id} filter value: a CastError (400 INVALID_INPUT) for anything else. */
    static ObjectId castId(@Nullable Object id) {
        if (id instanceof ObjectId o) {
            return o;
        }
        if (id instanceof String s && s.length() == 24 && ObjectId.isValid(s)) {
            return new ObjectId(s);
        }
        throw LoginRefused.invalidInput("Invalid _id: " + JsValues.string(id));
    }

    /** {@code repository.findById(id)}: lean, the default projection. */
    private @Nullable Document findById(String model, Object id) {
        return compat.findById(mongo.getDb(), model, castId(id), null);
    }

    /**
     * BaseRepository {@code updateById(id, updates)}: with a password, the document loaded with it, set and saved
     * through the hash hook, answered as {@code toObject()} without the password; otherwise {@code findOneAndUpdate}
     * with update validators (lean, null when there is no such document).
     */
    @Nullable Map<String, Object> updateById(String model, Object id, Map<String, Object> updates) {
        ObjectId oid = castId(id);
        if (updates.containsKey("password")) {
            Document doc = compat.findById(mongo.getDb(), model, oid, "+password");
            if (doc == null) {
                return null;
            }
            compat.save(mongo.getDb(), model, doc, updates, set -> {
                if (set.get("password") instanceof String pw) {
                    set.put("password", BcryptJs.hash(pw, RegistrationService.SAVE_HOOK_ROUNDS));
                }
            });
            Map<String, Object> plain = compat.hydratedSelected(model, doc);
            plain.remove("password");
            return plain;
        }
        Map<String, Object> filter = new LinkedHashMap<>();
        filter.put("_id", oid);
        return compat.findOneAndUpdate(mongo.getDb(), model, compat.notDeleted(model, filter), Map.of("$set", updates));
    }

    private Corrections.Actor actor(Object actorId) {
        return new Corrections.Actor(actorId, null, null);
    }

    /** {@code getAllAdmins()}: newest first, the sensitive fields out. */
    public List<Map<String, Object>> listAdmins() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Document a : compat.find(
                mongo.getDb(), "Admin", compat.notDeleted("Admin", Map.of()), null, new Document("createdAt", -1))) {
            out.add(LoginService.stripSensitiveFields(a));
        }
        return out;
    }

    /** {@code createAdmin(payload)}: always an admin (there is one Super Admin), registered as an admin registers. */
    public Map<String, Object> createAdmin(Map<String, Object> payload) {
        if (payload.containsKey("role") && !"admin".equals(payload.get("role"))) {
            throw invalid(ONLY_ONE_OWNER);
        }
        Map<String, Object> data = new LinkedHashMap<>(payload);
        data.put("role", "admin");
        return registrations.register(data, "admin");
    }

    /** {@code updateAdmin(adminId, payload, actorId)}: an allow-list of fields; the owner protected. */
    public @Nullable Map<String, Object> updateAdmin(Object adminId, Map<String, Object> payload, Object actorId) {
        Map<String, Object> updates = new LinkedHashMap<>();
        if (payload.containsKey("name")) {
            updates.put("name", JsStrings.trim(JsValues.string(payload.get("name"))));
        }
        if (payload.containsKey("email")) {
            updates.put(
                    "email",
                    JsStrings.trim(JsValues.string(payload.get("email"))).toLowerCase(Locale.ROOT));
        }
        Document target = findById("Admin", adminId);
        if (target == null) {
            throw ApiException.of(ErrorCode.NOT_FOUND, "Admin not found", Map.of());
        }
        boolean isOwner = "superadmin".equals(target.get("role"));
        if (payload.containsKey("role") && !Objects.equals(payload.get("role"), target.get("role"))) {
            throw invalid(ONLY_ONE_OWNER);
        }
        if (payload.containsKey("isActive")) {
            Object v = payload.get("isActive");
            boolean active = Boolean.TRUE.equals(v) || "true".equals(v);
            updates.put("isActive", active);
            if (isOwner && !active) {
                throw invalid("The Super Admin account cannot be deactivated");
            }
        }
        if (payload.containsKey("password") && !"".equals(payload.get("password"))) {
            String pw = JsValues.string(payload.get("password"));
            if (pw.length() < 8) {
                throw invalid("Password must be at least 8 characters long");
            }
            updates.put("password", pw);
        }
        Map<String, Object> updated = updateById("Admin", adminId, updates);
        Map<String, Object> after = updated == null ? new LinkedHashMap<>() : new LinkedHashMap<>(updated);
        if (updates.containsKey("password")) {
            after.put("password", "(changed)");
        } else {
            after.remove("password");
        }
        corrections.record(
                actor(actorId),
                "admin",
                adminId,
                "ADMIN_UPDATED",
                target.get("name") instanceof String n ? n : null,
                payload.get("reason"),
                target,
                after,
                List.copyOf(updates.keySet()),
                !updates.containsKey("password"),
                null,
                Map.of());
        return updated == null ? null : LoginService.stripSensitiveFields(updated);
    }

    /** {@code deleteAdmin(adminId, actorId)}: never the owner; Admin has no soft delete, so it is removed. */
    public void deleteAdmin(Object adminId, Object actorId) {
        Document target = findById("Admin", adminId);
        if (target == null) {
            throw ApiException.of(ErrorCode.NOT_FOUND, "Admin not found", Map.of());
        }
        if ("superadmin".equals(target.get("role"))) {
            throw invalid("The Super Admin account cannot be deleted");
        }
        mongo.getDb().getCollection("admins").deleteOne(new Document("_id", target.get("_id")));
        List<String> competitions = new ArrayList<>();
        if (target.get("competitions") instanceof List<?> l) {
            l.forEach(c -> competitions.add(JsValues.string(c)));
        }
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("name", target.get("name"));
        snapshot.put("email", target.get("email"));
        snapshot.put("competitions", competitions);
        corrections.record(
                actor(actorId),
                "admin",
                adminId,
                "ADMIN_DELETED",
                target.get("name") instanceof String n ? n : null,
                null,
                null,
                Map.of("snapshot", snapshot));
    }

    /** {@code getAllCoaches()}: newest first, the sensitive fields out, with the composed name. */
    public List<Map<String, Object>> listCoaches() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Document c : compat.find(
                mongo.getDb(), "Coach", compat.notDeleted("Coach", Map.of()), null, new Document("createdAt", -1))) {
            Map<String, Object> coach = LoginService.stripSensitiveFields(c);
            coach.put("name", JudgeLoginService.fullName(c));
            out.add(coach);
        }
        return out;
    }

    /** {@code updateCoachStatus(coachId, isActive, actorId)}: activate only; coaches are never deactivated. */
    public @Nullable Map<String, Object> activateCoach(Object coachId, @Nullable Object isActive, Object actorId) {
        if (!Boolean.TRUE.equals(isActive) && !"true".equals(isActive)) {
            throw invalid("Coaches cannot be deactivated");
        }
        Map<String, Object> set = new LinkedHashMap<>();
        set.put("isActive", true);
        Map<String, Object> updated = updateById("Coach", coachId, set);
        String label = JudgeLoginService.fullName(updated == null ? new Document() : new Document(updated));
        corrections.record(
                actor(actorId),
                "coach",
                coachId,
                "COACH_ACTIVATED",
                label.isEmpty() ? null : label,
                null,
                null,
                Map.of());
        return updated;
    }
}
