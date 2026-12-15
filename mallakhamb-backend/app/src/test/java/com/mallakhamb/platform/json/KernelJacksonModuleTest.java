package com.mallakhamb.platform.json;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.mallakhamb.kernel.id.TeamId;
import com.mallakhamb.kernel.vocabulary.AgeGroup;
import com.mallakhamb.kernel.vocabulary.CompetitionType;
import com.mallakhamb.kernel.vocabulary.JudgeSeat;
import com.mallakhamb.kernel.wire.DisplayForm;
import com.mallakhamb.kernel.wire.UnknownWireValueException;
import com.mallakhamb.platform.error.ErrorCode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** KernelJacksonModule against Node's JSON.stringify and Date#toJSON (golden jsnumber vectors). */
class KernelJacksonModuleTest {

    private static final JsonMapper MAPPER =
            JsonMapper.builder().addModule(new KernelJacksonModule()).build();
    private static final JsonMapper PLAIN = JsonMapper.builder().build();

    private static List<JsonNode> vectors(String op) throws Exception {
        Path file = Path.of(System.getProperty("golden.dir", "../golden"), "cop-2022-11", "jsnumber", op + ".jsonl");
        List<JsonNode> out = new ArrayList<>();
        for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            if (!line.isBlank()) {
                out.add(PLAIN.readTree(line));
            }
        }
        return out;
    }

    private static double number(JsonNode n) {
        if (n.isObject()) {
            return switch (n.get("$n").asString()) {
                case "-0" -> -0.0;
                case "NaN" -> Double.NaN;
                case "Infinity" -> Double.POSITIVE_INFINITY;
                default -> Double.NEGATIVE_INFINITY;
            };
        }
        return n.doubleValue();
    }

    @Test
    void doublesRenderAsJsonStringifyDoes() throws Exception {
        List<String> failures = new ArrayList<>();
        List<JsonNode> cases = vectors("jsonNumber");
        for (JsonNode c : cases) {
            String java = MAPPER.writeValueAsString(number(c.get("args").get(0)));
            if (!java.equals(c.get("out").asString())) {
                failures.add(c.get("args") + " -> Java " + java + ", Node "
                        + c.get("out").asString());
            }
        }
        assertThat(cases).hasSizeGreaterThan(1000);
        assertThat(failures).isEmpty();
        assertThat(MAPPER.writeValueAsString(Map.of("x", 9.0))).isEqualTo("{\"x\":9}");
    }

    @Test
    void instantsRenderAsDateToJsonDoes() throws Exception {
        List<String> failures = new ArrayList<>();
        int checked = 0;
        for (JsonNode c : vectors("dateToJson")) {
            long ms = c.get("args").get(0).asLong();
            // Every JS Date (±8.64e15 ms) fits in an Instant.
            String java = MAPPER.writeValueAsString(Instant.ofEpochMilli(ms));
            String node = "\"" + c.get("out").asString() + "\"";
            checked++;
            if (!java.equals(node)) {
                failures.add(ms + " -> Java " + java + ", Node " + node);
            }
        }
        assertThat(checked).isGreaterThan(1000);
        assertThat(failures).isEmpty();
    }

    @Test
    void kernelTypesRoundTripByWireValue() throws Exception {
        record Sample(
                JudgeSeat seat, TeamId team, AgeGroup ageGroup, ErrorCode code, DisplayForm<CompetitionType> stored) {}
        Sample s = new Sample(
                JudgeSeat.TIME_KEEPER,
                TeamId.of("665F1C2E9B1E8A0012345678"),
                AgeGroup.entry("CustomOpen"),
                ErrorCode.NOT_FOUND,
                new DisplayForm<>(CompetitionType.COMPETITION_2));
        String json = MAPPER.writeValueAsString(s);
        assertThat(json)
                .isEqualTo(
                        "{\"seat\":\"Time Keeper\",\"team\":\"665f1c2e9b1e8a0012345678\",\"ageGroup\":\"CustomOpen\","
                                + "\"code\":\"NOT_FOUND\",\"stored\":\"Competition II\"}");
        record Back(JudgeSeat seat, TeamId team, AgeGroup ageGroup, ErrorCode code) {}
        Back back = MAPPER.readValue(json, Back.class);
        assertThat(back).isEqualTo(new Back(s.seat(), s.team(), s.ageGroup(), s.code()));
        assertThatThrownBy(() -> MAPPER.readValue("{\"seat\":\"Timekeeper\"}", Back.class))
                .hasRootCauseInstanceOf(UnknownWireValueException.class);
    }
}
