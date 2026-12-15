package com.mallakhamb.platform.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.InputStream;
import java.lang.reflect.RecordComponent;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * AppPropertiesReader against Node: with only the required variables set, every setting must equal Node's default
 * under the same NODE_ENV (node-config.tsv, written by gen-config from config-manager.js).
 */
class AppPropertiesNodeParityTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Map<String, String> REQUIRED =
            Map.of("MONGODB_URI", "mongodb://test", "JWT_SECRET", "x".repeat(32));

    @ParameterizedTest
    @ValueSource(strings = {"development", "production"})
    void everyDefaultIsNodes(String nodeEnv) throws Exception {
        Map<String, String> env = new LinkedHashMap<>(REQUIRED);
        env.put("NODE_ENV", nodeEnv);
        Map<String, Object> java = flatten(AppPropertiesReader.read(new NodeEnv(env)), "");
        int column = nodeEnv.equals("production") ? 5 : 4;
        int checked = 0;
        for (String[] row : rows()) {
            if (row[3].equals("required")) {
                assertThat(java.get(row[1])).isEqualTo(env.get(row[2]));
            } else if (row[2].equals("NODE_ENV")) {
                assertThat(java.get(row[1])).isEqualTo(nodeEnv);
            } else {
                JsonNode node = JSON.readTree(row[column]);
                Object expected = node.isArray()
                        ? JSON.convertValue(node, List.class)
                        : node.isInt() ? node.intValue() : node.isBoolean() ? node.booleanValue() : node.asString();
                assertThat(java.get(row[1])).as(row[1] + " (" + row[2] + ")").isEqualTo(expected);
            }
            checked++;
        }
        assertThat(checked).isEqualTo(java.size()).isGreaterThan(50);
    }

    @Test
    void parsesLikeNode() {
        NodeEnv env = new NodeEnv(Map.of(
                "N", "12abc", "BAD", "x", "T", "TRUE", "ONE", "1", "YES", "yes", "LIST", " a, ,b ,", "EMPTY", ""));
        assertThat(env.getNumber("N", 5)).isEqualTo(12);
        assertThat(env.getNumber("BAD", 5)).isEqualTo(5);
        assertThat(env.getNumber("EMPTY", 5)).isEqualTo(5);
        assertThat(env.getBoolean("T", false)).isTrue();
        assertThat(env.getBoolean("ONE", false)).isTrue();
        assertThat(env.getBoolean("YES", true)).isFalse();
        assertThat(env.getArray("LIST", List.of())).containsExactly("a", "b");
        assertThat(env.getString("EMPTY", "d")).isEqualTo("d");
        assertThatThrownBy(() -> env.getRequired("EMPTY")).hasMessage("Required environment variable EMPTY is not set");
    }

    private static List<String[]> rows() throws Exception {
        try (InputStream in = AppPropertiesNodeParityTest.class.getResourceAsStream("/node-config.tsv")) {
            assertThat(in).as("node-config.tsv (npm run gen:config)").isNotNull();
            return new String(in.readAllBytes(), StandardCharsets.UTF_8)
                    .lines()
                    .filter(l -> l.startsWith("setting\t"))
                    .map(l -> l.split("\t", -1))
                    .toList();
        }
    }

    private static Map<String, Object> flatten(Record record, String prefix) throws Exception {
        Map<String, Object> out = new LinkedHashMap<>();
        for (RecordComponent c : record.getClass().getRecordComponents()) {
            Object value = c.getAccessor().invoke(record);
            String path = prefix.isEmpty() ? c.getName() : prefix + "." + c.getName();
            if (value instanceof Record nested) {
                out.putAll(flatten(nested, path));
            } else {
                out.put(path, value);
            }
        }
        return out;
    }
}
