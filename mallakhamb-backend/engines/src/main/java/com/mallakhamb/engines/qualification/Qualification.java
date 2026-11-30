package com.mallakhamb.engines.qualification;

import com.mallakhamb.engines.js.Js;
import com.mallakhamb.engines.js.JsSort;
import com.mallakhamb.engines.js.JsTypeError;
import com.mallakhamb.engines.ranking.Ranking;
import com.mallakhamb.engines.rulebook.Rulebook;
import com.mallakhamb.kernel.number.JsNumber;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * Qualification for the finals (qualification.util.js): an apparatus final (Competition III: the top ranks, at most so
 * many per team, withdrawn athletes skipped, a tie at the cut waiting for a draw) and the All-round final per age
 * group (Competition II: the total over the apparatus, the tie-break steps summed, then a recorded draw order). These
 * sizes and caps are the product's (owner, 2026-10-29), not the COP's. Inputs and outputs are JS values ({@link Js});
 * held to {@code golden/<edition>/qualification/*.jsonl}.
 */
public final class Qualification {

    static final double APPARATUS_FINAL_SIZE = 10;
    static final double APPARATUS_TEAM_CAP = 2;
    static final double ALL_ROUND_PER_AGE_GROUP = 2;
    static final double ALL_ROUND_TEAM_CAP = 0;
    static final double EPSILON = 1e-6;

    private Qualification() {}

    /** {@code idOf(value)}: {@code (value?._id ?? value)?.toString?.() ?? null}. */
    static @Nullable String idOf(@Nullable Object value) {
        Object id = Js.get(value, "_id");
        Object v = Js.isNullish(id) ? value : id;
        return Js.isNullish(v) ? null : Js.string(v);
    }

    /** {@code num(value)}: a finite number, else 0. */
    static double num(@Nullable Object v) {
        return Js.isFiniteNumber(v) ? Js.num(v) : 0;
    }

    /** {@code Math.round(num(value) * 1000) / 1000}. */
    static double round(@Nullable Object v) {
        return JsNumber.round(num(v) * 1000) / 1000;
    }

    /** {@code const { size = A, teamCap = B, withdrawn = new Set() } = options}: one option, its default when undefined. */
    private static @Nullable Object option(@Nullable Object options, String key, @Nullable Object fallback) {
        Object v = Js.get(options, key);
        return Js.isUndefined(v) ? fallback : v;
    }

    private static boolean withdrawnHas(@Nullable Object withdrawn, @Nullable Object id) {
        if (withdrawn instanceof Js.JsSetValue set) {
            return set.has(id);
        }
        throw new JsTypeError("withdrawn.has is not a function");
    }

    private static Map<String, Object> row(@Nullable Object... kv) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            out.put((String) kv[i], kv[i + 1]);
        }
        return out;
    }

    private static Map<String, Object> toQualifier(@Nullable Object r) {
        return row(
                "playerId",
                idOf(Js.get(r, "playerId")),
                "playerName",
                Js.get(r, "playerName"),
                "teamId",
                idOf(Js.get(r, "teamId")),
                "rank",
                num(Js.get(r, "rank")),
                "score",
                round(num(Js.get(r, "finalScore"))));
    }

    /**
     * {@code apparatusFinal(ranked, { size, teamCap, withdrawn })}: {@code {status, qualifiers, skipped, tied}}; a tie
     * across the cut is {@code waiting_draw}, the tied rows listed.
     */
    public static Map<String, Object> apparatusFinal(@Nullable Object ranked, @Nullable Object options) {
        Object opts = Js.isUndefined(options) ? Map.of() : options;
        if (opts == null) {
            throw new JsTypeError("Cannot destructure property 'size' of 'object null' as it is null.");
        }
        Object size = option(opts, "size", APPARATUS_FINAL_SIZE);
        Object teamCap = option(opts, "teamCap", APPARATUS_TEAM_CAP);
        Object withdrawn = option(opts, "withdrawn", new Js.JsSetValue(new ArrayList<>()));
        List<Object> rows = new ArrayList<>(Js.truthy(ranked) && ranked instanceof List<?> l ? l : List.of());
        JsSort.sort(rows, (a, b) -> num(Js.get(a, "rank")) - num(Js.get(b, "rank")));
        List<Object> skipped = new ArrayList<>();
        Map<String, Double> perTeam = new LinkedHashMap<>();
        List<Object> eligible = new ArrayList<>();
        for (Object r : rows) {
            String playerId = idOf(Js.get(r, "playerId"));
            if (withdrawnHas(withdrawn, playerId)) {
                skipped.add(row(
                        "playerId",
                        playerId,
                        "playerName",
                        Js.get(r, "playerName"),
                        "teamId",
                        idOf(Js.get(r, "teamId")),
                        "reason",
                        "withdrawn"));
                continue;
            }
            String team = idOf(Js.get(r, "teamId"));
            double count = perTeam.getOrDefault(teamKey(team), 0.0);
            if (Js.truthy(teamCap) && count >= Js.toNumber(teamCap)) { // JS >=: false when a side is NaN
                skipped.add(row(
                        "playerId",
                        playerId,
                        "playerName",
                        Js.get(r, "playerName"),
                        "teamId",
                        team,
                        "reason",
                        "team_cap",
                        "rank",
                        Js.get(r, "rank")));
                continue;
            }
            perTeam.put(teamKey(team), count + 1);
            eligible.add(r);
        }
        List<Object> qualifiers = new ArrayList<>();
        for (int i = 0; i < eligible.size() && Js.lessThan((double) qualifiers.size(), size); i++) {
            qualifiers.add(eligible.get(i));
        }
        Object last = qualifiers.isEmpty() ? null : qualifiers.get(qualifiers.size() - 1);
        Object firstOut = qualifiers.size() < eligible.size() ? eligible.get(qualifiers.size()) : null;
        Map<String, Object> out = new LinkedHashMap<>();
        if (last != null && firstOut != null && num(Js.get(last, "rank")) == num(Js.get(firstOut, "rank"))) {
            double tiedRank = num(Js.get(last, "rank"));
            List<Object> q = new ArrayList<>();
            for (Object r : qualifiers) {
                if (num(Js.get(r, "rank")) < tiedRank) {
                    q.add(toQualifier(r));
                }
            }
            List<Object> tied = new ArrayList<>();
            for (Object r : eligible) {
                if (num(Js.get(r, "rank")) == tiedRank) {
                    tied.add(toQualifier(r));
                }
            }
            out.put("status", "waiting_draw");
            out.put("qualifiers", q);
            out.put("skipped", skipped);
            out.put("tied", tied);
            return out;
        }
        List<Object> q = new ArrayList<>();
        qualifiers.forEach(r -> q.add(toQualifier(r)));
        out.put("status", "ready");
        out.put("qualifiers", q);
        out.put("skipped", skipped);
        out.put("tied", new ArrayList<>());
        return out;
    }

    /** A Map key for {@code perTeam}, which a JS Map keys by SameValueZero (null is its own key). */
    private static String teamKey(@Nullable String team) {
        return team == null ? "\u0000null" : "s:" + team;
    }

    /** One athlete across the apparatus of an age group. */
    private static final class Standing {
        final String playerId;
        final @Nullable Object playerName;
        final @Nullable String teamId;
        double total;
        double base;
        double avg4;
        double avg4Chief;
        final Map<String, Object> apparatus = new LinkedHashMap<>();
        double rank;

        Standing(String playerId, @Nullable Object playerName, @Nullable String teamId) {
            this.playerId = playerId;
            this.playerName = playerName;
            this.teamId = teamId;
        }

        double key(int k) {
            return switch (k) {
                case 0 -> total;
                case 1 -> base;
                case 2 -> avg4;
                default -> avg4Chief;
            };
        }
    }

    /**
     * {@code allRoundAgeGroup(rowsByApparatus, { size, teamCap, withdrawn, drawOrder })}: the athletes ordered by
     * their total over the apparatus, then the tie-break steps summed, then the draw order; ranks shared while equal;
     * the top {@code size} qualify ({@code waiting_draw} when the cut splits a tie). The standing is included.
     */
    public static Map<String, Object> allRoundAgeGroup(
            Rulebook rulebook, @Nullable Object rowsByApparatus, @Nullable Object options) {
        Object opts = Js.isUndefined(options) ? Map.of() : options;
        if (opts == null) {
            throw new JsTypeError("Cannot destructure property 'size' of 'object null' as it is null.");
        }
        Object size = option(opts, "size", ALL_ROUND_PER_AGE_GROUP);
        Object teamCap = option(opts, "teamCap", ALL_ROUND_TEAM_CAP);
        Object withdrawn = option(opts, "withdrawn", new Js.JsSetValue(new ArrayList<>()));
        Object drawOrder = option(opts, "drawOrder", new ArrayList<>());
        Map<String, Standing> players = new LinkedHashMap<>();
        Object source = Js.truthy(rowsByApparatus) ? rowsByApparatus : Map.of();
        if (source instanceof Map<?, ?> byApparatus) {
            for (Map.Entry<?, ?> e : byApparatus.entrySet()) {
                String apparatus = String.valueOf(e.getKey());
                Object rows = e.getValue();
                for (Object r : Js.truthy(rows) && rows instanceof List<?> l ? l : List.of()) {
                    String playerId = idOf(Js.get(r, "playerId"));
                    if (playerId == null || playerId.isEmpty()) {
                        continue;
                    }
                    Standing p = players.computeIfAbsent(
                            playerId, id -> new Standing(id, Js.get(r, "playerName"), idOf(Js.get(r, "teamId"))));
                    Object panel = Js.get(r, "panelSize");
                    p.total += num(Js.get(r, "finalScore"));
                    p.base += num(Ranking.baseScoreOf(rulebook, r, panel));
                    p.avg4 += num(Ranking.fourJudgeAverageOf(r, panel));
                    p.avg4Chief += num(Ranking.fourJudgeAverageWithChiefOf(r, panel));
                    p.apparatus.put(apparatus, num(Js.get(r, "finalScore")));
                }
            }
        }
        Map<String, Double> drawn = new LinkedHashMap<>();
        List<?> order = Js.truthy(drawOrder) && drawOrder instanceof List<?> l ? l : List.of();
        for (int i = 0; i < order.size(); i++) {
            drawn.put(Js.string(order.get(i)), (double) i);
        }
        JsSort.Comparator<Standing> cmp = (a, b) -> {
            for (int k = 0; k < 4; k++) {
                double diff = b.key(k) - a.key(k);
                if (Math.abs(diff) > EPSILON) {
                    return diff;
                }
            }
            if (drawn.containsKey(a.playerId) && drawn.containsKey(b.playerId)) {
                return drawn.get(a.playerId) - drawn.get(b.playerId);
            }
            return 0;
        };
        List<Standing> standing = new ArrayList<>(players.values());
        JsSort.sort(standing, (a, b) -> {
            double c = cmp.compare(a, b);
            return c != 0 && !Double.isNaN(c) ? c : a.playerId.compareTo(b.playerId); // cmp || localeCompare
        });
        for (int i = 0; i < standing.size(); i++) {
            Standing p = standing.get(i);
            p.rank = i > 0 && cmp.compare(standing.get(i - 1), p) == 0 ? standing.get(i - 1).rank : i + 1;
        }
        List<Object> skipped = new ArrayList<>();
        Map<String, Double> perTeam = new LinkedHashMap<>();
        List<Standing> eligible = new ArrayList<>();
        for (Standing p : standing) {
            if (withdrawnHas(withdrawn, p.playerId)) {
                skipped.add(row(
                        "playerId", p.playerId, "playerName", p.playerName, "teamId", p.teamId, "reason", "withdrawn"));
                continue;
            }
            double count = perTeam.getOrDefault(teamKey(p.teamId), 0.0);
            if (Js.truthy(teamCap) && count >= Js.toNumber(teamCap)) {
                skipped.add(row(
                        "playerId",
                        p.playerId,
                        "playerName",
                        p.playerName,
                        "teamId",
                        p.teamId,
                        "reason",
                        "team_cap",
                        "rank",
                        p.rank));
                continue;
            }
            perTeam.put(teamKey(p.teamId), count + 1);
            eligible.add(p);
        }
        int take = sliceEnd(size, eligible.size());
        List<Standing> qualifiers = new ArrayList<>(eligible.subList(0, take));
        Standing last = qualifiers.isEmpty() ? null : qualifiers.get(qualifiers.size() - 1);
        Standing firstOut = qualifiers.size() < eligible.size() ? eligible.get(qualifiers.size()) : null;
        List<Object> all = new ArrayList<>();
        standing.forEach(p -> all.add(asRow(p)));
        Map<String, Object> out = new LinkedHashMap<>();
        if (last != null && firstOut != null && last.rank == firstOut.rank) {
            List<Object> q = new ArrayList<>();
            qualifiers.stream().filter(p -> p.rank < last.rank).forEach(p -> q.add(asRow(p)));
            List<Object> tied = new ArrayList<>();
            eligible.stream().filter(p -> p.rank == last.rank).forEach(p -> tied.add(asRow(p)));
            out.put("status", "waiting_draw");
            out.put("qualifiers", q);
            out.put("skipped", skipped);
            out.put("tied", tied);
            out.put("standing", all);
            return out;
        }
        List<Object> q = new ArrayList<>();
        qualifiers.forEach(p -> q.add(asRow(p)));
        out.put("status", "ready");
        out.put("qualifiers", q);
        out.put("skipped", skipped);
        out.put("tied", new ArrayList<>());
        out.put("standing", all);
        return out;
    }

    private static Map<String, Object> asRow(Standing p) {
        return row(
                "playerId",
                p.playerId,
                "playerName",
                p.playerName,
                "teamId",
                p.teamId,
                "rank",
                p.rank,
                "score",
                round(p.total),
                "apparatus",
                new LinkedHashMap<>(p.apparatus));
    }

    /** {@code array.slice(0, end)}'s end. */
    private static int sliceEnd(@Nullable Object end, int length) {
        if (Js.isUndefined(end)) {
            return length;
        }
        double n = Js.toNumber(end);
        double i = Double.isNaN(n) ? 0 : (n < 0 ? Math.ceil(n) : Math.floor(n));
        if (i < 0) {
            return (int) Math.max(length + i, 0);
        }
        return (int) Math.min(i, length);
    }
}
