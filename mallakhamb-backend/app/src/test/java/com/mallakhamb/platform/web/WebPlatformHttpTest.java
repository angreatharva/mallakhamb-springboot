package com.mallakhamb.platform.web;

import static org.assertj.core.api.Assertions.assertThat;

import com.mallakhamb.platform.error.ApiException;
import com.mallakhamb.platform.error.ErrorCode;
import com.mallakhamb.platform.error.MessageKey;
import com.mallakhamb.platform.error.ValidationException;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** The web platform over real HTTP (embedded Tomcat), against Node's captured wire shapes (contract/cases.json). */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(WebPlatformHttpTest.Probe.class)
class WebPlatformHttpTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final HttpClient HTTP = HttpClient.newHttpClient();

    @LocalServerPort
    int port;

    /** Routes that exist only in this test (not found by component scan: nested in a test class). */
    @ApiController
    static class Probe {
        @GetMapping("/probe/{id}")
        ApiEnvelope<Map<String, String>> probe(@PathVariable String id) {
            return ApiEnvelope.ok(Map.of("id", id));
        }

        @GetMapping("/probe-validation")
        Object validation() {
            throw new ValidationException(MessageKey.VALIDATION_ERROR)
                    .withDetails(Map.of("email", "Valid email is required"));
        }

        @GetMapping("/probe-internal")
        Object internal() {
            throw new ApiException(ErrorCode.EXTERNAL_SERVICE_ERROR, MessageKey.VALIDATION_ERROR);
        }

        @GetMapping("/probe-bug")
        Object bug() {
            throw new IllegalStateException("secret detail at /srv/app/x.js");
        }
    }

    record Reply(int status, JsonNode body, HttpResponse<String> raw) {}

    Reply get(String path, String... headers) throws IOException, InterruptedException {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path));
        if (headers.length > 0) {
            b.headers(headers);
        }
        HttpResponse<String> r = HTTP.send(b.GET().build(), HttpResponse.BodyHandlers.ofString());
        return new Reply(r.statusCode(), JSON.readTree(r.body()), r);
    }

    static JsonNode nodeCase(String id) throws IOException {
        JsonNode cases = JSON.readTree(Files.readString(Path.of(System.getProperty("contract.dir"), "cases.json")));
        for (JsonNode c : cases.get("cases")) {
            if (c.get("id").asString().equals(id)) {
                return c;
            }
        }
        throw new AssertionError("no contract case " + id);
    }

    @Test
    void unknownRouteIsNodesNotFoundEnvelope() throws Exception {
        JsonNode node = nodeCase("not-found");
        Reply r = get(node.get("request").get("path").asString());
        assertThat(r.status()).isEqualTo(node.get("response").get("status").asInt());
        String id = r.raw().headers().firstValue("X-Correlation-ID").orElseThrow();
        assertThat(id).matches("\\d{13}-[0-9a-f]{16}");
        ObjectNode masked = (ObjectNode) r.body().deepCopy();
        assertThat(masked.get("error").get("correlationId").asString()).isEqualTo(id);
        ((ObjectNode) masked.get("error")).put("correlationId", "<correlation>");
        assertThat(masked.toString())
                .isEqualTo(node.get("response").get("body").get("json").toString());
    }

    @Test
    void routesAnswerUnderBothPrefixesCaseInsensitivelyWithOrWithoutTrailingSlash() throws Exception {
        for (String path : new String[] {"/api/probe/Ab7", "/api/v1/probe/Ab7", "/API/Probe/Ab7", "/api/probe/Ab7/"}) {
            Reply r = get(path);
            assertThat(r.status()).as(path).isEqualTo(200);
            assertThat(r.body().toString()).as(path).isEqualTo("{\"success\":true,\"data\":{\"id\":\"Ab7\"}}");
        }
        assertThat(get("/probe/Ab7").status()).as("no prefix").isEqualTo(404);
    }

    @Test
    void notFoundQuotesTheUrlAsSentAndCoversUnknownMethods() throws Exception {
        assertThat(get("/api/nope/?x=1").body().get("error").get("message").asString())
                .isEqualTo("Route not found: GET /api/nope/?x=1");
        HttpResponse<String> post = HTTP.send(
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/probe/1"))
                        .POST(HttpRequest.BodyPublishers.noBody())
                        .headers(BodyParsingHttpTest.CSRF) // CSRF comes before routing, as in Node
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(post.statusCode()).isEqualTo(404);
        assertThat(JSON.readTree(post.body()).get("error").get("message").asString())
                .isEqualTo("Route not found: POST /api/probe/1");
    }

    @Test
    void apiExceptionsKeepCodeStatusAndDetailsAndAFiveHundredHidesItsMessage() throws Exception {
        Reply v = get("/api/probe-validation", "x-correlation-id", "abc-123");
        assertThat(v.status()).isEqualTo(400);
        assertThat(v.raw().headers().firstValue("X-Correlation-ID")).hasValue("abc-123");
        assertThat(v.body().toString())
                .isEqualTo(
                        "{\"success\":false,\"error\":{\"message\":\"Validation error\",\"code\":\"VALIDATION_ERROR\","
                                + "\"correlationId\":\"abc-123\",\"details\":{\"email\":\"Valid email is required\"}}}");
        Reply i = get("/api/probe-internal", "x-request-id", "rid-9");
        assertThat(i.status()).isEqualTo(500);
        assertThat(i.body().toString())
                .isEqualTo("{\"success\":false,\"error\":{\"message\":\"An internal server error occurred\","
                        + "\"code\":\"EXTERNAL_SERVICE_ERROR\",\"correlationId\":\"rid-9\"}}");
        Reply bug = get("/api/probe-bug");
        assertThat(bug.status()).isEqualTo(500);
        assertThat(bug.body().get("error").get("message").asString()).isEqualTo("An internal server error occurred");
        assertThat(bug.body().get("error").get("code").asString()).isEqualTo("INTERNAL_SERVER_ERROR");
    }

    @Test
    void rootIsNodesServiceDescriptor() throws Exception {
        Reply r = get("/");
        assertThat(r.status()).isEqualTo(200);
        assertThat(r.body().toString())
                .isEqualTo("{\"service\":\"mallakhamb-api\",\"status\":\"ok\",\"health\":\"/api/health/live\"}");
    }

    @Test
    void sanitizeIsNodes() {
        assertThat(ErrorBody.sanitize("at /srv/app/x.js by a.b@c.de from 10.0.0.1 key " + "ab".repeat(16)))
                .isEqualTo("at [FILE_PATH] by [EMAIL] from [IP] key [TOKEN]");
    }
}
