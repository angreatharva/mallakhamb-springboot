package com.mallakhamb.modules.team.application;

import com.mallakhamb.engines.eligibility.Eligibility;
import com.mallakhamb.engines.js.Js;
import com.mallakhamb.engines.rulebook.RulebookRegistry;
import com.mallakhamb.engines.runningorder.RunningOrder;
import com.mallakhamb.engines.scoring.Scoring;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.mongo.MongooseCompat;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.jspecify.annotations.Nullable;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Service;

/**
 * admin.service.js {@code getSubmittedTeams(competitionId, filters)}: a meet's submitted, active entries in a
 * category (competition.repository.js {@code findSubmittedRegistrations}), each athlete with the scoring state the
 * judge dashboard reads, worked out from the category's score documents.
 */
@Service
public class SubmittedTeams {

    /** The four filters, each as the query gave it when truthy, else null. */
    public record Filters(
            @Nullable Object gender,
            @Nullable Object ageGroup,
            @Nullable Object competitionType,
            @Nullable Object apparatus) {}

    private static final String SCORE_SELECT = "teamId isLocked playerScores.playerId playerScores.isFinalized"
            + " playerScores.isAbsent playerScores.finalizedAt playerScores.finalScore playerScores.averageMarks"
            + " playerScores.deduction playerScores.otherDeduction playerScores.judgeScores playerScores.panelSize"
            + " playerScores.judgeSlips.judgeRole";

    private final MongoTemplate mongo;
    private final MongooseCompat compat;
    private final RulebookRegistry rulebooks;

    public SubmittedTeams(MongoTemplate mongo, MongooseCompat compat, RulebookRegistry rulebooks) {
        this.mongo = mongo;
        this.compat = compat;
        this.rulebooks = rulebooks;
    }

    /** {@code convertToObjectId}: a 24-hex id as an ObjectId; shortcut: other shapes stay as given and match nothing. */
    private static @Nullable Object oid(@Nullable Object id) {
        return id instanceof String s && s.length() == 24 && ObjectId.isValid(s) ? new ObjectId(s) : id;
    }

    private static List<?> list(@Nullable Object v) {
        return v instanceof List<?> l ? l : List.of();
    }

    private static boolean allAges(@Nullable Object ageGroup) {
        return Eligibility.ALL_AGES.equals(ageGroup);
    }

    /** category.util.js {@code ageMatches(entryAgeGroup, categoryAgeGroup)}. */
    private static boolean ageMatches(@Nullable Object entry, @Nullable Object category) {
        return !JsValues.truthy(category) || allAges(category) || Objects.equals(entry, category);
    }

    /**
     * competition.repository.js {@code findSubmittedRegistrations}: the entries (submitted, not inactive), their squads
     * narrowed to the category, then teams, players and coaches read in three {@code $in} queries and stitched in.
     */
    private List<Document> registrations(@Nullable Object competitionId, Filters f) {
        return registrations(competitionId, f, null);
    }

    /** {@code findSubmittedRegistrations(competitionId, { gender, ageGroup, teamId })}, as scoring reads it. */
    public List<Document> registrations(
            @Nullable Object competitionId,
            @Nullable Object gender,
            @Nullable Object ageGroup,
            @Nullable Object teamId) {
        return registrations(competitionId, new Filters(gender, ageGroup, null, null), teamId);
    }

    private List<Document> registrations(@Nullable Object competitionId, Filters f, @Nullable Object teamId) {
        List<Document> pipeline = new ArrayList<>();
        pipeline.add(new Document(
                "$match", new Document("_id", oid(competitionId)).append("isDeleted", new Document("$ne", true))));
        pipeline.add(new Document("$unwind", "$registeredTeams"));
        pipeline.add(new Document("$replaceRoot", new Document("newRoot", "$registeredTeams")));
        pipeline.add(new Document(
                "$match", new Document("isSubmitted", true).append("isActive", new Document("$ne", false))));
        if (JsValues.truthy(teamId)) {
            pipeline.add(new Document("$match", new Document("team", oid(teamId))));
        }
        boolean byAge = JsValues.truthy(f.ageGroup()) && !allAges(f.ageGroup());
        if (JsValues.truthy(f.gender()) || byAge) {
            List<Document> and = new ArrayList<>();
            if (JsValues.truthy(f.gender())) {
                and.add(new Document("$eq", List.of("$$p.gender", f.gender())));
            }
            if (byAge) {
                and.add(new Document("$eq", List.of("$$p.ageGroup", f.ageGroup())));
            }
            pipeline.add(new Document(
                    "$addFields",
                    new Document(
                            "players",
                            new Document(
                                    "$filter",
                                    new Document("input", "$players")
                                            .append("as", "p")
                                            .append("cond", new Document("$and", and))))));
            pipeline.add(new Document("$match", new Document("players.0", new Document("$exists", true))));
        }
        List<Document> rows = new ArrayList<>();
        mongo.getDb()
                .getCollection(compat.model("Competition").collection())
                .aggregate(pipeline)
                .into(rows);
        if (rows.isEmpty()) {
            return rows;
        }
        Set<String> teamIds = new LinkedHashSet<>();
        Set<String> coachIds = new LinkedHashSet<>();
        Set<String> playerIds = new LinkedHashSet<>();
        for (Document row : rows) {
            addId(teamIds, row.get("team"));
            addId(coachIds, row.get("coach"));
            list(row.get("players")).forEach(p -> addId(playerIds, JsValues.get(p, "player")));
        }
        Map<String, Document> teamById = byId(
                "teams",
                teamIds,
                new Document("name", 1)
                        .append("coach", 1)
                        .append("description", 1)
                        .append("isActive", 1));
        Map<String, Document> playerById = byId("players", playerIds, projection(TeamService.PLAYER_FIELDS));
        teamById.values().forEach(t -> addId(coachIds, t.get("coach")));
        Map<String, Document> coachById = byId("coaches", coachIds, projection(TeamService.COACH_FIELDS));
        for (Document row : rows) {
            Document team = teamById.get(JsValues.string(row.get("team")));
            if (team != null) {
                Document copy = new Document(team);
                Document coach = coachById.get(JsValues.string(team.get("coach")));
                if (coach != null) {
                    copy.put("coach", coach);
                }
                row.put("team", copy);
            }
            if (row.containsKey("coach")) {
                Document coach = coachById.get(JsValues.string(row.get("coach")));
                if (coach != null) {
                    row.put("coach", coach);
                }
            }
            List<Object> players = new ArrayList<>();
            for (Object e : list(row.get("players"))) {
                Document entry = new Document(castMap(e));
                Document player = playerById.get(JsValues.string(entry.get("player")));
                if (player != null) {
                    entry.put("player", player);
                }
                players.add(entry);
            }
            row.put("players", players);
        }
        return rows;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> castMap(Object o) {
        return (Map<String, Object>) o;
    }

    private static void addId(Set<String> ids, @Nullable Object v) {
        if (JsValues.truthy(v)) {
            ids.add(JsValues.string(v));
        }
    }

    /** toMongoProjection: the allow-list less {@code _id} (and the composed {@code name}). */
    private static Document projection(List<String> fields) {
        Document p = new Document();
        fields.stream().filter(f -> !f.equals("_id") && !f.equals("name")).forEach(f -> p.put(f, 1));
        return p;
    }

    private Map<String, Document> byId(String collection, Set<String> ids, Document projection) {
        Map<String, Document> out = new HashMap<>();
        if (ids.isEmpty()) {
            return out;
        }
        List<Object> in = new ArrayList<>();
        ids.forEach(id -> in.add(oid(id)));
        mongo.getDb()
                .getCollection(collection)
                .find(new Document("_id", new Document("$in", in)))
                .projection(projection)
                .forEach(d -> out.put(JsValues.string(d.get("_id")), d));
        return out;
    }

    /** The team-level filter: a team stays when any athlete matches the category and apparatus. */
    private static boolean anyMatches(Map<?, ?> registration, Filters f) {
        String type = JsValues.truthy(f.competitionType()) ? JsValues.string(f.competitionType()) : null;
        for (Object e : list(registration.get("players"))) {
            boolean gender = !JsValues.truthy(f.gender()) || Objects.equals(JsValues.get(e, "gender"), f.gender());
            boolean age = ageMatches(JsValues.get(e, "ageGroup"), f.ageGroup());
            List<String> apparatus = Eligibility.apparatusList(JsValues.get(e, "apparatus"), type);
            boolean onApparatus = true;
            if (type != null && JsValues.truthy(f.apparatus())) {
                onApparatus = apparatus.contains(f.apparatus());
            } else if (type != null) {
                onApparatus = !apparatus.isEmpty();
            } else if (JsValues.truthy(f.apparatus())) {
                onApparatus = apparatus.contains(f.apparatus());
            }
            if (gender && age && onApparatus) {
                return true;
            }
        }
        return false;
    }

    /** {@code Number(v) || 0}. */
    private static double numberOr0(@Nullable Object v) {
        double d = Js.toNumber(v);
        return Double.isNaN(d) ? 0 : d;
    }

    private static boolean isZero(@Nullable Object v) {
        return v instanceof Number n && n.doubleValue() == 0;
    }

    /** The final to show: the stored one, else the average less deductions, else the slips' average less them. */
    private @Nullable Object resolvedFinal(Map<?, ?> ps) {
        Object stored = ps.get("finalScore");
        Object resolved = stored instanceof Number ? stored : null;
        if ((resolved == null || isZero(resolved)) && Js.greaterThan(Js.get(ps, "averageMarks"), 0.0)) {
            resolved = afterDeductions(Js.toNumber(ps.get("averageMarks")), ps);
        }
        if ((resolved == null || isZero(resolved)) && Js.truthy(Js.get(ps, "judgeScores"))) {
            Map<String, Object> recomputed = Scoring.calculateIndividualScore(
                    rulebooks.current(), Js.get(ps, "judgeScores"), Js.get(ps, "panelSize"));
            if (Js.greaterThan(recomputed.get("averageMarks"), 0.0)) {
                resolved = afterDeductions(Js.toNumber(recomputed.get("averageMarks")), ps);
            }
        }
        return resolved;
    }

    /** {@code Math.max(0, average - (Number(deduction) || 0) - (Number(otherDeduction) || 0))}. */
    private static double afterDeductions(double average, Map<?, ?> ps) {
        return Math.max(0, average - numberOr0(Js.get(ps, "deduction")) - numberOr0(Js.get(ps, "otherDeduction")));
    }

    private static boolean scored(Map<?, ?> ps) {
        if (Js.truthy(Js.get(ps, "isFinalized"))) {
            return true;
        }
        if (Js.truthy(Js.get(ps, "judgeScores")) && ps.get("judgeScores") instanceof Map<?, ?> marks) {
            for (Object v : marks.values()) {
                if (Js.toNumber(v) > 0) {
                    return true;
                }
            }
        }
        return Js.truthy(Js.get(ps, "judgeSlips"))
                && !list(ps.get("judgeSlips")).isEmpty();
    }

    /** {@code getSubmittedTeams(competitionId, filters)}. */
    public List<Map<String, Object>> submitted(@Nullable Object competitionId, Filters f) {
        List<Document> registrations = registrations(competitionId, f);
        boolean anyFilter = JsValues.truthy(f.gender())
                || JsValues.truthy(f.ageGroup())
                || JsValues.truthy(f.competitionType())
                || JsValues.truthy(f.apparatus());
        List<Document> submitted = new ArrayList<>();
        for (Document r : registrations) {
            if (!anyFilter || anyMatches(r, f)) {
                submitted.add(r);
            }
        }
        Map<String, Object> scoreQuery = new LinkedHashMap<>();
        scoreQuery.put("competition", oid(competitionId));
        if (JsValues.truthy(f.gender())) {
            scoreQuery.put("gender", f.gender());
        }
        if (JsValues.truthy(f.ageGroup())) {
            scoreQuery.put("ageGroup", f.ageGroup());
        }
        if (JsValues.truthy(f.competitionType())) {
            scoreQuery.put("competitionType", RunningOrder.toCompetitionTypeDisplay(f.competitionType()));
        }
        Map<String, Map<String, Object>> finalizedBy = new HashMap<>();
        Set<String> scoredBy = new java.util.HashSet<>();
        for (Document doc : compat.find(mongo.getDb(), "Score", compat.notDeleted("Score", scoreQuery), SCORE_SELECT)) {
            Object teamId = doc.get("teamId");
            String teamKey = teamId == null ? "undefined" : JsValues.string(teamId);
            for (Object o : list(doc.get("playerScores"))) {
                Map<?, ?> ps = (Map<?, ?>) o;
                if (!JsValues.truthy(ps.get("playerId"))) {
                    continue;
                }
                String key = teamKey + ":" + JsValues.string(ps.get("playerId"));
                Object resolved = resolvedFinal(ps);
                if (Js.truthy(Js.get(ps, "isFinalized")) || Js.truthy(Js.get(doc, "isLocked"))) {
                    boolean absent = Js.truthy(Js.get(ps, "isAbsent"));
                    Map<String, Object> state = new HashMap<>();
                    state.put("isAbsent", absent);
                    state.put("finalScore", absent ? (Object) 0 : resolved);
                    finalizedBy.put(key, state);
                }
                if (scored(ps)) {
                    scoredBy.add(key);
                }
            }
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (Document reg : submitted) {
            Object team = reg.get("team");
            Map<String, Object> row = new LinkedHashMap<>();
            Object teamIdValue = null;
            if (team instanceof ObjectId id) { // a bare ObjectId's `_id` is itself
                teamIdValue = id;
                row.put("_id", id);
            } else if (team instanceof Map<?, ?> t) {
                teamIdValue = t.get("_id");
                if (t.containsKey("_id")) {
                    row.put("_id", t.get("_id"));
                }
                if (t.containsKey("name")) {
                    row.put("name", t.get("name"));
                }
            }
            Object coach = reg.get("coach");
            Object teamCoach = team instanceof Map<?, ?> t ? t.get("coach") : null;
            Object chosen = JsValues.truthy(JsValues.get(coach, "firstName"))
                    ? coach
                    : JsValues.truthy(JsValues.get(teamCoach, "firstName")) ? teamCoach : coach;
            Object projected = TeamService.projectFields(chosen, TeamService.COACH_FIELDS);
            if (projected != null) {
                row.put("coach", projected);
            }
            for (String k : List.of("isSubmitted", "submittedAt", "paymentVerifiedAt", "paymentStatus")) {
                if (reg.containsKey(k)) {
                    row.put(k, reg.get(k));
                }
            }
            String teamKey = teamIdValue == null ? "undefined" : JsValues.string(teamIdValue);
            List<Object> players = new ArrayList<>();
            for (Object e : list(reg.get("players"))) {
                Map<?, ?> entry = (Map<?, ?>) e;
                if (JsValues.truthy(f.gender()) && !Objects.equals(entry.get("gender"), f.gender())) {
                    continue;
                }
                if (!ageMatches(entry.get("ageGroup"), f.ageGroup())
                        || !Eligibility.entryInCompetition(entry, f.competitionType(), null)) {
                    continue;
                }
                Object playerData = TeamService.projectFields(entry.get("player"), TeamService.PLAYER_FIELDS);
                Object pid = playerData instanceof Map<?, ?> m
                        ? m.get("_id")
                        : playerData instanceof ObjectId ? playerData : null;
                String key = teamKey + ":" + (pid == null ? "undefined" : JsValues.string(pid));
                Map<String, Object> finalized = finalizedBy.get(key);
                Map<String, Object> card = new LinkedHashMap<>();
                card.put("player", playerData);
                for (String k : List.of("ageGroup", "gender", "apparatus")) {
                    if (entry.containsKey(k)) {
                        card.put(k, entry.get(k));
                    }
                }
                card.put("isFinalized", finalized != null);
                card.put("isAbsent", finalized != null && Boolean.TRUE.equals(finalized.get("isAbsent")));
                card.put("finalScore", finalized == null ? null : finalized.get("finalScore"));
                card.put("hasScore", scoredBy.contains(key));
                players.add(card);
            }
            row.put("players", players);
            out.add(row);
        }
        return out;
    }
}
