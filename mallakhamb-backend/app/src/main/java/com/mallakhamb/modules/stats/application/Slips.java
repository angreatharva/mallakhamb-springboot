package com.mallakhamb.modules.stats.application;

import com.mallakhamb.engines.js.Js;
import com.mallakhamb.engines.js.JsSort;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/** slip-breakdown.util.js: a row's judge slips by seat, and the published section average (the board's twin). */
final class Slips {

    private Slips() {}

    /** judge-slip.util.js {@code PANEL_JUDGE_TYPES}, the seat order. */
    static final List<String> SEATS = List.of("Senior Judge", "Judge 1", "Judge 2", "Judge 3", "Judge 4");

    private static final Map<String, String> SEAT_BY_ROLE =
            Map.of("SR_JUDGE", "Senior Judge", "J1", "Judge 1", "J2", "Judge 2", "J3", "Judge 3", "J4", "Judge 4");

    /** One seat's slip: its section scores as numbers, and the slip itself. */
    record Seat(
            String seat,
            double difficulty,
            double combination,
            double execution,
            double bonus,
            double total,
            Map<?, ?> slip) {

        double get(String key) {
            return switch (key) {
                case "difficulty" -> difficulty;
                case "combination" -> combination;
                case "execution" -> execution;
                case "bonus" -> bonus;
                default -> total;
            };
        }
    }

    /** {@code Number(value) || 0}. */
    static double num(@Nullable Object v) {
        double d = Js.toNumber(v == null ? Js.UNDEFINED : v);
        return Double.isNaN(d) ? 0 : d;
    }

    /** {@code slipsBySeat(slips)}: a later slip for a seat replaces an earlier one, in the earlier one's place. */
    static Map<String, Seat> bySeat(@Nullable Object slips) {
        Map<String, Seat> out = new LinkedHashMap<>();
        for (Object o : slips instanceof List<?> l ? l : List.of()) {
            if (!(o instanceof Map<?, ?> s)) {
                continue;
            }
            String seat = SEAT_BY_ROLE.get(String.valueOf(s.get("judgeRole")));
            if (seat == null) {
                continue;
            }
            out.put(
                    seat,
                    new Seat(
                            seat,
                            num(s.get("difficultyScore")),
                            num(s.get("combinationScore")),
                            num(s.get("executionScore")),
                            num(s.get("bonusScore")),
                            num(s.get("total")),
                            s));
        }
        return out;
    }

    /** {@code averageSlipBreakdown(slips, panelSize)}'s result. */
    record Average(double difficulty, double combination, double execution, double bonus, List<String> countedSeats) {}

    /**
     * {@code averageSlipBreakdown(slips, panelSize)}: with 4 or 5 seated the highest and lowest of the evaluators
     * (and, with 4, the Senior Judge) are dropped; with 3 every seat counts. Null when no slip counts.
     */
    static @Nullable Average average(@Nullable Object slips, @Nullable Object panelSize) {
        Map<String, Seat> bySeat = bySeat(slips);
        Seat senior = bySeat.get("Senior Judge");
        List<Seat> evaluators = new ArrayList<>();
        for (String seat : SEATS.subList(1, SEATS.size())) {
            if (bySeat.containsKey(seat)) {
                evaluators.add(bySeat.get(seat));
            }
        }
        double size = Js.toNumber(panelSize == null ? Js.UNDEFINED : panelSize);
        int seated = size == 3 || size == 4 || size == 5 ? (int) size : bySeat.size();
        List<Seat> counted;
        if (seated >= 4) {
            List<Seat> pool = new ArrayList<>(evaluators);
            if (seated == 4 && senior != null) {
                pool.add(senior);
            }
            if (pool.size() >= 3) {
                JsSort.sort(pool, (a, b) -> a.total() - b.total());
                counted = new ArrayList<>(pool.subList(1, pool.size() - 1));
            } else {
                counted = pool;
            }
        } else {
            counted = new ArrayList<>();
            if (senior != null) {
                counted.add(senior);
            }
            counted.addAll(evaluators);
        }
        if (counted.isEmpty()) {
            return null;
        }
        double[] sums = new double[4];
        String[] keys = {"difficulty", "combination", "execution", "bonus"};
        for (Seat s : counted) {
            for (int i = 0; i < keys.length; i++) {
                sums[i] += s.get(keys[i]);
            }
        }
        int n = counted.size();
        return new Average(
                sums[0] / n,
                sums[1] / n,
                sums[2] / n,
                sums[3] / n,
                counted.stream().map(Seat::seat).toList());
    }
}
