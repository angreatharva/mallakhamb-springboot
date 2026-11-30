package com.mallakhamb.platform.web.validation;

import com.mallakhamb.platform.json.JsStrings;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** sanitization.util.js's string sanitizers, shared by every module that writes names and free text. */
public final class Sanitize {

    private static final Pattern TAGS = Pattern.compile("<[^>]*>");

    private Sanitize() {}

    /** {@code stripHtml}: {@code str.replace(/<[^>]*>/g, '')}. */
    public static String stripHtml(String s) {
        return TAGS.matcher(s).replaceAll("");
    }

    /** {@code sanitizeName}: trimmed, tags stripped, runs of whitespace made one space; a non-string as it is. */
    public static @Nullable Object name(@Nullable Object name) {
        if (!(name instanceof String s)) {
            return name;
        }
        return collapseSpaces(stripHtml(JsStrings.trim(s)));
    }

    /** {@code sanitizeText}: trimmed, tags stripped; a non-string as it is. */
    public static @Nullable Object text(@Nullable Object text) {
        return text instanceof String s ? stripHtml(JsStrings.trim(s)) : text;
    }

    /** {@code .replace(/\s+/g, ' ')} with JS's whitespace. */
    private static String collapseSpaces(String s) {
        StringBuilder out = new StringBuilder();
        boolean inSpace = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (JsStrings.isSpace(c)) {
                if (!inSpace) {
                    out.append(' ');
                }
                inSpace = true;
            } else {
                out.append(c);
                inSpace = false;
            }
        }
        return out.toString();
    }
}
