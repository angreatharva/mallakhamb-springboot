package com.mallakhamb.platform.web.edge;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The edge layers in production mode (as Node was when {@code contract/cases.json} was captured) against Node's
 * recorded exchanges, replayed over a raw socket so every request header (Host included) is sent as Node got it:
 * the same status, the same header names in the same order, the same values (volatile ones by their class), and the
 * same body.
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "NODE_ENV=production",
            "CORS_ORIGINS=https://app.twinrun.test",
            "EMAIL_PROVIDER=none",
            "MONGODB_URI=mongodb://127.0.0.1:27120/twin_test_edge_e2e",
            "RATE_LIMIT_ENABLED=false" // as contract/capture.js ran Node
        })
@org.springframework.context.annotation.Import({EdgeContractHttpTest.Probes.class, EdgeContractHttpTest.Accounts.class})
class EdgeContractHttpTest {

    /** Routes at the paths of Node's recorded auth cases, guarded as Node guards them (route-security.json). */
    @com.mallakhamb.platform.web.ApiController
    static class Probes {
        @org.springframework.web.bind.annotation.GetMapping("/coaches/profile")
        @com.mallakhamb.platform.access.Requires(com.mallakhamb.platform.access.Capability.COACH)
        java.util.Map<String, Object> coachProfile() {
            return java.util.Map.of("success", true);
        }

        @org.springframework.web.bind.annotation.GetMapping("/coaches/paper-form/form")
        @com.mallakhamb.platform.access.Requires(com.mallakhamb.platform.access.Capability.COACH)
        java.util.Map<String, Object> paperForm() {
            return java.util.Map.of("success", true);
        }

        @org.springframework.web.bind.annotation.GetMapping("/admin/dashboard")
        @com.mallakhamb.platform.access.Requires(com.mallakhamb.platform.access.Capability.ADMIN)
        java.util.Map<String, Object> adminDashboard() {
            return java.util.Map.of("success", true);
        }

        @org.springframework.web.bind.annotation.GetMapping("/superadmin/dashboard")
        @com.mallakhamb.platform.access.Requires(com.mallakhamb.platform.access.Capability.SUPERADMIN)
        java.util.Map<String, Object> superadminDashboard() {
            return java.util.Map.of("success", true);
        }
    }

    static final String COACH_ID = "64b0000000000000000000cc";
    static final String ADMIN_ID = "64b0000000000000000000ad";

    /** One coach account, in place of the identity module's stores. */
    @org.springframework.boot.test.context.TestConfiguration
    static class Accounts {
        @org.springframework.context.annotation.Bean
        @org.springframework.context.annotation.Primary
        com.mallakhamb.platform.security.auth.UserDirectory testAccounts() {
            return (type, id) -> {
                if ("coach".equals(type) && COACH_ID.equals(id)) {
                    return new java.util.LinkedHashMap<>(java.util.Map.of("_id", COACH_ID));
                }
                if ("admin".equals(type) && ADMIN_ID.equals(id)) {
                    return new java.util.LinkedHashMap<>(
                            java.util.Map.of("_id", ADMIN_ID, "role", "admin", "competitions", java.util.List.of()));
                }
                return null;
            };
        }
    }

    @org.springframework.beans.factory.annotation.Autowired
    com.mallakhamb.platform.security.auth.TokenService tokenService;

    private static final JsonMapper JSON = JsonMapper.builder().build();
    /** Hop-by-hop and framing headers the capture does not keep; Node sends Connection/Keep-Alive, Tomcat may not. */
    private static final Set<String> FRAMING =
            Set.of("content-length", "transfer-encoding", "connection", "keep-alive");

    private static final Pattern NONCE = Pattern.compile("'nonce-[A-Za-z0-9+/]{22}=='");
    private static final Pattern ETAG = Pattern.compile("^W/\"[0-9a-f]+-[A-Za-z0-9+/]{27}\"$");
    private static final Pattern CORRELATION = Pattern.compile("^\\d{13}-[0-9a-f]{16}$");
    private static final Pattern BODY_CORRELATION = Pattern.compile("\"correlationId\":\"\\d{13}-[0-9a-f]{16}\"");
    private static final Pattern CSRF_TOKEN = Pattern.compile("[0-9a-f]{64}\\.[0-9a-z]+\\.[A-Za-z0-9_-]{43}");
    private static final Pattern COOKIE_DATE =
            Pattern.compile("Expires=[A-Z][a-z]{2}, \\d{2} [A-Z][a-z]{2} \\d{4} \\d{2}:\\d{2}:\\d{2} GMT");
    private static final Pattern HTTP_DATE =
            Pattern.compile("^[A-Z][a-z]{2}, \\d{2} [A-Z][a-z]{2} \\d{4} \\d{2}:\\d{2}:\\d{2} GMT$");

    @LocalServerPort
    int port;

    @SuppressWarnings("ArrayRecordComponent") // a test's raw reply, never compared as a record
    record Reply(int status, List<String[]> headers, byte[] body) {}

    private Reply send(String method, String path, List<String[]> headers, byte[] body) throws IOException {
        try (Socket s = new Socket(InetAddress.getLoopbackAddress(), port)) {
            OutputStream out = s.getOutputStream();
            StringBuilder head = new StringBuilder(method + " " + path + " HTTP/1.1\r\n");
            for (String[] h : headers) {
                head.append(h[0]).append(": ").append(h[1]).append("\r\n");
            }
            if (body.length > 0) {
                head.append("Content-Length: ").append(body.length).append("\r\n");
            }
            head.append("Connection: close\r\n\r\n");
            out.write(head.toString().getBytes(StandardCharsets.ISO_8859_1));
            out.write(body);
            out.flush();
            byte[] all = s.getInputStream().readAllBytes();
            return parse(all);
        }
    }

    private static Reply parse(byte[] all) throws IOException {
        String text = new String(all, StandardCharsets.ISO_8859_1);
        int end = text.indexOf("\r\n\r\n");
        String[] lines = text.substring(0, end).split("\r\n", -1);
        int status = Integer.parseInt(lines[0].split(" ", -1)[1]);
        List<String[]> headers = new ArrayList<>();
        boolean chunked = false;
        for (int i = 1; i < lines.length; i++) {
            int colon = lines[i].indexOf(':');
            String name = lines[i].substring(0, colon);
            String value = lines[i].substring(colon + 1).strip();
            headers.add(new String[] {name, value});
            chunked |= name.equalsIgnoreCase("Transfer-Encoding") && value.equalsIgnoreCase("chunked");
        }
        byte[] rest = java.util.Arrays.copyOfRange(all, end + 4, all.length);
        return new Reply(status, headers, chunked ? dechunk(rest) : rest);
    }

    private static byte[] dechunk(byte[] in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        InputStream s = new java.io.ByteArrayInputStream(in);
        while (true) {
            StringBuilder size = new StringBuilder();
            int c;
            while ((c = s.read()) != '\r') {
                size.append((char) c);
            }
            s.read();
            int n = Integer.parseInt(size.toString().strip(), 16);
            if (n == 0) {
                return out.toByteArray();
            }
            out.write(s.readNBytes(n));
            s.read();
            s.read();
        }
    }

    private static JsonNode contractCase(String id) throws IOException {
        JsonNode cases = JSON.readTree(Files.readString(Path.of(System.getProperty("contract.dir"), "cases.json")));
        for (JsonNode c : cases.get("cases")) {
            if (c.get("id").asString().equals(id)) {
                return c;
            }
        }
        throw new AssertionError("no contract case " + id);
    }

    /** Java's value as the capture would have recorded it: volatile parts replaced by their class. */
    private static String mask(String name, String value) {
        String n = name.toLowerCase(Locale.ROOT);
        if (n.equals("content-security-policy")) {
            return NONCE.matcher(value).replaceAll("'nonce-<nonce>'");
        }
        if (n.equals("etag") && ETAG.matcher(value).matches()) {
            return "W/\"<etag>\"";
        }
        if (n.equals("x-correlation-id") && CORRELATION.matcher(value).matches()) {
            return "<correlation>";
        }
        if (n.equals("date") && HTTP_DATE.matcher(value).matches()) {
            return "<httpdate>";
        }
        if (n.equals("set-cookie")) {
            return COOKIE_DATE
                    .matcher(CSRF_TOKEN.matcher(value).replaceAll("<csrf>"))
                    .replaceAll("Expires=<httpdate>");
        }
        if (n.equals("content-type")) {
            return value.replaceAll("[ \\t]*;[ \\t]*", "; "); // Tomcat drops the space (drift, K52)
        }
        return value;
    }

    private void assertMatchesNode(String id) throws IOException {
        JsonNode c = contractCase(id);
        JsonNode req = c.get("request");
        List<String[]> headers = new ArrayList<>();
        boolean admin = false;
        for (JsonNode h : req.get("headers")) {
            admin |= h.get(0).asString().equalsIgnoreCase("X-User-Type")
                    && h.get(1).asString().equals("admin");
        }
        // Node's session tokens were masked as <jwt>: one of ours for an account the test directory knows
        String jwt = admin
                ? tokenService.generate(ADMIN_ID, "admin", null, null, null)
                : tokenService.generate(COACH_ID, "coach", null, null, null);
        req.get("headers")
                .forEach(h -> headers.add(
                        new String[] {h.get(0).asString(), h.get(1).asString().replace("<jwt>", jwt)}));
        JsonNode sentBody = req.get("body");
        byte[] body = sentBody == null || sentBody.isNull()
                ? new byte[0]
                : sentBody.has("text")
                        ? sentBody.get("text").asString().getBytes(StandardCharsets.UTF_8)
                        : sentBody.has("json")
                                ? sentBody.get("json").toString().getBytes(StandardCharsets.UTF_8)
                                : new byte[0];
        Reply r = send(req.get("method").asString(), req.get("path").asString(), headers, body);

        JsonNode res = c.get("response");
        assertThat(r.status()).as(id + " status").isEqualTo(res.get("status").asInt());
        List<String> nodeHeaders = new ArrayList<>();
        res.get("headers")
                .forEach(h ->
                        nodeHeaders.add(h.get(0).asString() + ": " + h.get(1).asString()));
        List<String> javaHeaders = new ArrayList<>();
        for (String[] h : r.headers()) {
            if (!FRAMING.contains(h[0].toLowerCase(Locale.ROOT))) {
                javaHeaders.add(h[0] + ": " + mask(h[0], h[1]));
            }
        }
        // Tomcat writes Content-Type after every header the application set; Express where res.send set it (drift,
        // K53). Its value is compared; its place is not.
        assertThat(contentType(javaHeaders)).as(id + " content-type").isEqualTo(contentType(nodeHeaders));
        assertThat(withoutContentType(javaHeaders)).as(id + " headers").isEqualTo(withoutContentType(nodeHeaders));
        JsonNode nodeBody = res.get("body");
        if (nodeBody == null || nodeBody.isNull()) {
            assertThat(r.body()).as(id + " body").isEmpty();
        } else if (nodeBody.has("json")) {
            String text = CSRF_TOKEN
                    .matcher(new String(r.body(), StandardCharsets.UTF_8))
                    .replaceAll("<csrf>");
            assertThat(BODY_CORRELATION.matcher(text).replaceAll("\"correlationId\":\"<correlation>\""))
                    .as(id + " body")
                    .isEqualTo(nodeBody.get("json").toString());
        } else {
            assertThat(new String(r.body(), StandardCharsets.UTF_8))
                    .as(id + " body")
                    .isEqualTo(nodeBody.get("text").asString());
        }
    }

    private static List<String> contentType(List<String> headers) {
        return headers.stream().filter(h -> h.startsWith("Content-Type: ")).toList();
    }

    private static List<String> withoutContentType(List<String> headers) {
        return headers.stream().filter(h -> !h.startsWith("Content-Type: ")).toList();
    }

    @Test
    void anUnknownRouteCarriesNodesWholeHeaderSet() throws IOException {
        assertMatchesNode("not-found");
    }

    @Test
    void plainHttpIsRedirectedAsNodeRedirects() throws IOException {
        assertMatchesNode("http-redirect");
    }

    /**
     * Node's bad-host case ({@code Host: evil.twinrun.test/x}) never reaches Java: Tomcat refuses a Host that is not
     * a host name with its own 400 before any filter runs (drift, K53). The backstop's BAD_HOST answer stays for what
     * Tomcat lets through and the pattern refuses.
     */
    @Test
    void aHostThatIsNotAHostNameIsRefusedByTomcatItself() throws IOException {
        Reply r = send(
                "GET",
                "/api/health/live",
                List.<String[]>of(new String[] {"Host", "evil.twinrun.test/x"}),
                new byte[0]);
        assertThat(r.status()).isEqualTo(400);
        Reply underscore =
                send("GET", "/api/health/live", List.<String[]>of(new String[] {"Host", "a_b.test"}), new byte[0]);
        assertThat(underscore.status()).isEqualTo(400);
    }

    @Test
    void corsPreflightsAndRefusalsAreNodes() throws IOException {
        assertMatchesNode("cors-preflight");
        assertMatchesNode("cors-preflight-denied");
        assertMatchesNode("cors-denied");
    }

    @Test
    void routeGuardsRefuseAsNodesDo() throws IOException {
        assertMatchesNode("unauthenticated");
        assertMatchesNode("superadmin-after-logout");
        assertMatchesNode("forbidden");
        assertMatchesNode("no-competition"); // authenticate > requireAdmin > validateCompetitionContext
    }

    /** coach.routes.js gates paper-form before authenticate: off, it is a 404 even with no session. */
    @Test
    void aFeatureGateAnswersBeforeAuthentication() throws IOException {
        Reply r = send(
                "GET",
                "/api/coaches/paper-form/form",
                List.<String[]>of(
                        new String[] {"Host", "api.twinrun.test"}, new String[] {"X-Forwarded-Proto", "https"}),
                new byte[0]);
        assertThat(r.status()).isEqualTo(404);
        assertThat(new String(r.body(), StandardCharsets.UTF_8))
                .isEqualTo("{\"success\":false,\"message\":\"Not found\"}");
    }

    @Test
    void csrfTokensAndRefusalsAreNodes() throws IOException {
        assertMatchesNode("csrf-token");
        assertMatchesNode("csrf-missing");
        assertMatchesNode("csrf-invalid");
    }

    @Test
    void bodyParserRefusalsSitInsideTheEdge() throws IOException {
        assertMatchesNode("bad-json");
    }
}
