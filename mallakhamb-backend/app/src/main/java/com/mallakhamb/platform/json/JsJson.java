package com.mallakhamb.platform.json;

import com.mallakhamb.kernel.number.JsNumber;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * {@code JSON.stringify(value)} (no replacer, no indent) for JavaScript-shaped Java values: {@link Map} (its own
 * order), {@link List}, {@link String}, {@link Number} (as a JS number: {@link JsNumber#toJson}, so non-finite is
 * {@code null}), {@link Boolean} and {@code null}. Strings are escaped as ES2019 does it, lone surrogates included.
 */
public final class JsJson {

    private JsJson() {}

    public static String stringify(@Nullable Object value) {
        StringBuilder out = new StringBuilder();
        write(out, value);
        return out.toString();
    }

    private static void write(StringBuilder out, @Nullable Object v) {
        switch (v) {
            case null -> out.append("null");
            case Map<?, ?> m -> {
                out.append('{');
                boolean first = true;
                for (Map.Entry<?, ?> e : m.entrySet()) {
                    if (!first) {
                        out.append(',');
                    }
                    first = false;
                    quote(out, String.valueOf(e.getKey()));
                    out.append(':');
                    write(out, e.getValue());
                }
                out.append('}');
            }
            case List<?> l -> {
                out.append('[');
                for (int i = 0; i < l.size(); i++) {
                    if (i > 0) {
                        out.append(',');
                    }
                    write(out, l.get(i));
                }
                out.append(']');
            }
            case Number n -> out.append(JsNumber.toJson(n.doubleValue()));
            case Boolean b -> out.append(b.booleanValue());
            // a BSON date off a lean read: Date.prototype.toJSON
            case java.util.Date d -> quote(out, isoString(d.getTime()));
            // an ObjectId's toJSON is its hex string, which is also its toString
            default -> quote(out, v.toString());
        }
    }

    /**
     * {@code Date.prototype.toISOString}: {@code YYYY-MM-DDTHH:mm:ss.sssZ}, the year as {@code ±YYYYYY} outside
     * 0000-9999.
     */
    public static String isoString(long epochMs) {
        java.time.LocalDateTime t = java.time.LocalDateTime.ofEpochSecond(
                Math.floorDiv(epochMs, 1000L),
                (int) Math.floorMod(epochMs, 1000L) * 1_000_000,
                java.time.ZoneOffset.UTC);
        int year = t.getYear();
        String y = year >= 0 && year <= 9999
                ? String.format(java.util.Locale.ROOT, "%04d", year)
                : (year < 0 ? "-" : "+") + String.format(java.util.Locale.ROOT, "%06d", Math.abs(year));
        return String.format(
                java.util.Locale.ROOT,
                "%s-%02d-%02dT%02d:%02d:%02d.%03dZ",
                y,
                t.getMonthValue(),
                t.getDayOfMonth(),
                t.getHour(),
                t.getMinute(),
                t.getSecond(),
                t.getNano() / 1_000_000);
    }

    /** {@code QuoteJSONString}. */
    public static void quote(StringBuilder out, String s) {
        out.append('"');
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
                        hex(out, c);
                    } else if (Character.isHighSurrogate(c)) {
                        if (i + 1 < s.length() && Character.isLowSurrogate(s.charAt(i + 1))) {
                            out.append(c).append(s.charAt(++i));
                        } else {
                            hex(out, c);
                        }
                    } else if (Character.isLowSurrogate(c)) {
                        hex(out, c);
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        out.append('"');
    }

    private static void hex(StringBuilder out, char c) {
        out.append("\\u");
        String h = Integer.toHexString(c);
        out.append("0".repeat(4 - h.length())).append(h);
    }
}
