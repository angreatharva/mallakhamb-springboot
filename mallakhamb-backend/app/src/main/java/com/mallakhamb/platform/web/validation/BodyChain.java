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
        boolean test(Object value);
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

    private record CustomSanitizer(BiFunction<Object, Map<String, Object>, Object> sanitizer) implements Item {}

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
        boolean test(Object value, Map<String, Object> body);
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

    /** Runs the chain on {@code body}, which it may change, adding failures to {@code errors}. */
    public void run(Map<String, Object> body, List<FieldError> errors) {
        Object value = body.containsKey(path) ? body.get(path) : UNDEFINED;
        if (optional != null && skips(optional, value)) {
            return;
        }
        for (Item item : items) {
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
                default -> throw new IllegalStateException();
            }
            // written back when it changed (JS !==: strings by value)
            Object current = body.containsKey(path) ? body.get(path) : UNDEFINED;
            if (!strictEquals(current, value)) {
                body.put(path, value == UNDEFINED ? null : value);
            }
        }
    }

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

    private static List<?> elements(Object value) {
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
