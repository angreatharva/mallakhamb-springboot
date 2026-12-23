package com.mallakhamb.modules.scoring.application;

import com.mallakhamb.engines.js.Js;
import com.mallakhamb.engines.panel.Panels;
import com.mallakhamb.engines.ranking.Ranking;
import com.mallakhamb.engines.rulebook.Rulebook;
import com.mallakhamb.engines.rulebook.RulebookRegistry;
import com.mallakhamb.engines.runningorder.RunningOrder;
import com.mallakhamb.engines.scoring.Scoring;
import com.mallakhamb.kernel.number.JsNumber;
import com.mallakhamb.platform.error.ApiException;
import com.mallakhamb.platform.error.ErrorCode;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.metrics.Metrics;
import com.mallakhamb.platform.mongo.MongooseCompat;
import com.mongodb.MongoWriteException;
import com.mongodb.client.result.UpdateResult;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import org.bson.Document;
import org.jspecify.annotations.Nullable;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Service;

/**
 * scoring.service.js {@code saveScores(scoreData)}: the rows worked out (the panel size from the seats), merged onto
 * the stored sheet under a {@code __v} guard or created, the locks honoured. The score broadcasts wait for Stage 5.
 */
@Service
public class ScoreSaves {

    private static final String MODEL = "Score";
    private static final int MAX_SAVE_ATTEMPTS = 8;

    private final MongoTemplate mongo;
    private final MongooseCompat compat;
    private final ScoreChanges changes;
    private final RulebookRegistry rulebooks;
    private final Clock clock;

    private final ScoreBroadcasts broadcasts;
    private final Metrics metrics;

    public ScoreSaves(
            MongoTemplate mongo,
            MongooseCompat compat,
            ScoreChanges changes,
            RulebookRegistry rulebooks,
            Clock clock,
            ScoreBroadcasts broadcasts,
            Metrics metrics) {
        this.metrics = metrics;
        this.mongo = mongo;
        this.compat = compat;
        this.changes = changes;
        this.rulebooks = rulebooks;
        this.clock = clock;
        this.broadcasts = broadcasts;
    }

    /** {@code Number(v) || 0}. */
    static double num(@Nullable Object v) {
        double n = Js.toNumber(v);
        return Double.isNaN(n) ? 0 : n;
    }

    private static List<Object> list(@Nullable Object v) {
        return v instanceof List<?> l ? new ArrayList<>(l) : new ArrayList<>();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(@Nullable Object v) {
        return v instanceof Map<?, ?> m ? (Map<String, Object>) m : new LinkedHashMap<>();
    }

    private static Map<String, Object> copy(@Nullable Object v) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (v instanceof Map<?, ?> m) {
            m.forEach((k, x) -> out.put(String.valueOf(k), x));
        }
        return out;
    }

    /** {@code a ?? b}. */
    private static @Nullable Object nullish(@Nullable Object a, @Nullable Object b) {
        return a != null ? a : b;
    }

    private Date now() {
        return Date.from(clock.instant());
    }

    /** cop-rules.js {@code validateSlipBreakdown(breakdown)}: the error, or null when the slip is within the ceilings. */
    static @Nullable String slipBreakdownError(Rulebook r, @Nullable Object breakdown) {
        if (!(breakdown instanceof Map<?, ?> b) || b.isEmpty()) {
            return null;
        }
        double eps = 1e-6;
        Rulebook.PointCeilings c = r.pointCeilings();
        double difficulty = Js.toNumber(nullish(JsValues.get(b.get("difficulty"), "total"), 0));
        double combination = Js.toNumber(nullish(JsValues.get(b.get("combination"), "total"), 0));
        double execution = Js.toNumber(nullish(b.get("execution"), 0));
        double bonus = Js.toNumber(nullish(b.get("bonus"), nullish(b.get("originality"), 0)));
        // no section of a slip is below 0, and element counts are whole numbers from 0
        String[] sections = {"Difficulty", "Combination", "Execution"};
        double[] values = {difficulty, combination, execution};
        for (int i = 0; i < sections.length; i++) {
            if (!Double.isFinite(values[i]) || values[i] < -eps) {
                return sections[i] + " must be a number from 0";
            }
        }
        for (String cls : List.of("aClass", "bClass", "cClass")) {
            Object n = JsValues.get(b.get("difficulty"), cls);
            if (n != null && !Js.isUndefined(n)) {
                double count = Js.toNumber(n);
                if (!Double.isFinite(count) || count != Math.rint(count) || count < 0) {
                    return Character.toUpperCase(cls.charAt(0)) + "-class count must be a whole number from 0";
                }
            }
        }
        if (difficulty > c.difficulty() + eps) {
            return "Difficulty " + Js.string(difficulty) + " exceeds ceiling " + Js.string(c.difficulty());
        }
        if (combination > c.combination() + eps) {
            return "Combination " + Js.string(combination) + " exceeds ceiling " + Js.string(c.combination());
        }
        if (execution > c.execution() + eps) {
            return "Execution " + Js.string(execution) + " exceeds ceiling " + Js.string(c.execution());
        }
        if (Math.abs(bonus) > eps && Math.abs(bonus - c.bonus()) > eps) {
            return "Bonus must be 0 or " + Js.string(c.bonus()) + " (got " + Js.string(bonus) + ")";
        }
        double total = difficulty + combination + execution + bonus;
        if (total > c.total() + eps) {
            return "Slip total " + JsNumber.toFixed(total, 2) + " exceeds " + Js.string(c.total());
        }
        return null;
    }

    /**
     * cop-rules.js {@code validateSlipTotal(score, breakdown)}: a judge's own slip total is a number from 0 to the
     * ceiling and equals the sum of its sections. The error, or null.
     */
    public @Nullable String slipTotalError(@Nullable Object score, @Nullable Object breakdown) {
        double ceiling = rulebooks.current().pointCeilings().total();
        double total = score instanceof Boolean || score == null || "".equals(score) ? Double.NaN : Js.toNumber(score);
        if (!Double.isFinite(total) || total < 0 || total > ceiling + 1e-6) {
            return "A slip total must be a number from 0 to " + JsNumber.toFixed(ceiling, 2);
        }
        if (!(breakdown instanceof Map<?, ?> b)) {
            return null;
        }
        double sum = Js.toNumber(nullish(JsValues.get(b.get("difficulty"), "total"), 0))
                + Js.toNumber(nullish(JsValues.get(b.get("combination"), "total"), 0))
                + Js.toNumber(nullish(b.get("execution"), 0))
                + Js.toNumber(nullish(b.get("bonus"), nullish(b.get("originality"), 0)));
        if (Math.abs(sum - total) > 0.005) {
            return "The slip total " + JsNumber.toFixed(total, 2) + " does not match its marks ("
                    + JsNumber.toFixed(sum, 2) + "). Re-open the slip and submit again.";
        }
        return null;
    }

    /** {@code seatedPanelSizes(scoreData, rows)}: each row's apparatus, the panel seated for it (3 to 5), or none. */
    private Map<String, Object> seatedPanelSizes(Map<String, Object> scoreData, List<Map<String, Object>> rows) {
        Map<String, Object> sizes = new LinkedHashMap<>();
        if (!JsValues.truthy(scoreData.get("competitionId"))) {
            return sizes;
        }
        Map<String, Object> q = new LinkedHashMap<>();
        q.put("competition", scoreData.get("competitionId"));
        q.put("isActive", true);
        q.put("gender", scoreData.get("gender"));
        q.put("ageGroup", scoreData.get("ageGroup"));
        if (JsValues.truthy(scoreData.get("competitionType"))) {
            q.put(
                    "competitionTypes",
                    Map.of("$in", List.of(RunningOrder.toCompetitionTypeSlug(scoreData.get("competitionType")))));
        }
        try {
            List<Document> seats = compat.find(mongo.getDb(), "Judge", compat.notDeleted("Judge", q), null);
            Set<String> apparatuses = new LinkedHashSet<>();
            for (Map<String, Object> row : rows) {
                apparatuses.add(JsValues.truthy(row.get("apparatus")) ? JsValues.string(row.get("apparatus")) : "");
            }
            for (String a : apparatuses) {
                Object size = Panels.seatedPanelSize(seats, a.isEmpty() ? null : a);
                if (JsValues.truthy(size)) {
                    sizes.put(a, size);
                }
            }
        } catch (RuntimeException e) {
            // Node logs and falls back to the sent or inferred size
        }
        return sizes;
    }

    private static @Nullable Object sizeFor(Map<String, Object> sizes, Map<String, Object> row) {
        return sizes.get(JsValues.truthy(row.get("apparatus")) ? JsValues.string(row.get("apparatus")) : "");
    }

    /** {@code row.playerId?.toString() === incoming.playerId?.toString()} and the same apparatus. */
    private static int squadPlace(List<Object> rows, Map<String, Object> incoming) {
        for (int i = 0; i < rows.size(); i++) {
            Map<String, Object> row = map(rows.get(i));
            Object a = row.get("playerId");
            Object b = incoming.get("playerId");
            if (Objects.equals(a == null ? null : JsValues.string(a), b == null ? null : JsValues.string(b))
                    && Ranking.apparatusKey(row.get("apparatus"))
                            .equals(Ranking.apparatusKey(incoming.get("apparatus")))) {
                return i;
            }
        }
        return -1;
    }

    /** {@code otherDeductionOf(value)}: 0 to 10.00, two decimals; anything else 0. */
    private static double otherDeductionOf(@Nullable Object value) {
        double n = Js.toNumber(value);
        if (!Double.isFinite(n) || n < 0) {
            return 0;
        }
        return Js.fixed(Math.min(10, n), 2);
    }

    private static double timeDeductionOf(Rulebook r, @Nullable Object time) {
        return JsValues.truthy(time) ? num(Scoring.calculateTimeDeduction(r, time, Js.UNDEFINED)) : 0;
    }

    private static double finalOf(Map<String, Object> row) {
        return Js.fixed(
                Math.max(0, num(row.get("averageMarks")) - num(row.get("deduction")) - num(row.get("otherDeduction"))),
                3);
    }

    /** {@code saveScores(scoreData)}; {@code scoreData} carries the controller's flags and {@code competitionId}. */
    public Map<String, Object> save(Map<String, Object> scoreData) {
        boolean accepted = false;
        try {
            Map<String, Object> saved = write(scoreData);
            accepted = true;
            return saved;
        } finally {
            metrics.scoreSubmitted(accepted);
        }
    }

    private Map<String, Object> write(Map<String, Object> scoreData) {
        List<String> missing = new ArrayList<>();
        for (String f : List.of("teamId", "gender", "ageGroup", "playerScores")) {
            if (!JsValues.truthy(scoreData.get(f))) {
                missing.add(f);
            }
        }
        if (!missing.isEmpty()) {
            throw ApiException.of(
                    ErrorCode.VALIDATION_ERROR, "Missing required fields: " + String.join(", ", missing), Map.of());
        }
        Rulebook r = rulebooks.current();
        boolean scorerTimeOnly = Boolean.TRUE.equals(scoreData.get("scorerTimeOnly"));
        boolean countSlipEdit = Boolean.TRUE.equals(scoreData.get("countSlipEdit"));
        boolean markAbsent = Boolean.TRUE.equals(scoreData.get("markAbsent"));
        boolean isFinalSubmit = JsValues.truthy(scoreData.get("isFinalSubmit"));
        boolean allowFinalizedEdit = JsValues.truthy(scoreData.get("allowFinalizedEdit"));
        boolean wantsLock = JsValues.truthy(scoreData.get("isLocked"));
        Object sentPanelSize = scoreData.get("panelSize");

        List<Map<String, Object>> incomingRows = new ArrayList<>();
        for (Object o : list(scoreData.get("playerScores"))) {
            Map<String, Object> ps = map(o);
            if (scorerTimeOnly) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("playerId", ps.get("playerId"));
                row.put("playerName", ps.get("playerName"));
                row.put("apparatus", ps.get("apparatus"));
                row.put("time", JsValues.truthy(ps.get("time")) ? ps.get("time") : "");
                row.put("judgeScores", new LinkedHashMap<>());
                row.put("deduction", timeDeductionOf(r, ps.get("time")));
                row.put("otherDeduction", otherDeductionOf(ps.get("otherDeduction")));
                incomingRows.add(row);
            } else {
                incomingRows.add(ps);
            }
        }
        Map<String, Object> seated = seatedPanelSizes(scoreData, incomingRows);
        for (Map<String, Object> row : incomingRows) {
            Object size = sizeFor(seated, row);
            if (JsValues.truthy(size)) {
                row.put("panelSize", size);
            }
        }

        List<Map<String, Object>> processed = new ArrayList<>();
        for (Map<String, Object> ps : incomingRows) {
            if (markAbsent) {
                processed.add(absentRow(ps, sizeFor(seated, ps)));
                continue;
            }
            String error = slipBreakdownError(r, ps.get("breakdown"));
            if (error != null) {
                Object who = JsValues.truthy(ps.get("playerName")) ? ps.get("playerName") : ps.get("playerId");
                throw ApiException.of(
                        ErrorCode.VALIDATION_ERROR,
                        "Invalid score for " + JsValues.string(who) + ": " + error,
                        Map.of());
            }
            Object size = JsValues.or(sizeFor(seated, ps), sentPanelSize, ps.get("panelSize"));
            Map<String, Object> options = new LinkedHashMap<>();
            options.put("panelSize", size == null ? Js.UNDEFINED : size);
            processed.add(Scoring.calculateCompletePlayerScore(r, ps, options));
        }

        Object typeKey = JsValues.truthy(scoreData.get("competitionType"))
                ? RunningOrder.toCompetitionTypeDisplay(scoreData.get("competitionType"))
                : "Competition I";
        Map<String, Object> identity = new LinkedHashMap<>();
        identity.put("teamId", scoreData.get("teamId"));
        identity.put("gender", scoreData.get("gender"));
        identity.put("ageGroup", scoreData.get("ageGroup"));
        identity.put("competition", scoreData.get("competitionId"));
        identity.put("competitionType", typeKey);

        Document saved = null;
        Map<String, Object> savedObject = null;
        for (int attempt = 1; attempt <= MAX_SAVE_ATTEMPTS && saved == null && savedObject == null; attempt++) {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("competition", scoreData.get("competitionId"));
            data.put("teamId", scoreData.get("teamId"));
            data.put("gender", scoreData.get("gender"));
            data.put("ageGroup", scoreData.get("ageGroup"));
            data.put("competitionType", typeKey);
            data.put("playerScores", processed);
            data.put(
                    "judgeDetails",
                    panelRecord(
                            JsValues.truthy(scoreData.get("judgeDetails"))
                                    ? scoreData.get("judgeDetails")
                                    : new LinkedHashMap<>()));
            data.put("timeKeeper", JsValues.truthy(scoreData.get("timeKeeper")) ? scoreData.get("timeKeeper") : "");
            data.put("scorer", JsValues.truthy(scoreData.get("scorer")) ? scoreData.get("scorer") : "");
            data.put("remarks", JsValues.truthy(scoreData.get("remarks")) ? scoreData.get("remarks") : "");
            data.put("isLocked", JsValues.truthy(scoreData.get("isLocked")) ? scoreData.get("isLocked") : false);
            Document existing = compat.findOne(mongo.getDb(), MODEL, compat.notDeleted(MODEL, identity), null);

            if (existing != null && JsValues.truthy(existing.get("isLocked"))) {
                throw ApiException.of(ErrorCode.VALIDATION_ERROR, "Scores are locked and cannot be modified", Map.of());
            }
            Set<String> lockedAlready = new LinkedHashSet<>();
            for (Object a : list(existing == null ? null : existing.get("lockedApparatus"))) {
                lockedAlready.add(Ranking.apparatusKey(a));
            }
            Set<String> blocked = new LinkedHashSet<>();
            for (Map<String, Object> ps : processed) {
                String a = Ranking.apparatusKey(ps.get("apparatus"));
                if (lockedAlready.contains(a)) {
                    blocked.add(a);
                }
            }
            if (!blocked.isEmpty()) {
                throw ApiException.of(
                        ErrorCode.VALIDATION_ERROR,
                        "Scores for " + String.join(", ", blocked) + " are locked and cannot be modified",
                        Map.of());
            }
            // Competition II / III: the athlete the Scorer locked, and only them
            Set<String> athleteBlocked = new LinkedHashSet<>();
            List<Object> sheetRows = list(existing == null ? null : existing.get("playerScores"));
            for (Map<String, Object> ps : processed) {
                int i = squadPlace(sheetRows, ps);
                if (i >= 0 && Boolean.TRUE.equals(JsValues.get(sheetRows.get(i), "scorerLocked"))) {
                    athleteBlocked.add(
                            JsValues.truthy(ps.get("playerName"))
                                    ? JsValues.string(ps.get("playerName"))
                                    : "this athlete");
                }
            }
            if (!athleteBlocked.isEmpty()) {
                throw ApiException.of(
                        ErrorCode.VALIDATION_ERROR,
                        "Scores for " + String.join(", ", athleteBlocked) + " are locked and cannot be modified",
                        Map.of());
            }
            if (scorerTimeOnly && wantsLock) {
                List<Object> stored = list(existing == null ? null : existing.get("playerScores"));
                List<String> waiting = new ArrayList<>();
                for (Map<String, Object> ps : processed) {
                    int i = squadPlace(stored, ps);
                    Map<String, Object> s = i >= 0 ? map(stored.get(i)) : Map.of();
                    if (!(i >= 0
                            && (JsValues.truthy(s.get("isAbsent"))
                                    || num(JsValues.get(s.get("judgeScores"), "seniorJudge")) > 0))) {
                        waiting.add(
                                JsValues.truthy(ps.get("playerName"))
                                        ? JsValues.string(ps.get("playerName"))
                                        : "an athlete");
                    }
                }
                if (!waiting.isEmpty()) {
                    throw ApiException.of(
                            ErrorCode.VALIDATION_ERROR,
                            "The Senior Judge has not marked " + String.join(", ", waiting)
                                    + " yet. Lock & Submit waits for every Senior Judge mark.",
                            Map.of());
                }
            }
            Set<String> lockedAfter = new LinkedHashSet<>(lockedAlready);
            boolean perAthleteLock = !"Competition I".equals(typeKey);
            if (wantsLock && !perAthleteLock) {
                for (Map<String, Object> ps : processed) {
                    lockedAfter.add(Ranking.apparatusKey(ps.get("apparatus")));
                }
            }
            data.put("lockedApparatus", new ArrayList<>(lockedAfter));

            if (existing != null) {
                List<Object> mergedRows = merged(
                        r,
                        existing,
                        processed,
                        scorerTimeOnly,
                        countSlipEdit,
                        isFinalSubmit,
                        allowFinalizedEdit,
                        Boolean.TRUE.equals(scoreData.get("finalSubmitFromStored")),
                        sentPanelSize);
                if (perAthleteLock && wantsLock) {
                    stampAthleteLocks(mergedRows, processed);
                }
                data.put("playerScores", mergedRows);
                data.put("isLocked", existing.get("isLocked"));
                data.put("timeKeeper", nullish(scoreData.get("timeKeeper"), nullish(existing.get("timeKeeper"), "")));
                data.put("scorer", nullish(scoreData.get("scorer"), nullish(existing.get("scorer"), "")));
                data.put("remarks", nullish(scoreData.get("remarks"), nullish(existing.get("remarks"), "")));
                data.put(
                        "judgeDetails",
                        panelRecord(nullish(
                                scoreData.get("judgeDetails"),
                                nullish(existing.get("judgeDetails"), new LinkedHashMap<>()))));
                Map<String, Object> guard = new LinkedHashMap<>();
                guard.put("_id", existing.get("_id"));
                if (existing.get("__v") instanceof Number v) {
                    guard.put("__v", v);
                }
                Map<String, Object> mutable = new LinkedHashMap<>(data);
                for (String k : List.of("competition", "teamId", "gender", "ageGroup", "competitionType")) {
                    mutable.remove(k);
                }
                Map<String, Object> update = new LinkedHashMap<>();
                update.put("$set", mutable);
                update.put("$inc", Map.of("__v", 1));
                UpdateResult result = compat.updateOne(mongo.getDb(), MODEL, guard, update, false);
                if (result.getMatchedCount() == 0) {
                    pauseBeforeRetry(attempt); // another judge's write won: retry against fresh state
                    continue;
                }
                saved = compat.findById(mongo.getDb(), MODEL, Objects.requireNonNull(existing.get("_id")), null);
            } else {
                data.put("isLocked", false);
                if (isFinalSubmit) {
                    List<Object> rows = new ArrayList<>();
                    for (Map<String, Object> ps : processed) {
                        Map<String, Object> row = copy(ps);
                        row.put("isFinalized", true);
                        row.put("finalizedAt", JsValues.truthy(ps.get("finalizedAt")) ? ps.get("finalizedAt") : now());
                        rows.add(row);
                    }
                    data.put("playerScores", rows);
                }
                if (perAthleteLock && wantsLock) {
                    stampAthleteLocks(list(data.get("playerScores")), processed);
                }
                try {
                    savedObject = compat.toObject(MODEL, compat.insertOne(mongo.getDb(), MODEL, data));
                } catch (MongoWriteException e) {
                    // two judges raced to create the sheet: the loser merges onto the winner's
                    if (e.getError().getCode() == 11000 && attempt < MAX_SAVE_ATTEMPTS) {
                        pauseBeforeRetry(attempt);
                        continue;
                    }
                    throw e;
                }
            }
        }
        Map<String, Object> out = savedObject != null ? savedObject : saved;
        if (out == null) {
            throw ApiException.of(
                    ErrorCode.VALIDATION_ERROR,
                    "Could not save scores because another judge is submitting for the same performer. Please try again.",
                    Map.of());
        }

        broadcasts.saved(scoreData, processed);
        Map<String, Object> hook = new LinkedHashMap<>();
        hook.put("competition", scoreData.get("competition"));
        hook.put("competitionType", scoreData.get("competitionType"));
        hook.put("gender", scoreData.get("gender"));
        hook.put("ageGroup", scoreData.get("ageGroup"));
        hook.put("playerScores", processed);
        changes.after(hook);

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("scoreId", out.get("_id"));
        response.put("isLocked", out.get("isLocked"));
        response.put(
                "lockedApparatus",
                JsValues.truthy(out.get("lockedApparatus")) ? out.get("lockedApparatus") : List.of());
        response.put("playerScores", out.get("playerScores"));
        return response;
    }

    private static Map<String, Object> zeroScoreBreakdown() {
        Map<String, Object> difficulty = new LinkedHashMap<>();
        for (String k : List.of("aClass", "bClass", "cClass", "total")) {
            difficulty.put(k, 0);
        }
        Map<String, Object> combination = new LinkedHashMap<>();
        for (String k : List.of(
                "fullApparatusUtilization",
                "rightLeftExecution",
                "forwardBackwardFlexibility",
                "minimumElementCount")) {
            combination.put(k, false);
        }
        combination.put("total", 0);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("difficulty", difficulty);
        out.put("combination", combination);
        out.put("execution", 0);
        out.put("originality", 0);
        return out;
    }

    /** {@code stampAthleteLocks(rows)}: Competition II / III, the rows this write sent are locked by the Scorer. */
    private void stampAthleteLocks(List<Object> rows, List<Map<String, Object>> sent) {
        for (Map<String, Object> ps : sent) {
            int i = squadPlace(rows, ps);
            if (i >= 0) {
                map(rows.get(i)).put("scorerLocked", true);
            }
        }
    }

    /** {@code absentRow(row)}: every value 0, final for the whole panel. */
    private Map<String, Object> absentRow(Map<String, Object> row, @Nullable Object seated) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("playerId", row.get("playerId"));
        out.put("playerName", row.get("playerName"));
        out.put("apparatus", JsValues.truthy(row.get("apparatus")) ? row.get("apparatus") : "Pole Mallakhamb");
        out.put("isAbsent", true);
        out.put("time", "0");
        Map<String, Object> zeros = new LinkedHashMap<>();
        for (String k : List.of("seniorJudge", "judge1", "judge2", "judge3", "judge4")) {
            zeros.put(k, 0);
        }
        out.put("judgeScores", zeros);
        out.put("judgeSlips", new ArrayList<>());
        out.put("breakdown", null);
        // not the schema default, whose combination is the full 1.60
        out.put("scoreBreakdown", zeroScoreBreakdown());
        out.put("executionAverage", 0);
        out.put("baseScore", 0);
        out.put("baseScoreApplied", false);
        out.put("toleranceUsed", 0);
        out.put("averageMarks", 0);
        out.put("deduction", 0);
        out.put("otherDeduction", 0);
        out.put("finalScore", 0);
        out.put("panelSize", JsValues.or(seated, row.get("panelSize")));
        out.put("isFinalized", true);
        out.put("finalizedAt", now());
        return out;
    }

    /** {@code buildMergedPlayerScores(existingScore)}. */
    private List<Object> merged(
            Rulebook r,
            Document existing,
            List<Map<String, Object>> processed,
            boolean scorerTimeOnly,
            boolean countSlipEdit,
            boolean isFinalSubmit,
            boolean allowFinalizedEdit,
            boolean finalFromStored,
            @Nullable Object sentPanelSize) {
        List<Object> rows = list(existing.get("playerScores"));
        for (Map<String, Object> incoming : processed) {
            int i = squadPlace(rows, incoming);
            if (i < 0) {
                if (finalFromStored) {
                    throw ApiException.of(
                            ErrorCode.VALIDATION_ERROR,
                            "Cannot Final Submit "
                                    + (JsValues.truthy(incoming.get("playerName"))
                                            ? JsValues.string(incoming.get("playerName"))
                                            : "this athlete")
                                    + " yet: no judge's slip is stored",
                            Map.of());
                }
                Map<String, Object> fresh = incoming;
                if (JsValues.truthy(sentPanelSize) && !JsValues.truthy(fresh.get("panelSize"))) {
                    fresh.put("panelSize", sentPanelSize);
                }
                if (isFinalSubmit) {
                    fresh.put("isFinalized", true);
                    fresh.put(
                            "finalizedAt",
                            JsValues.truthy(fresh.get("finalizedAt")) ? fresh.get("finalizedAt") : now());
                }
                rows.add(fresh);
                continue;
            }
            Map<String, Object> stored = map(rows.get(i));
            String name = JsValues.truthy(stored.get("playerName")) ? JsValues.string(stored.get("playerName")) : null;
            if (JsValues.truthy(stored.get("isFinalized")) && !isFinalSubmit && !allowFinalizedEdit) {
                throw ApiException.of(
                        ErrorCode.VALIDATION_ERROR,
                        "Scores for " + (name == null ? "this player" : name) + " are finalized and locked",
                        Map.of());
            }
            if (JsValues.truthy(incoming.get("isAbsent"))) {
                if (JsValues.truthy(stored.get("isFinalized"))
                        && !JsValues.truthy(stored.get("isAbsent"))
                        && !allowFinalizedEdit) {
                    throw ApiException.of(
                            ErrorCode.VALIDATION_ERROR,
                            "Scores for " + (name == null ? "this player" : name)
                                    + " are already final. Ask the admin to unlock the athlete first.",
                            Map.of());
                }
                rows.set(i, incoming);
                continue;
            }
            if (JsValues.truthy(stored.get("isAbsent"))) {
                continue;
            }
            if (scorerTimeOnly) {
                Object time = JsValues.or(incoming.get("time"), stored.get("time"), "");
                double other = incoming.containsKey("otherDeduction")
                        ? otherDeductionOf(incoming.get("otherDeduction"))
                        : num(stored.get("otherDeduction"));
                Object panelSize = JsValues.or(incoming.get("panelSize"), stored.get("panelSize"), sentPanelSize);
                Map<String, Object> input = copy(stored);
                input.put("time", time);
                input.put("deduction", timeDeductionOf(r, time));
                input.put("otherDeduction", other);
                input.put("panelSize", panelSize);
                Map<String, Object> options = new LinkedHashMap<>();
                options.put("panelSize", panelSize == null ? Js.UNDEFINED : panelSize);
                Map<String, Object> row = Scoring.calculateCompletePlayerScore(r, input, options);
                row.put("finalScore", finalOf(row));
                rows.set(i, row);
                continue;
            }
            if (finalFromStored) {
                // the Senior Judge locks the marks the server holds, never the copy on their phone
                double size = num(JsValues.or(incoming.get("panelSize"), stored.get("panelSize")));
                size = Double.isNaN(size) ? 0 : size;
                List<String> waiting = new ArrayList<>();
                if (size >= 3) {
                    for (int k = 0; k < Math.min(size, PANEL_FIELDS.size()); k++) {
                        if (!(Js.toNumber(JsValues.get(stored.get("judgeScores"), PANEL_FIELDS.get(k))) > 0)) {
                            waiting.add(PANEL_LABELS.get(k));
                        }
                    }
                } else {
                    waiting.add("the panel size");
                }
                if (!waiting.isEmpty()) {
                    throw ApiException.of(
                            ErrorCode.VALIDATION_ERROR,
                            "Cannot Final Submit " + (name == null ? "this athlete" : name) + " yet: waiting for "
                                    + String.join(", ", waiting),
                            Map.of());
                }
                Map<String, Object> input = copy(stored);
                input.put("panelSize", size);
                Map<String, Object> options = new LinkedHashMap<>();
                options.put("panelSize", size);
                Map<String, Object> row = Scoring.calculateCompletePlayerScore(r, input, options);
                row.put("finalScore", finalOf(row));
                row.put("isFinalized", true);
                row.put("finalizedAt", now());
                rows.set(i, row);
                continue;
            }
            List<Object> slips = list(stored.get("judgeSlips"));
            for (Object o : list(incoming.get("judgeSlips"))) {
                Map<String, Object> slip = map(o);
                int idx = -1;
                for (int k = 0; k < slips.size(); k++) {
                    if (Objects.equals(JsValues.get(slips.get(k), "judgeRole"), slip.get("judgeRole"))) {
                        idx = k;
                        break;
                    }
                }
                if (idx >= 0) {
                    Map<String, Object> prior = copy(slips.get(idx));
                    double editCount = num(prior.get("editCount"));
                    // the same slip sent again (a retry on a weak link, a double tap) is not an edit
                    boolean sameSlip = Js.toNumber(prior.get("total")) == Js.toNumber(slip.get("total"))
                            && Objects.equals(canon(prior.get("breakdown")), canon(slip.get("breakdown")));
                    if (countSlipEdit && Js.toNumber(prior.get("total")) > 0 && !sameSlip) {
                        if (editCount >= ScoreLocks.SLIP_EDIT_LIMIT) {
                            Map<String, Object> details = new LinkedHashMap<>();
                            details.put("code", "EDIT_LIMIT_REACHED");
                            details.put("limit", ScoreLocks.SLIP_EDIT_LIMIT);
                            throw ApiException.of(
                                    ErrorCode.BUSINESS_RULE_VIOLATION,
                                    "You have used all " + ScoreLocks.SLIP_EDIT_LIMIT + " edits for "
                                            + (name == null ? "this athlete" : name)
                                            + ". Ask the admin to restore your edits.",
                                    details);
                        }
                        editCount += 1;
                    }
                    Map<String, Object> next = copy(prior);
                    next.putAll(slip);
                    next.put("editCount", editCount);
                    slips.set(idx, next);
                } else {
                    Map<String, Object> fresh = copy(slip);
                    fresh.remove("editCount");
                    fresh.put("editCount", 0);
                    slips.add(fresh);
                }
            }
            Map<String, Object> row = copy(stored);
            row.putAll(incoming);
            Map<String, Object> marks = copy(stored.get("judgeScores"));
            marks.putAll(map(incoming.get("judgeScores")));
            row.put("judgeScores", marks);
            if (slips.isEmpty()) {
                setOrDrop(row, "judgeSlips", stored, "judgeSlips");
            } else {
                row.put("judgeSlips", slips);
            }
            setOrDrop(row, "time", truthy(incoming, "time") ? incoming : stored, "time");
            setOrDrop(row, "deduction", incoming.containsKey("deduction") ? incoming : stored, "deduction");
            setOrDrop(
                    row,
                    "otherDeduction",
                    incoming.containsKey("otherDeduction") ? incoming : stored,
                    "otherDeduction");
            setOrDrop(row, "breakdown", truthy(incoming, "breakdown") ? incoming : stored, "breakdown");
            if (truthy(incoming, "panelSize")) {
                row.put("panelSize", incoming.get("panelSize"));
            } else if (JsValues.truthy(sentPanelSize)) {
                row.put("panelSize", sentPanelSize);
            } else {
                setOrDrop(row, "panelSize", stored, "panelSize");
            }
            if (isFinalSubmit) {
                row.put("isFinalized", true);
                row.put("finalizedAt", truthy(incoming, "finalizedAt") ? incoming.get("finalizedAt") : now());
            } else {
                setOrDrop(row, "isFinalized", incoming.get("isFinalized") != null ? incoming : stored, "isFinalized");
                setOrDrop(row, "finalizedAt", truthy(incoming, "finalizedAt") ? incoming : stored, "finalizedAt");
            }
            row.put("finalScore", finalOf(row));
            rows.set(i, row);
        }
        return rows;
    }

    private static final List<String> PANEL_FIELDS = List.of("seniorJudge", "judge1", "judge2", "judge3", "judge4");
    private static final List<String> PANEL_LABELS =
            List.of("Senior Judge", "Judge 1", "Judge 2", "Judge 3", "Judge 4");

    /**
     * scoring.service.js {@code sameMarks} canon: key order and {@code _id}s ignored, empty objects and undefined
     * fields dropped (Mongo drops them on save), numbers compared in thousandths.
     */
    private static @Nullable Object canon(@Nullable Object v) {
        if (v instanceof List<?> l) {
            List<Object> out = new ArrayList<>();
            l.forEach(x -> out.add(canon(x)));
            return out;
        }
        if (v instanceof Map<?, ?> m) {
            Map<String, Object> out = new java.util.TreeMap<>();
            for (Map.Entry<?, ?> e : m.entrySet()) {
                String k = String.valueOf(e.getKey());
                if (k.equals("_id") || Js.isUndefined(e.getValue())) {
                    continue;
                }
                Object c = canon(e.getValue());
                if (!(c instanceof Map<?, ?> cm && cm.isEmpty())) {
                    out.put(k, c);
                }
            }
            return out;
        }
        return v instanceof Number n ? (Object) Math.round(n.doubleValue() * 1000) : v;
    }

    private static boolean truthy(Map<String, Object> m, String key) {
        return JsValues.truthy(m.get(key));
    }

    /** {@code row[key] = from[key]}, where a key {@code from} lacks is JS undefined: the key goes. */
    private static void setOrDrop(Map<String, Object> row, String key, Map<String, Object> from, String fromKey) {
        if (from.containsKey(fromKey)) {
            row.put(key, from.get(fromKey));
        } else {
            row.remove(key);
        }
    }

    /** user-projection.util.js {@code panelRecord(details)}: the record minus each entry's email and phone. */
    static @Nullable Object panelRecord(@Nullable Object details) {
        if (details instanceof List<?> l) {
            return l.stream().map(ScoreSaves::clean).toList();
        }
        return details instanceof Map<?, ?> ? clean(details) : details;
    }

    private static @Nullable Object clean(@Nullable Object entry) {
        if (!(entry instanceof Map<?, ?>)) {
            return entry;
        }
        Map<String, Object> rest = copy(entry);
        rest.remove("email");
        rest.remove("phone");
        return rest;
    }

    /** {@code pauseBeforeRetry(attempt)}: a short jittered wait, so racing writers serialize. */
    private static void pauseBeforeRetry(int attempt) {
        try {
            Thread.sleep((long) (ThreadLocalRandom.current().nextDouble() * Math.min(attempt, 4) * 25));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
