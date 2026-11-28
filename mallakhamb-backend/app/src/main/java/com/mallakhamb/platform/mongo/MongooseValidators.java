package com.mallakhamb.platform.mongo;

import com.mallakhamb.platform.json.JsStrings;
import com.mallakhamb.platform.json.JsValues;
import java.util.Date;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * Hand ports of the schemas' function validators (the {@code validate} functions and conditional {@code required}),
 * keyed by the function's source as gen-models exports it (whitespace collapsed). A schema function with no port here
 * refuses the write ({@link MongooseCompat.WriteError}), so a validator changed in Node cannot be skipped silently.
 */
final class MongooseValidators {

    private MongooseValidators() {}

    /** A ported validator: the value and the document it is in ({@code this}). */
    @FunctionalInterface
    interface Fn {
        boolean test(@Nullable Object value, Map<String, Object> doc);
    }

    private static final String WORD_EMAIL = "/^\\w+([.-]?\\w+)*@\\w+([.-]?\\w+)*(\\.\\w{2,3})+$/.test(v)";

    /** source -> port. */
    static final Map<String, Fn> PORTS = Map.of(
            // Coach, JudgeAccount email
            "function(v) { return " + WORD_EMAIL + "; }",
            (v, doc) -> wordEmail(JsValues.string(v)),
            // Player email
            "function(v) { return v == null || " + WORD_EMAIL + "; }",
            (v, doc) -> v == null || wordEmail(JsValues.string(v)),
            // Admin email
            "function(v) { return /^\\S+@\\S+\\.\\S+$/.test(v); }",
            (v, doc) -> looseEmail(JsValues.string(v)),
            // Competition endDate
            "function(value) { return !this.startDate || value >= this.startDate; }",
            (v, doc) -> !JsValues.truthy(doc.get("startDate"))
                    || (v instanceof Date d && doc.get("startDate") instanceof Date s && d.getTime() >= s.getTime()),
            // Player email required
            "function() { return this.emailType !== 'none'; }",
            (v, doc) -> !"none".equals(doc.get("emailType")),
            // AccountRequest newEmail required
            "function() { return this.kind === 'email-change'; }",
            (v, doc) -> "email-change".equals(doc.get("kind")));

    /**
     * {@code /^\w+([.-]?\w+)*@\w+([.-]?\w+)*(\.\w{2,3})+$/} without its exponential backtracking (F41): the local part
     * is word runs joined by single '.' or '-'; so is the domain, whose last separator is '.' followed by 2-3 word
     * characters. The same strings match; held to Node's own validator in contract/identity.json.
     */
    static boolean wordEmail(String s) {
        int at = s.indexOf('@');
        if (at < 0 || s.indexOf('@', at + 1) >= 0) {
            return false;
        }
        String local = s.substring(0, at);
        String domain = s.substring(at + 1);
        if (!wordRuns(local) || !wordRuns(domain)) {
            return false;
        }
        int dot = domain.lastIndexOf('.');
        int dash = domain.lastIndexOf('-');
        if (dot < 0 || dash > dot) {
            return false;
        }
        int last = domain.length() - dot - 1;
        return last >= 2 && last <= 3;
    }

    /** {@code ^\w+([.-]\w+)*$}: word characters, single '.' or '-' only between them. */
    private static boolean wordRuns(String s) {
        if (s.isEmpty()) {
            return false;
        }
        boolean prevWord = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (word(c)) {
                prevWord = true;
            } else if ((c == '.' || c == '-') && prevWord) {
                prevWord = false;
            } else {
                return false;
            }
        }
        return prevWord;
    }

    private static boolean word(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_';
    }

    /** {@code /^\S+@\S+\.\S+$/} with JS whitespace. */
    static boolean looseEmail(String s) {
        for (int i = 0; i < s.length(); i++) {
            if (JsStrings.isSpace(s.charAt(i))) {
                return false;
            }
        }
        int at = s.indexOf('@', 1);
        int dot = s.lastIndexOf('.', s.length() - 2);
        return at >= 1 && dot >= at + 2;
    }
}
