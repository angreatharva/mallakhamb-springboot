package com.mallakhamb.modules.identity.infrastructure;

import com.mallakhamb.modules.identity.domain.Lockout;
import com.mallakhamb.platform.json.JsStrings;
import com.mallakhamb.platform.mongo.MongooseCompat;
import com.mongodb.client.MongoDatabase;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Component;

/**
 * The four account collections as Node's repositories read and write them (player, coach, admin and judge-account
 * repositories over BaseRepository, every read {@code .lean()}): through {@link MongooseCompat}, so the
 * {@code select: false} paths (password, lockout counters, reset codes, a coach's default player password) stay out
 * unless a lookup opts in, exactly as {@code contract/mongoose-writes.json} shows. No user model has {@code isDeleted},
 * so BaseRepository's soft-delete filter never applies.
 */
@Component
public class UserAccounts {

    /** What the login lookups opt into (authentication.service.js login, judge.service.js). */
    public static final String LOGIN_SELECT = "+password +loginAttempts +lockUntil";

    private static final Logger log = LoggerFactory.getLogger(UserAccounts.class);

    /** player-login-id.util.js OWN_EMAIL_CLAUSE: the account whose own address it is (not a guardian's). */
    public static final List<Map<String, Object>> OWN_EMAIL_CLAUSE =
            List.of(Map.of("emailType", "self"), Map.of("emailType", Map.of("$exists", false)), mapOfNull("emailType"));

    private final MongoDatabase db;
    private final MongooseCompat compat;

    public UserAccounts(MongoTemplate mongo, MongooseCompat compat) {
        this.db = mongo.getDb();
        this.compat = compat;
    }

    /**
     * user-repository-resolver.js {@code getRepositoryByType}: the Mongoose model behind a user type. A Super Admin is
     * an Admin document; a judge principal is a JudgeAccount, not a panel seat. Throws as Node throws.
     */
    public static String modelFor(@Nullable Object userType) {
        if (!(userType instanceof String type)) {
            throw new IllegalArgumentException("userType.toLowerCase is not a function");
        }
        return switch (type.toLowerCase(Locale.ROOT)) {
            case "player" -> "Player";
            case "coach" -> "Coach";
            case "admin", "superadmin" -> "Admin";
            case "judge" -> "JudgeAccount";
            default -> throw new IllegalArgumentException("Invalid user type: " + type);
        };
    }

    /**
     * {@code repository.findById(id, { select })}. No id finds nothing; an id that is not an ObjectId is Mongoose's
     * CastError (thrown).
     */
    public @Nullable Document findById(@Nullable Object userType, @Nullable Object id, @Nullable String select) {
        String model = modelFor(userType);
        if (id == null) {
            return null;
        }
        Object cast = id instanceof ObjectId o ? o : objectId(id);
        return compat.findById(db, model, cast, select);
    }

    /**
     * {@code repository.findByEmail(email, { select })}: {@code email.toLowerCase()}, then the schema's own trim and
     * lowercase (Mongoose casts query values); a player only by their own address. A non-string email throws, as
     * {@code email.toLowerCase} does in Node.
     */
    public @Nullable Document findByEmail(@Nullable Object userType, @Nullable Object email, @Nullable String select) {
        String model = modelFor(userType);
        return compat.findOne(db, model, emailFilter(model, email), select);
    }

    static Map<String, Object> emailFilter(String model, @Nullable Object email) {
        if (!(email instanceof String e)) {
            throw new IllegalArgumentException("email.toLowerCase is not a function");
        }
        Map<String, Object> filter = new LinkedHashMap<>();
        filter.put("email", e.toLowerCase(Locale.ROOT));
        if (model.equals("Player")) {
            filter.put("$or", OWN_EMAIL_CLAUSE);
        }
        return filter;
    }

    /**
     * {@code repository.isEmailTaken(email, excludeId)}: {@code exists} of another account with the address (a player
     * only by their own address). A non-string email throws ({@code email.toLowerCase}), except for a judge account,
     * whose repository reads {@code String(email)}.
     */
    public boolean isEmailTaken(String userType, @Nullable Object email, @Nullable Object excludeId) {
        String model = modelFor(userType);
        Map<String, Object> filter;
        if (model.equals("JudgeAccount")) {
            filter = new LinkedHashMap<>();
            filter.put(
                    "email", com.mallakhamb.platform.json.JsValues.string(email).toLowerCase(Locale.ROOT));
        } else {
            filter = emailFilter(model, email);
        }
        if (com.mallakhamb.platform.json.JsValues.truthy(excludeId)) {
            filter.put("_id", Map.of("$ne", excludeId));
        }
        return compat.findOne(db, model, compat.notDeleted(model, filter), "_id") != null;
    }

    /** {@code playerRepository.findByLoginId(loginId, { select })}: trimmed and lower-cased; empty finds nothing. */
    public @Nullable Document findPlayerByLoginId(@Nullable Object loginId, @Nullable String select) {
        String normalized = loginId instanceof String s ? JsStrings.trim(s).toLowerCase(Locale.ROOT) : "";
        if (normalized.isEmpty()) {
            return null;
        }
        return compat.findOne(db, "Player", Map.of("loginId", normalized), select);
    }

    /**
     * {@code persistLockoutState(userType, userId, state)}: {@code Model.updateOne({ _id }, { $set: state })}. A failure
     * is logged and swallowed: losing a lockout increment is better than failing a login.
     */
    public void persistLockoutState(String userType, Object userId, double loginAttempts, @Nullable Long lockUntil) {
        try {
            Map<String, Object> set = new LinkedHashMap<>();
            set.put("loginAttempts", loginAttempts);
            set.put("lockUntil", lockUntil == null ? null : new Date(lockUntil));
            compat.updateOne(db, modelFor(userType), Map.of("_id", userId), Map.of("$set", set), false);
        } catch (RuntimeException e) {
            log.error("Failed to persist account lockout state (userType={}): {}", userType, e.getMessage());
        }
    }

    /** {@code persistLockoutState(type, id, state)} for a failed attempt. */
    public void persistLockoutState(String userType, Object userId, Lockout.Failed state) {
        persistLockoutState(userType, userId, state.loginAttempts(), state.lockUntil());
    }

    /** {@code clearedLockoutState()} persisted. */
    public void clearLockoutState(String userType, Object userId) {
        persistLockoutState(userType, userId, 0, null);
    }

    private static ObjectId objectId(Object id) {
        if (id instanceof String s && s.length() == 24 && ObjectId.isValid(s)) {
            return new ObjectId(s);
        }
        throw new IllegalArgumentException("Cast to ObjectId failed for value at path _id");
    }

    private static Map<String, Object> mapOfNull(String key) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put(key, null);
        return m;
    }
}
