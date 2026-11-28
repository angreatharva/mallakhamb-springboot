package com.mallakhamb.platform.web.validation;

import com.mallakhamb.platform.json.JsStrings;
import java.util.ArrayList;
import java.util.List;

/**
 * validator.js 13.15.35 {@code isEmail(str)} with its default options (no display name, UTF-8 local part allowed, TLD
 * required, no IP domain, 254/64 length limits), with {@code isFQDN}, {@code isByteLength} and {@code isLength}.
 * Written as loops over UTF-16 code units rather than Java regexes: JS regexes without the {@code u} flag see code
 * units and JS's own {@code \s}, Java's see code points and a narrower {@code \s}.
 */
public final class IsEmail {

    private IsEmail() {}

    /**
     * {@code encodeURI} throws {@code URIError: URI malformed} on a lone surrogate; isByteLength lets it escape, and so
     * does express-validator (Node answers 500).
     */
    public static final class UriError extends RuntimeException {
        private static final long serialVersionUID = 1L;

        UriError() {
            super("URI malformed", null, false, false);
        }
    }

    public static boolean isEmail(String str) {
        if (str.length() > 254) {
            return false;
        }
        List<String> parts = split(str, '@');
        String domain = parts.remove(parts.size() - 1);
        String user = String.join("@", parts);
        if (byteLength(user) > 64 || byteLength(domain) > 254) {
            return false;
        }
        if (!isFqdn(domain)) {
            return false; // allow_ip_domain is off
        }
        if (!user.isEmpty() && user.charAt(0) == '"' && user.charAt(user.length() - 1) == '"') {
            return quotedUser(user.substring(1, Math.max(1, user.length() - 1)));
        }
        for (String part : split(user, '.')) {
            if (part.isEmpty()) {
                return false;
            }
            for (int i = 0; i < part.length(); i++) {
                if (!userChar(part.charAt(i))) {
                    return false;
                }
            }
        }
        return true;
    }

    /** {@code emailUserUtf8Part}: {@code [a-z\d!#$%&'*+\-/=?^_`{|}~\u00A1-\uD7FF\uF900-\uFDCF\uFDF0-\uFFEF]} (i). */
    private static boolean userChar(char c) {
        return asciiAlnum(c)
                || "!#$%&'*+-/=?^_`{|}~".indexOf(c) >= 0
                || (c >= '\u00A1' && c <= '\uD7FF')
                || (c >= '\uF900' && c <= '\uFDCF')
                || (c >= '\uFDF0' && c <= '\uFFEF');
    }

    /** {@code quotedEmailUserUtf8}: plain characters, or a backslash and an escapable one. */
    private static boolean quotedUser(String s) {
        int i = 0;
        while (i < s.length()) {
            char c = s.charAt(i);
            if (quotedPlain(c)) {
                i++;
            } else if (c == '\\' && i + 1 < s.length() && quotedEscaped(s.charAt(i + 1))) {
                i += 2;
            } else {
                return false;
            }
        }
        return true;
    }

    private static boolean quotedPlain(char c) {
        return JsStrings.isSpace(c)
                || (c >= 0x01 && c <= 0x08)
                || c == 0x0b
                || c == 0x0c
                || (c >= 0x0e && c <= 0x1f)
                || c == 0x7f
                || c == 0x21
                || (c >= 0x23 && c <= 0x5b)
                || (c >= 0x5d && c <= 0x7e)
                || utf8Range(c, '\u00A0');
    }

    private static boolean quotedEscaped(char c) {
        return (c >= 0x01 && c <= 0x09) || c == 0x0b || c == 0x0c || (c >= 0x0d && c <= 0x7f) || utf8Range(c, '\u00A0');
    }

    private static boolean utf8Range(char c, char from) {
        return (c >= from && c <= '\uD7FF') || (c >= '\uF900' && c <= '\uFDCF') || (c >= '\uFDF0' && c <= '\uFFEF');
    }

    /** {@code isFQDN(str)} with require_tld, no underscores, no trailing dot, no numeric TLD, 63-character labels. */
    static boolean isFqdn(String str) {
        List<String> parts = split(str, '.');
        String tld = parts.get(parts.size() - 1);
        if (parts.size() < 2 || !tldShape(tld)) {
            return false;
        }
        for (int i = 0; i < tld.length(); i++) {
            if (JsStrings.isSpace(tld.charAt(i))) {
                return false;
            }
        }
        if (!tld.isEmpty() && tld.chars().allMatch(ch -> ch >= '0' && ch <= '9')) {
            return false;
        }
        for (String part : parts) {
            if (part.length() > 63 || part.isEmpty()) {
                return false;
            }
            for (int i = 0; i < part.length(); i++) {
                char c = part.charAt(i);
                // [a-z_\u00A1-\uFFFF0-9-] (i), then no [\uFF01-\uFF5E], no underscore
                boolean allowed = asciiAlnum(c) || c == '-' || c == '_' || c >= '\u00A1';
                if (!allowed || (c >= '\uFF01' && c <= '\uFF5E') || c == '_') {
                    return false;
                }
            }
            if (part.charAt(0) == '-' || part.charAt(part.length() - 1) == '-') {
                return false;
            }
        }
        return true;
    }

    /** {@code ^([a-z\u00A1-\u00A8\u00AA-\uD7FF\uF900-\uFDCF\uFDF0-\uFFEF]{2,}|xn[a-z0-9-]{2,})$} (i). */
    private static boolean tldShape(String tld) {
        if (tld.length() >= 2) {
            boolean letters = true;
            for (int i = 0; i < tld.length() && letters; i++) {
                char c = tld.charAt(i);
                letters = asciiLetter(c)
                        || (c >= '\u00A1' && c <= '\u00A8')
                        || (c >= '\u00AA' && c <= '\uD7FF')
                        || (c >= '\uF900' && c <= '\uFDCF')
                        || (c >= '\uFDF0' && c <= '\uFFEF');
            }
            if (letters) {
                return true;
            }
        }
        if (tld.length() >= 4
                && (tld.charAt(0) == 'x' || tld.charAt(0) == 'X')
                && (tld.charAt(1) == 'n' || tld.charAt(1) == 'N')) {
            for (int i = 2; i < tld.length(); i++) {
                char c = tld.charAt(i);
                if (!asciiAlnum(c) && c != '-') {
                    return false;
                }
            }
            return true;
        }
        return false;
    }

    /**
     * {@code isByteLength}'s length: {@code encodeURI(str).split(/%..|./).length - 1}, which is the UTF-8 byte count
     * (each escaped byte and each kept character counts one). Throws as {@code encodeURI} does on a lone surrogate.
     */
    static int byteLength(String s) {
        int n = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (Character.isHighSurrogate(c)) {
                if (i + 1 < s.length() && Character.isLowSurrogate(s.charAt(i + 1))) {
                    n += 4;
                    i++;
                    continue;
                }
                throw new UriError();
            }
            if (Character.isLowSurrogate(c)) {
                throw new UriError();
            }
            n += c < 0x80 ? 1 : c < 0x800 ? 2 : 3;
        }
        return n;
    }

    /**
     * {@code isLength}'s length: code units, less one per surrogate pair and per variation selector that follows
     * another character ({@code /[^\uFE0F\uFE0E][\uFE0F\uFE0E]/g}, non-overlapping).
     */
    static int length(String s) {
        int presentation = 0;
        for (int i = 0; i + 1 < s.length(); ) {
            if (!variation(s.charAt(i)) && variation(s.charAt(i + 1))) {
                presentation++;
                i += 2;
            } else {
                i++;
            }
        }
        int pairs = 0;
        for (int i = 0; i + 1 < s.length(); ) {
            if (Character.isHighSurrogate(s.charAt(i)) && Character.isLowSurrogate(s.charAt(i + 1))) {
                pairs++;
                i += 2;
            } else {
                i++;
            }
        }
        return s.length() - presentation - pairs;
    }

    private static boolean variation(char c) {
        return c == '\uFE0F' || c == '\uFE0E';
    }

    private static boolean asciiLetter(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z');
    }

    private static boolean asciiAlnum(char c) {
        return asciiLetter(c) || (c >= '0' && c <= '9');
    }

    /** {@code str.split(ch)}: every piece, empty ones included. */
    static List<String> split(String s, char ch) {
        List<String> out = new ArrayList<>();
        int start = 0;
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) == ch) {
                out.add(s.substring(start, i));
                start = i + 1;
            }
        }
        out.add(s.substring(start));
        return out;
    }
}
