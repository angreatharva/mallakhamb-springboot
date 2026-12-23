package com.mallakhamb.modules.certificates.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;

import com.mallakhamb.modules.certificates.domain.CertificateField;
import com.mallakhamb.modules.certificates.web.PdfGeometry;
import java.io.ByteArrayOutputStream;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.junit.jupiter.api.Test;

/** The rules of certificate-renderer.js that the oracle's sample certificates cannot all reach, read from the PDF. */
class CertificateRendererTest {

    private static final CertificateRenderer RENDERER = new CertificateRenderer(
            new CertificateFonts(), Clock.fixed(Instant.parse("2026-12-28T09:30:00Z"), ZoneOffset.UTC));

    private static byte[] blankA4() throws Exception {
        try (PDDocument doc = new PDDocument()) {
            doc.addPage(new PDPage(PDRectangle.A4));
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.save(out);
            return out.toByteArray();
        }
    }

    private static Map<String, Object> rect(double x, double y, double w, double h) {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("x", x);
        r.put("y", y);
        r.put("w", w);
        r.put("h", h);
        return r;
    }

    private static Map<String, Object> text(Map<String, Object> rect, Object... more) {
        Map<String, Object> f = new LinkedHashMap<>();
        f.put("key", "name");
        f.put("type", "text");
        f.put("bind", "player.fullName");
        f.put("rect", rect);
        f.put("size", 20d);
        f.put("minSize", 10d);
        for (int i = 0; i < more.length; i += 2) {
            f.put((String) more[i], more[i + 1]);
        }
        return f;
    }

    private static Map<String, Object> gender(String mode, String whenNoMatch) {
        Map<String, Object> f = new LinkedHashMap<>();
        f.put("key", "gender");
        f.put("type", "choice");
        f.put("bind", "entry.gender");
        f.put("mode", mode);
        f.put("whenNoMatch", whenNoMatch);
        f.put("thickness", 2d);
        f.put(
                "options",
                List.of(
                        Map.of("label", "Men's", "value", "Male", "rect", rect(100, 400, 50, 20)),
                        Map.of("label", "Women's", "value", "Female", "rect", rect(200, 400, 70, 20))));
        return f;
    }

    private static List<PdfGeometry.Row> render(Map<String, Object> snapshot, Map<String, Object>... fields)
            throws Exception {
        List<CertificateField> parsed = new ArrayList<>();
        for (Map<String, Object> f : fields) {
            parsed.add(CertificateField.of(f));
        }
        CertificateRenderer.Rendered out = RENDERER.renderCombined(
                new CertificateRenderer.Template(blankA4(), parsed),
                List.of(new CertificateRenderer.Item(snapshot)),
                Map.of(),
                false);
        return PdfGeometry.of(out.bytes());
    }

    private static List<String> texts(List<PdfGeometry.Row> rows) {
        return rows.stream()
                .filter(r -> r.what().startsWith("text"))
                .map(PdfGeometry.Row::what)
                .toList();
    }

    private static List<PdfGeometry.Row> strokes(List<PdfGeometry.Row> rows) {
        return rows.stream()
                .filter(r -> r.what().startsWith("line") || r.what().startsWith("curve"))
                .toList();
    }

    @SafeVarargs
    private static CertificateRenderer.Rendered warned(Map<String, Object> snapshot, Map<String, Object>... fields)
            throws Exception {
        List<CertificateField> parsed = new ArrayList<>();
        for (Map<String, Object> f : fields) {
            parsed.add(CertificateField.of(f));
        }
        return RENDERER.renderCombined(
                new CertificateRenderer.Template(blankA4(), parsed),
                List.of(new CertificateRenderer.Item(snapshot)),
                Map.of(),
                false);
    }

    @Test
    @SuppressWarnings("unchecked")
    void caseRulesTidyTheNameAsTheEditorSays() throws Exception {
        Map<String, Object> snapshot = Map.of("fullName", "  ARYA   d'souza-PATIL ");
        assertThat(texts(render(snapshot, text(rect(50, 700, 400, 30), "case", "title"))))
                .containsExactly("text 'Arya D'Souza-Patil' #2e2a7a");
        assertThat(texts(render(snapshot, text(rect(50, 700, 400, 30), "case", "upper"))))
                .containsExactly("text 'ARYA D'SOUZA-PATIL' #2e2a7a");
        assertThat(texts(render(snapshot, text(rect(50, 700, 400, 30), "case", "as-is"))))
                .containsExactly("text 'ARYA d'souza-PATIL' #2e2a7a");
    }

    @Test
    @SuppressWarnings("unchecked")
    void alignmentPlacesTheTextInItsBox() throws Exception {
        Map<String, Object> snapshot = Map.of("fullName", "Aarav");
        double left = render(snapshot, text(rect(100, 700, 300, 30), "align", "left"))
                .get(1)
                .numbers()[0];
        double center = render(snapshot, text(rect(100, 700, 300, 30), "align", "center"))
                .get(1)
                .numbers()[0];
        double right = render(snapshot, text(rect(100, 700, 300, 30), "align", "right"))
                .get(1)
                .numbers()[0];
        assertThat(left).isEqualTo(100, org.assertj.core.data.Offset.offset(0.01));
        // the text is as wide as the box's slack says: centre is half way between left and right
        assertThat(center - left).isEqualTo((right - left) / 2, org.assertj.core.data.Offset.offset(0.01));
        assertThat(right).isGreaterThan(center).isLessThan(400);
    }

    @Test
    @SuppressWarnings("unchecked")
    void aLongNameShrinksToTheMinimumAndThenIsReportedAsTooLong() throws Exception {
        Map<String, Object> snapshot = Map.of("fullName", "Bhaskaracharya Venkatasubramanian Raghunathan");
        Map<String, Object> field = text(rect(100, 700, 120, 30), "size", 30d, "minSize", 14d, "label", "Player name");
        CertificateRenderer.Rendered out = warned(snapshot, field);
        double size = PdfGeometry.of(out.bytes()).get(1).numbers()[2];
        assertThat(size).isEqualTo(14, org.assertj.core.data.Offset.offset(0.01));
        assertThat(out.warnings())
                .containsExactly("\"Bhaskaracharya Venkatasubramanian Raghunathan\" is too long for Player name");
        // a short name keeps its full size
        assertThat(PdfGeometry.of(warned(Map.of("fullName", "Ila"), field).bytes())
                        .get(1)
                        .numbers()[2])
                .isEqualTo(30, org.assertj.core.data.Offset.offset(0.01));
    }

    @Test
    @SuppressWarnings("unchecked")
    void aLetterTheFontLacksIsASpaceNotAQuestionMark() throws Exception {
        List<String> shown =
                texts(render(Map.of("fullName", "Åsa 名前 Nair"), text(rect(50, 700, 400, 30), "case", "as-is")));
        assertThat(shown).containsExactly("text 'Åsa Nair' #2e2a7a");
    }

    @Test
    @SuppressWarnings("unchecked")
    void strikeCrossesOutTheOptionsThatDoNotApply() throws Exception {
        List<PdfGeometry.Row> rows = strokes(render(Map.of("gender", "Male"), gender("strike", "strike-all")));
        // the Women's box only, through its middle, 2 pt either side
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).numbers()).containsExactly(198, 410, 272, 410, 2);
    }

    @Test
    @SuppressWarnings("unchecked")
    void whenNothingMatchesTheChoiceIsStruckThroughOrLeftAlone() throws Exception {
        assertThat(strokes(render(Map.of(), gender("strike", "strike-all")))).hasSize(2);
        assertThat(strokes(render(Map.of(), gender("strike", "leave")))).isEmpty();
    }

    @Test
    @SuppressWarnings("unchecked")
    void circleRingsAndTickMarksTheOptionsThatApply() throws Exception {
        List<PdfGeometry.Row> ring = strokes(render(Map.of("gender", "Female"), gender("circle", "strike-all")));
        assertThat(ring).hasSize(1);
        assertThat(ring.get(0).what()).startsWith("curve");
        assertThat(strokes(render(Map.of("gender", "Female"), gender("tick", "strike-all"))))
                .hasSize(2);
        assertThat(strokes(render(Map.of(), gender("circle", "strike-all")))).isEmpty();
    }

    @Test
    @SuppressWarnings("unchecked")
    void renderEachMakesOneOnePagePdfPerCertificate() throws Exception {
        List<CertificateRenderer.Rendered> out = RENDERER.renderEach(
                new CertificateRenderer.Template(
                        blankA4(), List.of(CertificateField.of(text(rect(50, 700, 400, 30), "case", "upper")))),
                List.of(
                        new CertificateRenderer.Item(Map.of("fullName", "Aarav")),
                        new CertificateRenderer.Item(Map.of("fullName", "Sanvi"))),
                Map.of());
        assertThat(out).hasSize(2);
        assertThat(texts(PdfGeometry.of(out.get(0).bytes()))).containsExactly("text 'AARAV' #2e2a7a");
        assertThat(texts(PdfGeometry.of(out.get(1).bytes()))).containsExactly("text 'SANVI' #2e2a7a");
        assertThat(PdfGeometry.of(out.get(1).bytes()).stream()
                        .filter(r -> r.what().startsWith("page")))
                .hasSize(1);
    }

    @Test
    @SuppressWarnings("unchecked")
    void anUnknownFontOrColourIsTheDefault() throws Exception {
        List<String> shown = texts(
                render(Map.of("fullName", "Ila"), text(rect(50, 700, 400, 30), "font", "comic-sans", "color", "red")));
        assertThat(shown).containsExactly("text 'Ila' #2e2a7a");
    }
}
