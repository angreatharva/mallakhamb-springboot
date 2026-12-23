package com.mallakhamb.engines.team;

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
 * The team championship (team-championship.util.js): a team counts its best scores per apparatus (how many by team
 * size, from the {@link Rulebook}), and teams rank by the total; and whether a squad has room in a category. Inputs and
 * outputs are JS values ({@link Js}); held to {@code golden/<edition>/team/*.jsonl}.
 */
public final class TeamChampionship {

    private TeamChampionship() {}

    /** {@code isValidTeamSize(value)}: {@code Number(value)} is one of the rulebook's sizes. */
    public static boolean isValidTeamSize(Rulebook r, @Nullable Object value) {
        double n = Js.toNumber(value);
        return r.teamChampionship().countedBySize().keySet().stream().anyMatch(s -> s == n);
    }

    /** {@code effectiveTeamSize(maxTeamSize)}: a valid size, else the default. */
    static double effectiveTeamSize(Rulebook r, @Nullable Object maxTeamSize) {
        return isValidTeamSize(r, maxTeamSize)
                ? Js.toNumber(maxTeamSize)
                : r.teamChampionship().defaultSize();
    }

    /** {@code countedScoresFor(maxTeamSize)}: how many scores per apparatus count for that size. */
    public static double countedScoresFor(Rulebook r, @Nullable Object maxTeamSize) {
        return java.util.Objects.requireNonNull(
                r.teamChampionship().countedBySize().get((int) effectiveTeamSize(r, maxTeamSize)));
    }

    /**
     * {@code hasRoomInSquad(maxTeamSize, entries, gender, ageGroup, excludePlayerId)}: fewer entries in the category
     * than the size (the excluded player not counted); always room when the size is not a valid one.
     */
    public static boolean hasRoomInSquad(
            Rulebook r,
            @Nullable Object maxTeamSize,
            @Nullable Object entries,
            @Nullable Object gender,
            @Nullable Object ageGroup,
            @Nullable Object excludePlayerId) {
        if (!isValidTeamSize(r, maxTeamSize)) {
            return true;
        }
        String exclude = Js.isNullish(excludePlayerId) ? null : Js.string(excludePlayerId);
        int count = 0;
        for (Object entry : Js.truthy(entries) && entries instanceof List<?> l ? l : List.of()) {
            if (!Js.strictEquals(Js.get(entry, "gender"), gender)
                    || !Js.strictEquals(Js.get(entry, "ageGroup"), ageGroup)) {
                continue;
            }
            Object player = Js.get(entry, "player");
            if (exclude != null && !exclude.isEmpty() && Js.truthy(player)) {
                Object id = Js.get(player, "_id");
                if (Js.string(Js.truthy(id) ? id : player).equals(exclude)) {
                    continue;
                }
            }
            count++;
        }
        return count < Js.toNumber(maxTeamSize);
    }

    /** {@code round3(n)}: {@code Number((Number(n) || 0).toFixed(3))}. */
    static double round3(@Nullable Object n) {
        double v = Js.toNumber(n);
        return JsNumber.fixed(Double.isNaN(v) || v == 0 ? 0 : v, 3);
    }

    private static Map<String, Object> copy(@Nullable Object o) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (o instanceof Map<?, ?> m) {
            m.forEach((k, v) -> out.put(String.valueOf(k), v));
        }
        return out;
    }

    /**
     * {@code scoreTeam(team)}: per apparatus (alphabetical), the best {@code counted} final scores and their subtotal;
     * the team's total.
     */
    public static Map<String, Object> scoreTeam(Rulebook r, @Nullable Object team) {
        double teamSize = effectiveTeamSize(r, Js.get(team, "maxTeamSize"));
        int counted = (int) countedScoresFor(r, teamSize);
        Map<String, List<Map<String, Object>>> byApparatus = new LinkedHashMap<>();
        Object perfs = Js.get(team, "performances");
        for (Object performance : Js.truthy(perfs) && perfs instanceof List<?> l ? l : List.of()) {
            if (Js.isNullish(performance)) {
                throw JsTypeError.readOf(performance, "apparatus");
            }
            String key = Ranking.apparatusKey(Js.get(performance, "apparatus"));
            Map<String, Object> p = copy(performance);
            p.put("apparatus", key);
            p.put("finalScore", round3(Js.get(performance, "finalScore")));
            byApparatus.computeIfAbsent(key, k -> new ArrayList<>()).add(p);
        }
        List<Map.Entry<String, List<Map<String, Object>>>> entries = new ArrayList<>(byApparatus.entrySet());
        JsSort.sort(entries, (a, b) -> a.getKey().compareTo(b.getKey())); // localeCompare on the three names
        List<Object> apparatus = new ArrayList<>();
        double total = 0;
        for (Map.Entry<String, List<Map<String, Object>>> e : entries) {
            List<Map<String, Object>> sorted = new ArrayList<>(e.getValue());
            JsSort.sort(sorted, (a, b) -> Js.num(b.get("finalScore")) - Js.num(a.get("finalScore")));
            List<Object> kept = new ArrayList<>(sorted.subList(0, Math.min(counted, sorted.size())));
            double sum = 0;
            for (Object p : kept) {
                sum += Js.num(((Map<?, ?>) p).get("finalScore"));
            }
            Map<String, Object> app = new LinkedHashMap<>();
            app.put("apparatus", e.getKey());
            app.put("subtotal", round3(sum));
            app.put("counted", kept);
            app.put("dropped", new ArrayList<Object>(sorted.subList(Math.min(counted, sorted.size()), sorted.size())));
            apparatus.add(app);
            total += Js.num(app.get("subtotal"));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("teamSize", teamSize);
        out.put("countedPerApparatus", (double) counted);
        out.put("totalScore", round3(total));
        out.put("apparatus", apparatus);
        return out;
    }

    /** {@code rankTeamChampionship(teams)}: each team with its score, ranked by the total (ties share a rank). */
    public static List<Object> rankTeamChampionship(Rulebook r, @Nullable Object teams) {
        List<Object> scored = new ArrayList<>();
        for (Object team : Js.truthy(teams) && teams instanceof List<?> l ? l : List.of()) {
            Map<String, Object> t = copy(team);
            t.putAll(scoreTeam(r, team));
            scored.add(t);
        }
        return Ranking.rankByScore(scored, t -> Js.get(t, "totalScore"));
    }

    /** {@code round2(n)}: {@code Number((Number(n) || 0).toFixed(2))}. */
    private static double round2(double n) {
        return JsNumber.fixed(Double.isNaN(n) || n == 0 ? 0 : n, 2);
    }

    /**
     * {@code rankOverallTeamChampionship(teams, { ageGroups, apparatus })}: one standing per gender over every age
     * group x apparatus slot; a team with its best N in every slot is complete and ranks above every short one; totals
     * on two decimals.
     */
    public static List<Object> rankOverallTeamChampionship(Rulebook r, @Nullable Object teams, @Nullable Object slots) {
        List<Object> ageGroups = listOf(Js.isUndefined(slots) ? null : Js.get(slots, "ageGroups"));
        List<Object> wanted = new ArrayList<>();
        for (Object a : listOf(Js.isUndefined(slots) ? null : Js.get(slots, "apparatus"))) {
            String key = Ranking.apparatusKey(a);
            if (!wanted.contains(key)) {
                wanted.add(key);
            }
        }
        List<Object> scored = new ArrayList<>();
        for (Object team : listOf(teams)) {
            double teamSize = effectiveTeamSize(r, Js.get(team, "maxTeamSize"));
            double need = countedScoresFor(r, teamSize);
            List<Object> performances = new ArrayList<>();
            for (Object p : listOf(Js.get(team, "performances"))) {
                if (!Js.truthy(Js.get(p, "isAbsent"))
                        && wanted.contains(Ranking.apparatusKey(Js.get(p, "apparatus")))) {
                    performances.add(p);
                }
            }
            List<Object> gaps = new ArrayList<>();
            List<Object> groups = new ArrayList<>();
            double sum = 0;
            for (Object ageGroup : ageGroups) {
                List<Object> inGroup = new ArrayList<>();
                for (Object p : performances) {
                    if (Js.strictEquals(Js.get(p, "ageGroup"), ageGroup)) {
                        inGroup.add(p);
                    }
                }
                Map<String, Object> input = new LinkedHashMap<>();
                input.put("maxTeamSize", teamSize);
                input.put("performances", inGroup);
                Map<String, Object> group = scoreTeam(r, input);
                for (Object key : wanted) {
                    double have = 0;
                    for (Object a : listOf(group.get("apparatus"))) {
                        if (Js.strictEquals(Js.get(a, "apparatus"), key)) {
                            have = listOf(Js.get(a, "counted")).size();
                            break;
                        }
                    }
                    if (have < need) {
                        Map<String, Object> gap = new LinkedHashMap<>();
                        gap.put("ageGroup", ageGroup);
                        gap.put("apparatus", key);
                        gap.put("have", have);
                        gap.put("need", need);
                        gaps.add(gap);
                    }
                }
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("ageGroup", ageGroup);
                row.put("subtotal", group.get("totalScore"));
                row.put("apparatus", group.get("apparatus"));
                groups.add(row);
                sum += Js.num(group.get("totalScore"));
            }
            Map<String, Object> out = copy(team);
            out.remove("performances");
            out.put("teamSize", teamSize);
            out.put("countedPerApparatus", need);
            out.put("totalScore", round2(sum));
            out.put("ageGroups", groups);
            out.put("gaps", gaps);
            out.put("complete", !ageGroups.isEmpty() && !wanted.isEmpty() && gaps.isEmpty());
            scored.add(out);
        }
        List<Object> complete = Ranking.rankByScore(
                scored.stream()
                        .filter(t -> Boolean.TRUE.equals(Js.get(t, "complete")))
                        .toList(),
                t -> Js.get(t, "totalScore"));
        List<Object> out = new ArrayList<>(complete);
        for (Object t : Ranking.rankByScore(
                scored.stream()
                        .filter(t -> !Boolean.TRUE.equals(Js.get(t, "complete")))
                        .toList(),
                t -> Js.get(t, "totalScore"))) {
            Map<String, Object> m = copy(t);
            m.put("rank", Js.num(m.get("rank")) + complete.size());
            out.add(m);
        }
        return out;
    }

    private static List<Object> listOf(@Nullable Object v) {
        return Js.truthy(v) && v instanceof List<?> l ? new ArrayList<Object>(l) : new ArrayList<>();
    }
}
