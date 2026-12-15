package com.mallakhamb.engines.js;

import com.mallakhamb.kernel.number.JsNumber;
import com.mallakhamb.kernel.time.JsDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.StringJoiner;
import org.jspecify.annotations.Nullable;

/**
 * JS values as the engines receive them from stored documents and as the golden vectors give them: {@code null},
 * {@link #UNDEFINED}, {@code Double} (every JS number), {@code String}, {@code Boolean}, {@code List} (an array),
 * {@code Map<String, Object>} (a plain object, insertion-ordered) and {@link JsDateValue}. These are JS's own
 * coercions on them, so an engine reproduces Node on loose input exactly (testing-conventions: JS parity rules).
 */
public final class Js {

    /** JS {@code undefined}: a missing argument or an absent property. */
    public static final Object UNDEFINED = new Object() {
        @Override
        public String toString() {
            return "undefined";
        }
    };

    /** The zone a date-time string without an offset is read in (MIGRATION-STATUS O4; the vectors run in UTC). */
    public static final ZoneId LOCAL_ZONE = ZoneId.of("UTC");

    private Js() {}

    /** A JS {@code Date}: its time value, NaN for an Invalid Date. */
    public record JsDateValue(double time) {
        public boolean isValid() {
            return !Double.isNaN(time);
        }
    }

    /** A JS {@code Set}: its values in insertion order; {@code has} is SameValueZero. */
    public record JsSetValue(List<@Nullable Object> values) {
        public boolean has(@Nullable Object v) {
            return includes(values, v);
        }
    }

    public static boolean isUndefined(@Nullable Object v) {
        return v == UNDEFINED;
    }

    /** {@code v === null || v === undefined}: what {@code ??} and {@code ?.} test. */
    public static boolean isNullish(@Nullable Object v) {
        return v == null || v == UNDEFINED;
    }

    /** {@code Boolean(v)}. */
    public static boolean truthy(@Nullable Object v) {
        if (isNullish(v)) {
            return false;
        }
        if (v instanceof Boolean b) {
            return b;
        }
        if (v instanceof Double d) {
            return d != 0 && !Double.isNaN(d);
        }
        if (v instanceof Number n) {
            return n.doubleValue() != 0;
        }
        if (v instanceof String s) {
            return !s.isEmpty();
        }
        return true; // objects, arrays, dates
    }

    /** {@code typeof v === 'number'}. */
    public static boolean isNumber(@Nullable Object v) {
        return v instanceof Double || v instanceof Integer || v instanceof Long;
    }

    /** The double of a JS number value; NaN for anything that is not a number (no coercion: see {@link #toNumber}). */
    public static double num(@Nullable Object v) {
        return v instanceof Number n ? n.doubleValue() : Double.NaN;
    }

    /** {@code Number.isFinite(v)}: a number, and finite (no coercion). */
    public static boolean isFiniteNumber(@Nullable Object v) {
        return isNumber(v) && Double.isFinite(num(v));
    }

    /** {@code Number.isInteger(v)}: a number with no fractional part (no coercion). */
    public static boolean isInteger(@Nullable Object v) {
        return isFiniteNumber(v) && num(v) == Math.rint(num(v));
    }

    /** {@code Number(v)} (ToNumber). */
    public static double toNumber(@Nullable Object v) {
        if (v == null) {
            return 0;
        }
        if (v == UNDEFINED) {
            return Double.NaN;
        }
        if (v instanceof Boolean b) {
            return b ? 1 : 0;
        }
        if (v instanceof Number n) {
            return n.doubleValue();
        }
        if (v instanceof String s) {
            return JsNumber.numberOf(s);
        }
        if (v instanceof JsDateValue d) {
            return d.time();
        }
        if (v instanceof List<?>) {
            return JsNumber.numberOf(string(v)); // ToPrimitive of an array is its join
        }
        return Double.NaN; // a plain object: "[object Object]"
    }

    /** {@code String(v)} (ToString). */
    public static String string(@Nullable Object v) {
        if (v == null) {
            return "null";
        }
        if (v == UNDEFINED) {
            return "undefined";
        }
        if (v instanceof String s) {
            return s;
        }
        if (v instanceof Boolean b) {
            return b.toString();
        }
        if (v instanceof Number n) {
            return JsNumber.toString(n.doubleValue());
        }
        if (v instanceof List<?> l) {
            StringJoiner j = new StringJoiner(",");
            for (Object e : l) {
                j.add(isNullish(e) ? "" : string(e));
            }
            return j.toString();
        }
        if (v instanceof JsDateValue d) {
            if (!d.isValid()) {
                return "Invalid Date";
            }
            throw new UnsupportedOperationException("String(Date) (Date.prototype.toString) is not ported");
        }
        if (v.getClass().getName().equals("org.bson.types.ObjectId")) {
            return v.toString(); // a stored id: bson's ObjectId#toString is its hex, as in JS
        }
        return "[object Object]";
    }

    /**
     * {@code new Date(v)}: a date copies its time; a number is a time value; a string is parsed (ISO shapes as V8
     * does; V8's legacy formats read as Invalid Date, MIGRATION-STATUS K70); {@code null} is the epoch;
     * {@code undefined} and anything else Invalid Date.
     */
    public static JsDateValue newDate(@Nullable Object v) {
        if (v instanceof JsDateValue d) {
            return new JsDateValue(d.time());
        }
        if (v instanceof java.util.Date d) {
            return new JsDateValue(d.getTime()); // a value a sanitizer already made a Date (toDate)
        }
        if (v == null) {
            return new JsDateValue(0);
        }
        if (v instanceof String s) {
            try {
                return new JsDateValue(timeClip(JsDate.parse(s, LOCAL_ZONE)));
            } catch (JsDate.UnsupportedDateFormatException e) {
                return new JsDateValue(Double.NaN);
            }
        }
        if (v instanceof Boolean || isNumber(v)) {
            return new JsDateValue(timeClip(toNumber(v)));
        }
        if (v instanceof List<?>) {
            return newDate(string(v));
        }
        return new JsDateValue(Double.NaN);
    }

    /** ECMAScript TimeClip: NaN past ±8.64e15 ms; whole milliseconds. */
    static double timeClip(double t) {
        if (!Double.isFinite(t) || Math.abs(t) > JsDate.MAX_MS) {
            return Double.NaN;
        }
        double i = t < 0 ? Math.ceil(t) : Math.floor(t);
        return i == 0 ? 0 : i; // -0 becomes +0
    }

    /** {@code date.getUTCFullYear()}. */
    public static double utcFullYear(JsDateValue d) {
        if (!d.isValid()) {
            return Double.NaN;
        }
        return java.time.Instant.ofEpochMilli((long) d.time())
                .atZone(java.time.ZoneOffset.UTC)
                .getYear();
    }

    /** {@code obj?.[key]}: a plain object's own property; anything else has none. */
    public static @Nullable Object get(@Nullable Object obj, String key) {
        if (obj instanceof Map<?, ?> m) {
            return m.containsKey(key) ? m.get(key) : UNDEFINED;
        }
        return UNDEFINED;
    }

    /** {@code a === b} for the values the engines compare (strings, numbers, booleans, null, undefined). */
    public static boolean strictEquals(@Nullable Object a, @Nullable Object b) {
        if (a == b) {
            return true;
        }
        if (isNumber(a) && isNumber(b)) {
            return num(a) == num(b);
        }
        if (a instanceof String || a instanceof Boolean) {
            return a.equals(b);
        }
        return false;
    }

    /** {@code list.includes(v)} (SameValueZero). */
    public static boolean includes(List<?> list, @Nullable Object v) {
        for (Object e : list) {
            if (strictEquals(e, v) || (isNumber(e) && isNumber(v) && Double.isNaN(num(e)) && Double.isNaN(num(v)))) {
                return true;
            }
        }
        return false;
    }

    /** ToPrimitive for the operators: a date is its time value (hint number), an array or object its string. */
    private static @Nullable Object primitive(@Nullable Object v) {
        if (v instanceof List<?> || v instanceof Map<?, ?>) {
            return string(v);
        }
        if (v instanceof JsDateValue d) {
            return d.time();
        }
        return v;
    }

    /** {@code a + b}: string concatenation when either side is (or becomes) a string, else numeric addition. */
    public static Object add(@Nullable Object a, @Nullable Object b) {
        Object pa = a instanceof JsDateValue ? string(a) : primitive(a);
        Object pb = b instanceof JsDateValue ? string(b) : primitive(b);
        if (pa instanceof String || pb instanceof String) {
            return string(pa) + string(pb);
        }
        return toNumber(pa) + toNumber(pb);
    }

    /** {@code a - b} (and {@code *}, {@code /} likewise): both sides ToNumber. */
    public static double sub(@Nullable Object a, @Nullable Object b) {
        return toNumber(primitive(a)) - toNumber(primitive(b));
    }

    /**
     * {@code a < b} (IsLessThan): two strings compare by UTF-16 code units; otherwise both sides ToNumber, and NaN
     * makes it false.
     */
    public static boolean lessThan(@Nullable Object a, @Nullable Object b) {
        Object pa = primitive(a);
        Object pb = primitive(b);
        if (pa instanceof String x && pb instanceof String y) {
            return x.compareTo(y) < 0;
        }
        return toNumber(pa) < toNumber(pb);
    }

    /** {@code a > b}. */
    public static boolean greaterThan(@Nullable Object a, @Nullable Object b) {
        return lessThan(b, a);
    }

    private static final java.util.regex.Pattern FLOAT_PREFIX =
            java.util.regex.Pattern.compile("^[+-]?(Infinity|([0-9]+[.]?[0-9]*|[.][0-9]+)([eE][+-]?[0-9]+)?)");

    /** {@code parseFloat(String(v))}: leading JS whitespace skipped, the longest decimal prefix, else NaN. */
    public static double parseFloat(@Nullable Object v) {
        String s = com.mallakhamb.kernel.text.JsString.trim(string(v)); // trims both ends; only the start matters
        java.util.regex.Matcher m = FLOAT_PREFIX.matcher(s);
        if (!m.find()) {
            return Double.NaN;
        }
        String t = m.group();
        if (t.endsWith("Infinity")) {
            return t.startsWith("-") ? Double.NEGATIVE_INFINITY : Double.POSITIVE_INFINITY;
        }
        return Double.parseDouble(t);
    }

    /** {@code Number(x.toFixed(digits))}, also what {@code parseFloat(x.toFixed(digits))} gives. */
    public static double fixed(double x, int digits) {
        return JsNumber.fixed(x, digits);
    }
}
