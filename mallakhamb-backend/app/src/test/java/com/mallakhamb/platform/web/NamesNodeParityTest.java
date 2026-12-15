package com.mallakhamb.platform.web;

import static org.assertj.core.api.Assertions.assertThat;

import com.mallakhamb.kernel.vocabulary.Role;
import com.mallakhamb.platform.metrics.MetricNames;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/** CookieNames, HeaderNames and MetricNames against Node's (node-names.tsv, written by gen-names). */
class NamesNodeParityTest {

    private static List<String[]> rows(String kind) throws Exception {
        try (InputStream in = NamesNodeParityTest.class.getResourceAsStream("/node-names.tsv")) {
            assertThat(in).isNotNull();
            return new String(in.readAllBytes(), StandardCharsets.UTF_8)
                    .lines()
                    .filter(l -> l.startsWith(kind + "\t"))
                    .map(l -> l.split("\t", -1))
                    .toList();
        }
    }

    @Test
    void cookies() throws Exception {
        for (String[] r : rows("cookie")) {
            assertThat(CookieNames.class.getField(r[1]).get(null)).isEqualTo(r[2]);
        }
        for (String[] r : rows("cookie-role")) {
            Role role = Role.fromWire(r[1]);
            assertThat(CookieNames.accessToken(role)).isEqualTo(r[2]);
            assertThat(CookieNames.refreshToken(role)).isEqualTo(r[3]);
        }
        assertThat(rows("cookie-role")).hasSize(Role.values().length);
    }

    @Test
    void headers() throws Exception {
        List<String[]> all = new java.util.ArrayList<>(rows("request-header"));
        all.addAll(rows("response-header"));
        for (String[] r : all) {
            assertThat(HeaderNames.class.getField(r[1]).get(null)).isEqualTo(r[2]);
        }
        long constants = Arrays.stream(HeaderNames.class.getFields()).count();
        assertThat(constants).isEqualTo(all.size());
    }

    @Test
    void metrics() throws Exception {
        List<String[]> node = rows("metric");
        assertThat(node).hasSize(MetricNames.values().length);
        for (String[] r : node) {
            MetricNames m = MetricNames.valueOf(r[1]);
            assertThat(m.metric()).isEqualTo(r[2]);
            assertThat(m.type()).isEqualTo(r[3]);
            assertThat(String.join(",", m.labels())).isEqualTo(r[4]);
            assertThat(m.buckets().stream()
                            .map(b -> com.mallakhamb.kernel.number.JsNumber.toString(b))
                            .collect(Collectors.joining(",")))
                    .isEqualTo(r[5]);
        }
    }
}
