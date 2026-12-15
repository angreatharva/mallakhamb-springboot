package com.mallakhamb.engines.ranking;

import static com.mallakhamb.engines.testing.EngineVectors.check;

import com.mallakhamb.engines.rulebook.Rulebook;
import com.mallakhamb.engines.rulebook.RulebookRegistry;
import org.junit.jupiter.api.Test;

/** The ranking and tie-break engine against every committed vector of {@code golden/cop-2022-11/ranking}. */
class RankingGoldenTest {

    private static final Rulebook COP = RulebookRegistry.load().current();

    @Test
    void timeInSeconds() {
        check("ranking", "timeInSeconds", c -> Ranking.timeInSeconds(c.arg(0)));
    }

    @Test
    void panelSizeOf() {
        check("ranking", "panelSizeOf", c -> Ranking.panelSizeOf(c.arg(0)));
    }

    @Test
    void determineTieBreakerWinner() {
        check(
                "ranking",
                "determineTieBreakerWinner",
                c -> Ranking.determineTieBreakerWinner(COP, c.arg(0), c.arg(1), c.arg(2)));
    }

    @Test
    void areTied() {
        check("ranking", "areTied", c -> Ranking.areTied(COP, c.arg(0), c.arg(1), c.arg(2)));
    }

    @Test
    void applyTieBreaker() {
        check("ranking", "applyTieBreaker", c -> Ranking.applyTieBreaker(COP, c.arg(0), c.arg(1), c.arg(2)));
    }

    @Test
    void calculateIndividualRankings() {
        check(
                "ranking",
                "calculateIndividualRankings",
                c -> Ranking.calculateIndividualRankings(COP, c.arg(0), c.arg(1), c.arg(2)));
    }

    @Test
    void calculateIndividualRankingsByApparatus() {
        check(
                "ranking",
                "calculateIndividualRankingsByApparatus",
                c -> Ranking.calculateIndividualRankingsByApparatus(COP, c.arg(0), c.arg(1), c.arg(2)));
    }

    @Test
    void calculateTeamRankings() {
        check("ranking", "calculateTeamRankings", c -> Ranking.calculateTeamRankings(c.arg(0)));
    }
}
