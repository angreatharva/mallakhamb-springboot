package com.mallakhamb.platform.security;

import com.mallakhamb.platform.web.body.V8Json;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * Cookies as Node reads and writes them: {@code cookie-parser} 1.4.7 over {@code cookie} 0.7.2 on the way in
 * ({@code req.cookies}: first occurrence wins, quotes stripped, {@code %}-decoded when it decodes, {@code j:} values
 * JSON-parsed), Express 4.22's {@code res.cookie} / {@code res.clearCookie} over {@code cookie.serialize} on the way
 * out ({@code encodeURIComponent} values, attributes in cookie's order, {@code Expires} as {@code toUTCString}).
 */
public final class NodeCookies {

    /** Request attribute: {@code req.cookies} ({@code Map<String, Object>}). */
    public static final String ATTRIBUTE = NodeCookies.class.getName() + ".cookies";

    /** {@code Date.prototype.toUTCString}. */
    private static final DateTimeFormatter UTC_STRING = DateTimeFormatter.ofPattern(
                    "EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.ENGLISH)
            .withZone(ZoneOffset.UTC);

    private NodeCookies() {}

    /** {@code res.cookie} options that Node uses: {@code maxAge} in milliseconds, or none. */
    public record Options(
            @Nullable Long maxAgeMs,
            String path,
            boolean httpOnly,
            boolean secure,
            @Nullable String sameSite) {}

    /** {@code req.cookies}, as cookie-parser set it (empty when the parser has not run). */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> of(HttpServletRequest request) {
        return request.getAttribute(ATTRIBUTE) instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
    }

    /** The request's {@code Cookie} header as Node sees it: repeated headers joined with {@code "; "}. */
    public static @Nullable String header(HttpServletRequest request) {
        var values = Collections.list(request.getHeaders("Cookie"));
        return values.isEmpty() ? null : String.join("; ", values);
    }

    /** cookie-parser: {@code cookie.parse(header)}, then {@code JSONCookies}. */
    public static Map<String, Object> parse(@Nullable String str) {
        Map<String, Object> obj = new LinkedHashMap<>();
        if (str == null || str.length() < 2) {
            return obj;
        }
        int len = str.length();
        int index = 0;
        do {
            int eqIdx = str.indexOf('=', index);
            if (eqIdx == -1) {
                break;
            }
            int endIdx = str.indexOf(';', index);
            if (endIdx == -1) {
                endIdx = len;
            } else if (eqIdx > endIdx) {
                index = str.lastIndexOf(';', eqIdx - 1) + 1;
                continue;
            }
            int keyStart = startIndex(str, index, eqIdx);
            int keyEnd = endIndex(str, eqIdx, keyStart);
            String key = str.substring(keyStart, keyEnd);
            if (!obj.containsKey(key) && !"__proto__".equals(key)) { // obj.__proto__ = "x" is a no-op in JS
                int valStart = startIndex(str, eqIdx + 1, endIdx);
                int valEnd = endIndex(str, endIdx, valStart);
                if (valStart < str.length()
                        && valEnd > 0
                        && str.charAt(valStart) == '"'
                        && str.charAt(valEnd - 1) == '"') {
                    valStart++;
                    valEnd--;
                }
                obj.put(key, tryDecode(str.substring(valStart, Math.max(valStart, valEnd))));
            }
            index = endIdx + 1;
        } while (index < len);
        for (Map.Entry<String, Object> e : obj.entrySet()) {
            Object json = jsonCookie((String) e.getValue());
            if (truthy(json)) {
                e.setValue(json);
            }
        }
        return obj;
    }

    private static int startIndex(String str, int index, int max) {
        do {
            if (index >= str.length()) {
                return index; // charCodeAt past the end is NaN: not a space
            }
            char c = str.charAt(index);
            if (c != ' ' && c != '\t') {
                return index;
            }
        } while (++index < max);
        return max;
    }

    private static int endIndex(String str, int index, int min) {
        while (index > min) {
            char c = str.charAt(--index);
            if (c != ' ' && c != '\t') {
                return index + 1;
            }
        }
        return min;
    }

    /** cookie's {@code decode} under {@code tryDecode}: {@code decodeURIComponent} when there is a {@code %}. */
    private static String tryDecode(String s) {
        if (s.indexOf('%') == -1) {
            return s;
        }
        String decoded = decodeUriComponent(s);
        return decoded == null ? s : decoded;
    }

    /** {@code decodeURIComponent}, or null where it throws (a bad escape or invalid UTF-8). */
    static @Nullable String decodeUriComponent(String s) {
        StringBuilder out = new StringBuilder(s.length());
        int i = 0;
        while (i < s.length()) {
            char c = s.charAt(i);
            if (c != '%') {
                out.append(c);
                i++;
                continue;
            }
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            while (i < s.length() && s.charAt(i) == '%') {
                if (i + 3 > s.length()) {
                    return null; // "%" or "%4" at the end: URIError
                }
                int hi = Character.digit(s.charAt(i + 1), 16);
                int lo = Character.digit(s.charAt(i + 2), 16);
                if (hi < 0 || lo < 0 || s.charAt(i + 1) > 0x7F || s.charAt(i + 2) > 0x7F) {
                    return null;
                }
                bytes.write(hi << 4 | lo);
                i += 3;
            }
            String text = strictUtf8(bytes.toByteArray());
            if (text == null) {
                return null;
            }
            out.append(text);
        }
        return out.toString();
    }

    private static @Nullable String strictUtf8(byte[] b) {
        try {
            return StandardCharsets.UTF_8
                    .newDecoder()
                    .decode(java.nio.ByteBuffer.wrap(b))
                    .toString();
        } catch (java.nio.charset.CharacterCodingException e) {
            return null;
        }
    }

    private static @Nullable Object jsonCookie(String str) {
        if (!str.startsWith("j:")) {
            return null;
        }
        try {
            return V8Json.parse(str.substring(2));
        } catch (V8Json.SyntaxError e) {
            return null;
        }
    }

    private static boolean truthy(@Nullable Object v) {
        if (v == null || Boolean.FALSE.equals(v) || "".equals(v)) {
            return false;
        }
        return !(v instanceof Double d) || (d != 0 && !d.isNaN());
    }

    // ---- writing ------------------------------------------------------------------------------------------------

    /** {@code res.cookie(name, value, options)}: appends a Set-Cookie header. */
    public static void set(HttpServletResponse res, Clock clock, String name, String value, Options opts) {
        res.addHeader("Set-Cookie", setCookie(clock, name, value, opts));
    }

    /** {@code res.clearCookie(name, options)}: empty value, {@code Expires} at {@code new Date(1)}. */
    public static void clear(HttpServletResponse res, String name, Options opts) {
        res.addHeader("Set-Cookie", clearCookie(name, opts));
    }

    /** The Set-Cookie value {@code res.cookie} makes: {@code Max-Age} in seconds, {@code Expires} now + maxAge. */
    public static String setCookie(Clock clock, String name, String value, Options opts) {
        StringBuilder str = new StringBuilder(name).append('=').append(encodeUriComponent(value));
        Instant expires = null;
        if (opts.maxAgeMs() != null) {
            expires = Instant.ofEpochMilli(clock.millis() + opts.maxAgeMs());
            str.append("; Max-Age=").append(Math.floorDiv(opts.maxAgeMs(), 1000L));
        }
        return attributes(str, opts, expires);
    }

    /** The Set-Cookie value {@code res.clearCookie} makes (it never carries the options' maxAge). */
    public static String clearCookie(String name, Options opts) {
        return attributes(new StringBuilder(name).append('='), opts, Instant.ofEpochMilli(1));
    }

    /** {@code cookie.serialize}'s order after Max-Age: Path, Expires, HttpOnly, Secure, SameSite. */
    private static String attributes(StringBuilder str, Options opts, @Nullable Instant expires) {
        if (!opts.path().isEmpty()) {
            str.append("; Path=").append(opts.path());
        }
        if (expires != null) {
            str.append("; Expires=").append(UTC_STRING.format(expires));
        }
        if (opts.httpOnly()) {
            str.append("; HttpOnly");
        }
        if (opts.secure()) {
            str.append("; Secure");
        }
        if (opts.sameSite() != null) {
            str.append(
                    switch (opts.sameSite()) {
                        case "lax" -> "; SameSite=Lax";
                        case "strict" -> "; SameSite=Strict";
                        case "none" -> "; SameSite=None";
                        default -> throw new IllegalArgumentException("option sameSite is invalid");
                    });
        }
        return str.toString();
    }

    /** {@code encodeURIComponent}. */
    static String encodeUriComponent(String s) {
        StringBuilder out = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            i += Character.charCount(cp);
            if ((cp >= 'A' && cp <= 'Z')
                    || (cp >= 'a' && cp <= 'z')
                    || (cp >= '0' && cp <= '9')
                    || "-_.!~*'()".indexOf(cp) >= 0) {
                out.append((char) cp);
            } else {
                if (Character.isSurrogate((char) cp) && cp < 0x10000) {
                    throw new IllegalArgumentException("URI malformed"); // encodeURIComponent throws URIError
                }
                for (byte b : new String(Character.toChars(cp)).getBytes(StandardCharsets.UTF_8)) {
                    out.append('%').append(String.format("%02X", b & 0xFF));
                }
            }
        }
        return out.toString();
    }
}
