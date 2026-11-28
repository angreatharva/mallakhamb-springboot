package com.mallakhamb.modules.identity.application;

import com.mallakhamb.modules.identity.domain.BcryptJs;
import com.mallakhamb.modules.identity.infrastructure.AccountRequests;
import com.mallakhamb.modules.identity.infrastructure.RefreshTokens;
import com.mallakhamb.modules.identity.infrastructure.UserAccounts;
import com.mallakhamb.platform.error.ApiException;
import com.mallakhamb.platform.error.ErrorCode;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.mongo.MongooseCompat;
import com.mallakhamb.platform.security.auth.SessionRevocations;
import com.mallakhamb.platform.security.auth.TokenService;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.bson.Document;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Service;

/**
 * The account page (account.service.js): {@code getAccount}, {@code updateProfile}, {@code changePassword}. Writes go
 * through BaseRepository's {@code updateById} as MongooseCompat ports it: {@code findOneAndUpdate} with update
 * validators, or for a password {@code save()} with the hash hook. Held to {@code contract/account.json} (K72).
 */
@Service
public class AccountService {

    private static final Logger log = LoggerFactory.getLogger(AccountService.class);

    /** account.service.js EDITABLE_FIELDS: what each role may change about itself here. */
    static final Map<String, List<String>> EDITABLE_FIELDS = Map.of(
            "player", List.of("firstName", "lastName", "phone", "guardian", "stateUnit", "registrationNumber"),
            "coach", List.of("firstName", "lastName", "phone"),
            "admin", List.of("name"),
            "judge",
                    List.of("firstName", "lastName", "phone", "stateUnit", "registrationNumber", "certificationLevel"));

    /** PLAYER_FIELDS_BEFORE_TEAM: a player's own until they join a team. */
    static final List<String> PLAYER_FIELDS_BEFORE_TEAM = List.of("dateOfBirth", "gender");

    /** AccountRequest.OPEN_STATUSES. */
    static final List<String> OPEN_STATUSES = AccountRequests.OPEN_STATUSES;

    private final MongoTemplate mongo;
    private final MongooseCompat compat;
    private final UserAccounts accounts;
    private final RefreshTokens refreshTokens;
    private final SessionRevocations revocations;
    private final TokenService tokens;
    private final Clock clock;

    public AccountService(
            MongoTemplate mongo,
            MongooseCompat compat,
            UserAccounts accounts,
            RefreshTokens refreshTokens,
            SessionRevocations revocations,
            TokenService tokens,
            Clock clock) {
        this.mongo = mongo;
        this.compat = compat;
        this.accounts = accounts;
        this.refreshTokens = refreshTokens;
        this.revocations = revocations;
        this.tokens = tokens;
        this.clock = clock;
    }

    /** {@code _load(userId, userType, options)}: the account, or 404 "Account not found". */
    Document load(Object userId, String userType, @Nullable String select) {
        Document user = accounts.findById(userType, userId, select);
        if (user == null) {
            throw ApiException.of(ErrorCode.NOT_FOUND, "Account not found", Map.of());
        }
        return user;
    }

    /** {@code getAccount(userId, userType)}: the account, the user type, an open email change. */
    public Map<String, Object> getAccount(Object userId, String userType) {
        Document user = load(userId, userType, null);
        Map<String, Object> open = new LinkedHashMap<>();
        open.put("user", userId);
        open.put("userType", userType);
        open.put("kind", "email-change");
        open.put("status", Map.of("$in", OPEN_STATUSES));
        open.put("expiresAt", Map.of("$gt", new Date(clock.millis())));
        Document pending =
                compat.findOne(mongo.getDb(), "AccountRequest", compat.notDeleted("AccountRequest", open), null);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("user", LoginService.stripSensitiveFields(user));
        data.put("userType", userType);
        if (pending == null) {
            data.put("pendingEmailChange", null);
        } else {
            Map<String, Object> p = new LinkedHashMap<>();
            for (String k : List.of("newEmail", "newEmailType", "status", "expiresAt")) {
                if (pending.containsKey(k)) {
                    p.put(k, pending.get(k));
                }
            }
            data.put("pendingEmailChange", p);
        }
        return data;
    }

    /** {@code updateProfile(userId, userType, updates)}: the role's editable fields only, then the account. */
    public Map<String, Object> updateProfile(Object userId, String userType, Map<String, Object> updates) {
        Document user = load(userId, userType, null);
        Map<String, Object> sanitized = RegistrationService.sanitizeUserData(updates);
        List<String> allowed = new ArrayList<>(EDITABLE_FIELDS.getOrDefault(userType, List.of()));
        if (userType.equals("player") && !JsValues.truthy(user.get("team"))) {
            allowed.addAll(PLAYER_FIELDS_BEFORE_TEAM);
        }
        Map<String, Object> changes = new LinkedHashMap<>();
        for (String field : allowed) {
            if (sanitized.containsKey(field)) {
                changes.put(field, sanitized.get(field));
            }
        }
        if (userType.equals("player") && JsValues.truthy(changes.get("guardian"))) {
            Map<?, ?> g = changes.get("guardian") instanceof Map<?, ?> m ? m : Map.of();
            Object name = g.containsKey("name") ? g.get("name") : null;
            Object relation = g.containsKey("relation") ? g.get("relation") : null;
            Object phone = g.containsKey("phone") ? g.get("phone") : null;
            Map<String, Object> guardian = new LinkedHashMap<>();
            guardian.put("name", name);
            guardian.put("relation", relation);
            guardian.put("phone", phone);
            changes.put("guardian", guardian);
            Object type = JsValues.or(user.get("emailType"), "self");
            if (!"self".equals(type) && !(JsValues.truthy(name) && JsValues.truthy(phone))) {
                throw ApiException.of(
                        ErrorCode.VALIDATION_ERROR,
                        "Parent/guardian name and phone are required for this account",
                        Map.of());
            }
        }
        if (!changes.isEmpty()) {
            Map<String, Object> filter = new LinkedHashMap<>();
            filter.put("_id", userId);
            String model = UserAccounts.modelFor(userType);
            compat.findOneAndUpdate(mongo.getDb(), model, compat.notDeleted(model, filter), Map.of("$set", changes));
            log.info("Account profile updated (userId={}, userType={}, fields={})", userId, userType, changes.keySet());
        }
        return getAccount(userId, userType);
    }

    /** What a password change answers with: the new token and the account. */
    public record PasswordChanged(String token, Map<String, Object> user) {}

    /**
     * {@code changePassword(...)}: the current password checked, the new one saved (hashed), every other session
     * ended (refresh tokens revoked, the logout recorded), and a token for the next whole second.
     */
    public PasswordChanged changePassword(
            Object userId,
            String userType,
            @Nullable Object currentPassword,
            @Nullable Object newPassword,
            @Nullable String competitionId) {
        Document user = load(userId, userType, "+password");
        Object current = JsValues.truthy(currentPassword) ? currentPassword : "";
        Object stored = JsValues.truthy(user.get("password")) ? user.get("password") : "";
        if (!BcryptJs.compare(JsValues.string(current), stored)) {
            throw LoginRefused.authentication("Current password is incorrect");
        }
        if (Objects.equals(currentPassword, newPassword)) {
            throw ApiException.of(
                    ErrorCode.VALIDATION_ERROR, "New password must be different from the current one", Map.of());
        }
        Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("password", newPassword);
        changes.put("loginAttempts", 0);
        changes.put("lockUntil", null);
        savePassword(userType, userId, changes);
        refreshTokens.revokeAllForUser(JsValues.string(userId));
        revocations.recordLogout(JsValues.string(userId));
        String token = tokens.generate(
                JsValues.string(userId), userType, competitionId, (long) Math.ceil(clock.millis() / 1000.0), null);
        if (JsValues.truthy(user.get("email"))) {
            log.warn("Password-changed email not sent: the email module is not ported yet (K72)");
        }
        log.info("Password changed from the account page (userId={}, userType={})", userId, userType);
        Document fresh = load(userId, userType, null);
        return new PasswordChanged(token, LoginService.stripSensitiveFields(fresh));
    }

    /** {@code updateById(id, { password, ... })}: loaded with the password, set, saved through the hash hook. */
    void savePassword(String userType, Object userId, Map<String, Object> changes) {
        String model = UserAccounts.modelFor(userType);
        Document loaded = accounts.findById(userType, userId, "+password");
        if (loaded == null) {
            return; // updateById: null
        }
        compat.save(mongo.getDb(), model, loaded, changes, set -> {
            if (set.get("password") instanceof String pw) {
                set.put("password", BcryptJs.hash(pw, RegistrationService.SAVE_HOOK_ROUNDS));
            }
        });
    }
}
