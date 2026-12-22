package com.mallakhamb.modules.scoring.web;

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

/** {@code contract/scorelocks.json} (tools/node/contract/scorelocks.js): the sheet and athlete unlocks, the edit restores and the category lock. */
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
            "JWT_SECRET=" + LoginContractTestBase.TWIN_JWT_SECRET,
            "CSRF_SECRET=" + LoginContractTestBase.TWIN_CSRF_SECRET,
            // the query plans (and so the order of an unsorted read) follow Node's indexes
            "mallakhamb.mongo.reconcile-indexes=true"
        })
@Import(LoginContractTestBase.FrozenClock.class)
class ScoreLocksContractHttpTest extends StepsContractTestBase {

    private static final int PORT = 27202;
    private static final List<String> COLLECTIONS = List.of("scores", "qualifications", "auditlogs");
    private static PrivateMongod mongod;
    private static final int SOCKET_PORT = freePort();

    @DynamicPropertySource
    static void mongo(DynamicPropertyRegistry registry) throws Exception {
        if (PrivateMongod.binary() != null && mongod == null) {
            mongod = PrivateMongod.start(PORT);
        }
        registry.add("MONGODB_URI", () -> mongod == null ? "mongodb://127.0.0.1:1/" + DB : mongod.uri(DB));
        registry.add("SOCKET_PORT", () -> SOCKET_PORT);
    }

    @Override
    protected String mongoUri() {
        return mongod.uri(DB);
    }

    @Test
    void javaLocksScoresAsNode() throws Exception {
        assumeTrue(mongod != null, "no mongod binary (set TWINRUN_MONGOD)");
        replaySteps("scorelocks.json", COLLECTIONS);
    }
}
