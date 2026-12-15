package com.mallakhamb.engines.scoring;

import static com.mallakhamb.engines.testing.EngineVectors.check;

import com.mallakhamb.engines.rulebook.Rulebook;
import com.mallakhamb.engines.rulebook.RulebookRegistry;
import org.junit.jupiter.api.Test;

/** The scoring engine against every committed vector of {@code golden/cop-2022-11/scoring}, through cop-2022-11. */
class ScoringGoldenTest {

    private static final Rulebook COP = RulebookRegistry.load().current();

    @Test
    void getTolerance() {
        check("scoring", "getTolerance", c -> Scoring.getTolerance(COP, c.arg(0)));
    }

    @Test
    void getTimeDeduction() {
        check("scoring", "getTimeDeduction", c -> Scoring.getTimeDeduction(COP, c.arg(0)));
    }

    @Test
    void calculateIndividualScore() {
        check("scoring", "calculateIndividualScore", c -> Scoring.calculateIndividualScore(COP, c.arg(0), c.arg(1)));
    }

    @Test
    void calculateFinalScore() {
        check("scoring", "calculateFinalScore", c -> Scoring.calculateFinalScore(c.arg(0)));
    }

    @Test
    void calculateTimeDeduction() {
        check("scoring", "calculateTimeDeduction", c -> Scoring.calculateTimeDeduction(COP, c.arg(0), c.arg(1)));
    }

    @Test
    void calculateCompletePlayerScore() {
        check(
                "scoring",
                "calculateCompletePlayerScore",
                c -> Scoring.calculateCompletePlayerScore(COP, c.arg(0), c.arg(1)));
    }
}
