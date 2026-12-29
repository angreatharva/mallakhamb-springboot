package com.mallakhamb.platform.mongo;

import com.mallakhamb.kernel.number.JsNumber;
import com.mallakhamb.platform.json.JsValues;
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
import java.util.Objects;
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
    public static class WriteError extends RuntimeException {
        private static final long serialVersionUID = 1L;

        WriteError(String message) {
            super(message);
        }
    }

    /** A Mongoose CastError: a value that is not an ObjectId; Node answers 400 INVALID_INPUT "Invalid <path>: <value>". */
    public static final class CastFailed extends WriteError {
        private static final long serialVersionUID = 1L;
        private final String path;
        private final transient Object value;

        CastFailed(String path, Object value, String where) {
            super("Cast to ObjectId failed for value \"" + value + "\" at path \"" + where + "\"");
            this.path = path;
            this.value = value;
        }

        public String path() {
            return path;
        }

        public Object value() {
            return value;
        }
    }

    /**
     * Mongoose's ValidationError: {@code `${model} validation failed: ${path}: ${message}, ...`}, and each path's
     * error ({@code kind}, {@code message}) in the order Mongoose reports them. Node's error handler answers it with
     * 400 VALIDATION_ERROR and {@code details} {path: message}.
     */
    public static final class ValidationFailed extends WriteError {
        private static final long serialVersionUID = 1L;
        private final transient Map<String, FieldError> errors;

        ValidationFailed(String model, Map<String, FieldError> errors) {
            super((model.isEmpty() ? "Validation failed: " : model + " validation failed: ")
                    + String.join(
                            ", ",
                            errors.entrySet().stream()
                                    .map(e -> e.getKey() + ": " + e.getValue().message())
                                    .toList()));
            this.errors = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(errors));
        }

        public Map<String, FieldError> errors() {
            return errors;
        }
    }

    /** One path's validation error. */
    public record FieldError(String kind, String message) {}

    /** One of a path's validators, as gen-models exports it. */
    record Validator(
            String type,
            @Nullable String message,
            @Nullable JsonNode value,
            java.util.regex.@Nullable Pattern regexp,
            @Nullable String fn) {}

    /** An enum's {@code null} member (the enum lists are immutable and hold no null). */
    static final String NULL_ENUM = "\u0000null";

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
            List<Validator> validators,
            @Nullable String ref,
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
        for (JsonNode p : list) {
            PathSpec spec = path(p);
            PathSpec last = out.isEmpty() ? null : out.getLast();
            // gen-models lists a Map twice: the Map, then its values' schema as a nested `$*`; one spec, the values
            // as its items
            if (last != null
                    && "Map".equals(last.instance())
                    && spec.nested()
                    && spec.path().equals(last.path())
                    && spec.children().size() == 1
                    && "$*".equals(spec.children().getFirst().path())) {
                out.set(
                        out.size() - 1,
                        new PathSpec(
                                last.path(),
                                last.instance(),
                                last.defaultSpec(),
                                last.enumValues(),
                                last.lowercase(),
                                last.uppercase(),
                                last.trim(),
                                last.required(),
                                last.hidden(),
                                last.validators(),
                                last.ref(),
                                spec.children().getFirst(),
                                List.of(),
                                false));
                continue;
            }
            out.add(spec);
        }
        return List.copyOf(out);
    }

    private static List<Validator> validators(JsonNode p) {
        List<Validator> out = new ArrayList<>();
        if (p.has("validators")) {
            for (JsonNode v : p.get("validators")) {
                java.util.regex.Pattern re = null;
                if (v.has("regexp")) {
                    String flags = v.get("regexp").path("flags").asString("");
                    if (!flags.replace("i", "").isEmpty()) {
                        throw new IllegalStateException("regexp flags " + flags + " not ported");
                    }
                    re = java.util.regex.Pattern.compile(
                            v.get("regexp").get("source").asString(),
                            flags.contains("i") ? java.util.regex.Pattern.CASE_INSENSITIVE : 0);
                }
                out.add(new Validator(
                        v.get("type").asString(),
                        v.has("message") ? v.get("message").asString() : null,
                        v.get("value"),
                        re,
                        v.has("fn") ? v.get("fn").asString() : null));
            }
        }
        return List.copyOf(out);
    }

    private static PathSpec path(JsonNode p) {
        List<String> enums = new ArrayList<>();
        if (p.has("enum")) {
            p.get("enum").forEach(e -> enums.add(e.isNull() ? NULL_ENUM : e.asString()));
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
                validators(p),
                p.has("ref") ? p.get("ref").asString() : null,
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
        return document(modelName, input, Map.of());
    }

    /**
     * The document Mongoose would save, its keys in Mongoose's own order (the server moves {@code _id} first when it
     * stores it): the schema's paths in order, {@code _id} where the schema has it; then the document arrays and
     * {@code Date.now} defaults in Mongoose's second pass ({@code levelTeams}); then what a pre-validate hook set
     * ({@code setByHooks}, e.g. a player's {@code loginId}); validated; then the timestamps and the version key, which
     * {@code save()} adds. {@link #toObject} is this order.
     */
    public Document document(String modelName, Map<String, ?> input, Map<String, ?> setByHooks) {
        Model model = model(modelName);
        Document doc = new Document();
        List<PathSpec> deferred = new ArrayList<>();
        Map<String, FieldError> castErrors = new LinkedHashMap<>();
        for (PathSpec p : model.paths()) {
            String name = p.path();
            if (name.equals(model.createdAt()) || name.equals(model.updatedAt()) || name.equals(model.versionKey())) {
                continue;
            }
            if (name.equals("_id")) {
                doc.put("_id", input.containsKey("_id") ? cast(model, p, input.get("_id")) : defaultValue(model, p));
                continue;
            }
            // a function default (a document array's, Date.now) is applied after the given values are set
            if (!input.containsKey(name) && (documentArrayDefault(p) || dateNowDefault(p))) {
                deferred.add(p);
                continue;
            }
            if ("Number".equals(String.valueOf(p.instance()))
                    && (input.get(name) instanceof String || input.get(name) instanceof Double d && Double.isNaN(d))) {
                try {
                    put(model, doc, p, input);
                } catch (WriteError e) {
                    // Mongoose keeps a failed cast as that path's validation error, reported first
                    castErrors.put(
                            name,
                            new FieldError(
                                    "Number",
                                    "Cast to Number failed for value \"" + input.get(name) + "\" (type "
                                            + (input.get(name) instanceof String ? "string" : "number")
                                            + ") at path \"" + name + "\""));
                }
                continue;
            }
            put(model, doc, p, input);
        }
        for (PathSpec p : deferred) {
            put(model, doc, p, input);
        }
        setByHooks.forEach((k, v) -> {
            PathSpec p = top(model, k);
            doc.put(k, p == null ? v : cast(model, p, v));
        });
        if (castErrors.isEmpty()) {
            validate(model, doc);
        } else {
            Map<String, FieldError> errors = new LinkedHashMap<>(castErrors);
            try {
                validate(model, doc);
            } catch (ValidationFailed e) {
                e.errors().forEach(errors::putIfAbsent);
            }
            throw new ValidationFailed(model.name(), errors);
        }
        Date now = Date.from(clock.instant());
        if (model.createdAt() != null) {
            doc.put(model.createdAt(), now);
        }
        if (model.updatedAt() != null) {
            doc.put(model.updatedAt(), now);
        }
        if (model.versionKey() != null) {
            doc.put(model.versionKey(), 0);
        }
        return doc;
    }

    /** A document array's default (Mongoose's wrapper around SchemaArray's), applied after the input is set. */
    private static boolean documentArrayDefault(PathSpec p) {
        JsonNode d = p.defaultSpec();
        return d != null && d.has("fn") && d.get("fn").asString().startsWith("function() { let arr = fn.call(this);");
    }

    /** {@code default: Date.now}: a function default, which Mongoose applies after the given values are set. */
    private static boolean dateNowDefault(PathSpec p) {
        JsonNode d = p.defaultSpec();
        return d != null && d.has("fn") && d.get("fn").asString().equals("Date.now");
    }

    // ---- validation -------------------------------------------------------------------------------------------------

    /**
     * {@code doc.validate()}: each path's validators in order, the first failure being the path's error. Paths are
     * reported as Mongoose reports them: first the required paths the document does not have (Mongoose's "require"
     * state, built by {@code schema.requiredPaths()}, which walks the schema backwards), then every other path in
     * schema order, then the elements of arrays of plain values.
     */
    void validate(Model model, Document doc) {
        validate(model, doc, java.util.Set.of());
    }

    /** {@link #validate(Model, Document)} without the paths the load did not select (Mongoose skips those). */
    void validate(Model model, Document doc, java.util.Set<String> unselected) {
        List<Object[]> leaves = new ArrayList<>(); // {fullPath, PathSpec, container}
        collect(model.paths(), doc, "", leaves);
        leaves.removeIf(leaf -> unselected.contains((String) leaf[0]) && !doc.containsKey((String) leaf[0]));
        List<Object[]> missingRequired = new ArrayList<>();
        List<Object[]> rest = new ArrayList<>();
        for (Object[] leaf : leaves) {
            PathSpec p = (PathSpec) leaf[1];
            Map<?, ?> at = (Map<?, ?>) leaf[2];
            boolean required = p.validators().stream().anyMatch(v -> v.type().equals("required"));
            (required && !at.containsKey(p.path()) ? missingRequired : rest).add(leaf);
        }
        java.util.Collections.reverse(missingRequired);
        Map<String, FieldError> errors = new LinkedHashMap<>();
        for (List<Object[]> group : List.of(missingRequired, rest)) {
            for (Object[] leaf : group) {
                PathSpec p = (PathSpec) leaf[1];
                Map<?, ?> at = (Map<?, ?>) leaf[2];
                for (Validator v : p.validators()) {
                    FieldError e =
                            check(model, p, v, (String) leaf[0], at.containsKey(p.path()), at.get(p.path()), doc);
                    if (e != null) {
                        errors.put((String) leaf[0], e);
                        break;
                    }
                }
            }
        }
        for (Object[] leaf : leaves) {
            PathSpec p = (PathSpec) leaf[1];
            checkElements(model, p, (String) leaf[0], ((Map<?, ?>) leaf[2]).get(p.path()), doc, errors);
        }
        if (!errors.isEmpty()) {
            throw new ValidationFailed(model.name(), errors);
        }
    }

    /** An array of plain values: each element's own validators, reported as {@code path.0} after every other path. */
    private void checkElements(
            Model model,
            PathSpec p,
            String path,
            @Nullable Object value,
            Document root,
            Map<String, FieldError> errors) {
        PathSpec item = p.items();
        // shortcut: a document array's elements are not checked here, the services check what a caller can send in one
        if (item == null || !item.children().isEmpty() || !(value instanceof List<?> list)) {
            return;
        }
        for (int i = 0; i < list.size(); i++) {
            for (Validator v : item.validators()) {
                FieldError e = check(model, item, v, path + "." + i, true, list.get(i), root);
                if (e != null) {
                    errors.put(path + "." + i, e);
                    break;
                }
            }
        }
    }

    /** The schema's leaf paths in order, each with the map that holds it. */
    private static void collect(List<PathSpec> paths, Map<?, ?> at, String prefix, List<Object[]> out) {
        for (PathSpec p : paths) {
            if (p.nested()) {
                Object sub = at.get(p.path());
                collect(p.children(), sub instanceof Map<?, ?> m ? m : Map.of(), prefix + p.path() + ".", out);
            } else {
                out.add(new Object[] {prefix + p.path(), p, at});
            }
        }
    }

    private @Nullable FieldError check(
            Model model, PathSpec p, Validator v, String path, boolean present, @Nullable Object value, Document root) {
        String type = v.type();
        if (type.equals("required")) {
            if (v.fn() != null && !port(model, path, v.fn()).test(value, root)) {
                return null; // required only when the function says so
            }
            boolean ok = "String".equals(p.instance())
                    ? value instanceof String s && !s.isEmpty()
                    : "Boolean".equals(p.instance()) ? value instanceof Boolean : value != null;
            return ok ? null : error(v, "required", path, value, "Path `{PATH}` is required.");
        }
        if (!present) {
            return null; // Mongoose runs no other validator on undefined
        }
        boolean ok = switch (type) {
            case "minlength" ->
                value == null
                        || length(value)
                                >= java.util.Objects.requireNonNull(v.value()).asInt();
            case "maxlength" ->
                value == null
                        || length(value)
                                <= java.util.Objects.requireNonNull(v.value()).asInt();
            case "min" ->
                value == null
                        || number(value)
                                >= java.util.Objects.requireNonNull(v.value()).asDouble();
            case "max" ->
                value == null
                        || number(value)
                                <= java.util.Objects.requireNonNull(v.value()).asDouble();
            // string.js and number.js enumValidator: v == null || values.includes(v)
            case "enum" -> value == null || p.enumValues().contains(JsValues.string(value));
            case "regexp" ->
                value == null
                        || "".equals(value)
                        || java.util.Objects.requireNonNull(v.regexp())
                                .matcher(JsValues.string(value))
                                .find();
            case "user defined" ->
                port(model, path, java.util.Objects.requireNonNull(v.fn())).test(value, root);
            default -> throw new WriteError(model.name() + "." + path + ": validator " + type + " is not ported");
        };
        if (ok) {
            return null;
        }
        return error(v, type, path, value, "Validator failed for path `{PATH}` with value `{VALUE}`");
    }

    private static MongooseValidators.Fn port(Model model, String path, String fn) {
        MongooseValidators.Fn port = MongooseValidators.PORTS.get(fn);
        if (port == null) {
            throw new WriteError(model.name() + "." + path + ": validator function not ported: " + fn);
        }
        return port;
    }

    /** The message with Mongoose's {PATH}, {VALUE}, {LENGTH} and the validator's own value filled in. */
    private static FieldError error(Validator v, String kind, String path, @Nullable Object value, String fallback) {
        String m = v.message() != null ? v.message() : fallback;
        m = m.replace("{PATH}", path).replace("{VALUE}", value == null ? "null" : JsValues.string(value));
        if (value instanceof String s) {
            m = m.replace("{LENGTH}", String.valueOf(s.length()));
        }
        JsonNode n = v.value();
        if (n != null) {
            String text = n.isNumber() ? JsNumber.toString(n.asDouble()) : n.asString();
            m = m.replace("{MINLENGTH}", text)
                    .replace("{MAXLENGTH}", text)
                    .replace("{MIN}", text)
                    .replace("{MAX}", text);
        }
        return new FieldError(kind, m);
    }

    private static int length(Object v) {
        return v instanceof String s
                ? s.length()
                : v instanceof List<?> l ? l.size() : JsValues.string(v).length();
    }

    private static double number(Object v) {
        return v instanceof Number n ? n.doubleValue() : Double.NaN;
    }

    /**
     * Saves a document {@link #document} built (and a save hook then changed: a password hashed), as
     * {@code doc.save()} inserts it. Returns it.
     */
    public Document insertDocument(MongoDatabase db, String modelName, Document doc) {
        db.getCollection(model(modelName).collection()).insertOne(doc);
        return doc;
    }

    /**
     * {@code doc.toObject()} of a document {@link #document} built and saved: its keys in schema order, which puts
     * {@code _id} after the schema's own paths and before the timestamps and version key.
     */
    public Map<String, Object> toObject(String modelName, Document doc) {
        Map<String, Object> out = new LinkedHashMap<>(doc); // document() builds Mongoose's own order
        for (PathSpec p : model(modelName).paths()) {
            // toObject() keeps a Map path a JS Map, which res.json writes as {}
            if ("Map".equals(p.instance()) && out.get(p.path()) != null) {
                out.put(p.path(), new Document());
            }
        }
        return out;
    }

    /**
     * {@code doc.toObject()} of a document loaded with every path (a hydrated document, not {@code .lean()}): the
     * schema's top-level paths in schema order, a missing one given its default as Mongoose's init does; keys the
     * schema does not have after them, as stored.
     */
    /**
     * {@code toObject()} of a document loaded with a select ({@code +password}, as {@code updateById} loads one for a
     * password change): Mongoose builds every path in schema order first, so the stored keys take the schema's order,
     * a missing one its default; keys the schema lacks after them.
     */
    public Map<String, Object> hydratedSelected(String modelName, Map<String, Object> doc) {
        Model model = model(modelName);
        Map<String, Object> out = new LinkedHashMap<>();
        for (PathSpec p : model.paths()) {
            String name = p.path();
            if (p.nested()) {
                out.put(name, hydratedNested(model, p, doc.get(name)));
            } else if (doc.containsKey(name)) {
                out.put(name, doc.get(name));
            } else {
                Object d = defaultValue(model, p);
                if (d != ABSENT) {
                    out.put(name, d);
                }
            }
        }
        doc.forEach(out::putIfAbsent);
        return out;
    }

    /** {@code toObject()} of a document loaded without a select (see the overload). */
    public Map<String, Object> hydrated(String modelName, Map<String, Object> doc) {
        Model model = model(modelName);
        return hydrated(model, model.paths(), doc);
    }

    /**
     * Init's order: the nested objects the stored document lacks first ({@code $__buildDoc}'s skeleton), then the
     * defaults of the other paths it lacks (schema order, a document array's default left for later), then the stored
     * keys as stored, then those document-array defaults; a nested object and each subdocument the same way. A Map
     * path is a JS Map in {@code toObject()}, which JSON writes as {}.
     */
    private Map<String, Object> hydrated(Model model, List<PathSpec> paths, Map<String, Object> doc) {
        Map<String, Object> out = new LinkedHashMap<>();
        List<PathSpec> deferred = new ArrayList<>();
        // $__buildDoc's skeleton: every nested object first, stored or not
        for (PathSpec p : paths) {
            if (p.nested()) {
                out.put(p.path(), hydratedNested(model, p, doc.get(p.path())));
            }
        }
        for (PathSpec p : paths) {
            String name = p.path();
            if (doc.containsKey(name) || name.equals("_id") || p.nested()) {
                continue;
            }
            if (documentArrayDefault(p)) {
                deferred.add(p);
            } else {
                Object d = defaultValue(model, p);
                // toObject() minimizes: an empty object (a Mixed default of {}) is left out
                boolean empty = d instanceof Map<?, ?> dm && dm.isEmpty() && !"Map".equals(p.instance());
                if (d != ABSENT && !(empty && model.minimize())) {
                    out.put(name, d);
                }
            }
        }
        for (Map.Entry<String, Object> e : doc.entrySet()) {
            PathSpec p = paths.stream()
                    .filter(x -> x.path().equals(e.getKey()))
                    .findFirst()
                    .orElse(null);
            Object v = e.getValue();
            if (p != null && p.nested()) {
                continue; // placed with the skeleton
            } else if (p != null
                    && "Array".equals(p.instance())
                    && p.items() != null
                    && "Embedded".equals(p.items().instance())
                    && v instanceof List<?> l) {
                List<Object> subs = new ArrayList<>();
                for (Object item : l) {
                    subs.add(
                            item instanceof Map<?, ?> sm
                                    ? hydrated(model, p.items().children(), asObjectMap(sm))
                                    : item);
                }
                v = subs;
            }
            out.put(e.getKey(), v);
        }
        for (PathSpec p : deferred) {
            Object d = defaultValue(model, p);
            if (d != ABSENT) {
                out.put(p.path(), d);
            }
        }
        for (PathSpec p : paths) {
            if ("Map".equals(p.instance()) && out.get(p.path()) != null) {
                out.put(p.path(), new Document());
            }
        }
        return out;
    }

    private boolean emptyObjectDefault(Model model, PathSpec p) {
        if ("Map".equals(p.instance()) || p.nested()) {
            return false;
        }
        Object d = defaultValue(model, p);
        return d instanceof Map<?, ?> m && m.isEmpty();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asObjectMap(Map<?, ?> m) {
        return (Map<String, Object>) m;
    }

    /** A nested object as init leaves it: each missing child's default (schema order), then the stored keys. */
    private Document hydratedNested(Model model, PathSpec p, @Nullable Object stored) {
        Document sub = new Document();
        Map<?, ?> given = stored instanceof Map<?, ?> m ? m : Map.of();
        for (PathSpec c : p.children()) {
            if (given.containsKey(c.path())) {
                continue;
            }
            if (c.nested()) {
                sub.put(c.path(), hydratedNested(model, c, null));
            } else {
                Object d = defaultValue(model, c);
                if (d != ABSENT) {
                    sub.put(c.path(), d);
                }
            }
        }
        given.forEach((k, v) -> sub.put(String.valueOf(k), v));
        return sub;
    }

    /** {@code doc.set(path, undefined)}: the path removed ({@code $unset} on save). */
    public static final Object UNSET = new Object() {
        @Override
        public String toString() {
            return "undefined";
        }
    };

    /**
     * {@code const doc = await Model.findById(id).select(select); doc.set(changes); await doc.save()}, as Mongoose
     * does it. The document is hydrated (defaults for the missing paths the select loaded); {@code changes} are cast
     * ({@link #UNSET} removes a path; a nested object set whole keeps its known keys in the given order, its other
     * children at their defaults); {@code preValidate} may change the document (a model's pre-validate hook); the
     * whole document is validated; {@code beforeSave} may change the modified values (the password hook). Then one
     * {@code updateOne}: {@code $set} of the modified paths and of every default that is not null (Mongoose saves
     * those), {@code updatedAt}; {@code $unset} of removed paths. Returns the document as {@code toObject()} shows it.
     */
    public Map<String, Object> setAndSave(
            MongoDatabase db,
            String modelName,
            Document stored,
            @Nullable String select,
            Map<String, ?> changes,
            java.util.function.Consumer<Map<String, Object>> preValidate,
            java.util.function.Consumer<Document> beforeSave) {
        Model model = model(modelName);
        java.util.Set<String> opted = new java.util.HashSet<>();
        if (select != null) {
            for (String f : select.trim().split("\\s+")) {
                if (f.startsWith("+")) {
                    opted.add(f.substring(1));
                }
            }
        }
        Map<String, Object> doc = new LinkedHashMap<>();
        java.util.Set<String> defaulted = new java.util.LinkedHashSet<>();
        for (PathSpec p : model.paths()) {
            String name = p.path();
            if (p.hidden() && !opted.contains(name)) {
                continue;
            }
            if (p.nested()) {
                doc.put(name, hydratedNested(model, p, stored.get(name)));
            } else if (stored.containsKey(name)) {
                doc.put(name, stored.get(name));
            } else {
                Object d = defaultValue(model, p);
                if (d != ABSENT) {
                    doc.put(name, d);
                    if (d != null && !name.equals("_id")) {
                        defaulted.add(name);
                    }
                }
            }
        }
        stored.forEach(doc::putIfAbsent);
        Map<String, Object> before = new LinkedHashMap<>(doc);

        for (Map.Entry<String, ?> e : changes.entrySet()) {
            PathSpec p = top(model, e.getKey());
            if (p == null) {
                continue; // strict
            }
            Object v = e.getValue();
            if (v == UNSET) {
                doc.remove(e.getKey());
            } else if (p.nested() && v instanceof Map<?, ?> m) {
                Document sub = new Document();
                asStringMap(m).forEach((k, cv) -> {
                    for (PathSpec c : p.children()) {
                        if (c.path().equals(k)) {
                            sub.put(k, castValue(model, c, cv));
                        }
                    }
                });
                for (PathSpec c : p.children()) {
                    if (!sub.containsKey(c.path()) && !c.nested()) {
                        Object d = defaultValue(model, c);
                        if (d != ABSENT) {
                            sub.put(c.path(), d);
                        }
                    }
                }
                doc.put(e.getKey(), sub);
            } else {
                doc.put(e.getKey(), cast(model, p, v));
            }
        }
        preValidate.accept(doc);
        Document check = new Document(doc);
        java.util.Set<String> unselected = new java.util.HashSet<>();
        for (PathSpec p : model.paths()) {
            if (p.hidden() && !opted.contains(p.path())) {
                unselected.add(p.path());
            }
        }
        validate(model, check, unselected);

        Document set = new Document();
        List<String> unset = new ArrayList<>();
        for (Map.Entry<String, Object> e : doc.entrySet()) {
            String k = e.getKey();
            boolean wasThere = before.containsKey(k);
            Object was = before.get(k);
            PathSpec tp = top(model, k);
            boolean nestedUntouched =
                    tp != null && tp.nested() && !stored.containsKey(k) && java.util.Objects.equals(was, e.getValue());
            if (nestedUntouched) {
                continue; // a nested object only init made: nothing stored, nothing to save
            }
            if (!wasThere || !java.util.Objects.equals(was, e.getValue())) {
                set.put(k, e.getValue());
            }
        }
        for (String k : before.keySet()) {
            if (!doc.containsKey(k) && stored.containsKey(k)) {
                unset.add(k);
            }
        }
        beforeSave.accept(set);
        set.forEach(doc::put);
        for (String k : defaulted) {
            if (!set.containsKey(k) && doc.containsKey(k)) {
                set.put(k, doc.get(k));
            }
        }
        if (model.updatedAt() != null) {
            Date now = Date.from(clock.instant());
            set.put(model.updatedAt(), now);
            doc.put(model.updatedAt(), now);
        }
        Document update = new Document();
        if (!set.isEmpty()) {
            update.put("$set", set);
        }
        if (!unset.isEmpty()) {
            Document u = new Document();
            unset.forEach(k -> u.put(k, ""));
            update.put("$unset", u);
        }
        if (!update.isEmpty()) {
            db.getCollection(model.collection()).updateOne(new Document("_id", stored.get("_id")), update);
        }
        return doc;
    }

    /**
     * {@code doc.save()} of a hydrated document whose changes the caller names by path, Mongoose's delta: {@code set}
     * (dotted paths into a document array allowed) and {@code unset}, plus every top-level default the stored document
     * lacks that is not null (an empty object minimized), and the version key incremented when a value set is an
     * array, as Mongoose does. Timestamps and hooks are the caller's (put them in {@code set}).
     *
     * <p>shortcut: the document is not validated and values are not cast by their paths (numbers only take js-bson's
     * int32 form); fine while callers bound what they write (the score correction does), revisit for a caller that
     * writes raw user input.
     */
    public void saveTracked(
            MongoDatabase db, String modelName, Document stored, Map<String, ?> set, List<String> unset) {
        Model model = model(modelName);
        Document sets = new Document();
        set.forEach((k, v) -> sets.put(k, mixed(v))); // js-bson: an integral number is an int32
        for (PathSpec p : model.paths()) {
            String name = p.path();
            if (stored.containsKey(name)
                    || sets.containsKey(name)
                    || name.equals("_id")
                    || name.equals(model.versionKey())
                    || p.nested()) {
                continue;
            }
            Object d = defaultValue(model, p);
            if (d != ABSENT && d != null && !(model.minimize() && emptyObjectDefault(model, p))) {
                sets.put(name, d);
            }
        }
        Document update = new Document("$set", sets);
        if (!unset.isEmpty()) {
            Document u = new Document();
            unset.forEach(k -> u.put(k, ""));
            update.put("$unset", u);
        }
        if (model.versionKey() != null && set.values().stream().anyMatch(v -> v instanceof List<?>)) {
            update.put("$inc", new Document(model.versionKey(), 1)); // only a save that sets an array is versioned
        }
        db.getCollection(model.collection()).updateOne(new Document("_id", stored.get("_id")), update);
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
            // Mongoose sets the given keys, then defaults the rest: each group in the schema's order
            for (PathSpec c : p.children()) {
                if (subInput.containsKey(c.path())) {
                    put(model, sub, c, subInput);
                }
            }
            for (PathSpec c : p.children()) {
                if (!sub.containsKey(c.path())) {
                    put(model, sub, c, subInput);
                }
            }
            if (!sub.isEmpty() || !model.minimize()) {
                doc.put(name, sub);
            }
            return;
        }
        if (input.containsKey(name)) {
            Object value = cast(model, p, given);
            if (model.minimize() && isMixed(p) && value instanceof Map<?, ?> m) {
                // minimize: an object left empty (once its own empty objects are gone) is not stored
                Document kept = minimized(m);
                if (kept.isEmpty()) {
                    return;
                }
                value = kept;
            }
            doc.put(name, value);
            return;
        }
        Object d = defaultValue(model, p);
        if (d != ABSENT) {
            doc.put(name, d);
        }
    }

    private static final Object ABSENT = new Object();

    /** A Mixed path (no instance Mongoose casts to): what {@code minimize} reaches into. */
    private static boolean isMixed(PathSpec p) {
        return p.instance() == null || "Mixed".equals(p.instance());
    }

    /**
     * Mongoose's minimizing {@code clone} on save: empty objects removed, recursively, also inside arrays; an object
     * that is itself an array element is kept even when empty (clone.js {@code isArrayChild}).
     */
    private static Document minimized(Map<?, ?> m) {
        Document out = new Document();
        m.forEach((k, v) -> {
            Object kept = minimizedChild(v);
            if (!(kept instanceof Document d && d.isEmpty())) {
                out.put(String.valueOf(k), kept);
            }
        });
        return out;
    }

    private static @Nullable Object minimizedChild(@Nullable Object v) {
        if (v instanceof Map<?, ?> sub) {
            return minimized(sub);
        }
        if (v instanceof List<?> l) {
            List<@Nullable Object> out = new ArrayList<>();
            l.forEach(e -> out.add(minimizedChild(e)));
            return out;
        }
        return v;
    }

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
        // An array path's own default (SchemaArray's defaultFn, or the document-array wrapper around it) is [].
        if ("Array".equals(p.instance())
                && (fn.equals("defaultFn") || fn.startsWith("function() { let arr = fn.call(this);"))) {
            return new ArrayList<>();
        }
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
        return castValue(model, p, value); // enums are checked when the document is validated
    }

    /** The cast alone: a query value is cast (setters included: trim, lowercase) but never validated. */
    @Nullable Object castValue(Model model, PathSpec p, @Nullable Object value) {
        if (value == null) {
            return null;
        }
        if (p.nested() && value instanceof Map<?, ?> m) {
            // a nested object set whole (an update's $set): its keys in the given order, each cast by its own path;
            // keys the schema does not have dropped (strict)
            Document out = new Document();
            asStringMap(m).forEach((k, v) -> {
                for (PathSpec c : p.children()) {
                    if (c.path().equals(k)) {
                        out.put(k, castValue(model, c, v));
                    }
                }
            });
            return out;
        }
        String where = model.name() + "." + p.path();
        Object out = switch (String.valueOf(p.instance())) {
            case "ObjectId" -> objectId(value, where, p.path());
            // SchemaString.castForQuery: a RegExp goes to the server as it is
            case "String" -> value instanceof org.bson.BsonRegularExpression ? value : string(p, value, where);
            case "Date" -> date(value, where);
            case "Boolean" -> bool(value, where);
            case "Number" -> number(value, where);
            case "Array" -> array(model, p, value);
            case "Embedded" -> embedded(model, p, value);
            case "Map" -> map(model, p, value);
            default -> mixed(value); // Mixed
        };
        return out;
    }

    /** A Mixed value as js-bson serializes it: every integral JS number in it (Java's Double) as int32. */
    private static @Nullable Object mixed(@Nullable Object value) {
        if (value instanceof Double d) {
            return jsBsonNumber(d);
        }
        if (value instanceof Map<?, ?> m) {
            Document out = new Document();
            m.forEach((k, v) -> out.put(String.valueOf(k), mixed(v)));
            return out;
        }
        if (value instanceof List<?> l) {
            List<Object> out = new ArrayList<>(l.size());
            l.forEach(v -> out.add(mixed(v)));
            return out;
        }
        return value;
    }

    private static Object jsBsonNumber(double d) {
        if (d == Math.rint(d) && d >= Integer.MIN_VALUE && d <= Integer.MAX_VALUE && !(d == 0 && 1 / d < 0)) {
            return (int) d;
        }
        return d;
    }

    /** A Map path: each value cast by the Map's {@code of} schema, the keys kept in order. */
    private Object map(Model model, PathSpec p, Object value) {
        if (!(value instanceof Map<?, ?> m) || p.items() == null) {
            return value;
        }
        PathSpec of = p.items();
        Document out = new Document();
        m.forEach((k, v) -> out.put(
                String.valueOf(k),
                v == null
                        ? null
                        : "Embedded".equals(of.instance()) ? embedded(model, of, v) : castValue(model, of, v)));
        return out;
    }

    private static ObjectId objectId(Object value, String where, String path) {
        if (value instanceof ObjectId o) {
            return o;
        }
        if (value instanceof String s && s.matches("[0-9a-fA-F]{24}")) {
            return new ObjectId(s);
        }
        if (value instanceof Map<?, ?> m && m.get("_id") != null) {
            return objectId(m.get("_id"), where, path);
        }
        throw new CastFailed(path, value, where);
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
            // SchemaDate casts with new Date(s): a date alone is UTC midnight (K28: V8's legacy formats are refused)
            double t;
            try {
                t = com.mallakhamb.kernel.time.JsDate.parse(s, java.time.ZoneId.systemDefault());
            } catch (RuntimeException e) {
                t = Double.NaN;
            }
            if (Double.isNaN(t)) {
                throw new WriteError("Cast to date failed for value \"" + s + "\" at path \"" + where + "\"");
            }
            return new Date((long) t);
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
        return jsBsonNumber(d);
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
        return embedded(model, p, value, false);
    }

    /**
     * A subdocument as Mongoose builds it: the sub-schema's order, {@code _id} where the schema has it, a document
     * array's default and a {@code Date.now} default after the rest (as {@link #document} defers it). In an update's cast ({@code $push} through
     * {@code updateOne}) an array path that is not given is left out: Mongoose fills a pushed subdocument's plain
     * defaults and its {@code _id}, not its arrays.
     */
    private Document embedded(Model model, PathSpec p, Object value, boolean update) {
        if (!(value instanceof Map<?, ?> m)) {
            throw new WriteError("Cast to Embedded failed at path \"" + model.name() + "." + p.path() + "\"");
        }
        Map<String, ?> input = asStringMap(m);
        Document doc = new Document();
        List<PathSpec> deferred = new ArrayList<>();
        for (PathSpec c : p.children()) {
            if (c.path().equals("_id")) {
                doc.put("_id", input.containsKey("_id") ? cast(model, c, input.get("_id")) : defaultValue(model, c));
            } else if (!input.containsKey(c.path()) && update && "Array".equals(c.instance())) {
                continue;
            } else if (!input.containsKey(c.path()) && model.minimize() && emptyObjectDefault(model, c)) {
                continue; // minimize: an empty object (a Mixed default of {}) is not saved
            } else if (!input.containsKey(c.path()) && (documentArrayDefault(c) || dateNowDefault(c))) {
                deferred.add(c);
            } else {
                put(model, doc, c, input);
            }
        }
        for (PathSpec c : deferred) {
            put(model, doc, c, input);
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

    /**
     * BaseRepository {@code find(criteria, { select, sort, skip, limit })}: a skip or limit of 0 is not applied, as the
     * repository skips falsy options (a negative skip reaches the server, which refuses it).
     */
    public List<Document> find(
            MongoDatabase db,
            String modelName,
            Map<String, ?> filter,
            @Nullable String select,
            @Nullable Document sort,
            int skip,
            int limit) {
        Model model = model(modelName);
        if (skip < 0) {
            // the Java driver drops a negative skip; Node's sends it and the server refuses it (BadValue, code 2)
            db.runCommand(new Document("find", model.collection())
                    .append("filter", castFilter(model, filter))
                    .append("skip", skip));
        }
        var found = db.getCollection(model.collection())
                .find(castFilter(model, filter))
                .projection(projection(model, select));
        if (sort != null) {
            found = found.sort(sort);
        }
        if (skip != 0) {
            found = found.skip(skip);
        }
        if (limit != 0) {
            found = found.limit(limit);
        }
        return found.into(new ArrayList<>());
    }

    /**
     * A subdocument pushed into a nested document array through {@code updateOne} (a positional {@code $[...]} path):
     * cast as Mongoose casts it (the sub-schema's order, its {@code _id}, no array defaults).
     */
    public Document castPushedEntry(String modelName, String path, Map<String, ?> entry) {
        return castPushedEntry(modelName, path, entry, false);
    }

    /** The same, {@code bySave} for one pushed onto a loaded document and saved (its document arrays defaulted). */
    public Document castPushedEntry(String modelName, String path, Map<String, ?> entry, boolean bySave) {
        Model model = model(modelName);
        PathSpec p = dotted(model, path);
        if (p == null || p.items() == null || !"Embedded".equals(p.items().instance())) {
            throw new WriteError(modelName + "." + path + ": not a document array");
        }
        return embedded(model, p.items(), entry, !bySave);
    }

    /**
     * What {@code save()} of a loaded document writes besides its own change: each top-level default init filled in
     * for a path the stored document lacks (a null default is not written; nor is {@code _id}).
     */
    public Map<String, Object> missingDefaults(String modelName, Map<String, ?> stored) {
        Model model = model(modelName);
        Map<String, Object> out = new LinkedHashMap<>();
        for (PathSpec p : model.paths()) {
            if (stored.containsKey(p.path()) || p.path().equals("_id") || p.nested()) {
                continue;
            }
            Object d = defaultValue(model, p);
            if (d != ABSENT && d != null) {
                out.put(p.path(), d);
            }
        }
        return out;
    }

    /** {@code Model.countDocuments(filter)}. */
    public long count(MongoDatabase db, String modelName, Map<String, ?> filter) {
        Model model = model(modelName);
        return db.getCollection(model.collection()).countDocuments(castFilter(model, filter));
    }

    /** {@code Model.find(filter).select(select).sort(sort).lean()}. */
    public List<Document> find(
            MongoDatabase db, String modelName, Map<String, ?> filter, @Nullable String select, Document sort) {
        Model model = model(modelName);
        return db.getCollection(model.collection())
                .find(castFilter(model, filter))
                .projection(projection(model, select))
                .sort(sort)
                .into(new ArrayList<>());
    }

    /**
     * {@code .populate(path)} on a lean document: the referenced document (its model's default projection) in place of
     * the id, null when there is none; an absent path stays absent.
     */
    public void populate(MongoDatabase db, String modelName, Document doc, String path) {
        populate(db, modelName, List.of(doc), path);
    }

    /** {@code .populate(path)} on a list: every referenced document read in one {@code $in} query, as Mongoose does. */
    public void populate(MongoDatabase db, String modelName, List<Document> docs, String path) {
        populate(db, modelName, docs, path, null);
    }

    /**
     * {@code .populate({ path, select })} on lean documents, every reference read in one {@code $in} query: a single
     * reference becomes the document or null; an array of references keeps the ones found, in order; a path through
     * an array of subdocuments ({@code registeredTeams.team}) fills each subdocument's reference, null when missing.
     */
    public void populate(
            MongoDatabase db, String modelName, List<Document> docs, String path, @Nullable String select) {
        Model model = model(modelName);
        int dot = path.lastIndexOf('.');
        PathSpec p = dot < 0 ? top(model, path) : dotted(model, path);
        PathSpec ref = p != null && "Array".equals(p.instance()) && p.items() != null ? p.items() : p;
        if (ref == null || ref.ref() == null) {
            throw new WriteError(modelName + "." + path + ": not a reference");
        }
        // the documents (or subdocuments) that hold the path, and the key within them
        String key = dot < 0 ? path : path.substring(dot + 1);
        List<Document> holders = new ArrayList<>(docs);
        if (dot >= 0) {
            for (String part : path.substring(0, dot).split("\\.")) {
                List<Document> next = new ArrayList<>();
                for (Document h : holders) {
                    if (h.get(part) instanceof List<?> subs) {
                        subs.forEach(sub -> {
                            if (sub instanceof Document d) {
                                next.add(d);
                            }
                        });
                    }
                }
                holders = next;
            }
        }
        List<Object> ids = new ArrayList<>();
        for (Document h : holders) {
            Object v = h.get(key);
            if (v instanceof List<?> l) {
                l.stream().filter(Objects::nonNull).forEach(ids::add);
            } else if (v != null) {
                ids.add(v);
            }
        }
        Map<String, Document> byId = new HashMap<>();
        if (!ids.isEmpty()) {
            for (Document found : find(db, ref.ref(), Map.of("_id", Map.of("$in", ids)), select)) {
                byId.put(JsValues.string(found.get("_id")), found);
            }
        }
        for (Document h : holders) {
            if (!h.containsKey(key)) {
                continue;
            }
            Object v = h.get(key);
            if (v instanceof List<?> l) {
                List<Object> kept = new ArrayList<>();
                for (Object id : l) {
                    Document found = id == null ? null : byId.get(JsValues.string(id));
                    if (found != null) {
                        kept.add(new Document(found));
                    }
                }
                h.put(key, kept);
            } else {
                Document found = v == null ? null : byId.get(JsValues.string(v));
                h.put(key, found == null ? null : new Document(found));
            }
        }
    }

    /**
     * {@code Model.findOneAndUpdate(filter, update, { new: true, runValidators: true }).lean()}: the update's
     * validators run on its {@code $set} paths only (a ValidationError, "Validation failed: ..."), then the
     * document after the update, with the default projection, or null.
     */
    public @Nullable Document findOneAndUpdate(
            MongoDatabase db, String modelName, Map<String, ?> filter, Map<String, ?> update) {
        return findOneAndUpdate(db, modelName, filter, update, null);
    }

    /** {@link #findOneAndUpdate(MongoDatabase, String, Map, Map)} with {@code { projection }} given as a select string. */
    public @Nullable Document findOneAndUpdate(
            MongoDatabase db, String modelName, Map<String, ?> filter, Map<String, ?> update, @Nullable String select) {
        return findOneAndUpdate(db, modelName, filter, update, select, null);
    }

    /** {@code findOneAndUpdate(filter, update, { new: true, sort })}: the first document in {@code sort} order is the one updated. */
    public @Nullable Document findOneAndUpdate(
            MongoDatabase db,
            String modelName,
            Map<String, ?> filter,
            Map<String, ?> update,
            @Nullable String select,
            @Nullable Document sort) {
        Model model = model(modelName);
        Document cast = castUpdate(model, update, false);
        if (cast.get("$set") instanceof Document set) {
            Map<String, FieldError> errors = new LinkedHashMap<>();
            for (Map.Entry<String, Object> e : set.entrySet()) {
                PathSpec p = top(model, e.getKey());
                if (p == null || e.getKey().equals(model.updatedAt())) {
                    continue;
                }
                if (p.nested() && e.getValue() instanceof Document sub) {
                    for (PathSpec c : p.children()) {
                        if (!sub.containsKey(c.path())) {
                            continue;
                        }
                        String leaf = e.getKey() + "." + c.path();
                        for (Validator v : c.validators()) {
                            FieldError error = check(model, c, v, leaf, true, sub.get(c.path()), new Document());
                            if (error != null) {
                                errors.put(leaf, error);
                                break;
                            }
                        }
                    }
                    continue;
                }
                for (Validator v : p.validators()) {
                    FieldError error = check(model, p, v, e.getKey(), true, e.getValue(), new Document());
                    if (error != null) {
                        errors.put(e.getKey(), error);
                        break;
                    }
                }
                checkElements(model, p, e.getKey(), e.getValue(), new Document(), errors);
            }
            if (!errors.isEmpty()) {
                throw new ValidationFailed("", errors);
            }
        }
        com.mongodb.client.model.FindOneAndUpdateOptions options =
                new com.mongodb.client.model.FindOneAndUpdateOptions()
                        .returnDocument(com.mongodb.client.model.ReturnDocument.AFTER)
                        .projection(projection(model, select));
        if (sort != null) {
            options.sort(sort);
        }
        return db.getCollection(model.collection()).findOneAndUpdate(castFilter(model, filter), cast, options);
    }

    /**
     * {@code doc.set(changes); doc.save()} on a document loaded with {@link #findById}: the changes cast; a path counts
     * as modified when its value differs from the loaded one (a path the load did not select counts as unset); the
     * whole document validated as {@code save()} validates an existing one; then {@code $set} of the modified paths
     * and {@code updatedAt}. {@code beforeSave} is the model's save hook (it may change the modified values: the
     * password hash). Nothing modified, nothing written. Returns the modified paths.
     */
    public List<String> save(
            MongoDatabase db,
            String modelName,
            Document loaded,
            Map<String, ?> changes,
            java.util.function.Consumer<Document> beforeSave) {
        Model model = model(modelName);
        Document set = new Document();
        for (Map.Entry<String, ?> e : changes.entrySet()) {
            PathSpec p = top(model, e.getKey());
            if (p == null) {
                continue; // strict: not a path
            }
            Object value = cast(model, p, e.getValue());
            if (!loaded.containsKey(e.getKey()) || !java.util.Objects.equals(loaded.get(e.getKey()), value)) {
                set.put(e.getKey(), value);
            }
            loaded.put(e.getKey(), value);
        }
        validate(model, loaded);
        if (set.isEmpty()) {
            return List.of();
        }
        beforeSave.accept(set);
        set.keySet().forEach(k -> loaded.put(k, set.get(k)));
        if (model.updatedAt() != null) {
            Date now = Date.from(clock.instant());
            set.put(model.updatedAt(), now);
            loaded.put(model.updatedAt(), now);
        }
        db.getCollection(model.collection())
                .updateOne(new Document("_id", loaded.get("_id")), new Document("$set", set));
        return List.copyOf(set.keySet());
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
        List<String> excluded = new ArrayList<>();
        if (select != null) {
            for (String token : WHITESPACE.split(select.trim())) {
                if (token.isEmpty()) {
                    continue;
                }
                if (token.startsWith("+") && token.length() > 1) {
                    opted.add(token.substring(1));
                } else if (token.startsWith("-") && token.length() > 1) {
                    excluded.add(token.substring(1));
                } else if (!token.startsWith("+")) {
                    included.add(token);
                } else {
                    throw new WriteError(
                            model.name() + ": select '" + token + "' is not ported (+path, -path or path)");
                }
            }
        }
        if (!included.isEmpty()) {
            if (!opted.isEmpty() || !excluded.isEmpty()) {
                throw new WriteError(model.name() + ": a select mixing path with +path or -path is not ported");
            }
            // an inclusion: only these paths (and _id), select:false ones too when named
            Document in = new Document();
            included.forEach(f -> in.put(f, 1));
            return in;
        }
        Document out = new Document();
        excluded.forEach(f -> out.put(f, 0));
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

    /**
     * {@code Model.findOneAndUpdate(filter, update, { new: true, upsert: true, runValidators: true,
     * setDefaultsOnInsert: true }).lean()} on a timestamped, versioned model of top-level paths: Mongoose adds
     * {@code __v: 0} and {@code createdAt} (the same instant as {@code updatedAt}) to {@code $setOnInsert}, then the
     * default of every path neither the filter (by equality) nor the update sets. Validators are not run (the callers
     * build their values).
     */
    public @Nullable Document findOneAndUpsert(
            MongoDatabase db, String modelName, Map<String, ?> filter, Map<String, ?> update) {
        Model model = model(modelName);
        Document cast = castUpdate(model, update, false);
        Document set = cast.get("$set", Document.class);
        Document onInsert = cast.get("$setOnInsert", Document.class);
        if (onInsert == null) {
            onInsert = new Document();
            cast.put("$setOnInsert", onInsert);
        }
        if (model.versionKey() != null && !onInsert.containsKey(model.versionKey())) {
            onInsert.put(model.versionKey(), 0);
        }
        if (model.createdAt() != null && set != null) {
            onInsert.put(model.createdAt(), set.get(model.updatedAt()));
        }
        for (PathSpec p : model.paths()) {
            String path = p.path();
            boolean byFilter = filter.containsKey(path)
                    && !(filter.get(path) instanceof Map<?, ?> m
                            && m.keySet().stream()
                                    .anyMatch(k -> String.valueOf(k).startsWith("$")));
            if (path.equals("_id")
                    || byFilter
                    || (set != null && set.containsKey(path))
                    || onInsert.containsKey(path)) {
                continue;
            }
            if (p.nested()) {
                throw new WriteError(model.name() + ": an upsert's defaults under a nested path are not ported yet");
            }
            Object d = defaultValue(model, p);
            if (d != ABSENT) {
                onInsert.put(path, d);
            }
        }
        com.mongodb.client.model.FindOneAndUpdateOptions options =
                new com.mongodb.client.model.FindOneAndUpdateOptions()
                        .upsert(true)
                        .returnDocument(com.mongodb.client.model.ReturnDocument.AFTER)
                        .projection(projection(model, null));
        return db.getCollection(model.collection()).findOneAndUpdate(castFilter(model, filter), cast, options);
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

    /** {@code Model.deleteOne(filter)}: how many went (0 or 1). */
    public long deleteOne(MongoDatabase db, String modelName, Map<String, ?> filter) {
        Model model = model(modelName);
        return db.getCollection(model.collection())
                .deleteOne(castFilter(model, filter))
                .getDeletedCount();
    }

    /** Mongoose casts a filter's top-level equality values by the schema (operators other than equality stay as given). */
    Document castFilter(Model model, Map<String, ?> filter) {
        Document out = new Document();
        filter.forEach((k, v) -> {
            PathSpec p = k.contains(".") ? dotted(model, k) : top(model, k);
            if (p == null) {
                out.put(k, v);
            } else if (v instanceof Map<?, ?> ops
                    && !ops.isEmpty()
                    && ops.keySet().stream().allMatch(o -> String.valueOf(o).startsWith("$"))) {
                out.put(k, castOperators(model, p, asStringMap(ops)));
            } else if (v instanceof Map<?, ?>) {
                out.put(k, v);
            } else if ("Array".equals(p.instance()) && p.items() != null && !(v instanceof List<?>)) {
                out.put(k, castValue(model, p.items(), v)); // an array path queried with one element
            } else {
                out.put(k, castValue(model, p, v));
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
                // Mongoose casts a $regex pattern with String(): the callers here send strings already
                case "$exists", "$regex", "$options", "$type" -> out.put(op, v);
                // a condition on an array's elements: passed as written (its values here are plain strings)
                case "$not", "$elemMatch" -> out.put(op, v);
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

    /**
     * A dotted query path through nested objects and document arrays ({@code registeredTeams.players.player}): the
     * leaf's spec, so the value is cast as Mongoose casts it; null when the schema has no such path.
     */
    private static @Nullable PathSpec dotted(Model model, String path) {
        List<PathSpec> level = model.paths();
        PathSpec found = null;
        for (String part : path.split("\\.", -1)) {
            found = null;
            for (PathSpec p : level) {
                if (p.path().equals(part)) {
                    found = p;
                    break;
                }
            }
            if (found == null) {
                return null;
            }
            PathSpec into = "Array".equals(found.instance()) && found.items() != null ? found.items() : found;
            level = into.children();
        }
        return found;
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
                if (p == null && top(model, k.split("\\.", -1)[0]) == null) {
                    return; // strict: a path the schema does not have is dropped
                }
                if (op.equals("$push")
                        && p != null
                        && "Array".equals(p.instance())
                        && p.items() != null
                        && "Embedded".equals(p.items().instance())
                        && v instanceof Map<?, ?> one
                        && !one.containsKey("$each")) {
                    cast.put(k, embedded(model, p.items(), v, true)); // a pushed subdocument: its schema's order, _id
                    return;
                }
                cast.put(
                        k,
                        p != null
                                        && (op.equals("$set")
                                                || op.equals("$setOnInsert")
                                                || op.equals("$max")
                                                || op.equals("$min"))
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
