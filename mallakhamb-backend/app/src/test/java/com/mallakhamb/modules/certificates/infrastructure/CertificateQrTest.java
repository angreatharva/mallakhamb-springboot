package com.mallakhamb.modules.certificates.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;

import com.google.zxing.BinaryBitmap;
import com.google.zxing.MultiFormatReader;
import com.google.zxing.RGBLuminanceSource;
import com.google.zxing.common.HybridBinarizer;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;

/** certificate.service.js {@code qrPng}: the image is as wide as asked, has its quiet zone, and reads back as the link. */
class CertificateQrTest {

    private final CertificateQr qr = new CertificateQr();

    private static String decode(BufferedImage image) throws Exception {
        int[] pixels = image.getRGB(0, 0, image.getWidth(), image.getHeight(), null, 0, image.getWidth());
        return new MultiFormatReader()
                .decode(new BinaryBitmap(
                        new HybridBinarizer(new RGBLuminanceSource(image.getWidth(), image.getHeight(), pixels))))
                .getText();
    }

    @Test
    void theImageReadsBackAsTheLinkAndKeepsItsQuietZone() throws Exception {
        String url = "https://app.twinrun.test/certificates?c=lbrd26";
        BufferedImage image = ImageIO.read(new ByteArrayInputStream(qr.png(url, 2, 1024)));
        assertThat(image.getWidth()).isEqualTo(1024);
        assertThat(image.getHeight()).isEqualTo(1024);
        assertThat(decode(image)).isEqualTo(url);
        for (int i = 0; i < 20; i++) { // two modules of white all round
            assertThat(image.getRGB(i, i) & 0xFFFFFF).isEqualTo(0xFFFFFF);
        }
    }

    @Test
    void aNarrowerWidthThanTheCodeNeedsFallsBackToFourPixelsAModule() {
        BufferedImage image = qr.image("https://app.twinrun.test/certificates?c=lbrd26", 1, 10);
        assertThat(image.getWidth()).isGreaterThan(10);
        assertThat(image.getWidth() % 4).isZero();
    }
}
