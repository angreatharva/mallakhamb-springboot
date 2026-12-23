package com.mallakhamb.platform.metrics;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class RouteLabelsTest {

    private final RouteLabels labels = new RouteLabels();

    private static JsonNode resource(String name) throws Exception {
        try (InputStream in = RouteLabelsTest.class.getResourceAsStream(name)) {
            return JsonMapper.builder().build().readTree(java.util.Objects.requireNonNull(in));
        }
    }

    /**
     * Every route of the access manifest (generated apart, from the same router), called with ids at both prefixes, is
     * labelled with its own Express pattern.
     */
    @Test
    void everyNodeRouteIsLabelledWithItsPattern() throws Exception {
        List<String> wrong = new ArrayList<>();
        int routes = 0;
        for (JsonNode op : resource("/access/route-security.json").get("operations")) {
            String method = op.get("method").asString();
            String pattern = op.get("path").asString().replaceAll("\\{([A-Za-z0-9_]+)}", ":$1");
            String concrete = op.get("path").asString().replaceAll("\\{[A-Za-z0-9_]+}", "64c000000000000000000009");
            for (String sent : List.of(concrete, concrete.replaceFirst("^/api", "/api/v1"), concrete + "/")) {
                String label = labels.label(method, sent, null);
                if (!label.replaceFirst("/$", "").equals(pattern)) {
                    wrong.add(method + " " + sent + " -> " + label);
                }
            }
            routes++;
        }
        assertThat(wrong).isEmpty();
        assertThat(routes).isGreaterThan(300);
        assertThat(resource("/metrics/route-labels.json").get("routes").size()).isEqualTo(routes);
    }

    @Test
    void requestsNoRouteClaims() {
        assertThat(labels.label("GET", "/api/v1/admin/nothing", null)).isEqualTo("/api/admin/**");
        assertThat(labels.label("PATCH", "/api/nothing", null)).isEqualTo("/api/**");
        assertThat(labels.label("GET", "/nothing", null)).isEqualTo("UNKNOWN");
        assertThat(labels.label("GET", "/api/superadmin/admins", 0)).isEqualTo("/api/superadmin/**");
    }

    @Test
    void distinctValuesAreCapped() {
        for (int i = 0; i < 400; i++) {
            labels.cap("/r" + i);
        }
        assertThat(labels.cap("/r0")).isEqualTo("/r0");
        assertThat(labels.cap("/new")).isEqualTo("OTHER");
    }
}
