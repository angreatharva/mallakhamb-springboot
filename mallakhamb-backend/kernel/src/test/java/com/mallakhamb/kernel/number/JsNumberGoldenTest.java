package com.mallakhamb.kernel.number;

import static com.mallakhamb.kernel.testing.GoldenVectors.number;
import static org.assertj.core.api.Assertions.assertThat;

import com.mallakhamb.kernel.testing.GoldenVectors;
import com.mallakhamb.kernel.testing.GoldenVectors.Case;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

/** JsNumber against Node on every committed jsnumber vector; numbers compare bit for bit (-0 and NaN included). */
class JsNumberGoldenTest {

    @Test
    void toStringMatchesNode() {
        assertAll(
                "toString",
                c -> JsNumber.toString(number(c.arg(0))),
                c -> c.out().asString());
    }

    @Test
    void toFixedMatchesNode() {
        assertAll(
                "toFixed",
                c -> JsNumber.toFixed(number(c.arg(0)), c.arg(1).asInt()),
                c -> c.out().asString());
    }

    @Test
    void roundMatchesNode() {
        assertAllNumbers("round", c -> JsNumber.round(number(c.arg(0))));
    }

    @Test
    void parseInt10MatchesNode() {
        assertAllNumbers("parseInt10", c -> JsNumber.parseInt10(c.arg(0).asString()));
    }

    @Test
    void jsonNumberMatchesNode() {
        assertAll(
                "jsonNumber",
                c -> JsNumber.toJson(number(c.arg(0))),
                c -> c.out().asString());
    }

    @Test
    void dateToJsonMatchesNode() {
        assertAll(
                "dateToJson",
                c -> com.mallakhamb.kernel.time.JsDate.toJson(c.arg(0).asLong()),
                c -> c.out().asString());
    }

    @Test
    void dateParseMatchesNodeForIsoShapedStrings() {
        List<Case> cases = GoldenVectors.read("jsnumber", "dateParse");
        List<String> failures = new ArrayList<>();
        List<String> unsupported = new ArrayList<>();
        for (Case c : cases) {
            String s = c.arg(0).asString();
            double expected = number(c.out());
            try {
                double actual = com.mallakhamb.kernel.time.JsDate.parse(s, java.time.ZoneOffset.UTC);
                if (Double.compare(actual, expected) != 0) {
                    failures.add(c + " -> Java " + actual + ", Node " + c.out());
                }
            } catch (com.mallakhamb.kernel.time.JsDate.UnsupportedDateFormatException e) {
                unsupported.add(s);
            }
        }
        assertThat(failures).isEmpty();
        // Refused on purpose: V8's legacy, non-ISO formats (decision K28).
        assertThat(unsupported).isSubsetOf("2014/05/01", "01/05/2014", "31/12/2014", "-000000-01-01", "x");
    }

    @Test
    void parseIntWithoutRadixMatchesNode() {
        assertAllNumbers("parseIntAuto", c -> JsNumber.parseInt(c.arg(0).asString()));
    }

    @Test
    void numberOfMatchesNode() {
        assertAllNumbers("numberOf", c -> JsNumber.numberOf(c.arg(0).asString()));
    }

    private static void assertAll(String op, Function<Case, String> java, Function<Case, String> node) {
        List<Case> cases = GoldenVectors.read("jsnumber", op);
        List<String> failures = new ArrayList<>();
        for (Case c : cases) {
            String actual = java.apply(c);
            String expected = node.apply(c);
            if (!expected.equals(actual)) {
                failures.add(c + " -> Java " + actual + ", Node " + expected);
            }
        }
        assertThat(cases).hasSizeGreaterThan(1000);
        assertThat(failures).as(op).isEmpty();
    }

    private static void assertAllNumbers(String op, Function<Case, Double> java) {
        List<Case> cases = GoldenVectors.read("jsnumber", op);
        List<String> failures = new ArrayList<>();
        for (Case c : cases) {
            double actual = java.apply(c);
            double expected = number(c.out());
            if (Double.compare(actual, expected) != 0) {
                failures.add(c + " -> Java " + actual + ", Node " + c.out());
            }
        }
        assertThat(cases).hasSizeGreaterThan(1000);
        assertThat(failures).as(op).isEmpty();
    }
}
