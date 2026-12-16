package com.mallakhamb.modules.scoring.application;

import com.mallakhamb.engines.js.Js;
import com.mallakhamb.engines.ranking.Ranking;
import com.mallakhamb.engines.rulebook.Rulebook;
import com.mallakhamb.engines.scoring.Scoring;
import com.mallakhamb.kernel.number.JsNumber;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/** player-row.util.js: a score row as the boards show it, and its rank. */
public final class PlayerRows {

    private PlayerRows() {}

    /**
     * {@code enrichPlayerScore(ps)}: a copy; a row still being scored (judge marks, no stored average) gets the
     * computed breakdown, and a final when it has none.
     */
    public static Map<String, Object> enrich(Rulebook r, Map<?, ?> ps) {
        Map<String, Object> row = new LinkedHashMap<>();
        ps.forEach((k, v) -> row.put(String.valueOf(k), v));
        Object marks = row.get("judgeScores");
        boolean hasJudges = false;
        if (Js.truthy(marks) && marks instanceof Map<?, ?> m) {
            for (Object v : m.values()) {
                hasJudges |= Js.toNumber(v) > 0;
            }
        }
        if (!hasJudges) {
            return row;
        }
        if (Js.greaterThan(row.get("finalScore"), 0.0) && Js.greaterThan(row.get("averageMarks"), 0.0)) {
            return row;
        }
        Object panelSize = Js.truthy(row.get("panelSize")) ? row.get("panelSize") : Js.UNDEFINED;
        Map<String, Object> calculated = Scoring.calculateIndividualScore(r, marks, panelSize);
        if (Js.greaterThan(calculated.get("averageMarks"), 0.0)) {
            for (String k :
                    List.of("executionAverage", "baseScore", "baseScoreApplied", "toleranceUsed", "averageMarks")) {
                row.put(k, calculated.get(k));
            }
            if (!Js.greaterThan(row.get("finalScore"), 0.0)) {
                double total = Js.toNumber(calculated.get("averageMarks"))
                        - numberOr0(row.get("deduction"))
                        - numberOr0(row.get("otherDeduction"));
                row.put("finalScore", Math.max(0, Double.parseDouble(JsNumber.toFixed(total, 3))));
            }
        }
        return row;
    }

    /**
     * {@code rankPlayerRows(rows, competitionType, { draws })}: each row gets {@code rank} and {@code tieBreakInfo},
     * ranked within its apparatus.
     */
    public static void rank(
            Rulebook r, List<Map<String, Object>> rows, @Nullable Object competitionType, List<?> draws) {
        if (rows.isEmpty()) {
            return;
        }
        List<Object> indexed = new ArrayList<>();
        for (int i = 0; i < rows.size(); i++) {
            Map<String, Object> copy = new LinkedHashMap<>(rows.get(i));
            copy.put("__rowIndex", i);
            indexed.add(copy);
        }
        Map<String, Object> options = new LinkedHashMap<>();
        options.put("draws", draws);
        Object type = Js.isUndefined(competitionType) || competitionType == null ? "Competition II" : competitionType;
        for (Object result : Ranking.calculateIndividualRankingsByApparatus(r, indexed, type, options)) {
            Object index = Js.get(result, "__rowIndex");
            if (!(index instanceof Number n) || n.intValue() >= rows.size()) {
                continue;
            }
            Map<String, Object> row = rows.get(n.intValue());
            row.put("rank", Js.get(result, "rank"));
            Object info = Js.get(result, "tieBreakInfo");
            row.put("tieBreakInfo", Js.truthy(info) ? info : null);
        }
    }

    /** {@code Number(v) || 0}. */
    private static double numberOr0(@Nullable Object v) {
        double d = Js.toNumber(v);
        return Double.isNaN(d) ? 0 : d;
    }
}
