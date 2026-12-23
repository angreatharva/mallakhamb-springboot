package com.mallakhamb.modules.certificates.infrastructure;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.Objects;
import org.apache.fontbox.afm.AFMParser;
import org.apache.fontbox.afm.FontMetrics;
import org.apache.fontbox.afm.KernPair;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.pdmodel.font.encoding.WinAnsiEncoding;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.springframework.stereotype.Component;

/**
 * certificate.service.js {@code posterPdf}: the A4 poster with the meet's QR (pdf-lib, Helvetica). Text is centred on
 * pdf-lib's width of it, which counts the AFM's kerning pairs; the text itself is drawn without them, as pdf-lib does.
 */
@Component
public class CertificatePoster {

    private static final float WIDTH = 595.28f;
    private static final float HEIGHT = 841.89f;
    private static final float[] INK = {0.13f, 0.12f, 0.35f};

    /** One line: its font and the metrics that measure it. */
    private record Face(PDFont font, FontMetrics afm) {
        /** pdf-lib {@code widthOfTextAtSize}: glyph widths plus the AFM's kerning for each pair. */
        double width(String text, double size) {
            double total = 0;
            for (int i = 0; i < text.length(); i++) {
                String name = WinAnsiEncoding.INSTANCE.getName(text.charAt(i));
                total += afm.getCharacterWidth(name);
                if (i + 1 < text.length()) {
                    String next = WinAnsiEncoding.INSTANCE.getName(text.charAt(i + 1));
                    for (KernPair k : afm.getKernPairs()) {
                        if (k.getFirstKernCharacter().equals(name)
                                && k.getSecondKernCharacter().equals(next)) {
                            total += k.getX();
                            break;
                        }
                    }
                }
            }
            return total * (size / 1000);
        }
    }

    /** {@code posterPdf}: the poster as PDF bytes. */
    public byte[] poster(String meetName, String url, BufferedImage qr) {
        try (PDDocument doc = new PDDocument()) {
            PDPage page = new PDPage(new PDRectangle(WIDTH, HEIGHT));
            doc.addPage(page);
            Face bold = face(Standard14Fonts.FontName.HELVETICA_BOLD);
            Face regular = face(Standard14Fonts.FontName.HELVETICA);
            PDImageXObject image = LosslessFactory.createFromImage(doc, qr);
            try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                centre(cs, "Participation Certificates", 760, 34, bold);
                centre(cs, meetName, 722, 18, regular);
                float side = 380;
                cs.drawImage(image, (WIDTH - side) / 2, 300, side, side);
                centre(cs, "Scan to view and download your certificate", 260, 20, bold);
                centre(cs, "Pick your team, then your name.", 232, 15, regular);
                centre(cs, url.replaceFirst("^https?://", ""), 190, 13, regular);
                centre(cs, "Certificates appear as scores are published.", 120, 12, regular);
            }
            doc.getDocumentInformation().setTitle("Certificates QR - " + meetName);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.save(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The AFM with its kerning (PDFBox's own copy of the standard fonts' metrics leaves the kerning out). */
    private static Face face(Standard14Fonts.FontName name) throws IOException {
        try (InputStream in =
                PDType1Font.class.getResourceAsStream("/org/apache/pdfbox/resources/afm/" + name.getName() + ".afm")) {
            return new Face(new PDType1Font(name), new AFMParser(Objects.requireNonNull(in)).parse(false));
        }
    }

    private static void centre(PDPageContentStream cs, String text, float y, int size, Face face) throws IOException {
        StringBuilder clean = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            clean.append(c >= 0x20 && c <= 0x7e ? c : ' '); // [^\x20-\x7E] per UTF-16 unit
        }
        String line = clean.toString();
        int s = size;
        while (s > 10 && face.width(line, s) > 520) {
            s -= 1;
        }
        cs.beginText();
        cs.setFont(face.font(), s);
        cs.setNonStrokingColor(INK[0], INK[1], INK[2]);
        cs.newLineAtOffset((float) ((WIDTH - face.width(line, s)) / 2), y);
        cs.showText(line);
        cs.endText();
    }
}
