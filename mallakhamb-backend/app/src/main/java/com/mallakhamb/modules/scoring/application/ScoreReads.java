package com.mallakhamb.modules.scoring.application;

import com.mallakhamb.engines.js.Js;
import com.mallakhamb.engines.js.JsSort;
import com.mallakhamb.engines.rulebook.Rulebook;
import com.mallakhamb.engines.rulebook.RulebookRegistry;
import com.mallakhamb.engines.runningorder.RunningOrder;
import com.mallakhamb.modules.team.application.SubmittedTeams;
import com.mallakhamb.modules.team.application.TeamService;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.mongo.MongooseCompat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.jspecify.annotations.Nullable;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Service;

/** scoring.service.js {@code getTeamScores} and {@code getIndividualScores}: the scoring sheets and results boards. */
@Service
public class ScoreReads {

    private final MongoTemplate mongo;
    private final MongooseCompat compat;
    private final SubmittedTeams submitted;
    private final RulebookRegistry rulebooks;

    public ScoreReads(
            MongoTemplate mongo, MongooseCompat compat, SubmittedTeams submitted, RulebookRegistry rulebooks) {
        this.mongo = mongo;
        this.compat = compat;
        this.submitted = submitted;
        this.rulebooks = rulebooks;
    }

    /** {@code getTeamScores(competitionId, ageGroup, gender, competitionType, apparatus, teamId)}. */
    public List<Map<String, Object>> teamScores(
            @Nullable Object competitionId,
            @Nullable Object ageGroup,
            @Nullable Object gender,
            @Nullable Object competitionType,
            @Nullable Object apparatus,
            @Nullable Object teamId) {
        List<Document> teams = submitted.registrations(
                competitionId, truthyOrNull(gender), truthyOrNull(ageGroup), truthyOrNull(teamId));
        List<Object> teamIds = new ArrayList<>();
        teams.forEach(t -> teamIds.add(idOf(t.get("team"))));
        Map<String, Object> q = new LinkedHashMap<>();
        q.put("competition", competitionId);
        q.put("teamId", Map.of("$in", teamIds));
        if (JsValues.truthy(gender)) {
            q.put("gender", gender);
        }
        if (JsValues.truthy(ageGroup)) {
            q.put("ageGroup", ageGroup);
        }
        if (JsValues.truthy(competitionType)) {
            q.put("competitionType", RunningOrder.toCompetitionTypeDisplay(competitionType));
        }
        List<Document> scores = teamIds.isEmpty()
                ? List.of()
                : compat.find(mongo.getDb(), "Score", compat.notDeleted("Score", q), null);
        Map<String, List<Document>> byTeam = new LinkedHashMap<>();
        for (Document s : scores) {
            if (s.get("teamId") != null) {
                byTeam.computeIfAbsent(JsValues.string(s.get("teamId")), k -> new ArrayList<>())
                        .add(s);
            }
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (Document reg : teams) {
            Object team = reg.get("team");
            Object id = idOf(team);
            List<Document> own = byTeam.getOrDefault(id == null ? "undefined" : JsValues.string(id), List.of());
            List<Object> playerScores = new ArrayList<>();
            for (Document s : own) {
                playerScores.addAll(list(s.get("playerScores")));
            }
            if (JsValues.truthy(apparatus)) {
                playerScores.removeIf(ps -> !Js.strictEquals(JsValues.get(ps, "apparatus"), apparatus));
            }
            double total = 0;
            for (Object ps : playerScores) {
                Object f = JsValues.get(ps, "finalScore");
                total += JsValues.truthy(f) ? Js.toNumber(f) : 0;
            }
            List<Document> sorted = new ArrayList<>(own);
            JsSort.sort(sorted, (a, b) -> time(b) - time(a));
            Document latest = sorted.isEmpty() ? null : sorted.get(0);

            Map<String, Object> row = new LinkedHashMap<>();
            putDefined(row, "_id", id);
            putDefined(row, "name", team instanceof Map<?, ?> t ? t.get("name") : null);
            putDefined(row, "coach", TeamService.projectFields(reg.get("coach"), TeamService.COACH_FIELDS));
            List<Object> players = new ArrayList<>();
            for (Object o : list(reg.get("players"))) {
                Map<?, ?> entry = (Map<?, ?>) o;
                Object data = TeamService.projectFields(entry.get("player"), TeamService.PLAYER_FIELDS);
                Map<String, Object> p = new LinkedHashMap<>();
                if (data instanceof Map<?, ?> m) {
                    m.forEach((k, v) -> p.put(String.valueOf(k), v));
                } else if (data instanceof ObjectId bare) {
                    p.put("buffer", buffer(bare)); // `{ ...objectId }` copies bson's own `buffer`
                }
                for (String k : List.of("ageGroup", "gender")) {
                    if (entry.get(k) != null) {
                        p.put(k, entry.get(k));
                    } else {
                        p.remove(k); // `{ ...player, ageGroup: undefined }`: JSON leaves it out
                    }
                }
                players.add(p);
            }
            row.put("players", players);
            row.put("scores", playerScores);
            row.put("totalScore", total);
            Map<String, Object> meta = null;
            if (latest != null) {
                meta = new LinkedHashMap<>();
                putDefined(meta, "_id", latest.get("_id"));
                putDefined(meta, "isLocked", latest.get("isLocked"));
                meta.put(
                        "lockedApparatus",
                        JsValues.truthy(latest.get("lockedApparatus")) ? latest.get("lockedApparatus") : List.of());
                for (String k :
                        List.of("timeKeeper", "scorer", "remarks", "competitionType", "createdAt", "updatedAt")) {
                    putDefined(meta, k, latest.get(k));
                }
            }
            row.put("scoreMetadata", meta);
            out.add(row);
        }
        return out;
    }

    /** {@code getIndividualScores(competitionId, ageGroup, gender, competitionType, apparatus)}, ranked. */
    public List<Map<String, Object>> individualScores(
            @Nullable Object competitionId,
            @Nullable Object ageGroup,
            @Nullable Object gender,
            @Nullable Object competitionType,
            @Nullable Object apparatus) {
        Map<String, Object> q = new LinkedHashMap<>();
        q.put("competition", competitionId);
        category(q, gender, ageGroup, competitionType);
        List<Document> scores = compat.find(mongo.getDb(), "Score", compat.notDeleted("Score", q), null);
        compat.populate(mongo.getDb(), "Score", scores, "teamId");
        Rulebook r = rulebooks.current();
        Map<String, Map<String, Object>> byPlayer = new LinkedHashMap<>();
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Document doc : scores) {
            Object teamName = JsValues.get(doc.get("teamId"), "name");
            Object name = JsValues.truthy(teamName) ? teamName : "Unknown Team";
            for (Object o : list(doc.get("playerScores"))) {
                Map<?, ?> ps = (Map<?, ?>) o;
                Object playerId = ps.get("playerId");
                if (playerId == null || JsValues.string(playerId).isEmpty()) {
                    continue;
                }
                if (JsValues.truthy(apparatus)
                        && JsValues.truthy(ps.get("apparatus"))
                        && !Js.strictEquals(ps.get("apparatus"), apparatus)) {
                    continue;
                }
                Map<String, Object> player = byPlayer.computeIfAbsent(JsValues.string(playerId), k -> {
                    Map<String, Object> p = new LinkedHashMap<>();
                    p.put("playerId", playerId);
                    putDefined(p, "playerName", ps.get("playerName"));
                    putDefined(p, "playerGender", doc.get("gender"));
                    putDefined(p, "playerAgeGroup", doc.get("ageGroup"));
                    p.put("scores", new ArrayList<Object>());
                    return p;
                });
                Map<String, Object> row = PlayerRows.enrich(r, ps);
                row.put("teamName", name);
                @SuppressWarnings("unchecked")
                List<Object> own = (List<Object>) java.util.Objects.requireNonNull(player.get("scores"));
                own.add(row);
            }
        }
        for (Map<String, Object> p : byPlayer.values()) {
            for (Object row : list(p.get("scores"))) {
                @SuppressWarnings("unchecked")
                Map<String, Object> m = (Map<String, Object>) row;
                rows.add(m);
            }
        }
        PlayerRows.rank(r, rows, q.get("competitionType"), draws(competitionId, gender, ageGroup, competitionType));
        return new ArrayList<>(byPlayer.values());
    }

    /**
     * public.service.js {@code getPublicScores(competitionId, filters)}: the meet's published sheets (the admin's
     * whole-sheet lock, or an apparatus the Scorer locked), newest first, each as the allow-listed public shape with
     * its Final-Submitted rows of a locked apparatus only; then every row ranked.
     */
    public List<Map<String, Object>> publicScores(
            Object competitionId,
            @Nullable Object teamId,
            @Nullable Object gender,
            @Nullable Object ageGroup,
            @Nullable Object competitionType,
            @Nullable Object apparatus) {
        Rulebook r = rulebooks.current();
        Map<String, Object> q = new LinkedHashMap<>();
        q.put("competition", competitionId);
        q.put(
                "$or",
                List.of(
                        new Document("isLocked", true),
                        new Document("lockedApparatus.0", new Document("$exists", true)),
                        new Document("playerScores.scorerLocked", true)));
        if (JsValues.truthy(teamId)) {
            q.put("teamId", teamId);
        }
        if (JsValues.truthy(gender)) {
            q.put("gender", gender);
        }
        if (JsValues.truthy(ageGroup)) {
            q.put("ageGroup", ageGroup);
        }
        if (JsValues.truthy(competitionType)) {
            q.put("competitionType", RunningOrder.toCompetitionTypeDisplay(competitionType));
        }
        List<Document> scores = compat.find(
                mongo.getDb(), "Score", compat.notDeleted("Score", q), null, new Document("createdAt", -1), 0, 0);
        compat.populate(mongo.getDb(), "Score", scores, "teamId");
        List<Map<String, Object>> out = new ArrayList<>();
        List<Map<String, Object>> allRows = new ArrayList<>();
        for (Document doc : scores) {
            Object team = doc.get("teamId");
            Object teamName = JsValues.truthy(JsValues.get(team, "name")) ? JsValues.get(team, "name") : "Unknown Team";
            List<Map<String, Object>> rows = new ArrayList<>();
            for (Object o : published(doc)) {
                Map<String, Object> row = stripSlipBreakdowns(PlayerRows.enrich(r, (Map<?, ?>) o));
                if (apparatus != null && !apparatus.equals(row.get("apparatus"))) {
                    continue;
                }
                row.put("teamName", teamName);
                rows.add(row);
            }
            if (rows.isEmpty()) {
                continue;
            }
            Object teamOut = team;
            if (team instanceof Map<?, ?> t) {
                Map<String, Object> card = new LinkedHashMap<>();
                copy(t, "_id", card);
                copy(t, "name", card);
                teamOut = card;
            }
            Map<String, Object> sheet = new LinkedHashMap<>();
            for (String k : List.of(
                    "_id", "competition", "gender", "ageGroup", "competitionType", "isLocked", "lockedApparatus")) {
                copy(doc, k, sheet);
            }
            List<Object> panel = new ArrayList<>();
            if (doc.get("judgeDetails") instanceof List<?> judges) {
                for (Object j : judges) {
                    Map<String, Object> seat = new LinkedHashMap<>();
                    if (j instanceof Map<?, ?> jm) {
                        copy(jm, "judgeName", seat);
                        copy(jm, "judgeType", seat);
                    }
                    panel.add(seat);
                }
            }
            sheet.put("judgeDetails", panel);
            sheet.put("playerScores", rows);
            sheet.put("teamName", teamName);
            sheet.put("teamId", teamOut);
            sheet.put("team", teamOut);
            copy(doc, "createdAt", sheet);
            copy(doc, "updatedAt", sheet);
            out.add(sheet);
            allRows.addAll(rows);
        }
        PlayerRows.rank(
                r,
                allRows,
                RunningOrder.toCompetitionTypeDisplay(competitionType),
                draws(competitionId, gender, ageGroup, competitionType));
        return out;
    }

    /** published-score.util.js {@code publishedPlayerScores(doc)}: Final-Submitted rows of a published apparatus. */
    public static List<Object> published(Document doc) {
        List<Object> rows = new ArrayList<>();
        java.util.Set<String> locked = new java.util.HashSet<>();
        if (doc.get("lockedApparatus") instanceof List<?> l) {
            l.forEach(a -> locked.add(com.mallakhamb.engines.ranking.Ranking.apparatusKey(a)));
        }
        boolean wholeSheet = JsValues.truthy(doc.get("isLocked"));
        for (Object ps : list(doc.get("playerScores"))) {
            if (ps instanceof Map<?, ?> m
                    && Boolean.TRUE.equals(m.get("isFinalized"))
                    && (wholeSheet
                            || Boolean.TRUE.equals(m.get("scorerLocked")) // Competition II / III per-athlete lock
                            || locked.contains(
                                    com.mallakhamb.engines.ranking.Ranking.apparatusKey(m.get("apparatus"))))) {
                rows.add(ps);
            }
        }
        return rows;
    }

    /** user-projection.util.js {@code stripSlipBreakdowns(row)}: each slip without its breakdown or its author. */
    private static Map<String, Object> stripSlipBreakdowns(Map<String, Object> row) {
        if (row.get("judgeSlips") instanceof List<?> slips && !slips.isEmpty()) {
            List<Object> kept = new ArrayList<>();
            for (Object s : slips) {
                if (s instanceof Map<?, ?> m) {
                    Map<String, Object> slip = new LinkedHashMap<>();
                    m.forEach((k, v) -> slip.put(String.valueOf(k), v));
                    slip.remove("breakdown");
                    slip.remove("judgeAccountId");
                    slip.remove("attribution");
                    kept.add(slip);
                } else {
                    kept.add(s);
                }
            }
            row.put("judgeSlips", kept);
        }
        return row;
    }

    /** {@code to[key] = from[key]}, an undefined value left out. */
    private static void copy(Map<?, ?> from, String key, Map<String, Object> to) {
        if (from.containsKey(key)) {
            to.put(key, from.get(key));
        }
    }

    /** tie-break-draw.repository.js {@code findForStanding}: none unless the whole category is named. */
    private List<Document> draws(
            @Nullable Object competitionId,
            @Nullable Object gender,
            @Nullable Object ageGroup,
            @Nullable Object competitionType) {
        if (!JsValues.truthy(competitionId)
                || !JsValues.truthy(gender)
                || !JsValues.truthy(ageGroup)
                || !JsValues.truthy(competitionType)) {
            return List.of();
        }
        Map<String, Object> q = new LinkedHashMap<>();
        q.put("competition", competitionId);
        q.put("gender", gender);
        q.put("ageGroup", ageGroup);
        q.put("competitionType", RunningOrder.toCompetitionTypeSlug(competitionType));
        return compat.find(mongo.getDb(), "TieBreakDraw", compat.notDeleted("TieBreakDraw", q), null);
    }

    /** The category's part of a score query, the type in the Score's display form. */
    private static void category(
            Map<String, Object> q,
            @Nullable Object gender,
            @Nullable Object ageGroup,
            @Nullable Object competitionType) {
        if (JsValues.truthy(ageGroup)) {
            q.put("ageGroup", ageGroup);
        }
        if (JsValues.truthy(gender)) {
            q.put("gender", gender);
        }
        if (JsValues.truthy(competitionType)) {
            q.put("competitionType", RunningOrder.toCompetitionTypeDisplay(competitionType));
        }
    }

    /** {@code new Date(updatedAt || createdAt)} in ms, NaN for none. */
    private static double time(Document d) {
        Object v = JsValues.truthy(d.get("updatedAt")) ? d.get("updatedAt") : d.get("createdAt");
        return v instanceof Date date ? date.getTime() : Double.NaN;
    }

    /** A Node {@code Buffer}'s JSON: {@code { type: 'Buffer', data: [bytes] }}. */
    private static Map<String, Object> buffer(ObjectId id) {
        List<Integer> bytes = new ArrayList<>();
        for (byte b : id.toByteArray()) {
            bytes.add(b & 0xff);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("type", "Buffer");
        out.put("data", bytes);
        return out;
    }

    /** {@code team._id}: a populated team's, or a bare id's own. */
    private static @Nullable Object idOf(@Nullable Object team) {
        return team instanceof ObjectId ? team : JsValues.get(team, "_id");
    }

    private static @Nullable Object truthyOrNull(@Nullable Object v) {
        return JsValues.truthy(v) ? v : null;
    }

    private static void putDefined(Map<String, Object> row, String key, @Nullable Object value) {
        if (value != null) {
            row.put(key, value);
        }
    }

    private static List<?> list(@Nullable Object v) {
        return v instanceof List<?> l ? l : List.of();
    }
}
