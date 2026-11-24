package com.mallakhamb.realtime.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/** The generated RealtimeEvent catalogue against Node's table (node-events.tsv, written by gen-realtime). */
class RealtimeEventNodeParityTest {

    @Test
    void everyNodeEventWithItsDirection() throws IOException {
        Map<String, String> node;
        try (InputStream in = getClass().getResourceAsStream("/node-events.tsv")) {
            assertThat(in).as("node-events.tsv (npm run gen:realtime)").isNotNull();
            node = new String(in.readAllBytes(), StandardCharsets.UTF_8)
                    .lines()
                    .filter(l -> l.startsWith("event\t"))
                    .map(l -> l.split("\t", -1))
                    .collect(Collectors.toMap(r -> r[1], r -> r[2]));
        }
        Map<String, String> java = Arrays.stream(RealtimeEvent.values())
                .collect(
                        Collectors.toMap(RealtimeEvent::wire, e -> e.direction().name()));
        assertThat(java).isEqualTo(node);
        assertThat(java).doesNotContainKey("scores_saved_error"); // decision S2: Node never sends it
    }
}
