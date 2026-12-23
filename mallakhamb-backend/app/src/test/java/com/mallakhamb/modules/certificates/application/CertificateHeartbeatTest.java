package com.mallakhamb.modules.certificates.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.mallakhamb.modules.identity.web.LoginContractTestBase;
import com.mallakhamb.testing.PrivateMongod;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * certificate.service.js {@code tick()}, the heartbeat's work: a meet that is on is reconciled while it is ongoing or
 * ended within three days; one that ended earlier, a paused one and one that is switched off are left alone. (The
 * oracles cannot wait for a 30 s timer.) The clock is the oracles' frozen 2026-12-28 09:30 UTC.
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "NODE_ENV=production",
            "CORS_ORIGINS=https://app.twinrun.test",
            "CLIENT_URL=https://app.twinrun.test",
            "FRONTEND_URL=https://app.twinrun.test",
            "CSRF_ENABLED=true",
            "RATE_LIMIT_ENABLED=false",
            "ACCOUNT_RATE_LIMIT_ENABLED=false",
            "EMAIL_PROVIDER=none",
            "JWT_SECRET=" + LoginContractTestBase.TWIN_JWT_SECRET,
            "CSRF_SECRET=" + LoginContractTestBase.TWIN_CSRF_SECRET,
            "mallakhamb.certificates.heartbeat=false"
        })
@Import(LoginContractTestBase.FrozenClock.class)
class CertificateHeartbeatTest {

    private static final String DB = "twin_test_java_certheartbeat_e2e";
    private static PrivateMongod mongod;

    @DynamicPropertySource
    static void mongo(DynamicPropertyRegistry registry) throws Exception {
        if (PrivateMongod.binary() != null && mongod == null) {
            mongod = PrivateMongod.start(27236);
        }
        registry.add("MONGODB_URI", () -> mongod == null ? "mongodb://127.0.0.1:1/" + DB : mongod.uri(DB));
    }

    @Autowired
    MongoTemplate mongo;

    @Autowired
    CertificateIssuing issuing;

    private static final Instant NOW = Instant.parse("2026-12-28T09:30:00Z");

    private static ObjectId id(int n) {
        return new ObjectId(String.format("64c%021d", n));
    }

    private static Date daysAgo(int days) {
        return Date.from(NOW.minusSeconds(days * 86_400L));
    }

    /** A meet with one published score and one entry, its settings row, on or off. */
    private void meet(int n, String status, Date endDate, boolean enabled, boolean paused) {
        var db = mongo.getDb();
        ObjectId competition = id(n);
        ObjectId player = id(100 + n);
        ObjectId team = id(200 + n);
        ObjectId coach = id(300 + n);
        db.getCollection("players")
                .insertOne(
                        new Document("_id", player).append("firstName", "Pat").append("lastName", "N" + n));
        db.getCollection("teams")
                .insertOne(new Document("_id", team).append("name", "Team " + n).append("coach", coach));
        db.getCollection("competitions")
                .insertOne(new Document("_id", competition)
                        .append("name", "Meet " + n)
                        .append("status", status)
                        .append("endDate", endDate)
                        .append(
                                "registeredTeams",
                                List.of(new Document("team", team)
                                        .append("coach", coach)
                                        .append(
                                                "players",
                                                List.of(new Document("player", player)
                                                        .append("gender", "Male")
                                                        .append("ageGroup", "Under14")
                                                        .append("apparatus", "Pole Mallakhamb"))))));
        db.getCollection("scores")
                .insertOne(new Document("_id", id(400 + n))
                        .append("competition", competition)
                        .append("isLocked", true)
                        .append("lockedApparatus", List.of())
                        .append(
                                "playerScores",
                                List.of(new Document("playerId", player)
                                        .append("apparatus", "Pole Mallakhamb")
                                        .append("isFinalized", true))));
        db.getCollection("certificatemeets")
                .insertOne(new Document("_id", id(500 + n))
                        .append("competition", competition)
                        .append("enabled", enabled)
                        .append("template", id(900))
                        .append("publicCode", "meet-" + n)
                        .append("paused", paused)
                        .append("nextNumber", 1));
    }

    private long issued(int n) {
        return mongo.getDb().getCollection("certificateissues").countDocuments(new Document("competition", id(n)));
    }

    @Test
    void theHeartbeatReconcilesTheMeetsThatAreOnAndStillRunningOrJustEnded() {
        assumeTrue(mongod != null, "no mongod binary (set TWINRUN_MONGOD)");
        mongo.getDb().drop();
        meet(1, "ongoing", daysAgo(-2), true, false); // running
        meet(2, "completed", daysAgo(1), true, false); // ended a day ago
        meet(3, "completed", daysAgo(5), true, false); // ended too long ago
        meet(4, "ongoing", daysAgo(-2), true, true); // paused
        meet(5, "ongoing", daysAgo(-2), false, false); // switched off
        issuing.tick();
        assertThat(issued(1)).isEqualTo(1);
        assertThat(issued(2)).isEqualTo(1);
        assertThat(issued(3)).isZero();
        assertThat(issued(4)).isZero();
        assertThat(issued(5)).isZero();
        // the number comes from the meet's own counter, and the next look finds nothing new
        assertThat(mongo.getDb()
                        .getCollection("certificateissues")
                        .find(new Document("competition", id(1)))
                        .first()
                        .getString("number"))
                .isEqualTo("MEET-1-0001");
        issuing.tick();
        assertThat(issued(1)).isEqualTo(1);
    }
}
