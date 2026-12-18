package com.mallakhamb.modules.results.web;

import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.mallakhamb.modules.identity.web.LoginContractTestBase;
import com.mallakhamb.modules.identity.web.StepsContractTestBase;
import com.mallakhamb.testing.PrivateMongod;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** {@code contract/tiebreak.json} (tools/node/contract/tiebreak.js): the lucky draws recorded and cleared. */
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
class TieBreakContractHttpTest extends StepsContractTestBase {

    private static final int PORT = 27212;
    private static final List<String> COLLECTIONS = List.of("tiebreakdraws", "qualifications");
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

    @Test
    void javaDrawsAsNode() throws Exception {
        assumeTrue(mongod != null, "no mongod binary (set TWINRUN_MONGOD)");
        replaySteps("tiebreak.json", COLLECTIONS);
    }

    @Override
    protected Map<String, List<String>> unorderedFields() {
        return Map.of(
                "tiebreakdraws",
                List.of("competition", "gender", "ageGroup", "competitionType", "apparatus", "groupKey"),
                "qualifications",
                List.of("competition", "competitionType", "gender", "ageGroup", "apparatus"));
    }
}
