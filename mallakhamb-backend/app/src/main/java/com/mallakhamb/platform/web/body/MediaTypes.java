package com.mallakhamb.platform.web.body;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * The two Content-Type parsers Node's JSON body parser uses, which do not agree with each other, ported as they are:
 * {@code type-is} 1.6 over {@code media-typer} 0.3 decides whether the body is JSON ({@link #isJson}), and
 * {@code content-type} 1.0 reads its charset ({@link #charset}).
 */
final class MediaTypes {

    private MediaTypes() {}

    // media-typer 0.3.0
    private static final Pattern MT_PARAM =
            Pattern.compile("; *([!#$%&'*+\\-.0-9A-Z^_`a-z|~]+) *= *(\"(?:[ !\\u0023-\\u005b"
                    + "\\u005d-\\u007e\\u0080-\\u00ff]|\\\\[\\u0020-\\u007e])*\"|[!#$%&'*+\\-.0-9A-Z^_`a-z|~]+) *");
    private static final Pattern MT_TYPE =
            Pattern.compile("^ *([A-Za-z0-9][A-Za-z0-9!#$&^_-]{0,126})/([A-Za-z0-9][A-Za-z0-9!#$&^_.+-]{0,126}) *$");
    private static final Pattern MT_TYPE_NAME = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9!#$&^_-]{0,126}$");
    private static final Pattern MT_SUBTYPE_NAME = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9!#$&^_.-]{0,126}$");

    // content-type 1.0.5
    private static final Pattern CT_PARAM = Pattern.compile(
            "; *([!#$%&'*+.^_`|~0-9A-Za-z-]+) *= *(\"(?:[\\u000b\\u0020"
                    + "\\u0021\\u0023-\\u005b\\u005d-\\u007e\\u0080-\\u00ff]|\\\\[\\u000b\\u0020-\\u00ff])*\"|[!#$%&'*+.^_`|~0-9A-Za-z-]+) *");
    private static final Pattern CT_TYPE = Pattern.compile("^[!#$%&'*+.^_`|~0-9A-Za-z-]+/[!#$%&'*+.^_`|~0-9A-Za-z-]+$");
    private static final Pattern CT_QESC = Pattern.compile("\\\\([\\u000b\\u0020-\\u00ff])");

    /** {@code typeis(req, 'application/json')} for a request that has a body. */
    static boolean isJson(@Nullable String header) {
        String normalized = normalize(header);
        return normalized != null && "application/json".equals(normalized);
    }

    /** {@code tryNormalizeType}: media-typer's parse, parameters dropped, format; null when it throws. */
    private static @Nullable String normalize(@Nullable String value) {
        if (value == null || value.isEmpty()) {
            return null;
        }
        int index = value.indexOf(';');
        String type = index != -1 ? value.substring(0, index) : value;
        Matcher m = MT_TYPE.matcher(type.toLowerCase(Locale.ROOT));
        if (!m.matches()) {
            return null;
        }
        String main = m.group(1);
        String subtype = m.group(2);
        String suffix = null;
        int plus = subtype.lastIndexOf('+');
        if (plus != -1) {
            suffix = subtype.substring(plus + 1);
            subtype = subtype.substring(0, plus);
        }
        if (!params(MT_PARAM, value, index)) {
            return null;
        }
        // format()
        if (!MT_TYPE_NAME.matcher(main).matches()
                || subtype.isEmpty()
                || !MT_SUBTYPE_NAME.matcher(subtype).matches()) {
            return null;
        }
        String out = main + "/" + subtype;
        if (suffix != null && !suffix.isEmpty()) {
            if (!MT_TYPE_NAME.matcher(suffix).matches()) {
                return null;
            }
            out += "+" + suffix;
        }
        return out;
    }

    /** The parameter loop both libraries share: each match must start where the last ended, up to the end. */
    private static boolean params(Pattern param, String header, int index) {
        if (index == -1) {
            return true;
        }
        Matcher m = param.matcher(header);
        int at = index;
        while (at <= header.length() && m.find(at)) {
            if (m.start() != at) {
                return false;
            }
            if (m.end() == at) {
                break;
            }
            at = m.end();
        }
        return at == header.length();
    }

    /** body-parser's {@code getCharset}: content-type's charset parameter, lower-cased; null when the header does not parse. */
    static @Nullable String charset(@Nullable String header) {
        if (header == null || header.isEmpty()) {
            return null;
        }
        int index = header.indexOf(';');
        String type = jsTrim(index != -1 ? header.substring(0, index) : header);
        if (!CT_TYPE.matcher(type).matches()) {
            return null;
        }
        String charset = null;
        if (index != -1) {
            Matcher m = CT_PARAM.matcher(header);
            int at = index;
            while (m.find(at) && m.start() == at && m.end() > at) {
                String value = m.group(2);
                if (value.charAt(0) == '"') {
                    value = value.substring(1, value.length() - 1);
                    if (value.indexOf('\\') != -1) {
                        value = CT_QESC.matcher(value).replaceAll("$1");
                    }
                }
                if ("charset".equals(m.group(1).toLowerCase(Locale.ROOT))) {
                    charset = value;
                }
                at = m.end();
                if (at >= header.length()) {
                    break;
                }
            }
            if (at != header.length()) {
                return null;
            }
        }
        return (charset == null ? "" : charset).toLowerCase(Locale.ROOT);
    }

    /** {@code String.prototype.trim}: ECMAScript white space and line terminators. */
    static String jsTrim(String s) {
        int a = 0;
        int b = s.length();
        while (a < b && jsSpace(s.charAt(a))) {
            a++;
        }
        while (b > a && jsSpace(s.charAt(b - 1))) {
            b--;
        }
        return s.substring(a, b);
    }

    private static boolean jsSpace(char c) {
        return switch (c) {
            case '\t', '\n', 0x0B, '\f', '\r', ' ', 0xA0, 0x1680, 0x2028, 0x2029, 0x202F, 0x205F, 0x3000, 0xFEFF ->
                true;
            default -> c >= 0x2000 && c <= 0x200A;
        };
    }
}
