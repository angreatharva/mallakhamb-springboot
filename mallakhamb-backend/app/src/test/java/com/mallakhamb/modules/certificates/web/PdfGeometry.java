package com.mallakhamb.modules.certificates.web;

import static org.assertj.core.api.Assertions.assertThat;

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
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.graphics.image.PDImage;
import org.apache.pdfbox.util.Matrix;
import org.apache.pdfbox.util.Vector;

/**
 * What a PDF shows, as rows: each page's size, every run of text with its place, size and colour, every stroked line and
 * box and curve with its place and width, every image with its pixel size and place. Two PDFs with the same rows look
 * the same, whatever their bytes (pdf-lib and fontkit against PDFBox write the same page differently). The numbers are
 * compared within {@link #TOLERANCE} points: pdf-lib writes a double's decimals, PDFBox a float's, and both are read
 * back as floats.
 */
public final class PdfGeometry {

    /** Points: far under what the eye (or a printer at 600 dpi, 0.04 pt a pixel) tells apart. */
    public static final double TOLERANCE = 0.05;

    /** One thing on a page: what it is (and its text, colour) and its numbers. */
    public record Row(String what, double[] numbers) {
        @Override
        public String toString() {
            StringBuilder s = new StringBuilder(what);
            for (double n : numbers) {
                s.append(String.format(Locale.ROOT, " %.3f", n));
            }
            return s.toString();
        }
    }

    private PdfGeometry() {}

    public static List<Row> of(byte[] pdf) throws IOException {
        List<Row> rows = new ArrayList<>();
        try (PDDocument doc = Loader.loadPDF(pdf)) {
            int n = 0;
            for (PDPage page : doc.getPages()) {
                PDRectangle box = page.getCropBox();
                rows.add(new Row(
                        "page " + ++n + " rotated " + page.getRotation(),
                        new double[] {box.getWidth(), box.getHeight()}));
                new Engine(page, rows).processPage(page);
            }
        }
        return rows;
    }

    /** The rows of the two PDFs are the same rows, numbers within {@link #TOLERANCE}. */
    public static void assertSame(String name, byte[] node, byte[] java) throws IOException {
        List<Row> expected = of(node);
        List<Row> actual = of(java);
        assertThat(actual)
                .as(name + " (rows: Java, then Node)\n" + actual + "\n" + expected)
                .hasSameSizeAs(expected);
        for (int i = 0; i < expected.size(); i++) {
            Row e = expected.get(i);
            Row a = actual.get(i);
            assertThat(a.what()).as(name + " row " + i + ": " + e + " | " + a).isEqualTo(e.what());
            assertThat(a.numbers().length).as(name + " row " + i).isEqualTo(e.numbers().length);
            for (int k = 0; k < e.numbers().length; k++) {
                assertThat(a.numbers()[k])
                        .as(name + " row " + i + " number " + k + ": Node " + e + ", Java " + a)
                        .isCloseTo(e.numbers()[k], org.assertj.core.data.Offset.offset(TOLERANCE));
            }
        }
    }

    private static final class Engine extends PDFGraphicsStreamEngine {
        private final List<Row> rows;
        private final List<Point2D> path = new ArrayList<>();
        private boolean curved;
        private int shows;
        private int lastShow = -1;
        private StringBuilder run;
        private double[] runAt;
        private String runInk;

        Engine(PDPage page, List<Row> rows) {
            super(page);
            this.rows = rows;
        }

        // ---- text: a run is the glyphs of one show operator ---------------------------------------------------------

        @Override
        protected void showText(byte[] string) throws IOException {
            shows++;
            super.showText(string);
            flushRun();
        }

        @Override
        protected void showGlyph(Matrix m, PDFont font, int code, Vector displacement) throws IOException {
            String unicode = font.toUnicode(code);
            if (lastShow != shows || run == null) {
                flushRun();
                lastShow = shows;
                run = new StringBuilder();
                float size = (float) Math.hypot(m.getValue(1, 0), m.getValue(1, 1));
                runAt = new double[] {m.getTranslateX(), m.getTranslateY(), size};
                runInk = rgb(getGraphicsState().getNonStrokingColor().toRGB());
            }
            run.append(unicode == null ? "?" : unicode);
            super.showGlyph(m, font, code, displacement);
        }

        private void flushRun() {
            if (run != null && run.length() > 0) {
                rows.add(new Row("text '" + run + "' " + runInk, runAt));
            }
            run = null;
        }

        private static String rgb(int packed) {
            return String.format(Locale.ROOT, "#%06x", packed & 0xffffff);
        }

        // ---- paths: what is stroked ---------------------------------------------------------------------------------

        @Override
        public void appendRectangle(Point2D p0, Point2D p1, Point2D p2, Point2D p3) {
            path.clear();
            curved = false;
            path.add(new Point2D.Double(
                    Math.min(Math.min(p0.getX(), p1.getX()), Math.min(p2.getX(), p3.getX())),
                    Math.min(Math.min(p0.getY(), p1.getY()), Math.min(p2.getY(), p3.getY()))));
            path.add(new Point2D.Double(
                    Math.max(Math.max(p0.getX(), p1.getX()), Math.max(p2.getX(), p3.getX())),
                    Math.max(Math.max(p0.getY(), p1.getY()), Math.max(p2.getY(), p3.getY()))));
            boxPath = true;
        }

        private boolean boxPath;

        @Override
        public void moveTo(float x, float y) {
            if (moved) {
                path.remove(path.size() - 1); // pdf-lib writes "x y m" twice before a line: one start
            }
            path.add(new Point2D.Float(x, y));
            moved = true;
        }

        private boolean moved;

        @Override
        public void lineTo(float x, float y) {
            moved = false;
            path.add(new Point2D.Float(x, y));
        }

        @Override
        public void curveTo(float x1, float y1, float x2, float y2, float x3, float y3) {
            curved = true;
            moved = false;
            path.add(new Point2D.Float(x1, y1));
            path.add(new Point2D.Float(x2, y2));
            path.add(new Point2D.Float(x3, y3));
        }

        @Override
        public Point2D getCurrentPoint() {
            return path.isEmpty() ? new Point2D.Float() : path.get(path.size() - 1);
        }

        @Override
        public void closePath() {}

        @Override
        public void endPath() {
            moved = false;
            path.clear();
            curved = false;
            boxPath = false;
        }

        @Override
        public void clip(int windingRule) {}

        @Override
        public void strokePath() throws IOException {
            if (!path.isEmpty()) {
                double width = getGraphicsState().getLineWidth();
                String ink = rgb(getGraphicsState().getStrokingColor().toRGB());
                double minX = Double.MAX_VALUE;
                double minY = Double.MAX_VALUE;
                double maxX = -Double.MAX_VALUE;
                double maxY = -Double.MAX_VALUE;
                for (Point2D p : path) {
                    minX = Math.min(minX, p.getX());
                    minY = Math.min(minY, p.getY());
                    maxX = Math.max(maxX, p.getX());
                    maxY = Math.max(maxY, p.getY());
                }
                if (curved) {
                    rows.add(new Row("curve " + ink, new double[] {minX, minY, maxX, maxY}));
                } else if (boxPath || (path.size() > 2 && maxX - minX > 0.001 && maxY - minY > 0.001)) {
                    // a rectangle, however it is written (re, or four lines and a close): its box
                    rows.add(new Row("box " + ink, new double[] {minX, minY, maxX, maxY, width}));
                } else if (path.size() > 2) {
                    // a straight horizontal or vertical stroke, drawn with a point more or less: its ends
                    rows.add(new Row("line " + ink, new double[] {minX, minY, maxX, maxY, width}));
                } else {
                    Point2D a = path.get(0);
                    Point2D b = path.get(path.size() - 1);
                    rows.add(new Row("line " + ink, new double[] {a.getX(), a.getY(), b.getX(), b.getY(), width}));
                }
            }
            endPath();
        }

        @Override
        public void fillPath(int windingRule) {
            endPath();
        }

        @Override
        public void fillAndStrokePath(int windingRule) throws IOException {
            strokePath();
        }

        @Override
        public void shadingFill(COSName shadingName) {}

        @Override
        public void drawImage(PDImage image) throws IOException {
            Matrix ctm = getGraphicsState().getCurrentTransformationMatrix();
            rows.add(new Row("image " + image.getWidth() + "x" + image.getHeight(), new double[] {
                ctm.getTranslateX(), ctm.getTranslateY(), ctm.getScalingFactorX(), ctm.getScalingFactorY()
            }));
        }
    }
}
