package com.mallakhamb.modules.notification.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.mallakhamb.kernel.vocabulary.EmailSendLogOutcome;
import com.mallakhamb.modules.notification.infrastructure.EmailTemplates.Email;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Date;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/**
 * email.service.js: a provider's 429 is Gmail's daily limit. The send is held (no retries), the shared flag is raised
 * (a retry time in the message wins over a full day) and every send after it is refused without calling the provider;
 * a plain failure is retried and logged once as failed.
 */
class EmailServiceQuotaTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-28T09:30:00Z"), ZoneOffset.UTC);
    private static final Email MAIL = new Email("s", "t", "<p>t</p>");

    private final EmailLedger ledger = mock(EmailLedger.class);
    private final AtomicInteger calls = new AtomicInteger();

    private EmailService service(EmailService.Provider provider) {
        when(ledger.settings(false)).thenReturn(new EmailLedger.Settings(500, 100, null));
        return new EmailService(
                provider, "gmail-api", ledger, CLOCK, mock(com.mallakhamb.platform.metrics.Metrics.class));
    }

    private EmailService.Provider refusing(int status, String message) {
        return new EmailService.Provider() {
            @Override
            public String send(String to, Email email) {
                calls.incrementAndGet();
                throw new EmailService.ProviderRefusedException(status, message);
            }

            @Override
            public boolean verify() {
                return true;
            }
        };
    }

    @Test
    void a429IsHeldOnceTheFlagIsRaisedAndEverySendAfterItIsRefusedUnsent() {
        EmailService email = service(refusing(429, "Gmail API send failed: 429 Retry after 2026-12-28T12:00:00Z"));
        assertThatThrownBy(() -> email.send("a@x.io", MAIL, "password_reset", null))
                .isInstanceOf(EmailService.QuotaExhaustedException.class)
                .hasMessageContaining("2026-12-28T12:00:00.000Z");
        assertThat(calls).hasValue(1); // no retries
        verify(ledger)
                .markQuotaExhausted(
                        new Date(Instant.parse("2026-12-28T12:00:00Z").toEpochMilli()));
        verify(ledger).record("password_reset", EmailSendLogOutcome.REFUSED_QUOTA, null, null);

        assertThatThrownBy(() -> email.send("b@x.io", MAIL, "other", null))
                .isInstanceOf(EmailService.QuotaExhaustedException.class);
        assertThat(calls).hasValue(1); // the provider was not called again
        verify(ledger).record("other", EmailSendLogOutcome.REFUSED_QUOTA, null, null);
        assertThat(email.quotaHeldUntil()).isNotNull();
    }

    @Test
    void a429WithoutATimeHoldsForADay() {
        EmailService email = service(refusing(429, "too many"));
        assertThatThrownBy(() -> email.send("a@x.io", MAIL, "other", null))
                .isInstanceOf(EmailService.QuotaExhaustedException.class);
        assertThat(email.quotaHeldUntil()).isEqualTo(new Date(CLOCK.millis() + 24L * 60 * 60 * 1000));
    }

    @Test
    void aForbiddenLimitExceededIsTheLimitToo() {
        EmailService email = service(refusing(403, "User Rate Limit Exceeded"));
        assertThatThrownBy(() -> email.send("a@x.io", MAIL, "other", null))
                .isInstanceOf(EmailService.QuotaExhaustedException.class);
    }

    @Test
    void aPlainRefusalIsNotTheLimitAndIsLoggedFailedOnceAfterItsRetries() {
        EmailService email = service(refusing(500, "boom"));
        assertThatThrownBy(() -> email.send("a@x.io", MAIL, "other", null))
                .isInstanceOf(EmailService.ProviderRefusedException.class);
        assertThat(calls).hasValue(3);
        verify(ledger).record("other", EmailSendLogOutcome.FAILED, null, null);
        verify(ledger, never()).markQuotaExhausted(any());
        verify(ledger, never()).record(eq("other"), eq(EmailSendLogOutcome.SENT), any(), any());
    }
}
