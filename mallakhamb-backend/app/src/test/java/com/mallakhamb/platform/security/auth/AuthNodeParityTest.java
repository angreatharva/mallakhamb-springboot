package com.mallakhamb.platform.security.auth;

import static org.assertj.core.api.Assertions.assertThat;

import com.mallakhamb.platform.access.AccessMatrix;
import com.mallakhamb.platform.access.NodeGuard;
import com.mallakhamb.platform.json.JsJson;
import com.mallakhamb.platform.security.NodeCookies;
import com.mallakhamb.platform.web.CorrelationIdFilter;
import com.mallakhamb.platform.web.body.V8Json;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Authentication against {@code contract/auth.json} (Node's TokenService, cookie.util, authenticate and role
 * guards, pinned clock): the same verify outcome for every token, byte-identical tokens from generate and rotate, the
 * same session cookie chosen, the same answer from authenticate, and the same decision from every guard.
 */
class AuthNodeParityTest {

    private static JsonNode root;

    private static JsonNode vectors() throws Exception {
        if (root == null) {
            root = JsonMapper.builder()
                    .build()
                    .readTree(Files.readString(Path.of(System.getProperty("contract.dir"), "auth.json")));
        }
        return root;
    }

    private static Clock clock() throws Exception {
        return Clock.fixed(Instant.ofEpochMilli(vectors().get("now").asLong()), ZoneOffset.UTC);
    }

    private static TokenService tokens(String expiresIn) throws Exception {
        return new TokenService(vectors().get("jwtSecret").asString(), expiresIn, clock());
    }

    /** A vector's JSON value as JavaScript has it (via V8Json, so numbers are doubles and order is JS order). */
    private static Object js(JsonNode n) {
        return V8Json.parse(n.toString());
    }

    @Test
    void everyTokenVerifiesAsNodeVerifiesIt() throws Exception {
        TokenService svc = tokens("24h");
        for (JsonNode v : vectors().get("verify")) {
            String name = v.get("name").asString();
            if (v.has("message")) {
                try {
                    svc.verify(v.get("token").asString());
                    throw new AssertionError(name + ": verified, Node refused");
                } catch (TokenService.InvalidToken e) {
                    assertThat(e.getMessage())
                            .as(name)
                            .isEqualTo(v.get("message").asString());
                }
            } else {
                assertThat(JsJson.stringify(svc.verify(v.get("token").asString())))
                        .as(name)
                        .isEqualTo(JsJson.stringify(js(v.get("decoded"))));
            }
        }
    }

    @Test
    void generatedTokensAreByteIdentical() throws Exception {
        for (JsonNode v : vectors().get("generate")) {
            JsonNode a = v.get("args");
            JsonNode opts = a.get(3);
            String expected = v.get("token").asString();
            String java;
            try {
                java = tokens(v.get("expiresIn").asString())
                        .generate(
                                a.get(0).asString(),
                                a.get(1).asString(),
                                a.get(2).isNull() ? null : a.get(2).asString(),
                                opts.has("issuedAt") ? opts.get("issuedAt").asLong() : null,
                                opts.has("authTime") ? opts.get("authTime").asLong() : null);
            } catch (IllegalStateException e) {
                java = "throws";
            }
            assertThat(expected.startsWith("throws") ? "throws" : java)
                    .as(v.toString())
                    .isEqualTo(expected.startsWith("throws") ? "throws" : expected);
            if (expected.startsWith("throws")) {
                assertThat(java).isEqualTo("throws");
            }
        }
    }

    @Test
    void rotationIsNodes() throws Exception {
        TokenService svc = tokens("24h");
        for (JsonNode v : vectors().get("rotate")) {
            String java = svc.rotateIfNeeded((Map<?, ?>) js(v.get("decoded")));
            assertThat(java)
                    .as(v.get("decoded").toString())
                    .isEqualTo(v.get("token").isNull() ? null : v.get("token").asString());
        }
    }

    @Test
    void theSessionCookieIsChosenAsCookieUtilChoosesIt() throws Exception {
        for (JsonNode v : vectors().get("cookies")) {
            @SuppressWarnings("unchecked")
            Map<String, Object> cookies = (Map<String, Object>) js(v.get("cookies"));
            JsonNode h = v.get("headers");
            String role = AccessTokens.requestRole(
                    h.has("x-user-type") ? h.get("x-user-type").asString() : null,
                    v.get("url").asString());
            String what = v.toString();
            assertThat(role)
                    .as(what)
                    .isEqualTo(v.get("role").isNull() ? null : v.get("role").asString());
            assertThat(AccessTokens.readAccess(cookies, role))
                    .as(what)
                    .isEqualTo(v.get("access").isNull() ? null : v.get("access").asString());
            assertThat(AccessTokens.readRefresh(cookies, role))
                    .as(what)
                    .isEqualTo(
                            v.get("refresh").isNull() ? null : v.get("refresh").asString());
        }
    }

    /** Node's stub repositories behind its real resolver (contract/auth.js USERS). */
    private static final UserDirectory USERS = (type, id) -> {
        if (!(type instanceof String t)) {
            throw new IllegalArgumentException("toLowerCase of undefined");
        }
        Map<String, Map<String, Object>> admins = new HashMap<>();
        admins.put(
                "64b000000000000000000001", doc("_id", "64b000000000000000000001", "isActive", true, "role", "admin"));
        admins.put("64b00000000000000000000a", doc("_id", "64b00000000000000000000a", "isActive", false));
        admins.put("64b000000000000000000003", doc("_id", "64b000000000000000000003", "role", "superadmin"));
        Map<String, Map<String, Object>> players =
                Map.of("64b000000000000000000002", doc("_id", "64b000000000000000000002"));
        Map<String, Map<String, Object>> repo = switch (t.toLowerCase(java.util.Locale.ROOT)) {
            case "player" -> players;
            case "coach" -> Map.of();
            case "admin", "superadmin" -> admins;
            case "judge" -> throw new IllegalStateException("Judge repository not available in this context");
            default -> throw new IllegalArgumentException("Invalid user type: " + t);
        };
        return id == null ? null : repo.get(String.valueOf(id));
    };

    private static Map<String, Object> doc(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }

    @Test
    void authenticateAnswersAsNodesMiddlewareAnswers() throws Exception {
        Clock clock = clock();
        long now = vectors().get("now").asLong();
        SessionRevocations.Store store = new SessionRevocations.Store() {
            @Override
            public List<Map.Entry<String, Long>> load(long nowMs) {
                return List.of(Map.entry("64b000000000000000000002", now - 50_000)); // the oracle's logout
            }

            @Override
            public void save(String userId, long revokedAtMs, long expiresAtMs) {}
        };
        Authenticator auth = new Authenticator(
                tokens("24h"), new SessionRevocations(store, clock), USERS, List.of(), clock, "production");
        for (JsonNode v : vectors().get("middleware")) {
            String name = v.get("name").asString();
            MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/admin/x");
            req.setAttribute(CorrelationIdFilter.ORIGINAL_URL, "/api/admin/x");
            v.get("headers")
                    .properties()
                    .forEach(e -> req.addHeader(e.getKey(), e.getValue().asString()));
            req.setAttribute(NodeCookies.ATTRIBUTE, js(v.get("cookies")));
            MockHttpServletResponse res = new MockHttpServletResponse();
            List<String> setCookies = new ArrayList<>(); // raw: MockHttpServletResponse re-serializes cookies
            var capture = new jakarta.servlet.http.HttpServletResponseWrapper(res) {
                @Override
                public void addHeader(String header, String value) {
                    if (header.equalsIgnoreCase("Set-Cookie")) {
                        setCookies.add(value);
                    }
                    super.addHeader(header, value);
                }
            };
            JsonNode outcome = v.get("outcome");
            switch (auth.authenticate(req, capture)) {
                case Authenticator.Refused r -> {
                    assertThat(outcome.has("next"))
                            .as(name + ": Java refused, Node let it on")
                            .isFalse();
                    assertThat(r.status())
                            .as(name)
                            .isEqualTo(outcome.get("status").asInt());
                    assertThat(JsJson.stringify(r.body()))
                            .as(name)
                            .isEqualTo(outcome.get("body").asString());
                }
                case Authenticator.Authenticated a -> {
                    assertThat(outcome.has("next"))
                            .as(name + ": Java let it on, Node refused " + outcome)
                            .isTrue();
                    Principal p = a.principal();
                    assertThat(JsJson.stringify(p.user()))
                            .as(name)
                            .isEqualTo(JsJson.stringify(js(outcome.get("user"))));
                    assertThat(p.userType())
                            .as(name)
                            .isEqualTo(outcome.get("userType").asString());
                    assertThat(JsJson.stringify(p.authTime()))
                            .as(name)
                            .isEqualTo(outcome.get("authTime").toString());
                    String newToken = outcome.get("newToken").isNull()
                            ? null
                            : outcome.get("newToken").asString();
                    assertThat(res.getHeader("X-New-Token")).as(name).isEqualTo(newToken);
                    List<String> cookies = new ArrayList<>();
                    for (JsonNode c : outcome.get("cookie")) {
                        JsonNode o = c.get("options");
                        cookies.add(NodeCookies.setCookie(
                                clock,
                                c.get("name").asString(),
                                c.get("value").asString(),
                                new NodeCookies.Options(
                                        o.get("maxAge").asLong(),
                                        o.get("path").asString(),
                                        o.get("httpOnly").asBoolean(),
                                        o.get("secure").asBoolean(),
                                        o.get("sameSite").asString())));
                    }
                    assertThat(setCookies).as(name).isEqualTo(cookies);
                }
            }
        }
    }

    @Test
    void everyGuardDecidesAsNodesGuardDecides() throws Exception {
        Map<String, NodeGuard> guards = Map.of(
                "requireAdmin", NodeGuard.REQUIRE_ADMIN,
                "requireSuperAdmin", NodeGuard.REQUIRE_SUPER_ADMIN,
                "requireCoach", NodeGuard.REQUIRE_COACH,
                "requirePlayer", NodeGuard.REQUIRE_PLAYER,
                "requireJudge", NodeGuard.REQUIRE_JUDGE,
                "requireAdminOrScorer", NodeGuard.REQUIRE_ADMIN_OR_SCORER,
                "requireSequenceManager", NodeGuard.REQUIRE_SEQUENCE_MANAGER,
                "requireJudgeAdminSuperadmin", NodeGuard.REQUIRE_ROLE_JUDGE_ADMIN_SUPERADMIN);
        for (JsonNode v : vectors().get("guards")) {
            Principal p = null;
            if (!v.get("userType").isNull() && !v.get("user").isNull()) {
                @SuppressWarnings("unchecked")
                Map<String, Object> user = (Map<String, Object>) js(v.get("user"));
                List<Map<String, Object>> seats = new ArrayList<>();
                if (v.get("assignments").isArray()) {
                    v.get("assignments")
                            .forEach(a -> seats.add(
                                    Map.of("judgeType", a.get("judgeType").asString())));
                }
                p = new Principal(user, v.get("userType").asString(), null, seats, Map.of());
            }
            AccessMatrix.Refusal r =
                    AccessMatrix.check(guards.get(v.get("guard").asString()), p);
            JsonNode outcome = v.get("outcome");
            String what = v.get("who").asString() + " " + v.get("guard").asString();
            if (outcome.has("next")) {
                assertThat(r).as(what).isNull();
            } else {
                assertThat(r).as(what).isNotNull();
                assertThat(r.status()).as(what).isEqualTo(outcome.get("status").asInt());
                assertThat(JsJson.stringify(r.body()))
                        .as(what)
                        .isEqualTo(outcome.get("body").asString());
            }
        }
    }
}
