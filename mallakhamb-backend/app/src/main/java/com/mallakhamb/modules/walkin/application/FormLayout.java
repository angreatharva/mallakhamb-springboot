package com.mallakhamb.modules.walkin.application;

import com.mallakhamb.engines.rulebook.Rulebook;
import com.mallakhamb.kernel.vocabulary.Gender;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * utils/walk-in/form-layout.util.js: the one description of where everything sits on the walk-in form, in millimetres
 * on an A4 portrait page, origin top-left. The printed PDF ({@link FormPdf}) draws from it and the OCR sidecar is sent
 * it with every photo, so it is built as the same JSON Node builds (contract/form-layout.json).
 */
public final class FormLayout {

    public static final String FORM_VERSION = "MKWI2";
    static final double SECTION_TITLE_H = 7;
    private static final double SECTION_TOP = 48;
    private static final double SECTION_GAP = 4;
    private static final double COLUMN_HEAD_H = 5;
    private static final double ROW_H = 10;
    private static final double FIELD_INSET_Y = 1.5;
    private static final int SECTIONS_PER_PAGE = 3;
    private static final int ROWS_PER_SECTION = 6;
    private static final double DIGIT_W = 4.5;
    private static final double TICK_X0 = 173;
    private static final double TICK_STEP = 8;
    private static final double TICK_SIZE = 6;

    /** {@code COLUMNS}: x and width. */
    static final Map<String, double[]> COLUMNS = ordered(
            "rowNo", new double[] {12, 6},
            "firstName", new double[] {19, 54},
            "lastName", new double[] {75, 54},
            "dobDay", new double[] {131, 9},
            "dobMonth", new double[] {142, 9},
            "dobYear", new double[] {153, 18});

    private static final Map<String, Integer> DIGIT_CELLS = ordered("dobDay", 2, "dobMonth", 2, "dobYear", 4);

    /** {@code APPARATUS_SHORT}: the tick boxes' heads, in print order. */
    static final Map<String, String> APPARATUS_SHORT = ordered(
            "Pole Mallakhamb", "POLE",
            "Rope Mallakhamb", "ROPE",
            "Hanging Mallakhamb", "HANG");

    private static final Map<String, String> GENDER_WORD = ordered("Male", "BOYS", "Female", "GIRLS");

    private FormLayout() {}

    @SuppressWarnings("unchecked")
    private static <V> Map<String, V> ordered(Object... kv) {
        Map<String, V> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], (V) kv[i + 1]);
        }
        return m;
    }

    private static Map<String, Object> rect(double x, double y, double w, double h) {
        return ordered("x", x, "y", y, "w", w, "h", h);
    }

    /** {@code ageGroupLabel}: Under12 → UNDER 12. */
    static String ageGroupLabel(String group) {
        return group.replaceAll("^Under(\\d+)$", "UNDER $1").replaceAll("^Above(\\d+)$", "ABOVE $1");
    }

    /** {@code rowLayout(rowNo, y, apparatus)}. */
    private static Map<String, Object> row(int rowNo, double y, List<String> apparatus) {
        double fy = y + FIELD_INSET_Y;
        double fh = ROW_H - 2 * FIELD_INSET_Y;
        Map<String, Object> fields = new LinkedHashMap<>();
        for (String col : List.of("firstName", "lastName", "dobDay", "dobMonth", "dobYear")) {
            double[] c = Objects.requireNonNull(COLUMNS.get(col));
            fields.put(col, rect(c[0], fy, c[1], fh));
        }
        Map<String, Object> cells = new LinkedHashMap<>();
        DIGIT_CELLS.forEach((col, count) -> {
            double x = Objects.requireNonNull(COLUMNS.get(col))[0];
            List<Object> list = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                list.add(rect(x + i * DIGIT_W, fy, DIGIT_W, fh));
            }
            cells.put(col, list);
        });
        List<Object> ticks = new ArrayList<>();
        for (int i = 0; i < apparatus.size(); i++) {
            Map<String, Object> t = new LinkedHashMap<>();
            t.put("apparatus", apparatus.get(i));
            t.putAll(rect(TICK_X0 + i * TICK_STEP, y + (ROW_H - TICK_SIZE) / 2, TICK_SIZE, TICK_SIZE));
            ticks.add(t);
        }
        double x0 = Objects.requireNonNull(COLUMNS.get("rowNo"))[0];
        return ordered(
                "rowNo", rowNo,
                "strip", rect(x0, y, TICK_X0 + apparatus.size() * TICK_STEP - x0, ROW_H),
                "fields", fields,
                "cells", cells,
                "ticks", ticks);
    }

    /** {@code formSections()}: boys before girls, youngest first, each with the apparatus that gender may perform. */
    private static List<Map<String, Object>> sections(Rulebook r) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Gender gender : List.of(Gender.MALE, Gender.FEMALE)) {
            List<String> apparatus = new ArrayList<>();
            for (String name : APPARATUS_SHORT.keySet()) {
                boolean contested =
                        r.apparatus().all().stream().anyMatch(a -> a.wire().equals(name));
                boolean blocked = r.apparatus().blockedForGenders().entrySet().stream()
                        .anyMatch(e ->
                                e.getKey().wire().equals(name) && e.getValue().contains(gender));
                if (contested && !blocked) {
                    apparatus.add(name);
                }
            }
            for (var group : Objects.requireNonNull(r.ageGroups().byGender().get(gender))) {
                out.add(ordered(
                        "key",
                        gender.wire() + ":" + group.wire(),
                        "gender",
                        gender.wire(),
                        "ageGroup",
                        group.wire(),
                        "title",
                        GENDER_WORD.get(gender.wire()) + " - " + ageGroupLabel(group.wire()),
                        "apparatus",
                        apparatus));
            }
        }
        return out;
    }

    /** {@code buildFormLayout()}: {@code { version, rowsPerSection, pages }}, the same for every competition. */
    public static Map<String, Object> build(Rulebook r) {
        double height = SECTION_TITLE_H + COLUMN_HEAD_H + ROWS_PER_SECTION * ROW_H;
        List<Map<String, Object>> sections = sections(r);
        int pageCount = (sections.size() + SECTIONS_PER_PAGE - 1) / SECTIONS_PER_PAGE;
        List<Object> pages = new ArrayList<>();
        for (int p = 0; p < pageCount; p++) {
            double y = SECTION_TOP;
            List<Object> laidOut = new ArrayList<>();
            for (Map<String, Object> section :
                    sections.subList(p * SECTIONS_PER_PAGE, Math.min((p + 1) * SECTIONS_PER_PAGE, sections.size()))) {
                double top = y;
                double headY = top + SECTION_TITLE_H;
                double rowsTop = headY + COLUMN_HEAD_H;
                @SuppressWarnings("unchecked")
                List<String> apparatus = (List<String>) Objects.requireNonNull(section.get("apparatus"));
                List<Object> rows = new ArrayList<>();
                for (int i = 0; i < ROWS_PER_SECTION; i++) {
                    rows.add(row(i + 1, rowsTop + i * ROW_H, apparatus));
                }
                y += height + SECTION_GAP;
                Map<String, Object> s = new LinkedHashMap<>(section);
                s.put("top", top);
                s.put("headY", headY);
                s.put("rows", rows);
                laidOut.add(s);
            }
            pages.add(ordered(
                    "version",
                    FORM_VERSION,
                    "page",
                    p + 1,
                    "pages",
                    pageCount,
                    "qrText",
                    FORM_VERSION + "|" + (p + 1) + "|" + pageCount,
                    "size",
                    ordered("width", 210.0, "height", 297.0),
                    "markers",
                    List.of(
                            ordered("id", "tl", "x", 8.0, "y", 8.0, "size", 10.0),
                            ordered("id", "tr", "x", 192.0, "y", 8.0, "size", 10.0),
                            ordered("id", "bl", "x", 8.0, "y", 279.0, "size", 10.0),
                            ordered("id", "br", "x", 192.0, "y", 279.0, "size", 10.0)),
                    "qr",
                    ordered("x", 166.0, "y", 20.0, "size", 24.0),
                    "sections",
                    laidOut));
        }
        return ordered("version", FORM_VERSION, "rowsPerSection", ROWS_PER_SECTION, "pages", pages);
    }
}
