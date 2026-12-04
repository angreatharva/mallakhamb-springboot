package com.mallakhamb.modules.notification.application;

import com.mallakhamb.modules.notification.infrastructure.EmailTemplates.Email;
import com.mallakhamb.modules.notification.infrastructure.GmailApiProvider;
import com.mallakhamb.modules.notification.infrastructure.NoneProvider;
import com.mallakhamb.platform.config.AppProperties;
import java.time.Clock;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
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

    /** A provider Java has not ported (smtp, resend): every send and check fails, and is logged. */
    private record Unported(String name) implements Provider {
        @Override
        public String send(String to, Email email) {
            throw new IllegalStateException("email provider '" + name + "' is not ported (K98)");
        }

        @Override
        public boolean verify() {
            throw new IllegalStateException("email provider '" + name + "' is not ported (K98)");
        }
    }

    /** validateEmail: {@code /^[^\s@]+@[^\s@]+\.[^\s@]+$/}. */
    private static final Pattern ADDRESS = Pattern.compile("[^\\s@]+@[^\\s@]+\\.[^\\s@]+");

    private static final int MAX_ATTEMPTS = 3;
    private static final long RETRY_DELAY_MS = 1000;

    private final Provider provider;
    private final ExecutorService background = Executors.newVirtualThreadPerTaskExecutor();

    public EmailService(AppProperties props, MongoTemplate mongo, Clock clock) {
        String name = props.email().provider();
        this.provider = switch (name) {
            case "none" -> new NoneProvider(props.email().capture(), mongo, clock);
            case "gmail-api" -> new GmailApiProvider(props.email().gmailApi());
            default -> new Unported(name);
        };
        log.atInfo().addKeyValue("provider", name).log("Email service initialized");
    }

    /** sendEmail then sendWithRetry: the address checked, three attempts. Throws the last failure. */
    void send(String to, Email email) throws Exception {
        if (!ADDRESS.matcher(to).matches()) {
            throw new IllegalArgumentException("Invalid email address");
        }
        for (int attempt = 1; ; attempt++) {
            try {
                provider.send(to, email);
                return;
            } catch (Exception e) {
                if (attempt >= MAX_ATTEMPTS) {
                    throw e;
                }
                log.atWarn().addKeyValue("attempt", attempt).log("Email send failed, retrying");
                Thread.sleep(RETRY_DELAY_MS << (attempt - 1));
            }
        }
    }

    /**
     * {@code _sendInBackground(what, ...)}: the send started and left; its failure logged with {@code what}. The
     * address is never logged.
     */
    public void inBackground(String what, String to, Email email) {
        Runnable task = () -> {
            try {
                send(to, email);
                log.atInfo().log(what + " email sent");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (Exception e) {
                log.atError().addKeyValue("error", e.getMessage()).log("Failed to send " + what + " email");
            }
        };
        if (provider.inline()) {
            task.run();
        } else {
            background.execute(task);
        }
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
