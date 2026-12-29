package com.mallakhamb.modules.competition.web;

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

/** {@code contract/competitionrequests.json} (tools/node/contract/competitionrequests.js): the public form and the decisions. */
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
            "COMPETITION_REQUEST_EMAILS=owner1@x.test, owner2@x.test",
            "FRONTEND_URL=https://app.twinrun.test/",
            // Node never builds this collection's indexes (K168), and one frozen instant's requests list in index order
            "mallakhamb.mongo.reconcile-indexes=false",
            "JWT_SECRET=" + LoginContractTestBase.TWIN_JWT_SECRET,
            "CSRF_SECRET=" + LoginContractTestBase.TWIN_CSRF_SECRET
        })
@Import(LoginContractTestBase.FrozenClock.class)
class CompetitionRequestsContractHttpTest extends StepsContractTestBase {

    private static final int PORT = 27272;
    private static final List<String> COLLECTIONS =
            List.of("competitionrequests", "competitions", "admins", "e2e_outbox", "emailsendlogs");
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

    @Override
    protected List<String> unorderedDocs() {
        return List.of("e2e_outbox", "emailsendlogs");
    }

    @Test
    void javaTakesAndDecidesRequestsAsNode() throws Exception {
        assumeTrue(mongod != null, "no mongod binary (set TWINRUN_MONGOD)");
        replaySteps("competitionrequests.json", COLLECTIONS);
    }
}
