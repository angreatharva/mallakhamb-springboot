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
 * {@code contract/certemaildry.json} (tools/node/contract/certemail.js): the Email coaches desk, CERTIFICATES_MODE live,
 * the e2e outbox: the status, a send cut short by the daily limit, Continue, Cancel, Retry, the refused address, who may
 * reach what and the validators. The heartbeat is off and the pause between mails is 0 (no timer races a replay).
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
            "EMAIL_CAPTURE=true",
            "JWT_SECRET=" + LoginContractTestBase.TWIN_JWT_SECRET,
            "CSRF_SECRET=" + LoginContractTestBase.TWIN_CSRF_SECRET,
            "mallakhamb.mongo.reconcile-indexes=true",
            "mallakhamb.certificates.heartbeat=false",
            "mallakhamb.certificates.email-gap-ms=0",
            "CERTIFICATES_MODE=dry-run",
            "CERTIFICATES_DRYRUN_TO=Dry.Run@x.test"
        })
@Import(LoginContractTestBase.FrozenClock.class)
class CertEmailDryContractHttpTest extends StepsContractTestBase {

    private static final int PORT = 27243;
    private static final List<String> COLLECTIONS = List.of(
            "certificateemails", "certificateissues", "emailsendlogs", "emailsettings", "e2e_outbox", "auditlogs");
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
        return List.of("auditlogs", "emailsendlogs");
    }

    @Override
    protected String mongoUri() {
        return mongod.uri(DB);
    }

    @Test
    void javaMailsTheTestAddressInDryRunAsNode() throws Exception {
        assumeTrue(mongod != null, "no mongod binary (set TWINRUN_MONGOD)");
        replaySteps("certemaildry.json", COLLECTIONS);
    }
}
