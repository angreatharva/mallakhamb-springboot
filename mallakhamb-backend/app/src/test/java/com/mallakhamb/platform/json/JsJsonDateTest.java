package com.mallakhamb.platform.json;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Date;
import org.junit.jupiter.api.Test;

/** {@code Date.prototype.toISOString}, against what Node 22 prints for the same times. */
class JsJsonDateTest {

    @Test
    void isoStringIsJavaScripts() {
        assertThat(JsJson.isoString(0)).isEqualTo("1970-01-01T00:00:00.000Z");
        assertThat(JsJson.isoString(-1)).isEqualTo("1969-12-31T23:59:59.999Z");
        assertThat(JsJson.isoString(8_640_000_000_000_000L)).isEqualTo("+275760-09-13T00:00:00.000Z");
        assertThat(JsJson.isoString(-8_640_000_000_000_000L)).isEqualTo("-271821-04-20T00:00:00.000Z");
        assertThat(JsJson.isoString(-62_198_755_200_000L)).isEqualTo("-000001-01-01T00:00:00.000Z");
        assertThat(JsJson.isoString(253_402_300_800_000L)).isEqualTo("+010000-01-01T00:00:00.000Z");
        assertThat(JsJson.isoString(1_798_450_200_123L)).isEqualTo("2026-12-28T09:30:00.123Z");
        assertThat(JsJson.stringify(new Date(1_798_450_200_123L))).isEqualTo("\"2026-12-28T09:30:00.123Z\"");
    }
}
