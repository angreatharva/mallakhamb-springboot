package com.mallakhamb.modules.walkin.application;

import com.google.zxing.WriterException;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;
import com.google.zxing.qrcode.encoder.ByteMatrix;
import com.google.zxing.qrcode.encoder.Encoder;
import com.mallakhamb.engines.rulebook.RulebookRegistry;
import java.awt.Color;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.apache.fontbox.afm.AFMParser;
import org.apache.fontbox.afm.CharMetric;
import org.apache.fontbox.afm.FontMetrics;
import org.apache.fontbox.afm.KernPair;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDDocumentInformation;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.pdmodel.font.encoding.WinAnsiEncoding;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

/**
 * services/walk-in/form-pdf.service.js: the walk-in form as an A4 PDF, drawn from {@link FormLayout}. The same layout
 * as pdfkit draws, not the same bytes (01-AUDIT): solid black corner markers, the QR, thin mid-grey write-in boxes,
 * and pdfkit's text placement (top-of-line baseline, AFM widths with kerning).
 */
@Component
public class FormPdf {

    private static final float W = 595.28f; // pdfkit's A4
    private static final float H = 841.89f;
    private static final Color BOX_GREY = new Color(0x8a8a8a);
    private static final Color TEXT_DARK = new Color(0x111111);
    private static final Color NOTE = new Color(0x333333);

    private final RulebookRegistry rulebooks;

    FormPdf(RulebookRegistry rulebooks) {
        this.rulebooks = rulebooks;
    }

    private static float pt(double mm) {
        return (float) (mm * 72 / 25.4);
    }

    /** An AFM font as pdfkit measures it: glyph widths and kerning pairs, by WinAnsi glyph name. */
    private record Face(PDType1Font font, Map<String, Float> widths, Map<String, Float> kerns, float ascender) {
        static Face load(Standard14Fonts.FontName name) {
            try (InputStream in = Objects.requireNonNull(PDType1Font.class.getResourceAsStream(
                    "/org/apache/pdfbox/resources/afm/" + name.getName() + ".afm"))) {
                FontMetrics m = new AFMParser(in).parse();
                Map<String, Float> widths = new HashMap<>();
                for (CharMetric c : m.getCharMetrics()) {
                    widths.put(c.getName(), c.getWx());
                }
                Map<String, Float> kerns = new HashMap<>();
                for (KernPair k : m.getKernPairs()) {
                    kerns.put(k.getFirstKernCharacter() + " " + k.getSecondKernCharacter(), k.getX());
                }
                return new Face(new PDType1Font(name), widths, kerns, m.getAscender());
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }

        private static String glyph(char c) {
            return WinAnsiEncoding.INSTANCE.getName(c);
        }

        float kern(char a, char b) {
            return kerns.getOrDefault(glyph(a) + " " + glyph(b), 0f);
        }

        /** {@code widthOfString}: advances with kerning, at {@code size}. */
        float width(String s, float size) {
            float w = 0;
            for (int i = 0; i < s.length(); i++) {
                w += widths.getOrDefault(glyph(s.charAt(i)), 0f);
                if (i + 1 < s.length()) {
                    w += kern(s.charAt(i), s.charAt(i + 1));
                }
            }
            return w * size / 1000;
        }
    }

    private static final Face REGULAR = Face.load(Standard14Fonts.FontName.HELVETICA);
    private static final Face BOLD = Face.load(Standard14Fonts.FontName.HELVETICA_BOLD);

    /** One page being drawn, in pdfkit's top-left millimetres. */
    private record Canvas(PDPageContentStream cs) {

        void rect(double x, double y, double w, double h) throws IOException {
            cs.addRect(pt(x), H - pt(y) - pt(h), pt(w), pt(h));
        }

        void fillRect(float x, float y, float w, float h) throws IOException {
            cs.addRect(x, H - y - h, w, h);
            cs.fill();
        }

        void box(Map<String, Object> r) throws IOException {
            cs.saveGraphicsState();
            cs.setLineWidth(0.6f);
            cs.setStrokingColor(BOX_GREY);
            rect(num(r, "x"), num(r, "y"), num(r, "w"), num(r, "h"));
            cs.stroke();
            cs.restoreGraphicsState();
        }

        /** {@code text(doc, value, x, y, { size, bold, width, align, color })} with {@code lineBreak: false}. */
        void text(String value, double x, double y, float size, boolean bold, double width, boolean center, Color color)
                throws IOException {
            Face f = bold ? BOLD : REGULAR;
            float left = pt(x);
            if (center) {
                left += pt(width) / 2 - f.width(value, size) / 2;
            }
            List<Object> runs = new ArrayList<>();
            StringBuilder run = new StringBuilder();
            for (int i = 0; i < value.length(); i++) {
                run.append(value.charAt(i));
                float k = i + 1 < value.length() ? f.kern(value.charAt(i), value.charAt(i + 1)) : 0;
                if (k != 0) {
                    runs.add(run.toString());
                    runs.add(-k);
                    run.setLength(0);
                }
            }
            if (!run.isEmpty()) {
                runs.add(run.toString());
            }
            cs.beginText();
            cs.setNonStrokingColor(color);
            cs.setFont(f.font(), size);
            cs.newLineAtOffset(left, H - pt(y) - f.ascender() / 1000 * size);
            cs.showTextWithPositioning(runs.toArray());
            cs.endText();
        }

        void text(String value, double x, double y, float size, boolean bold, Color color) throws IOException {
            text(value, x, y, size, bold, 0, false, color);
        }

        void head(String value, double x, double y, float size, double width) throws IOException {
            text(value, x, y, size, true, width, true, TEXT_DARK);
        }
    }

    private static double num(Map<String, Object> m, String k) {
        return ((Number) Objects.requireNonNull(m.get(k))).doubleValue();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(@Nullable Object o) {
        return (Map<String, Object>) Objects.requireNonNull(o);
    }

    @SuppressWarnings("unchecked")
    private static List<Object> list(@Nullable Object o) {
        return (List<Object>) Objects.requireNonNull(o);
    }

    /** {@code drawQr}: one square per dark module, a two-module quiet zone. */
    private static void qr(Canvas c, String text, Map<String, Object> at) throws IOException {
        ByteMatrix m;
        try {
            m = Encoder.encode(text, ErrorCorrectionLevel.M).getMatrix();
        } catch (WriterException e) {
            throw new IllegalStateException(e);
        }
        int count = m.getWidth();
        int quiet = 2;
        double cell = num(at, "size") / (count + quiet * 2);
        c.cs().saveGraphicsState();
        c.cs().setNonStrokingColor(Color.BLACK);
        for (int r = 0; r < count; r++) {
            for (int col = 0; col < count; col++) {
                if (m.get(col, r) == 1) {
                    c.fillRect(
                            pt(num(at, "x") + (col + quiet) * cell),
                            pt(num(at, "y") + (r + quiet) * cell),
                            pt(cell) + 0.05f,
                            pt(cell) + 0.05f);
                }
            }
        }
        c.cs().restoreGraphicsState();
    }

    private static void header(Canvas c, Map<String, Object> page) throws IOException {
        c.text("MALLAKHAMB - WALK-IN REGISTRATION FORM", 22, 10, 12, true, TEXT_DARK);
        c.text(
                "Page " + page.get("page") + " of " + page.get("pages")
                        + "  -  fill in only the sections you need; blank pages need not be handed in",
                22,
                16.5,
                7.5f,
                false,
                140,
                false,
                TEXT_DARK);
        c.text("Competition: ____________________________________________________", 22, 22, 8, false, TEXT_DARK);
        c.text("Team: ____________________________   Coach: ____________________________", 22, 28, 8, false, TEXT_DARK);
        c.text(
                "Names in CAPITAL LETTERS (A-Z) only. Date of birth: ONE DIGIT PER BOX, e.g. 0 7 | 0 3 | 2 0 1 5.",
                22,
                35,
                7,
                false,
                NOTE);
        c.text("Tick each apparatus the player will perform.", 22, 39, 7, false, NOTE);
        c.text("Do not fold or write over the black squares or the code.", 22, 43, 7, false, NOTE);
    }

    private static void section(Canvas c, Map<String, Object> section) throws IOException {
        double top = num(section, "top");
        c.text((String) Objects.requireNonNull(section.get("title")), 12, top + 1, 9.5f, true, TEXT_DARK);
        double head = num(section, "headY") + 0.8;
        String[][] heads = {
            {"#", "rowNo"}, {"FIRST NAME", "firstName"}, {"LAST NAME (SURNAME)", "lastName"},
            {"DD", "dobDay"}, {"MM", "dobMonth"}, {"YYYY", "dobYear"}
        };
        for (String[] h : heads) {
            double[] col = Objects.requireNonNull(FormLayout.COLUMNS.get(h[1]));
            c.head(h[0], col[0], head, 6.5f, col[1]);
        }
        List<Object> rows = list(section.get("rows"));
        for (Object t : list(map(rows.get(0)).get("ticks"))) {
            Map<String, Object> tick = map(t);
            String name = (String) Objects.requireNonNull(tick.get("apparatus"));
            c.head(
                    FormLayout.APPARATUS_SHORT.getOrDefault(name, name),
                    num(tick, "x") - 1,
                    head,
                    5.5f,
                    num(tick, "w") + 2);
        }
        double[] rowNo = Objects.requireNonNull(FormLayout.COLUMNS.get("rowNo"));
        for (Object o : rows) {
            Map<String, Object> row = map(o);
            Map<String, Object> fields = map(row.get("fields"));
            c.text(
                    String.valueOf(row.get("rowNo")),
                    rowNo[0],
                    num(map(fields.get("firstName")), "y") + 1.6,
                    9,
                    true,
                    rowNo[1],
                    true,
                    TEXT_DARK);
            c.box(map(fields.get("firstName")));
            c.box(map(fields.get("lastName")));
            for (Object cells : map(row.get("cells")).values()) {
                for (Object cell : list(cells)) {
                    c.box(map(cell));
                }
            }
            for (Object tick : list(row.get("ticks"))) {
                c.box(map(tick));
            }
        }
        // a hairline under the title keeps sections apart on a busy page
        PDPageContentStream cs = c.cs();
        cs.saveGraphicsState();
        cs.setLineWidth(0.4f);
        cs.setStrokingColor(new Color(0xbbbbbb));
        float y = H - pt(top + FormLayout.SECTION_TITLE_H - 0.5);
        cs.moveTo(pt(12), y);
        cs.lineTo(pt(198), y);
        cs.stroke();
        cs.restoreGraphicsState();
    }

    /** {@code renderFormPdf()}: the one walk-in form, the same for every competition. */
    public byte[] render() {
        try (PDDocument doc = new PDDocument()) {
            PDDocumentInformation info = doc.getDocumentInformation();
            info.setTitle("Mallakhamb walk-in registration form");
            info.setCreator("Mallakhamb competition platform");
            for (Object p : list(FormLayout.build(rulebooks.current()).get("pages"))) {
                Map<String, Object> page = map(p);
                PDPage pdPage = new PDPage(new PDRectangle(W, H));
                doc.addPage(pdPage);
                try (PDPageContentStream cs = new PDPageContentStream(doc, pdPage)) {
                    Canvas c = new Canvas(cs);
                    for (Object mk : list(page.get("markers"))) {
                        Map<String, Object> m = map(mk);
                        cs.saveGraphicsState();
                        cs.setNonStrokingColor(Color.BLACK);
                        c.fillRect(pt(num(m, "x")), pt(num(m, "y")), pt(num(m, "size")), pt(num(m, "size")));
                        cs.restoreGraphicsState();
                    }
                    qr(c, (String) Objects.requireNonNull(page.get("qrText")), map(page.get("qr")));
                    header(c, page);
                    for (Object s : list(page.get("sections"))) {
                        section(c, map(s));
                    }
                    c.text(String.valueOf(page.get("version")), 22, 284, 6, false, new Color(0x777777));
                }
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.save(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
