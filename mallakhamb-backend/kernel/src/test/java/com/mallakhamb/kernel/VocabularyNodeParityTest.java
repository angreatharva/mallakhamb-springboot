package com.mallakhamb.kernel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.mallakhamb.kernel.vocabulary.CompetitionType;
import com.mallakhamb.kernel.vocabulary.JudgeRole;
import com.mallakhamb.kernel.vocabulary.JudgeSeat;
import com.mallakhamb.kernel.wire.UnknownWireValueException;
import com.mallakhamb.kernel.wire.WireEnum;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Every generated vocabulary enum against Node's values (node-vocabulary.tsv). The enums are generated from the same
 * table, so this fails only if a generated file was edited by hand or the generator and the table disagree.
 */
class VocabularyNodeParityTest {

    private static final String PACKAGE = "com.mallakhamb.kernel.vocabulary.";

    static Stream<List<String>> enums() {
        return NodeVocabulary.rows("enum").stream();
    }

    static Stream<List<String>> subsets() {
        return NodeVocabulary.rows("subset").stream();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("enums")
    void wireValuesAreNodesInNodesOrder(List<String> row) throws Exception {
        Class<?> type = Class.forName(PACKAGE + row.getFirst());
        List<String> wires = Arrays.stream(type.getEnumConstants())
                .map(c -> ((WireEnum) c).wire())
                .toList();
        assertThat(wires).containsExactlyElementsOf(row.subList(1, row.size()));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("enums")
    void fromWireRoundTripsAndRejectsAnythingElse(List<String> row) throws Exception {
        Class<?> type = Class.forName(PACKAGE + row.getFirst());
        Method fromWire = type.getMethod("fromWire", String.class);
        for (String wire : row.subList(1, row.size())) {
            assertThat(((WireEnum) fromWire.invoke(null, wire)).wire()).isEqualTo(wire);
        }
        for (String bad :
                new String[] {null, "", " " + row.get(1), row.get(1).toUpperCase(java.util.Locale.ROOT) + "x"}) {
            assertThatThrownBy(() -> {
                        try {
                            fromWire.invoke(null, bad);
                        } catch (java.lang.reflect.InvocationTargetException e) {
                            throw e.getCause();
                        }
                    })
                    .isInstanceOf(UnknownWireValueException.class);
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("subsets")
    void namedSubsetsHoldExactlyTheFieldsValues(List<String> row) throws Exception {
        String[] name = row.getFirst().split("\\.", -1);
        Set<?> subset =
                (Set<?>) Class.forName(PACKAGE + name[0]).getField(name[1]).get(null);
        Set<String> wires = subset.stream().map(c -> ((WireEnum) c).wire()).collect(Collectors.toSet());
        assertThat(wires).containsExactlyInAnyOrderElementsOf(row.subList(1, row.size()));
    }

    @Test
    void competitionTypeDisplayFormsAreNodes() {
        for (List<String> row : NodeVocabulary.rows("display")) {
            CompetitionType type = CompetitionType.fromWire(row.get(1));
            assertThat(type.display()).isEqualTo(row.get(2));
            assertThat(CompetitionType.fromAny(row.get(2))).isSameAs(type);
            assertThat(CompetitionType.fromAny(row.get(1))).isSameAs(type);
        }
        assertThat(CompetitionType.FINALS).doesNotContain(CompetitionType.COMPETITION_1);
    }

    @Test
    void judgeSeatsCarryNodesSeatNumbersFieldsAndRoles() {
        for (List<String> row : NodeVocabulary.rows("seat")) {
            JudgeSeat seat = JudgeSeat.fromWire(row.get(0));
            assertThat(seat.seatNo()).isEqualTo(Integer.parseInt(row.get(1)));
            assertThat(seat.scoreField().orElse("-")).isEqualTo(row.get(2));
            assertThat(seat.slipRole().map(JudgeRole::wire).orElse("-")).isEqualTo(row.get(3));
            assertThat(seat.isEvaluator()).isEqualTo(row.get(4).equals("evaluator"));
            assertThat(JudgeSeat.SHAREABLE.contains(seat)).isEqualTo(row.get(5).equals("shareable"));
        }
        assertThat(JudgeSeat.SCORER.maySeatTogether(JudgeSeat.TIME_KEEPER)).isTrue();
        assertThat(JudgeSeat.SCORER.maySeatTogether(JudgeSeat.SCORER)).isFalse();
        assertThat(JudgeSeat.JUDGE_1.maySeatTogether(JudgeSeat.SCORER)).isFalse();
    }
}
