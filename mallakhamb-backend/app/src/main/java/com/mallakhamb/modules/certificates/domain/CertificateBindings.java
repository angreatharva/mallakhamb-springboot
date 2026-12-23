package com.mallakhamb.modules.certificates.domain;

import com.mallakhamb.kernel.vocabulary.CertificateTemplateCase;
import com.mallakhamb.kernel.vocabulary.CertificateTemplateType;
import com.mallakhamb.platform.json.JsValues;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * certificate-bindings.js: THE catalogue of what a certificate field can print. A template field names a {@code bind};
 * this says what that bind means, what kind of field may use it and how to read its value from an issue snapshot (and
 * the meet). Choice binds carry the values an option may map to and the words the detector recognises for each.
 */
public final class CertificateBindings {

    private CertificateBindings() {}

    public static final String POLE = "Pole Mallakhamb";
    public static final String ROPE = "Rope Mallakhamb";
    public static final String HANGING = "Hanging Mallakhamb";

    /** What a field is read from: the issue's snapshot, the meet and the issue row (any may be empty), and now. */
    public record Context(
            Map<String, Object> snapshot, Map<String, Object> meet, Map<String, Object> issue, Instant now) {}

    /** One value a choice option may stand for, with the words the detector reads as that value. */
    public record Value(String value, String label, List<String> words) {}

    /** {@code kind} text reads a string, choice the list of values that apply to this player. */
    public record Binding(
            String bind,
            CertificateTemplateType kind,
            String label,
            boolean multi,
            List<Value> values,
            Function<Context, @Nullable Object> read) {}

    private static final Map<String, Binding> BINDINGS = new LinkedHashMap<>();

    private static void text(String bind, String label, Function<Context, @Nullable Object> read) {
        BINDINGS.put(bind, new Binding(bind, CertificateTemplateType.TEXT, label, false, List.of(), read));
    }

    private static @Nullable Object of(Map<String, Object> m, String key) {
        return m.get(key);
    }

    static {
        text("player.fullName", "Player name", c -> of(c.snapshot(), "fullName"));
        text("player.firstName", "First name", c -> of(c.snapshot(), "firstName"));
        text("player.lastName", "Last name", c -> of(c.snapshot(), "lastName"));
        text("team.name", "Team / institution", c -> of(c.snapshot(), "teamName"));
        text("coach.fullName", "Coach name", c -> of(c.snapshot(), "coachName"));
        text(
                "entry.ageGroup",
                "Age group",
                c -> JsValues.or(of(c.snapshot(), "ageGroupLabel"), of(c.snapshot(), "ageGroup")));
        text("competition.name", "Competition name", c -> orEmpty(of(c.meet(), "name")));
        text("competition.place", "Competition place", c -> orEmpty(of(c.meet(), "place")));
        text(
                "competition.dates",
                "Competition dates",
                c -> dateRange(of(c.meet(), "startDate"), of(c.meet(), "endDate")));
        text("certificate.number", "Certificate number", c -> orEmpty(of(c.issue(), "number")));
        text("issue.date", "Issue date", c -> {
            Object at = of(c.issue(), "issuedAt");
            return dateRange(JsValues.truthy(at) ? at : Date.from(c.now()), null);
        });
        BINDINGS.put(
                "entry.gender",
                new Binding(
                        "entry.gender",
                        CertificateTemplateType.CHOICE,
                        "Gender",
                        false,
                        List.of(
                                new Value(
                                        "Male",
                                        "Male",
                                        List.of("men's", "mens", "men", "boys", "boys'", "boy", "male", "purush")),
                                new Value(
                                        "Female",
                                        "Female",
                                        List.of(
                                                "women's", "womens", "women", "girls", "girls'", "girl", "female",
                                                "mahila"))),
                        c -> JsValues.truthy(of(c.snapshot(), "gender"))
                                ? List.of(of(c.snapshot(), "gender"))
                                : List.of()));
        BINDINGS.put(
                "entry.apparatus",
                new Binding(
                        "entry.apparatus",
                        CertificateTemplateType.CHOICE,
                        "Apparatus",
                        true,
                        List.of(
                                new Value(POLE, "Pole", List.of("pole")),
                                new Value(ROPE, "Rope", List.of("rope")),
                                new Value(HANGING, "Hanging", List.of("hanging"))),
                        c -> of(c.snapshot(), "apparatus") instanceof List<?> l ? l : List.of()));
    }

    private static Object orEmpty(@Nullable Object v) {
        return v != null && JsValues.truthy(v) ? v : "";
    }

    /** {@code BINDINGS[bind]}, or null. */
    public static @Nullable Binding bindingOf(@Nullable Object bind) {
        return bind instanceof String s ? BINDINGS.get(s) : null;
    }

    /** {@code catalogue()}: the editor's view (no functions). */
    public static List<Map<String, Object>> catalogue() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Binding b : BINDINGS.values()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("bind", b.bind());
            row.put("kind", b.kind().wire());
            row.put("label", b.label());
            row.put("multi", b.multi());
            if (b.kind() == CertificateTemplateType.CHOICE) {
                List<Map<String, Object>> values = new ArrayList<>();
                for (Value v : b.values()) {
                    Map<String, Object> o = new LinkedHashMap<>();
                    o.put("value", v.value());
                    o.put("label", v.label());
                    values.add(o);
                }
                row.put("values", values);
            }
            out.add(row);
        }
        return out;
    }

    // ---- dates ------------------------------------------------------------------------------------------------------

    private static final String[] MONTHS = {
        "January",
        "February",
        "March",
        "April",
        "May",
        "June",
        "July",
        "August",
        "September",
        "October",
        "November",
        "December"
    };

    /** {@code ordinal(n)}: {@code s[(v - 20) % 10] || s[v] || s[0]} over ['th','st','nd','rd'], as JS indexes it. */
    static String ordinal(int n) {
        String[] s = {"th", "st", "nd", "rd"};
        int v = n % 100;
        int i = (v - 20) % 10;
        if (i >= 0 && i < 4) {
            return n + s[i];
        }
        return n + (v >= 1 && v < 4 ? s[v] : s[0]);
    }

    private static @Nullable ZonedDateTime utc(@Nullable Object value) {
        Instant at = null;
        if (value instanceof Date d) {
            at = d.toInstant();
        } else if (value instanceof Instant i) {
            at = i;
        } else if (value instanceof Number n) {
            at = Instant.ofEpochMilli(n.longValue());
        } else if (value instanceof String s) {
            try {
                at = Instant.parse(s);
            } catch (java.time.format.DateTimeParseException e) {
                try {
                    at = java.time.LocalDate.parse(s).atStartOfDay().toInstant(ZoneOffset.UTC);
                } catch (java.time.format.DateTimeParseException e2) {
                    return null;
                }
            }
        }
        return at == null ? null : at.atZone(ZoneOffset.UTC);
    }

    /** Display date range: "12th & 13th December 2026", "30th November – 2nd December 2026"; '' when there is no start. */
    public static String dateRange(@Nullable Object start, @Nullable Object end) {
        if (!JsValues.truthy(start)) {
            return "";
        }
        ZonedDateTime a = utc(start);
        ZonedDateTime b = JsValues.truthy(end) ? utc(end) : a;
        if (a == null || b == null) {
            return ""; // shortcut: Node prints "NaNth Undefined NaN" for a date it cannot read; no stored date is one
        }
        int da = a.getDayOfMonth();
        int db = b.getDayOfMonth();
        int ma = a.getMonthValue() - 1;
        int mb = b.getMonthValue() - 1;
        int ya = a.getYear();
        int yb = b.getYear();
        if (ya == yb && ma == mb) {
            if (da == db) {
                return ordinal(da) + " " + MONTHS[ma] + " " + ya;
            }
            if (db == da + 1) {
                return ordinal(da) + " & " + ordinal(db) + " " + MONTHS[ma] + " " + ya;
            }
            return ordinal(da) + " – " + ordinal(db) + " " + MONTHS[ma] + " " + ya;
        }
        if (ya == yb) {
            return ordinal(da) + " " + MONTHS[ma] + " – " + ordinal(db) + " " + MONTHS[mb] + " " + ya;
        }
        return ordinal(da) + " " + MONTHS[ma] + " " + ya + " – " + ordinal(db) + " " + MONTHS[mb] + " " + yb;
    }

    // ---- values -----------------------------------------------------------------------------------------------------

    private static final String WS = "[\\s\\u00a0\\u1680\\u2000-\\u200a\\u2028\\u2029\\u202f\\u205f\\u3000\\ufeff]";
    private static final Pattern WHITESPACE = Pattern.compile(WS + "+");
    private static final Pattern WORD_START = Pattern.compile("(^|" + WS + "|['\\-.])([a-z])");

    /** {@code titleCase}: 'ARYA  patil' becomes 'Arya Patil' (keeps "D'Souza", "Patil-Kale"). */
    public static String titleCase(@Nullable Object text) {
        String lower = (JsValues.truthy(text) ? JsValues.string(text) : "").toLowerCase(java.util.Locale.ROOT);
        Matcher m = WORD_START.matcher(lower);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            m.appendReplacement(
                    out, Matcher.quoteReplacement(m.group(1) + m.group(2).toUpperCase(java.util.Locale.ROOT)));
        }
        m.appendTail(out);
        return out.toString();
    }

    /** {@code applyCase(text, mode)}: whitespace collapsed and trimmed, then upper, title or as it is. */
    public static String applyCase(@Nullable Object text, @Nullable String mode) {
        String t = com.mallakhamb.platform.json.JsStrings.trim(WHITESPACE
                .matcher(JsValues.truthy(text) ? JsValues.string(text) : "")
                .replaceAll(" "));
        if (CertificateTemplateCase.UPPER.wire().equals(mode)) {
            return t.toUpperCase(java.util.Locale.ROOT);
        }
        if (CertificateTemplateCase.TITLE.wire().equals(mode)) {
            return titleCase(t);
        }
        return t;
    }
}
