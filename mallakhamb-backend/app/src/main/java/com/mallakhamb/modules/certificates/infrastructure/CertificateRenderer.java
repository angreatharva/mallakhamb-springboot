package com.mallakhamb.modules.certificates.infrastructure;

import com.mallakhamb.kernel.vocabulary.CertificateTemplateAlign;
import com.mallakhamb.kernel.vocabulary.CertificateTemplateMode;
import com.mallakhamb.kernel.vocabulary.CertificateTemplateType;
import com.mallakhamb.kernel.vocabulary.CertificateTemplateWhenNoMatch;
import com.mallakhamb.modules.certificates.domain.CertificateBindings;
import com.mallakhamb.modules.certificates.domain.CertificateField;
import com.mallakhamb.platform.json.JsValues;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.apache.fontbox.ttf.CmapLookup;
import org.apache.fontbox.ttf.TTFParser;
import org.apache.fontbox.ttf.TrueTypeFont;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.io.RandomAccessReadBuffer;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.apache.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState;
import org.springframework.stereotype.Component;

/**
 * certificate-renderer.js: draws certificates onto a template PDF (PDFBox; Node uses pdf-lib and fontkit). Coordinates
 * are PDF points, origin bottom-left (what the editor stores). A text field's baseline is at {@code rect.y + rect.h *
 * 0.28}, shrunk to fit {@code rect.w} down to {@code minSize}; a choice field strikes the options that do NOT apply
 * ({@code strike}), or rings ({@code circle}) or ticks ({@code tick}) the ones that do. The fonts are embedded as
 * subsets, and a character a font lacks is drawn as a space. The template is read once per call; each certificate is a
 * copy of its page with the fields drawn on top.
 *
 * <p>shortcut: text is laid out glyph by glyph (no GSUB), where fontkit applies ligatures; only Noto Sans has any
 * (ff, fi, fl, ffi), so a name with those letters in a Noto field is a hair wider in Node. Add a GSUB pass if a
 * template ever sets a Noto field that must fit to the point.
 */
@Component
public class CertificateRenderer {

    private static final double BASELINE_RATIO = 0.28;
    private static final String PRODUCER = "Mallakhamb Competition";

    /** One certificate to draw: the issue's snapshot and, for a numbered one, the issue row. */
    public record Item(Map<String, Object> snapshot, Map<String, Object> issue) {
        public Item(Map<String, Object> snapshot) {
            this(snapshot, Map.of());
        }
    }

    /** What is rendered: the template's page and the fields drawn on it. */
    public record Template(byte[] pdf, List<CertificateField> fields) {}

    /** A rendered PDF and what did not fit. */
    public record Rendered(byte[] bytes, List<String> warnings) {}

    private final CertificateFonts fonts;
    private final Clock clock;

    public CertificateRenderer(CertificateFonts fonts, Clock clock) {
        this.fonts = fonts;
        this.clock = clock;
    }

    /** {@code render(..., { single: true })}: every certificate as one page of ONE PDF. */
    public Rendered renderCombined(Template template, List<Item> items, Map<String, Object> meet, boolean outline) {
        try (PDDocument source = Loader.loadPDF(template.pdf());
                PDDocument doc = new PDDocument()) {
            Drawing drawing = new Drawing(doc, meet);
            List<String> warnings = new ArrayList<>();
            for (Item item : items) {
                PDPage page = doc.importPage(source.getPage(0));
                warnings.addAll(drawing.draw(page, template.fields(), item, outline));
            }
            var info = doc.getDocumentInformation();
            info.setTitle("Participation Certificates");
            info.setProducer(PRODUCER);
            return new Rendered(save(doc), warnings);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** {@code render(...)}: one PDF per certificate, the template read once. */
    public List<Rendered> renderEach(Template template, List<Item> items, Map<String, Object> meet) {
        try (PDDocument source = Loader.loadPDF(template.pdf())) {
            List<Rendered> out = new ArrayList<>();
            for (Item item : items) {
                try (PDDocument doc = new PDDocument()) {
                    PDPage page = doc.importPage(source.getPage(0));
                    List<String> warnings = new Drawing(doc, meet).draw(page, template.fields(), item, false);
                    var info = doc.getDocumentInformation();
                    Object name = item.snapshot().get("fullName");
                    info.setTitle(
                            ("Participation Certificate - " + (JsValues.truthy(name) ? JsValues.string(name) : ""))
                                    .strip());
                    info.setProducer(PRODUCER);
                    info.setCreator(PRODUCER);
                    out.add(new Rendered(save(doc), warnings));
                }
            }
            return out;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static byte[] save(PDDocument doc) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        doc.save(out);
        return out.toByteArray();
    }

    private static final Pattern COLOR = Pattern.compile("(?i)^#?([0-9a-f]{6})$");

    /** {@code hexToRgb}: a bad colour is the default ink. */
    static float[] rgb(String hex) {
        Matcher m = COLOR.matcher(hex == null ? "" : hex);
        int n = m.matches() ? Integer.parseInt(m.group(1), 16) : 0x2e2a7a;
        return new float[] {((n >> 16) & 255) / 255f, ((n >> 8) & 255) / 255f, (n & 255) / 255f};
    }

    /** The fonts of one output document, and the drawing of one page. */
    private final class Drawing {
        private final PDDocument doc;
        private final Map<String, Object> meet;
        private final Map<String, Embedded> embedded = new HashMap<>();

        Drawing(PDDocument doc, Map<String, Object> meet) {
            this.doc = doc;
            this.meet = meet;
        }

        /** A font in this document, and its metrics for fitting text. */
        private record Embedded(PDType0Font font, TrueTypeFont ttf) {}

        private Embedded font(String key) throws IOException {
            String k = fonts.keyOrDefault(key);
            Embedded f = embedded.get(k);
            if (f == null) {
                TrueTypeFont ttf = new TTFParser().parse(new RandomAccessReadBuffer(fonts.bytes(k)));
                f = new Embedded(PDType0Font.load(doc, ttf, true), ttf);
                embedded.put(k, f);
            }
            return f;
        }

        List<String> draw(PDPage page, List<CertificateField> fields, Item item, boolean outline) throws IOException {
            List<String> warnings = new ArrayList<>();
            CertificateBindings.Context ctx =
                    new CertificateBindings.Context(item.snapshot(), meet, item.issue(), clock.instant());
            try (PDPageContentStream cs =
                    new PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true)) {
                for (CertificateField field : fields) {
                    if (CertificateTemplateType.TEXT.wire().equals(field.type())) {
                        String text = valueFor(field, ctx);
                        boolean overflow = drawText(cs, field, text);
                        if (overflow) {
                            warnings.add("\"" + text + "\" is too long for "
                                    + (field.label().isEmpty() ? field.key() : field.label()));
                        }
                    } else if (CertificateTemplateType.CHOICE.wire().equals(field.type())) {
                        drawChoice(cs, field, applying(field, ctx));
                    }
                    if (outline) {
                        outlineField(cs, field);
                    }
                }
            }
            return warnings;
        }

        /** {@code valueFor} of a text field. */
        private String valueFor(CertificateField field, CertificateBindings.Context ctx) {
            var b = CertificateBindings.bindingOf(field.bind());
            if (b == null) {
                return "";
            }
            return CertificateBindings.applyCase(
                    b.read().apply(ctx), field.caseMode().isEmpty() ? null : field.caseMode());
        }

        /** {@code valueFor} of a choice field: the values that apply to this player. */
        private List<String> applying(CertificateField field, CertificateBindings.Context ctx) {
            var b = CertificateBindings.bindingOf(field.bind());
            if (b == null || !(b.read().apply(ctx) instanceof List<?> raw)) {
                return List.of();
            }
            List<String> out = new ArrayList<>();
            for (Object o : raw) {
                out.add(JsValues.string(o));
            }
            return out;
        }

        /** {@code drawable}: only characters the font has; anything else is a space, runs of space become one. */
        private String drawable(TrueTypeFont ttf, String text) throws IOException {
            CmapLookup cmap = ttf.getUnicodeCmapLookup();
            StringBuilder out = new StringBuilder();
            text.codePoints().forEach(cp -> out.appendCodePoint(cmap.getGlyphId(cp) != 0 ? cp : ' '));
            return com.mallakhamb.platform.json.JsStrings.trim(out.toString().replaceAll("\\s+", " "));
        }

        /** {@code font.widthOfTextAtSize}: the glyphs' advances in font units, scaled; no kerning (nor drawn). */
        private double width(TrueTypeFont ttf, String text, double size) throws IOException {
            CmapLookup cmap = ttf.getUnicodeCmapLookup();
            long total = 0;
            int[] cps = text.codePoints().toArray();
            for (int cp : cps) {
                total += ttf.getAdvanceWidth(cmap.getGlyphId(cp));
            }
            return total * (size / ttf.getUnitsPerEm());
        }

        /** @return whether the text still overflows its box at the smallest size */
        private boolean drawText(PDPageContentStream cs, CertificateField field, String text) throws IOException {
            if (field.rect() == null || text.isEmpty()) {
                return false;
            }
            Embedded embeddedFont = font(field.font());
            PDType0Font font = embeddedFont.font();
            TrueTypeFont ttf = embeddedFont.ttf();
            String clean = drawable(ttf, text);
            double size = field.size();
            double min = field.minSize();
            double boxWidth = field.rect().w();
            while (size > min && width(ttf, clean, size) > boxWidth) {
                size -= 0.5;
            }
            boolean overflow = width(ttf, clean, size) > boxWidth;
            double w = width(ttf, clean, size);
            double x = field.rect().x();
            if (CertificateTemplateAlign.CENTER.wire().equals(field.align())) {
                x = field.rect().x() + (field.rect().w() - w) / 2;
            }
            if (CertificateTemplateAlign.RIGHT.wire().equals(field.align())) {
                x = field.rect().x() + field.rect().w() - w;
            }
            double y = field.rect().y() + field.rect().h() * BASELINE_RATIO;
            if (!clean.isEmpty()) {
                float[] c = rgb(field.color());
                cs.beginText();
                cs.setFont(font, (float) size);
                cs.setNonStrokingColor(c[0], c[1], c[2]);
                cs.newLineAtOffset((float) x, (float) y);
                cs.showText(clean);
                cs.endText();
            }
            return overflow;
        }

        private void drawChoice(PDPageContentStream cs, CertificateField field, List<String> applies)
                throws IOException {
            List<CertificateField.Option> options = field.options();
            float[] c = rgb(field.color());
            float thickness = (float) field.thickness();
            List<CertificateField.Option> matched = new ArrayList<>();
            for (CertificateField.Option o : options) {
                if (applies.contains(o.value())) {
                    matched.add(o);
                }
            }
            String mode = field.mode().isEmpty() ? CertificateTemplateMode.STRIKE.wire() : field.mode();
            cs.setStrokingColor(c[0], c[1], c[2]);
            cs.setLineWidth(thickness);
            if (CertificateTemplateMode.STRIKE.wire().equals(mode)) {
                List<CertificateField.Option> strike = new ArrayList<>();
                if (!matched.isEmpty()) {
                    options.stream().filter(o -> !applies.contains(o.value())).forEach(strike::add);
                } else if (!CertificateTemplateWhenNoMatch.LEAVE.wire().equals(field.whenNoMatch())) {
                    strike.addAll(options);
                }
                for (CertificateField.Option o : strike) {
                    double y = o.rect().y() + o.rect().h() / 2;
                    cs.moveTo((float) (o.rect().x() - 2), (float) y);
                    cs.lineTo((float) (o.rect().x() + o.rect().w() + 2), (float) y);
                    cs.stroke();
                }
                return;
            }
            for (CertificateField.Option o : matched) {
                CertificateField.Rect r = o.rect();
                if (CertificateTemplateMode.CIRCLE.wire().equals(mode)) {
                    ellipse(cs, r.x() + r.w() / 2, r.y() + r.h() / 2, r.w() / 2 + 6, r.h() / 2 + 4);
                } else {
                    // A tick just left of the option.
                    double s = r.h() * 0.8;
                    double ox = r.x() - s - 4;
                    double oy = r.y() + r.h() * 0.15;
                    cs.moveTo((float) ox, (float) (oy + s * 0.45));
                    cs.lineTo((float) (ox + s * 0.35), (float) oy);
                    cs.stroke();
                    cs.moveTo((float) (ox + s * 0.35), (float) oy);
                    cs.lineTo((float) (ox + s), (float) (oy + s));
                    cs.stroke();
                }
            }
        }

        private static final double KAPPA = 4.0 * ((Math.sqrt(2) - 1.0) / 3.0);

        /** pdf-lib's {@code drawEllipse}: four Bezier arcs, stroked. */
        private void ellipse(PDPageContentStream cs, double x, double y, double xs, double ys) throws IOException {
            double cx = xs * KAPPA;
            double cy = ys * KAPPA;
            cs.moveTo((float) x, (float) (y - ys));
            cs.curveTo((float) (x + cx), (float) (y - ys), (float) (x + xs), (float) (y - cy), (float) (x + xs), (float)
                    y);
            cs.curveTo((float) (x + xs), (float) (y + cy), (float) (x + cx), (float) (y + ys), (float) x, (float)
                    (y + ys));
            cs.curveTo((float) (x - cx), (float) (y + ys), (float) (x - xs), (float) (y + cy), (float) (x - xs), (float)
                    y);
            cs.curveTo((float) (x - xs), (float) (y - cy), (float) (x - cx), (float) (y - ys), (float) x, (float)
                    (y - ys));
            cs.stroke();
        }

        /** The editor's view: each box as a thin pink outline. */
        private void outlineField(PDPageContentStream cs, CertificateField field) throws IOException {
            List<CertificateField.Rect> boxes = new ArrayList<>();
            if (CertificateTemplateType.TEXT.wire().equals(field.type())) {
                if (field.rect() != null) {
                    boxes.add(field.rect());
                }
            } else {
                field.options().forEach(o -> boxes.add(o.rect()));
            }
            if (boxes.isEmpty()) {
                return;
            }
            PDExtendedGraphicsState state = new PDExtendedGraphicsState();
            state.setNonStrokingAlphaConstant(0f);
            state.setStrokingAlphaConstant(0.8f);
            cs.saveGraphicsState();
            cs.setGraphicsStateParameters(state);
            cs.setStrokingColor(0.9f, 0.1f, 0.4f);
            cs.setLineWidth(1f);
            for (CertificateField.Rect r : boxes) {
                cs.addRect((float) r.x(), (float) r.y(), (float) r.w(), (float) r.h());
                cs.stroke();
            }
            cs.restoreGraphicsState();
        }
    }
}
