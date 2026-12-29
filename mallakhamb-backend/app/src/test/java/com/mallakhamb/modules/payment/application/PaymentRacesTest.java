package com.mallakhamb.modules.payment.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.mallakhamb.modules.identity.web.LoginContractTestBase;
import com.mallakhamb.platform.security.DataEncryption;
import com.mallakhamb.testing.PrivateMongod;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * What the step-by-step oracles cannot show: Razorpay delivering one captured payment many times at once. The entry is
 * paid, or the player added, exactly once; and an add that fails half-way leaves nothing behind.
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "NODE_ENV=production",
            "CORS_ORIGINS=https://app.twinrun.test",
            "CLIENT_URL=https://app.twinrun.test",
            "EMAIL_PROVIDER=none",
            "EMAIL_CAPTURE=true",
            "JWT_SECRET=" + LoginContractTestBase.TWIN_JWT_SECRET,
            "CSRF_SECRET=" + LoginContractTestBase.TWIN_CSRF_SECRET,
            "RAZORPAY_KEY_SECRET=twinrun-only-not-a-secret-rzp",
            // the unique payment id is what makes a race safe
            "mallakhamb.mongo.reconcile-indexes=true"
        })
@Import(LoginContractTestBase.FrozenClock.class)
class PaymentRacesTest {

    private static final String DB = "twin_test_java_paymentraces_e2e";
    private static final int DELIVERIES = 6;
    private static final ObjectId MEET = new ObjectId("64c000000000000000000009");
    private static final ObjectId TEAM = new ObjectId("64f0000000000000000000f1");
    private static final ObjectId COACH = new ObjectId("64a0000000000000000000c1");
    private static final Date START = Date.from(Instant.parse("2027-01-05T00:00:00Z"));
    private static PrivateMongod mongod;

    @DynamicPropertySource
    static void mongo(DynamicPropertyRegistry registry) throws Exception {
        if (PrivateMongod.binary() != null && mongod == null) {
            mongod = PrivateMongod.startReplicaSet(27281);
        }
        registry.add("MONGODB_URI", () -> mongod == null ? "mongodb://127.0.0.1:1/" + DB : mongod.uri(DB));
    }

    @Autowired
    MongoTemplate mongo;

    @Autowired
    PlayerAdditions players;

    @Autowired
    PaymentWebhooks webhooks;

    @Autowired
    DataEncryption encryption;

    @BeforeEach
    void seed() {
        assumeTrue(mongod != null, "no mongod binary (set TWINRUN_MONGOD)");
        for (String c : List.of("competitions", "teams", "coaches", "players", "transactions", "playerpaymentorders")) {
            mongo.getDb().getCollection(c).deleteMany(new Document());
        }
        insert("coaches", new Document("_id", COACH).append("firstName", "Cy").append("lastName", "Coach"));
        insert("teams", new Document("_id", TEAM).append("name", "Tigers").append("coach", COACH));
        insert(
                "competitions",
                new Document("_id", MEET)
                        .append("name", "District Day")
                        .append("level", "district")
                        .append("startDate", START)
                        .append("endDate", START)
                        .append("playerFee", 300)
                        .append("ageGroups", List.of(new Document("gender", "Male").append("ageGroup", "Under14")))
                        .append(
                                "registeredTeams",
                                List.of(new Document("team", TEAM)
                                        .append("coach", COACH)
                                        .append("isSubmitted", false)
                                        .append("paymentStatus", "pending")
                                        .append("paymentOrders", List.of(new Document("orderId", "order_team")))
                                        .append(
                                                "players",
                                                List.of(new Document("player", new ObjectId())
                                                        .append("gender", "Male")
                                                        .append("ageGroup", "Under14")
                                                        .append("apparatus", new Document()))))));
        insert(
                "playerpaymentorders",
                new Document("orderId", "order_player")
                        .append("competition", MEET)
                        .append("team", TEAM)
                        .append(
                                "details",
                                encryption.encrypt("{\"competitionId\":\"" + MEET + "\",\"teamId\":\"" + TEAM
                                        + "\",\"firstName\":\"Neel\",\"lastName\":\"Shah\",\"gender\":\"Male\","
                                        + "\"ageGroup\":\"Under14\",\"dateOfBirth\":\"2013-06-06\","
                                        + "\"email\":\"neel@kid.in\",\"password\":\"Kid-Pass-1\"}")));
    }

    private void insert(String collection, Document doc) {
        mongo.getDb().getCollection(collection).insertOne(doc);
    }

    private long count(String collection) {
        return mongo.getDb().getCollection(collection).countDocuments();
    }

    private Document entry() {
        return mongo.getDb()
                .getCollection("competitions")
                .find()
                .first()
                .getList("registeredTeams", Document.class)
                .getFirst();
    }

    private static Map<String, Object> payment(String order) {
        return payment(order, "pay_1");
    }

    private static Map<String, Object> payment(String order, String id) {
        return Map.of("id", id, "order_id", order, "amount", 30000, "status", "captured", "method", "upi");
    }

    /** Runs {@code call} {@link #DELIVERIES} times at once; each must succeed (a throw is a 5xx to Razorpay). */
    private static void together(Callable<?> call) throws Exception {
        CountDownLatch go = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(DELIVERIES)) {
            List<Future<?>> all = new ArrayList<>();
            for (int i = 0; i < DELIVERIES; i++) {
                all.add(pool.submit(() -> {
                    go.await();
                    return call.call();
                }));
            }
            go.countDown();
            for (Future<?> f : all) {
                f.get();
            }
        }
    }

    @Test
    void onePlayerIsAddedHoweverManyDeliveriesRace() throws Exception {
        together(() -> players.completePayment(payment("order_player")));

        assertThat(count("players")).isEqualTo(1);
        assertThat(entry().getList("players", Document.class)).hasSize(2);
        assertThat(entry().getList("paidEntries", Document.class)).hasSize(1);
        assertThat(count("playerpaymentorders")).isZero();
        Document tx = mongo.getDb().getCollection("transactions").find().first();
        assertThat(count("transactions")).isEqualTo(1);
        assertThat(tx.getString("type")).isEqualTo("player_add");
        assertThat(tx.get("amount")).isEqualTo(300);
    }

    @Test
    void aTeamIsPaidOnceHoweverManyDeliveriesRace() throws Exception {
        together(() -> deliver("pay_1"));

        assertThat(entry().getBoolean("isSubmitted")).isTrue();
        assertThat(entry().getString("paymentStatus")).isEqualTo("completed");
        assertThat(entry().get("paymentAmount")).isEqualTo(300);
        assertThat(entry().getList("paidEntries", Document.class)).hasSize(1);
        assertThat(count("transactions")).isEqualTo(1);
    }

    @Test
    void ofManyDifferentPaymentsOnePaysAndTheRestAreForReview() throws Exception {
        var ids = new java.util.concurrent.atomic.AtomicInteger();
        together(() -> deliver("pay_" + ids.incrementAndGet()));

        var transactions = mongo.getDb().getCollection("transactions");
        Document used =
                transactions.find(new Document("type", "team_submission")).first();
        assertThat(count("transactions")).isEqualTo(DELIVERIES);
        assertThat(transactions.countDocuments(new Document("metadata.needsReview", true)))
                .isEqualTo(DELIVERIES - 1);
        assertThat(entry().getString("paymentId"))
                .isEqualTo(used.get("metadata", Document.class).getString("razorpay_payment_id"));
    }

    /** A signed payment.captured for the team's order. */
    private Object deliver(String paymentId) throws Exception {
        Map<String, Object> body = Map.of(
                "event",
                "payment.captured",
                "payload",
                Map.of("payment", Map.of("entity", payment("order_team", paymentId))));
        String raw = "the raw body";
        var mac = javax.crypto.Mac.getInstance("HmacSHA256");
        mac.init(new javax.crypto.spec.SecretKeySpec("twinrun-only-not-a-secret-rzp".getBytes(), "HmacSHA256"));
        String signature = java.util.HexFormat.of().formatHex(mac.doFinal(raw.getBytes()));
        assertThat(webhooks.apply(raw, signature, body)).isNull();
        return paymentId;
    }

    @Test
    void anAddThatFailsHalfWayLeavesNothingBehind() {
        // the transaction row is the last write of an add: this one makes it collide
        insert(
                "transactions",
                new Document("metadata", new Document("razorpay_payment_id", "pay_1"))
                        .append("paymentStatus", "failed"));

        assertThatThrownBy(() -> players.completePayment(payment("order_player")))
                .isInstanceOf(com.mongodb.MongoException.class);

        assertThat(count("players")).isZero();
        assertThat(entry().getList("players", Document.class)).hasSize(1);
        assertThat(count("playerpaymentorders")).isEqualTo(1); // Razorpay delivers again
    }
}
