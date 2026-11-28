package com.mallakhamb.modules.identity.infrastructure;

import com.mallakhamb.platform.mongo.MongooseCompat;
import java.time.Clock;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.bson.Document;
import org.jspecify.annotations.Nullable;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Component;

/**
 * account-request.repository.js over BaseRepository, as MongooseCompat ports it: the AccountRequest model
 * (collection {@code accountrequests}). One open request per account and kind.
 */
@Component
public class AccountRequests {

    /** AccountRequest.OPEN_STATUSES. */
    public static final List<String> OPEN_STATUSES = List.of("awaiting-code", "awaiting-coach", "approved");

    public static final String PASSWORD_RESET = "password-reset";
    public static final String EMAIL_CHANGE = "email-change";

    private static final String MODEL = "AccountRequest";

    private final MongoTemplate mongo;
    private final MongooseCompat compat;
    private final Clock clock;

    public AccountRequests(MongoTemplate mongo, MongooseCompat compat, Clock clock) {
        this.mongo = mongo;
        this.compat = compat;
        this.clock = clock;
    }

    /** {@code findOpen(userId, userType, kind, { select })}: open and not lapsed. */
    public @Nullable Document findOpen(Object userId, String userType, String kind, @Nullable String select) {
        Map<String, Object> q = new LinkedHashMap<>();
        q.put("user", userId);
        q.put("userType", userType);
        q.put("kind", kind);
        q.put("status", Map.of("$in", OPEN_STATUSES));
        q.put("expiresAt", Map.of("$gt", new Date(clock.millis())));
        return compat.findOne(mongo.getDb(), MODEL, compat.notDeleted(MODEL, q), select);
    }

    /** {@code closeOpen(userId, userType, kind, status)}: {@code model.updateMany} of every open one. */
    public void closeOpen(Object userId, String userType, String kind, String status) {
        Map<String, Object> q = new LinkedHashMap<>();
        q.put("user", userId);
        q.put("userType", userType);
        q.put("kind", kind);
        q.put("status", Map.of("$in", OPEN_STATUSES));
        compat.updateMany(mongo.getDb(), MODEL, q, Map.of("$set", Map.of("status", status)));
    }

    /** {@code create(data)}: the document as Mongoose builds it, inserted. */
    public Document create(Map<String, ?> data) {
        return compat.insertOne(mongo.getDb(), MODEL, data);
    }

    /** {@code updateById(id, changes)}: {@code findOneAndUpdate} with update validators. */
    public @Nullable Document updateById(Object id, Map<String, ?> changes) {
        Map<String, Object> filter = new LinkedHashMap<>();
        filter.put("_id", id);
        return compat.findOneAndUpdate(mongo.getDb(), MODEL, compat.notDeleted(MODEL, filter), Map.of("$set", changes));
    }

    /** {@code model.findOneAndUpdate(filter, { $set }, { new: true })} (no soft-delete filter). */
    public @Nullable Document findOneAndSet(Map<String, ?> filter, Map<String, ?> set) {
        return compat.findOneAndUpdate(mongo.getDb(), MODEL, filter, Map.of("$set", set));
    }
}
