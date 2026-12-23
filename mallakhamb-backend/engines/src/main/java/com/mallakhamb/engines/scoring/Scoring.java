package com.mallakhamb.engines.scoring;

import com.mallakhamb.engines.js.Js;
import com.mallakhamb.engines.js.JsTypeError;
import com.mallakhamb.engines.rulebook.Rulebook;
import com.mallakhamb.kernel.number.JsNumber;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * A performance's score (calculation.util.js {@code calculateIndividualScore}; calculation.service.js
 * {@code calculateFinalScore}, {@code calculateTimeDeduction}, {@code calculateCompletePlayerScore}; cop-rules.js
 * {@code getTolerance}, {@code getTimeDeduction}): the panel method by panel size, the execution average, the Chief's
 * tolerance and the base score, the time deduction, the final score to three decimals. The tolerance and time tables
 * come from the {@link Rulebook}. Inputs are JS values ({@link Js}) and the arithmetic is JS's, in the same order, so a
 * stored string mark behaves as it does in Node. Held to {@code golden/<edition>/scoring/*.jsonl}.
 */
public final class Scoring {

    static final List<String> SLOTS = List.of("seniorJudge", "judge1", "judge2", "judge3", "judge4", "judge5");

    private Scoring() {}

    // ---- the COP tables ------------------------------------------------------------------------------------------

    /** {@code getTolerance(avgScore)}: the allowed spread for the average, rounded to the hundredth first. */
    public static double getTolerance(Rulebook r, @Nullable Object avgScore) {
        double n = Js.toNumber(avgScore);
        double s = JsNumber.round((Double.isNaN(n) || n == 0 ? 0 : n) * 100) / 100;
        for (Rulebook.ToleranceTier t : r.tolerance().tiers()) {
            if (s >= t.minAverage()) {
                return t.allowed();
            }
        }
        return r.tolerance().belowMinimum();
    }

    /** {@code getTimeDeduction(overageSeconds)}: by tier; past the last tier, the maximum. */
    public static double getTimeDeduction(Rulebook r, @Nullable Object overageSeconds) {
        double n = Js.toNumber(overageSeconds);
        double over = Double.isNaN(n) || n == 0 ? 0 : n;
        if (over <= 0) {
            return 0;
        }
        for (Rulebook.DeductionTier t : r.time().deductionTiers()) {
            if (over <= t.overUpToSeconds()) {
                return t.deduction();
            }
        }
        return r.time().maximumDeduction();
    }

    // ---- the panel ----------------------------------------------------------------------------------------------

    private static Map<String, Object> noScore() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("executionAverage", 0.0);
        out.put("baseScore", 0.0);
        out.put("baseScoreApplied", false);
        out.put("toleranceUsed", 0.0);
        out.put("averageMarks", 0.0);
        out.put("method", null);
        return out;
    }

    /** {@code judgeScores.slot || 0}. */
    private static Object mark(@Nullable Object judgeScores, String slot) {
        Object v = Js.get(judgeScores, slot);
        return Js.truthy(v) && v != null ? v : 0.0;
    }

    /** {@code marks.reduce((sum, s) => sum + s, 0) / marks.length}, with JS's {@code +}. */
    private static double average(List<Object> marks) {
        Object sum = 0.0;
        for (Object s : marks) {
            sum = Js.add(sum, s);
        }
        return Js.toNumber(sum) / marks.size();
    }

    /** {@code [...marks].sort((a, b) => a - b)} (stable; the marks here all coerce to positive numbers). */
    private static List<Object> sorted(List<Object> marks) {
        List<Object> out = new ArrayList<>(marks);
        out.sort((a, b) -> {
            double d = Js.sub(a, b);
            return Double.isNaN(d) ? 0 : Double.compare(d, 0);
        });
        return out;
    }

    /**
     * {@code calculateIndividualScore(judgeScores, panelSize)}: 3 judges, the plain average; 5, the middle two of the
     * four evaluators; 4, the Chief's mark as the fourth evaluator, then the same. For 4 and 5, a Chief further from
     * the average than the tolerance moves the marks to the base score (their mean).
     */
    public static Map<String, Object> calculateIndividualScore(
            Rulebook r, @Nullable Object judgeScores, @Nullable Object panelSize) {
        if (!Js.truthy(judgeScores)) {
            return noScore();
        }
        List<Object> all = new ArrayList<>();
        for (String slot : SLOTS) {
            all.add(mark(judgeScores, slot));
        }
        Object size = panelSize;
        if (Js.isUndefined(size)) {
            long nonZero = all.stream().filter(s -> Js.greaterThan(s, 0.0)).count();
            size = nonZero == 3 ? 3.0 : nonZero >= 4 ? 4.0 : 0.0;
        }
        if (Js.isNumber(size) && Js.num(size) == 3) {
            List<Object> totals = new ArrayList<>();
            for (Object s : all) {
                if (Js.greaterThan(s, 0.0)) {
                    totals.add(s);
                }
            }
            if (totals.size() < 3) {
                return noScore();
            }
            double avg = average(totals);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("executionAverage", Js.fixed(avg, 3));
            out.put("baseScore", 0.0);
            out.put("baseScoreApplied", false);
            out.put("toleranceUsed", 0.0);
            out.put("averageMarks", Js.fixed(avg, 3));
            out.put("method", "3_JUDGE_SIMPLE_AVERAGE");
            return out;
        }
        Object senior = mark(judgeScores, "seniorJudge");
        List<Object> eval = new ArrayList<>();
        for (String slot : SLOTS.subList(1, SLOTS.size())) {
            Object s = mark(judgeScores, slot);
            if (Js.greaterThan(s, 0.0)) {
                eval.add(s);
            }
        }
        boolean four = Js.greaterThan(senior, 0.0) && eval.size() == 3;
        boolean five = Js.greaterThan(senior, 0.0) && eval.size() == 4;
        if (!Js.truthy(senior) || (!four && !five)) {
            return noScore();
        }
        List<Object> middle;
        String method;
        if (five) {
            middle = sorted(eval).subList(1, 3);
            method = "5_JUDGE_STANDARD_COP";
        } else {
            List<Object> pool = new ArrayList<>(eval);
            pool.add(senior);
            middle = sorted(pool).subList(1, 3);
            method = "4_JUDGE_AS_5_JUDGE_EQUIVALENT";
        }
        double avg = average(middle);
        double tolerance = getTolerance(r, avg);
        double difference = Math.abs(avg - Js.toNumber(senior));
        boolean baseScoreApplied = false;
        double averageMarks = avg;
        // in thousandths: on floats 8.4 - 8.2 is 0.2000000000000011, and a gap equal to the tolerance is no breach
        if (JsNumber.round(difference * 1000) > JsNumber.round(tolerance * 1000)) {
            baseScoreApplied = true;
            averageMarks = Js.toNumber(Js.add(avg, senior)) / 2;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("executionAverage", Js.fixed(avg, 3));
        out.put("baseScore", baseScoreApplied ? Js.fixed(averageMarks, 3) : 0.0);
        out.put("baseScoreApplied", baseScoreApplied);
        out.put("toleranceUsed", tolerance);
        out.put("averageMarks", Js.fixed(averageMarks, 3));
        out.put("method", method);
        return out;
    }

    // ---- the final score ----------------------------------------------------------------------------------------

    /** {@code calculateFinalScore(playerScore)}: average marks less both deductions, not below 0, to 3 decimals. */
    public static double calculateFinalScore(@Nullable Object playerScore) {
        if (Js.isNullish(playerScore)) {
            throw JsTypeError.readOf(playerScore, "averageMarks");
        }
        Object am = Js.get(playerScore, "averageMarks");
        Object averageMarks = Js.truthy(am) ? am : 0.0;
        double deduction = orZero(Js.toNumber(Js.get(playerScore, "deduction")));
        double otherDeduction = orZero(Js.toNumber(Js.get(playerScore, "otherDeduction")));
        double finalScore = jsMax0(Js.sub(Js.sub(averageMarks, deduction), otherDeduction));
        return Js.fixed(finalScore, 3);
    }

    /** {@code Number(x) || 0}. */
    private static double orZero(double n) {
        return Double.isNaN(n) || n == 0 ? 0 : n;
    }

    /** {@code Math.max(0, x)}: NaN stays NaN; -0 and 0 give 0. */
    private static double jsMax0(double x) {
        if (Double.isNaN(x)) {
            return Double.NaN;
        }
        return x > 0 ? x : 0;
    }

    /**
     * {@code calculateTimeDeduction(time, maxTime)}: over the limit only, by tier. Short of the 60 s minimum costs
     * nothing (owner rule 2026-12-12; the under-60 deduction of 2026-09-26 is gone; the minimum stays rulebook data).
     */
    public static double calculateTimeDeduction(Rulebook r, @Nullable Object time, @Nullable Object maxTime) {
        Object limit = Js.isUndefined(maxTime) ? (Object) r.time().limitSeconds() : maxTime;
        double seconds = 0;
        if (time instanceof String s) {
            String[] parts = s.split(":", -1);
            if (parts.length == 2) {
                double minutes = JsNumber.parseInt10(parts[0]);
                double secs = JsNumber.parseInt10(parts[1]);
                seconds = minutes * 60 + secs;
            } else {
                seconds = Js.parseFloat(s);
            }
        } else if (Js.isNumber(time)) {
            seconds = Js.num(time);
        }
        return getTimeDeduction(r, Js.sub(seconds, limit));
    }

    /**
     * {@code calculateCompletePlayerScore(playerScoreData, options)}: the panel's marks, the time deduction for
     * reference, and the final score; a computed final of 0 keeps a positive stored one (a Scorer-entered score).
     */
    public static Map<String, Object> calculateCompletePlayerScore(
            Rulebook r, @Nullable Object playerScoreData, @Nullable Object options) {
        Object opts = Js.isUndefined(options) ? new LinkedHashMap<String, Object>() : options;
        if (opts == null) {
            throw new JsTypeError("Cannot destructure property 'maxTime' of 'options' as it is null.");
        }
        Object mt = Js.get(opts, "maxTime");
        Object maxTime = Js.isUndefined(mt) ? (Object) r.time().limitSeconds() : mt;
        Map<String, Object> result = new LinkedHashMap<>();
        if (playerScoreData instanceof Map<?, ?> m) {
            m.forEach((k, v) -> result.put(String.valueOf(k), v));
        }
        if (Js.truthy(result.get("judgeScores"))) {
            Object size = Js.truthy(result.get("panelSize")) ? result.get("panelSize") : Js.get(opts, "panelSize");
            Map<String, Object> cop = calculateIndividualScore(r, result.get("judgeScores"), size);
            for (String k :
                    List.of("executionAverage", "baseScore", "baseScoreApplied", "toleranceUsed", "averageMarks")) {
                result.put(k, cop.get(k));
            }
        }
        if (Js.truthy(result.get("time"))) {
            result.put("deductionReference", calculateTimeDeduction(r, result.get("time"), maxTime));
        }
        double computed = calculateFinalScore(result);
        if (!(computed > 0) && Js.isNullish(playerScoreData)) {
            throw JsTypeError.readOf(playerScoreData, "finalScore");
        }
        Object stored = Js.get(playerScoreData, "finalScore");
        if (computed > 0) {
            result.put("finalScore", computed);
        } else if (Js.isNumber(stored) && Js.num(stored) > 0) {
            result.put("finalScore", Js.fixed(Js.num(stored), 3));
            if (!Js.truthy(result.get("averageMarks"))) {
                result.put("averageMarks", result.get("finalScore"));
            }
        } else {
            result.put("finalScore", computed);
        }
        return result;
    }
}
