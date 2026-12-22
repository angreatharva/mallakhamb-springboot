package com.mallakhamb.modules.results.application;

import com.mallakhamb.engines.eligibility.Eligibility;
import com.mallakhamb.engines.js.Js;
import com.mallakhamb.engines.ranking.Ranking;
import com.mallakhamb.engines.rulebook.Rulebook;
import com.mallakhamb.engines.rulebook.RulebookRegistry;
import com.mallakhamb.engines.team.TeamChampionship;
import com.mallakhamb.kernel.vocabulary.CompetitionType;
import com.mallakhamb.modules.registration.application.SquadApparatus;
import com.mallakhamb.modules.scoring.application.ScoreReads;
import com.mallakhamb.modules.team.application.TeamService;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.mongo.MongooseCompat;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.bson.Document;
import org.jspecify.annotations.Nullable;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Service;

/**
 * public.service.js {@code getPublicCompetitions}, {@code getPublicTeams} and {@code getPublicTeamChampionship}, and
 * cop-rules.js {@code getCopRulesData()} built from the rulebook.
 */
@Service
public class PublicBoard {

    private static final String COMPETITION_FIELDS = "name year place status competitionTypes startDate endDate level"
            + " apparatusConfig apparatusByGender legacyFinals allAgesFinals perAgeGroupFinals ageGroups customAgeGroups";

    private final MongoTemplate mongo;
    private final MongooseCompat compat;
    private final ScoreReads scores;
    private final RulebookRegistry rulebooks;

    public PublicBoard(MongoTemplate mongo, MongooseCompat compat, ScoreReads scores, RulebookRegistry rulebooks) {
        this.mongo = mongo;
        this.compat = compat;
        this.scores = scores;
        this.rulebooks = rulebooks;
    }

    /** {@code getPublicCompetitions()}: every meet not deleted, newest first, the public fields. */
    public List<Document> competitions() {
        return compat.find(
                mongo.getDb(),
                "Competition",
                compat.notDeleted("Competition", new Document("isDeleted", false)),
                COMPETITION_FIELDS,
                new Document("startDate", -1),
                0,
                0);
    }

    /** {@code getCopRulesData()}: the COP tables the client renders, in Node's names and order. */
    public Map<String, Object> copRules() {
        Rulebook r = rulebooks.current();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("edition", r.edition().label());
        Rulebook.PointCeilings c = r.pointCeilings();
        Map<String, Object> ceilings = new LinkedHashMap<>();
        ceilings.put("difficulty", c.difficulty());
        ceilings.put("combination", c.combination());
        ceilings.put("execution", c.execution());
        ceilings.put("bonus", c.bonus());
        ceilings.put("total", c.total());
        out.put("pointCeilings", ceilings);
        Map<String, Object> values = new LinkedHashMap<>();
        r.elementValues().forEach((k, v) -> values.put(k.wire(), v));
        out.put("elementClassValues", values);
        Map<String, Object> difficulty = new LinkedHashMap<>();
        difficulty.put("COMPETITION_I", mix(r.difficultyRequirements().get(CompetitionType.COMPETITION_1)));
        difficulty.put("COMPETITION_II_III", mix(r.difficultyRequirements().get(CompetitionType.COMPETITION_2)));
        out.put("difficultyRequirements", difficulty);
        List<Object> tiers = new ArrayList<>();
        for (Rulebook.ToleranceTier t : r.tolerance().tiers()) {
            Map<String, Object> tier = new LinkedHashMap<>();
            tier.put("minAverage", t.minAverage());
            tier.put("tolerance", t.allowed());
            tiers.add(tier);
        }
        out.put("toleranceTiers", tiers);
        out.put("toleranceBelowMinimum", r.tolerance().belowMinimum());
        out.put("timeLimitSeconds", r.time().limitSeconds());
        out.put("timeMinimumSeconds", r.time().minimumSeconds());
        List<Object> deductions = new ArrayList<>();
        for (Rulebook.DeductionTier t : r.time().deductionTiers()) {
            Map<String, Object> tier = new LinkedHashMap<>();
            tier.put("maxOverageSeconds", t.overUpToSeconds());
            tier.put("deduction", t.deduction());
            deductions.add(tier);
        }
        out.put("timeDeductionTiers", deductions);
        out.put("timeDeductionMaximum", r.time().maximumDeduction());
        Map<String, Object> checklists = new LinkedHashMap<>();
        r.combinationChecklists().forEach((apparatus, items) -> {
            List<Object> list = new ArrayList<>();
            for (Rulebook.ChecklistItem i : items) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("id", i.id());
                item.put("rule", i.rule());
                item.put("penalty", i.penalty());
                list.add(item);
            }
            checklists.put(apparatus.wire(), list);
        });
        out.put("combinationChecklists", checklists);
        Map<String, Object> genderRules = new LinkedHashMap<>();
        r.apparatus()
                .blockedForGenders()
                .forEach((apparatus, genders) -> genderRules.put(
                        apparatus.wire(),
                        Map.of(
                                "blockedForGenders",
                                genders.stream().map(g -> g.wire()).toList())));
        out.put("apparatusGenderRules", genderRules);
        return out;
    }

    private static Map<String, Object> mix(Rulebook.@Nullable DifficultyRequirement d) {
        Map<String, Object> m = new LinkedHashMap<>();
        if (d != null) {
            m.put("A", d.a());
            m.put("B", d.b());
            m.put("C", d.c());
        }
        return m;
    }

    /** team-visibility.util.js {@code isSubmittedRegistration}. */
    private static boolean submitted(Map<?, ?> rt) {
        return Boolean.TRUE.equals(rt.get("isSubmitted")) && !Boolean.FALSE.equals(rt.get("isActive"));
    }

    /** {@code getPublicTeams(competitionId)}: the meet's submitted squads, each athlete through the minors' allow-list. */
    public List<Object> teams(@Nullable Object competitionId) {
        if (!JsValues.truthy(competitionId)) {
            return List.of();
        }
        Document competition =
                compat.findById(mongo.getDb(), "Competition", java.util.Objects.requireNonNull(competitionId), null);
        if (competition == null) {
            return List.of();
        }
        List<Document> one = List.of(competition);
        compat.populate(mongo.getDb(), "Competition", one, "registeredTeams.team", "name description isActive");
        compat.populate(
                mongo.getDb(),
                "Competition",
                one,
                "registeredTeams.players.player",
                String.join(" ", TeamService.PLAYER_FIELDS));
        List<Object> out = new ArrayList<>();
        for (Object o : competition.get("registeredTeams") instanceof List<?> l ? l : List.of()) {
            Map<?, ?> rt = (Map<?, ?>) o;
            if (!(rt.get("team") instanceof Map<?, ?> team) || !submitted(rt)) {
                continue;
            }
            Map<String, Object> t = new LinkedHashMap<>();
            t.put("_id", team.get("_id"));
            putDefined(t, "name", team);
            putDefined(t, "description", team);
            putDefined(t, "isActive", team);
            List<Object> players = new ArrayList<>();
            for (Object p : rt.get("players") instanceof List<?> pl ? pl : List.of()) {
                Map<?, ?> entry = (Map<?, ?>) p;
                Map<String, Object> row = new LinkedHashMap<>();
                if (entry.containsKey("player")) {
                    row.put("player", TeamService.projectFields(entry.get("player"), TeamService.PLAYER_FIELDS));
                }
                putDefined(row, "ageGroup", entry);
                putDefined(row, "gender", entry);
                players.add(row);
            }
            t.put("players", players);
            out.add(t);
        }
        return out;
    }

    private static void putDefined(Map<String, Object> out, String key, Map<?, ?> src) {
        if (src.containsKey(key)) {
            out.put(key, src.get(key));
        }
    }

    /**
     * {@code getPublicTeamChampionship(competitionId, { gender, ageGroup })}: the category's published Competition I
     * rows, per team, ranked by the team championship with the meet's team size.
     */
    public List<Object> teamChampionship(Object competitionId, @Nullable Object gender, @Nullable Object ageGroup) {
        List<Map<String, Object>> docs =
                scores.publicScores(competitionId, null, gender, ageGroup, "competition_1", null);
        Document competition = compat.findById(mongo.getDb(), "Competition", competitionId, null);
        Object maxTeamSize = competition == null ? null : competition.get("maxTeamSize");
        Map<String, Map<String, Object>> teams = new LinkedHashMap<>();
        for (Map<String, Object> doc : docs) {
            Object id = JsValues.or(
                    JsValues.get(doc.get("team"), "_id"), JsValues.get(doc.get("teamId"), "_id"), doc.get("teamId"));
            String teamId = JsValues.truthy(id) ? JsValues.string(id) : "";
            if (teamId.isEmpty()) {
                continue;
            }
            Map<String, Object> team = teams.computeIfAbsent(teamId, k -> {
                Map<String, Object> t = new LinkedHashMap<>();
                t.put("teamId", k);
                t.put("teamName", doc.get("teamName"));
                t.put("maxTeamSize", maxTeamSize);
                t.put("performances", new ArrayList<Object>());
                return t;
            });
            @SuppressWarnings("unchecked")
            List<Object> performances = (List<Object>) java.util.Objects.requireNonNull(team.get("performances"));
            for (Object o : doc.get("playerScores") instanceof List<?> l ? l : List.of()) {
                Map<?, ?> ps = (Map<?, ?>) o;
                Map<String, Object> p = new LinkedHashMap<>();
                p.put("playerId", ps.get("playerId"));
                p.put("playerName", ps.get("playerName"));
                p.put("apparatus", ps.get("apparatus"));
                p.put("finalScore", JsValues.truthy(ps.get("finalScore")) ? ps.get("finalScore") : 0.0);
                performances.add(p);
            }
        }
        List<Object> out = new ArrayList<>();
        for (Object o : TeamChampionship.rankTeamChampionship(rulebooks.current(), new ArrayList<>(teams.values()))) {
            @SuppressWarnings("unchecked")
            Map<String, Object> t = new LinkedHashMap<>((Map<String, Object>) o);
            t.remove("performances");
            out.add(t);
        }
        return out;
    }

    /**
     * {@code getPublicOverallTeamChampionship(competitionId, { gender })}: one gender across every age group the meet
     * runs for it x every Competition I apparatus; complete teams first. {@code provisional} while a submitted entry
     * still has no published row on one of its apparatus.
     */
    public Map<String, Object> overallTeamChampionship(Object competitionId, @Nullable Object gender) {
        Rulebook r = rulebooks.current();
        // competitionRepository.findById: the live meet only
        Document found = compat.findOne(
                mongo.getDb(), "Competition", compat.notDeleted("Competition", Map.of("_id", competitionId)), null);
        Map<String, Object> competition = found == null ? Map.of() : found;
        List<Object> groups = new ArrayList<>();
        for (Object g : competition.get("ageGroups") instanceof List<?> l ? l : List.<Object>of()) {
            if (Js.strictEquals(JsValues.get(g, "gender"), gender)) {
                groups.add(JsValues.get(g, "ageGroup"));
            }
        }
        List<Object> ageGroups = Eligibility.sortAgeGroups(r, groups, Eligibility.customAgeGroupsOf(competition));
        List<String> apparatus =
                SquadApparatus.offered(r, competition, CompetitionType.COMPETITION_1.wire(), JsValues.string(gender));

        List<Map<String, Object>> docs =
                scores.publicScores(competitionId, null, gender, null, CompetitionType.COMPETITION_1.wire(), null);
        Map<String, Map<String, Object>> teams = new LinkedHashMap<>();
        Set<String> published = new HashSet<>();
        for (Map<String, Object> doc : docs) {
            Object id = JsValues.or(
                    JsValues.get(doc.get("team"), "_id"), JsValues.get(doc.get("teamId"), "_id"), doc.get("teamId"));
            String teamId = JsValues.truthy(id) ? JsValues.string(id) : "";
            if (teamId.isEmpty()) {
                continue;
            }
            Map<String, Object> team = teams.computeIfAbsent(teamId, k -> {
                Map<String, Object> t = new LinkedHashMap<>();
                t.put("teamId", k);
                t.put("teamName", doc.get("teamName"));
                t.put("maxTeamSize", competition.get("maxTeamSize"));
                t.put("performances", new ArrayList<Object>());
                return t;
            });
            @SuppressWarnings("unchecked")
            List<Object> performances = (List<Object>) Objects.requireNonNull(team.get("performances"));
            for (Object o : doc.get("playerScores") instanceof List<?> l ? l : List.of()) {
                Map<?, ?> ps = (Map<?, ?>) o;
                published.add(JsValues.string(ps.get("playerId")) + "|" + Ranking.apparatusKey(ps.get("apparatus")));
                Map<String, Object> p = new LinkedHashMap<>();
                p.put("playerId", ps.get("playerId"));
                p.put("playerName", ps.get("playerName"));
                p.put("ageGroup", doc.get("ageGroup"));
                p.put("apparatus", ps.get("apparatus"));
                p.put("finalScore", JsValues.truthy(ps.get("finalScore")) ? ps.get("finalScore") : 0.0);
                p.put("isAbsent", Boolean.TRUE.equals(ps.get("isAbsent")));
                performances.add(p);
            }
        }

        List<String> offeredKeys = apparatus.stream().map(Ranking::apparatusKey).toList();
        boolean provisional = false;
        for (Object o : competition.get("registeredTeams") instanceof List<?> l ? l : List.of()) {
            Map<?, ?> reg = (Map<?, ?>) o;
            if (!submitted(reg)) {
                continue;
            }
            for (Object e : reg.get("players") instanceof List<?> pl ? pl : List.of()) {
                Map<?, ?> entry = (Map<?, ?>) e;
                if (!Js.strictEquals(entry.get("gender"), gender)) {
                    continue;
                }
                List<String> own =
                        Eligibility.apparatusList(entry.get("apparatus"), CompetitionType.COMPETITION_1.wire()).stream()
                                .map(Ranking::apparatusKey)
                                .filter(offeredKeys::contains)
                                .toList();
                Object player = entry.get("player");
                Object pid = JsValues.get(player, "_id");
                Object ref = JsValues.truthy(pid) ? pid : player;
                String playerId = JsValues.truthy(ref) ? JsValues.string(ref) : "";
                for (String k : own.isEmpty() ? offeredKeys : own) {
                    if (!published.contains(playerId + "|" + k)) {
                        provisional = true;
                    }
                }
            }
        }
        Map<String, Object> slots = new LinkedHashMap<>();
        slots.put("ageGroups", ageGroups);
        slots.put("apparatus", apparatus);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("provisional", provisional);
        out.put("ageGroups", ageGroups);
        out.put("apparatus", apparatus);
        out.put("teams", TeamChampionship.rankOverallTeamChampionship(r, new ArrayList<>(teams.values()), slots));
        return out;
    }
}
