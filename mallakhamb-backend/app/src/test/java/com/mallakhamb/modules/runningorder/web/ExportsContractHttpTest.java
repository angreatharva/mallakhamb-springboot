package com.mallakhamb.modules.runningorder.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.mallakhamb.modules.identity.web.LoginContractTestBase;
import com.mallakhamb.modules.identity.web.StepsContractTestBase;
import com.mallakhamb.modules.walkin.web.XlsxGeometry;
import com.mallakhamb.testing.PrivateMongod;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** {@code contract/exports.json} (tools/node/contract/exports.js): the lots ZIP and the entries workbook, compared by XlsxGeometry. */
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
class ExportsContractHttpTest extends StepsContractTestBase {

    private static final int PORT = 27221;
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

    /** A workbook is compared by its cells and styles; a ZIP by its entry names, each workbook inside by the same. */
    @Override
    protected void compareBinary(String name, byte[] node, byte[] java) throws Exception {
        List<String> nodeEntries = new ArrayList<>();
        List<String> javaEntries = new ArrayList<>();
        Map<String, byte[]> nodeFiles = unzip(node);
        Map<String, byte[]> javaFiles = unzip(java);
        if (nodeFiles.containsKey("[Content_Types].xml")) {
            assertThat(XlsxGeometry.of(java)).as(name).containsExactlyElementsOf(XlsxGeometry.of(node));
            return;
        }
        nodeEntries.addAll(nodeFiles.keySet());
        javaEntries.addAll(javaFiles.keySet());
        assertThat(javaEntries).as(name + " entries").containsExactlyElementsOf(nodeEntries);
        for (String entry : nodeEntries) {
            if (entry.endsWith(".xlsx")) {
                assertThat(XlsxGeometry.of(javaFiles.get(entry)))
                        .as(name + " " + entry)
                        .containsExactlyElementsOf(XlsxGeometry.of(nodeFiles.get(entry)));
            } else {
                assertThat(javaFiles.get(entry)).as(name + " " + entry).isEqualTo(nodeFiles.get(entry));
            }
        }
    }

    private static Map<String, byte[]> unzip(byte[] zip) throws IOException {
        Map<String, byte[]> out = new LinkedHashMap<>();
        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(zip))) {
            for (ZipEntry e = in.getNextEntry(); e != null; e = in.getNextEntry()) {
                out.put(e.getName(), in.readAllBytes());
            }
        }
        return out;
    }

    @Test
    void javaExportsAsNode() throws Exception {
        assumeTrue(mongod != null, "no mongod binary (set TWINRUN_MONGOD)");
        replaySteps("exports.json", COLLECTIONS);
    }
}
