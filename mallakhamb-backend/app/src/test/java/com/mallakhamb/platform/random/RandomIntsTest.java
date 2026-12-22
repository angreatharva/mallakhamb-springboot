package com.mallakhamb.platform.random;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** The seeded sequence is the one tools/node/twinrun/random-preload.js draws (values taken from Node, seed 20261219). */
class RandomIntsTest {

    @AfterEach
    void unseed() {
        RandomInts.seed(null);
    }

    @Test
    void drawsNodesSequence() {
        RandomInts.seed(20261219);
        int[] got = new int[9];
        for (int i = 0; i < 6; i++) {
            got[i] = RandomInts.randomInt(0, 10);
        }
        got[6] = RandomInts.randomInt(100000, 1000000);
        got[7] = RandomInts.randomInt(5);
        got[8] = RandomInts.randomInt(0, Integer.MAX_VALUE);
        assertThat(got).containsExactly(7, 1, 4, 8, 9, 5, 309746, 2, 1075334668);
    }

    @Test
    void unseededStaysInRange() {
        for (int i = 0; i < 1000; i++) {
            assertThat(RandomInts.randomInt(3, 7)).isBetween(3, 6);
        }
    }
}
