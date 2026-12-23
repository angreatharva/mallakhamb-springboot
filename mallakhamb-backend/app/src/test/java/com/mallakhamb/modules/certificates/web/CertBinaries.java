package com.mallakhamb.modules.certificates.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import javax.imageio.ImageIO;

/**
 * What the certificate oracles' binary replies are compared by: a PDF by what it shows ({@link PdfGeometry}), a ZIP by
 * its entry names in order and each entry's PDF the same way, a PNG by its pixels (the QR: the same modules at the same
 * scale; the PNG bytes are another library's).
 */
final class CertBinaries {

    private CertBinaries() {}

    static void assertSame(String name, byte[] node, byte[] java) throws IOException {
        if (node.length > 1 && node[0] == 'P' && node[1] == 'K') {
            zip(name, node, java);
        } else if (node.length > 3 && node[1] == 'P' && node[2] == 'N' && node[3] == 'G') {
            png(name, node, java);
        } else {
            PdfGeometry.assertSame(name, node, java);
        }
    }

    private static List<String> names(byte[] zip, List<byte[]> pdfs) throws IOException {
        List<String> names = new ArrayList<>();
        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(zip))) {
            for (ZipEntry e = in.getNextEntry(); e != null; e = in.getNextEntry()) {
                names.add(e.getName());
                pdfs.add(in.readAllBytes());
            }
        }
        return names;
    }

    private static void zip(String name, byte[] node, byte[] java) throws IOException {
        List<byte[]> expected = new ArrayList<>();
        List<byte[]> actual = new ArrayList<>();
        assertThat(names(java, actual)).as(name + " ZIP entries").isEqualTo(names(node, expected));
        for (int i = 0; i < expected.size(); i++) {
            PdfGeometry.assertSame(name + " entry " + i, expected.get(i), actual.get(i));
        }
    }

    private static void png(String name, byte[] node, byte[] java) throws IOException {
        BufferedImage expected = ImageIO.read(new ByteArrayInputStream(node));
        BufferedImage actual = ImageIO.read(new ByteArrayInputStream(java));
        assertThat(actual.getWidth()).as(name + " width").isEqualTo(expected.getWidth());
        assertThat(actual.getHeight()).as(name + " height").isEqualTo(expected.getHeight());
        int different = 0;
        for (int y = 0; y < expected.getHeight(); y++) {
            for (int x = 0; x < expected.getWidth(); x++) {
                if ((expected.getRGB(x, y) & 0xFFFFFF) != (actual.getRGB(x, y) & 0xFFFFFF)) {
                    different++;
                }
            }
        }
        assertThat(different).as(name + " pixels that differ").isZero();
    }
}
