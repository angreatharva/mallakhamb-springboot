package com.mallakhamb.platform.json;

import com.mallakhamb.kernel.number.JsNumber;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/** JavaScript's truthiness and {@code String(value)} for JavaScript-shaped Java values. */
public final class JsValues {

    private JsValues() {}

    /** {@code !!value}: null, false, 0, NaN and "" are falsy; objects and arrays are truthy. */
    public static boolean truthy(@Nullable Object v) {
        if (v == null || Boolean.FALSE.equals(v) || "".equals(v)) {
            return false;
        }
        return !(v instanceof Number n) || (n.doubleValue() != 0 && !Double.isNaN(n.doubleValue()));
    }

    /** {@code String(value)}: numbers as JS writes them, arrays joined with commas, objects as [object Object]. */
    public static String string(@Nullable Object v) {
        if (v == null) {
            return "null";
        }
        if (v instanceof Double || v instanceof Float) {
            return JsNumber.toString(((Number) v).doubleValue());
        }
        if (v instanceof List<?> l) {
            return l.stream().map(e -> e == null ? "" : string(e)).collect(Collectors.joining(","));
        }
        if (v instanceof Map<?, ?>) {
            return "[object Object]";
        }
        return String.valueOf(v);
    }

    /** {@code a || b || ...}: the first truthy value, else the last. */
    public static @Nullable Object or(@Nullable Object... values) {
        Object last = null;
        for (Object v : values) {
            if (truthy(v)) {
                return v;
            }
            last = v;
        }
        return last;
    }

    /** {@code obj?.[key]} for a JS object; anything else (an array, a string) has no such property. */
    public static @Nullable Object get(@Nullable Object obj, String key) {
        return obj instanceof Map<?, ?> m ? m.get(key) : null;
    }
}
