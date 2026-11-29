package com.mallakhamb.engines.js;

import static com.mallakhamb.engines.testing.EngineVectors.check;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * {@link JsSort} against V8's own sort ({@code golden/cop-2022-11/jssort}): arrays up to 400 elements, comparators that
 * are not transitive or answer NaN. Each vector is the original index of every element after the sort.
 */
class JsSortGoldenTest {

    private record Tagged(double v, int i) {}

    private static List<Tagged> tagged(Object arg) {
        List<Tagged> out = new ArrayList<>();
        List<?> values = (List<?>) arg;
        for (int k = 0; k < values.size(); k++) {
            out.add(new Tagged(Js.num(values.get(k)), k));
        }
        return out;
    }

    private static List<Object> indices(List<Tagged> sorted) {
        List<Object> out = new ArrayList<>();
        sorted.forEach(t -> out.add((double) t.i()));
        return out;
    }

    @Test
    void sortWithin() {
        check("jssort", "sortWithin", c -> {
            double eps = Js.num(c.arg(1));
            List<Tagged> list = tagged(java.util.Objects.requireNonNull(c.arg(0)));
            JsSort.sort(list, (x, y) -> Math.abs(x.v() - y.v()) <= eps ? 0 : x.v() - y.v());
            return indices(list);
        });
    }

    @Test
    void sortRoundedDesc() {
        check("jssort", "sortRoundedDesc", c -> {
            List<Tagged> list = tagged(java.util.Objects.requireNonNull(c.arg(0)));
            JsSort.sort(
                    list,
                    (x, y) -> com.mallakhamb.kernel.number.JsNumber.round(y.v() * 10)
                            - com.mallakhamb.kernel.number.JsNumber.round(x.v() * 10));
            return indices(list);
        });
    }

    @Test
    void sortWithNaN() {
        check("jssort", "sortWithNaN", c -> {
            List<Tagged> list = tagged(java.util.Objects.requireNonNull(c.arg(0)));
            JsSort.sort(list, (x, y) -> x.v() == y.v() ? Double.NaN : x.v() - y.v());
            return indices(list);
        });
    }
}
