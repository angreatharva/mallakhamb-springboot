package com.mallakhamb.kernel.number;

import com.mallakhamb.kernel.text.JsString;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.MathContext;
import java.math.RoundingMode;
import java.util.regex.Pattern;

/**
 * JavaScript number semantics, exactly, for the operations the Node code relies on. The only place in the backend that
 * rounds or renders a number (engineering standards: enums-and-types, testing-conventions). Pinned by the golden
 * vectors in {@code golden/<edition>/jsnumber}.
 */
public final class JsNumber {

    private static final double TO_FIXED_LIMIT = 1e21;
    private static final Pattern DECIMAL =
            Pattern.compile("[+-]?(?:Infinity|(?:\\d+\\.?\\d*|\\.\\d+)(?:[eE][+-]?\\d+)?)");
    private static final Pattern HEX = Pattern.compile("0[xX][0-9a-fA-F]+");
    private static final Pattern OCTAL = Pattern.compile("0[oO][0-7]+");
    private static final Pattern BINARY = Pattern.compile("0[bB][01]+");

    private JsNumber() {}

    /** {@code String(x)}: ECMAScript Number::toString, the shortest digits that round-trip, laid out JS's way. */
    public static String toString(double x) {
        if (Double.isNaN(x)) {
            return "NaN";
        }
        if (x == 0) {
            return "0"; // also -0
        }
        if (Double.isInfinite(x)) {
            return x > 0 ? "Infinity" : "-Infinity";
        }
        // JDK 19+ Double.toString yields the shortest decimal that round-trips (JDK-4511638), except that it always
        // prints two significant digits: where one digit would do (subnormals such as 5e-324), it gives the closest
        // two-digit value (4.9E-324). JS prints the one digit, so try it.
        BigDecimal shortest = new BigDecimal(Double.toString(Math.abs(x))).stripTrailingZeros();
        if (shortest.precision() == 2) {
            BigDecimal oneDigit = shortest.round(new MathContext(1, RoundingMode.HALF_EVEN));
            if (Double.parseDouble(oneDigit.toString()) == Math.abs(x)) {
                shortest = oneDigit.stripTrailingZeros();
            }
        }
        String digits = shortest.unscaledValue().toString();
        int k = digits.length();
        int n = k - shortest.scale();
        StringBuilder out = new StringBuilder(x < 0 ? "-" : "");
        if (k <= n && n <= 21) {
            out.append(digits).append("0".repeat(n - k));
        } else if (0 < n && n <= 21) {
            out.append(digits, 0, n).append('.').append(digits, n, k);
        } else if (-6 < n && n <= 0) {
            out.append("0.").append("0".repeat(-n)).append(digits);
        } else {
            int e = n - 1;
            out.append(digits.charAt(0));
            if (k > 1) {
                out.append('.').append(digits, 1, k);
            }
            out.append('e').append(e < 0 ? '-' : '+').append(Math.abs(e));
        }
        return out.toString();
    }

    /**
     * {@code x.toFixed(digits)}: the nearest decimal with that many digits to the exact binary value, ties away from
     * zero, sign kept even when the result is zero ({@code (-0.0004).toFixed(3)} is {@code "-0.000"}), but not for
     * {@code -0}.
     */
    public static String toFixed(double x, int digits) {
        if (digits < 0 || digits > 100) {
            throw new IllegalArgumentException("toFixed() digits argument must be between 0 and 100");
        }
        if (Double.isNaN(x)) {
            return "NaN";
        }
        if (Math.abs(x) >= TO_FIXED_LIMIT) {
            return toString(x);
        }
        String plain = new BigDecimal(Math.abs(x))
                .setScale(digits, RoundingMode.HALF_UP)
                .toPlainString();
        return x < 0 ? "-" + plain : plain;
    }

    /** {@code Math.round(x)}: half up toward +Infinity, with JS's {@code -0} results for {@code -0.5 <= x < 0}. */
    public static double round(double x) {
        if (Double.isNaN(x) || Double.isInfinite(x) || x == 0) {
            return x;
        }
        if (x > 0 && x < 0.5) {
            return 0.0;
        }
        if (x < 0 && x >= -0.5) {
            return -0.0;
        }
        double floor = Math.floor(x);
        return x - floor >= 0.5 ? floor + 1 : floor;
    }

    /** {@code Number(s)}: JS whitespace trimmed, {@code ""} is 0, decimal, Infinity, or an unsigned 0x/0o/0b literal. */
    public static double numberOf(String s) {
        if (s == null) {
            return 0; // Number(null)
        }
        String t = trim(s);
        if (t.isEmpty()) {
            return 0;
        }
        if (DECIMAL.matcher(t).matches()) {
            if (t.endsWith("Infinity")) {
                return t.startsWith("-") ? Double.NEGATIVE_INFINITY : Double.POSITIVE_INFINITY;
            }
            return Double.parseDouble(t);
        }
        if (HEX.matcher(t).matches()) {
            return new BigInteger(t.substring(2), 16).doubleValue();
        }
        if (OCTAL.matcher(t).matches()) {
            return new BigInteger(t.substring(2), 8).doubleValue();
        }
        if (BINARY.matcher(t).matches()) {
            return new BigInteger(t.substring(2), 2).doubleValue();
        }
        return Double.NaN;
    }

    /**
     * {@code parseInt(s, 10)}: JS whitespace trimmed at the start, an optional sign, then the longest run of ASCII
     * digits; anything after it is ignored ({@code "12abc"} is 12). No digits: NaN. {@code "-0"} is {@code -0}.
     */
    public static double parseInt10(String s) {
        if (s == null) {
            return Double.NaN;
        }
        String t = trim(s);
        int i = 0;
        boolean negative = false;
        if (i < t.length() && (t.charAt(i) == '+' || t.charAt(i) == '-')) {
            negative = t.charAt(i) == '-';
            i++;
        }
        int start = i;
        while (i < t.length() && t.charAt(i) >= '0' && t.charAt(i) <= '9') {
            i++;
        }
        if (i == start) {
            return Double.NaN;
        }
        double magnitude = new BigDecimal(t.substring(start, i)).doubleValue();
        return negative ? -magnitude : magnitude;
    }

    /**
     * {@code parseInt(s)} without a radix, as Node's pagination calls it: like {@link #parseInt10} except that a
     * {@code 0x}/{@code 0X} after the sign switches to hexadecimal ({@code "0x10"} is 16, {@code "0x"} is NaN).
     * {@code "010"} stays decimal, and {@code "0b11"} is 0.
     */
    public static double parseInt(String s) {
        if (s == null) {
            return Double.NaN;
        }
        String t = trim(s);
        int i = 0;
        boolean negative = false;
        if (i < t.length() && (t.charAt(i) == '+' || t.charAt(i) == '-')) {
            negative = t.charAt(i) == '-';
            i++;
        }
        if (i + 1 < t.length() && t.charAt(i) == '0' && (t.charAt(i + 1) == 'x' || t.charAt(i + 1) == 'X')) {
            int start = i + 2;
            int end = start;
            while (end < t.length() && Character.digit(t.charAt(end), 16) >= 0 && t.charAt(end) < 128) {
                end++;
            }
            if (end == start) {
                return Double.NaN;
            }
            double magnitude = new BigInteger(t.substring(start, end), 16).doubleValue();
            return negative ? -magnitude : magnitude;
        }
        return parseInt10(s);
    }

    /** {@code JSON.stringify(x)}: the JS rendering, or {@code null} for NaN and the infinities. */
    public static String toJson(double x) {
        return Double.isNaN(x) || Double.isInfinite(x) ? "null" : toString(x);
    }

    /** {@code parseFloat(x.toFixed(digits))}, the Node idiom for rounding a stored number. */
    public static double fixed(double x, int digits) {
        return Double.parseDouble(toFixed(x, digits));
    }

    private static String trim(String s) {
        return JsString.trim(s);
    }
}
