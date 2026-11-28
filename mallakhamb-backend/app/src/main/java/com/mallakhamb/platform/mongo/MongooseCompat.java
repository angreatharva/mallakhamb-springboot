package com.mallakhamb.platform.mongo;

import com.mongodb.client.MongoDatabase;
import com.mongodb.client.model.UpdateOptions;
import com.mongodb.client.result.UpdateResult;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Writes documents as Node's Mongoose models write them (02 §6 rule 3, K60), from the generated descriptors
 * ({@code mongo/models.json}, gen-models): on insert, {@code _id} first, then the schema's paths in order, each cast
 * as Mongoose casts it (24-hex strings to ObjectId, strings trimmed or lower-cased where the schema says, numbers as
 * js-bson stores them), defaults filled, keys the schema does not have dropped (strict mode), empty nested objects
 * left out (minimize), then {@code createdAt}/{@code updatedAt} and {@code __v: 0}; on update, the filter and the
 * {@code $set}/{@code $max} values cast the same way and {@code updatedAt} added to {@code $set}.
 *
 * <p>Held to {@code contract/mongoose-writes.json} (Node's own models on a private mongod). A write no oracle case
 * covers yet (an upsert on a timestamped model, a default function not listed here) is refused, not guessed.
 */
public final class MongooseCompat {

    /** Mongoose's ValidationError or CastError on a write. */
    public static final class WriteError extends RuntimeException {
        private static final long serialVersionUID = 1L;

        WriteError(String message) {
            super(message);
        }
    }

    /** One schema path. */
    record PathSpec(
            String path,
            @Nullable String instance,
            @Nullable JsonNode defaultSpec,
            List<String> enumValues,
            boolean lowercase,
            boolean uppercase,
            boolean trim,
            boolean required,
            boolean hidden, // select: false
            @Nullable PathSpec items,
            List<PathSpec> children,
            boolean nested) {}

    /** One model. */
    public record Model(
            String name,
            String collection,
            @Nullable String createdAt,
            @Nullable String updatedAt,
            @Nullable String versionKey,
            boolean minimize,
            List<PathSpec> paths) {}

    private static final java.util.regex.Pattern WHITESPACE = java.util.regex.Pattern.compile("\\s+");

    private final Map<String, Model> models;
    private final Clock clock;

    private MongooseCompat(Map<String, Model> models, Clock clock) {
        this.models = models;
        this.clock = clock;
    }

    public static MongooseCompat load(Clock clock) {
        try (InputStream in = MongooseCompat.class.getResourceAsStream("/mongo/models.json")) {
            if (in == null) {
                throw new IllegalStateException("mongo/models.json missing (npm run gen:models)");
            }
            JsonNode root = JsonMapper.builder().build().readTree(in);
            Map<String, Model> models = new HashMap<>();
            for (JsonNode m : root.get("models")) {
                JsonNode ts = m.get("timestamps");
                models.put(
                        m.get("model").asString(),
                        new Model(
                                m.get("model").asString(),
                                m.get("collection").asString(),
                                ts == null
                                                || ts.isNull()
                                                || !ts.get("createdAt").isString()
                                        ? null
                                        : ts.get("createdAt").asString(),
                                ts == null
                                                || ts.isNull()
                                                || !ts.get("updatedAt").isString()
                                        ? null
                                        : ts.get("updatedAt").asString(),
                                m.get("versionKey").isNull()
                                        ? null
                                        : m.get("versionKey").asString(),
                                m.get("minimize").asBoolean(),
                                paths(m.get("paths"))));
            }
            return new MongooseCompat(Map.copyOf(models), clock);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static List<PathSpec> paths(JsonNode list) {
        List<PathSpec> out = new ArrayList<>();
        list.forEach(p -> out.add(path(p)));
        return List.copyOf(out);
    }

    private static PathSpec path(JsonNode p) {
        List<String> enums = new ArrayList<>();
        if (p.has("enum")) {
            p.get("enum").forEach(e -> enums.add(e.asString()));
        }
        boolean nested = p.has("nested");
        List<PathSpec> children = nested ? paths(p.get("nested")) : p.has("paths") ? paths(p.get("paths")) : List.of();
        return new PathSpec(
                p.has("path") ? p.get("path").asString() : "$", // an array's items
                p.has("instance") ? p.get("instance").asString() : null,
                p.get("default"),
                List.copyOf(enums),
                p.path("lowercase").asBoolean(false),
                p.path("uppercase").asBoolean(false),
                p.path("trim").asBoolean(false),
                p.path("required").asBoolean(false),
                p.has("select") && !p.get("select").asBoolean(true),
                p.has("items") ? path(p.get("items")) : null,
                children,
                nested);
    }

    public Model model(String name) {
        Model m = models.get(name);
        if (m == null) {
            throw new IllegalArgumentException("no Mongoose model " + name);
        }
        return m;
    }

    // ---- insert -----------------------------------------------------------------------------------------------------

    /** {@code Model.create(input)}: the document Mongoose would save. */
    public Document document(String modelName, Map<String, ?> input) {
        Model model = model(modelName);
        Date now = Date.from(clock.instant());
        Document doc = new Document();
        PathSpec id = model.paths().stream()
                .filter(p -> p.path().equals("_id"))
                .findFirst()
                .orElse(null);
        if (id != null) {
            doc.put("_id", input.containsKey("_id") ? cast(model, id, input.get("_id")) : defaultValue(model, id));
        }
        for (PathSpec p : model.paths()) {
            String name = p.path();
            if (name.equals("_id")) {
                continue;
            }
            if (name.equals(model.createdAt()) || name.equals(model.updatedAt())) {
                doc.put(name, now);
                continue;
            }
            if (name.equals(model.versionKey())) {
                doc.put(name, 0);
                continue;
            }
            put(model, doc, p, input);
        }
        return doc;
    }

    /** {@code Model.create(input)} into the model's collection; returns the document saved. */
    public Document insertOne(MongoDatabase db, String modelName, Map<String, ?> input) {
        Document doc = document(modelName, input);
        db.getCollection(model(modelName).collection()).insertOne(doc);
        return doc;
    }

    private void put(Model model, Document doc, PathSpec p, Map<String, ?> input) {
        String name = p.path();
        Object given = input.get(name);
        if (p.nested()) {
            Document sub = new Document();
            Map<String, ?> subInput = given instanceof Map<?, ?> m ? asStringMap(m) : Map.of();
            for (PathSpec c : p.children()) {
                put(model, sub, c, subInput);
            }
            if (!sub.isEmpty() || !model.minimize()) {
                doc.put(name, sub);
            }
            return;
        }
        if (input.containsKey(name)) {
            doc.put(name, cast(model, p, given));
            return;
        }
        Object d = defaultValue(model, p);
        if (d != ABSENT) {
            doc.put(name, d);
        } else if (p.required()) {
            throw new WriteError(model.name() + " validation failed: " + name + ": Path `" + name + "` is required.");
        }
    }

    private static final Object ABSENT = new Object();

    private @Nullable Object defaultValue(Model model, PathSpec p) {
        JsonNode d = p.defaultSpec();
        if (d == null || d.isNull()) {
            return "Array".equals(p.instance()) ? new ArrayList<>() : ABSENT; // Mongoose arrays default to []
        }
        if (d.has("value")) {
            JsonNode v = d.get("value");
            return v.isNull() ? null : cast(model, p, fromJson(v));
        }
        String fn = d.get("fn").asString();
        return switch (fn) {
            case "defaultId" -> new ObjectId();
            case "Date.now" -> Date.from(clock.instant());
            case "function() { return {}; }" -> new Document();
            default -> throw new WriteError(model.name() + "." + p.path() + ": default function not ported yet: " + fn);
        };
    }

    private static @Nullable Object fromJson(JsonNode v) {
        if (v.isBoolean()) {
            return v.asBoolean();
        }
        if (v.isNumber()) {
            return v.asDouble();
        }
        if (v.isString()) {
            return v.asString();
        }
        if (v.isArray()) {
            List<Object> out = new ArrayList<>();
            v.forEach(e -> out.add(fromJson(e)));
            return out;
        }
        if (v.has("$date")) {
            return Date.from(Instant.parse(v.get("$date").asString()));
        }
        if (v.has("$oid")) {
            return new ObjectId(v.get("$oid").asString());
        }
        Document doc = new Document();
        v.properties().forEach(e -> doc.put(e.getKey(), fromJson(e.getValue())));
        return doc;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, ?> asStringMap(Map<?, ?> m) {
        return (Map<String, ?>) m;
    }

    // ---- casting ----------------------------------------------------------------------------------------------------

    /** Mongoose's cast for a path's type; null stays null. */
    @Nullable Object cast(Model model, PathSpec p, @Nullable Object value) {
        Object out = castValue(model, p, value);
        if (out != null
                && !p.enumValues().isEmpty()
                && out instanceof String s
                && !p.enumValues().contains(s)) {
            throw new WriteError(model.name() + " validation failed: " + p.path() + ": `" + s
                    + "` is not a valid enum value for path `" + p.path() + "`.");
        }
        return out;
    }

    /** The cast alone: a query value is cast (setters included: trim, lowercase) but never validated. */
    @Nullable Object castValue(Model model, PathSpec p, @Nullable Object value) {
        if (value == null) {
            return null;
        }
        String where = model.name() + "." + p.path();
        Object out = switch (String.valueOf(p.instance())) {
            case "ObjectId" -> objectId(value, where);
            case "String" -> string(p, value, where);
            case "Date" -> date(value, where);
            case "Boolean" -> bool(value, where);
            case "Number" -> number(value, where);
            case "Array" -> array(model, p, value);
            case "Embedded" -> embedded(model, p, value);
            default -> value; // Mixed, Map
        };
        return out;
    }

    private static ObjectId objectId(Object value, String where) {
        if (value instanceof ObjectId o) {
            return o;
        }
        if (value instanceof String s && s.matches("[0-9a-fA-F]{24}")) {
            return new ObjectId(s);
        }
        if (value instanceof Map<?, ?> m && m.get("_id") != null) {
            return objectId(m.get("_id"), where);
        }
        throw new WriteError("Cast to ObjectId failed for value \"" + value + "\" at path \"" + where + "\"");
    }

    private static String string(PathSpec p, Object value, String where) {
        String s;
        if (value instanceof String v) {
            s = v;
        } else if (value instanceof Number || value instanceof Boolean || value instanceof ObjectId) {
            s = value instanceof Double d ? com.mallakhamb.kernel.number.JsNumber.toString(d) : String.valueOf(value);
        } else {
            throw new WriteError("Cast to string failed for value at path \"" + where + "\"");
        }
        if (p.trim()) {
            s = com.mallakhamb.platform.json.JsStrings.trim(s);
        }
        if (p.lowercase()) {
            s = s.toLowerCase(Locale.ROOT);
        }
        if (p.uppercase()) {
            s = s.toUpperCase(Locale.ROOT);
        }
        return s;
    }

    private static Date date(Object value, String where) {
        if (value instanceof Date d) {
            return d;
        }
        if (value instanceof Instant i) {
            return Date.from(i);
        }
        if (value instanceof Number n) {
            return Date.from(Instant.ofEpochMilli((long) n.doubleValue()));
        }
        if (value instanceof String s) {
            try {
                return Date.from(Instant.parse(s));
            } catch (java.time.format.DateTimeParseException e) {
                throw new WriteError("Cast to date failed for value \"" + s + "\" at path \"" + where + "\"");
            }
        }
        throw new WriteError("Cast to date failed at path \"" + where + "\"");
    }

    private static Boolean bool(Object value, String where) {
        if (value instanceof Boolean b) {
            return b;
        }
        String s = String.valueOf(value);
        return switch (s) {
            case "true", "1", "yes" -> true;
            case "false", "0", "no" -> false;
            default -> throw new WriteError("Cast to Boolean failed for value \"" + s + "\" at path \"" + where + "\"");
        };
    }

    /** A JS number as js-bson stores it: int32 when integral and in range, else a double. */
    private static Object number(Object value, String where) {
        double d;
        if (value instanceof Number n) {
            d = n.doubleValue();
        } else if (value instanceof String s && !s.isBlank()) {
            d = com.mallakhamb.kernel.number.JsNumber.numberOf(s);
        } else {
            throw new WriteError("Cast to Number failed at path \"" + where + "\"");
        }
        if (Double.isNaN(d)) {
            throw new WriteError("Cast to Number failed at path \"" + where + "\"");
        }
        if (d == Math.rint(d) && d >= Integer.MIN_VALUE && d <= Integer.MAX_VALUE && !(d == 0 && 1 / d < 0)) {
            return (int) d;
        }
        return d;
    }

    private List<Object> array(Model model, PathSpec p, Object value) {
        List<?> list = value instanceof List<?> l ? l : List.of(value);
        List<Object> out = new ArrayList<>();
        PathSpec items = p.items();
        for (Object item : list) {
            out.add(items == null ? item : cast(model, items, item));
        }
        return out;
    }

    private Document embedded(Model model, PathSpec p, Object value) {
        if (!(value instanceof Map<?, ?> m)) {
            throw new WriteError("Cast to Embedded failed at path \"" + model.name() + "." + p.path() + "\"");
        }
        Map<String, ?> input = asStringMap(m);
        Document doc = new Document();
        for (PathSpec c : p.children()) {
            if (c.path().equals("_id")) {
                doc.put("_id", input.containsKey("_id") ? cast(model, c, input.get("_id")) : defaultValue(model, c));
            }
        }
        for (PathSpec c : p.children()) {
            if (!c.path().equals("_id")) {
                put(model, doc, c, input);
            }
        }
        return doc;
    }

    // ---- find -------------------------------------------------------------------------------------------------------

    /**
     * {@code Model.findOne(filter).select(select).lean()}: the filter cast as Mongoose casts it, and Mongoose's default
     * projection, which leaves out every {@code select: false} path unless {@code select} opts back in with
     * {@code +path}. Only {@code +path} selects are ported; anything else is refused.
     */
    public @Nullable Document findOne(
            MongoDatabase db, String modelName, Map<String, ?> filter, @Nullable String select) {
        Model model = model(modelName);
        return db.getCollection(model.collection())
                .find(castFilter(model, filter))
                .projection(projection(model, select))
                .first();
    }

    /** {@code Model.find(filter).select(select).lean()}, in the server's order (no sort). */
    public List<Document> find(MongoDatabase db, String modelName, Map<String, ?> filter, @Nullable String select) {
        Model model = model(modelName);
        return db.getCollection(model.collection())
                .find(castFilter(model, filter))
                .projection(projection(model, select))
                .into(new ArrayList<>());
    }

    /** {@code Model.findById(id).select(select).lean()}. */
    public @Nullable Document findById(MongoDatabase db, String modelName, Object id, @Nullable String select) {
        Map<String, Object> filter = new HashMap<>();
        filter.put("_id", id);
        return findOne(db, modelName, filter, select);
    }

    /** The exclusion projection Mongoose sends for {@code select: false} paths; null when there is none. */
    @Nullable Document projection(Model model, @Nullable String select) {
        java.util.Set<String> opted = new java.util.HashSet<>();
        List<String> included = new ArrayList<>();
        if (select != null) {
            for (String token : WHITESPACE.split(select.trim())) {
                if (token.isEmpty()) {
                    continue;
                }
                if (token.startsWith("+") && token.length() > 1) {
                    opted.add(token.substring(1));
                } else if (!token.startsWith("-") && !token.startsWith("+")) {
                    included.add(token);
                } else {
                    throw new WriteError(model.name() + ": select '" + token + "' is not ported (+path or path)");
                }
            }
        }
        if (!included.isEmpty()) {
            if (!opted.isEmpty()) {
                throw new WriteError(model.name() + ": a select mixing +path and path is not ported");
            }
            // an inclusion: only these paths (and _id), select:false ones too when named
            Document in = new Document();
            included.forEach(f -> in.put(f, 1));
            return in;
        }
        Document out = new Document();
        for (PathSpec p : model.paths()) {
            if (p.hidden() && !opted.contains(p.path())) {
                out.put(p.path(), 0);
            }
            if (p.nested() && p.children().stream().anyMatch(PathSpec::hidden)) {
                throw new WriteError(model.name() + ": select:false inside " + p.path() + " is not ported");
            }
        }
        return out.isEmpty() ? null : out;
    }

    // ---- update -----------------------------------------------------------------------------------------------------

    /** {@code Model.updateOne(filter, update, { upsert })}. */
    public UpdateResult updateOne(
            MongoDatabase db, String modelName, Map<String, ?> filter, Map<String, ?> update, boolean upsert) {
        Model model = model(modelName);
        return db.getCollection(model.collection())
                .updateOne(
                        castFilter(model, filter),
                        castUpdate(model, update, upsert),
                        new UpdateOptions().upsert(upsert));
    }

    /** {@code Model.updateMany(filter, update)}. */
    public UpdateResult updateMany(MongoDatabase db, String modelName, Map<String, ?> filter, Map<String, ?> update) {
        Model model = model(modelName);
        return db.getCollection(model.collection())
                .updateMany(castFilter(model, filter), castUpdate(model, update, false));
    }

    /** Mongoose casts a filter's top-level equality values by the schema (operators other than equality stay as given). */
    Document castFilter(Model model, Map<String, ?> filter) {
        Document out = new Document();
        filter.forEach((k, v) -> {
            PathSpec p = top(model, k);
            if (p == null) {
                out.put(k, v);
            } else if (v instanceof Map<?, ?> ops
                    && !ops.isEmpty()
                    && ops.keySet().stream().allMatch(o -> String.valueOf(o).startsWith("$"))) {
                out.put(k, castOperators(model, p, asStringMap(ops)));
            } else {
                out.put(k, v instanceof Map<?, ?> ? v : castValue(model, p, v));
            }
        });
        return out;
    }

    /** A query operator's value, cast as Mongoose casts it ($in/$nin element by element; comparisons as the path). */
    private Document castOperators(Model model, PathSpec p, Map<String, ?> ops) {
        PathSpec element = "Array".equals(p.instance()) && p.items() != null ? p.items() : p;
        Document out = new Document();
        ops.forEach((op, v) -> {
            switch (op) {
                case "$in", "$nin" -> {
                    List<Object> cast = new ArrayList<>();
                    for (Object e : v instanceof List<?> l ? l : List.of(v)) {
                        cast.add(castValue(model, element, e));
                    }
                    out.put(op, cast);
                }
                case "$ne", "$eq", "$gt", "$gte", "$lt", "$lte" -> out.put(op, castValue(model, element, v));
                case "$exists" -> out.put(op, v);
                default -> throw new WriteError(model.name() + ": query operator " + op + " is not ported");
            }
        });
        return out;
    }

    /** BaseRepository's soft-delete filter: {@code isDeleted: { $ne: true }} on a model that has the path. */
    public Map<String, Object> notDeleted(String modelName, Map<String, ?> criteria) {
        Map<String, Object> out = new LinkedHashMap<>(criteria);
        if (top(model(modelName), "isDeleted") != null) {
            out.put("isDeleted", Map.of("$ne", true));
        }
        return out;
    }

    /** The update as Mongoose sends it: values cast, {@code updatedAt} added to {@code $set}. */
    Document castUpdate(Model model, Map<String, ?> update, boolean upsert) {
        if (upsert && (model.createdAt() != null || model.versionKey() != null)) {
            throw new WriteError(model.name() + ": an upsert on a timestamped or versioned model is not ported yet");
        }
        Document out = new Document();
        update.forEach((op, fields) -> {
            if (!(fields instanceof Map<?, ?> m) || !op.startsWith("$")) {
                throw new WriteError(model.name() + ": only operator updates are ported");
            }
            Document cast = new Document();
            asStringMap(m).forEach((k, v) -> {
                PathSpec p = top(model, k);
                cast.put(
                        k,
                        p != null && (op.equals("$set") || op.equals("$max") || op.equals("$min"))
                                ? cast(model, p, v)
                                : v);
            });
            out.put(op, cast);
        });
        if (model.updatedAt() != null) {
            Document set = out.get("$set", Document.class);
            if (set == null) {
                set = new Document();
                out.put("$set", set);
            }
            set.put(model.updatedAt(), Date.from(clock.instant()));
        }
        return out;
    }

    private static @Nullable PathSpec top(Model model, String key) {
        for (PathSpec p : model.paths()) {
            if (p.path().equals(key)) {
                return p;
            }
        }
        return null;
    }
}
