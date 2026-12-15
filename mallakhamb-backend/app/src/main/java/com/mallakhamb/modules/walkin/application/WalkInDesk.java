package com.mallakhamb.modules.walkin.application;

import com.mallakhamb.engines.eligibility.Eligibility;
import com.mallakhamb.engines.fees.Fees;
import com.mallakhamb.modules.identity.application.CoachTeamService;
import com.mallakhamb.modules.identity.application.RegistrationService;
import com.mallakhamb.modules.team.application.TeamService;
import com.mallakhamb.platform.access.CompetitionScope;
import com.mallakhamb.platform.audit.AuditLogs;
import com.mallakhamb.platform.error.ApiException;
import com.mallakhamb.platform.error.ErrorCode;
import com.mallakhamb.platform.json.JsStrings;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.mongo.MongooseCompat;
import com.mallakhamb.platform.security.DataEncryption;
import com.mallakhamb.platform.security.auth.Principal;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.bson.BsonRegularExpression;
import org.bson.Document;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Service;

/**
 * walk-in.service.js, the desk's coach steps: {@code listOpenMeets}, {@code searchCoaches}, {@code findCoach},
 * {@code createCoach}, {@code setCoachDefaultPassword}, {@code coachDefaultPassword} and {@code ensureTeam}, each
 * reusing the path the coach's own screens take, and {@code _audit} (a failed write is only logged).
 */
@Service
public class WalkInDesk {

    private static final Logger log = LoggerFactory.getLogger(WalkInDesk.class);

    /** JS {@code \s}: what {@code q.split(/\s+/)} splits on. */
    private static final String JS_SPACE =
            "[\\s\\u00a0\\ufeff\\u1680\\u2000-\\u200a\\u2028\\u2029\\u202f\\u205f\\u3000]+";

    private final MongoTemplate mongo;
    private final MongooseCompat compat;
    private final RegistrationService registrations;
    private final TeamService teams;
    private final CoachTeamService coachTeams;
    private final DataEncryption encryption;
    private final AuditLogs auditLogs;
    private final Clock clock;

    public WalkInDesk(
            MongoTemplate mongo,
            MongooseCompat compat,
            RegistrationService registrations,
            TeamService teams,
            CoachTeamService coachTeams,
            DataEncryption encryption,
            AuditLogs auditLogs,
            Clock clock) {
        this.mongo = mongo;
        this.compat = compat;
        this.registrations = registrations;
        this.teams = teams;
        this.coachTeams = coachTeams;
        this.encryption = encryption;
        this.auditLogs = auditLogs;
        this.clock = clock;
    }

    private static ApiException notFound(String resource) {
        return ApiException.of(ErrorCode.NOT_FOUND, resource + " not found", Map.of());
    }

    /** {@code out[key] = from[key]} when the document has it (an absent path stays absent in the JSON). */
    private static void copy(Map<String, Object> out, Map<String, ?> from, String key) {
        if (from.containsKey(key)) {
            out.put(key, from.get(key));
        }
    }

    /** JS {@code /[.*+?^${}()|[\]\\]/g} escaped with {@code '\\$&'}. */
    private static String literal(String s) {
        return s.replaceAll("[.*+?^${}()|\\[\\]\\\\]", "\\\\$0");
    }

    // ---- meets taking entries now
    // ------------------------------------------------------------------------------------

    /** {@code listOpenMeets(actor)}: the meets this admin may act on whose fee window is open now, by start date. */
    public List<Map<String, Object>> listOpenMeets(Principal actor) {
        List<Document> all = compat.find(
                mongo.getDb(), "Competition", Map.of("isDeleted", false), null, new Document("startDate", 1), 0, 0);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Document meet : all) {
            if (!CompetitionScope.mayActOnCompetition(actor.user(), actor.userType(), meet.get("_id"))) {
                continue;
            }
            Map<String, Object> window = Fees.resolveFeeWindow(meet, null, clock.millis());
            if (!Boolean.TRUE.equals(window.get("canPay"))) {
                continue;
            }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("_id", meet.get("_id"));
            for (String key : List.of("name", "level", "place", "startDate", "endDate", "playerFee")) {
                copy(m, meet, key);
            }
            m.put("lateFee", JsValues.or(meet.get("lateFee"), 0));
            m.put("feePhase", window.get("phase"));
            m.put("isLate", window.get("isLate"));
            m.put("lateFeePerPlayer", window.get("lateFeePerPlayer"));
            m.put("maxTeamSize", JsValues.or(meet.get("maxTeamSize"), null));
            m.put("ageCutoffYear", Eligibility.ageCutoffYear(meet));
            out.add(m);
        }
        return out;
    }

    // ---- the coach
    // ---------------------------------------------------------------------------------------------------

    private Map<String, Object> coachCard(Document coach, @Nullable Document team) {
        Map<String, Object> card = new LinkedHashMap<>();
        card.put("_id", coach.get("_id"));
        for (String key : List.of("firstName", "lastName", "email")) {
            copy(card, coach, key);
        }
        card.put("phone", JsValues.or(coach.get("phone"), null));
        card.put("isActive", !Boolean.FALSE.equals(coach.get("isActive")));
        card.put("hasDefaultPlayerPassword", JsValues.truthy(coach.get("playerDefaultPassword")));
        if (team == null) {
            card.put("team", null);
        } else {
            Map<String, Object> t = new LinkedHashMap<>();
            t.put("_id", team.get("_id"));
            copy(t, team, "name");
            card.put("team", t);
        }
        return card;
    }

    /** {@code _teamOf(coachId)}: the coach's newest active team, or null. */
    private @Nullable Document teamOf(Object coachId) {
        Map<String, Object> q = new LinkedHashMap<>();
        q.put("coach", coachId);
        q.put("isActive", true);
        List<Document> found = compat.find(mongo.getDb(), "Team", q, null, new Document("createdAt", -1), 0, 1);
        return found.isEmpty() ? null : found.get(0);
    }

    private Document coach(Object coachId, @Nullable String select) {
        Document coach = compat.findById(mongo.getDb(), "Coach", coachId, select);
        if (coach == null) {
            throw notFound("Coach");
        }
        return coach;
    }

    /** {@code searchCoaches(query)}: up to 10 by name, email, phone digits or team name, by first name. */
    public List<Map<String, Object>> searchCoaches(@Nullable Object query) {
        String q = JsStrings.trim(JsValues.truthy(query) ? JsValues.string(query) : "");
        if (q.length() < 2) {
            return List.of();
        }
        BsonRegularExpression like = new BsonRegularExpression(literal(q), "i");
        String digits = q.replaceAll("[^0-9]", "");
        List<Map<String, Object>> or = new ArrayList<>();
        or.add(Map.of("firstName", like));
        or.add(Map.of("lastName", like));
        or.add(Map.of("email", like));
        if (digits.length() >= 4) {
            or.add(Map.of("phone", new BsonRegularExpression(String.join("\\D*", digits.split("")))));
        }
        String[] words = q.split(JS_SPACE, -1);
        if (words.length > 1) {
            String rest = String.join(" ", java.util.Arrays.copyOfRange(words, 1, words.length));
            Map<String, Object> both = new LinkedHashMap<>();
            both.put("firstName", new BsonRegularExpression("^" + literal(words[0]), "i"));
            both.put("lastName", new BsonRegularExpression("^" + literal(rest), "i"));
            or.add(both);
        }
        Map<String, Object> teamQuery = new LinkedHashMap<>();
        teamQuery.put("name", like);
        teamQuery.put("isActive", true);
        List<Object> teamCoaches = new ArrayList<>();
        for (Document t : compat.find(mongo.getDb(), "Team", teamQuery, "coach", null, 0, 10)) {
            if (JsValues.truthy(t.get("coach"))) {
                teamCoaches.add(t.get("coach"));
            }
        }
        if (!teamCoaches.isEmpty()) {
            or.add(Map.of("_id", Map.of("$in", teamCoaches)));
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (Document c : compat.find(
                mongo.getDb(),
                "Coach",
                Map.of("$or", or),
                "+playerDefaultPassword",
                new Document("firstName", 1),
                0,
                10)) {
            out.add(coachCard(c, teamOf(Objects.requireNonNull(c.get("_id")))));
        }
        return out;
    }

    /** {@code findCoach(email)}: a returning coach by exact email, or null. */
    public @Nullable Map<String, Object> findCoach(@Nullable Object email) {
        String e = JsStrings.trim(JsValues.truthy(email) ? JsValues.string(email) : "")
                .toLowerCase(java.util.Locale.ROOT);
        Document coach = compat.findOne(mongo.getDb(), "Coach", Map.of("email", e), "+playerDefaultPassword");
        return coach == null ? null : coachCard(coach, teamOf(Objects.requireNonNull(coach.get("_id"))));
    }

    /** {@code createCoach(actor, body)}: registered as on the coach's own sign-up, with their default player password. */
    public Map<String, Object> createCoach(Principal actor, Map<String, Object> body) {
        Map<String, Object> data = new LinkedHashMap<>();
        for (String key : List.of("firstName", "lastName", "email", "phone", "password")) {
            copy(data, body, key);
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> user = (Map<String, Object>)
                Objects.requireNonNull(registrations.register(data, "coach").get("user"));
        Object id = Objects.requireNonNull(user.get("_id"));
        setDefaultPassword(id, body.get("playerDefaultPassword"), null);
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("email", user.get("email"));
        audit(actor, "WALK_IN_COACH_CREATED", "coach", id, details);
        return coachCard(coach(id, "+playerDefaultPassword"), null);
    }

    private void setDefaultPassword(Object coachId, @Nullable Object password, @Nullable Object phone) {
        Map<String, Object> set = new LinkedHashMap<>();
        set.put("playerDefaultPassword", encryption.encrypt(JsValues.string(password)));
        set.put("playerDefaultPasswordSetAt", new Date(clock.millis()));
        if (phone != null) {
            set.put("phone", phone);
        }
        compat.findOneAndUpdate(mongo.getDb(), "Coach", Map.of("_id", coachId), Map.of("$set", set));
    }

    /** {@code setCoachDefaultPassword(actor, coachId, { playerDefaultPassword, phone })}: a phone only if none yet. */
    public Map<String, Object> setCoachDefaultPassword(Principal actor, String coachId, Map<String, Object> body) {
        Document coach = coach(coachId, null);
        Object phone = body.get("phone");
        setDefaultPassword(
                coachId,
                body.get("playerDefaultPassword"),
                JsValues.truthy(phone) && !JsValues.truthy(coach.get("phone")) ? phone : null);
        audit(actor, "WALK_IN_COACH_DEFAULT_PASSWORD_SET", "coach", coachId, Map.of());
        return coachCard(coach(coachId, "+playerDefaultPassword"), teamOf(coachId));
    }

    /** {@code coachDefaultPassword(actor, coachId)}: the coach reads it at the desk; the reading is on record. */
    public Map<String, Object> coachDefaultPassword(Principal actor, String coachId) {
        coach(coachId, null);
        Map<String, Object> result = coachTeams.getDefaultPassword(coachId);
        audit(actor, "WALK_IN_DEFAULT_PASSWORD_VIEWED", "coach", coachId, Map.of());
        return result;
    }

    /** {@code ensureTeam(actor, coachId, { name, description })}: the coach's team, created when they have none. */
    public Map<String, Object> ensureTeam(Principal actor, String coachId, Map<String, Object> body) {
        coach(coachId, null);
        Document existing = teamOf(coachId);
        Map<String, Object> out = new LinkedHashMap<>();
        if (existing != null) {
            out.put("_id", existing.get("_id"));
            copy(out, existing, "name");
            out.put("created", false);
            return out;
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("name", body.get("name"));
        if (JsValues.truthy(body.get("description"))) {
            data.put("description", body.get("description"));
        }
        Map<String, Object> team = teams.coachCreateTeam(coachId, data);
        Object id = Objects.requireNonNull(team.get("_id"));
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("coach", coachId);
        audit(actor, "WALK_IN_TEAM_CREATED", "team", id, details);
        out.put("_id", id);
        copy(out, team, "name");
        out.put("created", true);
        return out;
    }

    // ---- the audit -------------------------------------------------------------------------------------------------

    /** {@code _audit(actor, action, resource, resourceId, details)}: a failed write is logged, never thrown. */
    void audit(Principal actor, String action, String resource, Object resourceId, Map<String, ?> details) {
        String type = "coach".equals(actor.userType())
                ? "coach"
                : CompetitionScope.isSuperAdmin(actor.user(), actor.userType()) ? "superadmin" : "admin";
        try {
            auditLogs.logAction(new AuditLogs.Entry(
                    Objects.requireNonNull(actor.id()), type, action, resource, JsValues.string(resourceId), details));
        } catch (RuntimeException e) {
            log.atError()
                    .addKeyValue("action", action)
                    .addKeyValue("error", e.getClass().getSimpleName())
                    .log("Could not write the walk-in audit log");
        }
    }
}
