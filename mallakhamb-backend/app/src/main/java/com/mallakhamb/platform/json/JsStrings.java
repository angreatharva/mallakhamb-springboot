package com.mallakhamb.platform.json;

/** JavaScript string semantics Java does not share. */
public final class JsStrings {

    private JsStrings() {}

    /** {@code String.prototype.trim}: ECMAScript white space and line terminators. */
    public static String trim(String s) {
        int a = 0;
        int b = s.length();
        while (a < b && isSpace(s.charAt(a))) {
            a++;
        }
        while (b > a && isSpace(s.charAt(b - 1))) {
            b--;
        }
        return s.substring(a, b);
    }

    /** ECMAScript WhiteSpace and LineTerminator. */
    public static boolean isSpace(char c) {
        return switch (c) {
            case '\t', '\n', 0x0B, '\f', '\r', ' ', 0xA0, 0x1680, 0x2028, 0x2029, 0x202F, 0x205F, 0x3000, 0xFEFF ->
                true;
            default -> c >= 0x2000 && c <= 0x200A;
        };
    }
}
