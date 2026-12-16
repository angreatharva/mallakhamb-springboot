package com.mallakhamb.modules.runningorder.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** {@code secureShuffle}: a draw the replay cannot compare byte for byte (more than one outcome) is checked here. */
class RunningOrdersShuffleTest {

    @Test
    void aDrawIsAPermutationAndLeavesItsInputAlone() {
        List<Object> teams = List.of("a", "b", "c", "d");
        Set<List<Object>> seen = new HashSet<>();
        for (int i = 0; i < 500; i++) {
            List<Object> drawn = RunningOrders.shuffle(teams);
            assertThat(drawn).containsExactlyInAnyOrderElementsOf(teams);
            seen.add(drawn);
        }
        assertThat(teams).containsExactly("a", "b", "c", "d");
        assertThat(seen).hasSizeGreaterThan(12); // 24 orders exist; a fixed or biased source shows far fewer
    }
}
