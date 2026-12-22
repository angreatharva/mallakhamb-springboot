package com.mallakhamb.modules.identity.application;

import com.mallakhamb.kernel.vocabulary.PasswordResetRequestClosedReason;
import com.mallakhamb.kernel.vocabulary.PasswordResetRequestDelivery;
import com.mallakhamb.kernel.vocabulary.PasswordResetRequestKind;
import com.mallakhamb.kernel.vocabulary.PasswordResetRequestSource;
import com.mallakhamb.modules.identity.domain.BcryptJs;
import com.mallakhamb.modules.identity.infrastructure.AccountRequests;
import com.mallakhamb.modules.identity.infrastructure.PasswordResetLog;
import com.mallakhamb.modules.identity.infrastructure.RefreshTokens;
import com.mallakhamb.modules.identity.infrastructure.UserAccounts;
import com.mallakhamb.modules.notification.api.Notifications;
import com.mallakhamb.platform.config.AppProperties;
import com.mallakhamb.platform.error.ApiException;
import com.mallakhamb.platform.error.ErrorCode;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.mongo.MongooseCompat;
import com.mallakhamb.platform.random.RandomInts;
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
    private final AccountRequests requests;
    private final int otpExpiry;

    private final Notifications notifications;
    private final PasswordResetLog resetLog;

    /** account.service.js {@code displayName(user)}: the name, else first and last, else 'there'. */
    static String displayName(Map<String, ?> user) {
        if (JsValues.truthy(user.get("name"))) {
            return JsValues.string(user.get("name"));
        }
        List<String> parts = new ArrayList<>();
        for (String k : List.of("firstName", "lastName")) {
            if (JsValues.truthy(user.get(k))) {
                parts.add(JsValues.string(user.get(k)));
            }
        }
        return parts.isEmpty() ? "there" : String.join(" ", parts);
    }

    public AccountService(
            MongoTemplate mongo,
            MongooseCompat compat,
            UserAccounts accounts,
            RefreshTokens refreshTokens,
            SessionRevocations revocations,
            TokenService tokens,
            Clock clock,
            AccountRequests requests,
            AppProperties properties,
            Notifications notifications,
            PasswordResetLog resetLog) {
        this.notifications = notifications;
        this.resetLog = resetLog;
        this.mongo = mongo;
        this.compat = compat;
        this.accounts = accounts;
        this.refreshTokens = refreshTokens;
        this.revocations = revocations;
        this.tokens = tokens;
        this.clock = clock;
        this.requests = requests;
        this.otpExpiry = properties.security().otpExpiry();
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
            notifications.passwordChanged(user);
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

    // ---- email change (I6d) ----------------------------------------------------------------------------------------

    /** REQUEST_LIFETIME_MS. */
    static final long REQUEST_LIFETIME_MS = 48L * 60 * 60 * 1000;

    /** MAX_CODE_ATTEMPTS. */
    static final int MAX_CODE_ATTEMPTS = 5;

    static final String ADDRESS_TAKEN = "That email is already registered to another account";

    private static ApiException invalid(String message) {
        return ApiException.of(ErrorCode.VALIDATION_ERROR, message, Map.of());
    }

    /** {@code _assertPassword(userId, userType, password)}: the account with its password, or 401. */
    private Document assertPassword(Object userId, String userType, @Nullable Object password) {
        Document user = load(userId, userType, "+password");
        Object stored = JsValues.truthy(user.get("password")) ? user.get("password") : "";
        if (!BcryptJs.compare(JsValues.truthy(password) ? JsValues.string(password) : "", stored)) {
            throw LoginRefused.authentication("Current password is incorrect");
        }
        return user;
    }

    /** {@code _codeExpiryMinutes()}: {@code Number(security.otpExpiry) || 10}. */
    private int codeExpiryMinutes() {
        return otpExpiry != 0 ? otpExpiry : 10;
    }

    /**
     * {@code requestEmailChange(userId, userType, { newEmail, emailType, currentPassword })}: the password checked, the
     * address free, any open change closed, a new one opened with a code for the new address (the email waits for the
     * email module).
     */
    public Map<String, Object> requestEmailChange(Object userId, String userType, Map<String, Object> input) {
        Document user = assertPassword(userId, userType, input.get("currentPassword"));
        Object address = RegistrationService.normalizeEmail(input.get("newEmail"));
        boolean isPlayer = userType.equals("player");
        Object kind = isPlayer ? JsValues.or(input.get("emailType"), "self") : null;
        if (isPlayer && !"self".equals(kind) && !"guardian".equals(kind)) {
            throw invalid("emailType must be self or guardian");
        }
        if (address instanceof String a
                && a.equals(user.get("email"))
                && (!isPlayer || Objects.equals(kind, PasswordResetService.emailTypeOf(user)))) {
            throw invalid("That is already the email on this account");
        }
        assertAddressFree(userId, userType, address, kind);
        if (isPlayer && "guardian".equals(kind)) {
            Map<?, ?> g = user.get("guardian") instanceof Map<?, ?> m ? m : Map.of();
            if (!(JsValues.truthy(g.get("name")) && JsValues.truthy(g.get("phone")))) {
                throw invalid("Add the parent's or guardian's name and phone to your profile first");
            }
        }
        requests.closeOpen(userId, userType, AccountRequests.EMAIL_CHANGE, "expired");
        String code = String.valueOf(RandomInts.randomInt(100000, 1000000));
        long now = clock.millis();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("kind", AccountRequests.EMAIL_CHANGE);
        data.put("userType", userType);
        data.put("user", userId);
        data.put("newEmail", address);
        data.put("newEmailType", kind);
        data.put("codeHash", PasswordResetService.sha256(code));
        data.put("codeExpiresAt", new Date(now + codeExpiryMinutes() * 60L * 1000L));
        data.put("expiresAt", new Date(now + REQUEST_LIFETIME_MS));
        Document request = requests.create(data);
        // otp.service.js sendEmailChangeCode: the code logged for the Help Desk, then mailed, then its delivery noted
        String requestId = resetLog.open(
                PasswordResetRequestKind.EMAIL_CHANGE,
                userType,
                user,
                code,
                new Date(clock.millis() + codeExpiryMinutes() * 60L * 1000L),
                JsValues.string(address),
                PasswordResetRequestDelivery.PENDING,
                PasswordResetRequestSource.SELF,
                null,
                true);
        notifications
                .emailChangeCode(JsValues.string(address), displayName(user), code, codeExpiryMinutes())
                .thenAccept(status -> resetLog.setDelivery(requestId, status));
        log.info("Email change started (userId={}, userType={})", userId, userType);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("newEmail", request.get("newEmail"));
        out.put("newEmailType", request.get("newEmailType"));
        out.put("status", request.get("status"));
        out.put("expiresAt", request.get("expiresAt"));
        return out;
    }

    /**
     * {@code confirmEmailChange(userId, userType, code)}: the code from the new address; a player who had no email then
     * waits for their coach, anyone else's address is switched now.
     */
    public Map<String, Object> confirmEmailChange(Object userId, String userType, @Nullable Object code) {
        Document request = requests.findOpen(userId, userType, AccountRequests.EMAIL_CHANGE, "+codeHash");
        if (request == null || !"awaiting-code".equals(request.get("status"))) {
            throw invalid("No email change is waiting for a code. Start again from your profile.");
        }
        Object requestId = Objects.requireNonNull(request.get("_id"));
        if (!(request.get("codeExpiresAt") instanceof Date expires) || expires.getTime() <= clock.millis()) {
            requests.updateById(requestId, Map.of("status", "expired"));
            throw invalid("That code has expired. Start the change again to get a new one.");
        }
        if (!AccountRequestService.sameHash(
                PasswordResetService.sha256(JsValues.string(code)), request.get("codeHash"))) {
            int attempts = (request.get("attempts") instanceof Number n ? n.intValue() : 0) + 1;
            boolean exhausted = attempts >= MAX_CODE_ATTEMPTS;
            Map<String, Object> set = new LinkedHashMap<>();
            set.put("attempts", attempts);
            if (exhausted) {
                set.put("status", "expired");
            }
            requests.updateById(requestId, set);
            throw invalid(
                    exhausted
                            ? "Too many wrong codes. Start the change again to get a new one."
                            : "That code is not right. Check the email and try again.");
        }
        // The code matched, so it is spent: wipe the Help Desk's readable copy.
        resetLog.close(PasswordResetRequestKind.EMAIL_CHANGE, userType, userId, PasswordResetRequestClosedReason.USED);
        Document user = load(userId, userType, null);
        assertAddressFree(userId, userType, request.get("newEmail"), request.get("newEmailType"));
        Map<String, Object> out = new LinkedHashMap<>();
        if (userType.equals("player") && "none".equals(PasswordResetService.emailTypeOf(user))) {
            Map<String, Object> set = new LinkedHashMap<>();
            set.put("status", "awaiting-coach");
            set.put("verifiedAt", new Date(clock.millis()));
            requests.updateById(requestId, set);
            log.info("Email change verified, waiting for the coach (userId={})", userId);
            out.put("status", "awaiting-coach");
            out.put("user", LoginService.stripSensitiveFields(user));
            return out;
        }
        Document updated = applyEmailChange(user, userType, request);
        out.put("status", "done");
        out.put("user", updated == null ? null : LoginService.stripSensitiveFields(updated));
        return out;
    }

    /** {@code cancelEmailChange(userId, userType)}: every open change rejected. */
    public void cancelEmailChange(Object userId, String userType) {
        requests.closeOpen(userId, userType, AccountRequests.EMAIL_CHANGE, "rejected");
        resetLog.close(
                PasswordResetRequestKind.EMAIL_CHANGE, userType, userId, PasswordResetRequestClosedReason.CANCELLED);
    }

    /**
     * {@code _applyEmailChange(user, userType, request)}: the address switched ({@code updateById}, update validators;
     * a duplicate key is 409), the request done; the notice to the old address waits for the email module. Also the
     * coach's approval for a player who had no email (I6e).
     */
    public @Nullable Document applyEmailChange(Document user, String userType, Document request) {
        Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("email", request.get("newEmail"));
        if (userType.equals("player")) {
            changes.put("emailType", JsValues.or(request.get("newEmailType"), "self"));
        }
        String model = UserAccounts.modelFor(userType);
        Map<String, Object> filter = new LinkedHashMap<>();
        filter.put("_id", user.get("_id"));
        Document updated;
        try {
            updated = compat.findOneAndUpdate(
                    mongo.getDb(), model, compat.notDeleted(model, filter), Map.of("$set", changes));
        } catch (com.mongodb.MongoCommandException e) {
            if (e.getErrorCode() == 11000) {
                throw ApiException.of(ErrorCode.CONFLICT, ADDRESS_TAKEN, Map.of());
            }
            throw e;
        }
        requests.updateById(Objects.requireNonNull(request.get("_id")), Map.of("status", "done"));
        if (JsValues.truthy(user.get("email")) && !Objects.equals(user.get("email"), request.get("newEmail"))) {
            notifications.emailChanged(JsValues.string(user.get("email")), displayName(user), request.get("newEmail"));
        }
        log.info("Email changed (userId={}, userType={})", user.get("_id"), userType);
        return updated;
    }

    /** {@code _assertAddressFree(...)}: a player's guardian address may be shared; any other must be free (409). */
    public void assertAddressFree(
            Object userId, String userType, @Nullable Object address, @Nullable Object playerEmailType) {
        if (userType.equals("player") && "guardian".equals(playerEmailType)) {
            return;
        }
        if (accounts.isEmailTaken(userType, address, userId)) {
            throw ApiException.of(ErrorCode.CONFLICT, ADDRESS_TAKEN, Map.of());
        }
    }
}
