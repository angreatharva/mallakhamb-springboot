package com.mallakhamb.modules.certificates.infrastructure;

import com.mallakhamb.kernel.number.JsNumber;
import com.mallakhamb.kernel.vocabulary.CertificateTemplateAlign;
import com.mallakhamb.kernel.vocabulary.CertificateTemplateCase;
import com.mallakhamb.kernel.vocabulary.CertificateTemplateMode;
import com.mallakhamb.kernel.vocabulary.CertificateTemplateType;
import com.mallakhamb.kernel.vocabulary.CertificateTemplateWhenNoMatch;
import com.mallakhamb.modules.certificates.domain.CertificateBindings;
import java.io.IOException;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSArray;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;
import org.apache.pdfbox.util.Matrix;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

/**
 * certificate-detector.js: proposes certificate fields from a template PDF's text layer (PDFBox here, pdfjs there). It
 * only PROPOSES: the Super Admin always checks the boxes and verifies sample certificates before a template can be
 * used. "Name" / "Player name" / "Participant" labels give a Player name field, "Institution" / "School" / "Club" /
 * "Team" and the like a Team field (each from just right of the label to the right edge of the text block, on the
 * label's line); gender words on one line give one choice field, apparatus words on one line another. A word inside a
 * longer text run gets an x estimated from the run's width in proportion to character count.
 *
 * <p>shortcut: pdfjs builds its text items from the content stream's text operators; so does this: one item per
 * {@code Tj}/{@code TJ}, split where the gap since the last visible glyph is over 0.6 of the font size, a space put in
 * where two glyphs of an item are over a tenth apart, spaces at its ends dropped. The two read the template Node's
 * tests use alike (the proposed boxes, to 0.1 pt, and a Canva export spaces its words by exactly those gaps); a PDF
 * whose producer spaces words some other way can differ by a word's place.
 */
@Component
public class CertificateDetector {

    /** The first page's size and the fields proposed. */
    public record Detected(double width, double height, List<Map<String, Object>> fields) {}

    private static final Pattern NAME_LABEL = Pattern.compile(
            "(?iU)^(participant'?s?\\s+name|player'?s?\\s+name|name\\s+of\\s+(the\\s+)?(participant|player)|name|participant)\\s*[:.]?$");
    private static final Pattern TEAM_LABEL = Pattern.compile(
            "(?iU)^(institution|institute|school|college|club|team|organi[sz]ation|academy|centre|center|mandal|vyayamshala)(\\s+name)?\\s*[:.]?$");
    private static final String NAME_BIND = "player.fullName";
    private static final String TEAM_BIND = "team.name";
    private static final String GENDER_BIND = "entry.gender";
    private static final String APPARATUS_BIND = "entry.apparatus";
    private static final String INK = "#2E2A7A";

    /** A run of text: its words' left edge, width, baseline and height. */
    record Item(String str, double x, double w, double y, double h) {}

    private record Word(String text, double x, double y, double w, double h) {}

    private static final class Line {
        final double y;
        final List<Item> items = new ArrayList<>();
        double x;
        double right;
        String text = "";
        double h;

        Line(double y) {
            this.y = y;
        }
    }

    /** The page's size as pdfjs reads it: the crop box over the media box, as the decimals the file writes. */
    public static double[] pageSize(PDPage page) {
        PDRectangle box = page.getCropBox();
        return new double[] {
            dec(box.getUpperRightX()) - dec(box.getLowerLeftX()), dec(box.getUpperRightY()) - dec(box.getLowerLeftY())
        };
    }

    /** A PDF number the way the file spells it: the shortest decimal that reads back as the float. */
    private static double dec(float f) {
        return new BigDecimal(Float.toString(f)).doubleValue();
    }

    /** @throws IOException when the PDF cannot be read */
    public Detected detect(byte[] pdf) throws IOException {
        try (PDDocument doc = Loader.loadPDF(pdf)) {
            PDPage page = doc.getPage(0);
            double[] size = pageSize(page);
            List<Item> items = runs(doc, page);
            List<Line> lines = linesOf(items);
            List<Word> words = wordsOf(items);
            List<Map<String, Object>> fields = new ArrayList<>();

            // Team names keep their own letters ("DSOM-A", "SGAM Dadar"); title case would turn acronyms into "Dsom-A".
            Object[][] labelled = {
                {"name", NAME_BIND, "Player name", NAME_LABEL, CertificateTemplateCase.TITLE.wire()},
                {"institution", TEAM_BIND, "Team / institution", TEAM_LABEL, CertificateTemplateCase.AS_IS.wire()},
            };
            for (Object[] l : labelled) {
                Pattern re = (Pattern) l[3];
                Line line = lines.stream()
                        .filter(x -> re.matcher(x.text).find()
                                || re.matcher(js(x.items.get(0).str())).find())
                        .findFirst()
                        .orElse(null);
                if (line == null) {
                    continue;
                }
                Item item = line.items.get(0);
                fields.add(textField(
                        (String) l[0],
                        (String) l[1],
                        (String) l[2],
                        line,
                        item,
                        rightEdgeFor(lines, size[0], item.x()),
                        (String) l[4]));
            }
            List<Word> gender = choiceWords(words, GENDER_BIND);
            if (gender != null) {
                Map<String, Object> f = choiceField("gender", GENDER_BIND, gender);
                if (f != null) {
                    fields.add(f);
                }
            }
            List<Word> apparatus = choiceWords(words, APPARATUS_BIND);
            if (apparatus != null) {
                Map<String, Object> f = choiceField("apparatus", APPARATUS_BIND, apparatus);
                if (f != null) {
                    fields.add(f);
                }
            }
            return new Detected(size[0], size[1], fields);
        }
    }

    private static String js(String s) {
        return com.mallakhamb.platform.json.JsStrings.trim(s);
    }

    /** Right edge of the text block that the label starts: the widest line starting at the same x (+-12 pt). */
    private static double rightEdgeFor(List<Line> lines, double pageWidth, double x) {
        double r = 0;
        boolean any = false;
        for (Line l : lines) {
            if (Math.abs(l.x - x) < 12) {
                r = any ? Math.max(r, l.right) : l.right;
                any = true;
            }
        }
        return r > x + 100 ? r : pageWidth - x;
    }

    private static double round(double n) {
        return JsNumber.round(n * 10) / 10;
    }

    private static Map<String, Object> textField(
            String key, String bind, String label, Line line, Item labelItem, double rightEdge, String textCase) {
        double x = labelItem.x() + labelItem.w() + Math.max(8, labelItem.h() * 0.4);
        double h = labelItem.h() * 1.5;
        // Baseline a few points above the label's, so descenders clear the printed underline.
        double y = line.y - h * 0.28 + Math.max(6, labelItem.h() * 0.25);
        Map<String, Object> rect = new LinkedHashMap<>();
        rect.put("x", round(x));
        rect.put("y", round(y));
        rect.put("w", round(Math.max(40, rightEdge - x)));
        rect.put("h", round(h));
        Map<String, Object> f = new LinkedHashMap<>();
        f.put("key", key);
        f.put("type", CertificateTemplateType.TEXT.wire());
        f.put("bind", bind);
        f.put("label", label);
        f.put("rect", rect);
        f.put("font", "poppins-600");
        f.put("size", round(labelItem.h()));
        f.put("minSize", round(Math.max(8, labelItem.h() * 0.55)));
        f.put("align", CertificateTemplateAlign.LEFT.wire());
        f.put("case", textCase);
        f.put("color", INK);
        return f;
    }

    private static String norm(String t) {
        return t.toLowerCase(java.util.Locale.ROOT).replaceAll("[’`]", "'").replaceAll("[^a-z']", "");
    }

    private static @Nullable Map<String, Object> choiceField(String key, String bind, List<Word> words) {
        CertificateBindings.Binding b = Objects.requireNonNull(CertificateBindings.bindingOf(bind));
        List<Object> options = new ArrayList<>();
        for (CertificateBindings.Value v : b.values()) {
            Word word = words.stream()
                    .filter(w -> v.words().contains(norm(w.text())))
                    .findFirst()
                    .orElse(null);
            if (word != null) {
                Map<String, Object> rect = new LinkedHashMap<>();
                rect.put("x", round(word.x()));
                rect.put("y", round(word.y() - word.h() * 0.2));
                rect.put("w", round(word.w()));
                rect.put("h", round(word.h()));
                Map<String, Object> o = new LinkedHashMap<>();
                o.put("label", word.text().replaceAll("[^A-Za-z0-9_']", ""));
                o.put("value", v.value());
                o.put("rect", rect);
                options.add(o);
            }
        }
        if (options.size() < 2) {
            return null;
        }
        Map<String, Object> f = new LinkedHashMap<>();
        f.put("key", key);
        f.put("type", CertificateTemplateType.CHOICE.wire());
        f.put("bind", bind);
        f.put("label", b.label());
        f.put("mode", CertificateTemplateMode.STRIKE.wire());
        f.put("multi", b.multi());
        f.put("whenNoMatch", CertificateTemplateWhenNoMatch.STRIKE_ALL.wire());
        f.put("thickness", round(Math.max(1.2, words.get(0).h() * 0.08)));
        f.put("color", INK);
        f.put("options", options);
        return f;
    }

    /** Group matching words by line and return the first line holding at least two different ones. */
    private static @Nullable List<Word> choiceWords(List<Word> words, String bind) {
        Set<String> all = new HashSet<>();
        Objects.requireNonNull(CertificateBindings.bindingOf(bind)).values().forEach(v -> all.addAll(v.words()));
        // byLine: baseline (rounded) to its words, keys in first-seen order
        Map<Double, List<Word>> byLine = new LinkedHashMap<>();
        for (Word w : words) {
            if (!all.contains(norm(w.text()))) {
                continue;
            }
            double k = JsNumber.round(w.y());
            Double key = byLine.keySet().stream()
                    .filter(y -> Math.abs(y - k) < 2)
                    .findFirst()
                    .orElse(k);
            byLine.computeIfAbsent(key, x -> new ArrayList<>()).add(w);
        }
        List<List<Word>> lines = new ArrayList<>();
        for (List<Word> l : byLine.values()) {
            if (l.stream().map(w -> norm(w.text())).distinct().count() >= 2) {
                lines.add(l);
            }
        }
        lines.sort(Comparator.comparingDouble((List<Word> l) -> l.get(0).y()).reversed());
        return lines.isEmpty() ? null : lines.get(0);
    }

    /** Text items to words with positions: a word inside an item is placed in proportion to character count. */
    private static List<Word> wordsOf(List<Item> items) {
        List<Word> words = new ArrayList<>();
        java.util.regex.Pattern word =
                Pattern.compile("[^\\s\\u00a0\\u1680\\u2000-\\u200a\\u2028\\u2029\\u202f\\u205f\\u3000\\ufeff]+");
        for (Item it : items) {
            double total = it.str().isEmpty() ? 1 : it.str().length();
            var m = word.matcher(it.str());
            while (m.find()) {
                double x = it.x() + (it.w() * m.start()) / total;
                double w = (it.w() * m.group().length()) / total;
                words.add(new Word(m.group(), x, it.y(), w, it.h() == 0 ? 12 : it.h()));
            }
        }
        return words;
    }

    /** Items to lines (same baseline within 2 pt), each with its text and box, top of the page first. */
    private static List<Line> linesOf(List<Item> items) {
        List<Line> lines = new ArrayList<>();
        for (Item it : items) {
            Line line = lines.stream()
                    .filter(l -> Math.abs(l.y - it.y()) < 2)
                    .findFirst()
                    .orElse(null);
            if (line == null) {
                line = new Line(it.y());
                lines.add(line);
            }
            line.items.add(new Item(it.str(), it.x(), it.w(), it.y(), it.h() == 0 ? 12 : it.h()));
        }
        for (Line l : lines) {
            l.items.sort(Comparator.comparingDouble(Item::x));
            l.x = l.items.get(0).x();
            l.right = l.items.stream().mapToDouble(i -> i.x() + i.w()).max().orElse(0);
            StringBuilder text = new StringBuilder();
            for (Item i : l.items) {
                text.append(text.length() == 0 ? "" : " ").append(i.str());
            }
            l.text = js(text.toString()
                    .replaceAll("[\\s\\u00a0\\u1680\\u2000-\\u200a\\u2028\\u2029\\u202f\\u205f\\u3000\\ufeff]+", " "));
            l.h = l.items.stream().mapToDouble(Item::h).max().orElse(12);
        }
        lines.sort(Comparator.comparingDouble((Line l) -> l.y).reversed());
        return lines;
    }

    // ---- the text layer ---------------------------------------------------------------------------------------------

    /** A glyph and the text-showing operator ({@code Tj}, {@code TJ}, {@code '}, {@code "}) that drew it. */
    private record Shown(TextPosition glyph, int operator) {}

    /** The glyphs of the first page, in content order, as runs (see the class comment). */
    private static List<Item> runs(PDDocument doc, PDPage page) throws IOException {
        List<Shown> glyphs = new ArrayList<>();
        int[] operator = {0};
        PDFTextStripper stripper = new PDFTextStripper() {
            @Override
            public void showTextString(byte[] string) throws IOException {
                operator[0]++;
                super.showTextString(string);
            }

            @Override
            public void showTextStrings(COSArray array) throws IOException {
                operator[0]++;
                super.showTextStrings(array);
            }

            @Override
            protected void processTextPosition(TextPosition text) {
                glyphs.add(new Shown(text, operator[0]));
            }
        };
        stripper.setSortByPosition(false);
        stripper.setStartPage(1);
        stripper.setEndPage(1);
        stripper.getText(doc);
        PDRectangle crop = page.getCropBox();
        double dx = crop.getLowerLeftX();
        double dy = crop.getLowerLeftY();

        List<Item> out = new ArrayList<>();
        List<TextPosition> run = new ArrayList<>();
        int current = -1;
        for (Shown g : glyphs) {
            if (g.operator() != current) {
                flush(run, dx, dy, out);
                current = g.operator();
            }
            run.add(g.glyph());
        }
        flush(run, dx, dy, out);
        return out;
    }

    private static double[] place(TextPosition g, double dx, double dy) {
        Matrix m = g.getTextMatrix();
        return new double[] {
            m.getTranslateX() + dx, m.getTranslateY() + dy, Math.hypot(m.getValue(1, 0), m.getValue(1, 1))
        };
    }

    /** A gap wider than a tenth of the font size between two glyphs is a space pdfjs would put in the text. */
    private static final double SPACE_GAP = 0.1;

    /** pdfjs starts a new item where the gap since the last visible glyph is over 0.6 of the font size. */
    private static final double BREAK_GAP = 0.6;

    /** One operator's glyphs as items: split where the gap is wide, spaces at the ends of an item dropped. */
    private static void flush(List<TextPosition> run, double dx, double dy, List<Item> out) {
        List<TextPosition> part = new ArrayList<>();
        double lastEnd = Double.NaN;
        for (TextPosition g : run) {
            if (!g.getUnicode().isBlank()) {
                double[] at = place(g, dx, dy);
                if (!Double.isNaN(lastEnd) && at[0] - lastEnd > BREAK_GAP * at[2]) {
                    item(part, dx, dy, out);
                    part = new ArrayList<>();
                }
                lastEnd = at[0] + g.getWidth();
            }
            part.add(g);
        }
        item(part, dx, dy, out);
        run.clear();
    }

    private static void item(List<TextPosition> glyphs, double dx, double dy, List<Item> out) {
        int from = 0;
        int to = glyphs.size();
        while (from < to && glyphs.get(from).getUnicode().isBlank()) {
            from++;
        }
        while (to > from && glyphs.get(to - 1).getUnicode().isBlank()) {
            to--;
        }
        if (from >= to) {
            return;
        }
        TextPosition first = glyphs.get(from);
        TextPosition last = glyphs.get(to - 1);
        double[] a = place(first, dx, dy);
        double[] z = place(last, dx, dy);
        StringBuilder s = new StringBuilder();
        for (int i = from; i < to; i++) {
            TextPosition g = glyphs.get(i);
            if (i > from
                    && !g.getUnicode().isBlank()
                    && !glyphs.get(i - 1).getUnicode().isBlank()) {
                double[] p = place(glyphs.get(i - 1), dx, dy);
                double[] q = place(g, dx, dy);
                if (q[0] - (p[0] + glyphs.get(i - 1).getWidth()) > SPACE_GAP * a[2]) {
                    s.append(' ');
                }
            }
            s.append(g.getUnicode());
        }
        out.add(new Item(s.toString(), a[0], z[0] + last.getWidth() - a[0], a[1], a[2]));
    }
}
