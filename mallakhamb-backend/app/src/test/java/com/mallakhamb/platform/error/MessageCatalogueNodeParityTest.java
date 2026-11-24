package com.mallakhamb.platform.error;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** MessageKey + messages.properties against Node's texts (node-messages.tsv, written by gen-messages). */
class MessageCatalogueNodeParityTest {

    @Test
    void everyNodeTextUnderItsKeyWithItsArgumentCount() throws Exception {
        List<String[]> rows;
        try (InputStream in = getClass().getResourceAsStream("/node-messages.tsv")) {
            assertThat(in).isNotNull();
            rows = new String(in.readAllBytes(), StandardCharsets.UTF_8)
                    .lines()
                    .filter(l -> l.startsWith("message\t"))
                    .map(l -> l.split("\t", -1))
                    .toList();
        }
        JsonMapper json = JsonMapper.builder().build();
        assertThat(rows).hasSize(MessageKey.values().length);
        for (String[] r : rows) {
            MessageKey key = MessageKey.valueOf(r[1]);
            assertThat(key.args()).isEqualTo(Integer.parseInt(r[2]));
            assertThat(MessageTexts.template(key)).isEqualTo(json.readValue(r[3], String.class));
        }
    }

    @Test
    void formatsLikeNodesTemplateLiterals() {
        MessageKey plain = Arrays.stream(MessageKey.values())
                .filter(k -> k.args() == 0)
                .findFirst()
                .orElseThrow();
        assertThat(MessageTexts.format(plain))
                .isEqualTo(MessageTexts.template(plain).replace("{{", "{").replace("}}", "}"));
        MessageKey notFound = Arrays.stream(MessageKey.values())
                .filter(k -> MessageTexts.template(k).equals("{0} not found"))
                .findFirst()
                .orElseThrow();
        assertThat(MessageTexts.format(notFound, "Competition not found"))
                .isEqualTo("Competition not found not found"); // Node's NotFoundError quirk (F23), kept
        MessageKey braces = Arrays.stream(MessageKey.values())
                .filter(k -> MessageTexts.template(k).contains("{{"))
                .findFirst()
                .orElseThrow();
        assertThat(MessageTexts.format(braces, new Object[braces.args()]))
                .contains("{ Male")
                .doesNotContain("{{");
    }
}
