package com.mallakhamb.modules.walkin.web;

import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.mallakhamb.modules.identity.web.LoginContractTestBase;
import com.mallakhamb.modules.identity.web.StepsContractTestBase;
import com.mallakhamb.testing.PrivateMongod;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** {@code contract/walkinocr.json} (tools/node/contract/walkinocr.js): the form reader's status, against OcrFake. */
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
            "OCR_URL=http://127.0.0.1:" + WalkInOcrContractHttpTest.FAKE_PORT + "//",
            "OCR_TOKEN=twinrun-only-ocr-token",
            "JWT_SECRET=" + LoginContractTestBase.TWIN_JWT_SECRET,
            "CSRF_SECRET=" + LoginContractTestBase.TWIN_CSRF_SECRET
        })
@Import(LoginContractTestBase.FrozenClock.class)
class WalkInOcrContractHttpTest extends StepsContractTestBase {

    private static final int PORT = 27187;
    private static final List<String> COLLECTIONS = List.of("e2e_ocr");
    static final int FAKE_PORT = 5161;
    private static PrivateMongod mongod;
    private static OcrFake fake;

    @DynamicPropertySource
    static void mongo(DynamicPropertyRegistry registry) throws Exception {
        if (PrivateMongod.binary() != null && mongod == null) {
            mongod = PrivateMongod.start(PORT);
            fake = new OcrFake(FAKE_PORT, mongod.uri(DB), DB);
        }
        registry.add("MONGODB_URI", () -> mongod == null ? "mongodb://127.0.0.1:1/" + DB : mongod.uri(DB));
    }

    @Override
    protected String mongoUri() {
        return mongod.uri(DB);
    }

    @AfterAll
    static void stopFake() {
        if (fake != null) {
            fake.close();
        }
    }

    @Test
    void javaReportsTheReaderAsNode() throws Exception {
        assumeTrue(mongod != null, "no mongod binary (set TWINRUN_MONGOD)");
        replaySteps("walkinocr.json", COLLECTIONS);
    }
}
