package com.mallakhamb.modules.certificates.web;

import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.mallakhamb.modules.identity.web.LoginContractTestBase;
import com.mallakhamb.modules.identity.web.StepsContractTestBase;
import com.mallakhamb.testing.PrivateMongod;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * {@code contract/certdryrun.json} (tools/node/contract/certdryrun.js): CERTIFICATES_MODE=dry-run: issue now marks certificates dry-run, hidden from the public page and the coach, shown to the admin; reset takes them away.
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "NODE_ENV=production",
            "CORS_ORIGINS=https://app.twinrun.test",
            "CLIENT_URL=https://app.twinrun.test",
            "FRONTEND_URL=https://app.twinrun.test",
            "CSRF_ENABLED=true",
            "RATE_LIMIT_ENABLED=false",
            "ACCOUNT_RATE_LIMIT_ENABLED=false",
            "EMAIL_PROVIDER=none",
            "JWT_SECRET=" + LoginContractTestBase.TWIN_JWT_SECRET,
            "CSRF_SECRET=" + LoginContractTestBase.TWIN_CSRF_SECRET,
            "mallakhamb.mongo.reconcile-indexes=true",
            "mallakhamb.certificates.heartbeat=false",
            "CERTIFICATES_MODE=dry-run"
        })
@Import(LoginContractTestBase.FrozenClock.class)
class CertDryRunContractHttpTest extends StepsContractTestBase {

    private static final int PORT = 27234;
    private static final List<String> COLLECTIONS =
            List.of("certificatemeets", "certificateissues", "certificateemails", "auditlogs");
    private static PrivateMongod mongod;

    @DynamicPropertySource
    static void mongo(DynamicPropertyRegistry registry) throws Exception {
        if (PrivateMongod.binary() != null && mongod == null) {
            mongod = PrivateMongod.start(PORT);
        }
        registry.add("MONGODB_URI", () -> mongod == null ? "mongodb://127.0.0.1:1/" + DB : mongod.uri(DB));
    }

    @Override
    protected List<String> unorderedDocs() {
        return List.of("auditlogs");
    }

    @Override
    protected boolean maskPdfs() {
        return true;
    }

    @Override
    protected String mongoUri() {
        return mongod.uri(DB);
    }

    @Override
    protected void compareBinary(String name, byte[] node, byte[] java) throws Exception {
        CertBinaries.assertSame(name, node, java);
    }

    @Test
    void javaIssuesDryRunCertificatesAsNode() throws Exception {
        assumeTrue(mongod != null, "no mongod binary (set TWINRUN_MONGOD)");
        replaySteps("certdryrun.json", COLLECTIONS);
    }
}
