package com.mallakhamb.platform.mongo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoDatabase;
import java.io.IOException;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;
import org.bson.Document;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * IndexReconciler against a real MongoDB: its own mongod on 127.0.0.1:27123 (never 27017), databases
 * {@code twin_test_*} only, compared with what Node's index-manager leaves in a fresh database
 * ({@code contract/indexes.json}, recorded by {@code tools/node/contract/indexes.js}). Skipped when no mongod
 * binary is installed (set TWINRUN_MONGOD).
 */
class IndexReconcilerMongoTest {

    private static final int PORT = 27123;
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static Process mongod;
    private static Path dbPath;
    private static MongoClient client;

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
        try (Socket s = new Socket(java.net.InetAddress.getLoopbackAddress(), port)) {
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    private static JsonNode nodeOracle() throws IOException {
        return JSON.readTree(Files.readString(Path.of(System.getProperty("contract.dir"), "indexes.json")));
    }

    private static List<String> lines(JsonNode array) {
        List<String> out = new ArrayList<>();
        array.forEach(n -> out.add(n.asString()));
        return out;
    }

    @Test
    void aFreshDatabaseEndsExactlyAsNodeLeavesIt() throws Exception {
        MongoDatabase db = client.getDatabase("twin_test_java_indexes");
        db.drop();
        IndexCatalog catalog = IndexCatalog.load();
        JsonNode node = nodeOracle();

        assertThat(MongooseCollections.ensure(db, catalog))
                .hasSize(catalog.models().size());
        List<IndexReconciler.Result> fresh = IndexReconciler.reconcileAll(db, catalog, true);
        assertThat(IndexReconciler.format(fresh, true))
                .isEqualTo(lines(node.get("report").get("fresh")));
        assertThat(IndexReconciler.ready(fresh)).isTrue();

        Map<String, String> java = new TreeMap<>();
        for (String name : db.listCollectionNames()) {
            List<Document> indexes = db.getCollection(name).listIndexes().into(new ArrayList<>());
            java.put(name, IndexReconciler.JsJson.stringify(indexes));
        }
        Map<String, String> expected = new TreeMap<>();
        node.get("collections")
                .properties()
                .forEach(e -> expected.put(e.getKey(), e.getValue().toString()));
        assertThat(java).isEqualTo(expected);

        List<IndexReconciler.Result> again = IndexReconciler.reconcileAll(db, catalog, true);
        assertThat(IndexReconciler.format(again, true))
                .isEqualTo(lines(node.get("report").get("again")));
    }

    @Test
    void conflictsAndUndeclaredIndexesAreReportedAndLeftAlone() {
        MongoDatabase db = client.getDatabase("twin_test_java_index_drift");
        db.drop();
        IndexCatalog catalog = IndexCatalog.load();
        IndexCatalog.ModelIndexes model = catalog.models().stream()
                .filter(m -> m.indexes().stream()
                        .anyMatch(i -> Boolean.TRUE.equals(i.options().get("unique"))))
                .findFirst()
                .orElseThrow();
        IndexCatalog.Declared unique = model.indexes().stream()
                .filter(i -> Boolean.TRUE.equals(i.options().get("unique")))
                .findFirst()
                .orElseThrow();
        db.getCollection(model.collection())
                .createIndex(unique.key(), new com.mongodb.client.model.IndexOptions().name("built_by_hand"));
        db.getCollection(model.collection()).createIndex(new Document("legacyField", 1));

        IndexReconciler.Result r = IndexReconciler.reconcileModel(db, model, false);
        assertThat(r.conflicts()).hasSize(1);
        assertThat(r.undeclared()).extracting(IndexReconciler.Undeclared::name).containsExactly("legacyField_1");
        List<String> report = IndexReconciler.format(List.of(r), false);
        assertThat(report.get(0)).endsWith("1 conflict(s), 1 undeclared, 0 failed");
        String conflict = "    ! conflict " + IndexReconciler.JsJson.stringify(unique.key())
                + " exists as \"built_by_hand\" with {}, schema declares {\"unique\":true";
        assertThat(report).anyMatch(l -> l.startsWith(conflict));
        assertThat(report).contains("    ? undeclared \"legacyField_1\" {\"legacyField\":1} — left alone");
        assertThat(report).anyMatch(l -> l.startsWith("    + would create "));

        IndexReconciler.reconcileModel(db, model, true);
        List<String> names = db.getCollection(model.collection())
                .listIndexes()
                .map(d -> d.getString("name"))
                .into(new ArrayList<>());
        assertThat(names).contains("built_by_hand", "legacyField_1"); // never dropped, never rebuilt
    }

    @Test
    void theAppReconcilesBeforeItListensAsNodeDoes() {
        MongoDatabase db = client.getDatabase("twin_test_java_startup");
        db.drop();
        IndexCatalog catalog = IndexCatalog.load();
        java.util.concurrent.atomic.AtomicReference<java.util.Set<String>> atListen =
                new java.util.concurrent.atomic.AtomicReference<>();
        try (var context = new org.springframework.boot.builder.SpringApplicationBuilder(
                        com.mallakhamb.MallakhambBackendApplication.class)
                .listeners((org.springframework.context.ApplicationListener<
                                org.springframework.boot.web.server.context.WebServerInitializedEvent>)
                        e -> atListen.set(db.listCollectionNames().into(new java.util.HashSet<>())))
                .run(
                        "--server.port=0",
                        "--MONGODB_URI=mongodb://127.0.0.1:" + PORT + "/twin_test_java_startup",
                        "--mallakhamb.mongo.reconcile-indexes=true")) {
            assertThat(context.isRunning()).isTrue();
        }
        // when the server started listening, every model's collection (and so its indexes) was already there
        assertThat(atListen.get())
                .containsAll(catalog.models().stream()
                        .map(IndexCatalog.ModelIndexes::collection)
                        .toList());
        IndexCatalog.ModelIndexes indexed = catalog.models().stream()
                .filter(m -> !m.indexes().isEmpty())
                .findFirst()
                .orElseThrow();
        assertThat(db.getCollection(indexed.collection()).listIndexes())
                .hasSize(indexed.indexes().size() + 1); // + _id
    }

    @Test
    void aDuplicateKeyBecomesNodesDuplicateEntryMessage() {
        MongoDatabase db = client.getDatabase("twin_test_java_dupkey");
        db.drop();
        var users = db.getCollection("users");
        users.createIndex(new Document("email", 1), new com.mongodb.client.model.IndexOptions().unique(true));
        users.createIndex(
                new Document("registeredTeams.team", 1).append("year", 1),
                new com.mongodb.client.model.IndexOptions().unique(true));
        users.insertOne(new Document("email", "a@example.com").append("registeredTeams", List.of()));

        Throwable single = org.assertj.core.api.Assertions.catchThrowable(
                () -> users.insertOne(new Document("email", "a@example.com")));
        assertThat(com.mallakhamb.platform.web.GlobalExceptionHandler.duplicateKeyMessage(single))
                .contains("email already exists");

        var template = new org.springframework.data.mongodb.core.MongoTemplate(client, "twin_test_java_dupkey");
        Throwable translated = org.assertj.core.api.Assertions.catchThrowable(
                () -> template.insert(new Document("email", "a@example.com"), "users"));
        assertThat(translated).isInstanceOf(org.springframework.dao.DuplicateKeyException.class);
        assertThat(com.mallakhamb.platform.web.GlobalExceptionHandler.duplicateKeyMessage(translated))
                .contains("email already exists");

        users.insertOne(new Document("email", "b@example.com")
                .append("registeredTeams", List.of(new Document("team", 7)))
                .append("year", 2026));
        Throwable compound = org.assertj.core.api.Assertions.catchThrowable(() ->
                users.insertMany(List.of(new Document("email", "c@example.com")
                        .append("registeredTeams", List.of(new Document("team", 7)))
                        .append("year", 2026))));
        assertThat(com.mallakhamb.platform.web.GlobalExceptionHandler.duplicateKeyMessage(compound))
                .contains("registeredTeams.team already exists");
        assertThat(com.mallakhamb.platform.web.GlobalExceptionHandler.duplicateKeyMessage(
                        new IllegalStateException("x")))
                .isEmpty();
    }

    @Test
    void theMigrationLogIsReadAsNodeReadsItAndNothingIsRun() {
        MongoDatabase db = client.getDatabase("twin_test_java_migrations");
        db.drop();
        List<String> known = MigrationLog.known();
        assertThat(known).first().isEqualTo("001_initial_indexes.js");
        assertThat(MigrationLog.report(MigrationLog.read(db, known)).getFirst())
                .isEqualTo("  " + known.size() + " pending: " + String.join(", ", known));

        var log = db.getCollection(MigrationLog.COLLECTION);
        for (int i = 0; i < known.size(); i++) {
            log.insertOne(new Document("name", known.get(i))
                    .append("status", i == 1 ? "failed" : "applied")
                    .append("appliedAt", new org.bson.BsonDateTime(1_000L * (known.size() - i))));
        }
        MigrationLog.Status status = MigrationLog.read(db, known);
        assertThat(status.pending()).containsExactly(known.get(1)); // a failed one is still pending
        assertThat(status.applied().getFirst()).isEqualTo(known.getLast()); // by appliedAt
        assertThat(MigrationLog.report(status))
                .containsExactly(
                        "  1 pending: " + known.get(1), "  not applied — run `npm run prepare:db` as a release step.");
        log.updateOne(new Document("name", known.get(1)), new Document("$set", new Document("status", "applied")));
        assertThat(MigrationLog.report(MigrationLog.read(db, known)))
                .containsExactly("  all " + known.size() + " migration(s) applied");
        assertThat(log.countDocuments()).isEqualTo(known.size()); // read only
    }
}
