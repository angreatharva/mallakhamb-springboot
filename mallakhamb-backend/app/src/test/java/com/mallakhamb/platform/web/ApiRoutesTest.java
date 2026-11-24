package com.mallakhamb.platform.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.InputStream;
import java.lang.reflect.Field;
import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** ApiRoutes holds exactly the paths of route-security.json (Node's routes), without the /api prefix. */
class ApiRoutesTest {

    @Test
    void oneConstantPerNodeOperation() throws Exception {
        JsonNode manifest;
        try (InputStream in = getClass().getResourceAsStream("/access/route-security.json")) {
            manifest = JsonMapper.builder().build().readTree(in);
        }
        Set<String> node = new HashSet<>();
        manifest.get("operations")
                .forEach(op -> node.add(op.get("path").asString().substring("/api".length())));
        Set<String> java = new HashSet<>();
        int constants = 0;
        for (Field f : ApiRoutes.class.getFields()) {
            java.add((String) f.get(null));
            constants++;
        }
        assertThat(constants).isEqualTo(manifest.get("operations").size());
        assertThat(java).isEqualTo(node);
        assertThat(java).allSatisfy(p -> assertThat(p).startsWith("/").doesNotContain(":"));
    }
}
