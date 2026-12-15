package com.mallakhamb.engines.runningorder;

import static com.mallakhamb.engines.testing.EngineVectors.check;

import com.ibm.icu.text.Collator;
import com.ibm.icu.util.ULocale;
import com.mallakhamb.engines.js.Js;
import com.mallakhamb.engines.js.JsSort;
import org.junit.jupiter.api.Test;

/**
 * The running order's pure parts against every committed vector of {@code golden/cop-2022-11/runningOrder}. Names
 * compare with ICU 77.1's root collation, as {@code :app}'s {@code platform.text} supplies it (the Node that wrote the
 * vectors runs ICU 77.1).
 */
class RunningOrderGoldenTest {

    private static final Collator ICU = Collator.getInstance(ULocale.ROOT);
    private static final JsSort.Comparator<String> LOCALE_COMPARE = (a, b) -> ICU.compare(a, b);

    @Test
    void toCompetitionTypeSlug() {
        check("runningOrder", "toCompetitionTypeSlug", c -> RunningOrder.toCompetitionTypeSlug(c.arg(0)));
    }

    @Test
    void toCompetitionTypeDisplay() {
        check("runningOrder", "toCompetitionTypeDisplay", c -> RunningOrder.toCompetitionTypeDisplay(c.arg(0)));
    }

    @Test
    void buildIdentity() {
        check("runningOrder", "buildIdentity", c -> RunningOrder.buildIdentity(c.arg(0), c.arg(1)));
    }

    @Test
    void sortByStoredPosition() {
        check(
                "runningOrder",
                "sortByStoredPosition",
                c -> RunningOrder.sortByStoredPosition(c.arg(0), row -> Js.get(row, "name"), LOCALE_COMPARE));
    }
}
