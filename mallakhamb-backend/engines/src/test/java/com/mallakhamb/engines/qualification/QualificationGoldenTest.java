package com.mallakhamb.engines.qualification;

import static com.mallakhamb.engines.testing.EngineVectors.check;

import com.mallakhamb.engines.rulebook.Rulebook;
import com.mallakhamb.engines.rulebook.RulebookRegistry;
import org.junit.jupiter.api.Test;

/** Qualification for the finals against every committed vector of {@code golden/cop-2022-11/qualification}. */
class QualificationGoldenTest {

    private static final Rulebook COP = RulebookRegistry.load().current();

    @Test
    void apparatusFinal() {
        check("qualification", "apparatusFinal", c -> Qualification.apparatusFinal(c.arg(0), c.arg(1)));
    }

    @Test
    void allRoundAgeGroup() {
        check("qualification", "allRoundAgeGroup", c -> Qualification.allRoundAgeGroup(COP, c.arg(0), c.arg(1)));
    }
}
