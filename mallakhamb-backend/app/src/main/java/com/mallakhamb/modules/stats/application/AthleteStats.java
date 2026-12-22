package com.mallakhamb.modules.stats.application;

import com.mallakhamb.engines.js.Js;
import com.mallakhamb.engines.js.JsSort;
import com.mallakhamb.engines.ranking.Ranking;
import com.mallakhamb.engines.rulebook.Rulebook;
import com.mallakhamb.engines.rulebook.RulebookRegistry;
import com.mallakhamb.kernel.vocabulary.Apparatus;
import com.mallakhamb.modules.results.application.PublicBoard;
import com.mallakhamb.modules.scoring.application.PlayerRows;
import com.mallakhamb.modules.scoring.application.ScoreReads;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.mongo.MongooseCompat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.bson.Document;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Service;

/**
 * stats.service.js {@code getPlayerStats} and {@code getCoachStats}: published performances only, placed by the
 * public board's ranks, with the published section averages. Players and coaches see seats, never judges.
 */
@Service
public class AthleteStats {

    private static final Logger log = LoggerFactory.getLogger(AthleteStats.class);
    private static final List<String> SECTION_KEYS = List.of("difficulty", "combination", "execution");

    private final MongoTemplate mongo;
    private final MongooseCompat compat;
    private final ScoreReads scores;
    private final PublicBoard board;
    private final RulebookRegistry rulebooks;

    public AthleteStats(
            MongoTemplate mongo,
            MongooseCompat compat,
            ScoreReads scores,
            PublicBoard board,
            RulebookRegistry rulebooks) {
        this.mongo = mongo;
        this.compat = compat;
        this.scores = scores;
        this.board = board;
        this.rulebooks = rulebooks;
    }

    /** stats.service.js {@code idOf(value)}: a document's {@code _id}, else the value, as a string; '' for none. */
    static String idOf(@Nullable Object value) {
        if (value instanceof Map<?, ?> m) {
            return JsValues.truthy(m.get("_id")) ? JsValues.string(m.get("_id")) : "[object Object]";
        }
        return JsValues.truthy(value) ? JsValues.string(value) : "";
    }

    /** published-score.util.js {@code publishedScoreQuery(criteria)} for criteria with no {@code $or}. */
    static Document publishedQuery(Document criteria) {
        Document q = new Document(criteria);
        q.put(
                "$or",
                List.of(
                        new Document("isLocked", true),
                        new Document("lockedApparatus.0", new Document("$exists", true)),
                        new Document("playerScores.scorerLocked", true)));
        return q;
    }

    private List<Document> publishedSheets(Document criteria) {
        List<Document> docs =
                compat.find(mongo.getDb(), "Score", compat.notDeleted("Score", publishedQuery(criteria)), null);
        compat.populate(mongo.getDb(), "Score", docs, "teamId", "name stateUnit");
        return docs;
    }

    private record Pair(Document doc, Map<?, ?> row) {}

    // ---- player

    /** {@code getPlayerStats(player)}. */
    public Map<String, Object> player(Map<String, Object> player) {
        String playerId = idOf(player);
        Object id = JsValues.truthy(player.get("_id")) ? player.get("_id") : playerId;
        List<Pair> pairs = new ArrayList<>();
        for (Document doc : publishedSheets(new Document("playerScores.playerId", id))) {
            for (Object row : ScoreReads.published(doc)) {
                if (idOf(((Map<?, ?>) row).get("playerId")).equals(playerId)) {
                    pairs.add(new Pair(doc, (Map<?, ?>) row));
                }
            }
        }
        List<Map<String, Object>> performances = performances(pairs, true);
        List<String> parts = new ArrayList<>();
        for (String k : List.of("firstName", "lastName")) {
            if (JsValues.truthy(player.get(k))) {
                parts.add(JsValues.string(player.get(k)));
            }
        }
        Object name = String.join(" ", parts);
        if (!JsValues.truthy(name)) {
            Object first = pairs.isEmpty() ? null : pairs.get(0).row().get("playerName");
            name = JsValues.truthy(first) ? first : "";
        }
        Map<String, Object> who = new LinkedHashMap<>();
        who.put("id", playerId);
        who.put("name", name);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("player", who);
        out.put("competitions", competitionList(performances));
        out.put("performances", performances);
        out.put("checklists", checklistsFor(performances));
        out.put("summary", summarize(performances));
        return out;
    }

    // ---- coach

    /** {@code getCoachStats(coach)}: the coach's active teams' athletes, and each team's championship place per meet. */
    public Map<String, Object> coach(Map<String, Object> coach) {
        List<Document> teams = compat.find(
                mongo.getDb(),
                "Team",
                compat.notDeleted("Team", new Document("coach", coach.get("_id")).append("isActive", true)),
                null);
        Map<String, Object> out = new LinkedHashMap<>();
        if (teams.isEmpty()) {
            out.put("teams", List.of());
            out.put("competitions", List.of());
            out.put("performances", List.of());
            out.put("athletes", List.of());
            out.put("teamTrend", List.of());
            out.put("checklists", Map.of());
            return out;
        }
        List<Object> teamIds = teams.stream().map(t -> t.get("_id")).toList();
        List<Document> docs = publishedSheets(new Document("teamId", new Document("$in", teamIds)));
        List<Pair> pairs = new ArrayList<>();
        for (Document doc : docs) {
            for (Object row : ScoreReads.published(doc)) {
                pairs.add(new Pair(doc, (Map<?, ?>) row));
            }
        }
        List<Map<String, Object>> performances = performances(pairs, false);
        Map<Object, List<Map<String, Object>>> byAthlete = new LinkedHashMap<>();
        for (Map<String, Object> p : performances) {
            byAthlete.computeIfAbsent(p.get("playerId"), k -> new ArrayList<>()).add(p);
        }
        List<Object> athletes = new ArrayList<>();
        byAthlete.forEach((playerId, list) -> {
            Map<String, Object> first = list.get(0);
            Map<String, Object> a = new LinkedHashMap<>();
            a.put("playerId", playerId);
            putIfPresent(a, "name", first, "playerName");
            a.put("teamId", first.get("teamId"));
            a.put("teamName", first.get("teamName"));
            a.put("gender", first.get("gender"));
            a.put("ageGroup", first.get("ageGroup"));
            a.putAll(summarize(list));
            athletes.add(a);
        });
        Set<String> coachTeams = new LinkedHashSet<>();
        teamIds.forEach(t -> coachTeams.add(JsValues.string(t)));
        List<Object> teamList = new ArrayList<>();
        for (Document t : teams) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", idOf(t));
            putIfPresent(m, "name", t, "name");
            teamList.add(m);
        }
        out.put("teams", teamList);
        out.put("competitions", competitionList(performances));
        out.put("performances", performances);
        out.put("athletes", athletes);
        out.put("teamTrend", teamTrend(docs, coachTeams));
        out.put("checklists", checklistsFor(performances));
        return out;
    }

    private static void putIfPresent(Map<String, Object> out, String key, Map<?, ?> src, String from) {
        if (src.containsKey(from)) {
            out.put(key, src.get(from));
        }
    }

    private record Category(
            String competitionId,
            @Nullable Object gender,
            @Nullable Object ageGroup) {}

    /** {@code teamTrend(docs, coachTeamIds)}: each Competition I category's championship place of the coach's teams. */
    private List<Map<String, Object>> teamTrend(List<Document> docs, Set<String> coachTeams) {
        Map<String, Category> categories = new LinkedHashMap<>();
        for (Document doc : docs) {
            if (!"Competition I".equals(doc.get("competitionType"))) {
                continue;
            }
            String competitionId = idOf(doc.get("competition"));
            categories.put(
                    competitionId + "|" + JsValues.string(doc.get("gender")) + "|"
                            + JsValues.string(doc.get("ageGroup")),
                    new Category(competitionId, doc.get("gender"), doc.get("ageGroup")));
        }
        Map<String, Map<String, Object>> competitions = loadCompetitions(
                categories.values().stream().map(Category::competitionId).toList());
        List<Map<String, Object>> trend = new ArrayList<>();
        for (Category c : categories.values()) {
            List<Object> standing;
            try {
                standing = board.teamChampionship(c.competitionId(), c.gender(), c.ageGroup());
            } catch (RuntimeException e) {
                log.atWarn().addKeyValue("error", e.getMessage()).log("Team championship unavailable for stats");
                continue;
            }
            Map<String, Object> comp = competitions.getOrDefault(c.competitionId(), Map.of());
            for (Object o : standing) {
                Map<?, ?> team = (Map<?, ?>) o;
                if (!coachTeams.contains(JsValues.string(team.get("teamId")))) {
                    continue;
                }
                Map<String, Object> t = new LinkedHashMap<>();
                t.put("competitionId", c.competitionId());
                t.put("competitionName", JsValues.truthy(comp.get("name")) ? comp.get("name") : "");
                t.put("date", JsValues.truthy(comp.get("startDate")) ? comp.get("startDate") : null);
                t.put("gender", c.gender());
                t.put("ageGroup", c.ageGroup());
                t.put("teamId", JsValues.string(team.get("teamId")));
                t.put("teamName", team.get("teamName"));
                t.put("total", JudgeLean.round3(Js.toNumber(team.get("totalScore"))));
                t.put("rank", team.get("rank"));
                t.put("teamsInStanding", standing.size());
                trend.add(t);
            }
        }
        JsSort.sort(trend, AthleteStats::byDate);
        return trend;
    }

    // ---- performances

    /** {@code buildPerformances(pairs, { withPanel })}: each published row with its meet and its category's board. */
    private List<Map<String, Object>> performances(List<Pair> pairs, boolean withPanel) {
        Map<String, Map<String, Object>> competitions = loadCompetitions(
                pairs.stream().map(p -> idOf(p.doc().get("competition"))).toList());
        Map<String, Map<String, Board>> boards = new HashMap<>();
        Rulebook r = rulebooks.current();
        List<Map<String, Object>> out = new ArrayList<>();
        for (Pair p : pairs) {
            Document doc = p.doc();
            String key = idOf(doc.get("competition")) + "|" + JsValues.string(doc.get("gender")) + "|"
                    + JsValues.string(doc.get("ageGroup")) + "|" + JsValues.string(doc.get("competitionType"));
            Map<String, Board> board = boards.computeIfAbsent(key, k -> categoryBoard(doc));
            Map<String, Object> comp = competitions.getOrDefault(idOf(doc.get("competition")), Map.of());
            out.add(performance(r, doc, p.row(), comp, board, withPanel));
        }
        JsSort.sort(out, AthleteStats::byDate);
        return out;
    }

    /** One apparatus of a category's published standing: its field, averages, bests and each athlete's place. */
    private record Board(
            int fieldSize,
            @Nullable Double average,
            @Nullable Double best,
            Map<String, @Nullable Double> sectionAverage,
            Map<String, @Nullable Double> sectionBest,
            Map<String, @Nullable Object> rankByPlayer) {}

    /** {@code categoryBoard(doc)}: read through the public board, so ranks are the board's. */
    private Map<String, Board> categoryBoard(Document doc) {
        List<Map<String, Object>> sheets = List.of();
        try {
            sheets = scores.publicScores(
                    idOf(doc.get("competition")),
                    null,
                    doc.get("gender"),
                    doc.get("ageGroup"),
                    doc.get("competitionType"),
                    null);
        } catch (RuntimeException e) {
            log.atWarn().addKeyValue("error", e.getMessage()).log("Category standing unavailable for stats");
        }
        Map<String, List<Map<?, ?>>> byApparatus = new LinkedHashMap<>();
        for (Map<String, Object> sheet : sheets) {
            for (Object row : sheet.get("playerScores") instanceof List<?> l ? l : List.of()) {
                Map<?, ?> r = (Map<?, ?>) row;
                byApparatus
                        .computeIfAbsent(Ranking.apparatusKey(r.get("apparatus")), k -> new ArrayList<>())
                        .add(r);
            }
        }
        Map<String, Board> out = new LinkedHashMap<>();
        byApparatus.forEach((app, rows) -> {
            List<Slips.Average> sections = new ArrayList<>();
            List<Double> finals = new ArrayList<>();
            Map<String, @Nullable Object> ranks = new HashMap<>();
            for (Map<?, ?> row : rows) {
                Slips.Average a = Slips.average(row.get("judgeSlips"), row.get("panelSize"));
                if (a != null) {
                    sections.add(a);
                }
                finals.add(Slips.num(row.get("finalScore")));
                ranks.put(idOf(row.get("playerId")), row.get("rank"));
            }
            Map<String, @Nullable Double> sectionAverage = new LinkedHashMap<>();
            Map<String, @Nullable Double> sectionBest = new LinkedHashMap<>();
            for (String k : SECTION_KEYS) {
                List<Double> values = sections.stream().map(s -> section(s, k)).toList();
                sectionAverage.put(k, JudgeLean.round3(JudgeLean.mean(values)));
                sectionBest.put(
                        k,
                        values.isEmpty()
                                ? null
                                : JudgeLean.round3(values.stream().reduce(Double.NEGATIVE_INFINITY, Math::max)));
            }
            out.put(
                    app,
                    new Board(
                            rows.size(),
                            JudgeLean.round3(JudgeLean.mean(finals)),
                            JudgeLean.round3(finals.stream().reduce(Double.NEGATIVE_INFINITY, Math::max)),
                            sectionAverage,
                            sectionBest,
                            ranks));
        });
        return out;
    }

    private static double section(Slips.Average a, String key) {
        return switch (key) {
            case "difficulty" -> a.difficulty();
            case "combination" -> a.combination();
            case "execution" -> a.execution();
            default -> a.bonus();
        };
    }

    /** {@code loadCompetitions(ids)}: the meets' headers by id. */
    Map<String, Map<String, Object>> loadCompetitions(List<String> ids) {
        List<String> unique = new ArrayList<>(
                new LinkedHashSet<>(ids.stream().filter(JsValues::truthy).toList()));
        Map<String, Map<String, Object>> out = new LinkedHashMap<>();
        if (unique.isEmpty()) {
            return out;
        }
        for (Document c : compat.find(
                mongo.getDb(),
                "Competition",
                compat.notDeleted("Competition", new Document("_id", new Document("$in", unique))),
                "name level place year startDate endDate")) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", idOf(c));
            for (String k : List.of("name", "level", "place", "year", "startDate", "endDate")) {
                putIfPresent(m, k, c, k);
            }
            out.put(idOf(c), m);
        }
        return out;
    }

    /** {@code byDate(a, b)}: by {@code date}, else {@code startDate}; none sorts as 0. */
    static double byDate(Map<?, ?> a, Map<?, ?> b) {
        return time(a) - time(b);
    }

    private static double time(Map<?, ?> m) {
        Object d = m.get("date") != null ? m.get("date") : m.get("startDate");
        return d instanceof Date date ? date.getTime() : 0;
    }

    /** {@code competitionList(performances)}: the meets they span, oldest first. */
    private static List<Map<String, Object>> competitionList(List<Map<String, Object>> performances) {
        Map<Object, Map<String, Object>> seen = new LinkedHashMap<>();
        for (Map<String, Object> p : performances) {
            seen.computeIfAbsent(p.get("competitionId"), k -> {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", k);
                m.put("name", p.get("competitionName"));
                m.put("level", p.get("competitionLevel"));
                m.put("date", p.get("date"));
                return m;
            });
        }
        List<Map<String, Object>> out = new ArrayList<>(seen.values());
        JsSort.sort(out, AthleteStats::byDate);
        return out;
    }

    /** cop-rules.js {@code getCombinationChecklist(apparatus)}. */
    private List<Rulebook.ChecklistItem> checklist(String apparatus) {
        return java.util.Objects.requireNonNull(
                rulebooks.current().combinationChecklists().get(Apparatus.fromWire(apparatus)));
    }

    /** {@code checklistsFor(performances)}: each apparatus's checklist text, once. */
    private Map<String, Object> checklistsFor(List<Map<String, Object>> performances) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map<String, Object> p : performances) {
            String apparatus = JsValues.string(p.get("apparatus"));
            if (!out.containsKey(apparatus)) {
                List<Object> items = new ArrayList<>();
                for (Rulebook.ChecklistItem i : checklist(apparatus)) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", i.id());
                    m.put("rule", i.rule());
                    m.put("penalty", i.penalty());
                    items.add(m);
                }
                out.put(apparatus, items);
            }
        }
        return out;
    }

    /** {@code detailedSlips(row, countedSeats)}: the breakdowns of the counted slips that carry one. */
    private static List<Map<?, ?>> detailedSlips(Map<?, ?> row, @Nullable List<String> countedSeats) {
        Map<String, Slips.Seat> bySeat = Slips.bySeat(row.get("judgeSlips"));
        List<String> pool =
                countedSeats != null && !countedSeats.isEmpty() ? countedSeats : new ArrayList<>(bySeat.keySet());
        List<Map<?, ?>> out = new ArrayList<>();
        for (String seat : pool) {
            Slips.Seat s = bySeat.get(seat);
            if (s != null && s.slip().get("breakdown") instanceof Map<?, ?> b && !b.isEmpty()) {
                out.add(b);
            }
        }
        return out;
    }

    /** {@code checklistSummary(row, apparatus, countedSeats)}: how many counted judges ticked each item. */
    private @Nullable Map<String, Object> checklistSummary(
            Map<?, ?> row, String apparatus, @Nullable List<String> countedSeats) {
        List<Map<?, ?>> checked = new ArrayList<>();
        for (Map<?, ?> b : detailedSlips(row, countedSeats)) {
            // shortcut: an array-shaped `checked` (never written by the app) is skipped, not indexed as Node would
            if (b.get("combination") instanceof Map<?, ?> c && c.get("checked") instanceof Map<?, ?> marks) {
                checked.add(marks);
            }
        }
        if (checked.isEmpty()) {
            return null;
        }
        List<Object> items = new ArrayList<>();
        for (Rulebook.ChecklistItem item : checklist(apparatus)) {
            int met = 0;
            for (Map<?, ?> marks : checked) {
                if (JsValues.truthy(marks.get(String.valueOf(item.id())))) {
                    met++;
                }
            }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", item.id());
            m.put("metBy", met);
            items.add(m);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("of", checked.size());
        out.put("items", items);
        return out;
    }

    /** {@code elementSummary(row, countedSeats)}: the median A / B / C counts of the counted judges. */
    private static @Nullable Map<String, Object> elementSummary(Map<?, ?> row, @Nullable List<String> countedSeats) {
        List<Map<?, ?>> difficulty = new ArrayList<>();
        for (Map<?, ?> b : detailedSlips(row, countedSeats)) {
            if (b.get("difficulty") instanceof Map<?, ?> d) {
                difficulty.add(d);
            }
        }
        if (difficulty.isEmpty()) {
            return null;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        for (String[] k : new String[][] {{"a", "aClass"}, {"b", "bClass"}, {"c", "cClass"}}) {
            List<Double> values =
                    difficulty.stream().map(d -> Slips.num(d.get(k[1]))).toList();
            out.put(k[0], (double) Math.round(java.util.Objects.requireNonNull(JudgeLean.median(values))));
        }
        return out;
    }

    /** {@code buildPerformance({ doc, row, comp, board, withPanel })}. */
    private Map<String, Object> performance(
            Rulebook r,
            Document doc,
            Map<?, ?> row,
            Map<String, Object> comp,
            Map<String, Board> board,
            boolean withPanel) {
        String apparatus = Ranking.apparatusKey(row.get("apparatus"));
        Map<String, Object> enriched = PlayerRows.enrich(r, row);
        Slips.Average sections = Slips.average(row.get("judgeSlips"), row.get("panelSize"));
        Board context = board.get(apparatus);
        String playerId = idOf(row.get("playerId"));
        Object team = doc.get("teamId");
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("key", idOf(doc) + ":" + idOf(row));
        p.put("competitionId", idOf(doc.get("competition")));
        p.put("competitionName", JsValues.truthy(comp.get("name")) ? comp.get("name") : "");
        p.put("competitionLevel", JsValues.truthy(comp.get("level")) ? comp.get("level") : null);
        p.put("date", JsValues.truthy(comp.get("startDate")) ? comp.get("startDate") : null);
        p.put("competitionType", doc.get("competitionType"));
        p.put("gender", doc.get("gender"));
        p.put("ageGroup", doc.get("ageGroup"));
        p.put("apparatus", apparatus);
        p.put("teamId", idOf(team));
        Object teamName = JsValues.get(team, "name");
        p.put("teamName", JsValues.truthy(teamName) ? teamName : "");
        p.put("playerId", playerId);
        putIfPresent(p, "playerName", row, "playerName");
        p.put("finalScore", JudgeLean.round3(Slips.num(enriched.get("finalScore"))));
        p.put("rank", context == null ? null : context.rankByPlayer().get(playerId));
        p.put("fieldSize", context == null ? null : context.fieldSize());
        if (sections == null) {
            p.put("sections", null);
        } else {
            Map<String, Object> s = new LinkedHashMap<>();
            s.put("difficulty", JudgeLean.round3(sections.difficulty()));
            s.put("combination", JudgeLean.round3(sections.combination()));
            s.put("execution", JudgeLean.round3(sections.execution()));
            s.put("bonus", JudgeLean.round3(sections.bonus()));
            p.put("sections", s);
        }
        Map<String, Object> deductions = new LinkedHashMap<>();
        deductions.put("time", JudgeLean.round3(Slips.num(row.get("deduction"))));
        deductions.put("other", JudgeLean.round3(Slips.num(row.get("otherDeduction"))));
        p.put("deductions", deductions);
        p.put("time", JsValues.truthy(row.get("time")) ? row.get("time") : "");
        if (context == null) {
            p.put("category", null);
        } else {
            Map<String, Object> category = new LinkedHashMap<>();
            category.put("average", context.average());
            category.put("best", context.best());
            category.put("sectionAverage", context.sectionAverage());
            category.put("sectionBest", context.sectionBest());
            p.put("category", category);
        }
        List<String> counted = sections == null ? null : sections.countedSeats();
        p.put("checklist", checklistSummary(row, apparatus, counted));
        p.put("elements", elementSummary(row, counted));
        if (withPanel) {
            Map<String, Slips.Seat> bySeat = Slips.bySeat(row.get("judgeSlips"));
            Set<String> countedSet = new LinkedHashSet<>(counted == null ? List.of() : counted);
            List<Object> panel = new ArrayList<>();
            for (String seat : Slips.SEATS) {
                Slips.Seat s = bySeat.get(seat);
                if (s != null) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("seat", seat);
                    m.put("total", JudgeLean.round3(s.total()));
                    m.put("counted", countedSet.contains(seat));
                    panel.add(m);
                }
            }
            p.put("panel", panel);
        }
        return p;
    }

    /** {@code summarizeAthlete(performances)}: count, meets, average, personal best, best place, improvement. */
    static Map<String, Object> summarize(List<Map<String, Object>> performances) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (performances.isEmpty()) {
            out.put("performances", 0);
            out.put("meets", 0);
            out.put("average", null);
            out.put("personalBest", null);
            out.put("bestRank", null);
            out.put("improvement", null);
            return out;
        }
        Map<String, Object> best = performances.get(0);
        for (Map<String, Object> p : performances.subList(1, performances.size())) {
            if (Js.toNumber(p.get("finalScore")) > Js.toNumber(best.get("finalScore"))) {
                best = p;
            }
        }
        Map<String, Object> bestRank = null;
        for (Map<String, Object> p : performances) {
            if (JsValues.truthy(p.get("rank"))
                    && (bestRank == null || Js.toNumber(p.get("rank")) < Js.toNumber(bestRank.get("rank")))) {
                bestRank = p;
            }
        }
        Map<Object, List<Map<String, Object>>> meets = new LinkedHashMap<>();
        for (Map<String, Object> p : performances) {
            meets.computeIfAbsent(p.get("competitionId"), k -> new ArrayList<>())
                    .add(p);
        }
        List<Map<String, Object>> meetAverages = new ArrayList<>();
        for (List<Map<String, Object>> list : meets.values()) {
            Map<String, Object> m = new HashMap<>();
            m.put("date", list.get(0).get("date"));
            m.put(
                    "avg",
                    JudgeLean.mean(list.stream()
                            .map(p -> Js.toNumber(p.get("finalScore")))
                            .toList()));
            meetAverages.add(m);
        }
        JsSort.sort(meetAverages, AthleteStats::byDate);
        Double improvement = meetAverages.size() >= 2
                ? JudgeLean.round3(
                        Js.toNumber(meetAverages.get(meetAverages.size() - 1).get("avg"))
                                - Js.toNumber(meetAverages.get(0).get("avg")))
                : null;
        out.put("performances", performances.size());
        out.put("meets", meets.size());
        out.put(
                "average",
                JudgeLean.round3(JudgeLean.mean(performances.stream()
                        .map(p -> Js.toNumber(p.get("finalScore")))
                        .toList())));
        Map<String, Object> pb = new LinkedHashMap<>();
        pb.put("score", best.get("finalScore"));
        pb.put("competitionName", best.get("competitionName"));
        pb.put("apparatus", best.get("apparatus"));
        pb.put("key", best.get("key"));
        out.put("personalBest", pb);
        if (bestRank == null) {
            out.put("bestRank", null);
        } else {
            Map<String, Object> br = new LinkedHashMap<>();
            br.put("rank", bestRank.get("rank"));
            br.put("fieldSize", bestRank.get("fieldSize"));
            br.put("competitionName", bestRank.get("competitionName"));
            br.put("apparatus", bestRank.get("apparatus"));
            br.put("key", bestRank.get("key"));
            out.put("bestRank", br);
        }
        out.put("improvement", improvement);
        return out;
    }
}
