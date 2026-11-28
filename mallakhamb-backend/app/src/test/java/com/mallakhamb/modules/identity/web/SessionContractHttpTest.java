package com.mallakhamb.modules.identity.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.mallakhamb.testing.PrivateMongod;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoDatabase;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.bson.Document;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code contract/session.json} (tools/node/contract/session.js) against Java: me, set-competition, refresh and logout
 * as browsers with their own cookie jars use them after signing in. Each step is sent as the oracle sent it (the jar
 * built the same way from the replies Java gives) and compared as LoginContractTestBase compares a login.
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "NODE_ENV=production",
            "CORS_ORIGINS=https://app.twinrun.test",
            "CLIENT_URL=https://app.twinrun.test",
            "CSRF_ENABLED=true",
            "RATE_LIMIT_ENABLED=false",
            "ACCOUNT_RATE_LIMIT_ENABLED=false",
            "EMAIL_PROVIDER=none",
            "JWT_SECRET=" + LoginContractTestBase.TWIN_JWT_SECRET,
            "CSRF_SECRET=" + LoginContractTestBase.TWIN_CSRF_SECRET
        })
@Import(LoginContractTestBase.FrozenClock.class)
class SessionContractHttpTest extends LoginContractTestBase {

    private static final int PORT = 27131;
    private static final List<String> COLLECTIONS =
            List.of("admins", "coaches", "players", "judges", "refreshtokens", "sessionrevocations");
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static PrivateMongod mongod;

    @DynamicPropertySource
    static void mongo(DynamicPropertyRegistry registry) throws Exception {
        if (PrivateMongod.binary() != null && mongod == null) {
            mongod = PrivateMongod.start(PORT);
        }
        registry.add("MONGODB_URI", () -> mongod == null ? "mongodb://127.0.0.1:1/" + DB : mongod.uri(DB));
    }

    @Override
    int run() {
        return -1;
    }

    @Override
    String mongoUri() {
        return mongod.uri(DB);
    }

    /** session.js's Jar: name -> value and path; a cleared cookie is dropped; paths honoured when sending. */
    static final class Jar {
        final Map<String, String[]> cookies = new LinkedHashMap<>();

        void take(List<String> setCookies) {
            for (String c : setCookies) {
                String[] parts = c.split(";");
                String pair = parts[0].trim();
                int i = pair.indexOf('=');
                String name = pair.substring(0, i);
                String value = pair.substring(i + 1);
                String path = "/";
                boolean cleared = value.isEmpty();
                for (int k = 1; k < parts.length; k++) {
                    String a = parts[k].trim();
                    if (a.regionMatches(true, 0, "path=", 0, 5)) {
                        path = a.substring(5);
                    } else if (a.regionMatches(true, 0, "expires=", 0, 8)) {
                        long at = ZonedDateTime.parse(a.substring(8), DateTimeFormatter.RFC_1123_DATE_TIME)
                                .toInstant()
                                .toEpochMilli();
                        cleared |= at <= 1000;
                    }
                }
                if (cleared) {
                    cookies.remove(name);
                } else {
                    cookies.put(name, new String[] {value, path});
                }
            }
        }

        String header(String pathname) {
            String bare = pathname.split("\\?", -1)[0];
            List<String> out = new ArrayList<>();
            cookies.forEach((n, c) -> {
                if (c[1].equals("/") || bare.equals(c[1]) || bare.startsWith(c[1] + "/")) {
                    out.add(n + "=" + c[0]);
                }
            });
            return String.join("; ", out);
        }
    }

    @Test
    void javaRunsSessionsAsNode() throws Exception {
        assumeTrue(mongod != null, "no mongod binary (set TWINRUN_MONGOD)");
        JsonNode root = JSON.readTree(Files.readString(Path.of(System.getProperty("contract.dir"), "session.json")));
        String host = root.get("host").asString();
        String origin = root.get("origin").asString();
        try (MongoClient client = MongoClients.create(mongoUri())) {
            MongoDatabase db = client.getDatabase(DB);
            for (String c : COLLECTIONS) {
                db.getCollection(c).deleteMany(new Document());
            }
            for (Map.Entry<String, JsonNode> e : root.get("seed").properties()) {
                db.getCollection(e.getKey()).deleteMany(new Document());
                List<Document> docs = new ArrayList<>();
                e.getValue().forEach(d -> docs.add(Document.parse(d.toString())));
                db.getCollection(e.getKey()).insertMany(docs);
            }
            List<String[]> base =
                    List.of(new String[] {"Host", host}, new String[] {"X-Forwarded-Proto", "https"}, new String[] {
                        "Origin", origin
                    });
            Reply csrfReply = send("GET", "/api/csrf-token", base, new byte[0]);
            String setCsrf = csrfReply.all("Set-Cookie").stream()
                    .filter(c -> c.startsWith("csrf-token="))
                    .findFirst()
                    .orElseThrow();
            String csrfCookie = URLDecoder.decode(
                    setCsrf.substring("csrf-token=".length(), setCsrf.indexOf(';')), StandardCharsets.UTF_8);
            String csrfHeader = JSON.readTree(csrfReply.body()).get("csrfToken").asString();

            Masker masker = new Masker();
            for (Map.Entry<String, JsonNode> s : root.get("seededTokens").properties()) {
                masker.known(s.getValue().asString(), "seed:" + s.getKey());
            }
            Map<String, Jar> jars = new LinkedHashMap<>();
            Map<String, String> tokens = new LinkedHashMap<>();
            java.util.function.Function<String, Jar> jarOf = actor -> jars.computeIfAbsent(actor, a -> {
                Jar j = new Jar();
                j.cookies.put("csrf-token", new String[] {URLEncoder.encode(csrfCookie, StandardCharsets.UTF_8), "/"});
                return j;
            });
            Map<String, List<String>> before = dump(db, COLLECTIONS);
            int compared = 0;
            for (JsonNode step : root.get("steps")) {
                String name = step.get("name").asString();
                Jar jar = jarOf.apply(step.get("actor").asString());
                JsonNode prep = step.get("prep");
                if (prep != null && prep.has("copy")) {
                    jarOf.apply(prep.get("copy").asString()).cookies.forEach((n, c) -> jar.cookies.put(n, c.clone()));
                }
                if (prep != null && prep.has("cookie")) {
                    String n = prep.get("cookie").get(0).asString();
                    String v = prep.get("cookie").get(1).asString();
                    String value;
                    if (v.startsWith("<seed:")) {
                        value = root.get("seededTokens")
                                .get(v.substring(6, v.length() - 1))
                                .asString();
                    } else if (v.startsWith("<cookie:")) {
                        String[] ref = v.substring(8, v.length() - 1).split(":", -1);
                        value = jarOf.apply(ref[0]).cookies.get(ref[1])[0];
                    } else {
                        value = v;
                    }
                    jar.cookies.put(n, new String[] {value, n.startsWith("refresh_token") ? "/api/auth/refresh" : "/"});
                }
                String method = step.get("method").asString();
                String path = step.get("path").asString();
                List<String[]> headers = new ArrayList<>(base);
                headers.add(new String[] {"X-CSRF-Token", csrfHeader});
                String cookie = jar.header(path);
                if (!cookie.isEmpty()) {
                    headers.add(new String[] {"Cookie", cookie});
                }
                if (step.has("userType")) {
                    headers.add(
                            new String[] {"X-User-Type", step.get("userType").asString()});
                }
                if (step.has("bearer")) {
                    headers.add(new String[] {
                        "Authorization",
                        "Bearer " + tokens.get(step.get("bearer").asString())
                    });
                }
                byte[] body = new byte[0];
                if (!method.equals("GET")) {
                    headers.add(new String[] {"Content-Type", "application/json"});
                    body = step.get("request").asString().getBytes(StandardCharsets.UTF_8);
                }
                Reply reply = send(method, path, headers, body);
                List<String> setCookie = reply.all("Set-Cookie");
                jar.take(setCookie);
                if (path.endsWith("/login")) {
                    JsonNode t = JSON.readTree(reply.body()).path("data").path("token");
                    if (t.isString()) {
                        tokens.put(step.get("actor").asString(), t.asString());
                    }
                }
                Map<String, List<String>> after = dump(db, COLLECTIONS);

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
                String text = masker.text(reply.body());

                assertThat(reply.status())
                        .as(name + " status")
                        .isEqualTo(step.get("status").asInt());
                List<String> nodeCookies = new ArrayList<>();
                step.get("setCookie").forEach(v -> nodeCookies.add(v.asString()));
                assertThat(cookies).as(name + " Set-Cookie").isEqualTo(nodeCookies);
                Map<String, String> javaHeaders = new LinkedHashMap<>();
                for (String[] h : reply.headers()) {
                    String k = h[0].toLowerCase(Locale.ROOT);
                    if (k.startsWith("ratelimit") || k.startsWith("retry-after") || k.equals("x-new-token")) {
                        javaHeaders.put(k, h[1]);
                    } else if (k.equals("content-type")) {
                        javaHeaders.put(k, mediaType(h[1]));
                    }
                }
                Map<String, String> nodeHeaders = new LinkedHashMap<>();
                for (Map.Entry<String, JsonNode> h : step.get("headers").properties()) {
                    nodeHeaders.put(
                            h.getKey(),
                            h.getKey().equals("content-type")
                                    ? mediaType(h.getValue().asString())
                                    : h.getValue().asString());
                }
                assertThat(javaHeaders).as(name + " headers").isEqualTo(nodeHeaders);
                assertThat(text).as(name + " body").isEqualTo(step.get("body").asString());
                Map<String, List<String>> nodeDb = new LinkedHashMap<>();
                for (Map.Entry<String, JsonNode> e : step.get("db").properties()) {
                    List<String> docs = new ArrayList<>();
                    e.getValue().forEach(d -> docs.add(JSON.writeValueAsString(JSON.readTree(d.asString()))));
                    nodeDb.put(e.getKey(), docs);
                }
                assertThat(changed).as(name + " database").isEqualTo(nodeDb);
                compared++;
            }
            assertThat(compared).isEqualTo(root.get("steps").size());
        }
    }
}
