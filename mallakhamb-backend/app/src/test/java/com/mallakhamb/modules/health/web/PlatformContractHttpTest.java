package com.mallakhamb.modules.health.web;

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

/** {@code contract/platform.json} (tools/node/contract/platform.js): the CSRF token and the health probes. */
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
@Import({LoginContractTestBase.FrozenClock.class, PlatformContractHttpTest.SteadyMemory.class})
class PlatformContractHttpTest extends StepsContractTestBase {

    private static final int PORT = 27216;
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

    @Test
    void javaAnswersProbesAsNode() throws Exception {
        assumeTrue(mongod != null, "no mongod binary (set TWINRUN_MONGOD)");
        replaySteps("platform.json", COLLECTIONS);
    }

    /** The memory status depends on the machine (a full gate's JVMs and mongods can push it over 95%): pinned healthy, as Node was. */
    @org.springframework.boot.test.context.TestConfiguration
    static class SteadyMemory {
        @org.springframework.context.annotation.Bean
        @org.springframework.context.annotation.Primary
        MemoryCheck steadyMemory() {
            return new MemoryCheck() {
                @Override
                public java.util.Map<String, Object> report() {
                    return java.util.Map.of("status", "healthy");
                }
            };
        }
    }
}
