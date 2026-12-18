package com.mallakhamb.modules.stats.application;

import com.mallakhamb.engines.js.JsSort;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;

/** judge-lean.util.js: the small statistics the stats tabs use (JS number semantics). */
final class JudgeLean {

    private JudgeLean() {}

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
}
