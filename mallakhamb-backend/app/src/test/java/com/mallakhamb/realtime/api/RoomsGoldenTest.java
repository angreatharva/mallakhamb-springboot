package com.mallakhamb.realtime.api;

import static org.assertj.core.api.Assertions.assertThat;

import com.mallakhamb.kernel.id.CompetitionId;
import com.mallakhamb.kernel.value.Category;
import com.mallakhamb.kernel.vocabulary.AgeGroup;
import com.mallakhamb.kernel.vocabulary.CompetitionType;
import com.mallakhamb.kernel.vocabulary.Gender;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Rooms against Node's scoring-room.util (golden/cop-2022-11/rooms), quirks included. */
class RoomsGoldenTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static List<JsonNode> vectors(String op) throws Exception {
        Path file = Path.of(System.getProperty("golden.dir", "../golden"), "cop-2022-11", "rooms", op + ".jsonl");
        List<JsonNode> out = new ArrayList<>();
        for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            if (!line.isBlank()) {
                out.add(JSON.readTree(line));
            }
        }
        return out;
    }

    /** A JS string argument; null for null, undefined and non-strings (Node treats those alike here). */
    private static String arg(JsonNode n) {
        return n != null && n.isString() ? n.asString() : null;
    }

    @Test
    void scoringRoomIdsMatchNode() throws Exception {
        List<String> failures = new ArrayList<>();
        int skipped = 0;
        for (JsonNode c : vectors("scoringRoomIds")) {
            JsonNode a = c.get("args");
            if (a.get(2).isNull()) {
                skipped++; // an explicit null type ("_null"): Mongoose's required enum never stores it
                continue;
            }
            List<String> node = new ArrayList<>();
            c.get("out").forEach(x -> node.add(x.asString()));
            List<String> port = Rooms.scoringRoomIds(arg(a.get(0)), arg(a.get(1)), arg(a.get(2)));
            if (!port.equals(node)) {
                failures.add(a + " -> Java " + port + ", Node " + node);
            }
        }
        assertThat(failures).isEmpty();
        assertThat(skipped).isLessThan(100);
    }

    @Test
    void alternateRoomIdMatchesNodeIncludingTheFirstOccurrenceQuirk() throws Exception {
        List<String> failures = new ArrayList<>();
        for (JsonNode c : vectors("alternateRoomId")) {
            String node = c.get("out").isNull() ? null : c.get("out").asString();
            String port = Rooms.alternate(arg(c.get("args").get(0))).orElse(null);
            if (!java.util.Objects.equals(port, node)) {
                failures.add(c.get("args") + " -> Java " + port + ", Node " + node);
            }
        }
        assertThat(failures).isEmpty();
    }

    @Test
    void normalizeCompetitionTypeMatchesNode() throws Exception {
        for (JsonNode c : vectors("normalizeCompetitionType")) {
            assertThat(Rooms.normalizeCompetitionType(arg(c.get("args").get(0))))
                    .isEqualTo(c.get("out").asString());
        }
    }

    @Test
    void typedRooms() {
        Category c = new Category(Gender.MALE, AgeGroup.UNDER_14, CompetitionType.COMPETITION_1);
        assertThat(Rooms.scoring(c, Rooms.TypeForm.SLUG))
                .extracting(RoomId::value)
                .containsExactly("scoring_Male_Under14_competition_1", "scoring_Male_Under14_Competition I");
        assertThat(Rooms.scoring(c, Rooms.TypeForm.DISPLAY))
                .extracting(RoomId::value)
                .containsExactly("scoring_Male_Under14_Competition I");
        assertThat(Rooms.competition(CompetitionId.of("665f1c2e9b1e8a0012345678"))
                        .value())
                .isEqualTo("competition_665f1c2e9b1e8a0012345678");
    }
}
