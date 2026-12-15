package com.mallakhamb.platform.mongo;

import com.mongodb.client.MongoDatabase;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.bson.Document;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Node's migration log (the {@code migrations} collection, infrastructure/database/migration-runner.js), read the
 * way step 3 of Node's startup reads it. ADR-008: Node owns migrations until cutover, so Java never runs one; it
 * reports what is pending, as {@code npm start} without {@code MIGRATE_ON_START} does, and serves anyway (Node: a
 * pending migration must not turn into an outage). The fix is Node's release step, {@code npm run prepare:db}.
 */
public final class MigrationLog {

    public static final String COLLECTION = "migrations";

    /** What the log says against the files Node ships. */
    public record Status(List<String> applied, List<String> pending) {}

    private MigrationLog() {}

    /** Node's migration files ({@code getMigrationFiles}), generated: {@code mongo/node-migrations.json}. */
    public static List<String> known() {
        try (InputStream in = MigrationLog.class.getResourceAsStream("/mongo/node-migrations.json")) {
            if (in == null) {
                throw new IllegalStateException("mongo/node-migrations.json missing (npm run gen:indexes)");
            }
            JsonNode root = JsonMapper.builder().build().readTree(in);
            List<String> names = new ArrayList<>();
            root.get("migrations").forEach(n -> names.add(n.asString()));
            return List.copyOf(names);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** {@code getAppliedMigrations} (status applied, by appliedAt) and {@code getPendingMigrations}. */
    public static Status read(MongoDatabase db, List<String> known) {
        List<String> applied = new ArrayList<>();
        for (Document d : db.getCollection(COLLECTION)
                .find(new Document("status", "applied"))
                .sort(new Document("appliedAt", 1))) {
            applied.add(d.getString("name"));
        }
        Set<String> names = new HashSet<>(applied);
        List<String> pending = known.stream().filter(f -> !names.contains(f)).toList();
        return new Status(List.copyOf(applied), pending);
    }

    /** Node's report lines for step 3 when it does not apply ({@code runMigrations({ apply: false })}). */
    public static List<String> report(Status status) {
        if (status.pending().isEmpty()) {
            return List.of("  all " + status.applied().size() + " migration(s) applied");
        }
        return List.of(
                "  " + status.pending().size() + " pending: " + String.join(", ", status.pending()),
                "  not applied — run `npm run prepare:db` as a release step.");
    }
}
