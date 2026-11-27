package com.mallakhamb.platform.web.body;

import static org.assertj.core.api.Assertions.assertThat;

import com.mallakhamb.platform.json.JsJson;
import com.mallakhamb.platform.web.ErrorBody;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Every vector of {@code contract/body-parsing.json} (tools/node/contract/body.js: Node's express.json,
 * express-mongo-sanitize and errorHandler in production) through Java's NodeBodyParser, MongoSanitize and
 * ErrorBody: the same status, code and message for every failure, and the same {@code JSON.stringify(req.body)}
 * and {@code req.rawBody} for every success.
 */
class BodyParsingNodeParityTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static JsonNode vectors() throws Exception {
        return JSON.readTree(Files.readString(Path.of(System.getProperty("contract.dir"), "body-parsing.json")));
    }

    /** {@code Buffer.from(s, 'utf8')}: a lone surrogate becomes U+FFFD's bytes (Java's getBytes would write '?'). */
    private static byte[] utf8(String s) throws Exception {
        var encoder = StandardCharsets.UTF_8
                .newEncoder()
                .onMalformedInput(java.nio.charset.CodingErrorAction.REPLACE)
                .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPLACE)
                .replaceWith(new byte[] {(byte) 0xEF, (byte) 0xBF, (byte) 0xBD});
        var buf = encoder.encode(java.nio.CharBuffer.wrap(s));
        byte[] out = new byte[buf.remaining()];
        buf.get(out);
        return out;
    }

    private static byte[] bytes(JsonNode in) throws Exception {
        if (in.isString()) {
            return utf8(in.asString());
        }
        if (in.has("b64")) {
            return Base64.getDecoder().decode(in.get("b64").asString());
        }
        String body = in.get("prefix").asString()
                + in.get("repeat").asString().repeat(in.get("times").asInt())
                + in.get("suffix").asString();
        return utf8(body);
    }

    /** What Java answers, in the vector's shape. */
    private static Map<String, Object> java(JsonNode v) throws Exception {
        byte[] body = bytes(v.get("in"));
        Map<String, String> headers = new LinkedHashMap<>();
        if (v.has("headers")) {
            v.get("headers")
                    .properties()
                    .forEach(e -> headers.put(
                            e.getKey(),
                            e.getValue().asString().equals("$len")
                                    ? String.valueOf(body.length)
                                    : e.getValue().asString()));
        } else {
            headers.put("content-type", "application/json");
            headers.put("content-length", String.valueOf(body.length));
        }
        NodeBodyParser.Outcome outcome = NodeBodyParser.parse(
                n -> headers.get(n.toLowerCase(Locale.ROOT)), () -> new ByteArrayInputStream(body));
        Map<String, Object> out = new LinkedHashMap<>();
        boolean bytesInput = !v.get("in").isString();
        switch (outcome) {
            case NodeBodyParser.Failed f -> failure(out, f.status(), f.code(), f.message(), "parse");
            case NodeBodyParser.Skipped s -> {
                out.put("body", "{}");
                if (bytesInput) {
                    out.put("raw", null);
                }
            }
            case NodeBodyParser.Parsed p -> {
                try {
                    MongoSanitize.sanitize(p.body());
                } catch (MongoSanitize.TooDeep e) {
                    failure(out, 500, null, e.getMessage(), "sanitize");
                    return out;
                }
                big(out, "body", JsJson.stringify(p.body()));
                if (bytesInput) {
                    big(out, "raw", p.rawBody());
                }
            }
        }
        return out;
    }

    private static void failure(Map<String, Object> out, int status, String code, String message, String stage) {
        ErrorBody.Failure e = ErrorBody.of(
                        code == null ? "INTERNAL_SERVER_ERROR" : code, status, message, Map.of(), "x")
                .error();
        out.put("status", status);
        out.put("error", Map.of("message", e.message(), "code", e.code()));
        out.put("stage", stage);
    }

    private static void big(Map<String, Object> out, String key, String value) throws Exception {
        if (value.length() > 4096) {
            out.put(key + "Length", value.length());
            out.put(
                    key + "Sha256",
                    HexFormat.of()
                            .formatHex(MessageDigest.getInstance("SHA-256")
                                    .digest(value.getBytes(StandardCharsets.UTF_8))));
        } else {
            out.put(key, value);
        }
    }

    private static Map<String, Object> node(JsonNode out) {
        Map<String, Object> m = new LinkedHashMap<>();
        out.properties().forEach(e -> {
            JsonNode n = e.getValue();
            if (n.isNull()) {
                m.put(e.getKey(), null);
            } else if (n.isObject()) {
                m.put(
                        e.getKey(),
                        Map.of(
                                "message",
                                n.get("message").asString(),
                                "code",
                                n.get("code").asString()));
            } else if (n.isNumber()) {
                m.put(e.getKey(), n.asInt());
            } else {
                m.put(e.getKey(), n.asString());
            }
        });
        return m;
    }

    @Test
    void everyVectorMatchesNode() throws Exception {
        JsonNode root = vectors();
        List<String> mismatches = new ArrayList<>();
        int count = 0;
        for (JsonNode v : root.get("vectors")) {
            count++;
            Map<String, Object> expected = node(v.get("out"));
            Map<String, Object> actual;
            try {
                actual = java(v);
            } catch (RuntimeException e) {
                actual = Map.of("threw", e.toString());
            }
            if (!expected.equals(actual)) {
                mismatches.add(v.get("in") + (v.has("headers") ? " " + v.get("headers") : "") + "\n   node: " + expected
                        + "\n   java: " + actual);
            }
        }
        assertThat(count).isGreaterThan(8000);
        assertThat(mismatches)
                .as(
                        "%d of %d vectors differ; first ones:%n%s",
                        mismatches.size(),
                        count,
                        String.join("\n", mismatches.subList(0, Math.min(25, mismatches.size()))))
                .isEmpty();
    }

    @Test
    void nestingDeeperThanNodesStackIsA500() {
        assertThat(MongoSanitize.ARRAY_DEPTH).isEqualTo(depth("array"));
        assertThat(MongoSanitize.OBJECT_DEPTH).isEqualTo(depth("object"));
        int a = MongoSanitize.ARRAY_DEPTH;
        MongoSanitize.sanitize(V8Json.parse("[".repeat(a) + "]".repeat(a)));
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> MongoSanitize.sanitize(V8Json.parse("[".repeat(a + 1) + "]".repeat(a + 1))))
                .isInstanceOf(MongoSanitize.TooDeep.class);
        int o = MongoSanitize.OBJECT_DEPTH;
        MongoSanitize.sanitize(V8Json.parse("{\"a\":".repeat(o) + "1" + "}".repeat(o)));
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> MongoSanitize.sanitize(V8Json.parse("{\"a\":".repeat(o + 1) + "1" + "}".repeat(o + 1))))
                .isInstanceOf(MongoSanitize.TooDeep.class);
    }

    private static int depth(String kind) {
        try {
            return vectors().get("depthLimits").get(kind).asInt();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
