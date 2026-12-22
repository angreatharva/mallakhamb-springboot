package com.mallakhamb.engines.team;

import static com.mallakhamb.engines.testing.EngineVectors.check;

import com.mallakhamb.engines.rulebook.Rulebook;
import com.mallakhamb.engines.rulebook.RulebookRegistry;
import org.junit.jupiter.api.Test;

/** The team championship against every committed vector of {@code golden/cop-2022-11/team}, through cop-2022-11. */
class TeamChampionshipGoldenTest {

    private static final Rulebook COP = RulebookRegistry.load().current();

    @Test
    void countedScoresFor() {
        check("team", "countedScoresFor", c -> TeamChampionship.countedScoresFor(COP, c.arg(0)));
    }

    @Test
    void hasRoomInSquad() {
        check(
                "team",
                "hasRoomInSquad",
                c -> TeamChampionship.hasRoomInSquad(COP, c.arg(0), c.arg(1), c.arg(2), c.arg(3), c.arg(4)));
    }

    @Test
    void scoreTeam() {
        check("team", "scoreTeam", c -> TeamChampionship.scoreTeam(COP, c.arg(0)));
    }

    @Test
    void rankTeamChampionship() {
        check("team", "rankTeamChampionship", c -> TeamChampionship.rankTeamChampionship(COP, c.arg(0)));
    }

    @Test
    void rankOverallTeamChampionship() {
        check(
                "team",
                "rankOverallTeamChampionship",
                c -> TeamChampionship.rankOverallTeamChampionship(COP, c.arg(0), c.arg(1)));
    }
}
