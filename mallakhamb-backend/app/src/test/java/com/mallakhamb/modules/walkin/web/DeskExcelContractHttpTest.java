package com.mallakhamb.modules.walkin.web;

import static org.assertj.core.api.Assertions.assertThat;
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

/** {@code contract/deskexcel.json} (tools/node/contract/deskexcel.js): teams from one Excel sheet: preview, import and the report workbook (compared by XlsxGeometry). */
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
class DeskExcelContractHttpTest extends StepsContractTestBase {

    private static final int PORT = 27222;
    private static final List<String> COLLECTIONS =
            List.of("coaches", "teams", "competitions", "walkinregistrations", "players", "auditlogs");
    private static PrivateMongod mongod;

    @DynamicPropertySource
    static void mongo(DynamicPropertyRegistry registry) throws Exception {
        if (PrivateMongod.binary() != null && mongod == null) {
            mongod = PrivateMongod.start(PORT);
        }
        registry.add("MONGODB_URI", () -> mongod == null ? "mongodb://127.0.0.1:1/" + DB : mongod.uri(DB));
    }

    /** The audit rows are written in the background: Node does not fix their order. */
    @Override
    protected List<String> unorderedDocs() {
        return List.of("auditlogs");
    }

    @Override
    protected String mongoUri() {
        return mongod.uri(DB);
    }

    /** The report: the same sheets, cells and styles as ExcelJS writes, not the same bytes. */
    @Override
    protected void compareBinary(String name, byte[] node, byte[] java) throws Exception {
        assertThat(XlsxGeometry.of(java)).as(name).containsExactlyElementsOf(XlsxGeometry.of(node));
    }

    @Test
    void javaImportsTeamsFromASheetAsNode() throws Exception {
        assumeTrue(mongod != null, "no mongod binary (set TWINRUN_MONGOD)");
        replaySteps("deskexcel.json", COLLECTIONS);
    }
}
