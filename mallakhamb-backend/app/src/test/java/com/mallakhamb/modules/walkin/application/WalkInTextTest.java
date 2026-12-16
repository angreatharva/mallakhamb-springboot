package com.mallakhamb.modules.walkin.application;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class WalkInTextTest {

    @Test
    void tidyNameFoldsJsWhitespaceLikeNode() {
        assertThat(WalkInView.tidyName("aarav\u00a0\u3000patil")).isEqualTo("AARAV PATIL");
    }

    @Test
    void parseDateRefusesYearsBelow100LikeDateUtc() {
        assertThat(WalkInView.parseDate("0050-01-01")).isNull();
        assertThat(WalkInView.parseDate("2012-02-29")).isNotNull();
    }
}
