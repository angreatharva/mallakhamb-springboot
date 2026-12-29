package com.mallakhamb.platform.web.validation;

import com.mallakhamb.platform.error.ApiException;
import com.mallakhamb.platform.error.ErrorCode;
import com.mallakhamb.platform.error.MessageKey;
import com.mallakhamb.platform.error.MessageTexts;
import com.mallakhamb.platform.json.JsStrings;
import com.mallakhamb.platform.json.JsValues;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BiFunction;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;

/**
 * One express-validator 7.3.2 chain on a top-level body field ({@code body('email').isEmail().withMessage(...)}), run
 * as express-validator runs it: every item in order, no bail; standard validators and sanitizers see each element of
 * an array, stringified ({@link #stringify}); custom validators see the raw value and report a thrown error's message
 * when they have none of their own; a changed value is written back to {@code req.body}. A standard validator that
 * throws (validator.js's {@code encodeURI} on a lone surrogate) is not caught: Node answers 500.
 */
public final class BodyChain {

    /** A field the body does not have (JS {@code undefined}, which differs from {@code null} in V8's messages). */
    public static final Object UNDEFINED = new Object() {
        @Override
        public String toString() {
            return "undefined";
        }
    };

    /** A failed check: express-validator's {@code { path, msg }}. */
    public record FieldError(String path, String msg) {}

    /** A custom validator: true passes; a thrown {@link JsError} is reported with its message. */
    @FunctionalInterface
    public interface Custom {
        boolean test(@Nullable Object value);
    }

    /** An error thrown inside a custom validator: {@code err.message} becomes the field's message. */
    public static final class JsError extends RuntimeException {
        private static final long serialVersionUID = 1L;

        public JsError(String message) {
            super(message, null, false, false);
        }
    }

    private interface Item {}

    private record Standard(
            Predicate<String> validator,
            boolean negated,
            @Nullable String[] message) implements Item {}

    private record CustomCheck(
            CustomWithBody validator, @Nullable String[] message) implements Item {}

    private record Sanitizer(java.util.function.UnaryOperator<String> sanitizer) implements Item {}

    /** A standard sanitizer whose result is not a string ({@code toDate}). */
    private record ValueSanitizer(java.util.function.Function<String, @Nullable Object> sanitizer) implements Item {}

    private record CustomSanitizer(BiFunction<Object, Map<String, Object>, Object> sanitizer) implements Item {}

    private record Condition(CustomWithBody condition) implements Item {}

    private record Bail() implements Item {}

    private final String path;
    private final List<Item> items = new ArrayList<>();
    private boolean negateNext;

    /** {@code .optional(...)}: which values skip the whole chain. */
    public enum Optional {
        /** {@code .optional()}: the field is absent. */
        UNDEFINED,
        /** {@code .optional({ nullable: true })}: absent or null. */
        NULLABLE,
        /** {@code .optional({ values: 'falsy' })}: absent, null, '', 0, false. */
        FALSY
    }

    private @Nullable Optional optional;

    private BodyChain(String path) {
        this.path = path;
    }

    public static BodyChain body(String path) {
        return new BodyChain(path);
    }

    /** {@code .not()} for the next validator. */
    public BodyChain not() {
        negateNext = true;
        return this;
    }

    private BodyChain standard(Predicate<String> validator) {
        items.add(new Standard(validator, negateNext, new String[1]));
        negateNext = false;
        return this;
    }

    /** {@code .isEmpty()} (ignore_whitespace false). */
    public BodyChain isEmpty() {
        return standard(String::isEmpty);
    }

    /** {@code .notEmpty()}. */
    public BodyChain notEmpty() {
        return not().isEmpty();
    }

    /** {@code .isEmail()} with validator.js's default options. */
    public BodyChain isEmail() {
        return standard(IsEmail::isEmail);
    }

    /** {@code .isLength({ min, max })}. */
    public BodyChain isLength(int min, @Nullable Integer max) {
        return standard(s -> {
            int len = IsEmail.length(s);
            return len >= min && (max == null || len <= max);
        });
    }

    private static final java.util.regex.Pattern NUMERIC = java.util.regex.Pattern.compile("[+-]?([0-9]*[.])?[0-9]+");

    /** {@code .isNumeric()} with validator.js's default options: {@code /^[+-]?([0-9]*[.])?[0-9]+$/}. */
    public BodyChain isNumeric() {
        return standard(s -> NUMERIC.matcher(s).matches());
    }

    /** {@code .isObject()} (strict): a plain object, not null, not an array. */
    public BodyChain isObject() {
        return custom(v -> v instanceof Map<?, ?>);
    }

    /** {@code .isArray({ min, max })}: an array of that many elements, checked on the raw value. */
    public BodyChain isArray(int min, @Nullable Integer max) {
        return custom(v -> v instanceof List<?> l && l.size() >= min && (max == null || l.size() <= max));
    }

    private static final java.util.regex.Pattern INT = java.util.regex.Pattern.compile("[-+]?[0-9]+");

    /** {@code .isInt({ min, max })} (validator.js, leading zeroes allowed): an integer string in the range. */
    public BodyChain isInt(double min, double max) {
        return standard(s -> {
            if (!INT.matcher(s).matches()) {
                return false;
            }
            double n = com.mallakhamb.kernel.number.JsNumber.numberOf(s);
            return n >= min && n <= max;
        });
    }

    /** {@code .toInt()}: {@code parseInt(str, 10)}, a number (NaN when it does not read). */
    public BodyChain toInt() {
        items.add(new ValueSanitizer(com.mallakhamb.kernel.number.JsNumber::parseInt10));
        return this;
    }

    private static final java.util.regex.Pattern FLOAT =
            java.util.regex.Pattern.compile("[-+]?[0-9]*(\\.[0-9]*)?([eE][+-]?[0-9]+)?");

    /** {@code .isFloat({ min, max })} (validator.js, default locale). */
    public BodyChain isFloat(double min, double max) {
        return standard(s -> {
            if (s.isEmpty() || !FLOAT.matcher(s).matches()) {
                return false;
            }
            double n = com.mallakhamb.kernel.number.JsNumber.numberOf(s); // NaN for "." and "-": out of any range
            return n >= min && n <= max;
        });
    }

    /** {@code .toFloat()}: a number, NaN when it is not a float. */
    public BodyChain toFloat() {
        items.add(new ValueSanitizer(s -> !s.isEmpty() && FLOAT.matcher(s).matches()
                ? com.mallakhamb.kernel.number.JsNumber.numberOf(s)
                : Double.NaN));
        return this;
    }

    /** {@code .isBoolean({ strict: true })}: a JSON true or false, not its text. */
    public BodyChain isStrictBoolean() {
        return custom(v -> v instanceof Boolean);
    }

    /** {@code .isString()}: a custom check on the raw value. */
    public BodyChain isString() {
        return custom(v -> v instanceof String);
    }

    /** {@code .custom(fn)}. */
    public BodyChain custom(Custom validator) {
        return customWithBody((value, body) -> validator.test(value));
    }

    private BodyChain addCustom(CustomWithBody validator) {
        items.add(new CustomCheck(validator, new String[1]));
        negateNext = false;
        return this;
    }

    /** A custom validator that reads the rest of {@code req.body} too: {@code .custom((value, { req }) => ...)}. */
    @FunctionalInterface
    public interface CustomWithBody {
        boolean test(@Nullable Object value, Map<String, Object> body);
    }

    /** {@code .custom((value, { req }) => ...)}. */
    public BodyChain customWithBody(CustomWithBody validator) {
        return addCustom(validator);
    }

    /** {@code .withMessage(text)} for the validator just added. */
    public BodyChain withMessage(String message) {
        Item last = items.get(items.size() - 1);
        if (last instanceof Standard s) {
            s.message()[0] = message;
        } else if (last instanceof CustomCheck c) {
            c.message()[0] = message;
        } else {
            throw new IllegalStateException("withMessage after a sanitizer");
        }
        return this;
    }

    /** {@code .withMessage(...)} with a catalogue text. */
    public BodyChain withMessage(MessageKey key) {
        return withMessage(MessageTexts.format(key));
    }

    /** {@code .optional()} and its modes: a value they cover skips the chain, sanitizers included. */
    public BodyChain optional(Optional mode) {
        this.optional = mode;
        return this;
    }

    /** {@code .optional()}. */
    public BodyChain optional() {
        return optional(Optional.UNDEFINED);
    }

    /** {@code .isIn(values)}: the stringified value is one of them. */
    public BodyChain isIn(List<String> values) {
        return standard(values::contains);
    }

    /** {@code .matches(regex)}, given as the predicate that regex is on a string (ported by hand). */
    public BodyChain matches(java.util.function.Predicate<String> regex) {
        return standard(regex);
    }

    /** {@code .toLowerCase()}. */
    public BodyChain toLowerCase() {
        items.add(new Sanitizer(v -> v.toLowerCase(java.util.Locale.ROOT)));
        return this;
    }

    /**
     * {@code .if(condition)}: the rest of the chain runs only when the condition (a custom validator) passes; a falsy
     * answer or a throw stops it, adding no error.
     */
    public BodyChain onlyIf(CustomWithBody condition) {
        items.add(new Condition(condition));
        return this;
    }

    /** {@code .bail()}: the rest of the chain stops once this field has an error. */
    public BodyChain bail() {
        items.add(new Bail());
        return this;
    }

    /** {@code .escape()}: validator.js's HTML escape. */
    public BodyChain escape() {
        items.add(new Sanitizer(BodyChain::escapeHtml));
        return this;
    }

    /** {@code .isISO8601()} (validator.js, default options). */
    public BodyChain isISO8601() {
        return standard(s -> ISO8601.matcher(s).matches());
    }

    /**
     * {@code .toDate()}: {@code Date.parse(str)}, a Date, or null when JS cannot read it. V8's non-ISO legacy formats
     * read as NaN here (JsDate refuses them): K70.
     */
    public BodyChain toDate() {
        items.add(new ValueSanitizer(v -> {
            double ms;
            try {
                ms = com.mallakhamb.kernel.time.JsDate.parse(v, java.time.ZoneId.systemDefault());
            } catch (com.mallakhamb.kernel.time.JsDate.UnsupportedDateFormatException e) {
                ms = Double.NaN;
            }
            return Double.isNaN(ms) ? null : new java.util.Date((long) ms);
        }));
        return this;
    }

    /** {@code .trim()}. */
    public BodyChain trim() {
        items.add(new Sanitizer(JsStrings::trim));
        return this;
    }

    /** {@code .customSanitizer((value, { req }) => ...)}: gets the raw value and {@code req.body}. */
    public BodyChain customSanitizer(BiFunction<Object, Map<String, Object>, Object> sanitizer) {
        items.add(new CustomSanitizer(sanitizer));
        return this;
    }

    /**
     * Runs the chain on {@code body}, which it may change, adding failures to {@code errors}. A {@code *} segment
     * runs it once per element (express-validator's wildcard), each reported under its own path ({@code rows[0].x}).
     */
    public void run(Map<String, Object> body, List<FieldError> errors) {
        if (!path.contains("*")) {
            runAt(body, path, errors);
            return;
        }
        List<String> concrete = new ArrayList<>();
        expand(body, "", path.split("\\.", -1), 0, concrete);
        for (String at : concrete) {
            runAt(body, at, errors);
        }
    }

    /** The wildcard's concrete paths: an array's indices as {@code [i]}, an object's keys; nothing under a scalar. */
    private static void expand(Map<String, Object> body, String prefix, String[] parts, int i, List<String> out) {
        if (i == parts.length) {
            out.add(prefix);
            return;
        }
        if (!parts[i].equals("*")) {
            expand(body, prefix.isEmpty() ? parts[i] : prefix + "." + parts[i], parts, i + 1, out);
            return;
        }
        Object at = prefix.isEmpty() ? body : get(body, prefix);
        if (at instanceof List<?> l) {
            for (int k = 0; k < l.size(); k++) {
                expand(body, prefix + "[" + k + "]", parts, i + 1, out);
            }
        } else if (at instanceof Map<?, ?> m) {
            for (Object key : m.keySet()) {
                expand(body, prefix.isEmpty() ? String.valueOf(key) : prefix + "." + key, parts, i + 1, out);
            }
        }
    }

    private void runAt(Map<String, Object> body, String path, List<FieldError> errors) {
        Object value = get(body, path);
        if (optional != null && skips(optional, value)) {
            return;
        }
        int errorsBefore = errors.size();
        for (Item item : items) {
            if (item instanceof Condition c) {
                boolean go;
                try {
                    go = c.condition().test(value, body);
                } catch (JsError e) {
                    go = false;
                }
                if (!go) {
                    return;
                }
                continue;
            }
            if (item instanceof Bail) {
                if (errors.size() > errorsBefore) {
                    return;
                }
                continue;
            }
            switch (item) {
                case Standard s -> {
                    for (Object v : elements(value)) {
                        boolean result = s.validator().test(stringify(v));
                        if (s.negated() == result) {
                            errors.add(new FieldError(path, messageOr(s.message()[0])));
                        }
                    }
                }
                case CustomCheck c -> {
                    try {
                        if (!c.validator().test(value, body)) {
                            errors.add(new FieldError(path, messageOr(c.message()[0])));
                        }
                    } catch (JsError e) {
                        String own = c.message()[0];
                        errors.add(new FieldError(path, own != null ? own : String.valueOf(e.getMessage())));
                    }
                }
                case Sanitizer s -> {
                    if (value instanceof List<?> list) {
                        List<Object> out = new ArrayList<>();
                        for (Object v : list) {
                            out.add(s.sanitizer().apply(stringify(v)));
                        }
                        value = out;
                    } else {
                        value = s.sanitizer().apply(stringify(value));
                    }
                }
                case CustomSanitizer s -> value = s.sanitizer().apply(value, body);
                case ValueSanitizer s -> {
                    if (value instanceof List<?> list) {
                        List<Object> out = new ArrayList<>();
                        for (Object v : list) {
                            out.add(s.sanitizer().apply(stringify(v)));
                        }
                        value = out;
                    } else {
                        value = s.sanitizer().apply(stringify(value));
                    }
                }
                default -> throw new IllegalStateException();
            }
            // written back when it changed (JS !==: strings by value), lodash _.set creating the objects on the way
            Object current = get(body, path);
            if (!strictEquals(current, value)) {
                set(body, path, value == UNDEFINED ? null : value);
            }
        }
    }

    /** lodash {@code _.get(req.body, path)}: undefined when any step is missing or not an object. */
    static @Nullable Object get(Map<String, Object> body, String path) {
        Object at = body;
        for (String part : steps(path)) {
            if (at instanceof List<?> l && isIndex(part)) {
                int k = Integer.parseInt(part);
                if (k >= l.size()) {
                    return UNDEFINED;
                }
                at = l.get(k);
            } else if (at instanceof Map<?, ?> m && m.containsKey(part)) {
                at = m.get(part);
            } else {
                return UNDEFINED;
            }
        }
        return at;
    }

    /** lodash {@code toPath}: {@code rows[0].x} is rows, 0, x. */
    private static List<String> steps(String path) {
        List<String> out = new ArrayList<>();
        for (String part : path.split("\\.", -1)) {
            int b = part.indexOf('[');
            if (b < 0) {
                out.add(part);
                continue;
            }
            if (b > 0) {
                out.add(part.substring(0, b));
            }
            if (!part.endsWith("]")) {
                continue; // an unclosed "x[" (a body key): lodash keeps "x" and drops the stray bracket
            }
            for (String idx : part.substring(b + 1, part.length() - 1).split("\\]\\[", -1)) {
                out.add(idx);
            }
        }
        return out;
    }

    private static boolean isIndex(String part) {
        return !part.isEmpty() && part.chars().allMatch(Character::isDigit);
    }

    /** lodash {@code _.set(req.body, path, value)}: missing (or non-object) steps become new objects. */
    @SuppressWarnings("unchecked")
    static void set(Map<String, Object> body, String path, @Nullable Object value) {
        List<String> parts = steps(path);
        Object at = body;
        for (int i = 0; i < parts.size() - 1; i++) {
            Object next = child(at, parts.get(i));
            if (!(next instanceof Map<?, ?>) && !(next instanceof List<?>)) {
                next = new com.mallakhamb.platform.web.body.V8Json.JsObject();
                put(at, parts.get(i), next);
            }
            at = next;
        }
        put(at, parts.get(parts.size() - 1), value);
    }

    private static @Nullable Object child(Object at, String part) {
        if (at instanceof List<?> l && isIndex(part)) {
            int k = Integer.parseInt(part);
            return k < l.size() ? l.get(k) : null;
        }
        return at instanceof Map<?, ?> m ? m.get(part) : null;
    }

    @SuppressWarnings("unchecked")
    private static void put(Object at, String part, @Nullable Object value) {
        if (at instanceof List<?> l && isIndex(part) && Integer.parseInt(part) < l.size()) {
            ((List<Object>) l).set(Integer.parseInt(part), value);
        } else if (at instanceof Map<?, ?> m) {
            ((Map<String, Object>) m).put(part, value);
        }
    }

    /** validator.js {@code escape}. */
    static String escapeHtml(String s) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '&' -> out.append("&amp;");
                case '"' -> out.append("&quot;");
                case '\'' -> out.append("&#x27;");
                case '<' -> out.append("&lt;");
                case '>' -> out.append("&gt;");
                case '/' -> out.append("&#x2F;");
                case '\\' -> out.append("&#x5C;");
                case '`' -> out.append("&#96;");
                default -> out.append(c);
            }
        }
        return out.toString();
    }

    /** JS's {@code \\s} as a character class body. */
    private static final String JS_SPACE =
            "\\t\\n\\u000B\\f\\r \\u00a0\\u1680\\u2000-\\u200a\\u2028\\u2029\\u202f\\u205f\\u3000\\ufeff";

    /** validator.js isISO8601's {@code iso8601}, with JS's {@code \\s}. */
    private static final java.util.regex.Pattern ISO8601 = java.util.regex.Pattern.compile(
            "^([\\+-]?\\d{4}(?!\\d{2}\\b))((-?)((0[1-9]|1[0-2])(\\3([12]\\d|0[1-9]|3[01]))?|W([0-4]\\d|5[0-3])(-?[1-7])?"
                    + "|(00[1-9]|0[1-9]\\d|[12]\\d{2}|3([0-5]\\d|6[1-6])))([T" + JS_SPACE
                    + "]((([01]\\d|2[0-3])((:?)[0-5]\\d)?|24:?00)([\\.,]\\d+(?!:))?)?(\\17[0-5]\\d([\\.,]\\d+)?)?"
                    + "([zZ]|([\\+-])([01]\\d|2[0-3]):?([0-5]\\d)?)?)?)?$");

    private static boolean skips(Optional mode, @Nullable Object value) {
        return switch (mode) {
            case UNDEFINED -> value == UNDEFINED;
            case NULLABLE -> value == UNDEFINED || value == null;
            case FALSY -> value == UNDEFINED || !JsValues.truthy(value);
        };
    }

    private static String messageOr(@Nullable String message) {
        return message != null ? message : "Invalid value";
    }

    private static List<?> elements(@Nullable Object value) {
        return value instanceof List<?> l ? l : java.util.Collections.singletonList(value);
    }

    private static boolean strictEquals(@Nullable Object a, @Nullable Object b) {
        if (a instanceof String || a instanceof Number || a instanceof Boolean || a == null) {
            return Objects.equals(a, b);
        }
        return a == b;
    }

    /**
     * express-validator's {@code toString(value)}: null and undefined are {@code ''}; an object or array is its
     * {@code toString()} ({@code [object Object]}, or the elements joined with commas); a number as JS writes it.
     */
    public static String stringify(@Nullable Object value) {
        if (value == null || value == UNDEFINED) {
            return "";
        }
        if (value instanceof Double d && d.isNaN()) {
            return "";
        }
        return JsValues.string(value);
    }

    /**
     * {@code handleValidationErrors}: nothing when there are no errors, else {@code ValidationError('Validation
     * error', details)} with each path's last message.
     */
    public static void handleValidationErrors(List<FieldError> errors) {
        if (errors.isEmpty()) {
            return;
        }
        Map<String, Object> details = new LinkedHashMap<>();
        for (FieldError e : errors) {
            details.put(e.path(), e.msg());
        }
        throw new ApiException(ErrorCode.VALIDATION_ERROR, MessageKey.VALIDATION_ERROR).withDetails(details);
    }

    /** Runs {@code chains} in order on {@code body}, then {@code handleValidationErrors}. */
    public static void validate(Map<String, Object> body, BodyChain... chains) {
        List<FieldError> errors = new ArrayList<>();
        for (BodyChain c : chains) {
            c.run(body, errors);
        }
        handleValidationErrors(errors);
    }
}
