package com.mallakhamb.platform.metrics;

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

/** {@code contract/metrics.json} (tools/node/contract/metrics.js): the token check, then what a scrape counts. */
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
            "METRICS_TOKEN=metrics-one,metrics-two",
            "RAZORPAY_WEBHOOK_SECRET=twinrun-only-not-a-secret-webhook",
            "JWT_SECRET=" + LoginContractTestBase.TWIN_JWT_SECRET,
            "CSRF_SECRET=" + LoginContractTestBase.TWIN_CSRF_SECRET,
            // the query plans (and so the order of an unsorted read) follow Node's indexes
            "mallakhamb.mongo.reconcile-indexes=true"
        })
@Import({LoginContractTestBase.FrozenClock.class, MetricsContractHttpTest.SteadyMemory.class})
class MetricsContractHttpTest extends StepsContractTestBase {

    private static final int PORT = 27262;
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
    void javaAnswersScrapesAsNode() throws Exception {
        assumeTrue(mongod != null, "no mongod binary (set TWINRUN_MONGOD)");
        replaySteps("metrics.json", List.of("scores"));
    }

    /** /api/health's memory status depends on the machine (a full gate can fill it): pinned, as PlatformContractHttpTest. */
    @org.springframework.boot.test.context.TestConfiguration
    static class SteadyMemory {
        @org.springframework.context.annotation.Bean
        @org.springframework.context.annotation.Primary
        com.mallakhamb.modules.health.web.MemoryCheck steadyMemory() {
            return new com.mallakhamb.modules.health.web.MemoryCheck() {
                @Override
                public java.util.Map<String, Object> report() {
                    return java.util.Map.of("status", "healthy");
                }
            };
        }
    }
}
