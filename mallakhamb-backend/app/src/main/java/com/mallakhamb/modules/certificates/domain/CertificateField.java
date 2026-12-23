package com.mallakhamb.modules.certificates.domain;

import com.mallakhamb.kernel.number.JsNumber;
import com.mallakhamb.platform.json.JsValues;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * One field of a template as the renderer reads it (certificate-renderer.js): a stored or an editor-sent field, read as
 * leniently as Node reads it ({@code Number(x) || fallback}), so a template stored before a default existed still draws.
 *
 * @param rect a text field's box (PDF points, origin bottom-left)
 * @param options a choice field's options
 */
public record CertificateField(
        String key,
        String type,
        String bind,
        String label,
        @Nullable Rect rect,
        String font,
        double size,
        double minSize,
        String align,
        String caseMode,
        String color,
        String mode,
        String whenNoMatch,
        double thickness,
        List<Option> options) {

    /** A box in PDF points. */
    public record Rect(double x, double y, double w, double h) {}

    /** One option of a choice field: the value it stands for, and where it is printed. */
    public record Option(String label, String value, Rect rect) {}

    static final double DEFAULT_SIZE = 28;
    static final double DEFAULT_MIN_SIZE = 10;
    static final double DEFAULT_THICKNESS = 2;

    /** {@code Number(v)}: NaN for anything that does not read. */
    public static double number(@Nullable Object v) {
        if (v instanceof Number n) {
            return n.doubleValue();
        }
        if (v instanceof String s) {
            return JsNumber.numberOf(s);
        }
        if (v == null) {
            return 0;
        }
        return v instanceof Boolean b ? (b ? 1 : 0) : Double.NaN;
    }

    /** {@code Number(v) || fallback}. */
    private static double orElse(@Nullable Object v, double fallback) {
        double n = number(v);
        return Double.isNaN(n) || n == 0 ? fallback : n;
    }

    private static String text(@Nullable Object v, String fallback) {
        return JsValues.truthy(v) ? JsValues.string(v) : fallback;
    }

    private static @Nullable Rect rectOf(@Nullable Object r) {
        if (!(r instanceof Map<?, ?> m)) {
            return null;
        }
        return new Rect(number(m.get("x")), number(m.get("y")), number(m.get("w")), number(m.get("h")));
    }

    /** A field as stored ({@code certificatetemplates.fields[]}) or as {@code cleanFields} made it. */
    public static CertificateField of(Map<?, ?> f) {
        double size = orElse(f.get("size"), DEFAULT_SIZE);
        List<Option> options = new ArrayList<>();
        if (f.get("options") instanceof List<?> list) {
            for (Object o : list) {
                Rect box = o instanceof Map<?, ?> om ? rectOf(om.get("rect")) : null;
                if (box != null) {
                    Map<?, ?> om = (Map<?, ?>) o;
                    options.add(new Option(
                            JsValues.truthy(om.get("label")) ? JsValues.string(om.get("label")) : "",
                            JsValues.string(om.get("value")),
                            box));
                }
            }
        }
        return new CertificateField(
                text(f.get("key"), ""),
                text(f.get("type"), ""),
                text(f.get("bind"), ""),
                text(f.get("label"), ""),
                rectOf(f.get("rect")),
                text(f.get("font"), ""),
                size,
                Math.min(orElse(f.get("minSize"), DEFAULT_MIN_SIZE), size),
                text(f.get("align"), ""),
                text(f.get("case"), ""),
                text(f.get("color"), ""),
                text(f.get("mode"), ""),
                text(f.get("whenNoMatch"), ""),
                orElse(f.get("thickness"), DEFAULT_THICKNESS),
                options);
    }
}
