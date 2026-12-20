package com.mallakhamb.modules.stats.application;

import com.mallakhamb.engines.js.Js;
import com.mallakhamb.engines.js.JsSort;
import com.mallakhamb.engines.ranking.Ranking;
import com.mallakhamb.modules.scoring.application.ScoreReads;
import com.mallakhamb.platform.error.ApiException;
import com.mallakhamb.platform.error.ErrorCode;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.mongo.MongooseCompat;
import com.mallakhamb.platform.text.LocaleCompare;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import org.bson.Document;
import org.jspecify.annotations.Nullable;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Service;

/**
 * stats.service.js {@code getJudgeStats}, {@code getJudgeIntegrity} and {@code collectJudgeMarks}: each published mark
 * as a deviation from the rest of its panel, who gave it (recorded on the slip, or inferred from the seat), and the
 * leans per team and for the judge's home state.
 */
@Service
public class JudgeStats {

    private static final String ANY_APPARATUS = "*";
    private static final Map<String, String> SEAT_BY_ROLE =
            Map.of("SR_JUDGE", "Senior Judge", "J1", "Judge 1", "J2", "Judge 2", "J3", "Judge 3", "J4", "Judge 4");

    private final MongoTemplate mongo;
    private final MongooseCompat compat;
    private final AthleteStats athletes;

    public JudgeStats(MongoTemplate mongo, MongooseCompat compat, AthleteStats athletes) {
        this.mongo = mongo;
        this.compat = compat;
        this.athletes = athletes;
    }

    private static String idOf(@Nullable Object v) {
        return AthleteStats.idOf(v);
    }

    /** Ids cast by hand: {@code castFilter} casts top-level paths only, not those inside an {@code $or}. */
    private static List<Object> oids(java.util.Collection<String> ids) {
        return ids.stream()
                .map(id -> org.bson.types.ObjectId.isValid(id) ? (Object) new org.bson.types.ObjectId(id) : id)
                .toList();
    }

    private record Entry(
            String accountId,
            @Nullable String attribution,
            String rowKey,
            String competitionId,
            String teamId,
            @Nullable Object teamName,
            @Nullable Object teamState,
            String seat,
            Map<String, Object> deviation,
            boolean outlier) {

        double dev(String key) {
            return Js.toNumber(deviation.get(key));
        }

        boolean recorded() {
            return "recorded".equals(attribution);
        }
    }

    private record Marks(List<Entry> entries, List<Map<String, Object>> competitions) {}

    /** slip-attribution.util.js {@code seatKey(seat)}. */
    private static String seatKey(
            @Nullable Object competition,
            @Nullable Object gender,
            @Nullable Object ageGroup,
            @Nullable Object apparatus,
            @Nullable Object judgeType) {
        String app = JsValues.truthy(apparatus) ? Ranking.apparatusKey(apparatus) : ANY_APPARATUS;
        return String.join(
                "|",
                idOf(competition),
                JsValues.truthy(gender) ? JsValues.string(gender) : "",
                JsValues.truthy(ageGroup) ? JsValues.string(ageGroup) : "",
                app,
                JsValues.truthy(judgeType) ? JsValues.string(judgeType) : "");
    }

    /** {@code resolveSlipAuthor({ doc, row, slip, seatIndex })}: the slip's account, else the seat holder's. */
    private static String[] author(Document doc, Map<?, ?> row, Map<?, ?> slip, Map<String, String> seatIndex) {
        if (JsValues.truthy(slip.get("judgeAccountId"))) {
            return new String[] {
                idOf(slip.get("judgeAccountId")), "inferred".equals(slip.get("attribution")) ? "inferred" : "recorded"
            };
        }
        String judgeType = SEAT_BY_ROLE.get(String.valueOf(slip.get("judgeRole")));
        if (judgeType == null) {
            return new String[] {null, null};
        }
        String account = seatIndex.get(seatKey(
                doc.get("competition"), doc.get("gender"), doc.get("ageGroup"), row.get("apparatus"), judgeType));
        if (account == null) {
            account = seatIndex.get(
                    seatKey(doc.get("competition"), doc.get("gender"), doc.get("ageGroup"), null, judgeType));
        }
        return new String[] {account, account == null ? null : "inferred"};
    }

    /** {@code collectJudgeMarks({ accountIds, competitionIds })}: {@code accountIds} null is every judge. */
    private Marks collect(@Nullable Set<String> accountIds, @Nullable List<String> competitionIds) {
        Document seatQuery = new Document("judgeAccount", new Document("$type", "objectId"));
        if (accountIds != null) {
            seatQuery.put("judgeAccount", new Document("$in", new ArrayList<>(accountIds)));
        }
        if (competitionIds != null) {
            seatQuery.put("competition", new Document("$in", new ArrayList<>(competitionIds)));
        }
        List<Document> ownSeats = compat.find(mongo.getDb(), "Judge", compat.notDeleted("Judge", seatQuery), null);
        List<String> meetIds = competitionIds != null
                ? competitionIds
                : new ArrayList<>(new LinkedHashSet<>(
                        ownSeats.stream().map(s -> idOf(s.get("competition"))).toList()));
        List<Document> allSeats = accountIds != null && !meetIds.isEmpty()
                ? compat.find(
                        mongo.getDb(),
                        "Judge",
                        compat.notDeleted(
                                "Judge",
                                new Document("competition", new Document("$in", new ArrayList<>(meetIds)))
                                        .append("judgeAccount", new Document("$type", "objectId"))),
                        null)
                : ownSeats;
        Map<String, String> seatIndex = new HashMap<>();
        for (Document s : allSeats) {
            String account = idOf(s.get("judgeAccount"));
            if (!account.isEmpty()) {
                seatIndex.put(
                        seatKey(
                                s.get("competition"),
                                s.get("gender"),
                                s.get("ageGroup"),
                                s.get("apparatus"),
                                s.get("judgeType")),
                        account);
            }
        }
        Document docQuery;
        if (competitionIds != null) {
            docQuery = new Document("competition", new Document("$in", new ArrayList<>(competitionIds)));
        } else if (accountIds != null) {
            List<Object> or = new ArrayList<>();
            or.add(new Document("playerScores.judgeSlips.judgeAccountId", new Document("$in", oids(accountIds))));
            if (!meetIds.isEmpty()) {
                or.add(new Document("competition", new Document("$in", oids(meetIds))));
            }
            docQuery = new Document("$or", or);
        } else {
            docQuery = new Document();
        }
        List<Document> docs =
                compat.find(mongo.getDb(), "Score", compat.notDeleted("Score", published(docQuery)), null);
        compat.populate(mongo.getDb(), "Score", docs, "teamId", "name stateUnit");
        List<Entry> entries = new ArrayList<>();
        for (Document doc : docs) {
            String teamId = idOf(doc.get("teamId"));
            Object teamName = JsValues.get(doc.get("teamId"), "name");
            Object teamState = JsValues.get(doc.get("teamId"), "stateUnit");
            for (Object o : ScoreReads.published(doc)) {
                Map<?, ?> row = (Map<?, ?>) o;
                Map<String, Slips.Seat> bySeat = Slips.bySeat(row.get("judgeSlips"));
                Map<String, Map<String, Object>> deviations = new LinkedHashMap<>();
                for (String seat : bySeat.keySet()) {
                    Map<String, Object> dev = JudgeLean.panelDeviation(seat, bySeat);
                    if (dev != null) {
                        deviations.put(seat, dev);
                    }
                }
                List<String> order = new ArrayList<>(deviations.keySet());
                JsSort.sort(
                        order,
                        (a, b) -> Math.abs(Js.toNumber(java.util.Objects.requireNonNull(deviations.get(b))
                                        .get("total")))
                                - Math.abs(Js.toNumber(java.util.Objects.requireNonNull(deviations.get(a))
                                        .get("total"))));
                String worst = order.isEmpty() ? null : order.get(0);
                for (Map.Entry<String, Map<String, Object>> e : deviations.entrySet()) {
                    String[] who = author(
                            doc,
                            row,
                            java.util.Objects.requireNonNull(bySeat.get(e.getKey()))
                                    .slip(),
                            seatIndex);
                    if (who[0] == null || who[0].isEmpty()) {
                        continue;
                    }
                    if (accountIds != null && !accountIds.contains(who[0])) {
                        continue;
                    }
                    entries.add(new Entry(
                            who[0],
                            who[1],
                            idOf(doc) + ":" + idOf(row),
                            idOf(doc.get("competition")),
                            teamId,
                            JsValues.truthy(teamName) ? teamName : "Unknown team",
                            JsValues.truthy(teamState) ? teamState : null,
                            e.getKey(),
                            e.getValue(),
                            JsValues.truthy(row.get("baseScoreApplied"))
                                    && e.getKey().equals(worst)));
                }
            }
        }
        List<Map<String, Object>> competitions = new ArrayList<>(athletes.loadCompetitions(
                        entries.stream().map(Entry::competitionId).toList())
                .values());
        JsSort.sort(competitions, AthleteStats::byDate);
        return new Marks(entries, competitions);
    }

    /** published-score.util.js {@code publishedScoreQuery(criteria)}: an {@code $or} of its own moves the gate to {@code $and}. */
    private static Document published(Document criteria) {
        if (!criteria.containsKey("$or")) {
            return AthleteStats.publishedQuery(criteria);
        }
        Document gate = AthleteStats.publishedQuery(new Document());
        Document q = new Document(criteria);
        q.put("$and", List.of(gate));
        return q;
    }

    private static <K> Map<K, List<Entry>> groupBy(List<Entry> list, Function<Entry, K> key) {
        Map<K, List<Entry>> out = new LinkedHashMap<>();
        for (Entry e : list) {
            out.computeIfAbsent(key.apply(e), k -> new ArrayList<>()).add(e);
        }
        return out;
    }

    private static List<Double> totals(List<Entry> list) {
        return list.stream().map(e -> e.dev("total")).toList();
    }

    /** {@code judgeProfile(entries, judgeState, competitions)}: a judge's summary, per meet, per team and home state. */
    private static Map<String, Object> profile(
            List<Entry> entries, @Nullable Object judgeState, List<Map<String, Object>> competitions) {
        List<Entry> recorded = entries.stream().filter(Entry::recorded).toList();
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("performances", entries.size());
        summary.put("strictness", JudgeLean.describe(totals(entries)));
        summary.put(
                "agreement",
                JudgeLean.round3(
                        JudgeLean.mean(totals(entries).stream().map(Math::abs).toList())));
        Map<String, Object> sections = new LinkedHashMap<>();
        for (String k : List.of("difficulty", "combination", "execution")) {
            sections.put(
                    k, JudgeLean.describe(entries.stream().map(e -> e.dev(k)).toList()));
        }
        summary.put("sections", sections);
        summary.put("outliers", (int) entries.stream().filter(Entry::outlier).count());
        summary.put(
                "inferredShare",
                entries.isEmpty()
                        ? (Object) 0
                        : (Object) JudgeLean.round3((entries.size() - recorded.size()) / (double) entries.size()));
        Map<Object, Map<String, Object>> compById = new HashMap<>();
        competitions.forEach(c -> compById.put(c.get("id"), c));
        List<Map<String, Object>> byCompetition = new ArrayList<>();
        groupBy(entries, Entry::competitionId).forEach((id, list) -> {
            Map<String, Object> stats = JudgeLean.describe(totals(list));
            Map<String, Object> comp = compById.getOrDefault(id, Map.of());
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("competitionId", id);
            m.put("name", JsValues.truthy(comp.get("name")) ? comp.get("name") : "");
            m.put("date", JsValues.truthy(comp.get("startDate")) ? comp.get("startDate") : null);
            m.put("performances", list.size());
            m.put("strictness", stats.get("mean"));
            m.put("agreement", stats.get("meanAbs"));
            byCompetition.add(m);
        });
        JsSort.sort(byCompetition, AthleteStats::byDate);
        String home = JudgeLean.stateKey(judgeState);
        List<Map<String, Object>> byTeam = new ArrayList<>();
        groupBy(entries, Entry::teamId).forEach((teamId, list) -> {
            Map<String, Object> all = JudgeLean.compareGroups(
                    totals(list),
                    totals(entries.stream()
                            .filter(e -> !e.teamId().equals(teamId))
                            .toList()));
            Map<String, Object> sure = JudgeLean.compareGroups(
                    totals(list.stream().filter(Entry::recorded).toList()),
                    totals(recorded.stream()
                            .filter(e -> !e.teamId().equals(teamId))
                            .toList()));
            Entry first = list.get(0);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("teamId", teamId);
            m.put("teamName", first.teamName());
            m.put("stateUnit", first.teamState());
            m.put("isHomeState", home != null && home.equals(JudgeLean.stateKey(first.teamState())));
            m.putAll(all);
            m.put("flagged", sure.get("flagged"));
            m.put("inferred", (int) list.stream().filter(e -> !e.recorded()).count());
            byTeam.add(m);
        });
        JsSort.sort(byTeam, (a, b) -> Math.abs(leanOf(b)) - Math.abs(leanOf(a)));
        Map<String, Object> homeState = null;
        if (home != null) {
            Function<Entry, Boolean> isHome = e -> home.equals(JudgeLean.stateKey(e.teamState()));
            Map<String, Object> all = JudgeLean.compareGroups(
                    totals(entries.stream().filter(isHome::apply).toList()),
                    totals(entries.stream().filter(e -> !isHome.apply(e)).toList()));
            Map<String, Object> sure = JudgeLean.compareGroups(
                    totals(recorded.stream().filter(isHome::apply).toList()),
                    totals(recorded.stream().filter(e -> !isHome.apply(e)).toList()));
            if (Js.toNumber(all.get("n")) > 0) {
                homeState = new LinkedHashMap<>(all);
                homeState.put("flagged", sure.get("flagged"));
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("summary", summary);
        out.put("byCompetition", byCompetition);
        out.put("byTeam", byTeam);
        out.put("homeState", homeState);
        return out;
    }

    /** {@code Math.abs(x.lean ?? 0)}'s argument. */
    private static double leanOf(Map<?, ?> m) {
        return m.get("lean") == null ? 0 : Js.toNumber(m.get("lean"));
    }

    private static String fullName(Map<?, ?> account) {
        List<String> parts = new ArrayList<>();
        for (String k : List.of("firstName", "lastName")) {
            if (JsValues.truthy(account.get(k))) {
                parts.add(JsValues.string(account.get(k)));
            }
        }
        return String.join(" ", parts);
    }

    /** {@code getJudgeStats(account, { competitionId })}: a judge's own marking pattern. */
    public Map<String, Object> judge(Map<String, Object> account, @Nullable Object competitionId) {
        String accountId = idOf(account);
        boolean scoped = JsValues.truthy(competitionId);
        Marks marks = collect(Set.of(accountId), scoped ? List.of(JsValues.string(competitionId)) : null);
        List<Map<String, Object>> allMeets =
                scoped ? collect(Set.of(accountId), null).competitions() : marks.competitions();
        Map<String, Object> judge = new LinkedHashMap<>();
        judge.put("id", accountId);
        judge.put("name", fullName(account));
        judge.put("stateUnit", JsValues.truthy(account.get("stateUnit")) ? account.get("stateUnit") : null);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("judge", judge);
        out.put("competitions", allMeets);
        out.put("scope", scope(competitionId));
        out.put("thresholds", JudgeLean.thresholds());
        out.putAll(profile(marks.entries(), account.get("stateUnit"), marks.competitions()));
        return out;
    }

    private static Map<String, Object> scope(@Nullable Object competitionId) {
        Map<String, Object> scope = new LinkedHashMap<>();
        scope.put("competitionId", JsValues.truthy(competitionId) ? competitionId : null);
        return scope;
    }

    /**
     * {@code getJudgeIntegrity({ user, userType, competitionId })}: every judge against every team they marked. An
     * admin names one of their meets; a Super Admin any meet, or none for all.
     */
    public Map<String, Object> fairness(Map<String, Object> user, String userType, @Nullable Object competitionId) {
        boolean superAdmin = "superadmin".equals(userType) || "superadmin".equals(user.get("role"));
        boolean scoped = JsValues.truthy(competitionId);
        if (!superAdmin) {
            if (!scoped) {
                throw ApiException.withDetailText(ErrorCode.VALIDATION_ERROR, "Choose a competition", "competitionId");
            }
            List<String> allowed = new ArrayList<>();
            for (Object c : user.get("competitions") instanceof List<?> l ? l : List.of()) {
                allowed.add(idOf(c));
            }
            if (!allowed.contains(JsValues.string(competitionId))) {
                throw ApiException.of(
                        ErrorCode.AUTHORIZATION_ERROR, "You are not assigned to this competition", Map.of());
            }
        }
        Marks marks = collect(null, scoped ? List.of(JsValues.string(competitionId)) : null);
        List<Entry> entries = marks.entries();
        List<String> accountIds = new ArrayList<>(
                new LinkedHashSet<>(entries.stream().map(Entry::accountId).toList()));
        Map<String, Document> accountById = new HashMap<>();
        if (!accountIds.isEmpty()) {
            for (Document a : compat.find(
                    mongo.getDb(),
                    "JudgeAccount",
                    compat.notDeleted(
                            "JudgeAccount", new Document("_id", new Document("$in", new ArrayList<>(accountIds)))),
                    "firstName lastName stateUnit certificationLevel")) {
                accountById.put(idOf(a), a);
            }
        }
        List<Map<String, Object>> judges = new ArrayList<>();
        List<Map<String, Object>> cells = new ArrayList<>();
        List<Map<String, Object>> flags = new ArrayList<>();
        groupBy(entries, Entry::accountId).forEach((accountId, list) -> {
            Map<?, ?> acc = accountById.containsKey(accountId) ? accountById.get(accountId) : Map.of();
            String full = fullName(acc);
            String name = full.isEmpty() ? "Unknown judge" : full;
            Map<String, Object> profile = profile(list, acc.get("stateUnit"), marks.competitions());
            @SuppressWarnings("unchecked")
            Map<String, Object> summary =
                    (Map<String, Object>) java.util.Objects.requireNonNull(profile.get("summary"));
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> byTeam =
                    (List<Map<String, Object>>) java.util.Objects.requireNonNull(profile.get("byTeam"));
            @SuppressWarnings("unchecked")
            Map<String, Object> homeState = (Map<String, Object>) profile.get("homeState");
            Map<String, Object> j = new LinkedHashMap<>();
            j.put("id", accountId);
            j.put("name", name);
            j.put("stateUnit", JsValues.truthy(acc.get("stateUnit")) ? acc.get("stateUnit") : null);
            j.put(
                    "certificationLevel",
                    JsValues.truthy(acc.get("certificationLevel")) ? acc.get("certificationLevel") : null);
            j.put("performances", list.size());
            j.put("strictness", summary.get("strictness"));
            j.put("agreement", summary.get("agreement"));
            j.put("inferredShare", summary.get("inferredShare"));
            j.put("homeState", homeState);
            j.put("flaggedTeams", (int) byTeam.stream()
                    .filter(t -> Boolean.TRUE.equals(t.get("flagged")))
                    .count());
            judges.add(j);
            for (Map<String, Object> team : byTeam) {
                Map<String, Object> cell = new LinkedHashMap<>();
                cell.put("judgeId", accountId);
                cell.putAll(team);
                cells.add(cell);
                if (Boolean.TRUE.equals(team.get("flagged"))) {
                    Map<String, Object> flag = new LinkedHashMap<>();
                    flag.put("kind", "team");
                    flag.put("judgeId", accountId);
                    flag.put("judgeName", name);
                    flag.putAll(team);
                    flags.add(flag);
                }
            }
            if (homeState != null && Boolean.TRUE.equals(homeState.get("flagged"))) {
                Map<String, Object> flag = new LinkedHashMap<>();
                flag.put("kind", "homeState");
                flag.put("judgeId", accountId);
                flag.put("judgeName", name);
                if (acc.containsKey("stateUnit")) {
                    flag.put("stateUnit", acc.get("stateUnit"));
                }
                flag.putAll(homeState);
                flags.add(flag);
            }
        });
        List<Map<String, Object>> teams = new ArrayList<>();
        groupBy(entries, Entry::teamId).forEach((teamId, list) -> {
            Map<String, Object> t = new LinkedHashMap<>();
            t.put("id", teamId);
            t.put("name", list.get(0).teamName());
            t.put("stateUnit", list.get(0).teamState());
            t.put("performances", list.size());
            teams.add(t);
        });
        JsSort.sort(
                teams, (a, b) -> LocaleCompare.compare(JsValues.string(a.get("name")), JsValues.string(b.get("name"))));
        JsSort.sort(judges, (a, b) -> {
            double byFlags = Js.toNumber(b.get("flaggedTeams")) - Js.toNumber(a.get("flaggedTeams"));
            return byFlags != 0 ? byFlags : Math.abs(meanOf(b)) - Math.abs(meanOf(a));
        });
        JsSort.sort(flags, (a, b) -> Math.abs(Js.toNumber(b.get("lean"))) - Math.abs(Js.toNumber(a.get("lean"))));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("scope", scope(competitionId));
        out.put("competitions", marks.competitions());
        out.put("thresholds", JudgeLean.thresholds());
        out.put(
                "performances",
                new LinkedHashSet<>(entries.stream().map(Entry::rowKey).toList()).size());
        out.put("judges", judges);
        out.put("teams", teams);
        out.put("cells", cells);
        out.put("flags", flags);
        return out;
    }

    /** {@code b.strictness.mean || 0}. */
    private static double meanOf(Map<?, ?> judge) {
        Object mean = JsValues.get(judge.get("strictness"), "mean");
        return JsValues.truthy(mean) ? Js.toNumber(mean) : 0;
    }
}
