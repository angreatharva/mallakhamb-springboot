package com.mallakhamb.modules.walkin.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.decoder.Decoder;
import com.mallakhamb.modules.identity.web.LoginContractTestBase;
import com.mallakhamb.modules.identity.web.StepsContractTestBase;
import com.mallakhamb.testing.PrivateMongod;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** {@code contract/walkinpdf.json} (tools/node/contract/walkinpdf.js): the printable form, compared by layout (PdfGeometry). */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "NODE_ENV=production",
            "CORS_ORIGINS=https://app.twinrun.test",
            "CLIENT_URL=https://app.twinrun.test",
            "CSRF_ENABLED=true",
            "RATE_LIMIT_ENABLED=false",
            "ACCOUNT_RATE_LIMIT_ENABLED=false",
            "EMAIL_PROVIDER=none",
            "COACH_PAPER_FORM_ENABLED=true",
            "JWT_SECRET=" + LoginContractTestBase.TWIN_JWT_SECRET,
            "CSRF_SECRET=" + LoginContractTestBase.TWIN_CSRF_SECRET,
            // the query plans (and so the order of an unsorted read) follow Node's indexes
            "mallakhamb.mongo.reconcile-indexes=true"
        })
@Import(LoginContractTestBase.FrozenClock.class)
class WalkInPdfContractHttpTest extends StepsContractTestBase {

    private static final int PORT = 27188;
    private static final List<String> COLLECTIONS = List.of();
    private static PrivateMongod mongod;

    @DynamicPropertySource
    static void mongo(DynamicPropertyRegistry registry) throws Exception {
        if (PrivateMongod.binary() != null && mongod == null) {
            mongod = PrivateMongod.start(PORT);
        }
        registry.add("MONGODB_URI", () -> mongod == null ? "mongodb://127.0.0.1:1/" + DB : mongod.uri(DB));
    }

    @Override
    protected String mongoUri() {
        return mongod.uri(DB);
    }

    private static final Pattern NUMBER = Pattern.compile("-?\\d+\\.\\d+");

    private static final Pattern MODULE = Pattern.compile("fill 0 rect (-?[\\d.]+),(-?[\\d.]+) ([\\d.]+)x[\\d.]+");

    /**
     * pdfkit and PDFBox write numbers to different precision: a place may differ by 0.02 pt, nothing else may. The QR
     * codes are compared by what they say, where they sit and their module size and count, not module by module:
     * qrcode and ZXing segment the text and choose the mask differently, and the OCR only reads the payload.
     */
    @Override
    protected void compareBinary(String name, byte[] node, byte[] java) throws Exception {
        List<List<String>> want = PdfGeometry.of(node);
        List<List<String>> got = PdfGeometry.of(java);
        assertThat(got).as(name + " pages").hasSameSizeAs(want);
        for (int p = 0; p < want.size(); p++) {
            String at = name + " page " + (p + 1);
            List<String> w = new ArrayList<>(want.get(p));
            List<String> g = new ArrayList<>(got.get(p));
            String wq = qr(w);
            String gq = qr(g);
            assertThat(close(gq, wq))
                    .as(at + " QR: Node " + wq + " / Java " + gq)
                    .isTrue();
            for (int i = 0; i < Math.min(w.size(), g.size()); i++) {
                assertThat(close(w.get(i), g.get(i)))
                        .as(at + " line " + (i + 1) + ": Node " + w.get(i) + " / Java " + g.get(i))
                        .isTrue();
            }
            assertThat(g).as(at + " length").hasSameSizeAs(w);
        }
    }

    /** Takes the QR's module squares (black, smaller than 5 pt) out of {@code lines}: "text level count x,y module". */
    private static String qr(List<String> lines) throws Exception {
        List<double[]> modules = new ArrayList<>();
        for (Iterator<String> it = lines.iterator(); it.hasNext(); ) {
            Matcher m = MODULE.matcher(it.next());
            if (m.matches() && Double.parseDouble(m.group(3)) < 5) {
                modules.add(new double[] {
                    Double.parseDouble(m.group(1)), Double.parseDouble(m.group(2)), Double.parseDouble(m.group(3))
                });
                it.remove();
            }
        }
        double size = modules.get(0)[2] - 0.05; // drawn 0.05 pt larger than the module, to close the seams
        double left = modules.stream().mapToDouble(m -> m[0]).min().orElseThrow();
        double top = modules.stream().mapToDouble(m -> m[1]).max().orElseThrow();
        int count = (int) Math.round(
                        (top - modules.stream().mapToDouble(m -> m[1]).min().orElseThrow()) / size)
                + 1;
        BitMatrix bits = new BitMatrix(count);
        for (double[] m : modules) {
            bits.set((int) Math.round((m[0] - left) / size), (int) Math.round((top - m[1]) / size));
        }
        var decoded = new Decoder().decode(bits);
        return decoded.getText() + " " + decoded.getECLevel() + " " + count + " "
                + String.format(Locale.ROOT, "%.2f,%.2f %.2f", left, top, size);
    }

    private static boolean close(String a, String b) {
        if (!NUMBER.matcher(a).replaceAll("#").equals(NUMBER.matcher(b).replaceAll("#"))) {
            return false;
        }
        Matcher x = NUMBER.matcher(a);
        Matcher y = NUMBER.matcher(b);
        while (x.find() && y.find()) {
            if (Math.abs(Double.parseDouble(x.group()) - Double.parseDouble(y.group())) > 0.02) {
                return false;
            }
        }
        return true;
    }

    @Test
    void javaDrawsTheFormAsNode() throws Exception {
        assumeTrue(mongod != null, "no mongod binary (set TWINRUN_MONGOD)");
        replaySteps("walkinpdf.json", COLLECTIONS);
    }
}
