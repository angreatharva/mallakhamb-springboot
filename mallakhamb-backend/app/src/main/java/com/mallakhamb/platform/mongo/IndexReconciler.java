package com.mallakhamb.platform.mongo;

import com.mallakhamb.kernel.number.JsNumber;
import com.mongodb.MongoCommandException;
import com.mongodb.MongoException;
import com.mongodb.client.MongoDatabase;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import org.bson.Document;
import org.jspecify.annotations.Nullable;

/**
 * Node's index-manager.js, ported: make the database match what the schemas declare ({@link IndexCatalog}),
 * tolerating whatever names indexes already have. A declared key that is missing is created; one that exists with
 * different significant options is a <b>conflict</b>, reported and never rebuilt; an index no schema declares is
 * <b>undeclared</b>, reported and never dropped. The report lines are Node's {@code formatResults}, character for
 * character.
 */
public final class IndexReconciler {

    /** Options that make two definitions different, not just named differently (Node's SIGNIFICANT_OPTIONS). */
    static final List<String> SIGNIFICANT_OPTIONS =
            List.of("unique", "sparse", "partialFilterExpression", "expireAfterSeconds");

    private static final int NAMESPACE_NOT_FOUND = 26;

    public record Created(Document key, @Nullable String name, boolean pending) {}

    public record Satisfied(Document key, String name) {}

    public record Conflict(Document key, String name, Document declared, Document existing) {}

    public record Undeclared(Document key, String name) {}

    public record Failed(Document key, String error) {}

    public record Result(
            String model,
            List<Created> created,
            List<Satisfied> satisfied,
            List<Conflict> conflicts,
            List<Undeclared> undeclared,
            List<Failed> failed) {}

    private IndexReconciler() {}

    public static List<Result> reconcileAll(MongoDatabase db, IndexCatalog catalog, boolean apply) {
        List<Result> results = new ArrayList<>();
        for (IndexCatalog.ModelIndexes model : catalog.models()) {
            results.add(reconcileModel(db, model, apply));
        }
        return results;
    }

    static Result reconcileModel(MongoDatabase db, IndexCatalog.ModelIndexes model, boolean apply) {
        List<Created> created = new ArrayList<>();
        List<Satisfied> satisfied = new ArrayList<>();
        List<Conflict> conflicts = new ArrayList<>();
        List<Undeclared> undeclared = new ArrayList<>();
        List<Failed> failed = new ArrayList<>();
        List<Document> existing = new ArrayList<>();
        try {
            db.getCollection(model.collection()).listIndexes().into(existing);
        } catch (MongoCommandException e) {
            // A collection never written to has no indexes yet; creating one below creates it.
            if (e.getErrorCode() != NAMESPACE_NOT_FOUND) {
                throw e;
            }
        }
        Map<String, Document> existingByKey = new LinkedHashMap<>();
        for (Document index : existing) {
            existingByKey.putIfAbsent(keySignature(index.get("key", Document.class)), index);
        }
        Set<String> declaredKeys = new HashSet<>();
        for (IndexCatalog.Declared d : model.indexes()) {
            declaredKeys.add(keySignature(d.key()));
        }
        for (IndexCatalog.Declared d : model.indexes()) {
            Document already = existingByKey.get(keySignature(d.key()));
            if (already != null) {
                if (optionsMatch(d.options(), already)) {
                    satisfied.add(new Satisfied(d.key(), already.getString("name")));
                } else {
                    conflicts.add(new Conflict(
                            d.key(), already.getString("name"), significant(d.options()), significant(already)));
                }
                continue;
            }
            if (!apply) {
                created.add(new Created(d.key(), d.options().getString("name"), true));
                continue;
            }
            String name = Objects.requireNonNullElseGet(d.options().getString("name"), () -> defaultName(d.key()));
            Document spec = new Document("key", d.key()).append("name", name);
            d.options().forEach((k, v) -> {
                if (!"name".equals(k)) {
                    spec.append(k, v);
                }
            });
            try {
                db.runCommand(new Document("createIndexes", model.collection()).append("indexes", List.of(spec)));
                created.add(new Created(d.key(), name, false));
            } catch (MongoCommandException e) {
                failed.add(new Failed(d.key(), e.getErrorMessage()));
            } catch (MongoException e) {
                failed.add(new Failed(d.key(), Objects.requireNonNullElse(e.getMessage(), e.toString())));
            }
        }
        for (Document index : existing) {
            String name = index.getString("name");
            if ("_id_".equals(name) || declaredKeys.contains(keySignature(index.get("key", Document.class)))) {
                continue;
            }
            undeclared.add(new Undeclared(index.get("key", Document.class), name));
        }
        return new Result(
                model.model(),
                List.copyOf(created),
                List.copyOf(satisfied),
                List.copyOf(conflicts),
                List.copyOf(undeclared),
                List.copyOf(failed));
    }

    /** Node's {@code keySignature}: {@code JSON.stringify(Object.entries(key))}. */
    static String keySignature(Document key) {
        return key.entrySet().stream()
                .map(e -> "[" + JsJson.stringify(e.getKey()) + "," + JsJson.stringify(e.getValue()) + "]")
                .collect(Collectors.joining(",", "[", "]"));
    }

    /** Node's {@code optionsMatch}: {@code (want || false) === (have || false)}, filters compared as JSON. */
    static boolean optionsMatch(Document declared, Document existing) {
        for (String option : SIGNIFICANT_OPTIONS) {
            Object want = declared.get(option);
            Object have = existing.get(option);
            if ("partialFilterExpression".equals(option)) {
                if (!JsJson.stringify(truthyOrNull(want)).equals(JsJson.stringify(truthyOrNull(have)))) {
                    return false;
                }
            } else if (!strictEquals(orFalse(want), orFalse(have))) {
                return false;
            }
        }
        return true;
    }

    /** The significant options that are set (truthy), for the conflict line. */
    private static Document significant(Document options) {
        Document out = new Document();
        for (String option : SIGNIFICANT_OPTIONS) {
            Object v = options.get(option);
            if (JsJson.truthy(v)) {
                out.append(option, v);
            }
        }
        return out;
    }

    private static @Nullable Object truthyOrNull(@Nullable Object v) {
        return JsJson.truthy(v) ? v : null;
    }

    private static Object orFalse(@Nullable Object v) {
        if (JsJson.truthy(v)) {
            return Objects.requireNonNull(v);
        }
        return false;
    }

    /** JS {@code ===} on option values: numbers by value (all JS numbers are doubles), anything else by equality. */
    private static boolean strictEquals(Object a, Object b) {
        if (a instanceof Number x && b instanceof Number y) {
            return x.doubleValue() == y.doubleValue();
        }
        return a.equals(b);
    }

    /** The driver's default index name: {@code field_direction} pairs joined with {@code _}. */
    static String defaultName(Document key) {
        return key.entrySet().stream()
                .map(e -> e.getKey() + "_" + JsJson.stringify(e.getValue()))
                .collect(Collectors.joining("_"));
    }

    /** Node's {@code formatResults(results, apply)}. */
    public static List<String> format(List<Result> results, boolean apply) {
        List<String> lines = new ArrayList<>();
        int created = 0;
        int satisfied = 0;
        int conflicts = 0;
        int undeclared = 0;
        int failed = 0;
        for (Result r : results) {
            int interesting = r.created().size()
                    + r.conflicts().size()
                    + r.undeclared().size()
                    + r.failed().size();
            satisfied += r.satisfied().size();
            if (interesting == 0) {
                continue;
            }
            lines.add("  " + r.model());
            for (Created c : r.created()) {
                created++;
                lines.add("    " + (apply ? "+ created" : "+ would create") + " " + JsJson.stringify(c.key()));
            }
            for (Conflict c : r.conflicts()) {
                conflicts++;
                lines.add("    ! conflict " + JsJson.stringify(c.key()) + " exists as \"" + c.name() + "\" with "
                        + JsJson.stringify(c.existing()) + ", schema declares " + JsJson.stringify(c.declared()));
            }
            for (Undeclared u : r.undeclared()) {
                undeclared++;
                lines.add("    ? undeclared \"" + u.name() + "\" " + JsJson.stringify(u.key()) + " — left alone");
            }
            for (Failed f : r.failed()) {
                failed++;
                lines.add("    x FAILED " + JsJson.stringify(f.key()) + ": " + f.error());
            }
        }
        lines.addFirst("  " + satisfied + " already correct, " + created + " " + (apply ? "created" : "to create")
                + ", " + conflicts + " conflict(s), " + undeclared + " undeclared, " + failed + " failed");
        return lines;
    }

    /** Node's readiness rule: not ready when an index could not be built. */
    public static boolean ready(List<Result> results) {
        return results.stream().allMatch(r -> r.failed().isEmpty());
    }

    /** {@code JSON.stringify} for the BSON values index specs hold (documents, lists, strings, numbers, booleans). */
    static final class JsJson {
        private JsJson() {}

        static boolean truthy(@Nullable Object v) {
            if (v == null || Boolean.FALSE.equals(v) || "".equals(v)) {
                return false;
            }
            return !(v instanceof Number n) || (n.doubleValue() != 0 && !Double.isNaN(n.doubleValue()));
        }

        static String stringify(@Nullable Object v) {
            if (v == null) {
                return "null";
            }
            if (v instanceof Map<?, ?> m) {
                return m.entrySet().stream()
                        .map(e -> stringify(String.valueOf(e.getKey())) + ":" + stringify(e.getValue()))
                        .collect(Collectors.joining(",", "{", "}"));
            }
            if (v instanceof List<?> l) {
                return l.stream().map(JsJson::stringify).collect(Collectors.joining(",", "[", "]"));
            }
            if (v instanceof Number n) {
                return JsNumber.toJson(n.doubleValue());
            }
            if (v instanceof Boolean b) {
                return b.toString();
            }
            return quote(v.toString());
        }

        private static String quote(String s) {
            StringBuilder out = new StringBuilder("\"");
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                switch (c) {
                    case '"' -> out.append("\\\"");
                    case '\\' -> out.append("\\\\");
                    case '\n' -> out.append("\\n");
                    case '\r' -> out.append("\\r");
                    case '\t' -> out.append("\\t");
                    case '\b' -> out.append("\\b");
                    case '\f' -> out.append("\\f");
                    default -> {
                        if (c < 0x20) {
                            out.append(String.format("\\u%04x", (int) c));
                        } else {
                            out.append(c);
                        }
                    }
                }
            }
            return out.append('"').toString();
        }
    }
}
