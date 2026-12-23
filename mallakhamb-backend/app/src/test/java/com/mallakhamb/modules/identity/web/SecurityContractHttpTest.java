package com.mallakhamb.modules.identity.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.mallakhamb.testing.PrivateMongod;
import com.mallakhamb.testing.RazorpayFake;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoDatabase;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import org.bson.Document;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code contract/security.json} (tools/node/contract/security.js) against Java: the Node security suites' scenarios
 * that no other oracle pins (engineering/SECURITY-PARITY.md), plus HIGH-4 (concurrent slips), which a sequential
 * recording cannot show.
 */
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
            "RAZORPAY_KEY_ID=rzp_test_twinrun",
            "RAZORPAY_KEY_SECRET=twinrun-only-not-a-secret-rzp",
            "mallakhamb.razorpay.host=http://127.0.0.1:" + SecurityContractHttpTest.FAKE_PORT,
            "JWT_SECRET=" + LoginContractTestBase.TWIN_JWT_SECRET,
            "CSRF_SECRET=" + LoginContractTestBase.TWIN_CSRF_SECRET,
            "mallakhamb.mongo.reconcile-indexes=true"
        })
@Import(LoginContractTestBase.FrozenClock.class)
class SecurityContractHttpTest extends StepsContractTestBase {

    private static final int PORT = 27251;
    private static final List<String> COLLECTIONS = List.of(
            "admins",
            "coaches",
            "competitions",
            "players",
            "scores",
            "sessionrevocations",
            "transactions",
            "e2e_razorpay");
    static final int FAKE_PORT = 5233;
    private static final int SOCKET_PORT = freePort();
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static PrivateMongod mongod;
    private static RazorpayFake fake;

    @DynamicPropertySource
    static void mongo(DynamicPropertyRegistry registry) throws Exception {
        if (PrivateMongod.binary() != null && mongod == null) {
            mongod = PrivateMongod.start(PORT);
            fake = new RazorpayFake(FAKE_PORT, mongod.uri(DB), DB);
        }
        registry.add("MONGODB_URI", () -> mongod == null ? "mongodb://127.0.0.1:1/" + DB : mongod.uri(DB));
        registry.add("SOCKET_PORT", () -> SOCKET_PORT);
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
    void javaRefusesAsNode() throws Exception {
        assumeTrue(mongod != null, "no mongod binary (set TWINRUN_MONGOD)");
        replaySteps("security.json", COLLECTIONS);
    }

    @Test
    void threeSimultaneousSlipsAllSurvive() throws Exception {
        assumeTrue(mongod != null, "no mongod binary (set TWINRUN_MONGOD)");
        JsonNode root = JSON.readTree(Files.readString(Path.of(System.getProperty("contract.dir"), "security.json")));
        String meet = "64c000000000000000000009";
        try (MongoClient client = MongoClients.create(mongoUri())) {
            MongoDatabase db = client.getDatabase(DB);
            db.getCollection("scores").deleteMany(new Document());
            for (var e : root.get("seed").properties()) {
                db.getCollection(e.getKey()).deleteMany(new Document());
                List<Document> docs = new ArrayList<>();
                e.getValue().forEach(d -> docs.add(Document.parse(d.toString())));
                db.getCollection(e.getKey()).insertMany(docs);
            }
            db.getCollection("scores").deleteMany(new Document());
            // a third seat in the category (Judge 2), for Fay
            Document seat = db.getCollection("judgeassignments")
                    .find(new Document("judgeType", "Judge 1").append("competition", new org.bson.types.ObjectId(meet)))
                    .first();
            seat.put("_id", new org.bson.types.ObjectId());
            seat.put("judgeAccount", new org.bson.types.ObjectId("64a0000000000000000000b6"));
            seat.put("judgeType", "Judge 2");
            seat.put("judgeNo", 3);
            db.getCollection("judgeassignments").insertOne(seat);

            String jo = token(call("POST", "/api/judge/login", null, login("judge@x.test", "Judge-Pass-1")));
            jo = token(call("PUT", "/api/judge/competition/" + meet + "/set", jo, "{}"));
            String nia = token(call("POST", "/api/judge/login", null, login("nopanel@x.test", "Judge-Pass-2")));
            String fay = token(call("POST", "/api/judge/login", null, login("free@x.test", "Judge-Pass-6")));

            String slip = "{\"competition\":\"" + meet + "\",\"teamId\":\"64f0000000000000000000f1\","
                    + "\"gender\":\"Male\",\"ageGroup\":\"Under14\",\"competitionType\":\"competition_1\","
                    + "\"playerId\":\"64a00000000000000000dd01\",\"playerName\":\"P\","
                    + "\"apparatus\":\"Pole Mallakhamb\",\"score\":6.6,\"breakdown\":{\"difficulty\":{\"total\":2},"
                    + "\"combination\":{\"total\":1.6},\"execution\":3,\"bonus\":0}}";
            try (var pool = Executors.newFixedThreadPool(3)) {
                var replies = java.util.stream.Stream.of(jo, nia, fay)
                        .map(t -> CompletableFuture.supplyAsync(
                                () -> {
                                    try {
                                        return call("POST", "/api/judge/scores/save", t, slip)
                                                .status();
                                    } catch (java.io.IOException e) {
                                        throw new java.io.UncheckedIOException(e);
                                    }
                                },
                                pool))
                        .toList();
                assertThat(replies.stream().map(CompletableFuture::join)).containsExactly(200, 200, 200);
            }
            List<Document> scores = db.getCollection("scores").find().into(new ArrayList<>());
            assertThat(scores).hasSize(1);
            List<Document> athletes = scores.getFirst().getList("playerScores", Document.class);
            assertThat(athletes).hasSize(1);
            assertThat(athletes.getFirst().getList("judgeSlips", Document.class))
                    .extracting(s -> s.getString("judgeRole"))
                    .containsExactlyInAnyOrder("SR_JUDGE", "J1", "J2");
        }
    }

    private static String login(String email, String password) {
        return "{\"email\":\"" + email + "\",\"password\":\"" + password + "\"}";
    }

    private static String token(Reply reply) {
        return JSON.readTree(reply.body()).get("data").get("token").asString();
    }

    /** A request as the SPA sends it: a bearer token, or (signing in) the CSRF pair. */
    private Reply call(String method, String path, String bearer, String body) throws java.io.IOException {
        List<String[]> headers = new ArrayList<>(List.of(
                new String[] {"Host", "api.twinrun.test"},
                new String[] {"X-Forwarded-Proto", "https"},
                new String[] {"Origin", "https://app.twinrun.test"},
                new String[] {"Content-Type", "application/json"}));
        if (bearer != null) {
            headers.add(new String[] {"Authorization", "Bearer " + bearer});
        } else {
            Reply csrf = send("GET", "/api/csrf-token", headers, new byte[0]);
            String cookie = csrf.all("Set-Cookie").getFirst().split(";", 2)[0];
            headers.add(new String[] {"Cookie", cookie});
            headers.add(new String[] {
                "X-CSRF-Token", JSON.readTree(csrf.body()).get("csrfToken").asString()
            });
        }
        return send(method, path, headers, body.getBytes(StandardCharsets.UTF_8));
    }
}
