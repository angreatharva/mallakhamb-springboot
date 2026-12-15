package com.mallakhamb.modules.panel.application;

import com.mallakhamb.kernel.vocabulary.CompetitionType;
import com.mallakhamb.kernel.vocabulary.JudgeSeat;
import com.mallakhamb.modules.identity.application.JudgeLoginService;
import com.mallakhamb.modules.team.application.TeamService;
import com.mallakhamb.platform.error.ApiException;
import com.mallakhamb.platform.error.ErrorCode;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.mongo.MongooseCompat;
import com.mallakhamb.platform.security.auth.TokenService;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.jspecify.annotations.Nullable;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Service;

/**
 * A judge's own side of the panels: judge-account.service.js {@code getAssignments}, and judge.service.js
 * {@code getAssignedCompetitions}, {@code setCompetitionContext}, {@code getCompetitionDetails} and
 * {@code getTeamPlayers} (an entered team's athletes, scored against the seat the judge is working from).
 */
@Service
public class PanelJudge {

    /** judge-account.service.js ASSIGNMENT_FIELDS. */
    private static final String ASSIGNMENT_FIELDS =
            "competition gender ageGroup competitionTypes apparatus judgeNo judgeType isActive";

    private static final String COMPETITION_CARD = "_id name year place level status startDate endDate";

    private final MongoTemplate mongo;
    private final MongooseCompat compat;
    private final TokenService tokens;

    public PanelJudge(MongoTemplate mongo, MongooseCompat compat, TokenService tokens) {
        this.mongo = mongo;
        this.compat = compat;
        this.tokens = tokens;
    }

    private static ApiException notAssigned(String message) {
        return ApiException.of(ErrorCode.AUTHORIZATION_ERROR, message, Map.of());
    }

    /** judge-assignment.util.js {@code loadAssignments(repo, accountId, competitionId)}: the live seats. */
    private List<Document> seats(Object accountId, @Nullable Object competitionId) {
        Map<String, Object> query = new LinkedHashMap<>();
        query.put("judgeAccount", accountId);
        query.put("isActive", new Document("$ne", false));
        if (JsValues.truthy(competitionId)) {
            query.put("competition", competitionId);
        }
        return compat.find(mongo.getDb(), "Judge", query, null);
    }

    private @Nullable Document competition(Object competitionId) {
        Map<String, Object> q = new LinkedHashMap<>();
        q.put("_id", competitionId instanceof String s && ObjectId.isValid(s) ? new ObjectId(s) : competitionId);
        return compat.findOne(mongo.getDb(), "Competition", compat.notDeleted("Competition", q), null);
    }

    private List<Document> competitions(List<String> ids, @Nullable String select) {
        Map<String, Object> q = new LinkedHashMap<>();
        q.put("_id", new Document("$in", ids.stream().map(ObjectId::new).toList()));
        return compat.find(mongo.getDb(), "Competition", compat.notDeleted("Competition", q), select);
    }

    /** {@code competitionsFor(assignments)}: each meet once, in seat order. */
    private static List<String> meetsOf(List<Document> seats) {
        Set<String> ids = new LinkedHashSet<>();
        for (Document a : seats) {
            if (JsValues.truthy(a.get("competition"))) {
                ids.add(JsValues.string(a.get("competition")));
            }
        }
        return new ArrayList<>(ids);
    }

    /** judge-account.service.js {@code getAssignments(accountId)}: newest first, each with its meet's card. */
    public List<Map<String, Object>> assignments(Object accountId) {
        Map<String, Object> query = new LinkedHashMap<>();
        query.put("judgeAccount", accountId);
        query.put("isActive", new Document("$ne", false));
        List<Document> seats =
                compat.find(mongo.getDb(), "Judge", query, ASSIGNMENT_FIELDS, new Document("createdAt", -1), 0, 0);
        if (seats.isEmpty()) {
            return List.of();
        }
        Map<String, Document> byId = new HashMap<>();
        for (Document c : competitions(meetsOf(seats), COMPETITION_CARD)) {
            byId.put(JsValues.string(c.get("_id")), c);
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (Document seat : seats) {
            Map<String, Object> row = new LinkedHashMap<>(seat);
            Document meet = byId.get(JsValues.string(seat.get("competition")));
            if (meet != null) {
                row.put("competition", meet);
            }
            out.add(row);
        }
        return out;
    }

    /** {@code getAssignedCompetitions(accountId)}: the meets this judge sits in, deleted ones left out. */
    public List<Document> competitionsOf(Object accountId) {
        List<String> ids = meetsOf(seats(accountId, null));
        return ids.isEmpty() ? List.of() : competitions(ids, null);
    }

    /** {@code getCompetitionDetails(accountId, competitionId)}. */
    public Document details(Object accountId, String competitionId) {
        if (seats(accountId, competitionId).isEmpty()) {
            throw notAssigned("Not assigned to this competition");
        }
        Document meet = competition(competitionId);
        if (meet == null) {
            throw ApiException.of(ErrorCode.NOT_FOUND, "Competition not found", Map.of());
        }
        return meet;
    }

    /** {@code setCompetitionContext(accountId, competitionId, authTime)}: a token for that meet, and its seats. */
    public Map<String, Object> setCompetition(Object accountId, String competitionId, @Nullable Object authTime) {
        List<Document> seats = seats(accountId, competitionId);
        if (seats.isEmpty()) {
            throw notAssigned("Not assigned to this competition");
        }
        Document meet = competition(competitionId);
        if (meet == null) {
            throw ApiException.of(ErrorCode.NOT_FOUND, "Competition not found", Map.of());
        }
        Long auth = authTime instanceof Number n && n.doubleValue() != 0 ? n.longValue() : null;
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("token", tokens.generate(JsValues.string(accountId), "judge", competitionId, null, auth));
        out.put("competition", meet);
        out.put(
                "assignments",
                seats.stream().map(JudgeLoginService::toClientAssignment).toList());
        return out;
    }

    /** {@code resolveAssignment(assignments, { gender, ageGroup })}: the most specific seat covering the category. */
    static @Nullable Document resolve(List<Document> seats, @Nullable Object gender, @Nullable Object ageGroup) {
        List<Document> matches = new ArrayList<>();
        for (Document a : seats) {
            if (JsValues.truthy(gender) && !java.util.Objects.equals(a.get("gender"), gender)) {
                continue;
            }
            if (JsValues.truthy(ageGroup) && !java.util.Objects.equals(a.get("ageGroup"), ageGroup)) {
                continue;
            }
            matches.add(a);
        }
        if (matches.size() <= 1) {
            return matches.isEmpty() ? null : matches.get(0);
        }
        return matches.stream()
                .sorted(Comparator.comparingInt((Document x) -> JsValues.truthy(x.get("apparatus")) ? 0 : 1)
                        .thenComparingDouble(x -> seatNo(x.get("judgeNo"))))
                .findFirst()
                .orElseThrow();
    }

    /** {@code Number(judgeNo || 99)}. */
    private static double seatNo(@Nullable Object judgeNo) {
        if (!JsValues.truthy(judgeNo)) {
            return 99;
        }
        return judgeNo instanceof Number n
                ? n.doubleValue()
                : com.mallakhamb.kernel.number.JsNumber.numberOf(JsValues.string(judgeNo));
    }

    private static boolean positive(@Nullable Object v) {
        if (v instanceof Number n) {
            return n.doubleValue() > 0;
        }
        return v instanceof String s && com.mallakhamb.kernel.number.JsNumber.numberOf(s) > 0;
    }

    /** {@code getTeamPlayers(accountId, teamId, { gender, ageGroup, competitionType, competitionId })}. */
    public Map<String, Object> teamPlayers(
            Object accountId,
            String teamId,
            @Nullable Object gender,
            @Nullable Object ageGroup,
            @Nullable Object competitionType,
            @Nullable Object sessionCompetition) {
        Document team = compat.findById(mongo.getDb(), "Team", new ObjectId(teamId), null);
        if (team != null) {
            compat.populate(mongo.getDb(), "Team", team, "coach");
        }
        if (team == null) {
            throw ApiException.of(ErrorCode.NOT_FOUND, "Team not found", Map.of());
        }
        List<Document> seats = seats(accountId, sessionCompetition);
        if (seats.isEmpty()) {
            throw notAssigned("Judge is not assigned to a competition");
        }
        Document resolved = resolve(seats, gender, ageGroup);
        Document seat = resolved != null ? resolved : seats.get(0);
        Object compId = seat.get("competition");
        if (!JsValues.truthy(compId)) {
            throw notAssigned("Judge is not assigned to a competition");
        }
        Document meet = competition(JsValues.string(compId));
        Map<?, ?> registration = null;
        if (meet != null && meet.get("registeredTeams") instanceof List<?> teams) {
            for (Object rt : teams) {
                if (rt instanceof Map<?, ?> r && teamId.equals(JsValues.string(r.get("team")))) {
                    registration = r;
                    break;
                }
            }
        }
        if (registration == null
                || !Boolean.TRUE.equals(registration.get("isSubmitted"))
                || Boolean.FALSE.equals(registration.get("isActive"))) {
            throw notAssigned("Team has not been submitted by coach yet");
        }

        Map<String, Object> scoreQuery = new LinkedHashMap<>();
        scoreQuery.put("teamId", new ObjectId(teamId));
        scoreQuery.put("gender", seat.get("gender"));
        scoreQuery.put("ageGroup", seat.get("ageGroup"));
        scoreQuery.put("competition", compId);
        if (JsValues.truthy(competitionType)) {
            String type = JsValues.string(competitionType);
            scoreQuery.put(
                    "competitionType",
                    java.util.Arrays.stream(CompetitionType.values())
                            .filter(t -> t.wire().equals(type))
                            .map(CompetitionType::display)
                            .findFirst()
                            .orElse(type));
        }
        JudgeSeat mapped = java.util.Arrays.stream(JudgeSeat.values())
                .filter(s -> s.wire().equals(JsValues.string(seat.get("judgeType")))
                        && s.scoreField().isPresent())
                .findFirst()
                .orElse(JudgeSeat.JUDGE_1);
        String field = mapped.scoreField().orElseThrow();
        String role = mapped.slipRole().orElseThrow().wire();

        Map<String, Map<String, Object>> scoreMap = new HashMap<>();
        for (Document scoreDoc : compat.find(mongo.getDb(), "Score", scoreQuery, null)) {
            if (!(scoreDoc.get("playerScores") instanceof List<?> rows)) {
                continue;
            }
            for (Object o : rows) {
                if (!(o instanceof Map<?, ?> ps) || ps.get("playerId") == null) {
                    continue;
                }
                String pid = JsValues.string(ps.get("playerId"));
                Map<?, ?> judgeScores = ps.get("judgeScores") instanceof Map<?, ?> js ? js : null;
                boolean slip = ps.get("judgeSlips") instanceof List<?> slips
                        && slips.stream().anyMatch(s -> s instanceof Map<?, ?> m && role.equals(m.get("judgeRole")));
                boolean has = (judgeScores != null && positive(judgeScores.get(field)))
                        || slip
                        || JsValues.truthy(ps.get("isFinalized"))
                        || (judgeScores != null && judgeScores.values().stream().anyMatch(PanelJudge::positive));
                if (has) {
                    Map<String, Object> entry = new LinkedHashMap<>();
                    entry.put("hasScore", true);
                    entry.put("isFinalized", JsValues.truthy(ps.get("isFinalized")));
                    Object score = judgeScores == null ? null : judgeScores.get(field);
                    entry.put(
                            "score",
                            JsValues.truthy(score)
                                    ? score
                                    : JsValues.truthy(ps.get("finalScore")) ? ps.get("finalScore") : null);
                    scoreMap.put(pid, entry);
                }
            }
        }

        Map<String, Map<?, ?>> entryByPlayer = new HashMap<>();
        Set<String> entered = new LinkedHashSet<>();
        if (registration.get("players") instanceof List<?> entries) {
            for (Object e : entries) {
                if (!(e instanceof Map<?, ?> entry)) {
                    continue;
                }
                Object p = entry.get("player");
                Object id = p instanceof Map<?, ?> pm ? pm.get("_id") : p;
                if (JsValues.truthy(id)) {
                    String pid = JsValues.string(id);
                    entered.add(pid);
                    entryByPlayer.put(pid, entry);
                }
            }
        }
        List<Document> players = List.of();
        if (!entered.isEmpty()) {
            Map<String, Object> q = new LinkedHashMap<>();
            q.put("_id", new Document("$in", entered.stream().map(ObjectId::new).toList()));
            q.putAll(TeamService.rosterFilter(teamId));
            players = compat.find(mongo.getDb(), "Player", q, String.join(" ", TeamService.PLAYER_FIELDS));
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Document p : players) {
            String key = JsValues.string(p.get("_id"));
            Map<?, ?> entry = entryByPlayer.get(key);
            Map<String, Object> scored = scoreMap.get(key);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("_id", p.get("_id"));
            copy(p, row, "firstName");
            copy(p, row, "lastName");
            for (String k : List.of("gender", "ageGroup")) {
                if (entry != null && JsValues.truthy(entry.get(k))) {
                    row.put(k, entry.get(k));
                } else {
                    copy(p, row, k);
                }
            }
            Object score = scored == null ? null : scored.get("score");
            row.put("score", JsValues.truthy(score) ? score : null);
            row.put("isFinalized", scored != null && JsValues.truthy(scored.get("isFinalized")));
            row.put("hasScore", scored != null && JsValues.truthy(scored.get("hasScore")));
            rows.add(row);
        }
        Map<String, Object> teamOut = new LinkedHashMap<>();
        teamOut.put("_id", team.get("_id"));
        teamOut.put("name", team.get("name"));
        teamOut.put("coach", TeamService.projectFields(team.get("coach"), TeamService.COACH_FIELDS));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("team", teamOut);
        out.put("players", rows);
        return out;
    }

    /** {@code key: doc.key}: a stored null stays, a missing key is undefined (JSON drops it). */
    private static void copy(Map<String, Object> from, Map<String, Object> to, String key) {
        if (from.containsKey(key)) {
            to.put(key, from.get(key));
        }
    }
}
