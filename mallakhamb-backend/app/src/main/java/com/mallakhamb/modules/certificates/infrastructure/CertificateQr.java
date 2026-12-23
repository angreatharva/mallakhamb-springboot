package com.mallakhamb.modules.certificates.infrastructure;

import com.google.zxing.WriterException;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;
import com.google.zxing.qrcode.encoder.ByteMatrix;
import com.google.zxing.qrcode.encoder.Encoder;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import javax.imageio.ImageIO;
import org.springframework.stereotype.Component;

/**
 * The {@code qrcode} package's {@code toBuffer(url, { type: 'png', errorCorrectionLevel: 'M', margin, width })}: the
 * module matrix (ZXing's encoder, level M) drawn the way qrcode's renderer draws it, scale, margin and rounding
 * included, so the image has the same pixels; the PNG bytes are another library's.
 */
@Component
public class CertificateQr {

    /** The image as a bitmap: dark modules black on white. */
    public BufferedImage image(String text, int margin, int width) {
        ByteMatrix m;
        try {
            m = Encoder.encode(text, ErrorCorrectionLevel.M).getMatrix();
        } catch (WriterException e) {
            throw new IllegalStateException(e);
        }
        int size = m.getWidth();
        // utils.js getScale / getImageWidth / qrToImageData, the same double arithmetic
        double scale = width >= 21 && width >= size + margin * 2 ? (double) width / (size + margin * 2) : 4;
        int symbolSize = (int) Math.floor((size + margin * 2) * scale);
        double scaledMargin = margin * scale;
        BufferedImage img = new BufferedImage(symbolSize, symbolSize, BufferedImage.TYPE_INT_RGB);
        for (int i = 0; i < symbolSize; i++) {
            for (int j = 0; j < symbolSize; j++) {
                int rgb = 0xFFFFFF;
                if (i >= scaledMargin
                        && j >= scaledMargin
                        && i < symbolSize - scaledMargin
                        && j < symbolSize - scaledMargin) {
                    int iSrc = (int) Math.floor((i - scaledMargin) / scale);
                    int jSrc = (int) Math.floor((j - scaledMargin) / scale);
                    rgb = m.get(jSrc, iSrc) == 1 ? 0x000000 : 0xFFFFFF;
                }
                img.setRGB(j, i, rgb);
            }
        }
        return img;
    }

    /** {@code QRCode.toBuffer(...)}: the PNG. */
    public byte[] png(String text, int margin, int width) {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ImageIO.write(image(text, margin, width), "png", out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
