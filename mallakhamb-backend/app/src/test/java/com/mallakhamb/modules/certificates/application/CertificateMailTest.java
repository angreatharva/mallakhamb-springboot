package com.mallakhamb.modules.certificates.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;

import com.mallakhamb.modules.identity.web.LoginContractTestBase;
import com.mallakhamb.modules.notification.application.EmailService;
import com.mallakhamb.testing.PrivateMongod;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Map;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

/**
 * certificate-mail.service.js, what the oracles cannot record: the heartbeat's {@code tick()} (Node's own server never
 * starts the heartbeat under {@code scripts/startup.js}, and its clock is frozen at 15:00 IST) and a provider's 429
 * in the middle of a drain (the {@code none} provider cannot refuse). The clock is the oracles' frozen
 * 2026-12-28 09:30 UTC.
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
            "mallakhamb.certificates.heartbeat=false",
            "mallakhamb.certificates.email-gap-ms=0"
        })
@Import(LoginContractTestBase.FrozenClock.class)
class CertificateMailTest {

    private static final String DB = "twin_test_java_certmail_e2e";
    private static final Instant NOW = Instant.parse("2026-12-28T09:30:00Z");
    private static PrivateMongod mongod;

    @DynamicPropertySource
    static void mongo(DynamicPropertyRegistry registry) throws Exception {
        if (PrivateMongod.binary() != null && mongod == null) {
            mongod = PrivateMongod.start(27245);
        }
        registry.add("MONGODB_URI", () -> mongod == null ? "mongodb://127.0.0.1:1/" + DB : mongod.uri(DB));
    }

    @Autowired
    MongoTemplate mongo;

    @Autowired
    CertificateIssuing issuing;

    @Autowired
    CertificateMail mail;

    @MockitoSpyBean
    EmailService email;

    private static ObjectId id(int n) {
        return new ObjectId(String.format("64c%021d", n));
    }

    private void row(int n, int coach, String status, boolean auto, Date leaseUntil) {
        mongo.getDb()
                .getCollection("certificateemails")
                .insertOne(new Document("_id", id(n))
                        .append("competition", id(1))
                        .append("batch", "a1b2c3d4e5f6")
                        .append("coach", id(100 + coach))
                        .append("team", id(200 + coach))
                        .append("teamName", "Team " + coach)
                        .append("coachName", "Coach " + coach)
                        .append("email", "coach" + coach + "@x.io")
                        .append("status", status)
                        .append("autoContinue", auto)
                        .append("carriedOver", false)
                        .append("attempts", 0)
                        .append("leaseUntil", leaseUntil)
                        .append("queuedAt", Date.from(NOW))
                        .append("createdAt", Date.from(NOW))
                        .append("updatedAt", Date.from(NOW)));
    }

    private String status(int n) {
        return mongo.getDb()
                .getCollection("certificateemails")
                .find(new Document("_id", id(n)))
                .first()
                .getString("status");
    }

    private void meet() {
        mongo.getDb().drop();
        mongo.getDb()
                .getCollection("certificatemeets")
                .insertOne(new Document("_id", id(500))
                        .append("competition", id(1))
                        .append("enabled", true)
                        .append("publicCode", "meet-1")
                        .append("paused", false)
                        .append("nextNumber", 1));
    }

    @Test
    void theHeartbeatMarksDeadSendsUncertainAndSendsTheAutomaticBatchesAfterSevenIst() {
        assumeTrue(mongod != null, "no mongod binary (set TWINRUN_MONGOD)");
        meet();
        row(1, 1, "sending", false, Date.from(NOW.minusSeconds(60))); // the lease ran out
        row(2, 2, "sending", false, Date.from(NOW.plusSeconds(240))); // still being sent
        row(3, 3, "queued", true, null); // "continue automatically"
        row(4, 4, "queued", false, null); // asked for by hand only
        issuing.tick();
        assertThat(status(1)).isEqualTo("uncertain");
        assertThat(status(2)).isEqualTo("sending");
        assertThat(status(3)).isEqualTo("sent");
        assertThat(status(4)).isEqualTo("queued");
    }

    @Test
    void automaticSendingWaitsForTheMorningHourInIndia() {
        // 05:30 IST and 06:59 IST: not yet; 07:00 IST and 15:00 IST: go; 01:30 IST the next night: not yet
        assertThat(CertificateMail.afterMorningHour(Instant.parse("2026-12-28T00:00:00Z"), 7))
                .isFalse();
        assertThat(CertificateMail.afterMorningHour(Instant.parse("2026-12-28T01:29:00Z"), 7))
                .isFalse();
        assertThat(CertificateMail.afterMorningHour(Instant.parse("2026-12-28T01:30:00Z"), 7))
                .isTrue();
        assertThat(CertificateMail.afterMorningHour(NOW, 7)).isTrue();
        assertThat(CertificateMail.afterMorningHour(Instant.parse("2026-12-28T20:00:00Z"), 7))
                .isFalse();
    }

    @Test
    void aProvider429InTheMiddleOfADrainPutsTheRowBackAndStops() throws Exception {
        assumeTrue(mongod != null, "no mongod binary (set TWINRUN_MONGOD)");
        meet();
        row(1, 1, "queued", false, null);
        row(2, 2, "queued", false, null);
        doThrow(mock(EmailService.QuotaExhaustedException.class))
                .when(email)
                .sendReserved(any(), any(), any(), any(), any());
        Map<String, Object> out = mail.continueSending(
                new CertificateMeets.Actor("64a0000000000000000000a2", "Sam", true, List.of()),
                id(1).toHexString(),
                null);
        assertThat(out).containsEntry("sent", 0).containsEntry("failed", 0).containsEntry("stoppedBy", "gmail-limit");
        assertThat(out).containsEntry("left", 2L);
        Document first = mongo.getDb()
                .getCollection("certificateemails")
                .find(new Document("_id", id(1)))
                .first();
        assertThat(first.getString("status")).isEqualTo("queued");
        assertThat(first.getInteger("attempts")).isZero();
        assertThat(first.getBoolean("carriedOver")).isTrue();
    }
}
