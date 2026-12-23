package com.mallakhamb.modules.notification.application;

import com.mallakhamb.kernel.vocabulary.EmailSendLogOutcome;
import com.mallakhamb.kernel.vocabulary.PasswordResetRequestDelivery;
import com.mallakhamb.modules.notification.infrastructure.EmailTemplates.Email;
import com.mallakhamb.modules.notification.infrastructure.GmailApiProvider;
import com.mallakhamb.modules.notification.infrastructure.NoneProvider;
import com.mallakhamb.modules.notification.infrastructure.ResendProvider;
import com.mallakhamb.modules.notification.infrastructure.SmtpProvider;
import com.mallakhamb.platform.config.AppProperties;
import com.mallakhamb.platform.metrics.Metrics;
import java.time.Clock;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Service;

/**
 * email.service.js: one provider by {@code email.provider} ('gmail-api' in production, 'none' in tests and e2e), an
 * address check, three attempts with 1 s then 2 s between them. Sends run in the background (otp.service.js
 * {@code _sendInBackground}): a failure is logged, never answered.
 */
@Service
public class EmailService {

    private static final Logger log = LoggerFactory.getLogger(EmailService.class);

    /** A provider (email-provider.interface.js): sends one email, or throws; checks its own configuration. */
    public interface Provider {
        String send(String to, Email email) throws Exception;

        boolean verify() throws Exception;

        /** True when sending does no network I/O and can run where it is called. */
        default boolean inline() {
            return false;
        }
    }

    /** validateEmail: {@code /^[^\s@]+@[^\s@]+\.[^\s@]+$/}. */
    private static final Pattern ADDRESS = Pattern.compile("[^\\s@]+@[^\\s@]+\\.[^\\s@]+");

    /** error.code EMAIL_QUOTA_EXHAUSTED: what every send gets while the daily limit is reached. */
    public static class QuotaExhaustedException extends Exception {
        private final Date retryAt;

        QuotaExhaustedException(Date until) {
            super("Daily email limit reached; sending resumes around "
                    + com.mallakhamb.platform.json.JsJson.isoString(until.getTime()));
            this.retryAt = until;
        }

        public Date retryAt() {
            return retryAt;
        }
    }

    /** A provider's refusal that carries the HTTP status ({@code error.status}: Gmail's 429 is the daily limit). */
    public static class ProviderRefusedException extends IllegalStateException {
        private final int status;

        public ProviderRefusedException(int status, String message) {
            super(message);
            this.status = status;
        }

        public int status() {
            return status;
        }
    }

    private static final int MAX_ATTEMPTS = 3;
    private static final long RETRY_DELAY_MS = 1000;

    private static final long DAY_MS = 24L * 60 * 60 * 1000;
    private static final Pattern RETRY_AFTER =
            Pattern.compile("retry after\\s+([0-9T:.\\-]+Z)", Pattern.CASE_INSENSITIVE);
    private static final Pattern LIMIT_EXCEEDED =
            Pattern.compile("limit exceeded|rate limit", Pattern.CASE_INSENSITIVE);

    private final Provider provider;
    private final String providerName;
    private final Metrics metrics;
    private final EmailLedger ledger;
    private final Clock clock;
    private volatile @Nullable Date localHeldUntil;
    private final ExecutorService background = Executors.newVirtualThreadPerTaskExecutor();

    @org.springframework.beans.factory.annotation.Autowired
    public EmailService(AppProperties props, MongoTemplate mongo, Clock clock, EmailLedger ledger, Metrics metrics) {
        this(providerFor(props, mongo, clock), props.email().provider(), ledger, clock, metrics);
        log.atInfo().addKeyValue("provider", providerName).log("Email service initialized");
    }

    EmailService(Provider provider, String providerName, EmailLedger ledger, Clock clock, Metrics metrics) {
        this.metrics = metrics;
        this.provider = provider;
        this.providerName = providerName;
        this.ledger = ledger;
        this.clock = clock;
    }

    private static Provider providerFor(AppProperties props, MongoTemplate mongo, Clock clock) {
        return switch (props.email().provider()) {
            case "none" -> new NoneProvider(props.email().capture(), mongo, clock);
            case "gmail-api" -> new GmailApiProvider(props.email().gmailApi());
            case "resend" -> new ResendProvider(props.email().resend());
            default -> new SmtpProvider(props.email().nodemailer()); // Node: anything else is nodemailer
        };
    }

    /**
     * sendEmail then sendWithRetry: the address checked, then up to three attempts. While the daily limit is reached
     * the provider is not called (a held send, no retries); a provider's 429 raises the shared flag. Every attempt that
     * ends is a ledger row. Throws the last failure.
     */
    void send(String to, Email email, String kind, @Nullable Object competition) throws Exception {
        if (!ADDRESS.matcher(to).matches()) {
            throw new IllegalArgumentException("Invalid email address");
        }
        attempts(to, email, kind, competition, null);
    }

    /**
     * {@code sendEmail({ to, subject, text, html, kind, competition, reservationId })} for the certificates desk: the
     * same send, its ledger row taking over the reserved slot; the provider's message id. A bad address is refused
     * before any attempt (and so before any ledger row), with the address in the message as Node has it.
     */
    public String sendReserved(
            String to, Email email, String kind, @Nullable Object competition, @Nullable String reservationId)
            throws Exception {
        if (!ADDRESS.matcher(to).matches()) {
            throw new IllegalArgumentException("Invalid email address: " + to);
        }
        return attempts(to, email, kind, competition, reservationId);
    }

    private String attempts(
            String to, Email email, String kind, @Nullable Object competition, @Nullable String reservationId)
            throws Exception {
        for (int attempt = 1; ; attempt++) {
            Date held = quotaHeldUntil();
            if (held != null) {
                metrics.emailSent(providerName, false);
                ledger.record(kind, EmailSendLogOutcome.REFUSED_QUOTA, competition, reservationId);
                throw new QuotaExhaustedException(held);
            }
            try {
                String messageId = provider.send(to, email);
                metrics.emailSent(providerName, true);
                ledger.record(kind, EmailSendLogOutcome.SENT, competition, reservationId);
                return messageId;
            } catch (Exception e) {
                if (isQuotaRefusal(e)) {
                    Date until = retryTimeOf(e, clock.millis());
                    localHeldUntil = until;
                    ledger.markQuotaExhausted(until);
                    log.atError().log("Email provider refused: daily sending limit reached");
                    metrics.emailSent(providerName, false);
                    ledger.record(kind, EmailSendLogOutcome.REFUSED_QUOTA, competition, reservationId);
                    throw new QuotaExhaustedException(until);
                }
                if (attempt >= MAX_ATTEMPTS) {
                    metrics.emailSent(providerName, false);
                    ledger.record(kind, EmailSendLogOutcome.FAILED, competition, reservationId);
                    throw e;
                }
                log.atWarn().addKeyValue("attempt", attempt).log("Email send failed, retrying");
                Thread.sleep(RETRY_DELAY_MS << (attempt - 1));
            }
        }
    }

    /** isQuotaRefusal: Gmail answers 429 (and, for some limits, 403 "...Limit Exceeded"). */
    private static boolean isQuotaRefusal(Exception e) {
        if (!(e instanceof ProviderRefusedException r)) {
            return false;
        }
        return r.status() == 429
                || (r.status() == 403
                        && LIMIT_EXCEEDED
                                .matcher(String.valueOf(r.getMessage()))
                                .find());
    }

    /** retryTimeOf: Gmail's "Retry after <ISO time>" when it is later than now, else a full 24 hours. */
    private static Date retryTimeOf(Exception e, long now) {
        java.util.regex.Matcher m = RETRY_AFTER.matcher(String.valueOf(e.getMessage()));
        if (m.find()) {
            try {
                long at = java.time.Instant.parse(m.group(1)).toEpochMilli();
                if (at > now) {
                    return new Date(at);
                }
            } catch (java.time.format.DateTimeParseException ignored) {
                // not a time: the full day
            }
        }
        return new Date(now + DAY_MS);
    }

    /** quotaHeldUntil: the later of this process's own flag and the shared one, or null. */
    @Nullable Date quotaHeldUntil() {
        long now = clock.millis();
        Date until = localHeldUntil != null && localHeldUntil.getTime() > now ? localHeldUntil : null;
        if (until == null) {
            localHeldUntil = null;
        }
        Date shared = ledger.settings(false).quotaExhaustedUntil();
        if (shared != null && shared.getTime() > now && (until == null || shared.after(until))) {
            until = shared;
        }
        return until;
    }

    /** getQuotaStatus(): the shared count and the flag for the Help Desk banner, led by the provider's name. */
    public Map<String, Object> quotaStatus() {
        Date now = new Date(clock.millis());
        Map<String, Object> status = ledger.status(now);
        Date local = localHeldUntil != null && localHeldUntil.after(now) ? localHeldUntil : null;
        Object shared = status.get("quotaExhaustedUntil");
        if (local != null
                && (shared == null
                        || local.getTime()
                                > java.time.Instant.parse(String.valueOf(shared))
                                        .toEpochMilli())) {
            status.put("exhausted", true);
            status.put("quotaExhaustedUntil", com.mallakhamb.platform.json.JsJson.isoString(local.getTime()));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("provider", providerName);
        out.putAll(status);
        return out;
    }

    /** The settings the Help Desk edits. */
    public EmailLedger ledger() {
        return ledger;
    }

    /**
     * {@code _attemptSend}: the send started and left (in the background unless the provider is inline); resolves to
     * how it ended, {@code sent}, {@code failed}, {@code held_quota} or {@code no_email}. The failure is logged with
     * {@code what}, never the address.
     */
    public CompletableFuture<String> inBackground(String what, @Nullable String to, Email email, String kind) {
        if (to == null || to.isEmpty()) {
            return CompletableFuture.completedFuture(PasswordResetRequestDelivery.NO_EMAIL.wire());
        }
        CompletableFuture<String> result = new CompletableFuture<>();
        Runnable task = () -> {
            try {
                send(to, email, kind, null);
                log.atInfo().log(what + " email sent");
                result.complete(PasswordResetRequestDelivery.SENT.wire());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                result.complete(PasswordResetRequestDelivery.FAILED.wire());
            } catch (QuotaExhaustedException e) {
                log.atError().log(what + " email held: the daily email limit is reached");
                result.complete(PasswordResetRequestDelivery.HELD_QUOTA.wire());
            } catch (Exception e) {
                log.atError().addKeyValue("error", e.getMessage()).log("Failed to send " + what + " email");
                result.complete(PasswordResetRequestDelivery.FAILED.wire());
            }
        };
        if (provider.inline()) {
            task.run();
        } else {
            background.execute(task);
        }
        return result;
    }

    /**
     * admin.service.js checkEmailStatus: 'healthy' or 'unhealthy' by the provider's own check, 'unknown' when it takes
     * longer than 3 s or fails to run.
     */
    public String status() {
        try {
            boolean ok = CompletableFuture.supplyAsync(
                            () -> {
                                try {
                                    return provider.verify();
                                } catch (Exception e) {
                                    throw new IllegalStateException(e);
                                }
                            },
                            background)
                    .get(3, TimeUnit.SECONDS);
            return ok ? "healthy" : "unhealthy";
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "unknown";
        } catch (Exception e) {
            log.atWarn().addKeyValue("error", e.getMessage()).log("Email health check failed");
            return "unknown";
        }
    }
}
