package com.mallakhamb.engines.rulebook;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.mallakhamb.kernel.vocabulary.AgeGroup;
import com.mallakhamb.kernel.vocabulary.Apparatus;
import com.mallakhamb.kernel.vocabulary.CompetitionType;
import com.mallakhamb.kernel.vocabulary.ElementClass;
import com.mallakhamb.kernel.vocabulary.Gender;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * The rulebook runtime (09 §2, §4): the generated edition loads, reads the values Node holds, and a file that does not
 * fit the schema, or contradicts itself, is refused. The schema test, the semantic test and the immutability test in
 * one place.
 */
class RulebookTest {

    /**
     * {@code rulebooks/cop-2022-11.json}'s SHA-256 (line endings as \n). Editions are immutable once published (09
     * §4). cop-2022-11 was published by the Stage 3 sign-off (O6, 2026-12-16): its hash never changes again, and a
     * correction is a new edition id.
     */
    static final Map<String, String> PUBLISHED =
            Map.of("cop-2022-11", "a5e576cecb504d329abca75e43050d61e487dfec2957fd18d507ca7be70cc19f");

    private static String file(String id) {
        return RulebookRegistry.resource("rulebooks/" + id + ".json").replace("\r\n", "\n");
    }

    @Test
    void theEditionLoadsWithNodesValues() {
        Rulebook r = RulebookRegistry.load().current();
        assertThat(r.edition().id()).isEqualTo("cop-2022-11");
        assertThat(r.edition().label()).isEqualTo("COP Nov 2022");
        assertThat(r.ageGroups().byGender().get(Gender.MALE))
                .containsExactly(
                        AgeGroup.UNDER_10, AgeGroup.UNDER_12, AgeGroup.UNDER_14, AgeGroup.UNDER_18, AgeGroup.ABOVE_18);
        assertThat(r.ageGroups().ranges().get(AgeGroup.ABOVE_16)).isEqualTo(new Rulebook.AgeRange(17, null));
        assertThat(r.ageGroups().ranges().get(AgeGroup.UNDER_12)).isEqualTo(new Rulebook.AgeRange(0, 12));
        assertThat(r.elementValues()).containsEntry(ElementClass.C, 0.6);
        assertThat(r.difficultyRequirements().get(CompetitionType.COMPETITION_1))
                .isEqualTo(new Rulebook.DifficultyRequirement(4, 6, 1));
        assertThat(r.apparatus().blockedForGenders().get(Apparatus.HANGING_MALLAKHAMB))
                .containsExactly(Gender.FEMALE);
        assertThat(r.combinationChecklists().get(Apparatus.ROPE_MALLAKHAMB)).hasSize(7);
        assertThat(r.tolerance().tiers().get(0)).isEqualTo(new Rulebook.ToleranceTier(9.0, 0.1));
        assertThat(RulebookValidator.problems(r)).isEmpty();
    }

    @Test
    void competitionsFindTheirEditionByTheLabelTheyStore() {
        RulebookRegistry registry = RulebookRegistry.load();
        assertThat(registry.forEditionRef("COP Nov 2022")).contains(registry.current());
        assertThat(registry.forEditionRef("cop-2022-11")).contains(registry.current());
        assertThat(registry.forEditionRef("COP 2027")).isEmpty();
    }

    @Test
    void publishedEditionsDoNotChange() throws Exception {
        assertThat(RulebookRegistry.EDITIONS).containsExactlyElementsOf(PUBLISHED.keySet());
        for (String id : RulebookRegistry.EDITIONS) {
            String sha = HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(file(id).getBytes(StandardCharsets.UTF_8)));
            assertThat(sha)
                    .as(id + " changed: a published edition is immutable; a correction is a new edition id")
                    .isEqualTo(PUBLISHED.get(id));
        }
    }

    @Test
    void aFileThatDoesNotFitTheSchemaIsRefusedWithItsPath() {
        String good = file("cop-2022-11");
        Map<String, String> broken = Map.of(
                "$.time: unknown field \"overtime\"",
                        good.replace("\"minimumSeconds\": 60,", "\"minimumSeconds\": 60, \"overtime\": 1,"),
                "$.execution: missing field \"minimum\"",
                        good.replace("\"execution\": {\n    \"minimum\": 0.1\n  }", "\"execution\": {}"),
                "$.ageGroups.order[0]: \"Under9\" is not a COP age bracket",
                        good.replaceFirst("\"Under10\"", "\"Under9\""),
                "$.elementValues.D: \"D\" is not a known value",
                        good.replace("\"C\": 0.6\n", "\"C\": 0.6, \"D\": 0.8\n"),
                "$.time.limitSeconds: expected a number",
                        good.replace("\"limitSeconds\": 90", "\"limitSeconds\": \"90\""),
                "duplicate key \"bonus\"", good.replace("\"bonus\": 0.2,", "\"bonus\": 0.2, \"bonus\": 0.3,"),
                "$.edition.id: \"cop-2022\" is not an edition id",
                        good.replace("\"id\": \"cop-2022-11\"", "\"id\": \"cop-2022\""));
        broken.forEach((message, json) -> {
            assertThat(json).isNotEqualTo(good);
            assertThatThrownBy(() -> RulebookReader.read(json))
                    .as(message)
                    .isInstanceOf(RulebookException.class)
                    .hasMessageContaining(message);
        });
    }

    @Test
    void aRulebookThatContradictsItselfIsRefused() {
        String good = file("cop-2022-11");
        Map<String, String> broken = Map.of(
                "pointCeilings: the parts do not add up", good.replace("\"bonus\": 0.2,", "\"bonus\": 0.3,"),
                "difficultyRequirements.competition_1: the mix is worth", good.replace("\"A\": 4,", "\"A\": 5,"),
                "tolerance.tiers[1]: not below", good.replace("\"minAverage\": 8,", "\"minAverage\": 9.5,"),
                "time: the minimum is not below the limit",
                        good.replace("\"minimumSeconds\": 60,", "\"minimumSeconds\": 95,"),
                "time.deductionTiers[2]: more than the maximum",
                        good.replace("\"deduction\": 0.4", "\"deduction\": 0.6"),
                "ageGroups.ranges.Above18: min 19, max 3",
                        good.replace("\"min\": 19,\n        \"max\": null", "\"min\": 19,\n        \"max\": 3"));
        broken.forEach((message, json) -> {
            assertThat(json).as(message).isNotEqualTo(good);
            List<String> problems = RulebookValidator.problems(RulebookReader.read(json));
            assertThat(String.join("; ", problems)).as(message).contains(message);
            assertThatThrownBy(() -> RulebookValidator.check(RulebookReader.read(json)))
                    .isInstanceOf(RulebookException.class);
        });
    }
}
