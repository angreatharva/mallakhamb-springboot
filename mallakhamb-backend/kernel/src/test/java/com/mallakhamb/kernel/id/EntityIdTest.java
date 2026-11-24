package com.mallakhamb.kernel.id;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.mallakhamb.kernel.NodeVocabulary;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class EntityIdTest {

    @Test
    void oneTypedIdPerNodeModel() {
        List<String> expected =
                NodeVocabulary.rows("id").stream().map(List::getFirst).sorted().toList();
        List<String> permitted = Arrays.stream(EntityId.class.getPermittedSubclasses())
                .map(Class::getSimpleName)
                .sorted()
                .toList();
        assertThat(permitted).containsExactlyElementsOf(expected);
    }

    @Test
    void normalisesToLowerCaseLikeObjectId() {
        assertThat(TeamId.of("665F1C2E9B1E8A0012345678").value()).isEqualTo("665f1c2e9b1e8a0012345678");
        assertThat(TeamId.of("665f1c2e9b1e8a0012345678")).isEqualTo(TeamId.of("665F1C2E9B1E8A0012345678"));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(
            strings = {
                "665f1c2e9b1e8a001234567",
                "665f1c2e9b1e8a00123456789",
                "665f1c2e9b1e8a001234567g",
                " 665f1c2e9b1e8a0012345678"
            })
    void refusesAnythingButTwentyFourHex(String value) {
        assertThatThrownBy(() -> PlayerId.of(value))
                .isInstanceOf(InvalidEntityIdException.class)
                .hasMessageStartingWith("Invalid PlayerId");
    }

    @Test
    void differentKindsAreDifferentTypes() {
        String hex = "665f1c2e9b1e8a0012345678";
        assertThat((Object) TeamId.of(hex)).isNotEqualTo(PlayerId.of(hex));
    }
}
