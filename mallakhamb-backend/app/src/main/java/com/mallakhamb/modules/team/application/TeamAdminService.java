package com.mallakhamb.modules.team.application;

import com.mallakhamb.platform.access.CompetitionLock;
import com.mallakhamb.platform.audit.Corrections;
import com.mallakhamb.platform.error.ApiException;
import com.mallakhamb.platform.error.ErrorCode;
import com.mallakhamb.platform.json.JsStrings;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.mongo.MongooseCompat;
import com.mongodb.client.model.UpdateOptions;
import com.mongodb.client.result.UpdateResult;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.bson.BsonRegularExpression;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.jspecify.annotations.Nullable;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Service;

/**
 * team-admin.service.js {@code TeamAdminService}, the Super Admin's team tools: search, detail, rename, delete and
 * restore, change the main coach (every entry of the team in every meet follows it), remove a co-coach. Each change is
 * a correction. The rename's undo from History waits for the History route; transfers belong to registration.
 */
@Service
public class TeamAdminService {

    private final MongoTemplate mongo;
    private final MongooseCompat compat;
    private final Corrections corrections;
    private final Clock clock;

    public TeamAdminService(MongoTemplate mongo, MongooseCompat compat, Corrections corrections, Clock clock) {
        this.mongo = mongo;
        this.compat = compat;
        this.corrections = corrections;
        this.clock = clock;
    }

    private static ApiException invalid(String message) {
        return ApiException.of(ErrorCode.VALIDATION_ERROR, message, Map.of());
    }

    private static ApiException rule(String message) {
        return ApiException.of(ErrorCode.BUSINESS_RULE_VIOLATION, message, Map.of());
    }

    private static ApiException notFound(String what) {
        return ApiException.of(ErrorCode.NOT_FOUND, what + " not found", Map.of());
    }

    private static ApiException conflict(String message) {
        return ApiException.of(ErrorCode.CONFLICT, message, Map.of());
    }

    /** {@code same(a, b)}: the ids' strings are equal (both absent counts as equal, as in Node). */
    private static boolean same(@Nullable Object a, @Nullable Object b) {
        return Objects.equals(idOf(a), idOf(b));
    }

    private static @Nullable String idOf(@Nullable Object v) {
        Object id = v instanceof Map<?, ?> m && JsValues.truthy(m.get("_id")) ? m.get("_id") : v;
        return JsValues.truthy(id) ? JsValues.string(id) : null;
    }

    /** {@code personName(p)}: first and last name, else {@code name}, else "Unknown". */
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

    /** mongoose {@code isValidObjectId}: a 24-character hex string, an ObjectId or a number. */
    private static boolean validId(@Nullable Object v) {
        return v instanceof ObjectId
                || v instanceof Number
                || (v instanceof String s && s.length() == 24 && ObjectId.isValid(s));
    }

    private Document team(String teamId, boolean includeDeleted) {
        if (!validId(teamId)) {
            throw invalid("Invalid team id");
        }
        Document team = compat.findById(mongo.getDb(), "Team", teamId, null);
        if (team == null || (!includeDeleted && Boolean.FALSE.equals(team.get("isActive")))) {
            throw notFound("Team");
        }
        return team;
    }

    private Document coach(@Nullable Object coachId) {
        if (!validId(coachId)) {
            throw invalid("Invalid coach id");
        }
        Document coach = compat.findById(mongo.getDb(), "Coach", Objects.requireNonNull(coachId), null);
        if (coach == null) {
            throw notFound("Coach");
        }
        return coach;
    }

    private static List<?> list(@Nullable Object v) {
        return v instanceof List<?> l ? l : List.of();
    }

    private static void putDefined(Map<String, Object> out, String key, Map<?, ?> from) {
        if (from.containsKey(key)) {
            out.put(key, from.get(key));
        }
    }

    // ---- reading ---------------------------------------------------------------------------------------------------

    /** {@code search({ q, includeDeleted })}: teams by name or coach (name, email), by name, at most 100. */
    public List<Map<String, Object>> search(@Nullable Object q, @Nullable Object includeDeleted) {
        String text = JsStrings.trim(q == null ? "" : JsValues.string(q));
        text = text.length() > 60 ? text.substring(0, 60) : text;
        Map<String, Object> query = new LinkedHashMap<>();
        if (!text.isEmpty()) {
            BsonRegularExpression rx =
                    new BsonRegularExpression(text.replaceAll("[.*+?^${}()|\\[\\]\\\\]", "\\\\$0"), "i");
            List<Object> coachIds = new ArrayList<>();
            Document who = new Document(
                    "$or",
                    List.of(new Document("firstName", rx), new Document("lastName", rx), new Document("email", rx)));
            for (Document c : mongo.getDb().getCollection("coaches").find(who).projection(new Document("_id", 1))) {
                coachIds.add(c.get("_id"));
            }
            query.put("$or", List.of(Map.of("name", rx), Map.of("coach", Map.of("$in", coachIds))));
        }
        if ("false".equals(includeDeleted)) {
            query.put("isActive", Map.of("$ne", false));
        }
        List<Document> teams = compat.find(mongo.getDb(), "Team", query, null, new Document("name", 1));
        List<Map<String, Object>> out = new ArrayList<>();
        for (Document t : teams.subList(0, Math.min(100, teams.size()))) {
            compat.populate(mongo.getDb(), "Team", t, "coach");
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("_id", t.get("_id"));
            putDefined(row, "name", t);
            row.put("isActive", !Boolean.FALSE.equals(t.get("isActive")));
            if (t.get("coach") instanceof Document c) {
                Map<String, Object> card = new LinkedHashMap<>();
                card.put("_id", c.get("_id"));
                card.put("name", personName(c));
                putDefined(card, "email", c);
                row.put("coach", card);
            } else {
                row.put("coach", null);
            }
            row.put("coCoaches", list(t.get("coCoaches")).size());
            out.add(row);
        }
        return out;
    }

    /** {@code detail(teamId)}: the team (deleted ones too), its coaches, and every live meet it entered. */
    public Map<String, Object> detail(String teamId) {
        Document team = team(teamId, true);
        List<Object> coachIds = new ArrayList<>();
        if (JsValues.truthy(team.get("coach"))) {
            coachIds.add(team.get("coach"));
        }
        for (Object c : list(team.get("coCoaches"))) {
            if (JsValues.truthy(c)) {
                coachIds.add(c);
            }
        }
        Map<String, Document> byId = new LinkedHashMap<>();
        for (Document c : mongo.getDb()
                .getCollection("coaches")
                .find(new Document("_id", new Document("$in", coachIds)))
                .projection(new Document("firstName", 1)
                        .append("lastName", 1)
                        .append("email", 1)
                        .append("team", 1))) {
            byId.put(JsValues.string(c.get("_id")), c);
        }
        Document filter =
                new Document("registeredTeams.team", team.get("_id")).append("isDeleted", new Document("$ne", true));
        Document projection = new Document("name", 1)
                .append("level", 1)
                .append("endDate", 1)
                .append("startDate", 1)
                .append("registeredTeams.$", 1);
        Instant now = clock.instant();
        List<Object> competitions = new ArrayList<>();
        for (Document m : mongo.getDb()
                .getCollection("competitions")
                .find(filter)
                .projection(projection)
                .sort(new Document("startDate", -1))) {
            Map<?, ?> reg = list(m.get("registeredTeams")).isEmpty()
                    ? Map.of()
                    : (Map<?, ?>) list(m.get("registeredTeams")).get(0);
            Instant locksAt = CompetitionLock.lockInstant(m.get("endDate"));
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("_id", m.get("_id"));
            putDefined(row, "name", m);
            putDefined(row, "level", m);
            row.put("finished", locksAt != null && now.isAfter(locksAt));
            row.put("isSubmitted", JsValues.truthy(reg.get("isSubmitted")));
            row.put("paymentStatus", JsValues.truthy(reg.get("paymentStatus")) ? reg.get("paymentStatus") : null);
            row.put("players", list(reg.get("players")).size());
            competitions.add(row);
        }
        List<Object> coCoaches = new ArrayList<>();
        for (Object c : list(team.get("coCoaches"))) {
            coCoaches.add(card(c, byId));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("_id", team.get("_id"));
        putDefined(out, "name", team);
        out.put("isActive", !Boolean.FALSE.equals(team.get("isActive")));
        out.put("coach", JsValues.truthy(team.get("coach")) ? card(team.get("coach"), byId) : null);
        out.put("coCoaches", coCoaches);
        out.put("competitions", competitions);
        return out;
    }

    private static Map<String, Object> card(@Nullable Object id, Map<String, Document> byId) {
        Document c = byId.get(JsValues.string(id));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("_id", c != null ? c.get("_id") : id);
        out.put("name", c != null ? personName(c) : "Unknown coach");
        if (c == null) {
            out.put("email", null);
        } else {
            putDefined(out, "email", c);
        }
        return out;
    }

    // ---- rename / delete / restore ---------------------------------------------------------------------------------

    /** {@code update(actor, teamId, { name, reason })}: a rename, unique per coach; then the detail. */
    public Map<String, Object> update(Corrections.Actor actor, String teamId, Map<String, Object> body) {
        String why = Corrections.requireReason(body.get("reason"));
        Document team = team(teamId, false);
        Object name = body.get("name");
        String next = JsStrings.trim(JsValues.truthy(name) ? JsValues.string(name) : "");
        if (next.length() < 2) {
            throw invalid("Team name must be at least 2 characters");
        }
        if (next.equals(team.get("name"))) {
            throw invalid("Nothing to change");
        }
        Document taken = new Document("_id", new Document("$ne", team.get("_id")))
                .append("coach", team.get("coach"))
                .append("name", next);
        if (mongo.getDb().getCollection("teams").find(taken).first() != null) {
            throw conflict("This coach already has a team with that name");
        }
        Object id = Objects.requireNonNull(team.get("_id"));
        compat.updateOne(mongo.getDb(), "Team", Map.of("_id", id), Map.of("$set", Map.of("name", next)), false);
        Map<String, Object> before = new LinkedHashMap<>();
        before.put("name", team.get("name"));
        corrections.record(
                actor, "team", id, "TEAM_UPDATED", next, why, before, Map.of("name", next), null, true, null, Map.of());
        return detail(JsValues.string(id));
    }

    /** {@code setDeleted(actor, teamId, { deleted, reason })}: hide or bring back a team; then the detail. */
    public Map<String, Object> setDeleted(
            Corrections.Actor actor, String teamId, boolean deleted, @Nullable Object reason) {
        String why = Corrections.requireReason(reason);
        Document team = team(teamId, true);
        boolean active = !deleted;
        if (!Boolean.FALSE.equals(team.get("isActive")) == active) {
            throw rule(active ? "This team is not deleted" : "This team is already deleted");
        }
        Object id = Objects.requireNonNull(team.get("_id"));
        compat.updateOne(mongo.getDb(), "Team", Map.of("_id", id), Map.of("$set", Map.of("isActive", active)), false);
        corrections.record(
                actor,
                "team",
                id,
                active ? "TEAM_RESTORED" : "TEAM_DELETED",
                team.get("name") instanceof String n ? n : null,
                why,
                null,
                Map.of());
        return detail(JsValues.string(id));
    }

    // ---- change coach / co-coaches ---------------------------------------------------------------------------------

    /**
     * {@code changeCoach(actor, teamId, { coachId, oldCoach, reason })}: the new main coach takes the team and every
     * entry it has in every meet; the old coach stays as co-coach ({@code cocoach}, the default) or goes
     * ({@code remove}); the old coach's open paper-form drafts for those meets move too; both coaches' Coach.team are
     * kept true. Then the detail.
     */
    public Map<String, Object> changeCoach(Corrections.Actor actor, String teamId, Map<String, Object> body) {
        String why = Corrections.requireReason(body.get("reason"));
        Object oldCoach = body.containsKey("oldCoach") ? body.get("oldCoach") : "cocoach";
        if (!"cocoach".equals(oldCoach) && !"remove".equals(oldCoach)) {
            throw invalid("Choose whether the old coach stays as co-coach or is removed");
        }
        Document team = team(teamId, false);
        Document next = coach(body.get("coachId"));
        Object teamOid = Objects.requireNonNull(team.get("_id"));
        Object nextId = Objects.requireNonNull(next.get("_id"));
        String teamName = JsValues.string(team.get("name"));
        if (same(team.get("coach"), nextId)) {
            throw rule(personName(next) + " already coaches " + teamName);
        }
        if (Boolean.FALSE.equals(next.get("isActive"))) {
            throw rule(personName(next) + "'s account is deactivated");
        }
        Document taken = new Document("_id", new Document("$ne", teamOid))
                .append("coach", nextId)
                .append("name", team.get("name"));
        if (mongo.getDb().getCollection("teams").find(taken).first() != null) {
            throw conflict(personName(next) + " already has a team called " + teamName);
        }
        Document previous = JsValues.truthy(team.get("coach"))
                ? compat.findById(mongo.getDb(), "Coach", Objects.requireNonNull(team.get("coach")), null)
                : null;

        List<Object> coCoaches = new ArrayList<>();
        for (Object c : list(team.get("coCoaches"))) {
            if (!same(c, nextId) && !same(c, team.get("coach"))) {
                coCoaches.add(c);
            }
        }
        if ("cocoach".equals(oldCoach) && JsValues.truthy(team.get("coach"))) {
            coCoaches.add(team.get("coach"));
        }
        Map<String, Object> set = new LinkedHashMap<>();
        set.put("coach", nextId);
        set.put("coCoaches", coCoaches);
        compat.updateOne(mongo.getDb(), "Team", Map.of("_id", teamOid), Map.of("$set", set), false);

        // every entry of this team, in every meet (deleted ones too), by team through arrayFilters
        Date now = new Date(clock.millis());
        Document inMeets = new Document("registeredTeams.team", teamOid);
        UpdateResult moved = mongo.getDb()
                .getCollection("competitions")
                .updateMany(
                        inMeets,
                        new Document(
                                "$set", new Document("registeredTeams.$[r].coach", nextId).append("updatedAt", now)),
                        new UpdateOptions().arrayFilters(List.of(new Document("r.team", teamOid))));
        List<Object> meetIds = new ArrayList<>();
        for (Document m :
                mongo.getDb().getCollection("competitions").find(inMeets).projection(new Document("_id", 1))) {
            meetIds.add(m.get("_id"));
        }
        if (previous != null && !meetIds.isEmpty()) {
            mongo.getDb()
                    .getCollection("walkinregistrations")
                    .updateMany(
                            new Document("coach", previous.get("_id"))
                                    .append("competition", new Document("$in", meetIds))
                                    .append("status", new Document("$in", List.of("draft", "submitted"))),
                            new Document("$set", new Document("coach", nextId).append("updatedAt", now)));
        }

        if (!JsValues.truthy(next.get("team"))) {
            compat.updateOne(
                    mongo.getDb(), "Coach", Map.of("_id", nextId), Map.of("$set", Map.of("team", teamOid)), false);
        }
        if (previous != null && same(previous.get("team"), teamOid)) {
            Document other = mongo.getDb()
                    .getCollection("teams")
                    .find(new Document("coach", previous.get("_id")).append("isActive", new Document("$ne", false)))
                    .projection(new Document("_id", 1))
                    .first();
            Map<String, Object> rebind = new LinkedHashMap<>();
            rebind.put("team", other != null ? other.get("_id") : null);
            compat.updateOne(
                    mongo.getDb(),
                    "Coach",
                    Map.of("_id", Objects.requireNonNull(previous.get("_id"))),
                    Map.of("$set", rebind),
                    false);
        }

        Map<String, Object> before = new LinkedHashMap<>();
        before.put("coach", previous != null ? personName(previous) : null);
        before.put("coCoaches", list(team.get("coCoaches")).size());
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("coach", personName(next));
        after.put("coCoaches", coCoaches.size());
        Map<String, Object> extra = new LinkedHashMap<>();
        extra.put("oldCoach", previous != null ? JsValues.string(previous.get("_id")) : null);
        extra.put("newCoach", JsValues.string(nextId));
        extra.put("oldCoachKept", "cocoach".equals(oldCoach));
        extra.put("competitions", (int) moved.getModifiedCount()); // a JS number: Int32 in BSON
        corrections.record(
                actor, "team", teamOid, "TEAM_COACH_CHANGED", teamName, why, before, after, null, false, null, extra);
        return detail(JsValues.string(teamOid));
    }

    /** {@code removeCoCoach(actor, teamId, coCoachId, { reason })}, the Super Admin's: then the detail. */
    public Map<String, Object> removeCoCoach(
            Corrections.Actor actor, String teamId, String coCoachId, @Nullable Object reason) {
        Document team = team(teamId, false);
        String why = Corrections.requireReason(reason);
        if (list(team.get("coCoaches")).stream().noneMatch(c -> same(c, coCoachId))) {
            throw notFound("Co-coach");
        }
        Object id = Objects.requireNonNull(team.get("_id"));
        ObjectId coCoach = new ObjectId(coCoachId);
        compat.updateOne(
                mongo.getDb(), "Team", Map.of("_id", id), Map.of("$pull", Map.of("coCoaches", coCoach)), false);
        Document removed = compat.findById(mongo.getDb(), "Coach", coCoach, null);
        Map<String, Object> extra = new LinkedHashMap<>();
        extra.put("coCoach", coCoachId);
        extra.put("coCoachName", personName(removed));
        extra.put("byCoach", false);
        corrections.record(
                actor,
                "team",
                id,
                "TEAM_COCOACH_REMOVED",
                team.get("name") instanceof String n ? n : null,
                why,
                null,
                extra);
        return detail(JsValues.string(id));
    }
}
