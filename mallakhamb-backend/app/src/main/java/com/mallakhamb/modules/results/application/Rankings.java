package com.mallakhamb.modules.results.application;

import com.mallakhamb.engines.js.Js;
import com.mallakhamb.engines.ranking.Ranking;
import com.mallakhamb.engines.rulebook.RulebookRegistry;
import com.mallakhamb.engines.team.TeamChampionship;
import com.mallakhamb.modules.scoring.application.ScoreReads;
import com.mallakhamb.platform.mongo.MongooseCompat;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.bson.Document;
import org.jspecify.annotations.Nullable;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Service;

/** scoring.service.js {@code getTeamRankings} and {@code getIndividualRankings}. */
@Service
public class Rankings {

    private final MongoTemplate mongo;
    private final MongooseCompat compat;
    private final ScoreReads scores;
    private final RulebookRegistry rulebooks;

    public Rankings(MongoTemplate mongo, MongooseCompat compat, ScoreReads scores, RulebookRegistry rulebooks) {
        this.mongo = mongo;
        this.compat = compat;
        this.scores = scores;
        this.rulebooks = rulebooks;
    }

    /**
     * {@code getTeamRankings(competitionId, ageGroup, gender, competitionType)}: the category's team scores ranked by
     * the team championship (each apparatus counts the meet's best 3 of 4 or 5 of 6), {@code finalScore} the total.
     */
    public List<Object> team(
            @Nullable Object competitionId,
            @Nullable Object ageGroup,
            @Nullable Object gender,
            @Nullable Object competitionType) {
        List<Map<String, Object>> teams =
                scores.teamScores(competitionId, ageGroup, gender, competitionType, null, null);
        Document competition =
                competitionId == null ? null : compat.findById(mongo.getDb(), "Competition", competitionId, null);
        Object maxTeamSize = competition == null ? null : competition.get("maxTeamSize");
        List<Object> input = new ArrayList<>();
        for (Map<String, Object> t : teams) {
            Map<String, Object> copy = new LinkedHashMap<>(t);
            copy.put("maxTeamSize", maxTeamSize);
            copy.put("performances", t.get("scores"));
            input.add(copy);
        }
        List<Object> out = new ArrayList<>();
        for (Object o : TeamChampionship.rankTeamChampionship(rulebooks.current(), input)) {
            @SuppressWarnings("unchecked")
            Map<String, Object> t = new LinkedHashMap<>((Map<String, Object>) o);
            t.remove("performances");
            t.put("finalScore", t.get("totalScore"));
            out.add(t);
        }
        return out;
    }

    /**
     * {@code getIndividualRankings(competitionId, ageGroup)}: every performance of the age group (one row each, the
     * athlete's name, gender and age group on it), ranked within its apparatus as Competition II.
     */
    public List<Object> individual(@Nullable Object competitionId, @Nullable Object ageGroup) {
        List<Object> performances = new ArrayList<>();
        for (Map<String, Object> player : scores.individualScores(competitionId, ageGroup, null, null, null)) {
            for (Object s : player.get("scores") instanceof List<?> l ? l : List.of()) {
                Map<String, Object> row = new LinkedHashMap<>();
                ((Map<?, ?>) s).forEach((k, v) -> row.put(String.valueOf(k), v));
                for (String key : List.of("playerId", "playerName", "playerGender", "playerAgeGroup")) {
                    if (player.containsKey(key)) {
                        row.put(key, player.get(key));
                    } else {
                        row.remove(key); // {...score, key: undefined}
                    }
                }
                Object finalScore = row.get("finalScore");
                row.put("finalScore", Js.truthy(finalScore) ? finalScore : 0.0);
                performances.add(row);
            }
        }
        return Ranking.calculateIndividualRankingsByApparatus(
                rulebooks.current(), performances, "Competition II", Js.UNDEFINED);
    }
}
