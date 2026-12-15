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
        // undoFields: only a rename is undone from History
        corrections.registerUndo("team", (actor, id, values, reason) -> {
            if (!values.containsKey("name")) {
                throw ApiException.of(
                        ErrorCode.BUSINESS_RULE_VIOLATION, "Only a rename can be undone from History", Map.of());
            }
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("name", values.get("name"));
            body.put("reason", reason);
            return update(actor, id, body);
        });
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
        List<Document> page = teams.subList(0, Math.min(100, teams.size()));
        compat.populate(mongo.getDb(), "Team", page, "coach");
        List<Map<String, Object>> out = new ArrayList<>();
        for (Document t : page) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("_id", t.get("_id"));
            putDefined(row, "name", t);
            row.put("isActive", !Boolean.FALSE.equals(t.get("isActive")));
            if (t.get("coach") instanceof Document c) {
                Map<String, Object> card = new LinkedHashMap<>();
                card.put("_id", c.get("_id"));
                card.put("name", Corrections.personName(c));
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
        out.put("name", c != null ? Corrections.personName(c) : "Unknown coach");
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
            throw rule(Corrections.personName(next) + " already coaches " + teamName);
        }
        if (Boolean.FALSE.equals(next.get("isActive"))) {
            throw rule(Corrections.personName(next) + "'s account is deactivated");
        }
        Document taken = new Document("_id", new Document("$ne", teamOid))
                .append("coach", nextId)
                .append("name", team.get("name"));
        if (mongo.getDb().getCollection("teams").find(taken).first() != null) {
            throw conflict(Corrections.personName(next) + " already has a team called " + teamName);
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
        before.put("coach", previous != null ? Corrections.personName(previous) : null);
        before.put("coCoaches", list(team.get("coCoaches")).size());
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("coach", Corrections.personName(next));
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
        extra.put("coCoachName", Corrections.personName(removed));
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

    // ---- super-admin.routes.js /teams
    // --------------------------------------------------------------------------------

    /** user-projection.util.js {@code coachCard(coach)}. */
    private static @Nullable Map<String, Object> coachCard(@Nullable Document coach) {
        if (coach == null) {
            return null;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("_id", coach.get("_id"));
        out.put("firstName", JsValues.truthy(coach.get("firstName")) ? coach.get("firstName") : "");
        out.put("lastName", JsValues.truthy(coach.get("lastName")) ? coach.get("lastName") : "");
        out.put("name", personNameOrEmpty(coach));
        putDefined(out, "email", coach);
        return out;
    }

    /** user-projection.util.js {@code fullName(doc)}: first and last name, or "". */
    private static String personNameOrEmpty(Map<String, Object> p) {
        List<String> parts = new ArrayList<>();
        for (String k : List.of("firstName", "lastName")) {
            if (JsValues.truthy(p.get(k))) {
                parts.add(JsValues.string(p.get(k)));
            }
        }
        return String.join(" ", parts).trim();
    }

    /** Each team's {@code coach} looked up in one query (Mongoose's populate batches the same way). */
    private Map<String, Document> coachesOf(List<Document> teams) {
        List<Object> ids = new ArrayList<>();
        for (Document t : teams) {
            if (t.get("coach") != null) {
                ids.add(t.get("coach"));
            }
        }
        Map<String, Document> byId = new LinkedHashMap<>();
        for (Document c : compat.find(mongo.getDb(), "Coach", Map.of("_id", Map.of("$in", ids)), null)) {
            byId.put(JsValues.string(c.get("_id")), c);
        }
        return byId;
    }

    private @Nullable Document competition(Object id) {
        return compat.findOne(mongo.getDb(), "Competition", compat.notDeleted("Competition", Map.of("_id", id)), null);
    }

    private static boolean matches(Map<?, ?> p, @Nullable Object gender, @Nullable Object ageGroup) {
        return (!JsValues.truthy(gender) || Objects.equals(p.get("gender"), gender))
                && (!JsValues.truthy(ageGroup) || Objects.equals(p.get("ageGroup"), ageGroup));
    }

    /** {@code {...player, ageGroup, gender}} with the entry's values when it has them (enteredPlayerCard's rule). */
    private static @Nullable Object entered(@Nullable Map<?, ?> entry, Map<?, ?> player, String key) {
        Object own = entry == null ? null : entry.get(key);
        return JsValues.truthy(own) ? own : player.get(key);
    }

    /**
     * super-admin.service.js {@code getAllTeams({ gender, ageGroup, competition })}: with a meet, its active entries
     * (narrowed to those with a player of that gender and group) with the entered players; without one, every team,
     * newest first, with its roster.
     */
    public List<Map<String, Object>> allTeams(
            @Nullable Object gender, @Nullable Object ageGroup, @Nullable Object competitionId) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (JsValues.truthy(competitionId)) {
            Document comp = competition(Objects.requireNonNull(competitionId));
            if (comp == null || !JsValues.truthy(comp.get("registeredTeams"))) {
                return out;
            }
            List<Map<?, ?>> regs = new ArrayList<>();
            for (Object r : list(comp.get("registeredTeams"))) {
                Map<?, ?> rt = (Map<?, ?>) r;
                if (!JsValues.truthy(rt.get("isActive"))) {
                    continue;
                }
                if ((JsValues.truthy(gender) || JsValues.truthy(ageGroup))
                        && list(rt.get("players")).stream().noneMatch(p -> matches((Map<?, ?>) p, gender, ageGroup))) {
                    continue;
                }
                regs.add(rt);
            }
            List<Object> teamIds = new ArrayList<>();
            regs.forEach(rt -> teamIds.add(rt.get("team")));
            if (teamIds.isEmpty()) {
                return out;
            }
            List<Document> teams = compat.find(mongo.getDb(), "Team", Map.of("_id", Map.of("$in", teamIds)), null);
            Map<String, Document> coaches = coachesOf(teams);
            for (Document team : teams) {
                Map<?, ?> rt = regs.stream()
                        .filter(r -> same(r.get("team"), team.get("_id")))
                        .findFirst()
                        .orElseThrow();
                List<Object> playerIds = new ArrayList<>();
                list(rt.get("players")).forEach(p -> playerIds.add(((Map<?, ?>) p).get("player")));
                List<Object> players = new ArrayList<>();
                for (Document player : compat.find(
                        mongo.getDb(),
                        "Player",
                        compat.notDeleted("Player", Map.of("_id", Map.of("$in", playerIds))),
                        null)) {
                    Map<?, ?> entry = (Map<?, ?>) list(rt.get("players")).stream()
                            .filter(p -> same(((Map<?, ?>) p).get("player"), player.get("_id")))
                            .findFirst()
                            .orElse(null);
                    Map<String, Object> card = new LinkedHashMap<>();
                    card.put("_id", player.get("_id"));
                    putDefined(card, "firstName", player);
                    putDefined(card, "lastName", player);
                    putDefined(card, "email", player);
                    putIfPresent(card, "ageGroup", entered(entry, player, "ageGroup"));
                    putIfPresent(card, "gender", entered(entry, player, "gender"));
                    if (entry != null) {
                        putIfPresent(card, "apparatus", entry.get("apparatus"));
                    }
                    if (matches(card, gender, ageGroup)) {
                        players.add(card);
                    }
                }
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("_id", team.get("_id"));
                putDefined(row, "name", team);
                row.put("coach", coachCard(coaches.get(JsValues.string(team.get("coach")))));
                row.put("playerCount", players.size());
                row.put("players", players);
                putDefined(row, "description", team);
                putDefined(row, "isActive", team);
                putIfPresent(row, "isSubmitted", rt.get("isSubmitted"));
                putIfPresent(row, "paymentStatus", rt.get("paymentStatus"));
                putDefined(row, "createdAt", team);
                putDefined(row, "updatedAt", team);
                out.add(row);
            }
            return out;
        }
        List<Document> teams = compat.find(mongo.getDb(), "Team", Map.of(), null, new Document("createdAt", -1));
        Map<String, Document> coaches = coachesOf(teams);
        // groupPlayersByTeam: every roster in one query, grouped by team (old team or a level's)
        List<Object> teamIds = new ArrayList<>();
        teams.forEach(t -> teamIds.add(t.get("_id")));
        Map<String, List<Document>> byTeam = new LinkedHashMap<>();
        if (!teamIds.isEmpty()) {
            Map<String, Object> q = Map.of(
                    "$or",
                    List.of(Map.of("team", Map.of("$in", teamIds)), Map.of("levelTeams.team", Map.of("$in", teamIds))));
            java.util.Set<String> wanted = new java.util.HashSet<>();
            teamIds.forEach(id -> wanted.add(JsValues.string(id)));
            for (Document p : compat.find(mongo.getDb(), "Player", compat.notDeleted("Player", q), null)) {
                java.util.Set<String> keys = new java.util.LinkedHashSet<>();
                if (JsValues.truthy(p.get("team"))) {
                    keys.add(JsValues.string(p.get("team")));
                }
                for (Object e : list(p.get("levelTeams"))) {
                    Object t = ((Map<?, ?>) e).get("team");
                    if (JsValues.truthy(t)) {
                        keys.add(JsValues.string(t));
                    }
                }
                keys.retainAll(wanted);
                keys.forEach(
                        k -> byTeam.computeIfAbsent(k, x -> new ArrayList<>()).add(p));
            }
        }
        for (Document team : teams) {
            List<Object> players = new ArrayList<>();
            for (Document p : byTeam.getOrDefault(JsValues.string(team.get("_id")), List.of())) {
                Map<String, Object> card = new LinkedHashMap<>();
                card.put("_id", p.get("_id"));
                for (String k : List.of("firstName", "lastName", "email", "ageGroup", "gender")) {
                    putDefined(card, k, p);
                }
                players.add(card);
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("_id", team.get("_id"));
            putDefined(row, "name", team);
            row.put("coach", coachCard(coaches.get(JsValues.string(team.get("coach")))));
            row.put("playerCount", players.size());
            row.put("players", players);
            putDefined(row, "description", team);
            putDefined(row, "isActive", team);
            putDefined(row, "createdAt", team);
            putDefined(row, "updatedAt", team);
            out.add(row);
        }
        return out;
    }

    /** pagination.util.js {@code pageMeta(total, page, limit)}. */
    private static Map<String, Object> page(List<?> rows, int total, int page, int limit) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("teams", rows);
        out.put("total", total);
        out.put("page", page);
        out.put("pages", (int) Math.ceil((double) total / limit));
        return out;
    }

    /**
     * admin.service.js {@code getAllTeams(competitionId, filters, { page, limit })}: the meet's active entries (those
     * with a player of the category, when one is asked), the teams matching {@code nameFilters} newest first, one page
     * of them with their entered athletes (the category's only).
     */
    public Map<String, Object> adminTeams(
            Object competitionId,
            @Nullable Object gender,
            @Nullable Object ageGroup,
            Map<String, Object> nameFilters,
            int pageNo,
            int limit) {
        Document comp = competition(competitionId);
        if (comp == null || !JsValues.truthy(comp.get("registeredTeams"))) {
            Map<String, Object> none = page(List.of(), 0, pageNo, limit);
            none.put("pages", 0);
            return none;
        }
        boolean category = JsValues.truthy(gender) || JsValues.truthy(ageGroup);
        List<Map<?, ?>> regs = new ArrayList<>();
        for (Object r : list(comp.get("registeredTeams"))) {
            Map<?, ?> rt = (Map<?, ?>) r;
            if (JsValues.truthy(rt.get("isActive"))
                    && (!category
                            || list(rt.get("players")).stream()
                                    .anyMatch(p -> matches((Map<?, ?>) p, gender, ageGroup)))) {
                regs.add(rt);
            }
        }
        if (regs.isEmpty()) {
            Map<String, Object> none = page(List.of(), 0, pageNo, limit);
            none.put("pages", 0);
            return none;
        }
        List<Object> teamIds = new ArrayList<>();
        regs.forEach(rt -> teamIds.add(rt.get("team")));
        Map<String, Object> q = new LinkedHashMap<>();
        q.put("_id", new Document("$in", teamIds));
        q.putAll(nameFilters); // coachName too: a path Team has not, so it matches nothing (strictQuery off)
        List<Document> matching = new ArrayList<>();
        mongo.getDb()
                .getCollection("teams")
                .find(new Document(compat.notDeleted("Team", q)))
                .projection(new Document("_id", 1))
                .sort(new Document("createdAt", -1))
                .into(matching);
        int total = matching.size();
        int skip = (pageNo - 1) * limit;
        List<Object> pageIds = new ArrayList<>();
        for (int i = Math.max(skip, 0); i < Math.min(skip + limit, total); i++) {
            pageIds.add(matching.get(i).get("_id"));
        }
        if (pageIds.isEmpty()) {
            return page(List.of(), total, pageNo, limit);
        }
        List<Document> teams = compat.find(
                mongo.getDb(),
                "Team",
                compat.notDeleted("Team", Map.of("_id", Map.of("$in", pageIds))),
                null,
                new Document("createdAt", -1));
        Map<String, Document> coaches = coachesOf(teams);
        Map<String, Map<?, ?>> regByTeam = new LinkedHashMap<>();
        regs.forEach(rt -> regByTeam.put(JsValues.string(rt.get("team")), rt));
        List<Object> playerIds = new ArrayList<>();
        for (Document team : teams) {
            Map<?, ?> rt = regByTeam.get(JsValues.string(team.get("_id")));
            if (rt != null) {
                list(rt.get("players")).forEach(p -> playerIds.add(((Map<?, ?>) p).get("player")));
            }
        }
        Map<String, Document> playerById = new LinkedHashMap<>();
        if (!playerIds.isEmpty()) {
            for (Document p : compat.find(
                    mongo.getDb(),
                    "Player",
                    compat.notDeleted("Player", Map.of("_id", Map.of("$in", playerIds))),
                    null)) {
                playerById.put(JsValues.string(p.get("_id")), p);
            }
        }
        List<Object> rows = new ArrayList<>();
        for (Document team : teams) {
            Map<?, ?> rt = regByTeam.get(JsValues.string(team.get("_id")));
            List<Object> players = new ArrayList<>();
            for (Object e : rt == null ? List.of() : list(rt.get("players"))) {
                Map<?, ?> entry = (Map<?, ?>) e;
                Document player = playerById.get(JsValues.string(entry.get("player")));
                if (player == null) {
                    continue;
                }
                Map<String, Object> card = new LinkedHashMap<>(); // enteredPlayerCard
                card.put("_id", player.get("_id"));
                putDefined(card, "firstName", player);
                putDefined(card, "lastName", player);
                putDefined(card, "email", player);
                putIfPresent(card, "ageGroup", entered(entry, player, "ageGroup"));
                putIfPresent(card, "gender", entered(entry, player, "gender"));
                if (!category || matches(card, gender, ageGroup)) {
                    players.add(card);
                }
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("_id", team.get("_id"));
            putDefined(row, "name", team);
            row.put("coach", coachCard(coaches.get(JsValues.string(team.get("coach")))));
            row.put("playerCount", players.size());
            row.put("players", players);
            putDefined(row, "description", team);
            putDefined(row, "isActive", team);
            if (rt != null) {
                putIfPresent(row, "isSubmitted", rt.get("isSubmitted"));
                putIfPresent(row, "paymentStatus", rt.get("paymentStatus"));
            }
            putDefined(row, "createdAt", team);
            putDefined(row, "updatedAt", team);
            rows.add(row);
        }
        return page(rows, total, pageNo, limit);
    }

    /**
     * admin.service.js {@code approveTeam} / {@code rejectTeam}: the team (not deleted) updated through updateById.
     * Team has none of {@code status}, {@code approvedBy}, {@code rejectionReason}..., so the strict {@code $set} keeps
     * only {@code updatedAt}, and "already approved" never happens (F48). The TEAM_APPROVED / TEAM_REJECTED events
     * went to {@code competition_undefined} (Team has no competition), a room no client joins; not sent.
     */
    public Document review(String teamId, Map<String, Object> set) {
        if (compat.findOne(mongo.getDb(), "Team", compat.notDeleted("Team", Map.of("_id", teamId)), null) == null) {
            throw notFound("Team");
        }
        return Objects.requireNonNull(compat.findOneAndUpdate(
                mongo.getDb(), "Team", compat.notDeleted("Team", Map.of("_id", teamId)), Map.of("$set", set)));
    }

    /**
     * admin.service.js {@code getTeamDetails(teamId, { gender, ageGroup, competition })}: the team (deleted ones too)
     * with its roster (narrowed to a meet's entered players when one is named and found), whether it has a completed
     * payment, and its scores. Node queries scores by {@code team}, a path Score does not have, so they are always
     * empty; kept.
     */
    public Map<String, Object> teamDetails(
            String teamId, @Nullable Object gender, @Nullable Object ageGroup, @Nullable Object competitionId) {
        Document team = compat.findById(mongo.getDb(), "Team", teamId, null);
        if (team == null) {
            throw notFound("Team");
        }
        Document coach = team.get("coach") == null
                ? null
                : compat.findById(mongo.getDb(), "Coach", Objects.requireNonNull(team.get("coach")), null);
        List<Map<?, ?>> players = new ArrayList<>(compat.find(
                mongo.getDb(), "Player", compat.notDeleted("Player", TeamService.rosterFilter(teamId)), null));
        if (JsValues.truthy(competitionId)) {
            Document comp = competition(Objects.requireNonNull(competitionId));
            if (comp != null) {
                Map<?, ?> rt = (Map<?, ?>) list(comp.get("registeredTeams")).stream()
                        .filter(r ->
                                JsValues.string(((Map<?, ?>) r).get("team")).equals(teamId))
                        .findFirst()
                        .orElse(null);
                if (rt == null) {
                    players = new ArrayList<>();
                } else {
                    List<Map<?, ?>> entered = new ArrayList<>();
                    for (Map<?, ?> player : players) {
                        Map<?, ?> entry = (Map<?, ?>) list(rt.get("players")).stream()
                                .filter(p -> same(((Map<?, ?>) p).get("player"), player.get("_id")))
                                .findFirst()
                                .orElse(null);
                        if (entry == null) {
                            continue;
                        }
                        Map<String, Object> copy = new LinkedHashMap<>();
                        player.forEach((k, v) -> copy.put(String.valueOf(k), v));
                        copy.put("ageGroup", entered(entry, player, "ageGroup"));
                        copy.put("gender", entered(entry, player, "gender"));
                        entered.add(copy);
                    }
                    players = entered;
                }
            }
        }
        if (JsValues.truthy(gender) || JsValues.truthy(ageGroup)) {
            players.removeIf(p -> !matches(p, gender, ageGroup));
        }
        Map<String, Object> paid = new LinkedHashMap<>();
        paid.put("team", teamId);
        paid.put("paymentStatus", "completed");
        Document transaction =
                compat.findOne(mongo.getDb(), "Transaction", compat.notDeleted("Transaction", paid), null);
        List<Document> scores =
                compat.find(mongo.getDb(), "Score", compat.notDeleted("Score", Map.of("team", teamId)), null);
        List<Object> cards = new ArrayList<>();
        for (Map<?, ?> p : players) {
            Map<String, Object> card = new LinkedHashMap<>();
            card.put("_id", p.get("_id"));
            for (String k :
                    List.of("firstName", "lastName", "email", "ageGroup", "gender", "dateOfBirth", "isActive")) {
                putIfPresent(card, k, p.get(k));
            }
            cards.add(card);
        }
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("_id", team.get("_id"));
        putDefined(view, "name", team);
        view.put("coach", coachCard(coach));
        view.put("players", cards);
        view.put("playerCount", cards.size());
        putDefined(view, "description", team);
        putDefined(view, "isActive", team);
        putDefined(view, "createdAt", team);
        putDefined(view, "updatedAt", team);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("team", view);
        out.put("paymentStatus", transaction != null ? "paid" : "pending");
        out.put("transaction", transaction);
        out.put("scores", scores);
        return out;
    }

    /** super-admin.service.js {@code deleteTeam(teamId)}: hidden, with no check that it exists (Node answers 200). */
    public void hideTeam(String teamId) {
        compat.findOneAndUpdate(
                mongo.getDb(), "Team", Map.of("_id", teamId), Map.of("$set", Map.of("isActive", false)));
    }

    /** A JS property that is undefined is left out of the JSON; null and other values are kept. */
    private static void putIfPresent(Map<String, Object> out, String key, @Nullable Object value) {
        if (value != null) {
            out.put(key, value);
        }
    }
}
