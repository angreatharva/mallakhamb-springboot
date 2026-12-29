package com.mallakhamb.modules.payment.web;

import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.mallakhamb.modules.identity.web.LoginContractTestBase;
import com.mallakhamb.modules.identity.web.StepsContractTestBase;
import com.mallakhamb.testing.PrivateMongod;
import com.mallakhamb.testing.RazorpayFake;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** {@code contract/saplayerpay.json} (tools/node/contract/saplayerpay.js): the Super Admin adding an athlete, free or paid (Razorpay through a local fake, RazorpayFake), and the webhook finishing a paid add. */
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
            "EMAIL_CAPTURE=true",
            "RAZORPAY_KEY_ID=rzp_test_twinrun",
            "RAZORPAY_KEY_SECRET=twinrun-only-not-a-secret-rzp",
            "RAZORPAY_WEBHOOK_SECRET=twinrun-only-webhook-secret",
            "mallakhamb.razorpay.host=http://127.0.0.1:" + SuperAdminPlayersContractHttpTest.FAKE_PORT,
            "JWT_SECRET=" + LoginContractTestBase.TWIN_JWT_SECRET,
            "CSRF_SECRET=" + LoginContractTestBase.TWIN_CSRF_SECRET,
            // the query plans (and so the order of an unsorted read) follow Node's indexes
            "mallakhamb.mongo.reconcile-indexes=true"
        })
@Import(LoginContractTestBase.FrozenClock.class)
class SuperAdminPlayersContractHttpTest extends StepsContractTestBase {

    private static final int PORT = 27199;
    private static final List<String> COLLECTIONS = List.of(
            "competitions",
            "players",
            "transactions",
            "playerpaymentorders",
            "e2e_razorpay",
            "e2e_outbox",
            "emailsendlogs");
    static final int FAKE_PORT = 5172;
    private static PrivateMongod mongod;
    private static RazorpayFake fake;

    @DynamicPropertySource
    static void mongo(DynamicPropertyRegistry registry) throws Exception {
        if (PrivateMongod.binary() != null && mongod == null) {
            mongod = PrivateMongod.startReplicaSet(PORT);
            fake = new RazorpayFake(FAKE_PORT, mongod.uri(DB), DB);
        }
        registry.add("MONGODB_URI", () -> mongod == null ? "mongodb://127.0.0.1:1/" + DB : mongod.uri(DB));
    }

    @Override
    protected List<String> unorderedDocs() {
        return List.of("emailsendlogs");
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
    void javaAddsPlayersAsNode() throws Exception {
        assumeTrue(mongod != null, "no mongod binary (set TWINRUN_MONGOD)");
        replaySteps("saplayerpay.json", COLLECTIONS);
    }
}
