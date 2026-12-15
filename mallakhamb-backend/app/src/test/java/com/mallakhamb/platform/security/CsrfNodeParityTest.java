package com.mallakhamb.platform.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.mallakhamb.platform.json.JsJson;
import com.mallakhamb.platform.security.csrf.CsrfFilter;
import com.mallakhamb.platform.security.csrf.CsrfTokens;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Cookies and CSRF against {@code contract/csrf.json} (Node's cookie-parser, Express's res.cookie and
 * csrf.middleware.js): the same {@code req.cookies}, the same Set-Cookie strings, the same token checks, and the
 * same decision (on, or the same 403 body, or the same throw) for every request.
 */
class CsrfNodeParityTest {

    private static JsonNode vectors() throws Exception {
        return JsonMapper.builder()
                .build()
                .readTree(Files.readString(Path.of(System.getProperty("contract.dir"), "csrf.json")));
    }

    private static Clock at(long ms) {
        return Clock.fixed(Instant.ofEpochMilli(ms), ZoneOffset.UTC);
    }

    @Test
    void cookiesAreParsedAsCookieParserParsesThem() throws Exception {
        for (JsonNode v : vectors().get("cookies")) {
            String header = v.get("header").isNull() ? null : v.get("header").asString();
            assertThat(JsJson.stringify(NodeCookies.parse(header)))
                    .as(String.valueOf(header))
                    .isEqualTo(v.get("cookies").asString());
        }
    }

    @Test
    void setCookieStringsAreExpresss() throws Exception {
        JsonNode root = vectors();
        Clock clock = at(root.get("now").asLong());
        for (JsonNode v : root.get("setCookie")) {
            List<String> java = new ArrayList<>(); // the raw strings (MockHttpServletResponse would re-serialize)
            for (JsonNode call : v.get("calls")) {
                String name = call.get(1).asString();
                JsonNode o = call.get(call.size() - 1);
                NodeCookies.Options opts = new NodeCookies.Options(
                        o.has("maxAge") ? o.get("maxAge").asLong() : null,
                        o.has("path") ? o.get("path").asString() : "/",
                        o.has("httpOnly") && o.get("httpOnly").asBoolean(),
                        o.has("secure") && o.get("secure").asBoolean(),
                        o.has("sameSite") ? o.get("sameSite").asString() : null);
                java.add(
                        call.get(0).asString().equals("cookie")
                                ? NodeCookies.setCookie(clock, name, call.get(2).asString(), opts)
                                : NodeCookies.clearCookie(name, opts));
            }
            List<String> node = new ArrayList<>();
            v.get("setCookie").forEach(s -> node.add(s.asString()));
            assertThat(java).as(v.get("calls").toString()).isEqualTo(node);
        }
    }

    @Test
    void tokensAreNodesAndNodesTokensAreValid() throws Exception {
        JsonNode root = vectors();
        JsonNode t = root.get("tokens");
        CsrfTokens tokens = new CsrfTokens(
                root.get("jwtSecret").asString(), at(root.get("now").asLong()));
        assertThat(tokens.verifySigned(t.get("good").asString()))
                .isEqualTo(t.get("goodValid").asBoolean())
                .isTrue();
        assertThat(tokens.verifySigned(t.get("other").asString())).isTrue();
        assertThat(tokens.verifySigned(t.get("expired").asString()))
                .isEqualTo(t.get("expiredValid").asBoolean())
                .isFalse();
        assertThat(tokens.verifySigned(t.get("tampered").asString())).isFalse();
        // one minted here verifies under Node's rules too: same shape, same signature
        String mine = tokens.generate();
        assertThat(mine).matches("[0-9a-f]{64}\\.[0-9a-z]+\\.[A-Za-z0-9_-]{43}");
        assertThat(tokens.verifySigned(mine)).isTrue();
        assertThat(new CsrfTokens(
                                "another-secret-of-thirty-two-characters!",
                                at(root.get("now").asLong()))
                        .verifySigned(t.get("good").asString()))
                .isFalse();
    }

    @Test
    void everyRequestIsDecidedAsNodeDecidesIt() throws Exception {
        JsonNode root = vectors();
        CsrfTokens tokens = new CsrfTokens(
                root.get("jwtSecret").asString(), at(root.get("now").asLong()));
        CookieParserFilter cookies = new CookieParserFilter();
        CsrfFilter csrf = new CsrfFilter(tokens);
        for (JsonNode v : root.get("decisions")) {
            MockHttpServletRequest req =
                    new MockHttpServletRequest(v.get("method").asString(), "/api/x");
            v.get("headers")
                    .properties()
                    .forEach(h -> req.addHeader(h.getKey(), h.getValue().asString()));
            MockHttpServletResponse res = new MockHttpServletResponse();
            MockFilterChain chain = new MockFilterChain();
            JsonNode outcome = v.get("outcome");
            String what = v.get("method").asString() + " " + v.get("headers");
            if (outcome.has("threw")) {
                assertThatThrownBy(() -> cookies.doFilter(req, res, (rq, rs) -> csrf.doFilter(rq, rs, chain)))
                        .as(what)
                        .hasMessage(outcome.get("threw").asString());
                continue;
            }
            cookies.doFilter(req, res, (rq, rs) -> csrf.doFilter(rq, rs, chain));
            if (outcome.has("next")) {
                assertThat(chain.getRequest()).as(what + " passes").isNotNull();
            } else {
                assertThat(chain.getRequest()).as(what + " stops").isNull();
                assertThat(res.getStatus())
                        .as(what)
                        .isEqualTo(outcome.get("status").asInt());
                assertThat(res.getContentAsString())
                        .as(what)
                        .isEqualTo(outcome.get("body").asString());
            }
        }
    }
}
