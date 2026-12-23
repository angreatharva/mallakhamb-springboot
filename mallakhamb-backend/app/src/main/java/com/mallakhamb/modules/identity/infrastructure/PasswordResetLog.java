package com.mallakhamb.modules.identity.infrastructure;

import com.mallakhamb.kernel.vocabulary.PasswordResetRequestClosedReason;
import com.mallakhamb.kernel.vocabulary.PasswordResetRequestDelivery;
import com.mallakhamb.kernel.vocabulary.PasswordResetRequestKind;
import com.mallakhamb.kernel.vocabulary.PasswordResetRequestSource;
import com.mallakhamb.platform.config.AppProperties;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.mongo.MongooseCompat;
import com.mallakhamb.platform.mongo.fields.PasswordResetRequestFields;
import com.mallakhamb.platform.security.DataEncryption;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.bson.Document;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Component;

/**
 * password-reset-log.service.js: the reset-request log behind the Password Help Desk ({@code passwordresetrequests}).
 * Written every time a code is issued; every method is best-effort (a reset never fails because this log could not be
 * written). The readable copy of a code is AES-GCM encrypted ({@link DataEncryption}) and lives only while the code can
 * still be used. Off when PASSWORD_HELPDESK_ENABLED=false: nothing is written.
 */
@Component
public class PasswordResetLog {

    private static final Logger log = LoggerFactory.getLogger(PasswordResetLog.class);
    private static final String MODEL = "PasswordResetRequest";

    private final MongoTemplate mongo;
    private final MongooseCompat compat;
    private final Clock clock;
    private final AppProperties.Features features;
    private final DataEncryption encryption;

    public PasswordResetLog(
            MongoTemplate mongo,
            MongooseCompat compat,
            Clock clock,
            AppProperties properties,
            DataEncryption encryption) {
        this.mongo = mongo;
        this.compat = compat;
        this.clock = clock;
        this.features = properties.features();
        this.encryption = encryption;
    }

    public boolean enabled() {
        return features.passwordHelpdesk();
    }

    /** nameOf(doc): name, else first and last, else username, else 'Account'. */
    public static String nameOf(@Nullable Map<String, ?> doc) {
        if (doc == null) {
            return "Account";
        }
        if (JsValues.truthy(doc.get("name"))) {
            return JsValues.string(doc.get("name"));
        }
        List<String> parts = new ArrayList<>();
        for (String k : List.of("firstName", "lastName")) {
            if (JsValues.truthy(doc.get(k))) {
                parts.add(JsValues.string(doc.get(k)));
            }
        }
        if (!parts.isEmpty()) {
            return String.join(" ", parts);
        }
        return JsValues.truthy(doc.get("username")) ? JsValues.string(doc.get("username")) : "Account";
    }

    /** loginOf(doc, type): a player's Player ID (else email); anyone else's email (else username). */
    public static @Nullable Object loginOf(@Nullable Map<String, ?> doc, String type) {
        if (doc == null) {
            return null;
        }
        Object login = "player".equals(type)
                ? JsValues.or(doc.get("loginId"), doc.get("email"))
                : JsValues.or(doc.get("email"), doc.get("username"));
        return JsValues.truthy(login) ? login : null;
    }

    /** Who asked for the code at the desk. */
    public record IssuedBy(Object id, @Nullable String name) {}

    /**
     * {@code open({ kind, accountType, account, code, expiresAt, sentTo, delivery, source, issuedBy, supersede })}: a new
     * row (the code encrypted; null when none was made); earlier open codes of the kind for the account are closed as
     * superseded unless {@code supersede} is false. The row id, or null.
     */
    public @Nullable String open(
            PasswordResetRequestKind kind,
            String accountType,
            Map<String, ?> account,
            @Nullable String code,
            Date expiresAt,
            @Nullable String sentTo,
            PasswordResetRequestDelivery delivery,
            PasswordResetRequestSource source,
            @Nullable IssuedBy issuedBy,
            boolean supersede) {
        if (!enabled() || account.get("_id") == null) {
            return null;
        }
        try {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put(PasswordResetRequestFields.KIND, kind.wire());
            row.put(PasswordResetRequestFields.ACCOUNT_TYPE, accountType);
            row.put(PasswordResetRequestFields.ACCOUNT, account.get("_id"));
            Object role = JsValues.or(account.get("role"), "admin");
            row.put(PasswordResetRequestFields.ACCOUNT_ROLE, "admin".equals(accountType) ? role : null);
            row.put(PasswordResetRequestFields.NAME, nameOf(account));
            row.put(PasswordResetRequestFields.LOGIN, loginOf(account, accountType));
            Object to = JsValues.or(sentTo, account.get("email"));
            row.put(PasswordResetRequestFields.SENT_TO, JsValues.truthy(to) ? to : null);
            row.put(PasswordResetRequestFields.EXPIRES_AT, expiresAt);
            row.put(PasswordResetRequestFields.CODE_ENCRYPTED, code != null ? encryption.encrypt(code) : null);
            row.put(PasswordResetRequestFields.DELIVERY, delivery.wire());
            row.put(PasswordResetRequestFields.SOURCE, source.wire());
            row.put(PasswordResetRequestFields.ISSUED_BY, issuedBy == null ? null : issuedBy.id());
            List<Map<String, Object>> revealed = new ArrayList<>();
            if (issuedBy != null) {
                Map<String, Object> r = new LinkedHashMap<>();
                r.put("admin", issuedBy.id());
                r.put("name", issuedBy.name());
                r.put("at", new Date(clock.millis()));
                revealed.add(r);
            }
            row.put(PasswordResetRequestFields.REVEALED_BY, revealed);
            Document saved = compat.insertOne(mongo.getDb(), MODEL, row);
            Object id = saved.get("_id");
            if (supersede) {
                close(kind, accountType, account.get("_id"), id, PasswordResetRequestClosedReason.SUPERSEDED);
            }
            return String.valueOf(id);
        } catch (RuntimeException e) {
            log.atError()
                    .addKeyValue("kind", kind.wire())
                    .addKeyValue("accountType", accountType)
                    .addKeyValue("error", e.getMessage())
                    .log("Reset request could not be logged");
            return null;
        }
    }

    /** {@code setDelivery(id, delivery)}: how the email attempt ended. */
    public void setDelivery(@Nullable String id, String delivery) {
        if (id == null) {
            return;
        }
        try {
            compat.updateOne(
                    mongo.getDb(),
                    MODEL,
                    Map.of(PasswordResetRequestFields.ID, id),
                    Map.of("$set", Map.of(PasswordResetRequestFields.DELIVERY, delivery)),
                    false);
        } catch (RuntimeException e) {
            log.atError().addKeyValue("error", e.getMessage()).log("Reset request delivery could not be saved");
        }
    }

    /** {@code close({ kind, accountType, accountId, except }, reason)}: the open codes closed, their readable copy wiped. */
    public void close(
            PasswordResetRequestKind kind,
            String accountType,
            @Nullable Object accountId,
            @Nullable Object except,
            PasswordResetRequestClosedReason reason) {
        if (accountId == null) {
            return;
        }
        try {
            Date now = new Date(clock.millis());
            Map<String, Object> filter = new LinkedHashMap<>();
            filter.put(PasswordResetRequestFields.KIND, kind.wire());
            filter.put(PasswordResetRequestFields.ACCOUNT_TYPE, accountType);
            filter.put(PasswordResetRequestFields.ACCOUNT, accountId);
            filter.put(PasswordResetRequestFields.CLOSED_AT, null);
            if (except != null) {
                filter.put(PasswordResetRequestFields.ID, Map.of("$ne", except));
            }
            Map<String, Object> set = new LinkedHashMap<>();
            set.put(PasswordResetRequestFields.CLOSED_AT, now);
            set.put(PasswordResetRequestFields.CLOSED_REASON, reason.wire());
            set.put(PasswordResetRequestFields.CODE_ENCRYPTED, null);
            if (reason == PasswordResetRequestClosedReason.USED) {
                set.put(PasswordResetRequestFields.USED_AT, now);
            }
            compat.updateMany(mongo.getDb(), MODEL, filter, Map.of("$set", set));
        } catch (RuntimeException e) {
            log.atError().addKeyValue("error", e.getMessage()).log("Reset request could not be closed");
        }
    }

    /** {@code close(...)} of every open code of the kind for the account. */
    public void close(
            PasswordResetRequestKind kind,
            String accountType,
            @Nullable Object accountId,
            PasswordResetRequestClosedReason reason) {
        close(kind, accountType, accountId, null, reason);
    }

    /** {@code sweepExpired(now)}: the readable copy of every code past its expiry wiped. */
    public void sweepExpired(Date now) {
        try {
            Map<String, Object> filter = new LinkedHashMap<>();
            filter.put(PasswordResetRequestFields.EXPIRES_AT, Map.of("$lte", now));
            filter.put(PasswordResetRequestFields.CLOSED_AT, null);
            Map<String, Object> set = new LinkedHashMap<>();
            set.put(PasswordResetRequestFields.CLOSED_AT, now);
            set.put(PasswordResetRequestFields.CLOSED_REASON, PasswordResetRequestClosedReason.EXPIRED.wire());
            set.put(PasswordResetRequestFields.CODE_ENCRYPTED, null);
            compat.updateMany(mongo.getDb(), MODEL, filter, Map.of("$set", set));
        } catch (RuntimeException e) {
            log.atError().addKeyValue("error", e.getMessage()).log("Expired reset codes could not be swept");
        }
    }

    /** {@code readCode(row, now)}: the plain code of an open, unexpired row, or null. */
    public @Nullable String readCode(Document row, Date now) {
        if (row.get(PasswordResetRequestFields.CLOSED_AT) != null
                || !JsValues.truthy(row.get(PasswordResetRequestFields.CODE_ENCRYPTED))) {
            return null;
        }
        if (!row.getDate(PasswordResetRequestFields.EXPIRES_AT).after(now)) {
            return null;
        }
        return encryption.decrypt(row.get(PasswordResetRequestFields.CODE_ENCRYPTED));
    }
}
