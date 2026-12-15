package com.mallakhamb.kernel.text;

/** JavaScript string semantics the Node code relies on, where Java's differ. */
public final class JsString {

    private JsString() {}

    /**
     * {@code String.prototype.trim}: removes ECMAScript WhiteSpace and LineTerminator characters, which is wider
     * than {@link String#strip()} (it also removes U+FEFF).
     */
    public static String trim(String s) {
        int start = 0;
        int end = s.length();
        while (start < end && isWhitespace(s.charAt(start))) {
            start++;
        }
        while (end > start && isWhitespace(s.charAt(end - 1))) {
            end--;
        }
        return s.substring(start, end);
    }

    /** ECMAScript WhiteSpace or LineTerminator (what JS {@code \s} matches). */
    public static boolean isWhitespace(char c) {
        return c == '\t'
                || c == '\n'
                || c == 0x0B
                || c == '\f'
                || c == '\r'
                || c == ' '
                || c == 0xA0
                || c == 0xFEFF
                || c == 0x2028
                || c == 0x2029
                || Character.getType(c) == Character.SPACE_SEPARATOR;
    }
}
