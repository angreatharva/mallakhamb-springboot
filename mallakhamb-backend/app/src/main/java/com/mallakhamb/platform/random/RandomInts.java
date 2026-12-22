package com.mallakhamb.platform.random;

import java.security.SecureRandom;
import org.jspecify.annotations.Nullable;

/**
 * Node's {@code crypto.randomInt(min, max)}: a uniform integer in [min, max). Every caller of it in Node (lot draws,
 * OTP and reset codes, generated passwords) comes through here, so in the twin-run they share one sequence, as the
 * Node side's tools/node/twinrun/random-preload.js makes them: mulberry32 seeded by {@code TWINRUN_SEED}, value =
 * min + floor(next / 2^32 * (max - min)). Outside the twin-run it is SecureRandom. Random bytes (tokens, nonces, IVs)
 * never come from here.
 */
public final class RandomInts {

    private static final SecureRandom SECURE = new SecureRandom();
    private static volatile @Nullable Mulberry32 seeded;

    private RandomInts() {}

    public static int randomInt(int min, int max) {
        if (max <= min) {
            throw new IllegalArgumentException("bad range [" + min + ", " + max + ")");
        }
        Mulberry32 m = seeded;
        if (m == null) {
            return min + SECURE.nextInt(max - min);
        }
        return min + (int) Math.floor(m.next() / 4294967296.0 * (max - min));
    }

    /** {@code crypto.randomInt(max)}. */
    public static int randomInt(int max) {
        return randomInt(0, max);
    }

    /** Twin-run only (ClockConfig checks the database): null puts SecureRandom back. */
    public static void seed(@Nullable Integer seed) {
        seeded = seed == null ? null : new Mulberry32(seed);
    }

    static final class Mulberry32 {
        private int state;

        Mulberry32(int seed) {
            this.state = seed;
        }

        /** The next 32-bit unsigned integer, as a long. */
        synchronized long next() {
            state += 0x6d2b79f5;
            int t = state;
            t = (t ^ (t >>> 15)) * (t | 1);
            t ^= t + (t ^ (t >>> 7)) * (t | 61);
            return Integer.toUnsignedLong(t ^ (t >>> 14));
        }
    }
}
