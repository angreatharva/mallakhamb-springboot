package com.mallakhamb.modules.stats.application;

import com.mallakhamb.engines.js.JsSort;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/** judge-lean.util.js: the small statistics the stats tabs use (JS number semantics). */
final class JudgeLean {

    private JudgeLean() {}

    static final int MIN_PERFORMANCES = 6;
    static final double MIN_LEAN = 0.30;
    static final int MIN_OTHER_JUDGES = 2;

    /** {@code THRESHOLDS}, as sent to the client. */
    static Map<String, Object> thresholds() {
        Map<String, Object> t = new LinkedHashMap<>();
        t.put("minPerformances", MIN_PERFORMANCES);
        t.put("minLean", MIN_LEAN);
        t.put("confidence", 0.90);
        t.put("minOtherJudges", MIN_OTHER_JUDGES);
        return t;
    }

    /** {@code SECTIONS}: a deviation's keys, in order. */
    static final List<String> SECTIONS = List.of("total", "difficulty", "combination", "execution");

    /** One-sided 95% t critical values by degrees of freedom (index 0 unused). */
    private static final double[] T_95 = {
        Double.NaN,
        6.314,
        2.920,
        2.353,
        2.132,
        2.015,
        1.943,
        1.895,
        1.860,
        1.833,
        1.812,
        1.796,
        1.782,
        1.771,
        1.761,
        1.753,
        1.746,
        1.740,
        1.734,
        1.729,
        1.725,
        1.721,
        1.717,
        1.714,
        1.711,
        1.708,
        1.706,
        1.703,
        1.701,
        1.699,
        1.697
    };

    /** {@code round3(value)}: three decimals, null for a value that is not a finite number. */
    static @Nullable Double round3(@Nullable Double value) {
        return value == null || !Double.isFinite(value) ? null : Math.round(value * 1000) / 1000.0;
    }

    /** {@code mean(values)}: null for none. */
    static @Nullable Double mean(List<Double> values) {
        if (values.isEmpty()) {
            return null;
        }
        double sum = 0;
        for (double v : values) {
            sum += v;
        }
        return sum / values.size();
    }

    /** {@code median(values)}: null for none. */
    static @Nullable Double median(List<Double> values) {
        if (values.isEmpty()) {
            return null;
        }
        List<Double> sorted = new ArrayList<>(values);
        JsSort.sort(sorted, (a, b) -> a - b);
        int mid = sorted.size() / 2;
        return sorted.size() % 2 == 1 ? sorted.get(mid) : (sorted.get(mid - 1) + sorted.get(mid)) / 2;
    }

    /** {@code variance(values)}: the sample variance; null under two values. */
    static @Nullable Double variance(List<Double> values) {
        if (values.size() < 2) {
            return null;
        }
        double m = java.util.Objects.requireNonNull(mean(values));
        double sum = 0;
        for (double v : values) {
            sum += Math.pow(v - m, 2);
        }
        return sum / (values.size() - 1);
    }

    /** {@code tCritical(df)}: null under one degree of freedom; 1.645 past the table. */
    static @Nullable Double tCritical(int df) {
        if (df < 1) {
            return null;
        }
        return df < T_95.length ? T_95[df] : 1.645;
    }

    /** {@code describe(values)}: n, mean, mean of the absolute values, and the mean's 90% interval. */
    static Map<String, Object> describe(List<Double> values) {
        int n = values.size();
        Double m = mean(values);
        Double v = variance(values);
        Double t = tCritical(n - 1);
        Double half = v != null && t != null ? t * Math.sqrt(v / n) : null;
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("n", n);
        out.put("mean", round3(m));
        out.put("meanAbs", round3(mean(values.stream().map(Math::abs).toList())));
        out.put("ci", half == null || m == null ? null : java.util.Arrays.asList(round3(m - half), round3(m + half)));
        return out;
    }

    /**
     * {@code compareGroups(inGroup, outGroup)}: the lean of one group against the rest, its interval, and whether it
     * is big and sure enough to flag.
     */
    static Map<String, Object> compareGroups(List<Double> in, List<Double> out) {
        int nIn = in.size();
        int nOut = out.size();
        Double inMean = mean(in);
        Double outMean = mean(out);
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("n", nIn);
        r.put("others", nOut);
        r.put("groupMean", round3(inMean));
        r.put("othersMean", round3(outMean));
        if (nIn == 0 || nOut == 0 || inMean == null || outMean == null) {
            r.put("lean", null);
            r.put("ci", null);
            r.put("enough", false);
            r.put("flagged", false);
            return r;
        }
        double lean = inMean - outMean;
        Double vIn = variance(in);
        Double vOut = variance(out);
        Double t = tCritical(Math.min(nIn, nOut) - 1);
        Double se = vIn != null && vOut != null ? Math.sqrt(vIn / nIn + vOut / nOut) : null;
        double[] ci = se != null && t != null ? new double[] {lean - t * se, lean + t * se} : null;
        boolean enough = nIn >= MIN_PERFORMANCES && ci != null;
        boolean excludesZero = ci != null && (ci[0] > 0 || ci[1] < 0);
        // a hair of tolerance so 0.30 measured as 0.2999999 counts
        boolean flagged = enough && Math.abs(lean) >= MIN_LEAN - 1e-9 && excludesZero;
        r.put("lean", round3(lean));
        r.put("ci", ci == null ? null : java.util.Arrays.asList(round3(ci[0]), round3(ci[1])));
        r.put("enough", enough);
        r.put("flagged", flagged);
        return r;
    }

    /** {@code panelDeviation(ownSeat, bySeat)}: this seat minus the median of the rest, per section; null under two others. */
    static @Nullable Map<String, Object> panelDeviation(String ownSeat, Map<String, Slips.Seat> bySeat) {
        Slips.Seat own = bySeat.get(ownSeat);
        if (own == null) {
            return null;
        }
        List<Slips.Seat> others =
                bySeat.values().stream().filter(s -> !s.seat().equals(ownSeat)).toList();
        if (others.size() < MIN_OTHER_JUDGES) {
            return null;
        }
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("others", others.size());
        for (String key : SECTIONS) {
            r.put(
                    key,
                    own.get(key)
                            - java.util.Objects.requireNonNull(
                                    median(others.stream().map(s -> s.get(key)).toList())));
        }
        return r;
    }

    /** {@code stateKey(value)}: trimmed and lower-cased; null for none. */
    static @Nullable String stateKey(@Nullable Object value) {
        String key = (com.mallakhamb.platform.json.JsValues.truthy(value)
                        ? com.mallakhamb.platform.json.JsValues.string(value)
                        : "")
                .strip()
                .toLowerCase(Locale.ROOT);
        return key.isEmpty() ? null : key;
    }
}
