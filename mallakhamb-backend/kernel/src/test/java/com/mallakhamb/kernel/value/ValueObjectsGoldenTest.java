package com.mallakhamb.kernel.value;

import static org.assertj.core.api.Assertions.assertThat;

import com.mallakhamb.kernel.number.JsNumber;
import com.mallakhamb.kernel.testing.GoldenVectors;
import com.mallakhamb.kernel.testing.GoldenVectors.Case;
import com.mallakhamb.kernel.time.JsDate;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** The value objects against Node's own functions (golden/cop-2022-11/values). */
class ValueObjectsGoldenTest {

    /** A JS argument as the string parseInt / trim would see; null for null and undefined. */
    private static String jsString(JsonNode arg) {
        if (arg == null || arg.isNull() || GoldenVectors.isUndefined(arg)) {
            return null;
        }
        if (arg.isNumber() || (arg.isObject() && arg.has("$n"))) {
            return JsNumber.toString(GoldenVectors.number(arg));
        }
        return arg.asString();
    }

    /** A date-of-birth argument as Node's birthPart reads it: a Date, or new Date(string). */
    private static Instant dob(JsonNode arg) {
        if (arg == null || arg.isNull() || GoldenVectors.isUndefined(arg)) {
            return null;
        }
        if (arg.isObject() && arg.has("$d")) {
            return arg.get("$d").isNull() ? null : Instant.parse(arg.get("$d").asString());
        }
        String s = arg.asString();
        if (s.isEmpty()) {
            return null;
        }
        double ms;
        try {
            ms = JsDate.parse(s, ZoneOffset.UTC);
        } catch (JsDate.UnsupportedDateFormatException e) {
            assertThat(s).as("only garbage may be refused here").isEqualTo("x");
            return null; // V8 gives NaN for it: birthPart -> null
        }
        return Double.isNaN(ms) ? null : Instant.ofEpochMilli((long) ms);
    }

    private static void check(String op, java.util.function.Function<Case, String> port, int minimum) {
        List<Case> cases = GoldenVectors.read("values", op);
        List<String> failures = new ArrayList<>();
        int checked = 0;
        for (Case c : cases) {
            String actual = port.apply(c);
            if (actual == null
                    && c.out() != null
                    && !c.out().isNull()
                    && c.out().isNumber()) {
                continue; // a non-string input Node passes through (normalizeEmail(12)); Java's API takes strings
            }
            String expected = c.out() == null || c.out().isNull() || GoldenVectors.isUndefined(c.out())
                    ? null
                    : c.out().isString() ? c.out().asString() : c.out().toString();
            checked++;
            if (!java.util.Objects.equals(actual, expected)) {
                failures.add(c + " -> Java " + actual + ", Node " + expected);
            }
        }
        assertThat(failures).as(op).isEmpty();
        assertThat(checked).as(op).isGreaterThanOrEqualTo(minimum);
    }

    @Test
    void paginationMeta() {
        check(
                "paginationMeta",
                c -> {
                    PageQuery.Meta m = PageQuery.of(jsString(c.arg(1)), jsString(c.arg(2)))
                            .meta(c.arg(0).asLong());
                    return "{\"currentPage\":" + m.currentPage() + ",\"itemsPerPage\":" + m.itemsPerPage()
                            + ",\"totalItems\":"
                            + m.totalItems() + ",\"totalPages\":" + m.totalPages() + ",\"hasNextPage\":"
                            + m.hasNextPage()
                            + ",\"hasPrevPage\":" + m.hasPrevPage() + "}";
                },
                2000);
    }

    @Test
    void baseLoginId() {
        check(
                "baseLoginId",
                c -> PlayerLoginId.base(jsString(c.arg(0)), jsString(c.arg(1)), dob(c.arg(2)))
                        .orElse(null),
                2000);
    }

    @Test
    void nextFreeLoginId() {
        check(
                "nextFreeLoginId",
                c -> {
                    List<String> taken = new ArrayList<>();
                    c.arg(1).forEach(t -> taken.add(t.asString()));
                    return PlayerLoginId.nextFree(c.arg(0).asString(), taken);
                },
                300);
    }

    @Test
    void normalizeLoginIdAndPattern() {
        check(
                "normalizeLoginId",
                c -> PlayerLoginId.normalize(c.arg(0).isString() ? c.arg(0).asString() : null),
                2000);
        check(
                "loginIdPattern",
                c -> String.valueOf(PlayerLoginId.isValid(c.arg(0).asString())),
                2000);
    }

    @Test
    void normalizeEmail() {
        check(
                "normalizeEmail",
                c -> c.arg(0).isString() ? EmailAddress.normalize(c.arg(0).asString()) : null,
                1500);
    }
}
