package com.mallakhamb.kernel.vocabulary;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.mallakhamb.kernel.NodeVocabulary;
import com.mallakhamb.kernel.wire.UnknownWireValueException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** AgeGroup is hand-written; this pins it to Node's brackets and patterns (decision E1). */
class AgeGroupNodeParityTest {

    @Test
    void bracketsAndAllAgesAreNodes() {
        assertThat(AgeGroup.COP_BRACKETS.stream().map(AgeGroup::wire).toList())
                .containsExactlyElementsOf(NodeVocabulary.row("agegroup.brackets"));
        assertThat(AgeGroup.ALL_AGES.wire())
                .isEqualTo(NodeVocabulary.row("agegroup.allAges").getFirst());
    }

    @Test
    void patternsAreNodesSourceText() {
        assertThat(AgeGroup.entryPatternSource())
                .isEqualTo(NodeVocabulary.row("agegroup.entryPattern").getFirst());
        assertThat(AgeGroup.categoryPatternSource())
                .isEqualTo(NodeVocabulary.row("agegroup.categoryPattern").getFirst());
        assertThat("^" + AgeGroup.CUSTOM_KEY_SOURCE + "$")
                .isEqualTo(NodeVocabulary.row("agegroup.customPattern").getFirst());
    }

    @ParameterizedTest
    @ValueSource(
            strings = {"Under10", "Above18", "CustomOpen", "Custom10", "CustomAbcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMN"
            })
    void entryAcceptsBracketsAndCustomKeys(String value) {
        assertThat(AgeGroup.entry(value).wire()).isEqualTo(value);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "AllAges",
                "",
                "under10",
                "Under 10",
                "Custom",
                "Custom-Open",
                "CustomAbcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNO",
                "Under10\n",
                " Under10"
            })
    void entryRefusesWhatNodesPatternRefuses(String value) {
        assertThatThrownBy(() -> AgeGroup.entry(value)).isInstanceOf(UnknownWireValueException.class);
    }

    @Test
    void categoryAlsoAcceptsAllAges() {
        assertThat(AgeGroup.category("AllAges").isAllAges()).isTrue();
        assertThat(AgeGroup.category("CustomOpen").isCustom()).isTrue();
        assertThatThrownBy(() -> AgeGroup.category("AllAges\n")).isInstanceOf(UnknownWireValueException.class);
        assertThatThrownBy(() -> AgeGroup.category(null)).isInstanceOf(UnknownWireValueException.class);
    }

    @Test
    void customAndBracketChecks() {
        assertThat(AgeGroup.UNDER_14.isCopBracket()).isTrue();
        assertThat(AgeGroup.UNDER_14.isCustom()).isFalse();
        assertThat(AgeGroup.entry("CustomOpen").isCopBracket()).isFalse();
        assertThat(AgeGroup.entry("Under14")).isEqualTo(AgeGroup.UNDER_14);
    }
}
