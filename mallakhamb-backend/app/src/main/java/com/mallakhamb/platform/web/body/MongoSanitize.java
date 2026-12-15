package com.mallakhamb.platform.web.body;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * {@code express-mongo-sanitize} 2.2.0 with createApp's options ({@code replaceWith: '_'}), over a body parsed by
 * {@link V8Json}: every key that starts with {@code $} or contains {@code .} is deleted and set again with the
 * leading {@code $} and every {@code .} replaced by {@code _}. Node's quirks are kept: the keys of an object are
 * taken before any is renamed, a renamed key goes to the end (or overwrites, in place, a key already named so), a
 * key renamed to {@code __proto__} is dropped, and the walk recurses into the renamed key.
 *
 * <p>Node's walk is recursive and overflows the stack on deep nesting, which its error handler turns into a 500.
 * {@link TooDeep} stands for that: the depths are the ones measured from Node ({@code contract/body-parsing.json}
 * {@code depthLimits}), weighted so arrays and objects cost what they cost Node's stack. Node's real limit moves a
 * little with what is on the stack; Java's is fixed (K51).
 */
public final class MongoSanitize {

    /** Node's {@code RangeError: Maximum call stack size exceeded}, which becomes a 500. */
    public static final class TooDeep extends RuntimeException {
        private static final long serialVersionUID = 1L;

        TooDeep() {
            super("Maximum call stack size exceeded", null, false, false);
        }
    }

    private static final Pattern TEST = Pattern.compile("^\\$|\\.");
    private static final Pattern REPLACE = Pattern.compile("^\\$|\\.");

    /** From Node: the deepest all-array and all-object bodies it sanitises without overflowing. */
    static final int ARRAY_DEPTH = 3710;

    static final int OBJECT_DEPTH = 2507;
    private static final long BUDGET = (long) ARRAY_DEPTH * OBJECT_DEPTH;

    private MongoSanitize() {}

    /** Sanitises {@code body} in place; returns whether a key was replaced (Node's {@code isSanitized}). */
    public static boolean sanitize(@Nullable Object body) {
        boolean[] sanitized = {false};
        act(body, 0, sanitized);
        return sanitized[0];
    }

    @SuppressWarnings("unchecked")
    private static void act(@Nullable Object node, long used, boolean[] sanitized) {
        if (node instanceof List<?> list) {
            long cost = used + OBJECT_DEPTH;
            if (cost > BUDGET) {
                throw new TooDeep();
            }
            for (Object element : list) {
                act(element, cost, sanitized);
            }
        } else if (node instanceof Map<?, ?> m) {
            long cost = used + ARRAY_DEPTH;
            if (cost > BUDGET) {
                throw new TooDeep();
            }
            Map<String, @Nullable Object> obj = (Map<String, @Nullable Object>) m;
            for (String key : new ArrayList<>(obj.keySet())) {
                Object value = obj.get(key);
                String visit = key;
                if (TEST.matcher(key).find()) {
                    sanitized[0] = true;
                    obj.remove(key);
                    visit = REPLACE.matcher(key).replaceAll("_");
                    if (!"__proto__".equals(visit) && !"constructor".equals(visit) && !"prototype".equals(visit)) {
                        obj.put(visit, value);
                    }
                }
                act(obj.get(visit), cost, sanitized);
            }
        }
    }
}
