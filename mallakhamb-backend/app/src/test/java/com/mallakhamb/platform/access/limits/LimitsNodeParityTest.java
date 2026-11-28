package com.mallakhamb.platform.access.limits;

import static org.assertj.core.api.Assertions.assertThat;

import com.mallakhamb.platform.security.NodeCookies;
import com.mallakhamb.platform.security.auth.Principal;
import com.mallakhamb.platform.security.auth.TokenService;
import com.mallakhamb.platform.web.CorrelationIdFilter;
import com.mallakhamb.platform.web.body.BodyParserFilter;
import com.mallakhamb.platform.web.body.V8Json;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.servlet.HandlerMapping;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Node's limiters against {@code contract/limits.json} (security.middleware.js over express-rate-limit 8.7.0,
 * production limits, pinned clock): for every request of every scenario, the same decision, the same RateLimit and
 * Retry-After headers, the same 429 body; and {@code req.ip} as Express derives it.
 */
class LimitsNodeParityTest {

    /** A clock the scenarios move forward. */
    static final class Moving extends Clock {
        long now;

        Moving(long now) {
            this.now = now;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return Instant.ofEpochMilli(now);
        }
    }

    private static final List<String> HEADERS =
            List.of("RateLimit-Policy", "RateLimit-Limit", "RateLimit-Remaining", "RateLimit-Reset", "Retry-After");

    private static JsonNode vectors() throws Exception {
        return JsonMapper.builder()
                .build()
                .readTree(Files.readString(Path.of(System.getProperty("contract.dir"), "limits.json")));
    }

    private static Object js(JsonNode n) {
        return V8Json.parse(n.toString());
    }

    @SuppressWarnings("unchecked")
    private static MockHttpServletRequest request(JsonNode s) {
        MockHttpServletRequest req =
                new MockHttpServletRequest("POST", s.has("url") ? s.get("url").asString() : "/api/x");
        req.setRemoteAddr(s.has("ip") ? s.get("ip").asString() : "203.0.113.7");
        req.setAttribute(
                CorrelationIdFilter.ORIGINAL_URL, s.has("url") ? s.get("url").asString() : "/api/x");
        if (s.has("headers")) {
            s.get("headers")
                    .properties()
                    .forEach(e -> req.addHeader(e.getKey(), e.getValue().asString()));
        }
        req.setAttribute(NodeCookies.ATTRIBUTE, s.has("cookies") ? js(s.get("cookies")) : Map.of());
        if (s.has("body")) {
            req.setAttribute(BodyParserFilter.BODY, js(s.get("body")));
        }
        if (s.has("user")) {
            req.setAttribute(
                    Principal.ATTRIBUTE,
                    new Principal((Map<String, Object>) js(s.get("user")), "coach", null, List.of(), Map.of()));
        }
        if (s.has("route")) {
            req.setAttribute(
                    HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE,
                    "/api" + s.get("route").asString());
        }
        return req;
    }

    private static void assertOutcome(String what, JsonNode expected, boolean allowed, MockHttpServletResponse res)
            throws Exception {
        assertThat(allowed).as(what + " allowed").isEqualTo(expected.has("next"));
        if (!allowed) {
            assertThat(res.getStatus())
                    .as(what)
                    .isEqualTo(expected.get("status").asInt());
            assertThat(res.getContentAsString())
                    .as(what)
                    .isEqualTo(expected.get("body").asString());
        }
        Map<String, String> node = new LinkedHashMap<>();
        expected.get("headers")
                .properties()
                .forEach(e -> node.put(e.getKey(), e.getValue().asString()));
        Map<String, String> java = new LinkedHashMap<>();
        for (String h : HEADERS) {
            if (res.getHeader(h) != null) {
                java.put(h, res.getHeader(h));
            }
        }
        assertThat(java).as(what + " headers").isEqualTo(node);
    }

    @Test
    void everyScenarioCountsAsNodeCounts() throws Exception {
        JsonNode root = vectors();
        for (JsonNode sc : root.get("scenarios")) {
            Moving clock = new Moving(root.get("start").asLong());
            ServletRateLimits limits = new ServletRateLimits(
                    new NodeLimiters("production", true, true, clock),
                    new TokenService(root.get("jwtSecret").asString(), "24h", clock));
            int i = 0;
            for (JsonNode s : sc.get("steps")) {
                String what = sc.get("name").asString() + " step " + i++;
                if (s.has("advance")) {
                    clock.now += s.get("advance").asLong();
                    continue;
                }
                MockHttpServletRequest req = request(s);
                String limiter = s.get("limiter").asString();
                JsonNode outcome = s.get("outcome");
                if (s.has("twice")) {
                    MockHttpServletResponse first = new MockHttpServletResponse();
                    assertOutcome(what + " first", outcome.get(0), limits.allow(limiter, req, first), first);
                    MockHttpServletResponse second = new MockHttpServletResponse();
                    assertOutcome(what + " second", outcome.get(1), limits.allow(limiter, req, second), second);
                    continue;
                }
                MockHttpServletResponse res = new MockHttpServletResponse();
                boolean allowed = limits.allow(limiter, req, res);
                assertOutcome(what, outcome, allowed, res);
                if (s.has("finish")) {
                    res.setStatus(s.get("finish").asInt());
                    limits.finish(req, res);
                }
            }
        }
    }

    @Test
    void reqIpIsExpresssWithOneTrustedProxy() throws Exception {
        for (JsonNode v : vectors().get("ip")) {
            String xff = v.get("xff").isNull() ? null : v.get("xff").asString();
            assertThat(NodeIp.of(v.get("remote").asString(), xff))
                    .as(v.toString())
                    .isEqualTo(v.get("ip").asString());
        }
    }

    @Test
    void switchedOffLimitersLetEverythingThrough() {
        NodeLimiters off = new NodeLimiters("production", false, false, Clock.systemUTC());
        assertThat(off.get("auth")).isNull();
        assertThat(off.get("account.failedLogin")).isNull();
        assertThat(off.get("user@coach.routes")).isNotNull(); // made by the route file itself: always on
        assertThat(off.get("user@walk-in.routes")).isNotNull();
    }
}
