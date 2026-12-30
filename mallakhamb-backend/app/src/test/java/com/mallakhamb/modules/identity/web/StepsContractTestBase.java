package com.mallakhamb.modules.identity.web;

import static org.assertj.core.api.Assertions.assertThat;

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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * A browser-steps contract (tools/node/contract/browser-steps.js: session.json, register.json) replayed against Java:
 * each step sent as the oracle sent it, from cookie jars built the same way from Java's replies, and compared as
 * LoginContractTestBase compares a login.
 */
public abstract class StepsContractTestBase extends LoginContractTestBase {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static JsonNode sortKeysUnder(JsonNode value, List<String> names) {
        if (value.isArray()) {
            tools.jackson.databind.node.ArrayNode out = JSON.createArrayNode();
            value.forEach(v -> out.add(sortKeysUnder(v, names)));
            return out;
        }
        if (!value.isObject()) {
            return value;
        }
        tools.jackson.databind.node.ObjectNode out = JSON.createObjectNode();
        for (Map.Entry<String, JsonNode> e : value.properties()) {
            JsonNode inner = sortKeysUnder(e.getValue(), names);
            if (names.contains(e.getKey()) && inner.isObject()) {
                tools.jackson.databind.node.ObjectNode sorted = JSON.createObjectNode();
                new java.util.TreeMap<String, JsonNode>(inner.properties().stream()
                                .collect(java.util.stream.Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue)))
                        .forEach(sorted::set);
                inner = sorted;
            }
            out.set(e.getKey(), inner);
        }
        return out;
    }

    @Override
    protected int run() {
        return -1;
    }

    private static final java.util.regex.Pattern COMMENT = java.util.regex.Pattern.compile("^# (?:HELP|TYPE) (\\S+).*");
    private static final java.util.regex.Pattern SAMPLE =
            java.util.regex.Pattern.compile("^([a-zA-Z_:][a-zA-Z0-9_:]*)(?:\\{(.*)\\})? (\\S+)$");

    /** tools/node/lib/metrics-text.js normalizeMetrics, step for step. */
    static String metricsText(String body) {
        List<String> out = new ArrayList<>();
        for (String line : body.split("\n", -1)) {
            var comment = COMMENT.matcher(line);
            var sample = SAMPLE.matcher(line);
            boolean isComment = comment.matches();
            if (!isComment && !sample.matches()) {
                continue;
            }
            String name = isComment ? comment.group(1) : sample.group(1);
            if (name.startsWith("process_") || name.startsWith("nodejs_") || name.startsWith("jvm_")) {
                continue;
            }
            if (isComment) {
                out.add(line);
                continue;
            }
            List<String> labels = new ArrayList<>(
                    sample.group(2) == null
                            ? List.of()
                            : List.of(sample.group(2).split(",(?=[a-z_]+=\")", -1)));
            java.util.Collections.sort(labels);
            if (name.equals("app_info")) {
                labels.replaceAll(l -> l.replaceFirst("^(version|node)=\".*\"$", "$1=\"<v>\""));
            }
            boolean timed = name.endsWith("_sum")
                    || name.startsWith("mongodb_driver_pool_")
                    || (name.endsWith("_bucket") && !labels.contains("le=\"+Inf\""));
            out.add(name + (labels.isEmpty() ? "" : "{" + String.join(",", labels) + "}") + " "
                    + (timed ? "<n>" : sample.group(3)));
        }
        java.util.Collections.sort(out);
        return String.join("\n", out);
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

    /**
     * Per collection, fields an upsert's base document takes in an order mongod does not fix (browser-steps.js
     * {@code unorderedFields}): put back in this order in the slots they hold; every other key stays exact.
     */
    protected Map<String, List<String>> unorderedFields() {
        return Map.of();
    }

    /**
     * Collections whose documents Node inserts in an order it does not fix (browser-steps.js {@code unorderedDocs}):
     * sorted by their content without the leading {@code _id}.
     */
    protected List<String> unorderedDocs() {
        return List.of();
    }

    private static final java.util.regex.Pattern LEADING_ID =
            java.util.regex.Pattern.compile("^\\{\"_id\":\\{\"\\$oid\":\"[0-9a-f]{24}\"\\},");

    /** A collection holding stored PDFs (browser-steps.js maskPdfs): shown as <pdf SHA> or <generated pdf>. */
    protected boolean maskPdfs() {
        return false;
    }

    private static final java.util.regex.Pattern PDF_FIELD = java.util.regex.Pattern.compile(
            "\"pdf\":\\{\"\\$binary\":\\{\"base64\":\"([^\"]*)\",\"subType\":\"00\"\\}\\}");

    static String sha256(byte[] bytes) {
        try {
            return java.util.HexFormat.of()
                    .formatHex(
                            java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String maskPdf(String doc) {
        java.util.regex.Matcher m = PDF_FIELD.matcher(doc);
        if (!m.find()) {
            return doc;
        }
        String sha = sha256(java.util.Base64.getDecoder().decode(m.group(1)));
        String shown =
                doc.contains("\"sha256\":\"" + sha + "\"") ? "<pdf " + sha.substring(0, 16) + ">" : "<generated pdf>";
        return doc.substring(0, m.start()) + "\"pdf\":\"" + shown + "\"" + doc.substring(m.end());
    }

    private Map<String, List<String>> settle(Map<String, List<String>> dump) {
        Map<String, List<String>> out = new LinkedHashMap<>(dump);
        if (maskPdfs()) {
            out.replaceAll((c, docs) ->
                    docs.stream().map(StepsContractTestBase::maskPdf).toList());
        }
        for (String c : unorderedDocs()) {
            List<String> docs = out.get(c);
            if (docs != null) {
                List<String> sorted = new ArrayList<>(docs);
                sorted.sort(java.util.Comparator.comparing(
                        (String d) -> LEADING_ID.matcher(d).replaceFirst("")));
                out.put(c, sorted);
            }
        }
        for (Map.Entry<String, List<String>> e : unorderedFields().entrySet()) {
            List<String> docs = out.get(e.getKey());
            if (docs == null) {
                continue;
            }
            List<String> settled = new ArrayList<>();
            for (String d : docs) {
                tools.jackson.databind.node.ObjectNode doc = (tools.jackson.databind.node.ObjectNode) JSON.readTree(d);
                List<String> names = new ArrayList<>(doc.propertyNames());
                List<String> held =
                        e.getValue().stream().filter(names::contains).toList();
                tools.jackson.databind.node.ObjectNode re = JSON.createObjectNode();
                int i = 0;
                for (String k : names) {
                    String key = e.getValue().contains(k) ? held.get(i++) : k;
                    re.set(key, doc.get(key));
                }
                settled.add(JSON.writeValueAsString(re));
            }
            out.put(e.getKey(), settled);
        }
        return out;
    }

    protected void replaySteps(String file, List<String> collections) throws Exception {
        JsonNode root = JSON.readTree(Files.readString(Path.of(System.getProperty("contract.dir"), file)));
        String host = root.get("host").asString();
        String origin = root.get("origin").asString();
        try (MongoClient client = MongoClients.create(mongoUri())) {
            MongoDatabase db = client.getDatabase(DB);
            for (String c : collections) {
                db.getCollection(c).deleteMany(new Document());
            }
            // Node's indexes (its migrations' too), when the recording has them: an unsorted read follows the plan
            if (root.has("indexes")) {
                for (Map.Entry<String, JsonNode> e : root.get("indexes").properties()) {
                    List<Document> specs = new ArrayList<>();
                    e.getValue().forEach(i -> specs.add(Document.parse(i.toString())));
                    if (!specs.isEmpty()) { // a collection only the run creates (e2e_outbox) has none
                        db.runCommand(new Document("createIndexes", e.getKey()).append("indexes", specs));
                    }
                }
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
            Map<String, List<String>> before = settle(dump(db, collections));
            Map<String, Map<String, String>> otps = new LinkedHashMap<>();
            learnCodes(before, otps, masker);
            int compared = 0;
            Map<String, Sock> sockets = new java.util.TreeMap<>();
            for (JsonNode step : root.get("steps")) {
                String name = step.get("name").asString();
                if (step.has("socket")) {
                    Jar sjar = jarOf.apply(step.path("actor").asString("anon"));
                    JsonNode result = socketStep(step, sjar, tokens, sockets, origin);
                    assertThat(normalize(result == null ? JSON.nullNode() : result))
                            .as(name + " result")
                            .isEqualTo(normalize(step.get("result")));
                    compareFrames(name, step.get("frames"), sockets, masker);
                    if ("disconnect".equals(step.get("socket").asString())) {
                        sockets.remove(step.get("as").asString());
                    }
                    Map<String, List<String>> safter = settle(dump(db, collections));
                    Map<String, List<String>> schanged = new LinkedHashMap<>();
                    for (String coll : collections) {
                        if (!safter.get(coll).equals(before.get(coll))) {
                            schanged.put(
                                    coll,
                                    safter.get(coll).stream().map(masker::text).toList());
                        }
                    }
                    before = safter;
                    Map<String, List<String>> snode = new LinkedHashMap<>();
                    for (Map.Entry<String, JsonNode> e : step.get("db").properties()) {
                        List<String> docs = new ArrayList<>();
                        e.getValue().forEach(d -> docs.add(JSON.writeValueAsString(JSON.readTree(d.asString()))));
                        snode.put(e.getKey(), docs);
                    }
                    assertThat(schanged).as(name + " database").isEqualTo(snode);
                    compared++;
                    continue;
                }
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
                String path = masker.unmaskPath(step.get("path").asString());
                List<String[]> headers = new ArrayList<>(base);
                // browser-steps.js server: another server calls, with no cookies and no CSRF token
                boolean server = step.path("server").asBoolean(false);
                if (!server) {
                    headers.add(new String[] {"X-CSRF-Token", csrfHeader});
                }
                String cookie = jar.header(path);
                if (!server && !cookie.isEmpty()) {
                    headers.add(new String[] {"Cookie", cookie});
                }
                if (step.has("userType")) {
                    headers.add(
                            new String[] {"X-User-Type", step.get("userType").asString()});
                }
                if (step.has("sendHeaders")) {
                    step.get("sendHeaders").properties().forEach(h -> {
                        // as fetch: a header given by the step replaces the default
                        headers.removeIf(x -> x[0].equalsIgnoreCase(h.getKey()));
                        headers.add(new String[] {h.getKey(), h.getValue().asString()});
                    });
                }
                if (step.has("bearer")) {
                    headers.add(new String[] {
                        "Authorization",
                        "Bearer " + tokens.get(step.get("bearer").asString())
                    });
                }
                byte[] body = new byte[0];
                if (!method.equals("GET") && step.has("raw")) {
                    headers.add(new String[] {
                        "Content-Type", step.get("raw").get("type").asString()
                    });
                    body = rawBytes(step.get("raw"));
                    if (body.length == 0) {
                        headers.add(new String[] {"Content-Length", "0"}); // as fetch sends an empty body
                    }
                } else if (!method.equals("GET")) {
                    headers.add(new String[] {"Content-Type", "application/json"});
                    body = withCodes(step.get("request").asString(), otps).getBytes(StandardCharsets.UTF_8);
                }
                Reply reply = send(method, path, headers, body);
                if (step.has("settleMs")) {
                    // browser-steps.js settleMs: a reply that starts background work (a nudged reconcile): wait for it
                    Thread.sleep(step.get("settleMs").asLong());
                }
                List<String> setCookie = reply.all("Set-Cookie");
                jar.take(setCookie);
                if (path.endsWith("/login")) {
                    JsonNode t = JSON.readTree(reply.body()).path("data").path("token");
                    if (t.isString()) {
                        tokens.put(step.get("actor").asString(), t.asString());
                    }
                }
                Map<String, List<String>> after = settle(dump(db, collections));
                learnCodes(after, otps, masker);

                masker.learn(setCookie);
                Map<String, List<String>> changed = new LinkedHashMap<>();
                for (String coll : collections) {
                    if (!after.get(coll).equals(before.get(coll))) {
                        changed.put(
                                coll, after.get(coll).stream().map(masker::text).toList());
                    }
                }
                before = after;
                List<String> cookies = setCookie.stream().map(masker::text).toList();
                String text = masker.text(reply.body());
                if (step.path("metrics").asBoolean(false)) {
                    text = metricsText(text);
                }
                if (step.has("maskNumbers")) {
                    for (JsonNode k : step.get("maskNumbers")) {
                        String key = java.util.regex.Pattern.quote(k.asString());
                        text = text.replaceAll(
                                "\"" + key + "\":(?:-?[0-9.e+]+|\"[0-9a-f]{32}\")", "\"" + k.asString() + "\":\"<n>\"");
                    }
                }
                if (step.has("sortKeys")) {
                    // browser-steps.js sortKeys: the named objects' keys in alphabetical order
                    List<String> names = new ArrayList<>();
                    step.get("sortKeys").forEach(k -> names.add(k.asString()));
                    text = JSON.writeValueAsString(sortKeysUnder(JSON.readTree(text), names));
                }
                if (step.has("settleTies")) {
                    // browser-steps.js settleTies: neighbours with the same sort value in _id order
                    tools.jackson.databind.node.ObjectNode parsed =
                            (tools.jackson.databind.node.ObjectNode) JSON.readTree(text);
                    tools.jackson.databind.node.ArrayNode list =
                            (tools.jackson.databind.node.ArrayNode) parsed.get("data");
                    String key = step.get("settleTies").asString();
                    for (int i = 1; i < list.size(); i++) {
                        for (int j = i;
                                j > 0
                                        && !list.get(j).path(key).asString("").isEmpty()
                                        && list.get(j)
                                                .get(key)
                                                .equals(list.get(j - 1).get(key))
                                        && list.get(j)
                                                        .get("_id")
                                                        .asString()
                                                        .compareTo(list.get(j - 1)
                                                                .get("_id")
                                                                .asString())
                                                < 0;
                                j--) {
                            var previous = list.get(j - 1);
                            list.set(j - 1, list.get(j));
                            list.set(j, previous);
                        }
                    }
                    text = JSON.writeValueAsString(parsed);
                }
                if (step.has("settleData")) {
                    // browser-steps.js settleData: an upsert's identity fields in the oracle's order, in the slots they
                    // hold
                    tools.jackson.databind.node.ObjectNode parsed =
                            (tools.jackson.databind.node.ObjectNode) JSON.readTree(text);
                    if (parsed.get("data") instanceof tools.jackson.databind.node.ObjectNode data) {
                        List<String> keys = new ArrayList<>();
                        step.get("settleData").forEach(k -> keys.add(k.asString()));
                        List<String> names = new ArrayList<>(data.propertyNames());
                        List<String> held =
                                keys.stream().filter(names::contains).toList();
                        tools.jackson.databind.node.ObjectNode re = JSON.createObjectNode();
                        int i = 0;
                        for (String k : names) {
                            String key = keys.contains(k) ? held.get(i++) : k;
                            re.set(key, data.get(key));
                        }
                        parsed.set("data", re);
                    }
                    text = JSON.writeValueAsString(parsed);
                }

                Map<String, List<String>> nodeDb = new LinkedHashMap<>();
                for (Map.Entry<String, JsonNode> e : step.get("db").properties()) {
                    List<String> docs = new ArrayList<>();
                    e.getValue().forEach(d -> docs.add(JSON.writeValueAsString(JSON.readTree(d.asString()))));
                    nodeDb.put(e.getKey(), docs);
                }
                assertThat(changed).as(name + " database").isEqualTo(nodeDb);
                assertThat(reply.status())
                        .as(name + " status (Java answered " + reply.body() + ")")
                        .isEqualTo(step.get("status").asInt());
                List<String> nodeCookies = new ArrayList<>();
                step.get("setCookie").forEach(v -> nodeCookies.add(v.asString()));
                assertThat(cookies).as(name + " Set-Cookie").isEqualTo(nodeCookies);
                Map<String, String> javaHeaders = new LinkedHashMap<>();
                List<String> keep = new ArrayList<>();
                step.path("keepHeaders").forEach(h -> keep.add(h.asString()));
                for (String[] h : reply.headers()) {
                    String k = h[0].toLowerCase(Locale.ROOT);
                    if (k.startsWith("ratelimit")
                            || k.startsWith("retry-after")
                            || k.equals("x-new-token")
                            || keep.contains(k)) {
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
                if (step.path("digest").asBoolean(false)) {
                    // browser-steps.js digest: the reply must be the very bytes that were stored
                    assertThat("sha256:" + sha256(reply.bytes()))
                            .as(name + " body")
                            .isEqualTo(step.get("body").asString());
                } else if (step.path("binary").asBoolean(false)) {
                    compareBinary(
                            name,
                            java.util.Base64.getDecoder()
                                    .decode(step.get("body").asString()),
                            reply.bytes());
                } else {
                    assertThat(text)
                            .as(name + " body")
                            .isEqualTo(step.get("body").asString());
                }
                if (step.has("frames")) {
                    compareFrames(name, step.get("frames"), sockets, masker);
                }
                compared++;
            }
            sockets.values().forEach(k -> k.socket.close());
            assertThat(compared).isEqualTo(root.get("steps").size());
        }
    }

    /** browser-steps.js's {@code rawBytes}: a file under contract/, base64, or "PK" and {@code pkZeros} zero bytes. */
    private static byte[] rawBytes(JsonNode raw) throws java.io.IOException {
        if (raw.has("file")) {
            byte[] file = java.nio.file.Files.readAllBytes(java.nio.file.Path.of(
                    System.getProperty("contract.dir"), raw.get("file").asString()));
            // pad: that many zero bytes after the file (a valid PDF that is over a size limit)
            return java.util.Arrays.copyOf(file, file.length + raw.path("pad").asInt(0));
        }
        if (raw.has("pkZeros")) {
            byte[] out = new byte[2 + raw.get("pkZeros").asInt()];
            out[0] = 'P';
            out[1] = 'K';
            return out;
        }
        return java.util.Base64.getDecoder().decode(raw.get("base64").asString());
    }

    /** A {@code binary} step's body (base64 in the recording): byte for byte unless a test knows better. */
    @org.springframework.beans.factory.annotation.Value("${SOCKET_PORT:0}")
    private int socketPort;

    /** A free local port for a test's {@code SOCKET_PORT}, when its oracle has socket steps. */
    public static int freePort() {
        try (java.net.ServerSocket probe = new java.net.ServerSocket(0)) {
            return probe.getLocalPort();
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    /** The Socket.IO server's URI for socket steps (contract/browser-steps.js): the test sets {@code SOCKET_PORT}. */
    protected String socketUri() {
        if (socketPort <= 0) {
            throw new IllegalStateException("this oracle has socket steps: register SOCKET_PORT (freePort())");
        }
        return "http://127.0.0.1:" + socketPort;
    }

    /** One socket of a socket step, and what it has received in arrival order: [event, data as JSON]. */
    private static final class Sock {
        final io.socket.client.Socket socket;
        final List<String[]> frames = java.util.Collections.synchronizedList(new ArrayList<>());

        Sock(io.socket.client.Socket socket) {
            this.socket = socket;
        }
    }

    private static String jsonOf(Object o) {
        if (o == null || o == org.json.JSONObject.NULL) {
            return "null";
        }
        if (o instanceof org.json.JSONObject || o instanceof org.json.JSONArray) {
            return o.toString();
        }
        if (o instanceof String str) {
            return org.json.JSONObject.quote(str);
        }
        return String.valueOf(o);
    }

    /** A socket step: connect (the actor's token or role cookie), emit, or disconnect; the connect's outcome. */
    private JsonNode socketStep(
            JsonNode step, Jar jar, Map<String, String> tokens, Map<String, Sock> sockets, String origin)
            throws Exception {
        String kind = step.get("socket").asString();
        String as = step.get("as").asString();
        if (kind.equals("emit")) {
            if (step.has("emits")) {
                for (JsonNode e : step.get("emits")) {
                    sockets.get(as)
                            .socket
                            .emit(
                                    e.get(0).asString(),
                                    new org.json.JSONTokener(e.get(1).toString()).nextValue());
                }
            } else {
                Object data = new org.json.JSONTokener(step.get("data").toString()).nextValue();
                sockets.get(as).socket.emit(step.get("event").asString(), data);
            }
            return null;
        }
        if (kind.equals("disconnect")) {
            sockets.get(as).socket.disconnect();
            return null;
        }
        Map<String, String> auth = new LinkedHashMap<>();
        step.path("auth").properties().forEach(e -> {
            String v = e.getValue().asString();
            auth.put(
                    e.getKey(),
                    e.getKey().equals("token") && v.equals("<token>")
                            ? tokens.get(step.get("actor").asString())
                            : v);
        });
        Map<String, List<String>> headers = new LinkedHashMap<>();
        String o = step.has("origin") ? step.get("origin").asString() : origin;
        headers.put("Origin", List.of(o));
        if (step.path("cookie").asBoolean(false)) {
            headers.put("Cookie", List.of(jar.header("/socket.io/")));
        }
        io.socket.client.IO.Options options = io.socket.client.IO.Options.builder()
                .setTransports(new String[] {io.socket.engineio.client.transports.WebSocket.NAME})
                .setReconnection(false)
                .setForceNew(true)
                .setTimeout(5000)
                .setAuth(auth)
                .setExtraHeaders(headers)
                .build();
        io.socket.client.Socket socket = io.socket.client.IO.socket(java.net.URI.create(socketUri()), options);
        Sock sock = new Sock(socket);
        socket.onAnyIncoming(args -> {
            String event = String.valueOf(args[0]);
            String data;
            if (args.length == 2) {
                data = jsonOf(args[1]);
            } else {
                org.json.JSONArray rest = new org.json.JSONArray();
                for (int i = 1; i < args.length; i++) {
                    rest.put(args[i]);
                }
                data = rest.toString();
            }
            sock.frames.add(new String[] {event, data});
        });
        java.util.concurrent.CompletableFuture<JsonNode> outcome = new java.util.concurrent.CompletableFuture<>();
        socket.once(
                io.socket.client.Socket.EVENT_CONNECT, args -> outcome.complete(JSON.readTree("{\"connected\":true}")));
        socket.once(io.socket.client.Socket.EVENT_CONNECT_ERROR, args -> {
            Object err = args.length > 0 ? args[0] : null;
            String message = err instanceof org.json.JSONObject j
                    ? j.optString("message")
                    : err instanceof Exception x ? x.getMessage() : String.valueOf(err);
            tools.jackson.databind.node.ObjectNode r = JSON.createObjectNode();
            r.put("connected", false);
            r.put("message", message);
            outcome.complete(r);
        });
        socket.connect();
        JsonNode result = outcome.get(10, java.util.concurrent.TimeUnit.SECONDS);
        if (result.get("connected").asBoolean()) {
            sockets.put(as, sock);
        } else {
            socket.close();
        }
        return result;
    }

    /** Every JSON number as a double: Node's and the client's JSON may spell 9 and 9.0 differently. */
    private static JsonNode normalize(JsonNode n) {
        if (n.isNumber()) {
            return JSON.getNodeFactory().numberNode(n.asDouble());
        }
        if (n.isObject()) {
            tools.jackson.databind.node.ObjectNode o = JSON.createObjectNode();
            n.properties().forEach(e -> o.set(e.getKey(), normalize(e.getValue())));
            return o;
        }
        if (n.isArray()) {
            tools.jackson.databind.node.ArrayNode a = JSON.createArrayNode();
            n.forEach(x -> a.add(normalize(x)));
            return a;
        }
        return n;
    }

    /** What each socket received during the step (waited for until Node's count, then a moment for extras). */
    private void compareFrames(String name, JsonNode expected, Map<String, Sock> sockets, Masker masker)
            throws Exception {
        long deadline = System.currentTimeMillis() + 5000;
        for (Map.Entry<String, JsonNode> e : expected.properties()) {
            Sock sock = sockets.get(e.getKey());
            while (sock != null && sock.frames.size() < e.getValue().size() && System.currentTimeMillis() < deadline) {
                Thread.sleep(10);
            }
        }
        Thread.sleep(150);
        tools.jackson.databind.node.ObjectNode actual = JSON.createObjectNode();
        for (Map.Entry<String, Sock> e : sockets.entrySet()) {
            List<String[]> got;
            synchronized (e.getValue().frames) {
                got = new ArrayList<>(e.getValue().frames);
                e.getValue().frames.clear();
            }
            if (got.isEmpty()) {
                continue;
            }
            tools.jackson.databind.node.ArrayNode list = JSON.createArrayNode();
            for (String[] f : got) {
                tools.jackson.databind.node.ObjectNode frame = JSON.createObjectNode();
                frame.put("event", f[0]);
                frame.set("data", JSON.readTree(masker.text(f[1])));
                list.add(frame);
            }
            actual.set(e.getKey(), list);
        }
        assertThat(normalize(actual)).as(name + " frames").isEqualTo(normalize(expected));
    }

    protected void compareBinary(String name, byte[] node, byte[] java) throws Exception {
        assertThat(java).as(name + " body").isEqualTo(node);
    }

    private static final java.util.regex.Pattern OTP_HASH =
            java.util.regex.Pattern.compile("\"(resetPasswordToken|codeHash)\":\"([0-9a-f]{64})\"");

    /**
     * browser-steps.js's emailed codes: each new stored hash ({@code resetPasswordToken}: {@code otp}, an account
     * request's {@code codeHash}: {@code code}) recovered to its six-digit code, numbered per label in the order
     * found, its hash masked as {@code <sha256(otp#n)>}.
     */
    static void learnCodes(
            Map<String, List<String>> snapshot,
            Map<String, Map<String, String>> codes,
            LoginContractTestBase.Masker masker)
            throws Exception {
        for (List<String> docs : snapshot.values()) {
            for (String d : docs) {
                java.util.regex.Matcher m = OTP_HASH.matcher(d);
                while (m.find()) {
                    String label = m.group(1).equals("codeHash") ? "code" : "otp";
                    Map<String, String> found = codes.computeIfAbsent(label, k -> new LinkedHashMap<>());
                    String hash = m.group(2);
                    if (found.containsKey(hash)) {
                        continue;
                    }
                    String code = recoverCode(hash);
                    if (code != null) {
                        found.put(hash, code);
                        masker.knownHash(hash, label + "#" + found.size(), code);
                    }
                }
            }
        }
    }

    static @org.jspecify.annotations.Nullable String recoverCode(String hash) throws Exception {
        java.security.MessageDigest sha = java.security.MessageDigest.getInstance("SHA-256");
        byte[] want = java.util.HexFormat.of().parseHex(hash);
        for (int n = 100000; n <= 999999; n++) {
            if (java.util.Arrays.equals(sha.digest(Integer.toString(n).getBytes(StandardCharsets.US_ASCII)), want)) {
                return Integer.toString(n);
            }
        }
        return null;
    }

    /** {@code <otp#n>} or {@code <code#n>} in a request replaced by the n-th recovered code of that label. */
    static String withCodes(String request, Map<String, Map<String, String>> codes) {
        java.util.regex.Matcher m =
                java.util.regex.Pattern.compile("<(otp|code)#(\\d+)>").matcher(request);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            List<String> found =
                    new ArrayList<>(codes.getOrDefault(m.group(1), Map.of()).values());
            int n = Integer.parseInt(m.group(2));
            if (n > found.size()) {
                throw new AssertionError(m.group() + ": no such code yet");
            }
            m.appendReplacement(out, found.get(n - 1));
        }
        m.appendTail(out);
        return out.toString();
    }
}
