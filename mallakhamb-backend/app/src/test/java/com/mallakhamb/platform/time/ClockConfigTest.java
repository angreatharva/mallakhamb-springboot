package com.mallakhamb.platform.time;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

/** The twin-run clock: only on a local twin_test_* database; starts at the given instant. */
class ClockConfigTest {

    private static final Clock SYSTEM = Clock.fixed(Instant.parse("2026-11-29T10:00:00Z"), ZoneOffset.UTC);

    @Test
    void withoutTheSettingItIsTheSystemClock() {
        assertThat(ClockConfig.clockFor(null, null, "mongodb+srv://real/db", SYSTEM))
                .isSameAs(SYSTEM);
    }

    @Test
    void theTwinRunClockStartsAtItsInstant() {
        Clock c = ClockConfig.clockFor(
                "2026-09-19T09:00:00.000Z", null, "mongodb://127.0.0.1:27118/twin_test_season_replay_e2e", SYSTEM);
        assertThat(c.instant()).isEqualTo(Instant.parse("2026-09-19T09:00:00Z"));
        Clock frozen =
                ClockConfig.clockFor("2026-09-19T09:00:00.000Z", "true", "mongodb://127.0.0.1/twin_test_x", SYSTEM);
        assertThat(frozen.instant()).isEqualTo(Instant.parse("2026-09-19T09:00:00Z"));
    }

    @Test
    void itIsRefusedAgainstAnyOtherDatabase() {
        for (String uri : new String[] {
            null,
            "mongodb://127.0.0.1:27017/mallakhamb",
            "mongodb+srv://x.mongodb.net/twin_test_a",
            "mongodb://10.0.0.1/twin_test_a"
        }) {
            assertThatThrownBy(() -> ClockConfig.clockFor("2026-09-19T09:00:00Z", null, uri, SYSTEM))
                    .isInstanceOf(IllegalStateException.class);
        }
    }
}
