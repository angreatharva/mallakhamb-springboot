package com.mallakhamb.platform.mongo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoDatabase;
import java.io.IOException;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.bson.Document;
import org.bson.json.JsonMode;
import org.bson.json.JsonWriterSettings;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * MongooseCompat against {@code contract/mongoose-writes.json}: the same writes Node's Mongoose models made
 * (tools/node/contract/mongoose.js), made by Java on its own mongod (127.0.0.1:27125, never 27017, twin_test_*), with
 * the same clock, leave the same documents: the same keys in the same order with the same BSON types and values
 * (ObjectIds the drivers generated compared by order of appearance). Skipped without a mongod binary.
 */
class MongooseCompatMongoTest {

    private static final int PORT = 27125;
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final JsonWriterSettings CANONICAL =
            JsonWriterSettings.builder().outputMode(JsonMode.EXTENDED).build();

    private static Process mongod;
    private static Path dbPath;
    private static MongoClient client;

    /** A clock the cases move forward. */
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

    @BeforeAll
    static void start() throws Exception {
        Path binary = Stream.of(
                        System.getenv("TWINRUN_MONGOD"),
                        "C:\\Program Files\\MongoDB\\Server\\8.2\\bin\\mongod.exe",
                        "/usr/bin/mongod",
                        "/usr/local/bin/mongod")
                .filter(p -> p != null && Files.isRegularFile(Path.of(p)))
                .map(Path::of)
                .findFirst()
                .orElse(null);
        assumeTrue(binary != null, "no mongod binary (set TWINRUN_MONGOD)");
        assumeTrue(!open(PORT), "something already listens on " + PORT);
        dbPath = Files.createTempDirectory("twin-test-mongod-");
        mongod = new ProcessBuilder(
                        binary.toString(),
                        "--port",
                        String.valueOf(PORT),
                        "--bind_ip",
                        "127.0.0.1",
                        "--dbpath",
                        dbPath.toString(),
                        "--quiet")
                .redirectErrorStream(true)
                .redirectOutput(dbPath.resolve("mongod.log").toFile())
                .start();
        long deadline = System.currentTimeMillis() + 30_000;
        while (!open(PORT)) {
            if (!mongod.isAlive() || System.currentTimeMillis() > deadline) {
                throw new IllegalStateException("mongod did not start; see " + dbPath.resolve("mongod.log"));
            }
            Thread.sleep(200);
        }
        client = MongoClients.create("mongodb://127.0.0.1:" + PORT + "/?directConnection=true");
    }

    @AfterAll
    static void stop() throws Exception {
        if (client != null) {
            client.close();
        }
        if (mongod != null) {
            mongod.destroy();
            mongod.waitFor();
        }
        if (dbPath != null) {
            try (Stream<Path> files = Files.walk(dbPath)) {
                files.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
            }
        }
    }

    private static boolean open(int port) {
        try (Socket s = new Socket(InetAddress.getLoopbackAddress(), port)) {
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    /** JSON with every object's keys sorted, for comparing documents by content. */
    private static String sortedJson(String json) throws Exception {
        return JsonMapper.builder()
                .enable(tools.jackson.databind.SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
                .build()
                .writeValueAsString(JSON.readValue(json, Object.class));
    }

    private static final Pattern OID = Pattern.compile("\\{\"\\$oid\":\"([0-9a-f]{24})\"\\}");

    /**
     * Compact JSON, generated ObjectIds replaced by order of first appearance (shared across cases, as Node's); the
     * cases' own ids start with 64 and are kept.
     */
    private static String masked(String json, Map<String, String> seen) throws Exception {
        String compact = JSON.writeValueAsString(JSON.readTree(json));
        Matcher m = OID.matcher(compact);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            String id = m.group(1);
            String shown = id.startsWith("64") ? id : seen.computeIfAbsent(id, k -> "<oid" + (seen.size() + 1) + ">");
            m.appendReplacement(out, Matcher.quoteReplacement("{\"$oid\":\"" + shown + "\"}"));
        }
        m.appendTail(out);
        return out.toString();
    }

    @Test
    void javaWritesWhatNodesMongooseWrites() throws Exception {
        JsonNode root =
                JSON.readTree(Files.readString(Path.of(System.getProperty("contract.dir"), "mongoose-writes.json")));
        MongoDatabase db = client.getDatabase("twin_test_java_mongoose");
        db.drop();
        Moving clock = new Moving(root.get("start").asLong());
        MongooseCompat compat = MongooseCompat.load(clock);
        Map<String, String> seen = new LinkedHashMap<>();
        for (JsonNode c : root.get("cases")) {
            String name = c.get("name").asString();
            if (c.has("advance")) {
                clock.now += c.get("advance").asLong();
            }
            List<Document> args = new ArrayList<>();
            c.get("args").forEach(a -> args.add(Document.parse(a.asString())));
            String model = c.get("model").asString();
            String op = c.get("op").asString();
            if (op.equals("populate") || op.equals("findSorted")) {
                JsonNode expected = c.get("result");
                if (op.equals("populate")) {
                    Document doc = compat.findById(db, model, args.get(0).getString("id"), null);
                    compat.populate(
                            db,
                            model,
                            java.util.Objects.requireNonNull(doc),
                            args.get(1).getString("path"));
                    assertThat(masked(doc.toJson(CANONICAL), seen))
                            .as(name)
                            .isEqualTo(JSON.writeValueAsString(JSON.readTree(expected.asString())));
                } else {
                    List<String> got = new ArrayList<>();
                    for (Document d : compat.find(
                            db,
                            model,
                            args.get(0),
                            args.get(1).getString("select"),
                            Document.parse(JSON.readTree(c.get("args").get(1).asString())
                                    .get("sort")
                                    .toString()))) {
                        got.add(masked(d.toJson(CANONICAL), seen));
                    }
                    List<String> want = new ArrayList<>();
                    expected.forEach(d -> want.add(JSON.writeValueAsString(JSON.readTree(d.asString()))));
                    assertThat(got).as(name).isEqualTo(want);
                }
                continue;
            }
            if (op.equals("findOneAndUpdate") || op.equals("saveSet")) {
                JsonNode expected = c.get("result");
                try {
                    if (op.equals("findOneAndUpdate")) {
                        Document doc = compat.findOneAndUpdate(db, model, args.get(0), args.get(1));
                        assertThat(expected.has("value")).as(name).isTrue();
                        assertThat(doc == null ? null : masked(doc.toJson(CANONICAL), seen))
                                .as(name)
                                .isEqualTo(
                                        expected.get("value").isNull()
                                                ? null
                                                : JSON.writeValueAsString(JSON.readTree(
                                                        expected.get("value").asString())));
                    } else {
                        Document loaded = compat.findById(db, model, args.get(0).getString("id"), "+password");
                        compat.save(db, model, java.util.Objects.requireNonNull(loaded), args.get(1), set -> {
                            if (set.get("password") instanceof String pw) {
                                set.put("password", com.mallakhamb.modules.identity.domain.BcryptJs.hash(pw, 12));
                            }
                        });
                        assertThat(expected.has("value")).as(name).isTrue();
                    }
                } catch (MongooseCompat.ValidationFailed e) {
                    assertThat(expected.has("value"))
                            .as(name + " " + e.getMessage())
                            .isFalse();
                    assertThat(e.getMessage())
                            .as(name)
                            .isEqualTo(expected.get("message").asString());
                }
                List<String> java = new ArrayList<>();
                for (Document d : db.getCollection(compat.model(model).collection())
                        .find()
                        .sort(new Document("_id", 1))) {
                    java.add(masked(d.toJson(CANONICAL), seen)
                            .replaceAll("\\$2a\\$12\\$[./A-Za-z0-9]{53}", "<bcrypt12>"));
                }
                List<String> node = new ArrayList<>();
                c.get("documents").forEach(d -> node.add(JSON.writeValueAsString(JSON.readTree(d.asString()))));
                assertThat(java).as(name + " documents").isEqualTo(node);
                continue;
            }
            if (op.equals("validate")) {
                JsonNode expected = c.get("result");
                try {
                    Document doc = compat.document(model, args.get(0));
                    assertThat(expected.has("valid")).as(name + " valid").isTrue();
                    // toObject() of a new document: no timestamps or __v yet, and _id last; compared by content
                    doc.remove("createdAt");
                    doc.remove("updatedAt");
                    doc.remove("__v");
                    assertThat(sortedJson(masked(doc.toJson(CANONICAL), seen)))
                            .as(name)
                            .isEqualTo(sortedJson(JSON.writeValueAsString(
                                    JSON.readTree(expected.get("valid").asString()))));
                } catch (MongooseCompat.ValidationFailed e) {
                    assertThat(expected.has("valid"))
                            .as(name + " " + e.getMessage())
                            .isFalse();
                    assertThat(e.getMessage())
                            .as(name)
                            .isEqualTo(expected.get("message").asString());
                    Map<String, String> got = new LinkedHashMap<>();
                    e.errors().forEach((k, v) -> got.put(k, v.kind() + "|" + v.message()));
                    Map<String, String> want = new LinkedHashMap<>();
                    expected.get("errors")
                            .properties()
                            .forEach(en -> want.put(
                                    en.getKey(),
                                    en.getValue().get("kind").asString() + "|"
                                            + en.getValue().get("message").asString()));
                    assertThat(List.copyOf(got.entrySet())).as(name).isEqualTo(List.copyOf(want.entrySet()));
                }
                continue;
            }
            if (op.equals("findOne") || op.equals("findById")) {
                String select = args.size() > 1 ? args.get(1).getString("select") : null;
                Document found = op.equals("findById")
                        ? compat.findById(db, model, args.get(0).getString("id"), select)
                        : compat.findOne(db, model, args.get(0), select);
                JsonNode expected = c.get("result");
                assertThat(found == null ? null : masked(found.toJson(CANONICAL), seen))
                        .as(name)
                        .isEqualTo(
                                expected.isNull() ? null : JSON.writeValueAsString(JSON.readTree(expected.asString())));
                continue;
            }
            switch (op) {
                case "seed" ->
                    db.getCollection(compat.model(model).collection()).insertOne(args.get(0));
                case "create" -> compat.insertOne(db, model, args.get(0));
                case "updateOne" ->
                    compat.updateOne(
                            db,
                            model,
                            args.get(0),
                            args.get(1),
                            args.size() > 2 && Boolean.TRUE.equals(args.get(2).get("upsert")));
                case "updateMany" -> compat.updateMany(db, model, args.get(0), args.get(1));
                default -> throw new AssertionError("op " + op);
            }
            assertThat(clock.now).as(name + " clock").isEqualTo(c.get("now").asLong());
            List<String> java = new ArrayList<>();
            for (Document d :
                    db.getCollection(compat.model(model).collection()).find().sort(new Document("_id", 1))) {
                java.add(masked(d.toJson(CANONICAL), seen).replaceAll("\\$2a\\$12\\$[./A-Za-z0-9]{53}", "<bcrypt12>"));
            }
            List<String> node = new ArrayList<>();
            for (JsonNode d : c.get("documents")) {
                node.add(JSON.writeValueAsString(JSON.readTree(d.asString())));
            }
            assertThat(java).as(name).isEqualTo(node);
        }
    }

    @Test
    void writesNoOracleCoversAreRefused() {
        MongooseCompat compat = MongooseCompat.load(Clock.systemUTC());
        MongoDatabase db = client.getDatabase("twin_test_java_mongoose_refused");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> compat.updateOne(
                        db, "RefreshToken", Map.of("tokenHash", "x"), Map.of("$set", Map.of("isUsed", true)), true))
                .isInstanceOf(MongooseCompat.WriteError.class);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> compat.document(
                        "RefreshToken",
                        Map.of(
                                "tokenHash",
                                "h",
                                "userId",
                                "not-an-id",
                                "userType",
                                "admin",
                                "family",
                                "f",
                                "expiresAt",
                                java.util.Date.from(java.time.Instant.EPOCH))))
                .isInstanceOf(MongooseCompat.WriteError.class)
                .hasMessageContaining("Cast to ObjectId failed");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> compat.document(
                        "RefreshToken",
                        Map.of(
                                "tokenHash",
                                "h",
                                "userId",
                                "64b000000000000000000001",
                                "userType",
                                "nobody",
                                "family",
                                "f",
                                "expiresAt",
                                java.util.Date.from(java.time.Instant.EPOCH))))
                .hasMessageContaining("is not a valid enum value");
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> compat.document("RefreshToken", Map.of("tokenHash", "h")))
                .hasMessageContaining("is required");
    }
}
