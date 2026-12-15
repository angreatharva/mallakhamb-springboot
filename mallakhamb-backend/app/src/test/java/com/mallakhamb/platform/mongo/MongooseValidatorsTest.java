package com.mallakhamb.platform.mongo;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The schemas' email regex, ported without backtracking (F41), against Node's own validator on the inputs
 * contract/identity.json recorded; and on the inputs that make Node's regex run for minutes, at once.
 */
class MongooseValidatorsTest {

    @Test
    void wordEmailDecidesAsNodesRegex() throws Exception {
        JsonNode root = JsonMapper.builder()
                .build()
                .readTree(Files.readString(Path.of(System.getProperty("contract.dir"), "identity.json")));
        int n = 0;
        for (JsonNode c : root.get("emails")) {
            String input = c.get("input").asString();
            assertThat(MongooseValidators.wordEmail(input))
                    .as(input)
                    .isEqualTo(c.get("result").asBoolean());
            n++;
        }
        assertThat(n).isGreaterThan(400);
    }

    @Test
    void theInputsThatStallNodeAreDecidedAtOnce() {
        long start = System.nanoTime();
        assertThat(MongooseValidators.wordEmail("a".repeat(64) + "+@x.co")).isFalse();
        assertThat(MongooseValidators.wordEmail("a".repeat(5000) + "!")).isFalse();
        assertThat((System.nanoTime() - start) / 1_000_000).isLessThan(100);
    }
}
