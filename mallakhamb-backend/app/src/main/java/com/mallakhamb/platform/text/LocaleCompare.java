package com.mallakhamb.platform.text;

import com.ibm.icu.text.Collator;
import com.ibm.icu.util.ULocale;
import com.mallakhamb.engines.js.JsSort;

/**
 * JS {@code a.localeCompare(b)} with no locale or options, as Node computes it: ICU collation at the default strength,
 * root rules (the server's locale is English, whose rules are the root's). ICU4J is pinned to the ICU version of the
 * Node reference (77.1; the golden vectors were written with it). Use it wherever Node orders names by
 * {@code localeCompare} (finding F17: running order, team apparatus order, the all-round fallback, admin lists), and
 * pass {@link #comparator()} to the engines.
 */
public final class LocaleCompare {

    private static final Collator COLLATOR = Collator.getInstance(ULocale.ROOT).freeze();

    private LocaleCompare() {}

    /** {@code a.localeCompare(b)}: negative, 0 or positive. */
    public static int compare(String a, String b) {
        return COLLATOR.compare(a, b);
    }

    /** {@link #compare} as the engines take it. */
    public static JsSort.Comparator<String> comparator() {
        return (a, b) -> COLLATOR.compare(a, b);
    }
}
