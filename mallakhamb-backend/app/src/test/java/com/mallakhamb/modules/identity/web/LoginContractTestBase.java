package com.mallakhamb.modules.identity.web;

import static org.assertj.core.api.Assertions.assertThat;

import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoDatabase;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.bson.Document;
import org.bson.json.JsonMode;
import org.bson.json.JsonWriterSettings;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Replays one run of {@code contract/login.json} (tools/node/contract/login.js: Node's own server in production on a
 * private mongod, frozen clock) against Java and compares every exchange: status, Set-Cookie (refresh tokens by their
 * stored hash), rate-limit headers, Content-Type (parameter whitespace aside: Tomcat drift), body, and the account and
 * refresh-token collections that changed. JWTs are compared byte for byte.
 */
public abstract class LoginContractTestBase {

    protected static final String DB = "twin_test_java_login_e2e";
    public static final String TWIN_JWT_SECRET = "twinrun-only-not-a-secret-0123456789abcdef0123456789abcdef";
    public static final String TWIN_CSRF_SECRET = "twinrun-only-not-a-secret-csrf-0123456789abcdef01234567";
    private static final List<String> COLLECTIONS = List.of("admins", "coaches", "players", "judges", "refreshtokens");
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final JsonWriterSettings EJSON =
            JsonWriterSettings.builder().outputMode(JsonMode.EXTENDED).build();

    static JsonNode contract() {
        try {
            return JSON.readTree(Files.readString(Path.of(System.getProperty("contract.dir"), "login.json")));
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The oracle's frozen clock. */
    public static class FrozenClock {
        @Bean
        @Primary
        Clock frozenClock() {
            return Clock.fixed(Instant.parse(contract().get("clock").asString()), ZoneOffset.UTC);
        }
    }

    @LocalServerPort
    int port;

    protected abstract int run();

    protected abstract String mongoUri();

    record Reply(int status, List<String[]> headers, String body, byte[] bytes) {
        List<String> all(String name) {
            List<String> out = new ArrayList<>();
            for (String[] h : headers) {
                if (h[0].equalsIgnoreCase(name)) {
                    out.add(h[1]);
                }
            }
            return out;
        }
    }

    Reply send(String method, String path, List<String[]> headers, byte[] body) throws IOException {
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
            String head8 = new String(all, StandardCharsets.ISO_8859_1);
            int end = head8.indexOf("\r\n\r\n");
            String[] lines = head8.substring(0, end).split("\r\n", -1);
            List<String[]> hs = new ArrayList<>();
            for (int i = 1; i < lines.length; i++) {
                int c = lines[i].indexOf(':');
                hs.add(new String[] {
                    lines[i].substring(0, c), lines[i].substring(c + 1).trim()
                });
            }
            byte[] rest = java.util.Arrays.copyOfRange(all, end + 4, all.length);
            boolean chunked =
                    hs.stream().anyMatch(h -> h[0].equalsIgnoreCase("Transfer-Encoding") && h[1].contains("chunked"));
            byte[] bytes = chunked ? dechunk(rest) : rest;
            return new Reply(
                    Integer.parseInt(lines[0].split(" ", -1)[1]), hs, new String(bytes, StandardCharsets.UTF_8), bytes);
        }
    }

    private static byte[] dechunk(byte[] b) {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        int i = 0;
        while (true) {
            int nl = i;
            while (b[nl] != '\r') {
                nl++;
            }
            int size = Integer.parseInt(new String(b, i, nl - i, StandardCharsets.ISO_8859_1).trim(), 16);
            if (size == 0) {
                return out.toByteArray();
            }
            out.write(b, nl + 2, size);
            i = nl + 2 + size + 2;
        }
    }

    /** Node's masker (contract/login.js makeMasker), step for step. */
    static final class Masker {
        private final Map<String, String> refresh = new LinkedHashMap<>();
        private final Map<String, String> hashes = new LinkedHashMap<>();
        private final Map<String, String> uuids = new LinkedHashMap<>();
        private final Map<String, String> oids = new LinkedHashMap<>();
        private final Map<String, String> batches = new LinkedHashMap<>();
        /** A recovered six-digit code -> its label, for a reply that shows it once. */
        private final Map<String, String> codes = new LinkedHashMap<>();

        private static String name(Map<String, String> map, String key, String label) {
            return map.computeIfAbsent(key, k -> "<" + label + "#" + (map.size() + 1) + ">");
        }

        private static String replace(String s, Pattern p, Function<Matcher, String> f) {
            Matcher m = p.matcher(s);
            StringBuilder out = new StringBuilder();
            while (m.find()) {
                m.appendReplacement(out, Matcher.quoteReplacement(f.apply(m)));
            }
            m.appendTail(out);
            return out.toString();
        }

        /** A request path with the ids an earlier reply made: {@code <oid#n>} back to the id this run gave. */
        String unmaskPath(String path) {
            return replace(
                    path,
                    Pattern.compile("<oid#(\\d+)>"),
                    m -> oids.entrySet().stream()
                            .filter(e -> e.getValue().equals(m.group()))
                            .map(Map.Entry::getKey)
                            .findFirst()
                            .orElse(m.group()));
        }

        String text(String s) {
            s = s.replaceAll("\\$2[aby]\\$12\\$[./A-Za-z0-9]{53}", "<bcrypt12>");
            s = s.replaceAll("[0-9a-f]{64}\\.[0-9a-z]+\\.[A-Za-z0-9_-]{43}", "<csrf>");
            s = s.replaceAll("\"correlationId\":\"[^\"]*\"", "\"correlationId\":\"<correlation>\"");
            s = s.replaceAll("\"temporaryPassword\":\"[A-Za-z0-9]{10}\"", "\"temporaryPassword\":\"<temp>\"");
            s = s.replaceAll("v1:[A-Za-z0-9+/]+=*:[A-Za-z0-9+/]+=*:[A-Za-z0-9+/]*=*", "<enc v1>");
            // certificate-mail.service.js's batch id: six random bytes in hex
            s = replace(
                    s,
                    Pattern.compile("\"batch\":\"([0-9a-f]{12})\""),
                    m -> "\"batch\":\"" + name(batches, m.group(1), "batch") + "\"");
            s = replace(
                    s,
                    Pattern.compile("\"code\":\"(\\d{6})\""),
                    m -> codes.containsKey(m.group(1)) ? "\"code\":\"<" + codes.get(m.group(1)) + ">\"" : m.group());
            // a recovered code in an email's text (the e2e outbox)
            s = replace(
                    s,
                    Pattern.compile("\\b(\\d{6})\\b"),
                    m -> codes.containsKey(m.group(1)) ? "<" + codes.get(m.group(1)) + ">" : m.group());
            s = replace(s, Pattern.compile("\\b[0-9a-f]{80}\\b"), m -> name(refresh, m.group(), "refresh"));
            s = replace(s, Pattern.compile("\\b[0-9a-f]{64}\\b"), m -> hashes.getOrDefault(m.group(), m.group()));
            s = replace(
                    s,
                    Pattern.compile("\\b[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}\\b"),
                    m -> name(uuids, m.group(), "uuid"));
            s = replace(
                    s,
                    Pattern.compile("\\{\"\\$oid\":\"([0-9a-f]{24})\"\\}"),
                    m -> m.group(1).startsWith("64")
                            ? m.group()
                            : "{\"$oid\":\"" + name(oids, m.group(1), "oid") + "\"}");
            s = replace(
                    s,
                    Pattern.compile("\"([0-9a-f]{24})\""),
                    m -> m.group(1).startsWith("64") || !oids.containsKey(m.group(1))
                            ? m.group()
                            : "\"" + oids.get(m.group(1)) + "\"");
            // an id a reply made, inside a message: "Certificate with id '<id>' not found"
            s = replace(
                    s,
                    Pattern.compile("'([0-9a-f]{24})'"),
                    m -> m.group(1).startsWith("64") || !oids.containsKey(m.group(1))
                            ? m.group()
                            : "'" + oids.get(m.group(1)) + "'");
            s = replace(s, Pattern.compile("eyJ[\\w-]+\\.(eyJ[\\w-]+)\\.[\\w-]+"), m -> {
                try {
                    JsonNode claims = JSON.readTree(
                            new String(java.util.Base64.getUrlDecoder().decode(m.group(1)), StandardCharsets.UTF_8));
                    String userId = claims.path("userId").isString()
                            ? claims.get("userId").asString()
                            : null;
                    if (userId == null || userId.startsWith("64")) {
                        return m.group();
                    }
                    ((tools.jackson.databind.node.ObjectNode) claims).put("userId", name(oids, userId, "oid"));
                    // key=value pairs, no quotes (contract/login.js): the token sits inside JSON strings
                    List<String> pairs = new ArrayList<>();
                    for (Map.Entry<String, JsonNode> e : claims.properties()) {
                        JsonNode v = e.getValue();
                        pairs.add(e.getKey() + "="
                                + (v.isNumber()
                                        ? com.mallakhamb.kernel.number.JsNumber.toString(v.asDouble())
                                        : v.asString()));
                    }
                    return "<jwt " + String.join(",", pairs) + ">";
                } catch (RuntimeException e) {
                    return m.group();
                }
            });
            return s;
        }

        /** A refresh token the oracle seeded (contract/login.js masker.known). */
        /** A stored hash whose input was recovered (a reset code): shown as {@code <sha256(label)>}. */
        void knownHash(String hash, String label, String code) {
            hashes.put(hash, "<sha256(" + label + ")>");
            codes.put(code, label);
        }

        void known(String raw, String label) throws Exception {
            refresh.put(raw, "<" + label + ">");
            hashes.put(
                    HexFormat.of()
                            .formatHex(
                                    MessageDigest.getInstance("SHA-256").digest(raw.getBytes(StandardCharsets.UTF_8))),
                    "<sha256(" + label + ")>");
        }

        void learn(List<String> setCookie) throws Exception {
            Pattern p = Pattern.compile("^refresh_token(?:_[a-z]+)?=([0-9a-f]{80});");
            for (String c : setCookie) {
                Matcher m = p.matcher(c);
                if (m.find()) {
                    String label = name(refresh, m.group(1), "refresh");
                    String hex = HexFormat.of()
                            .formatHex(MessageDigest.getInstance("SHA-256")
                                    .digest(m.group(1).getBytes(StandardCharsets.UTF_8)));
                    hashes.put(hex, "<sha256(" + label.substring(1, label.length() - 1) + ")>");
                }
            }
        }
    }

    private static Map<String, List<String>> dump(MongoDatabase db) {
        return dump(db, COLLECTIONS);
    }

    static Map<String, List<String>> dump(MongoDatabase db, List<String> collections) {
        Map<String, List<String>> out = new LinkedHashMap<>();
        for (String c : collections) {
            List<String> docs = new ArrayList<>();
            for (Document d : db.getCollection(c).find().sort(new Document("_id", 1))) {
                docs.add(JSON.writeValueAsString(JSON.readTree(d.toJson(EJSON))));
            }
            out.put(c, docs);
        }
        return out;
    }

    /** Parameter whitespace and order aside: Tomcat writes {@code charset} last (drift; /metrics' Express order). */
    static String mediaType(String contentType) {
        String[] parts = contentType.toLowerCase(Locale.ROOT).split(";\\s*", -1);
        java.util.Arrays.sort(parts, 1, parts.length);
        return String.join(";", parts);
    }

    void replay() throws Exception {
        JsonNode root = contract();
        JsonNode run = root.get("runs").get(run());
        String host = root.get("host").asString();
        String origin = root.get("origin").asString();
        try (MongoClient client = MongoClients.create(mongoUri())) {
            MongoDatabase db = client.getDatabase(DB);
            for (String c : COLLECTIONS) {
                db.getCollection(c).deleteMany(new Document());
            }
            for (Map.Entry<String, JsonNode> e : run.get("seed").properties()) {
                List<Document> docs = new ArrayList<>();
                e.getValue().forEach(d -> docs.add(Document.parse(d.toString())));
                db.getCollection(e.getKey()).insertMany(docs);
            }
            List<String[]> base =
                    List.of(new String[] {"Host", host}, new String[] {"X-Forwarded-Proto", "https"}, new String[] {
                        "Origin", origin
                    });
            Reply token = send("GET", run.get("csrfRequest").asString(), base, new byte[0]);
            String cookie = token.all("Set-Cookie").stream()
                    .filter(c -> c.startsWith("csrf-token="))
                    .findFirst()
                    .orElseThrow();
            String csrfCookie = URLDecoder.decode(
                    cookie.substring("csrf-token=".length(), cookie.indexOf(';')), StandardCharsets.UTF_8);
            String csrfHeader = JSON.readTree(token.body()).get("csrfToken").asString();

            Masker masker = new Masker();
            Map<String, List<String>> before = dump(db);
            int compared = 0;
            for (JsonNode c : run.get("cases")) {
                String name = c.get("name").asString();
                List<String[]> headers = new ArrayList<>(base);
                headers.add(new String[] {"Content-Type", "application/json"});
                headers.add(new String[] {"X-CSRF-Token", csrfHeader});
                headers.add(new String[] {"Cookie", "csrf-token=" + csrfCookie});
                Reply reply = send(
                        "POST",
                        c.get("path").asString(),
                        headers,
                        c.get("request").asString().getBytes(StandardCharsets.UTF_8));
                Map<String, List<String>> after = dump(db);

                List<String> setCookie = reply.all("Set-Cookie");
                masker.learn(setCookie);
                Map<String, List<String>> changed = new LinkedHashMap<>();
                for (String coll : COLLECTIONS) {
                    if (!after.get(coll).equals(before.get(coll))) {
                        changed.put(
                                coll, after.get(coll).stream().map(masker::text).toList());
                    }
                }
                before = after;
                List<String> cookies = setCookie.stream().map(masker::text).toList();
                String body = masker.text(reply.body());

                assertThat(reply.status())
                        .as(name + " status")
                        .isEqualTo(c.get("status").asInt());
                List<String> nodeCookies = new ArrayList<>();
                c.get("setCookie").forEach(v -> nodeCookies.add(v.asString()));
                assertThat(cookies).as(name + " Set-Cookie").isEqualTo(nodeCookies);
                Map<String, String> javaHeaders = new LinkedHashMap<>();
                for (String[] h : reply.headers()) {
                    String k = h[0].toLowerCase(Locale.ROOT);
                    if (k.startsWith("ratelimit") || k.startsWith("retry-after")) {
                        javaHeaders.put(k, h[1]);
                    } else if (k.equals("content-type")) {
                        javaHeaders.put(k, mediaType(h[1]));
                    }
                }
                Map<String, String> nodeHeaders = new LinkedHashMap<>();
                for (Map.Entry<String, JsonNode> h : c.get("headers").properties()) {
                    nodeHeaders.put(
                            h.getKey(),
                            h.getKey().equals("content-type")
                                    ? mediaType(h.getValue().asString())
                                    : h.getValue().asString());
                }
                assertThat(javaHeaders).as(name + " headers").isEqualTo(nodeHeaders);
                assertThat(body).as(name + " body").isEqualTo(c.get("body").asString());
                Map<String, List<String>> nodeDb = new LinkedHashMap<>();
                for (Map.Entry<String, JsonNode> e : c.get("db").properties()) {
                    List<String> docs = new ArrayList<>();
                    e.getValue().forEach(d -> docs.add(JSON.writeValueAsString(JSON.readTree(d.asString()))));
                    nodeDb.put(e.getKey(), docs);
                }
                assertThat(changed).as(name + " database").isEqualTo(nodeDb);
                compared++;
            }
            assertThat(compared).isEqualTo(run.get("cases").size());
        }
    }
}
