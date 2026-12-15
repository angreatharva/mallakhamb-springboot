package com.mallakhamb.platform.web.body;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * {@code JSON.parse} as V8 does it (src/json/json-parser.cc, Node 22/24), down to the error messages Node's body
 * parser sends back: the same tokens, the same checks in the same order, the same positions (UTF-16 units, as Java
 * strings count) and {@code (line N column M)}, and the same context window for "Unexpected token" messages.
 * Iterative, as V8 is: no nesting depth overflows it.
 *
 * <p>Values are JavaScript's: objects are {@link JsObject} (insertion order, array-index keys first in numeric
 * order, a repeated key keeps its first place and takes the last value), arrays are {@link List}, numbers are
 * {@link Double} (so {@code 12345678901234567890} is {@code 1.2345678901234567E19}, {@code -0} stays {@code -0.0},
 * {@code 1e400} is infinite), and JSON {@code null} is Java {@code null}.
 *
 * <p>Checked against Node by {@code contract/body-parsing.json} (V8JsonNodeParityTest).
 */
public final class V8Json {

    /** {@code SyntaxError} from {@code JSON.parse}: {@link #getMessage()} is V8's text. */
    public static final class SyntaxError extends RuntimeException {
        private static final long serialVersionUID = 1L;

        SyntaxError(String message) {
            super(message, null, false, false);
        }
    }

    /** A JavaScript object built by {@code JSON.parse}: property order as V8 keeps it. */
    public static final class JsObject extends LinkedHashMap<String, @Nullable Object> {
        private static final long serialVersionUID = 1L;

        /** Array-index keys ("0".."4294967294", canonical) come first, ascending, as in every JS object. */
        static JsObject ordered(Map<String, @Nullable Object> props) {
            JsObject out = new JsObject();
            List<String> indices = new ArrayList<>();
            for (String k : props.keySet()) {
                if (isArrayIndex(k)) {
                    indices.add(k);
                }
            }
            if (indices.isEmpty()) {
                out.putAll(props);
                return out;
            }
            indices.sort((a, b) -> Long.compare(Long.parseLong(a), Long.parseLong(b)));
            for (String k : indices) {
                out.put(k, props.get(k));
            }
            for (Map.Entry<String, @Nullable Object> e : props.entrySet()) {
                if (!isArrayIndex(e.getKey())) {
                    out.put(e.getKey(), e.getValue());
                }
            }
            return out;
        }

        static boolean isArrayIndex(String k) {
            int n = k.length();
            if (n == 0 || n > 10 || (n > 1 && k.charAt(0) == '0')) {
                return false;
            }
            for (int i = 0; i < n; i++) {
                char c = k.charAt(i);
                if (c < '0' || c > '9') {
                    return false;
                }
            }
            return Long.parseLong(k) <= 4_294_967_294L;
        }
    }

    private enum Token {
        STRING,
        NUMBER,
        LBRACE,
        RBRACE,
        LBRACK,
        RBRACK,
        TRUE_LITERAL,
        FALSE_LITERAL,
        NULL_LITERAL,
        WHITESPACE,
        COLON,
        COMMA,
        ILLEGAL,
        EOS
    }

    private static final int MAX_CONTEXT = 10;
    private static final int MIN_SOURCE_FOR_CONTEXT = MAX_CONTEXT * 2 + 1;
    private static final int END = -1;

    private static final String PROP_NAME_OR_RBRACE = "Expected property name or '}' in JSON";
    private static final String DOUBLE_QUOTED_PROP_NAME = "Expected double-quoted property name in JSON";
    private static final String COLON_AFTER_PROP_NAME = "Expected ':' after property name in JSON";
    private static final String COMMA_OR_RBRACE = "Expected ',' or '}' after property value in JSON";
    private static final String COMMA_OR_RBRACK = "Expected ',' or ']' after array element in JSON";
    private static final String NON_WHITESPACE = "Unexpected non-whitespace character after JSON";
    private static final String UNTERMINATED_STRING = "Unterminated string in JSON";
    private static final String BAD_CONTROL = "Bad control character in string literal in JSON";
    private static final String BAD_UNICODE_ESCAPE = "Bad Unicode escape in JSON";
    private static final String BAD_ESCAPED_CHAR = "Bad escaped character in JSON";
    private static final String NO_NUMBER_AFTER_MINUS = "No number after minus sign in JSON";
    private static final String EXPONENT_MISSING = "Exponent part is missing a number in JSON";
    private static final String UNTERMINATED_FRACTION = "Unterminated fractional number in JSON";

    private final String source;
    private final int end;
    private int cursor;
    private Token next = Token.EOS;

    private V8Json(String source) {
        this.source = source;
        this.end = source.length();
    }

    /** {@code JSON.parse(text)}. */
    public static @Nullable Object parse(String text) {
        return new V8Json(text).parseJson();
    }

    // ---- tokens -------------------------------------------------------------------------------------------------

    private static Token tokenOf(int c) {
        if (c == END) {
            return Token.EOS;
        }
        if (c > 0xFF) {
            return Token.ILLEGAL;
        }
        return switch (c) {
            case '"' -> Token.STRING;
            case '-', '0', '1', '2', '3', '4', '5', '6', '7', '8', '9' -> Token.NUMBER;
            case '{' -> Token.LBRACE;
            case '}' -> Token.RBRACE;
            case '[' -> Token.LBRACK;
            case ']' -> Token.RBRACK;
            case 't' -> Token.TRUE_LITERAL;
            case 'f' -> Token.FALSE_LITERAL;
            case 'n' -> Token.NULL_LITERAL;
            case ' ', '\t', '\n', '\r' -> Token.WHITESPACE;
            case ':' -> Token.COLON;
            case ',' -> Token.COMMA;
            default -> Token.ILLEGAL;
        };
    }

    private int current() {
        return cursor < end ? source.charAt(cursor) : END;
    }

    private int nextCharacter() {
        cursor++;
        return current();
    }

    private Token peek() {
        return next;
    }

    private void advance() {
        cursor++;
    }

    private void skipWhitespace() {
        while (cursor < end) {
            Token t = tokenOf(source.charAt(cursor));
            if (t != Token.WHITESPACE) {
                next = t;
                return;
            }
            cursor++;
        }
        next = Token.EOS;
    }

    private boolean check(Token token) {
        skipWhitespace();
        if (next != token) {
            return false;
        }
        advance();
        return true;
    }

    private void expect(Token token, String template) {
        if (peek() == token) {
            advance();
        } else {
            throw report(peek(), template);
        }
    }

    private void expectNext(Token token, String template) {
        skipWhitespace();
        expect(token, template);
    }

    // ---- errors -------------------------------------------------------------------------------------------------

    private SyntaxError reportCharacter(int c) {
        return report(tokenOf(c), null);
    }

    /** V8's {@code ReportUnexpectedToken}: the template given, else the one for the token. */
    private SyntaxError report(Token token, @Nullable String template) {
        int pos = cursor;
        if (template != null) {
            return new SyntaxError(template + " at position " + pos + location(pos));
        }
        return new SyntaxError(
                switch (token) {
                    case EOS -> "Unexpected end of JSON input";
                    case NUMBER -> "Unexpected number in JSON at position " + pos + location(pos);
                    case STRING -> "Unexpected string in JSON at position " + pos + location(pos);
                    default -> unexpectedToken(pos);
                });
    }

    private String unexpectedToken(int pos) {
        if (isSpecialString()) {
            return "\"" + source + "\" is not valid JSON";
        }
        String token = String.valueOf(source.charAt(pos));
        int length = source.length();
        if (length < MIN_SOURCE_FOR_CONTEXT) {
            return "Unexpected token '" + token + "', \"" + source + "\" is not valid JSON";
        }
        if (pos < MAX_CONTEXT) {
            return "Unexpected token '" + token + "', \"" + source.substring(0, pos + MAX_CONTEXT)
                    + "\"... is not valid JSON";
        }
        if (pos < length - MAX_CONTEXT) {
            return "Unexpected token '" + token + "', ...\"" + source.substring(pos - MAX_CONTEXT, pos + MAX_CONTEXT)
                    + "\"... is not valid JSON";
        }
        return "Unexpected token '" + token + "', ...\"" + source.substring(pos - MAX_CONTEXT) + "\" is not valid JSON";
    }

    private boolean isSpecialString() {
        return switch (source) {
            case "[object Object]", "undefined", "Infinity", "NaN" -> true;
            default -> false;
        };
    }

    /** {@code CalculateFileLocation}: JSON's line terminators are CR and LF, and CRLF counts once. */
    private String location(int pos) {
        int line = 1;
        int lastLineBreak = 0;
        for (int i = 0; i < pos; i++) {
            char c = source.charAt(i);
            if (c == '\r' && i < pos - 1 && source.charAt(i + 1) == '\n') {
                i++;
                c = '\n';
            }
            if (c == '\r' || c == '\n') {
                line++;
                lastLineBreak = i + 1;
            }
        }
        return " (line " + line + " column " + (pos - lastLineBreak + 1) + ")";
    }

    // ---- the parser ---------------------------------------------------------------------------------------------

    private @Nullable Object parseJson() {
        Object value = parseJsonValue();
        if (!check(Token.EOS)) {
            throw report(peek(), NON_WHITESPACE);
        }
        return value;
    }

    /** A container being filled: an object's properties (and the key awaiting its value) or an array's elements. */
    private static final class Continuation {
        final @Nullable LinkedHashMap<String, @Nullable Object> properties;
        final @Nullable List<@Nullable Object> elements;

        @Nullable String key;

        Continuation(boolean object) {
            this.properties = object ? new LinkedHashMap<>() : null;
            this.elements = object ? null : new ArrayList<>();
        }
    }

    private @Nullable Object parseJsonValue() {
        List<Continuation> stack = new ArrayList<>();
        @Nullable Object value = null;
        while (true) {
            // Produce a value (a container that is not empty starts again for its first member).
            skipWhitespace();
            switch (peek()) {
                case STRING -> {
                    advance();
                    value = scanJsonString();
                }
                case NUMBER -> value = parseJsonNumber();
                case LBRACE -> {
                    advance();
                    if (!check(Token.RBRACE)) {
                        Continuation c = new Continuation(true);
                        stack.add(c);
                        expectNext(Token.STRING, PROP_NAME_OR_RBRACE);
                        c.key = scanJsonString();
                        expectNext(Token.COLON, COLON_AFTER_PROP_NAME);
                        continue;
                    }
                    value = new JsObject();
                }
                case LBRACK -> {
                    advance();
                    if (!check(Token.RBRACK)) {
                        stack.add(new Continuation(false));
                        continue;
                    }
                    value = new ArrayList<>();
                }
                case TRUE_LITERAL -> {
                    scanLiteral("true");
                    value = true;
                }
                case FALSE_LITERAL -> {
                    scanLiteral("false");
                    value = false;
                }
                case NULL_LITERAL -> {
                    scanLiteral("null");
                    value = null;
                }
                case RBRACE, RBRACK, COLON, COMMA, ILLEGAL, EOS, WHITESPACE -> throw reportCharacter(current());
            }
            // Consume it.
            while (true) {
                if (stack.isEmpty()) {
                    return value;
                }
                Continuation c = stack.getLast();
                if (c.properties != null) {
                    c.properties.put(java.util.Objects.requireNonNull(c.key), value);
                    if (check(Token.COMMA)) {
                        expectNext(Token.STRING, DOUBLE_QUOTED_PROP_NAME);
                        c.key = scanJsonString();
                        expectNext(Token.COLON, COLON_AFTER_PROP_NAME);
                        break;
                    }
                    value = JsObject.ordered(c.properties);
                    expect(Token.RBRACE, COMMA_OR_RBRACE);
                } else {
                    java.util.Objects.requireNonNull(c.elements).add(value);
                    if (check(Token.COMMA)) {
                        break;
                    }
                    value = c.elements;
                    expect(Token.RBRACK, COMMA_OR_RBRACK);
                }
                stack.removeLast();
            }
        }
    }

    /** {@code ScanLiteral}: the first character was matched by the token. */
    private void scanLiteral(String literal) {
        int n = literal.length();
        int remaining = end - cursor;
        if (remaining >= n && source.startsWith(literal, cursor)) {
            cursor += n;
            return;
        }
        cursor++;
        for (int i = 0; i < Math.min(n - 1, remaining - 1); i++) {
            if (literal.charAt(1 + i) != source.charAt(cursor)) {
                throw reportCharacter(source.charAt(cursor));
            }
            cursor++;
        }
        throw report(Token.EOS, null);
    }

    /** {@code ScanJsonString}, the opening quote consumed; the cursor ends after the closing one. */
    private String scanJsonString() {
        StringBuilder out = null;
        int start = cursor;
        while (true) {
            while (cursor < end) {
                char c = source.charAt(cursor);
                if (c == '"' || c == '\\' || c < 0x20) {
                    break;
                }
                cursor++;
            }
            if (cursor >= end) {
                throw report(Token.ILLEGAL, UNTERMINATED_STRING);
            }
            char c = source.charAt(cursor);
            if (c == '"') {
                String tail = source.substring(start, cursor);
                cursor++;
                return out == null ? tail : out.append(tail).toString();
            }
            if (c == '\\') {
                if (out == null) {
                    out = new StringBuilder();
                }
                out.append(source, start, cursor);
                int e = nextCharacter();
                if (e < 0 || e > 0xFF) {
                    throw reportCharacter(e);
                }
                switch (e) {
                    case '"', '\\', '/' -> out.append((char) e);
                    case 'b' -> out.append('\b');
                    case 'f' -> out.append('\f');
                    case 'n' -> out.append('\n');
                    case 'r' -> out.append('\r');
                    case 't' -> out.append('\t');
                    case 'u' -> {
                        int value = 0;
                        for (int i = 0; i < 4; i++) {
                            int digit = Character.digit(nextCharacter(), 16);
                            if (digit < 0 || current() > 0x7F) {
                                throw report(Token.ILLEGAL, BAD_UNICODE_ESCAPE);
                            }
                            value = value * 16 + digit;
                        }
                        out.append((char) value);
                    }
                    default -> throw report(Token.ILLEGAL, BAD_ESCAPED_CHAR);
                }
                cursor++;
                start = cursor;
                continue;
            }
            throw report(Token.ILLEGAL, BAD_CONTROL);
        }
    }

    private static boolean isDigit(int c) {
        return c >= '0' && c <= '9';
    }

    private static boolean isNumberPart(int c) {
        return isDigit(c) || c == '.' || c == 'e' || c == 'E' || c == '-' || c == '+';
    }

    private void advanceToNonDecimal() {
        while (cursor < end && isDigit(source.charAt(cursor))) {
            cursor++;
        }
    }

    /** {@code ParseJsonNumber}. */
    private Double parseJsonNumber() {
        int start = cursor;
        int sign = 1;
        int c = current();
        if (c == '-') {
            sign = -1;
            c = nextCharacter();
        }
        if (c == '0') {
            c = nextCharacter();
            if (isNumberPart(c)) {
                if (isDigit(c)) {
                    throw report(Token.NUMBER, null);
                }
            } else if (sign > 0) {
                return 0.0;
            }
        } else {
            int digits = cursor;
            advanceToNonDecimal();
            if (digits == cursor) {
                throw report(Token.ILLEGAL, NO_NUMBER_AFTER_MINUS);
            }
        }
        if (current() == '.') {
            c = nextCharacter();
            if (!isDigit(c)) {
                throw report(Token.ILLEGAL, UNTERMINATED_FRACTION);
            }
            advanceToNonDecimal();
        }
        if (current() == 'e' || current() == 'E') {
            c = nextCharacter();
            if (c == '-' || c == '+') {
                c = nextCharacter();
            }
            if (!isDigit(c)) {
                throw report(Token.ILLEGAL, EXPONENT_MISSING);
            }
            advanceToNonDecimal();
        }
        return Double.parseDouble(source.substring(start, cursor));
    }
}
