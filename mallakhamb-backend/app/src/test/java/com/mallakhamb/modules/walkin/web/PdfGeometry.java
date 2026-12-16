package com.mallakhamb.modules.walkin.web;

import java.awt.geom.Point2D;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.contentstream.PDFGraphicsStreamEngine;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.graphics.image.PDImage;
import org.apache.pdfbox.util.Matrix;
import org.apache.pdfbox.util.Vector;

/**
 * What a PDF page draws, as lines of text in device space (points, origin bottom-left, two decimals): each filled or
 * stroked path with its colour (and width), and each glyph with its font, size and place. Two PDFs with the same
 * lines look the same, whatever their bytes (W7b: layout parity with pdfkit, 01-AUDIT).
 */
final class PdfGeometry extends PDFGraphicsStreamEngine {

    private final List<String> out = new ArrayList<>();
    private final StringBuilder path = new StringBuilder();

    private PdfGeometry(PDPage page) {
        super(page);
    }

    static List<List<String>> of(byte[] pdf) throws IOException {
        List<List<String>> pages = new ArrayList<>();
        try (PDDocument doc = Loader.loadPDF(pdf)) {
            for (PDPage page : doc.getPages()) {
                PdfGeometry g = new PdfGeometry(page);
                g.out.add("page " + n(page.getMediaBox().getWidth()) + " "
                        + n(page.getMediaBox().getHeight()));
                g.processPage(page);
                pages.add(g.out);
            }
        }
        return pages;
    }

    private static String n(double v) {
        String s = String.format(Locale.ROOT, "%.2f", v);
        return s.equals("-0.00") ? "0.00" : s;
    }

    private static String p(Point2D q) {
        return n(q.getX()) + "," + n(q.getY());
    }

    @Override
    public void appendRectangle(Point2D p0, Point2D p1, Point2D p2, Point2D p3) {
        double x0 = Math.min(Math.min(p0.getX(), p1.getX()), Math.min(p2.getX(), p3.getX()));
        double x1 = Math.max(Math.max(p0.getX(), p1.getX()), Math.max(p2.getX(), p3.getX()));
        double y0 = Math.min(Math.min(p0.getY(), p1.getY()), Math.min(p2.getY(), p3.getY()));
        double y1 = Math.max(Math.max(p0.getY(), p1.getY()), Math.max(p2.getY(), p3.getY()));
        path.append(" rect ")
                .append(n(x0))
                .append(',')
                .append(n(y0))
                .append(' ')
                .append(n(x1 - x0))
                .append('x')
                .append(n(y1 - y0));
    }

    @Override
    public void moveTo(float x, float y) {
        path.append(" M ").append(p(new Point2D.Float(x, y)));
    }

    @Override
    public void lineTo(float x, float y) {
        path.append(" L ").append(p(new Point2D.Float(x, y)));
    }

    @Override
    public void curveTo(float x1, float y1, float x2, float y2, float x3, float y3) {
        path.append(" C ").append(p(new Point2D.Float(x3, y3)));
    }

    @Override
    public Point2D getCurrentPoint() {
        return new Point2D.Float(0, 0);
    }

    @Override
    public void closePath() {
        path.append(" Z");
    }

    @Override
    public void endPath() {
        path.setLength(0);
    }

    @Override
    public void strokePath() throws IOException {
        var gs = getGraphicsState();
        out.add("stroke " + Integer.toHexString(gs.getStrokingColor().toRGB()) + " w"
                + n(gs.getLineWidth() * gs.getCurrentTransformationMatrix().getScalingFactorX()) + path);
        path.setLength(0);
    }

    @Override
    public void fillPath(int windingRule) throws IOException {
        out.add("fill "
                + Integer.toHexString(getGraphicsState().getNonStrokingColor().toRGB()) + path);
        path.setLength(0);
    }

    @Override
    public void fillAndStrokePath(int windingRule) throws IOException {
        fillPath(windingRule);
    }

    @Override
    public void clip(int windingRule) {}

    @Override
    public void drawImage(PDImage image) {
        out.add("image");
    }

    @Override
    public void shadingFill(COSName name) {
        out.add("shading " + name.getName());
    }

    @Override
    protected void showGlyph(Matrix trm, PDFont font, int code, Vector displacement) throws IOException {
        out.add("glyph " + font.getName() + " " + n(trm.getScalingFactorX()) + " "
                + Integer.toHexString(getGraphicsState().getNonStrokingColor().toRGB()) + " "
                + n(trm.getTranslateX()) + "," + n(trm.getTranslateY()) + " " + font.toUnicode(code));
    }
}
