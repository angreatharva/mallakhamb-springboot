package com.mallakhamb.engines.ranking;

import com.mallakhamb.engines.js.Js;
import com.mallakhamb.engines.js.JsSort;
import com.mallakhamb.engines.js.JsTypeError;
import com.mallakhamb.engines.rulebook.Rulebook;
import com.mallakhamb.engines.scoring.Scoring;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * Ranking and the tie-break cascade (tie-breaker.util.js, ranking.util.js): a 3-judge panel breaks a tie on the faster
 * time, a 4- or 5-judge one on the base score, the 4-judge average, then that average with the Chief; what is still
 * tied waits for a recorded lucky draw (never a random one). The sorts are V8's ({@link JsSort}), because the
 * comparator ties within an epsilon and is not transitive (F16). Inputs and outputs are JS values ({@link Js}); held to
 * {@code golden/<edition>/ranking/*.jsonl}.
 */
public final class Ranking {

    static final double EPSILON = 1e-6;
    static final List<String> LUCKY_DRAW_ELIGIBLE_REASONS = List.of("identical_time", "identical_panel_scores");

    private Ranking() {}

    /** tie-breaker.util.js {@code toNumber(value)}: a finite number, else 0 (no coercion). */
    static double toNumber(@Nullable Object v) {
        return Js.isFiniteNumber(v) ? Js.num(v) : 0;
    }

    private static Map<String, Object> outcome(String winner, String reason, int step, boolean tieBreaker) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("winner", winner);
        out.put("reason", reason);
        out.put("step", (double) step);
        out.put("isTieBreaker", tieBreaker);
        return out;
    }

    /** {@code determineTieBreakerWinner(a, b)}: who ranks higher, by what step, or a tie. */
    public static Map<String, Object> determineTieBreakerWinner(
            Rulebook r, @Nullable Object a, @Nullable Object b, @Nullable Object competitionType) {
        double finalA = toNumber(Js.get(a, "finalScore"));
        double finalB = toNumber(Js.get(b, "finalScore"));
        if (Math.abs(finalA - finalB) > EPSILON) {
            return outcome(finalA > finalB ? "A" : "B", "higher_final_score", 0, false);
        }
        Object sizeA = panelSizeOf(a);
        Object sizeB = panelSizeOf(b);
        if (is(sizeA, 3) && is(sizeB, 3)) {
            Object timeA = timeInSeconds(a);
            Object timeB = timeInSeconds(b);
            if (timeA == null || timeB == null) {
                return outcome("tie", "time_unavailable", 1, true);
            }
            double ta = Js.num(timeA);
            double tb = Js.num(timeB);
            if (Math.abs(ta - tb) > EPSILON) {
                return outcome(ta < tb ? "A" : "B", "faster_time", 1, true);
            }
            return outcome("tie", "identical_time", 1, true);
        }
        String[] reasons = {"base_score", "four_judge_average", "four_judge_average_with_chief"};
        for (int index = 0; index < reasons.length; index++) {
            int step = index + 1;
            Double va = stepValue(r, index, a, sizeA);
            Double vb = stepValue(r, index, b, sizeB);
            if (va == null || vb == null) {
                return outcome("tie", "panel_scores_unavailable", step, true);
            }
            if (Math.abs(va - vb) > EPSILON) {
                return outcome(va > vb ? "A" : "B", reasons[index], step, true);
            }
        }
        return outcome("tie", "identical_panel_scores", reasons.length, true);
    }

    private static boolean is(@Nullable Object size, int n) {
        return size instanceof Double d && d == n;
    }

    private static @Nullable Double stepValue(Rulebook r, int index, @Nullable Object player, @Nullable Object size) {
        return switch (index) {
            case 0 -> baseScoreOf(r, player, size);
            case 1 -> fourJudgeAverageOf(player, size);
            default -> fourJudgeAverageWithChiefOf(player, size);
        };
    }

    /** {@code areTied(a, b)}. */
    public static boolean areTied(Rulebook r, @Nullable Object a, @Nullable Object b, @Nullable Object type) {
        return "tie".equals(determineTieBreakerWinner(r, a, b, type).get("winner"));
    }

    /** {@code panelSizeOf(player)}: the declared size if 3, 4 or 5; else the marks over 0, if 3 to 5; else null. */
    public static @Nullable Object panelSizeOf(@Nullable Object player) {
        double declared = Js.toNumber(Js.get(player, "panelSize"));
        if (declared == 3 || declared == 4 || declared == 5) {
            return declared;
        }
        long marked = 0;
        for (double m : judgeMarksOf(player)) {
            if (m > 0) {
                marked++;
            }
        }
        return marked >= 3 && marked <= 5 ? (Object) (double) marked : null;
    }

    /** {@code judgeMarksOf(player)}: Senior and judges 1-4, each a finite number or 0. */
    static double[] judgeMarksOf(@Nullable Object player) {
        Object js = Js.get(player, "judgeScores");
        Object scores = Js.truthy(js) ? js : Map.of();
        return new double[] {
            toNumber(Js.get(scores, "seniorJudge")),
            toNumber(Js.get(scores, "judge1")),
            toNumber(Js.get(scores, "judge2")),
            toNumber(Js.get(scores, "judge3")),
            toNumber(Js.get(scores, "judge4"))
        };
    }

    /** {@code seniorScoreOf(player)}: the Senior's mark wherever it is kept, else 0. */
    static double seniorScoreOf(@Nullable Object player) {
        Object[] candidates = {
            Js.get(Js.get(player, "judgeScores"), "seniorJudge"),
            Js.get(player, "seniorJudgeScore"),
            Js.get(player, "chiefScore")
        };
        for (Object c : candidates) {
            if (Js.isFiniteNumber(c)) {
                return Js.num(c);
            }
        }
        return 0;
    }

    private static @Nullable Object sizeOr(@Nullable Object panelSize, @Nullable Object player) {
        return Js.truthy(panelSize) ? panelSize : panelSizeOf(player);
    }

    static double @Nullable [] fourJudgeMarksOf(@Nullable Object player, @Nullable Object panelSize) {
        Object size = sizeOr(panelSize, player);
        double[] m = judgeMarksOf(player);
        if (is(size, 5)) {
            return new double[] {m[1], m[2], m[3], m[4]};
        }
        if (is(size, 4)) {
            return new double[] {m[1], m[2], m[3], m[0]};
        }
        return null;
    }

    /** {@code baseScoreOf(player, panelSize)}: the mean of the execution average and the Senior's mark, or null. */
    public static @Nullable Double baseScoreOf(Rulebook r, @Nullable Object player, @Nullable Object panelSize) {
        Object size = sizeOr(panelSize, player);
        if (!is(size, 4) && !is(size, 5)) {
            return null;
        }
        double[] m = judgeMarksOf(player);
        Map<String, Object> seats = new LinkedHashMap<>();
        seats.put("seniorJudge", m[0]);
        seats.put("judge1", m[1]);
        seats.put("judge2", m[2]);
        seats.put("judge3", m[3]);
        if (is(size, 5)) {
            seats.put("judge4", m[4]);
        }
        Map<String, Object> cop = Scoring.calculateIndividualScore(r, seats, size);
        if (!Js.truthy(cop.get("method"))) {
            return null;
        }
        return (Js.num(cop.get("executionAverage")) + m[0]) / 2;
    }

    public static @Nullable Double fourJudgeAverageOf(@Nullable Object player, @Nullable Object panelSize) {
        double[] marks = fourJudgeMarksOf(player, panelSize);
        if (marks == null) {
            return null;
        }
        double sum = 0;
        for (double v : marks) {
            sum += v;
        }
        return sum / marks.length;
    }

    public static @Nullable Double fourJudgeAverageWithChiefOf(@Nullable Object player, @Nullable Object panelSize) {
        Double average = fourJudgeAverageOf(player, panelSize);
        if (average == null) {
            return null;
        }
        return (average + seniorScoreOf(player)) / 2;
    }

    /** {@code timeInSeconds(player)}: a finite number, or "m:ss" / "h:m:s" / a numeric string; else null. */
    public static @Nullable Object timeInSeconds(@Nullable Object player) {
        Object raw = Js.get(player, "time");
        if (Js.isNumber(raw)) {
            return Double.isFinite(Js.num(raw)) ? raw : null;
        }
        if (!(raw instanceof String s)) {
            return null;
        }
        String text = com.mallakhamb.kernel.text.JsString.trim(s);
        if (text.isEmpty()) {
            return null;
        }
        if (text.contains(":")) {
            String[] parts = text.split(":", -1);
            if (parts.length > 3) {
                return null;
            }
            double seconds = 0;
            for (String part : parts) {
                if (com.mallakhamb.kernel.text.JsString.trim(part).isEmpty()) {
                    return null;
                }
                double value = Js.toNumber(part);
                if (!Double.isFinite(value)) {
                    return null;
                }
                seconds = seconds * 60 + value;
            }
            return seconds;
        }
        double seconds = Js.toNumber(text);
        return Double.isFinite(seconds) ? (Object) seconds : null;
    }

    // ---- the cascade over a field ----------------------------------------------------------------------------------

    private static Map<String, Object> copy(@Nullable Object player) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (player instanceof Map<?, ?> m) {
            m.forEach((k, v) -> out.put(String.valueOf(k), v));
        }
        return out;
    }

    /**
     * {@code applyTieBreaker(players, competitionType, { draws })}: sorted by the cascade (V8's sort), tie groups
     * annotated, and each tie group a recorded draw covers put in the draw's order.
     */
    public static List<Object> applyTieBreaker(
            Rulebook r, @Nullable Object players, @Nullable Object type, @Nullable Object options) {
        if (!(players instanceof List<?> list) || list.isEmpty()) {
            if (Js.isNullish(players) || (players instanceof List<?> l && l.isEmpty())) {
                return new ArrayList<>();
            }
            throw new JsTypeError("players.map is not a function");
        }
        Object draws = drawsOf(options);
        List<Map<String, Object>> items = new ArrayList<>();
        for (Object p : list) {
            items.add(copy(p));
        }
        JsSort.sort(items, (x, y) -> {
            Object winner = determineTieBreakerWinner(r, x, y, type).get("winner");
            return "A".equals(winner) ? -1 : "B".equals(winner) ? 1 : 0;
        });
        annotateTieGroups(r, items, type);
        return new ArrayList<>(resolveLuckyDraws(r, items, type, draws));
    }

    /** {@code { draws = [] } = options}: undefined is the default; null is a TypeError. */
    private static Object drawsOf(@Nullable Object options) {
        if (Js.isUndefined(options)) {
            return new ArrayList<>();
        }
        if (options == null) {
            throw new JsTypeError("Cannot destructure property 'draws' of 'object null' as it is null.");
        }
        Object d = Js.get(options, "draws");
        return Js.isUndefined(d) ? new ArrayList<>() : d == null ? new ArrayList<>() : d;
    }

    private static void annotateTieGroups(Rulebook r, List<Map<String, Object>> sorted, @Nullable Object type) {
        int start = 0;
        while (start < sorted.size()) {
            int end = start + 1;
            while (end < sorted.size()
                    && Math.abs(toNumber(sorted.get(end).get("finalScore"))
                                    - toNumber(sorted.get(start).get("finalScore")))
                            <= EPSILON) {
                end++;
            }
            if (end - start > 1) {
                for (int i = start; i < end; i++) {
                    Map<String, Object> neighbour = i > start ? sorted.get(i - 1) : sorted.get(i + 1);
                    Map<String, Object> o = determineTieBreakerWinner(r, sorted.get(i), neighbour, type);
                    Map<String, Object> info = new LinkedHashMap<>();
                    info.put("resolvedAtStep", o.get("step"));
                    info.put("method", o.get("reason"));
                    info.put("unresolved", "tie".equals(o.get("winner")));
                    sorted.get(i).put("tieBreakInfo", info);
                }
            }
            start = end;
        }
    }

    /** {@code playerKeyOf(player)}: the player's id (a populated one's {@code _id}) as a string, or ''. */
    static String playerKeyOf(@Nullable Object player) {
        Object pid = Js.get(player, "playerId");
        Object id = Js.get(pid, "_id");
        if (Js.isNullish(id)) {
            id = pid;
        }
        return Js.isNullish(id) ? "" : Js.string(id);
    }

    /** {@code tieGroupKey(ids)}: the ids as strings, sorted (JS default sort: UTF-16 order), joined by commas. */
    static String tieGroupKey(List<?> ids) {
        List<String> out = new ArrayList<>();
        ids.forEach(i -> out.add(Js.string(i)));
        out.sort(String::compareTo);
        return String.join(",", out);
    }

    private static @Nullable Map<String, Object> findDraw(@Nullable Object draws, String key) {
        for (Object draw : Js.truthy(draws) && draws instanceof List<?> l ? l : List.of()) {
            Object orderRaw = Js.get(draw, "order");
            List<String> order = new ArrayList<>();
            for (Object o : Js.truthy(orderRaw) && orderRaw instanceof List<?> ol ? ol : List.of()) {
                order.add(Js.string(o));
            }
            if (new HashSet<>(order).size() == order.size()
                    && tieGroupKey(order).equals(key)) {
                Map<String, Object> found = copy(draw);
                found.put("order", order);
                return found;
            }
        }
        return null;
    }

    private static List<Map<String, Object>> resolveLuckyDraws(
            Rulebook r, List<Map<String, Object>> sorted, @Nullable Object type, @Nullable Object draws) {
        List<Map<String, Object>> result = new ArrayList<>();
        int start = 0;
        while (start < sorted.size()) {
            int end = start + 1;
            boolean eligible = true;
            while (end < sorted.size()) {
                Map<String, Object> o = determineTieBreakerWinner(r, sorted.get(end - 1), sorted.get(end), type);
                if (!"tie".equals(o.get("winner"))) {
                    break;
                }
                if (!LUCKY_DRAW_ELIGIBLE_REASONS.contains(o.get("reason"))) {
                    eligible = false;
                }
                end++;
            }
            List<Map<String, Object>> group = new ArrayList<>(sorted.subList(start, end));
            start = end;
            if (group.size() < 2) {
                result.addAll(group);
                continue;
            }
            List<String> keys = new ArrayList<>();
            group.forEach(p -> keys.add(playerKeyOf(p)));
            String key = tieGroupKey(keys);
            boolean allThree =
                    is(panelSizeOf(group.get(0)), 3) && group.stream().allMatch(p -> is(panelSizeOf(p), 3));
            double drawStep = allThree ? 2 : 4;
            Map<String, Object> draw = eligible ? findDraw(draws, key) : null;
            if (draw == null) {
                for (Map<String, Object> member : group) {
                    Map<String, Object> info = copy(member.get("tieBreakInfo"));
                    info.put("unresolved", true);
                    info.put("awaitingLuckyDraw", eligible);
                    info.put("tieGroupKey", key);
                    member.put("tieBreakInfo", info);
                }
                result.addAll(group);
                continue;
            }
            Map<String, Double> position = new LinkedHashMap<>();
            List<?> order = (List<?>) java.util.Objects.requireNonNull(draw.get("order"));
            for (int i = 0; i < order.size(); i++) {
                position.put(Js.string(order.get(i)), (double) (i + 1));
            }
            JsSort.sort(group, (x, y) -> {
                Double px = position.get(playerKeyOf(x));
                Double py = position.get(playerKeyOf(y));
                return (px == null ? Double.NaN : px) - (py == null ? Double.NaN : py);
            });
            for (Map<String, Object> member : group) {
                Map<String, Object> info = new LinkedHashMap<>();
                info.put("resolvedAtStep", drawStep);
                info.put("method", "lucky_draw");
                info.put("unresolved", false);
                info.put("awaitingLuckyDraw", false);
                Double pos = position.get(playerKeyOf(member));
                info.put("luckyDrawPosition", pos == null ? Js.UNDEFINED : pos);
                info.put("tieGroupKey", key);
                member.put("tieBreakInfo", info);
            }
            result.addAll(group);
        }
        return result;
    }

    /** {@code separatedByLuckyDraw(a, b)}: both placed by the same draw, at different positions. */
    static boolean separatedByLuckyDraw(@Nullable Object a, @Nullable Object b) {
        Object ia = Js.get(a, "tieBreakInfo");
        Object ib = Js.get(b, "tieBreakInfo");
        return Js.truthy(ia)
                && Js.truthy(ib)
                && "lucky_draw".equals(Js.get(ia, "method"))
                && "lucky_draw".equals(Js.get(ib, "method"))
                && Js.strictEquals(Js.get(ia, "tieGroupKey"), Js.get(ib, "tieGroupKey"))
                && !Js.strictEquals(Js.get(ia, "luckyDrawPosition"), Js.get(ib, "luckyDrawPosition"));
    }

    // ---- ranks
    // -------------------------------------------------------------------------------------------------------

    /** {@code calculateIndividualRankings(players, type, { draws })}: the cascade, then ranks (shared while tied). */
    public static List<Object> calculateIndividualRankings(
            Rulebook r, @Nullable Object players, @Nullable Object type, @Nullable Object options) {
        if (!Js.truthy(players) || (players instanceof List<?> l && l.isEmpty())) {
            return new ArrayList<>();
        }
        List<Object> sorted = applyTieBreaker(r, players, type, options);
        List<Object> out = new ArrayList<>();
        double rank = 1;
        Object previous = null;
        for (int index = 0; index < sorted.size(); index++) {
            Object player = sorted.get(index);
            if (previous != null && areTied(r, player, previous, type) && !separatedByLuckyDraw(player, previous)) {
                // the same rank as the one before
            } else if (previous != null) {
                rank = index + 1;
            }
            previous = player;
            Map<String, Object> ranked = copy(player);
            ranked.put("rank", rank);
            out.add(ranked);
        }
        return out;
    }

    /** cop-rules.js {@code apparatusKey(value)}: the apparatus as a comparable key (Pole when none). */
    public static String apparatusKey(@Nullable Object value) {
        String a = Js.string(Js.truthy(value) ? value : "").toLowerCase(java.util.Locale.ROOT);
        if (a.contains("pole")) {
            return "Pole Mallakhamb";
        }
        if (a.contains("hang")) {
            return "Hanging Mallakhamb";
        }
        if (a.contains("rope")) {
            return "Rope Mallakhamb";
        }
        return "Pole Mallakhamb";
    }

    /** {@code calculateIndividualRankingsByApparatus(players, type, { draws })}: ranked within each apparatus. */
    public static List<Object> calculateIndividualRankingsByApparatus(
            Rulebook r, @Nullable Object players, @Nullable Object type, @Nullable Object options) {
        if (!Js.truthy(players) || (players instanceof List<?> l && l.isEmpty())) {
            return new ArrayList<>();
        }
        Object draws = drawsOf(options);
        Map<String, List<Object>> groups = new LinkedHashMap<>();
        for (Object p : players instanceof List<?> pl ? pl : List.of()) {
            groups.computeIfAbsent(apparatusKey(Js.get(p, "apparatus")), k -> new ArrayList<>())
                    .add(p);
        }
        List<Object> out = new ArrayList<>();
        for (Map.Entry<String, List<Object>> e : groups.entrySet()) {
            List<Object> own = new ArrayList<>();
            for (Object d : Js.truthy(draws) && draws instanceof List<?> l ? l : List.of()) {
                if (apparatusKey(Js.get(d, "apparatus")).equals(e.getKey())) {
                    own.add(d);
                }
            }
            Map<String, Object> opts = new LinkedHashMap<>();
            opts.put("draws", own);
            out.addAll(calculateIndividualRankings(r, e.getValue(), type, opts));
        }
        return out;
    }

    /** {@code rankByScore(items, scoreOf)}: highest first (V8's sort), equal scores sharing a rank. */
    public static List<Object> rankByScore(
            @Nullable Object items, java.util.function.Function<Object, @Nullable Object> scoreOf) {
        if (!Js.truthy(items) || !(items instanceof List<?> l) || l.isEmpty()) {
            return new ArrayList<>();
        }
        List<Object> sorted = new ArrayList<>(l);
        JsSort.sort(sorted, (a, b) -> Js.sub(orZero(scoreOf.apply(b)), orZero(scoreOf.apply(a))));
        double currentRank = 1;
        Object previous = null;
        boolean first = true;
        double same = 0;
        List<Object> out = new ArrayList<>();
        for (Object item : sorted) {
            Object score = orZero(scoreOf.apply(item));
            if (!first && !Js.strictEquals(score, previous)) {
                currentRank += same;
                same = 1;
            } else {
                same++;
            }
            previous = score;
            first = false;
            Map<String, Object> ranked = copy(item);
            ranked.put("rank", currentRank);
            out.add(ranked);
        }
        return out;
    }

    /** {@code value || 0}. */
    private static Object orZero(@Nullable Object v) {
        return Js.truthy(v) && v != null ? v : 0.0;
    }

    /** {@code calculateTeamRankings(teams)}: by {@code totalScore}. */
    public static List<Object> calculateTeamRankings(@Nullable Object teams) {
        return rankByScore(teams, t -> {
            if (Js.isNullish(t)) {
                throw JsTypeError.readOf(t, "totalScore");
            }
            return Js.get(t, "totalScore");
        });
    }
}
