package com.mallakhamb.modules.certificates.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.mallakhamb.platform.config.AppProperties;
import com.mallakhamb.platform.mongo.MongooseCompat;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.data.mongodb.core.MongoTemplate;

/**
 * certificate.service.js's timers: the nudge (debounced), the heartbeat and stop, run on an executor that only records
 * what it was asked to schedule, so a test decides when a timer fires; and the apparatus and public-code helpers.
 */
class CertificateIssuingTest {

    /** Records each schedule (the delay and the task) and never runs it by itself. */
    private static final class Recorder extends ScheduledThreadPoolExecutor {
        final List<Long> delays = new ArrayList<>();
        final List<Runnable> tasks = new ArrayList<>();

        Recorder() {
            super(1);
        }

        @Override
        public ScheduledFuture<?> schedule(Runnable command, long delay, TimeUnit unit) {
            delays.add(unit.toMillis(delay));
            tasks.add(command);
            return super.schedule(() -> {}, 1, TimeUnit.DAYS);
        }
    }

    private final Recorder timer = new Recorder();
    private final MongoTemplate mongo = mock(MongoTemplate.class);
    private final AppProperties properties = mock(AppProperties.class);

    private CertificateIssuing issuing(String mode, boolean heartbeat) {
        when(properties.certificates()).thenReturn(new AppProperties.Certificates(mode, "", 7));
        return new CertificateIssuing(
                mongo,
                mock(MongooseCompat.class),
                Clock.fixed(Instant.parse("2026-12-28T09:30:00Z"), ZoneOffset.UTC),
                properties,
                mock(com.mallakhamb.platform.metrics.Metrics.class),
                timer,
                20_000,
                300_000,
                30_000,
                heartbeat);
    }

    @Test
    void aNudgeWaitsTheDebounceAndAbsorbsTheNudgesThatFollow() {
        CertificateIssuing issuing = issuing("live", false);
        issuing.nudge("64c000000000000000000009");
        issuing.nudge("64c000000000000000000009");
        issuing.nudge("64c00000000000000000000a");
        assertThat(timer.delays).containsExactly(20_000L, 20_000L);
        // once it has fired, the meet can be nudged again
        timer.tasks.get(0).run();
        issuing.nudge("64c000000000000000000009");
        assertThat(timer.delays).hasSize(3);
    }

    @Test
    void aNudgeWithNoMeetOrAfterStopDoesNothing() {
        CertificateIssuing issuing = issuing("live", false);
        issuing.nudge(null);
        issuing.nudge("");
        assertThat(timer.delays).isEmpty();
        issuing.stop();
        issuing.nudge("64c000000000000000000009", 0);
        assertThat(timer.delays).isEmpty();
    }

    @Test
    void theHeartbeatStartsAfterThirtySecondsAndRunsAgainAfterFiveMinutes() {
        AtomicInteger mail = new AtomicInteger();
        CertificateIssuing issuing = issuing("off", true);
        issuing.onTick(mail::incrementAndGet);
        assertThat(timer.delays).containsExactly(30_000L);
        timer.tasks.get(0).run();
        assertThat(mail.get()).isEqualTo(1);
        assertThat(timer.delays).containsExactly(30_000L, 300_000L);
        verifyNoInteractions(mongo); // mode off: no meet is looked at
    }

    @Test
    void anUnknownModeIsLive() {
        assertThat(issuing("Dry-Run", false).mode()).isEqualTo("dry-run");
        assertThat(issuing("sometimes", false).mode()).isEqualTo("live");
        assertThat(issuing("", false).mode()).isEqualTo("live");
    }

    @Test
    void apparatusAreNamedOnceInTheOrderOfTheTemplate() {
        assertThat(CertificateIssuing.canonicalApparatus("pole")).isEqualTo("Pole Mallakhamb");
        assertThat(CertificateIssuing.canonicalApparatus("Hanging Mallakhamb")).isEqualTo("Hanging Mallakhamb");
        assertThat(CertificateIssuing.canonicalApparatus("Floor")).isNull();
        assertThat(CertificateIssuing.sortApparatus(List.of("rope", "Pole", "POLE", "vault", "hanging")))
                .containsExactly("Pole Mallakhamb", "Rope Mallakhamb", "Hanging Mallakhamb");
    }

    @Test
    void aPublicCodeIsTheInitialsAndTheYear() {
        assertThat(CertificateMeets.suggestCode("Late Bhausaheb Ranade Divisional Mallakhamb Championship", 2026, 2026))
                .isEqualTo("lbrdmc26");
        assertThat(CertificateMeets.suggestCode("2026 The of Mallakhamb 12th National", null, 2025))
                .isEqualTo("m1n25");
        assertThat(CertificateMeets.suggestCode("\u0932\u093e\u0907\u0935", 2026, 2026))
                .isEqualTo("meet26");
        assertThat(CertificateMeets.suggestCode("A Very Long Name Indeed Of Many Words Here", 2026, 2026))
                .isEqualTo("avlnimwh26");
    }
}
