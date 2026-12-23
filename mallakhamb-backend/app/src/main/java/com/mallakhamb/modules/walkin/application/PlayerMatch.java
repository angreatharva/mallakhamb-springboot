package com.mallakhamb.modules.walkin.application;

import com.mallakhamb.platform.json.JsValues;
import java.util.Date;
import java.util.Locale;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * utils/walk-in/player-match.util.js: is a form row the same child as a player on record? {@code exact} for the same
 * name and date of birth; {@code close} for the same date and a name off by a misread or two (or first and last
 * swapped), or the same name and a date off by one digit (or day and month swapped); else none.
 */
final class PlayerMatch {

    static final int MAX_NAME_DISTANCE = 2;

    private PlayerMatch() {}

    /** {@code normName(value)}: A–Z only, upper case, the stored apostrophe entity read as an apostrophe. */
    static String normName(@Nullable Object value) {
        String s = JsValues.truthy(value) ? JsValues.string(value) : "";
        return s.replaceAll("(?i)&#x27;|&#39;", "'").toUpperCase(Locale.ROOT).replaceAll("[^A-Z]", "");
    }

    /** {@code lastWord(value)}: the last whitespace-separated word. */
    private static String lastWord(@Nullable Object value) {
        String s = (JsValues.truthy(value) ? JsValues.string(value) : "")
                .replaceAll("(?i)&#x27;|&#39;", "'")
                .strip();
        String[] words = s.split("\\s+", -1);
        return words[words.length - 1];
    }

    static int levenshtein(String a, String b) {
        if (a.equals(b)) {
            return 0;
        }
        if (a.isEmpty()) {
            return b.length();
        }
        if (b.isEmpty()) {
            return a.length();
        }
        int[] prev = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) {
            prev[j] = j;
        }
        for (int i = 1; i <= a.length(); i++) {
            int[] cur = new int[b.length() + 1];
            cur[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                int sub = prev[j - 1] + (a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1);
                cur[j] = Math.min(Math.min(prev[j] + 1, cur[j - 1] + 1), sub);
            }
            prev = cur;
        }
        return prev[b.length()];
    }

    /** {@code isoDay(value)}: a stored date as YYYY-MM-DD (UTC), or ''. */
    static String isoDay(@Nullable Object value) {
        return value instanceof Date d ? d.toInstant().toString().substring(0, 10) : "";
    }

    /** {@code nearDate(a, b)}: day and month swapped, or one digit apart. */
    static boolean nearDate(String a, String b) {
        if (a.isEmpty() || b.isEmpty() || a.equals(b)) {
            return false;
        }
        String[] x3 = a.split("-", -1);
        String[] y3 = b.split("-", -1);
        // const [ay, am, ad] = a.split('-'): a missing part is undefined, and undefined === undefined
        if (java.util.Objects.equals(part(x3, 0), part(y3, 0))
                && java.util.Objects.equals(part(x3, 1), part(y3, 2))
                && java.util.Objects.equals(part(x3, 2), part(y3, 1))) {
            return true;
        }
        String x = a.replace("-", "");
        String y = b.replace("-", "");
        int diff = 0;
        for (int i = 0; i < x.length(); i++) {
            if (i >= y.length() || x.charAt(i) != y.charAt(i)) {
                diff++;
            }
        }
        return diff == 1;
    }

    private static @Nullable String part(String[] parts, int i) {
        return i < parts.length ? parts[i] : null;
    }

    /** {@code matchKind(row, player)}: 'exact', 'close' or null. */
    static @Nullable String matchKind(Map<?, ?> row, Map<?, ?> player) {
        String rf = normName(row.get("firstName"));
        String rl = normName(row.get("lastName"));
        String pf = normName(player.get("firstName"));
        String pl = normName(player.get("lastName"));
        if (rf.isEmpty() || rl.isEmpty() || pf.isEmpty() || pl.isEmpty()) {
            return null;
        }
        String rd = JsValues.truthy(row.get("dateOfBirth")) ? JsValues.string(row.get("dateOfBirth")) : "";
        String pd = isoDay(player.get("dateOfBirth"));
        boolean sameName = rf.equals(pf) && rl.equals(pl);
        boolean sameDate = !rd.isEmpty() && rd.equals(pd);
        if (sameName && sameDate) {
            return "exact";
        }
        if (sameDate) {
            boolean swapped = rf.equals(pl) && rl.equals(pf);
            if (swapped || levenshtein(rf + rl, pf + pl) <= MAX_NAME_DISTANCE) {
                return "close";
            }
            // "ATHARVA RAJESH ANGRE" on a sheet vs "Atharva Angre" on file: a middle name
            if (rf.equals(pf)
                    && normName(lastWord(row.get("lastName"))).equals(normName(lastWord(player.get("lastName"))))) {
                return "close";
            }
        }
        if (sameName && nearDate(rd, pd)) {
            return "close";
        }
        return null;
    }
}
