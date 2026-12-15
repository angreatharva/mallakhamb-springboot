package com.mallakhamb.platform.web;

import static org.assertj.core.api.Assertions.assertThat;

import com.mallakhamb.platform.web.body.BodyParserFilter;
import jakarta.servlet.http.HttpServletRequest;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import tools.jackson.databind.JsonNode;

/**
 * Body parsing and Express's {@code res.send} in the real filter chain (embedded Tomcat): Node's refusals from
 * {@code contract/cases.json} byte for byte, with no correlation header; the parsed and sanitised body handed on;
 * ETags and 304s as Express sends them.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(BodyParsingHttpTest.Echo.class)
class BodyParsingHttpTest {

    private static final HttpClient HTTP = HttpClient.newHttpClient();

    @LocalServerPort
    int port;

    @org.springframework.beans.factory.annotation.Autowired
    org.springframework.context.ApplicationContext context;

    /** Spring's own form parsing would read urlencoded bodies with no limit; Node's limit is 1 MB (K51). */
    @Test
    void springsFormContentFilterIsOff() {
        assertThat(context.getBeansOfType(org.springframework.web.filter.FormContentFilter.class))
                .isEmpty();
    }

    @ApiController
    static class Echo {
        @PostMapping("/echo")
        ApiEnvelope<Object> echo(HttpServletRequest request) {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("body", request.getAttribute(BodyParserFilter.BODY));
            data.put("raw", request.getAttribute(BodyParserFilter.RAW_BODY));
            if (request.getQueryString() != null) {
                data.put("query", com.mallakhamb.platform.web.query.NodeQuery.of(request));
            }
            return ApiEnvelope.ok(data);
        }

        @GetMapping("/cached")
        ApiEnvelope<Object> cached() {
            return ApiEnvelope.ok(Map.of("n", 1.5));
        }
    }

    /** CSRF's double submit (the same value as cookie and header), as the SPA sends it on every write. */
    static final String[] CSRF = {"Cookie", "csrf-token=t", "X-CSRF-Token", "t"};

    private HttpResponse<String> post(String path, byte[] body, String... headers) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .POST(HttpRequest.BodyPublishers.ofByteArray(body))
                .headers(CSRF);
        if (headers.length > 0) {
            b.headers(headers);
        }
        return HTTP.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> get(String path, String... headers) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path));
        if (headers.length > 0) {
            b.headers(headers);
        }
        return HTTP.send(b.GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void nodesRefusalsByteForByteWithoutACorrelationHeader() throws Exception {
        for (String id : new String[] {"bad-json", "too-large"}) {
            JsonNode node = WebPlatformHttpTest.nodeCase(id);
            JsonNode sent = node.get("request").get("body");
            // too-large is recorded by size: {"email":"x...x"} of that many characters (contract/cases.js LARGE)
            String text = sent.has("text")
                    ? sent.get("text").asString()
                    : "{\"email\":\"" + "x".repeat(sent.get("chars").asInt() - 12) + "\"}";
            byte[] body = text.getBytes(StandardCharsets.UTF_8);
            HttpResponse<String> r =
                    post(node.get("request").get("path").asString(), body, "Content-Type", "application/json");
            assertThat(r.statusCode())
                    .as(id)
                    .isEqualTo(node.get("response").get("status").asInt());
            assertThat(r.body())
                    .as(id)
                    .isEqualTo(node.get("response").get("body").get("json").toString());
            assertThat(r.headers().firstValue("X-Correlation-ID")).as(id).isEmpty();
            assertThat(r.headers().firstValue("ETag"))
                    .as(id)
                    .hasValue(ExpressSendFilter.etag(r.body().getBytes(StandardCharsets.UTF_8)));
            // Node: "application/json; charset=utf-8". Tomcat writes the charset back without the space (D-row in
            // MIGRATION-STATUS, K52); the same media type and parameter.
            assertThat(r.headers().firstValue("Content-Type")).as(id).hasValue("application/json;charset=utf-8");
        }
    }

    @Test
    void theParsedBodyIsSanitisedAndOrderedAsJavaScriptOrdersIt() throws Exception {
        String sent = "{\"b\":1,\"2\":2,\"$x\":{\"a.b\":1e400},\"s\":\"\\u0001\\ud800\"}";
        HttpResponse<String> r =
                post("/api/echo", sent.getBytes(StandardCharsets.UTF_8), "Content-Type", "application/json");
        assertThat(r.statusCode()).isEqualTo(200);
        assertThat(r.body())
                .isEqualTo("{\"success\":true,\"data\":{\"body\":{\"2\":2,\"b\":1,\"s\":\"\\u0001\\ud800\","
                        + "\"_x\":{\"a_b\":null}},\"raw\":" + com.mallakhamb.platform.json.JsJson.stringify(sent)
                        + "}}");
        assertThat(r.headers().firstValue("X-Correlation-ID")).isPresent();
    }

    @Test
    void aGzippedBodyIsInflatedAndAnotherTypeIsLeftAlone() throws Exception {
        ByteArrayOutputStream gz = new ByteArrayOutputStream();
        try (GZIPOutputStream out = new GZIPOutputStream(gz)) {
            out.write("{\"z\":1}".getBytes(StandardCharsets.UTF_8));
        }
        HttpResponse<String> r =
                post("/api/echo", gz.toByteArray(), "Content-Type", "application/json", "Content-Encoding", "gzip");
        assertThat(r.body()).isEqualTo("{\"success\":true,\"data\":{\"body\":{\"z\":1},\"raw\":\"{\\\"z\\\":1}\"}}");
        HttpResponse<String> text =
                post("/api/echo", "{bad".getBytes(StandardCharsets.UTF_8), "Content-Type", "text/plain");
        assertThat(text.body()).isEqualTo("{\"success\":true,\"data\":{\"body\":{},\"raw\":null}}");
    }

    @Test
    void aBodyFromOneKilobyteIsCompressedAsNodesCompressionDoesIt() throws Exception {
        String big = "{\"a\":\"" + "x".repeat(2000) + "\"}";
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/echo"))
                .POST(HttpRequest.BodyPublishers.ofString(big))
                .header("Content-Type", "application/json")
                .header("Accept-Encoding", "gzip, deflate, br")
                .headers(CSRF);
        HttpResponse<byte[]> r = HTTP.send(b.build(), HttpResponse.BodyHandlers.ofByteArray());
        assertThat(r.headers().firstValue("Content-Encoding")).hasValue("gzip"); // Node would pick br (drift, K53)
        assertThat(r.headers().firstValue("Vary").orElseThrow()).endsWith("Accept-Encoding");
        String plain = new String(
                new java.util.zip.GZIPInputStream(new java.io.ByteArrayInputStream(r.body())).readAllBytes(),
                StandardCharsets.UTF_8);
        assertThat(plain).startsWith("{\"success\":true,\"data\":{\"body\":{\"a\":\"xxx");
        // the ETag is the uncompressed body's, as compression wraps res.write after res.send computed it
        assertThat(r.headers().firstValue("ETag"))
                .hasValue(ExpressSendFilter.etag(plain.getBytes(StandardCharsets.UTF_8)));

        HttpResponse<String> brOnly = HTTP.send(
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/echo"))
                        .POST(HttpRequest.BodyPublishers.ofString(big))
                        .header("Content-Type", "application/json")
                        .header("Accept-Encoding", "br")
                        .headers(CSRF)
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(brOnly.headers().firstValue("Content-Encoding")).isEmpty();
        assertThat(brOnly.body()).startsWith("{\"success\":true");
    }

    /** axios leaves [ and ] unescaped in the query strings it builds; Tomcat must accept them as Node does. */
    @Test
    @SuppressWarnings("StringConcatToTextBlock") // HTTP needs CRLF line ends, which a text block would hide
    void theQueryIsExpresssAndSanitisedLikeTheBody() throws Exception {
        java.net.Socket s = new java.net.Socket(java.net.InetAddress.getLoopbackAddress(), port);
        try (s) {
            String req = "POST /api/echo?a[b]=1&a[b]=2&$x.y=1&c[]=z HTTP/1.1\r\nHost: x\r\nCookie: csrf-token=t\r\n"
                    + "X-CSRF-Token: t\r\nContent-Length: 0\r\nConnection: close\r\n\r\n";
            s.getOutputStream().write(req.getBytes(StandardCharsets.ISO_8859_1));
            String reply = new String(s.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertThat(reply).startsWith("HTTP/1.1 200");
            assertThat(reply).endsWith("\"query\":{\"a\":{\"b\":[\"1\",\"2\"]},\"c\":[\"z\"],\"_x_y\":\"1\"}}}");
        }
    }

    @Test
    void aControlCharacterInTheMessageIsEscapedAsJsonStringifyEscapesIt() throws Exception {
        HttpResponse<String> r =
                post("/api/echo", "[\u0001]".getBytes(StandardCharsets.UTF_8), "Content-Type", "application/json");
        assertThat(r.statusCode()).isEqualTo(400);
        assertThat(r.body()).contains("Unexpected token '\\u0001', \\\"[\\u0001]\\\" is not valid JSON");
    }

    @Test
    void nestingDeeperThanNodesStackIsA500WithTheCorrelationId() throws Exception {
        String deep = "[".repeat(5000) + "]".repeat(5000);
        HttpResponse<String> r = post(
                "/api/echo",
                deep.getBytes(StandardCharsets.UTF_8),
                "Content-Type",
                "application/json",
                "X-Request-Id",
                "deep-1");
        assertThat(r.statusCode()).isEqualTo(500);
        assertThat(r.body())
                .isEqualTo("{\"success\":false,\"error\":{\"message\":\"An internal server error occurred\","
                        + "\"code\":\"INTERNAL_SERVER_ERROR\",\"correlationId\":\"deep-1\"}}");
    }

    @Test
    void aMatchingIfNoneMatchIsA304AsExpressAnswersIt() throws Exception {
        HttpResponse<String> first = get("/api/cached");
        assertThat(first.body()).isEqualTo("{\"success\":true,\"data\":{\"n\":1.5}}");
        String etag = first.headers().firstValue("ETag").orElseThrow();
        assertThat(etag).isEqualTo(ExpressSendFilter.etag(first.body().getBytes(StandardCharsets.UTF_8)));

        HttpResponse<String> again = get("/api/cached", "If-None-Match", etag);
        assertThat(again.statusCode()).isEqualTo(304);
        assertThat(again.body()).isEmpty();
        assertThat(again.headers().firstValue("Content-Type")).isEmpty();
        assertThat(get("/api/cached", "If-None-Match", "W/\"other\", " + etag).statusCode())
                .isEqualTo(304);
        assertThat(get("/api/cached", "If-None-Match", "*").statusCode()).isEqualTo(304);
        assertThat(get("/api/cached", "If-None-Match", etag, "Cache-Control", "no-cache")
                        .statusCode())
                .isEqualTo(200);
        assertThat(get("/api/cached", "If-None-Match", "W/\"other\"").statusCode())
                .isEqualTo(200);
        assertThat(get("/api/cached", "If-Modified-Since", "Fri, 27 Nov 2026 00:00:00 GMT")
                        .statusCode())
                .isEqualTo(200);
        assertThat(get("/api/nope", "If-None-Match", "*").statusCode()).isEqualTo(404);
    }
}
