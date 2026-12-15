package com.mallakhamb.modules.notification.infrastructure;

import com.mallakhamb.modules.notification.application.EmailService;
import com.mallakhamb.modules.notification.infrastructure.EmailTemplates.Email;
import java.time.Clock;
import java.util.Date;
import java.util.Locale;
import org.bson.Document;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.mongodb.core.MongoTemplate;

/**
 * none.adapter.js: nothing is sent; with {@code EMAIL_CAPTURE} each email is kept in {@code e2e_outbox} (the address
 * lower-cased, the subject and the text) for an end-to-end run to read. Node allows it on an {@code _e2e} database
 * only (the settings check).
 */
public final class NoneProvider implements EmailService.Provider {

    private static final Logger log = LoggerFactory.getLogger(NoneProvider.class);
    static final String OUTBOX = "e2e_outbox";

    private final boolean capture;
    private final MongoTemplate mongo;
    private final Clock clock;
    private int suppressed;

    public NoneProvider(boolean capture, MongoTemplate mongo, Clock clock) {
        this.capture = capture;
        this.mongo = mongo;
        this.clock = clock;
        log.warn("Email provider is \"none\": no email will be sent" + (capture ? " (kept in " + OUTBOX + ")" : ""));
    }

    @Override
    public synchronized String send(String to, Email email) {
        suppressed++;
        log.info("Email suppressed (EMAIL_PROVIDER=none)");
        if (capture) {
            try {
                mongo.getDb()
                        .getCollection(OUTBOX)
                        .insertOne(new Document("to", to.toLowerCase(Locale.ROOT))
                                .append("subject", email.subject())
                                .append("text", email.text())
                                .append("at", new Date(clock.millis())));
            } catch (RuntimeException e) {
                log.atWarn().addKeyValue("error", e.getMessage()).log("Could not keep a suppressed email");
            }
        }
        return "none-" + suppressed;
    }

    @Override
    public boolean verify() {
        return true;
    }

    @Override
    public boolean inline() {
        return true;
    }
}
