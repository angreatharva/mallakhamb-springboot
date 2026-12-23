package com.mallakhamb.modules.certificates.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.Date;
import org.junit.jupiter.api.Test;

/** certificate-bindings.js: the date range a meet prints, and the ordinals in it. */
class CertificateBindingsTest {

    private static Date at(String day) {
        return Date.from(Instant.parse(day + "T00:00:00Z"));
    }

    @Test
    void ordinalsFollowEnglish() {
        assertThat(CertificateBindings.ordinal(1)).isEqualTo("1st");
        assertThat(CertificateBindings.ordinal(2)).isEqualTo("2nd");
        assertThat(CertificateBindings.ordinal(3)).isEqualTo("3rd");
        assertThat(CertificateBindings.ordinal(4)).isEqualTo("4th");
        assertThat(CertificateBindings.ordinal(11)).isEqualTo("11th");
        assertThat(CertificateBindings.ordinal(12)).isEqualTo("12th");
        assertThat(CertificateBindings.ordinal(13)).isEqualTo("13th");
        assertThat(CertificateBindings.ordinal(21)).isEqualTo("21st");
        assertThat(CertificateBindings.ordinal(22)).isEqualTo("22nd");
        assertThat(CertificateBindings.ordinal(23)).isEqualTo("23rd");
        assertThat(CertificateBindings.ordinal(30)).isEqualTo("30th");
        assertThat(CertificateBindings.ordinal(31)).isEqualTo("31st");
    }

    @Test
    void aDateRangeIsAsShortAsItCanBe() {
        assertThat(CertificateBindings.dateRange(at("2026-12-12"), at("2026-12-13")))
                .isEqualTo("12th & 13th December 2026");
        assertThat(CertificateBindings.dateRange(at("2026-12-12"), null)).isEqualTo("12th December 2026");
        assertThat(CertificateBindings.dateRange(at("2026-12-12"), at("2026-12-12")))
                .isEqualTo("12th December 2026");
        assertThat(CertificateBindings.dateRange(at("2026-12-19"), at("2026-12-21")))
                .isEqualTo("19th – 21st December 2026");
        assertThat(CertificateBindings.dateRange(at("2026-11-30"), at("2026-12-02")))
                .isEqualTo("30th November – 2nd December 2026");
        assertThat(CertificateBindings.dateRange(at("2026-12-30"), at("2027-01-02")))
                .isEqualTo("30th December 2026 – 2nd January 2027");
        assertThat(CertificateBindings.dateRange(null, at("2026-12-13"))).isEmpty();
    }

    @Test
    void anIsoStringReadsAsADate() {
        assertThat(CertificateBindings.dateRange("2026-12-12T00:00:00.000Z", "2026-12-13T00:00:00.000Z"))
                .isEqualTo("12th & 13th December 2026");
    }
}
