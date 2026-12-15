package com.mallakhamb.platform.web.edge;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** NodeHttp against {@code contract/negotiation.json} (Node's negotiator, accepts, vary and encodeurl answers). */
class NegotiationNodeParityTest {

    private static JsonNode vectors() throws Exception {
        return JsonMapper.builder()
                .build()
                .readTree(Files.readString(Path.of(System.getProperty("contract.dir"), "negotiation.json")));
    }

    private static String text(JsonNode n) {
        return n == null || n.isNull() ? null : n.asString();
    }

    @Test
    void encodingsAreNegotiatedAsCompressionNegotiatesThemWithoutBrotli() throws Exception {
        for (JsonNode v : vectors().get("encoding")) {
            String header = text(v.get("acceptEncoding"));
            String java = header == null
                    ? "identity"
                    : NodeHttp.encoding(header, List.of("gzip", "deflate", "identity"), List.of("gzip"));
            assertThat(java).as(String.valueOf(header)).isEqualTo(text(v.get("method")));
        }
    }

    @Test
    void theRedirectBodyIsChosenAsResFormatChoosesIt() throws Exception {
        for (JsonNode v : vectors().get("accepts")) {
            String header = text(v.get("accept"));
            String chosen = NodeHttp.accepts(
                    header == null || header.isEmpty() ? null : header, List.of("text/plain", "text/html"));
            String asNode = chosen == null ? null : chosen.equals("text/plain") ? "text" : "html";
            assertThat(asNode).as(String.valueOf(header)).isEqualTo(text(v.get("chosen")));
        }
    }

    @Test
    void varyAndEncodeUrlAreNodes() throws Exception {
        JsonNode root = vectors();
        for (JsonNode v : root.get("vary")) {
            assertThat(NodeHttp.varyAppend(
                            v.get("header").asString(), v.get("field").asString()))
                    .as(v.toString())
                    .isEqualTo(v.get("value").asString());
        }
        for (JsonNode v : root.get("encodeUrl")) {
            assertThat(NodeHttp.encodeUrl(v.get("url").asString()))
                    .as(v.toString())
                    .isEqualTo(v.get("encoded").asString());
        }
    }
}
