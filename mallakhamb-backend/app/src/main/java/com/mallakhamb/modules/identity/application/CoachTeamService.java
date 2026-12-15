package com.mallakhamb.modules.identity.application;

import com.mallakhamb.modules.identity.domain.BcryptJs;
import com.mallakhamb.modules.identity.infrastructure.UserAccounts;
import com.mallakhamb.platform.audit.AuditLogs;
import com.mallakhamb.platform.audit.Corrections;
import com.mallakhamb.platform.error.ApiException;
import com.mallakhamb.platform.error.ErrorCode;
import com.mallakhamb.platform.json.JsStrings;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.mongo.MongooseCompat;
import com.mallakhamb.platform.security.DataEncryption;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Service;

/**
 * The coach's own team settings (I6f): the default player password (coach-player.service.js
 * {@code getDefaultPassword}, {@code setDefaultPassword}; stored encrypted, read back by the coach) and the co-coaches
 * (team-admin.service.js {@code coCoachesFor}, {@code removeOwnCoCoach}). Held to {@code contract/coachteam.json}
 * (K76).
 */
@Service
public class CoachTeamService {

    private static final Logger log = LoggerFactory.getLogger(CoachTeamService.class);

    private final MongoTemplate mongo;
    private final MongooseCompat compat;
    private final UserAccounts accounts;
    private final DataEncryption encryption;
    private final AuditLogs auditLogs;
    private final Corrections corrections;
    private final Clock clock;

    public CoachTeamService(
            MongoTemplate mongo,
            MongooseCompat compat,
            UserAccounts accounts,
            DataEncryption encryption,
            AuditLogs auditLogs,
            Corrections corrections,
            Clock clock) {
        this.mongo = mongo;
        this.compat = compat;
        this.accounts = accounts;
        this.encryption = encryption;
        this.auditLogs = auditLogs;
        this.corrections = corrections;
        this.clock = clock;
    }

    private static ApiException notFound(String resource) {
        return ApiException.of(ErrorCode.NOT_FOUND, resource + " not found", Map.of());
    }

    /** {@code _loadCoach(coachId, select)}. */
    private Document loadCoach(Object coachId, @Nullable String select) {
        Document coach = accounts.findById("coach", coachId, select);
        if (coach == null) {
            throw notFound("Coach");
        }
        return coach;
    }

    // ---- the default player password -------------------------------------------------------------------------------

    /** {@code getDefaultPassword(coachId)}: set or not, readable or not (another key), the password, when set. */
    public Map<String, Object> getDefaultPassword(Object coachId) {
        Document coach = loadCoach(coachId, "+playerDefaultPassword");
        boolean isSet = JsValues.truthy(coach.get("playerDefaultPassword"));
        String password = isSet ? encryption.decrypt(coach.get("playerDefaultPassword")) : null;
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("isSet", isSet);
        out.put("readable", password != null);
        out.put("password", password);
        Object setAt = coach.get("playerDefaultPasswordSetAt");
        out.put("setAt", JsValues.truthy(setAt) ? setAt : null);
        return out;
    }

    /** {@code setDefaultPassword(coachId, { password, currentPassword })}: after the coach's own password. */
    public Map<String, Object> setDefaultPassword(
            Object coachId, @Nullable Object password, @Nullable Object currentPassword) {
        Document coach = loadCoach(coachId, "+password");
        Object stored = JsValues.truthy(coach.get("password")) ? coach.get("password") : "";
        if (!BcryptJs.compare(JsValues.truthy(currentPassword) ? JsValues.string(currentPassword) : "", stored)) {
            throw LoginRefused.authentication("Current password is incorrect");
        }
        Date setAt = new Date(clock.millis());
        Map<String, Object> set = new LinkedHashMap<>();
        set.put("playerDefaultPassword", encryption.encrypt(JsValues.string(password)));
        set.put("playerDefaultPasswordSetAt", setAt);
        Map<String, Object> filter = new LinkedHashMap<>();
        filter.put("_id", coachId);
        compat.findOneAndUpdate(mongo.getDb(), "Coach", compat.notDeleted("Coach", filter), Map.of("$set", set));
        try {
            auditLogs.logAction(new AuditLogs.Entry(
                    coachId,
                    "coach",
                    "COACH_SET_PLAYER_DEFAULT_PASSWORD",
                    "coach",
                    JsValues.string(coachId),
                    Map.of()));
        } catch (RuntimeException e) {
            log.error("Could not write the audit log for a coach player action: {}", e.getMessage());
        }
        log.info("Coach set the default player password (coachId={})", coachId);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("isSet", true);
        out.put("readable", true);
        out.put("password", password);
        out.put("setAt", setAt);
        return out;
    }

    // ---- co-coaches ------------------------------------------------------------------------------------------------

    /** team-admin.service.js {@code personName(p)}. */
    static String personName(@Nullable Map<String, Object> p) {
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

    /**
     * {@code coCoachesFor(coachId, coCoachOf)}: every active team the coach leads (newest first) with its co-coaches,
     * or, for a co-coach, the team they co-coach (read-only).
     */
    public Map<String, Object> coCoachesFor(Object coachId, @Nullable Object coCoachOf) {
        List<Document> teams;
        if (coCoachOf != null) {
            teams = compat.find(mongo.getDb(), "Team", Map.of("_id", coCoachOf), null);
        } else {
            Map<String, Object> q = new LinkedHashMap<>();
            q.put("coach", coachId);
            q.put("isActive", Map.of("$ne", false));
            teams = compat.find(mongo.getDb(), "Team", q, null, new Document("createdAt", -1));
        }
        List<Object> ids = new ArrayList<>();
        for (Document t : teams) {
            ids.add(t.get("coach"));
            if (t.get("coCoaches") instanceof List<?> l) {
                ids.addAll(l);
            }
        }
        Map<String, Document> byId = new LinkedHashMap<>();
        for (Document p :
                compat.find(mongo.getDb(), "Coach", Map.of("_id", Map.of("$in", ids)), "firstName lastName email")) {
            byId.put(JsValues.string(p.get("_id")), p);
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (Document t : teams) {
            Map<String, Object> team = new LinkedHashMap<>();
            team.put("_id", t.get("_id"));
            if (t.containsKey("name")) {
                team.put("name", t.get("name"));
            }
            team.put("mainCoach", card(t.get("coach"), byId));
            List<Map<String, Object>> co = new ArrayList<>();
            if (t.get("coCoaches") instanceof List<?> l) {
                l.forEach(id -> co.add(card(id, byId)));
            }
            team.put("coCoaches", co);
            out.add(team);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("isMain", coCoachOf == null);
        result.put("teams", out);
        return result;
    }

    private static Map<String, Object> card(@Nullable Object id, Map<String, Document> byId) {
        Document p = byId.get(JsValues.string(id));
        Map<String, Object> c = new LinkedHashMap<>();
        if (id != null) {
            c.put("_id", id);
        }
        c.put("name", personName(p));
        Object email = p == null ? null : p.get("email");
        c.put("email", JsValues.truthy(email) ? email : null);
        return c;
    }

    /**
     * {@code removeOwnCoCoach(actor, coCoachId, reason)}: from whichever of the main coach's active teams has them;
     * recorded as a correction ({@code TEAM_COCOACH_REMOVED}); then the coach's co-coach view.
     */
    public Map<String, Object> removeOwnCoCoach(
            String actorId, String actorName, String coCoachId, @Nullable Object reason) {
        ObjectId coCoach = new ObjectId(coCoachId);
        Map<String, Object> q = new LinkedHashMap<>();
        q.put("coach", actorId);
        q.put("coCoaches", coCoach);
        q.put("isActive", Map.of("$ne", false));
        Document found = compat.findOne(mongo.getDb(), "Team", q, "_id");
        if (found == null) {
            throw notFound("Co-coach");
        }
        // removeCoCoach(actor, team._id, coCoachId, { reason, byCoach: true })
        Document team = compat.findById(mongo.getDb(), "Team", Objects.requireNonNull(found.get("_id")), null);
        if (team == null || Boolean.FALSE.equals(team.get("isActive"))) {
            throw notFound("Team");
        }
        String why = JsStrings.trim(JsValues.truthy(reason) ? JsValues.string(reason) : "");
        if (why.isEmpty()) {
            why = "Removed by the main coach";
        }
        boolean listed = team.get("coCoaches") instanceof List<?> l
                && l.stream().anyMatch(c -> JsValues.string(c).equals(coCoachId));
        if (!listed) {
            throw notFound("Co-coach");
        }
        compat.updateOne(
                mongo.getDb(),
                "Team",
                Map.of("_id", Objects.requireNonNull(team.get("_id"))),
                Map.of("$pull", Map.of("coCoaches", coCoach)),
                false);
        Document removed = compat.findById(mongo.getDb(), "Coach", coCoach, "firstName lastName");
        Map<String, Object> extra = new LinkedHashMap<>();
        extra.put("coCoach", coCoachId);
        extra.put("coCoachName", personName(removed));
        extra.put("byCoach", true);
        corrections.record(
                new Corrections.Actor(actorId, actorName.isEmpty() ? "Main coach" : actorName, null),
                "team",
                Objects.requireNonNull(team.get("_id")),
                "TEAM_COCOACH_REMOVED",
                team.get("name") instanceof String n ? n : null,
                why,
                null,
                extra);
        return coCoachesFor(actorId, null);
    }
}
