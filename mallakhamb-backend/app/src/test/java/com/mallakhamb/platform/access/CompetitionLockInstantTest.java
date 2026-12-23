package com.mallakhamb.platform.access;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.Date;
import org.junit.jupiter.api.Test;

/** Node's competition-lock boundary (tests/security): the last writable instant is 23:59:59.999 UTC of the end date. */
class CompetitionLockInstantTest {

    @Test
    void theMeetClosesAtTheLastMillisecondOfItsEndDateInUtc() {
        assertThat(CompetitionLock.lockInstant(Date.from(Instant.parse("2025-03-14T00:00:00Z"))))
                .isEqualTo(Instant.parse("2025-03-14T23:59:59.999Z"));
        assertThat(CompetitionLock.lockInstant(null)).isNull();
    }
}
