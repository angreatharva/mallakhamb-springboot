package com.mallakhamb.modules.identity.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.mallakhamb.testing.PrivateMongod;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** {@code contract/register.json} (tools/node/contract/register.js): coach, judge and admin registration. */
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
            "CSRF_SECRET=" + LoginContractTestBase.TWIN_CSRF_SECRET
        })
@Import(LoginContractTestBase.FrozenClock.class)
class RegisterContractHttpTest extends StepsContractTestBase {

    private static final int PORT = 27133;
    private static final List<String> COLLECTIONS = List.of("admins", "coaches", "judges", "players", "refreshtokens");
    private static PrivateMongod mongod;

    @DynamicPropertySource
    static void mongo(DynamicPropertyRegistry registry) throws Exception {
        if (PrivateMongod.binary() != null && mongod == null) {
            mongod = PrivateMongod.start(PORT);
        }
        registry.add("MONGODB_URI", () -> mongod == null ? "mongodb://127.0.0.1:1/" + DB : mongod.uri(DB));
    }

    @Override
    String mongoUri() {
        return mongod.uri(DB);
    }

    @Test
    void javaRegistersAsNode() throws Exception {
        assumeTrue(mongod != null, "no mongod binary (set TWINRUN_MONGOD)");
        replaySteps("register.json", COLLECTIONS);
    }

    /**
     * K70: an age group at registration needs the eligibility engine (Stage 3). The SPA never sends one; Java refuses
     * such a request rather than guess, and a custom age group (which Node does not judge here) still passes.
     */
    @Test
    void anAgeGroupAtRegistrationIsRefusedUntilTheEligibilityEngineExists() throws Exception {
        assumeTrue(mongod != null, "no mongod binary (set TWINRUN_MONGOD)");
        JsonNode root = contract();
        List<String[]> base = List.of(
                new String[] {"Host", root.get("host").asString()},
                new String[] {"X-Forwarded-Proto", "https"},
                new String[] {"Origin", root.get("origin").asString()});
        Reply token = send("GET", "/api/csrf-token", base, new byte[0]);
        String cookie = token.all("Set-Cookie").stream()
                .filter(c -> c.startsWith("csrf-token="))
                .findFirst()
                .orElseThrow();
        String csrf = java.net.URLDecoder.decode(
                cookie.substring("csrf-token=".length(), cookie.indexOf(';')), StandardCharsets.UTF_8);
        String header = JsonMapper.builder()
                .build()
                .readTree(token.body())
                .get("csrfToken")
                .asString();
        List<String[]> headers = new java.util.ArrayList<>(base);
        headers.add(new String[] {"Content-Type", "application/json"});
        headers.add(new String[] {"X-CSRF-Token", header});
        headers.add(new String[] {"Cookie", "csrf-token=" + csrf});
        String body = "{\"firstName\":\"Age\",\"lastName\":\"Group\",\"email\":\"age%s@x.io\",\"phone\":\"9000000999\","
                + "\"password\":\"Player-Pass-9\",\"gender\":\"Male\",\"dateOfBirth\":\"2000-01-01\",\"ageGroup\":\"%s\"}";
        Reply refused = send(
                "POST",
                "/api/players/register",
                headers,
                String.format(body, "1", "Under14").getBytes(StandardCharsets.UTF_8));
        assertThat(refused.status()).isEqualTo(500);
        // production hides a 5xx's text, as Node's error handler does; nothing was stored
        assertThat(refused.body()).contains("An internal server error occurred");
        try (com.mongodb.client.MongoClient client = com.mongodb.client.MongoClients.create(mongoUri())) {
            assertThat(client.getDatabase(DB)
                            .getCollection("players")
                            .countDocuments(new org.bson.Document("email", "age1@x.io")))
                    .isZero();
        }
        Reply custom = send(
                "POST",
                "/api/players/register",
                headers,
                String.format(body, "2", "CustomMasters").getBytes(StandardCharsets.UTF_8));
        assertThat(custom.status()).isEqualTo(201);
    }
}
