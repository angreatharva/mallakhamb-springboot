package com.mallakhamb.engines.eligibility;

import static com.mallakhamb.engines.testing.EngineVectors.check;

import com.mallakhamb.engines.rulebook.Rulebook;
import com.mallakhamb.engines.rulebook.RulebookRegistry;
import org.junit.jupiter.api.Test;

/**
 * The eligibility engine against every committed vector of {@code golden/cop-2022-11/eligibility}, computed through the
 * cop-2022-11 rulebook. The vectors' clock is 2026-11-24 (MANIFEST.json), so the current UTC year is 2026.
 */
class EligibilityGoldenTest {

    private static final Rulebook COP = RulebookRegistry.load().current();
    private static final double VECTOR_YEAR = 2026;

    @Test
    void ageCutoffYear() {
        check("eligibility", "ageCutoffYear", c -> Eligibility.ageCutoffYear(c.arg(0)));
    }

    @Test
    void ageOnCutoff() {
        check("eligibility", "ageOnCutoff", c -> Eligibility.ageOnCutoff(c.arg(0), c.arg(1)));
    }

    @Test
    void lowestAgeGroup() {
        check("eligibility", "lowestAgeGroup", c -> Eligibility.lowestAgeGroup(COP, c.arg(0), c.arg(1)));
    }

    @Test
    void ageGroupRange() {
        check("eligibility", "ageGroupRange", c -> Eligibility.ageGroupRange(COP, c.arg(0), c.arg(1)));
    }

    @Test
    void sortAgeGroups() {
        check("eligibility", "sortAgeGroups", c -> Eligibility.sortAgeGroups(COP, c.arg(0), c.arg(1)));
    }

    @Test
    void ageGroupLabel() {
        check("eligibility", "ageGroupLabel", c -> Eligibility.ageGroupLabel(c.arg(0), c.arg(1)));
    }

    @Test
    void customAgeGroupKey() {
        check("eligibility", "customAgeGroupKey", c -> Eligibility.customAgeGroupKey(c.arg(0), c.arg(1)));
    }

    @Test
    void eligibleAgeGroups() {
        check(
                "eligibility",
                "eligibleAgeGroups",
                c -> Eligibility.eligibleAgeGroups(COP, c.arg(0), c.arg(1), c.arg(2), c.arg(3)));
    }

    @Test
    void normalizeCustomAgeGroups() {
        check("eligibility", "normalizeCustomAgeGroups", c -> Eligibility.normalizeCustomAgeGroups(c.arg(0)));
    }

    @Test
    void checkAgeGroup() {
        check("eligibility", "checkAgeGroup", c -> Eligibility.checkAgeGroup(COP, c.arg(0), VECTOR_YEAR));
    }

    @Test
    void categoryAgeGroups() {
        check("eligibility", "categoryAgeGroups", c -> Eligibility.categoryAgeGroups(c.arg(0), c.arg(1)));
    }

    @Test
    void entryInCompetition() {
        check("eligibility", "entryInCompetition", c -> Eligibility.entryInCompetition(c.arg(0), c.arg(1), c.arg(2)));
    }
}
