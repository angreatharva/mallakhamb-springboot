package com.mallakhamb.modules.stats.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code contract/judgelean.json} (tools/node/contract/judgelean.js): Node's judge-lean.util.js on crafted edges (a
 * lean a hair under 0.30, the t table's ends, empty groups) and seeded random inputs; Java's {@link JudgeLean} answers
 * each the same.
 */
class JudgeLeanNodeParityTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static JsonNode vectors() throws Exception {
        return JSON.readTree(Files.readString(Path.of(System.getProperty("contract.dir"), "judgelean.json")));
    }

    private static List<Double> numbers(JsonNode array) {
        List<Double> out = new ArrayList<>();
        array.forEach(n -> out.add(n.asDouble()));
        return out;
    }

    /** Both sides as JSON trees with every number a double (Node writes 0.3, Java may hold 0.30000000000000004 → round3). */
    private static JsonNode tree(Object value) {
        return normalize(JSON.valueToTree(value));
    }

    private static JsonNode normalize(JsonNode n) {
        if (n.isNumber()) {
            return JSON.getNodeFactory().numberNode(n.asDouble());
        }
        if (n.isObject()) {
            var o = JSON.createObjectNode();
            n.properties().forEach(e -> o.set(e.getKey(), normalize(e.getValue())));
            return o;
        }
        if (n.isArray()) {
            var a = JSON.createArrayNode();
            n.forEach(x -> a.add(normalize(x)));
            return a;
        }
        return n;
    }

    @Test
    void thresholdsAsNode() throws Exception {
        assertThat(tree(JudgeLean.thresholds())).isEqualTo(normalize(vectors().get("thresholds")));
    }

    @Test
    void compareGroupsAsNode() throws Exception {
        for (JsonNode c : vectors().get("compareGroups")) {
            assertThat(tree(JudgeLean.compareGroups(numbers(c.get("in")), numbers(c.get("out")))))
                    .as(c.get("name").asString())
                    .isEqualTo(normalize(c.get("result")));
        }
    }

    @Test
    void describeAsNode() throws Exception {
        for (JsonNode c : vectors().get("describe")) {
            assertThat(tree(JudgeLean.describe(numbers(c.get("values")))))
                    .as(c.get("values").toString())
                    .isEqualTo(normalize(c.get("result")));
        }
    }

    @Test
    void panelDeviationAsNode() throws Exception {
        for (JsonNode c : vectors().get("panelDeviation")) {
            Map<String, Slips.Seat> bySeat = new LinkedHashMap<>();
            c.get("bySeat").properties().forEach(e -> {
                JsonNode s = e.getValue();
                bySeat.put(
                        e.getKey(),
                        new Slips.Seat(
                                s.get("seat").asString(),
                                s.get("difficulty").asDouble(),
                                s.get("combination").asDouble(),
                                s.get("execution").asDouble(),
                                0,
                                s.get("total").asDouble(),
                                Map.of()));
            });
            Map<String, Object> got = JudgeLean.panelDeviation(c.get("seat").asString(), bySeat);
            assertThat(got == null ? JSON.nullNode() : tree(got))
                    .as(c.get("name").asString() + " / " + c.get("seat").asString())
                    .isEqualTo(normalize(c.get("result")));
        }
    }
}
