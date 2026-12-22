package com.mallakhamb.modules.scoring.application;

import com.mallakhamb.engines.js.Js;
import com.mallakhamb.engines.runningorder.RunningOrder;
import com.mallakhamb.platform.json.JsJson;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.realtime.api.RealtimePublisher;
import com.mallakhamb.realtime.api.Rooms;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * scoring.service.js and score-correction.service.js's socket emits, in Node's payloads and key order: a save's
 * {@code score_updated} per judge mark and its Final Submit notice, a reopen, an edit allowance restored, a
 * correction, and a category's lock. Each runs after its write; a failure is logged and never fails the write.
 */
@Component
public class ScoreBroadcasts {

    private static final Logger log = LoggerFactory.getLogger(ScoreBroadcasts.class);

    /** judge-slip.util.js JUDGE_TYPE_BY_FIELD, in panel order. */
    private static final Map<String, String> TYPE_BY_FIELD = new LinkedHashMap<>();

    /** JUDGE_ROLE_MAP's slip roles by type. */
    private static final Map<String, String> ROLE_BY_TYPE =
            Map.of("Senior Judge", "SR_JUDGE", "Judge 1", "J1", "Judge 2", "J2", "Judge 3", "J3", "Judge 4", "J4");

    static {
        TYPE_BY_FIELD.put("seniorJudge", "Senior Judge");
        TYPE_BY_FIELD.put("judge1", "Judge 1");
        TYPE_BY_FIELD.put("judge2", "Judge 2");
        TYPE_BY_FIELD.put("judge3", "Judge 3");
        TYPE_BY_FIELD.put("judge4", "Judge 4");
    }

    private final RealtimePublisher publisher;
    private final Clock clock;

    public ScoreBroadcasts(RealtimePublisher publisher, Clock clock) {
        this.publisher = publisher;
        this.clock = clock;
    }

    private String now() {
        return JsJson.isoString(clock.millis());
    }

    private static @Nullable Object orNull(@Nullable Object v) {
        return JsValues.truthy(v) ? v : null;
    }

    private static void putDefined(Map<String, Object> out, String key, Map<?, ?> src) {
        if (src.containsKey(key)) {
            out.put(key, src.get(key));
        }
    }

    /** {@code String(doc.teamId?._id || doc.teamId)}. */
    private static String teamOf(Map<?, ?> doc) {
        Object team = doc.get("teamId");
        Object id = JsValues.get(team, "_id");
        return JsValues.string(JsValues.truthy(id) ? id : team);
    }

    /** The category's scoring rooms, both forms (scoringRoomIds with the slug). */
    private static List<String> rooms(Map<?, ?> doc) {
        return Rooms.scoringRoomIds(
                str(doc.get("gender")),
                str(doc.get("ageGroup")),
                RunningOrder.toCompetitionTypeSlug(doc.get("competitionType")));
    }

    private static @Nullable String str(@Nullable Object v) {
        return v == null ? null : JsValues.string(v);
    }

    /** judge-slip.util.js {@code breakdownForJudge(playerScore, judgeType)}. */
    static @Nullable Object breakdownForJudge(Map<?, ?> row, String judgeType) {
        String role = ROLE_BY_TYPE.get(judgeType);
        String field = null;
        for (Map.Entry<String, String> e : TYPE_BY_FIELD.entrySet()) {
            if (e.getValue().equals(judgeType)) {
                field = e.getKey();
            }
        }
        if (role == null) {
            return null;
        }
        for (Object s : row.get("judgeSlips") instanceof List<?> l ? l : List.of()) {
            if (s instanceof Map<?, ?> slip && role.equals(slip.get("judgeRole"))) {
                if (slip.get("breakdown") instanceof Map<?, ?> own && !own.isEmpty()) {
                    return own;
                }
                Map<String, Object> difficulty = new LinkedHashMap<>();
                difficulty.put("aClass", 0);
                difficulty.put("bClass", 0);
                difficulty.put("cClass", 0);
                difficulty.put("total", num(slip.get("difficultyScore")));
                Map<String, Object> combination = new LinkedHashMap<>();
                combination.put("checked", new LinkedHashMap<>());
                combination.put("total", num(slip.get("combinationScore")));
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("difficulty", difficulty);
                out.put("combination", combination);
                out.put("execution", num(slip.get("executionScore")));
                out.put("bonus", num(slip.get("bonusScore")));
                out.put("detailed", false);
                return out;
            }
        }
        int marks = 0;
        String only = null;
        if (row.get("judgeScores") instanceof Map<?, ?> scores) {
            for (Map.Entry<?, ?> e : scores.entrySet()) {
                Object v = e.getValue();
                if (v != null && Js.toNumber(v) != 0) {
                    marks++;
                    only = String.valueOf(e.getKey());
                }
            }
        }
        return marks == 1 && field != null && field.equals(only) ? row.get("breakdown") : null;
    }

    private static double num(@Nullable Object v) {
        double d = Js.toNumber(v == null ? Js.UNDEFINED : v);
        return Double.isNaN(d) ? 0 : d;
    }

    /**
     * saveScores: to the category's raw room only ({@code scoring_<gender>_<ageGroup>_<slug>}), a {@code
     * score_updated} for each judge mark given (not 0) on each row, then a Final Submit's notice per row.
     */
    public void saved(Map<?, ?> scoreData, List<Map<String, Object>> rows) {
        try {
            if (!JsValues.truthy(scoreData.get("gender"))
                    || !JsValues.truthy(scoreData.get("ageGroup"))
                    || !JsValues.truthy(scoreData.get("competitionType"))) {
                return;
            }
            String room = Rooms.SCORING_PREFIX + JsValues.string(scoreData.get("gender")) + "_"
                    + JsValues.string(scoreData.get("ageGroup")) + "_"
                    + RunningOrder.toCompetitionTypeSlug(scoreData.get("competitionType"));
            for (Map<String, Object> ps : rows) {
                Map<?, ?> marks = ps.get("judgeScores") instanceof Map<?, ?> m ? m : Map.of();
                for (Map.Entry<String, String> e : TYPE_BY_FIELD.entrySet()) {
                    if (!marks.containsKey(e.getKey())) {
                        continue;
                    }
                    Object mark = marks.get(e.getKey());
                    if (mark instanceof Number n && n.doubleValue() == 0) {
                        continue;
                    }
                    Map<String, Object> p = new LinkedHashMap<>();
                    p.put("playerId", ps.get("playerId"));
                    putDefined(p, "playerName", ps);
                    p.put("judgeType", e.getValue());
                    p.put("score", mark);
                    p.put("breakdown", breakdownForJudge(ps, e.getValue()));
                    putDefined(p, "teamId", scoreData);
                    p.put("gender", scoreData.get("gender"));
                    p.put("ageGroup", scoreData.get("ageGroup"));
                    p.put("apparatus", orNull(ps.get("apparatus")));
                    p.put("isFinalSubmit", JsValues.truthy(scoreData.get("isFinalSubmit")));
                    p.put("isLocked", JsValues.truthy(scoreData.get("isLocked")));
                    p.put("timestamp", now());
                    publisher.toRoom(room, "score_updated", p);
                }
                if (JsValues.truthy(scoreData.get("isFinalSubmit"))) {
                    Map<String, Object> p = new LinkedHashMap<>();
                    p.put("playerId", ps.get("playerId"));
                    putDefined(p, "playerName", ps);
                    putDefined(p, "teamId", scoreData);
                    putDefined(p, "finalScore", ps);
                    p.put("isAbsent", JsValues.truthy(ps.get("isAbsent")));
                    p.put("apparatus", orNull(ps.get("apparatus")));
                    p.put("isFinalized", true);
                    p.put("isLocked", true);
                    p.put("timestamp", now());
                    publisher.toRoom(room, "scores_saved_notification", p);
                }
            }
        } catch (RuntimeException e) {
            log.atWarn().addKeyValue("error", e.getMessage()).log("Score save not broadcast");
        }
    }

    /** {@code _broadcastReopened(doc, rows)}: each row's reopen, to both forms of the category's room. */
    public void reopened(Map<?, ?> doc, List<?> rows) {
        try {
            String at = now(); // one instant for both room forms, as Node's emits share a millisecond
            for (String room : rooms(doc)) {
                for (Object o : rows) {
                    Map<?, ?> row = (Map<?, ?>) o;
                    Map<String, Object> p = new LinkedHashMap<>();
                    p.put("playerId", row.get("playerId"));
                    putDefined(p, "playerName", row);
                    p.put("teamId", teamOf(doc));
                    p.put("apparatus", orNull(row.get("apparatus")));
                    p.put("isFinalized", false);
                    p.put("isLocked", false);
                    p.put("unlocked", true);
                    p.put("timestamp", at);
                    publisher.toRoom(room, "scores_saved_notification", p);
                }
            }
        } catch (RuntimeException e) {
            log.atWarn().addKeyValue("error", e.getMessage()).log("Unlock not broadcast");
        }
    }

    /** {@code _broadcastEditsRestored(doc, row, judgeType)}. */
    public void editsRestored(Map<?, ?> doc, Map<?, ?> row, @Nullable Object judgeType) {
        try {
            String at = now(); // one instant for both room forms, as Node's emits share a millisecond
            for (String room : rooms(doc)) {
                Map<String, Object> p = new LinkedHashMap<>();
                p.put("playerId", row.get("playerId"));
                p.put("teamId", teamOf(doc));
                p.put("apparatus", orNull(row.get("apparatus")));
                p.put("judgeType", orNull(judgeType));
                p.put("timestamp", at);
                publisher.toRoom(room, "edits_restored", p);
            }
        } catch (RuntimeException e) {
            log.atWarn().addKeyValue("error", e.getMessage()).log("Edit restore not broadcast");
        }
    }

    /** score-correction.service.js {@code _afterCorrection}'s notice. */
    public void corrected(Map<?, ?> sheet, Map<?, ?> row) {
        try {
            String at = now(); // one instant for both room forms, as Node's emits share a millisecond
            for (String room : rooms(sheet)) {
                Map<String, Object> p = new LinkedHashMap<>();
                p.put("playerId", row.get("playerId"));
                putDefined(p, "playerName", row);
                p.put("teamId", teamOf(sheet));
                putDefined(p, "finalScore", row);
                p.put("apparatus", orNull(row.get("apparatus")));
                p.put("isFinalized", JsValues.truthy(row.get("isFinalized")));
                p.put("isLocked", JsValues.truthy(sheet.get("isLocked")));
                p.put("corrected", true);
                p.put("timestamp", at);
                publisher.toRoom(room, "scores_saved_notification", p);
            }
        } catch (RuntimeException e) {
            log.atWarn().addKeyValue("error", e.getMessage()).log("Correction not broadcast");
        }
    }

    /** {@code SCORES_LOCKED} / {@code SCORES_UNLOCKED} / {@code AGE_GROUP_ENDED} to {@code competition_<id>}. */
    public void category(@Nullable Object competitionId, String event, @Nullable Object ageGroup) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("ageGroup", ageGroup);
        publisher.toRoom(Rooms.COMPETITION_PREFIX + JsValues.string(competitionId), event, p);
    }
}
