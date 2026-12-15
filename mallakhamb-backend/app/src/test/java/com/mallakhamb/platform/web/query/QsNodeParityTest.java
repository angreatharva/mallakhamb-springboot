package com.mallakhamb.platform.web.query;

import static org.assertj.core.api.Assertions.assertThat;

import com.mallakhamb.platform.json.JsJson;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Qs against {@code contract/query.json}: Express's {@code req.query} for every raw query string. */
class QsNodeParityTest {

    @Test
    void everyQueryStringParsesAsExpressParsesIt() throws Exception {
        JsonNode root = JsonMapper.builder()
                .build()
                .readTree(Files.readString(Path.of(System.getProperty("contract.dir"), "query.json")));
        List<String> mismatches = new ArrayList<>();
        int count = 0;
        for (JsonNode v : root.get("vectors")) {
            count++;
            String raw = v.get("raw").asString();
            String java;
            try {
                java = JsJson.stringify(Qs.parse(raw));
            } catch (RuntimeException e) {
                java = "threw " + e;
            }
            if (!java.equals(v.get("query").asString())) {
                mismatches.add(abbreviate(raw, 120) + "\n   node: "
                        + abbreviate(v.get("query").asString(), 300) + "\n   java: " + abbreviate(java, 300));
            }
        }
        assertThat(count).isGreaterThan(3000);
        assertThat(mismatches)
                .as(
                        "%d of %d differ:%n%s",
                        mismatches.size(),
                        count,
                        String.join("\n", mismatches.subList(0, Math.min(20, mismatches.size()))))
                .isEmpty();
    }

    private static String abbreviate(String s, int n) {
        return s.length() > n ? s.substring(0, n) + "..." : s;
    }
}
