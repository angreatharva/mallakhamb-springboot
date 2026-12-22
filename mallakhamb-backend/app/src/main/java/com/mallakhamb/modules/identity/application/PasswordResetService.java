package com.mallakhamb.modules.identity.application;

import com.mallakhamb.kernel.vocabulary.PasswordResetRequestClosedReason;
import com.mallakhamb.kernel.vocabulary.PasswordResetRequestDelivery;
import com.mallakhamb.kernel.vocabulary.PasswordResetRequestKind;
import com.mallakhamb.kernel.vocabulary.PasswordResetRequestSource;
import com.mallakhamb.modules.identity.domain.BcryptJs;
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
import com.mallakhamb.platform.web.validation.CommonRules;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.util.Date;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;
import org.bson.Document;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Service;

/**
 * The emailed-code password reset: authentication.service.js {@code forgotPassword}, {@code verifyOTP},
 * {@code resetPasswordWithOTP} and {@code findUserAcrossTypes}, with otp.service.js's code handling (only the code's
 * SHA-256 is stored; five wrong guesses discard it). Held to {@code contract/reset.json} (K73).
 *
 * <p>Delivery waits for the email module: the code, the guardian's Player ID reminder and the password-changed notice
 * are not sent yet (logged without the address or the code).
 */
@Service
public class PasswordResetService {

    private static final Logger log = LoggerFactory.getLogger(PasswordResetService.class);

    /** otp.service.js INVALID_CODE_MESSAGE: one answer for every way a code can fail. */
    public static final String INVALID_CODE_MESSAGE =
            "That code is invalid or has expired. Check your latest email or request a new code.";

    /** RESET_CODE_FIELDS. */
    static final String RESET_CODE_FIELDS = "+resetPasswordToken +resetPasswordExpires";

    /** DEFAULT_MAX_OTP_ATTEMPTS. */
    static final int DEFAULT_MAX_OTP_ATTEMPTS = 5;

    /** findUserAcrossTypes's order: the first account that owns an address wins. */
    static final List<String> LOOKUP_ORDER = List.of("player", "coach", "admin", "judge");

    private static final Pattern HASHED = Pattern.compile("[0-9a-f]{64}");

    /** A user and the type it was found as. */
    record Found(Document user, String userType) {}

    private final MongoTemplate mongo;
    private final MongooseCompat compat;
    private final UserAccounts accounts;
    private final RefreshTokens refreshTokens;
    private final SessionRevocations revocations;
    private final Clock clock;
    private final AppProperties.Security security;

    private final Notifications notifications;
    private final PasswordResetLog resetLog;

    public PasswordResetService(
            MongoTemplate mongo,
            MongooseCompat compat,
            UserAccounts accounts,
            RefreshTokens refreshTokens,
            SessionRevocations revocations,
            Clock clock,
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
        this.clock = clock;
        this.security = properties.security();
    }

    static ApiException invalid(String message) {
        return ApiException.of(ErrorCode.VALIDATION_ERROR, message, Map.of());
    }

    /** player-login-id.util.js {@code looksLikeEmail}. */
    static boolean looksLikeEmail(@Nullable Object identifier) {
        return identifier instanceof String s && s.contains("@");
    }

    /** {@code crypto.createHash('sha256').update(String(code)).digest('hex')}. */
    static String sha256(String text) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private Date now() {
        return new Date(clock.millis());
    }

    // ---- forgot-password -------------------------------------------------------------------------------------------

    /**
     * {@code forgotPassword(email, userType)}: a code for the account, if it has an address to send it to. Silent
     * either way: the route answers every request the same.
     */
    public void forgotPassword(@Nullable Object email, @Nullable Object userType) {
        Object normalized = RegistrationService.normalizeEmail(email);
        if (looksLikeEmail(normalized) && (!JsValues.truthy(userType) || "player".equals(userType))) {
            remindGuardianOfPlayerIds((String) Objects.requireNonNull(normalized));
        }
        Found found = findUserAcrossTypes(normalized, userType, null);
        if (found == null) {
            log.info("Password reset requested for an unknown account (userType={})", userType);
            return;
        }
        Document user = found.user();
        if (!JsValues.truthy(user.get("email")) || "none".equals(emailTypeOf(user))) {
            log.info("Password reset requested for a player with no email (userId={})", user.get("_id"));
            recordRequestWithoutEmail(user, found.userType());
            return;
        }
        generateAndStoreCode(user, found.userType());
        log.info("Password reset initiated (userId={}, userType={})", user.get("_id"), found.userType());
    }

    /** {@code emailTypeOf(player)}: a missing value is {@code self}. */
    static @Nullable Object emailTypeOf(Map<String, Object> player) {
        return JsValues.or(player.get("emailType"), "self");
    }

    /** {@code _remindGuardianOfPlayerIds(email)}: best-effort; the reminder email waits for the email module. */
    private void remindGuardianOfPlayerIds(String email) {
        try {
            Map<String, Object> q = new LinkedHashMap<>();
            q.put("email", email.toLowerCase(java.util.Locale.ROOT));
            q.put("emailType", "guardian");
            q.put("isActive", Map.of("$ne", false));
            List<Document> children = compat.find(
                    mongo.getDb(),
                    "Player",
                    compat.notDeleted("Player", q),
                    "firstName lastName loginId",
                    new Document("createdAt", 1));
            if (!children.isEmpty()) {
                notifications.playerLoginIds(email.toLowerCase(java.util.Locale.ROOT), children, false);
                log.info("Player ID reminder sent to a guardian address (players={})", children.size());
            }
        } catch (RuntimeException e) {
            log.error("Player ID reminder failed: {}", e.getMessage());
        }
    }

    /**
     * {@code recordRequestWithoutEmail(user, userType)}: a forgot-password request from an account with no address. No
     * code is made, so a code the desk already gave them still works; the row only makes the request visible.
     */
    private void recordRequestWithoutEmail(Document user, String userType) {
        resetLog.open(
                PasswordResetRequestKind.PASSWORD_RESET,
                userType,
                user,
                null,
                new Date(clock.millis() + security.otpExpiry() * 60L * 1000L),
                null,
                PasswordResetRequestDelivery.NO_EMAIL,
                PasswordResetRequestSource.SELF,
                null,
                false);
    }

    /** A code made by {@link #issueCode}: its plain value (only when it was not emailed) and the log row. */
    public record Issued(
            @Nullable String code, Date expiresAt, @Nullable String requestId) {}

    private void generateAndStoreCode(Document user, String userType) {
        issueCode(user, userType, true, null);
    }

    /**
     * otp.service.js {@code generateAndSendOTP(user, userType, { send, issuedBy })}: a fresh code, its hash stored
     * ({@code updateById}) with its expiry and no attempts; an encrypted copy in the Help Desk log; the email started in
     * the background (its outcome noted on the log row), or, when {@code send} is false, the code handed back.
     */
    public Issued issueCode(
            Document user, String userType, boolean send, PasswordResetLog.@Nullable IssuedBy issuedBy) {
        int length = security.otpLength();
        int min = (int) Math.pow(10, length - 1);
        int max = (int) Math.pow(10, length) - 1;
        String code = String.valueOf(RandomInts.randomInt(min, max + 1));
        Date expiresAt = new Date(clock.millis() + security.otpExpiry() * 60L * 1000L);
        String model = UserAccounts.modelFor(userType);
        Map<String, Object> set = new LinkedHashMap<>();
        set.put("resetPasswordToken", sha256(code));
        set.put("resetPasswordExpires", expiresAt);
        set.put("resetPasswordAttempts", 0);
        Map<String, Object> filter = new LinkedHashMap<>();
        filter.put("_id", user.get("_id"));
        compat.findOneAndUpdate(mongo.getDb(), model, compat.notDeleted(model, filter), Map.of("$set", set));
        log.info(
                "OTP generated (userId={}, userType={}, source={})",
                user.get("_id"),
                userType,
                send ? "self" : "helpdesk");
        String requestId = resetLog.open(
                PasswordResetRequestKind.PASSWORD_RESET,
                userType,
                user,
                code,
                expiresAt,
                null,
                send ? PasswordResetRequestDelivery.PENDING : PasswordResetRequestDelivery.DESK,
                send ? PasswordResetRequestSource.SELF : PasswordResetRequestSource.HELPDESK,
                issuedBy,
                true);
        if (!send) {
            return new Issued(code, expiresAt, requestId);
        }
        notifications
                .resetCode(user, code, security.otpExpiry())
                .thenAccept(status -> resetLog.setDelivery(requestId, status));
        return new Issued(null, expiresAt, requestId);
    }

    // ---- verify-otp and reset-password-otp
    // ---------------------------------------------------------------------------

    /** {@code verifyOTP(email, otp, userType)}: true, or 400 with {@link #INVALID_CODE_MESSAGE}. */
    public boolean verifyOtp(@Nullable Object email, @Nullable Object otp, @Nullable Object userType) {
        try {
            Found found = findUserAcrossTypes(RegistrationService.normalizeEmail(email), userType, RESET_CODE_FIELDS);
            if (found == null) {
                log.warn("OTP verification failed: user not found");
                throw invalid(INVALID_CODE_MESSAGE);
            }
            boolean valid = checkCode(found.user(), otp, found.userType());
            log.info("OTP verified (userId={}, userType={})", found.user().get("_id"), found.userType());
            return valid;
        } catch (ApiException e) {
            if (e.code() == ErrorCode.VALIDATION_ERROR) {
                throw e;
            }
            log.error("OTP verification error: {}", e.getMessage());
            throw invalid("OTP verification failed");
        } catch (RuntimeException e) {
            log.error("OTP verification error: {}", e.getMessage());
            throw invalid("OTP verification failed");
        }
    }

    /**
     * {@code resetPasswordWithOTP(email, otp, newPassword, userType)}: the code checked (a wrong one counts), then the
     * password set atomically under that same stored code, the lockout ended, and every session ended.
     */
    public void resetPasswordWithOtp(
            @Nullable Object email, @Nullable Object otp, @Nullable Object newPassword, @Nullable Object userType) {
        String password = JsValues.truthy(newPassword) ? JsValues.string(newPassword) : "";
        if (password.isEmpty() || password.length() < 8) {
            throw invalid("Password must be at least 8 characters long");
        }
        if (!CommonRules.strongPassword(password)) {
            throw invalid("Password must contain at least one uppercase letter, one lowercase letter, and one number");
        }
        Found found = findUserAcrossTypes(RegistrationService.normalizeEmail(email), userType, RESET_CODE_FIELDS);
        if (found == null) {
            log.warn("Password reset failed: user not found");
            throw invalid(INVALID_CODE_MESSAGE);
        }
        Document user = found.user();
        checkCode(user, otp, found.userType());

        String hashed = BcryptJs.hash(password, security.bcryptRounds());
        Map<String, Object> filter = new LinkedHashMap<>();
        filter.put("_id", user.get("_id"));
        filter.put("resetPasswordToken", user.get("resetPasswordToken"));
        filter.put("resetPasswordExpires", Map.of("$gt", now()));
        Map<String, Object> set = new LinkedHashMap<>();
        set.put("password", hashed);
        set.put("resetPasswordToken", null);
        set.put("resetPasswordExpires", null);
        set.put("resetPasswordAttempts", 0);
        set.put("loginAttempts", 0);
        set.put("lockUntil", null);
        Document updated = compat.findOneAndUpdate(
                mongo.getDb(), UserAccounts.modelFor(found.userType()), filter, Map.of("$set", set));
        if (updated == null) {
            throw invalid(INVALID_CODE_MESSAGE);
        }
        endSessions(Objects.requireNonNull(user.get("_id")), found.userType());
        resetLog.close(
                PasswordResetRequestKind.PASSWORD_RESET,
                found.userType(),
                user.get("_id"),
                PasswordResetRequestClosedReason.USED);
        notifications.passwordChanged(user);
        log.info("Password reset successful (userId={}, userType={})", user.get("_id"), found.userType());
    }

    /** {@code _endSessionsAfterPasswordChange}: every refresh token revoked, the logout recorded; best-effort. */
    void endSessions(Object userId, String userType) {
        try {
            refreshTokens.revokeAllForUser(JsValues.string(userId));
            revocations.recordLogout(JsValues.string(userId));
        } catch (RuntimeException e) {
            log.error("Failed to end sessions after password reset (userType={}): {}", userType, e.getMessage());
        }
    }

    /**
     * otp.service.js {@code verifyOTP(user, otp, userType)}: no code, an expired one or a wrong one is
     * {@link #INVALID_CODE_MESSAGE}; a wrong one is counted.
     */
    private boolean checkCode(Document user, @Nullable Object otp, String userType) {
        Object stored = user.get("resetPasswordToken");
        if (!JsValues.truthy(stored)) {
            log.warn("OTP verification failed: no code issued (userId={})", user.get("_id"));
            throw invalid(INVALID_CODE_MESSAGE);
        }
        Object expires = user.get("resetPasswordExpires");
        if (!JsValues.truthy(expires) || !(expires instanceof Date d) || clock.millis() > d.getTime()) {
            log.warn("OTP verification failed: code expired (userId={})", user.get("_id"));
            throw invalid(INVALID_CODE_MESSAGE);
        }
        String storedText = JsValues.string(stored);
        if (!codesMatch(storedText, otp)) {
            recordWrongGuess(user, Objects.requireNonNull(stored), userType);
            throw invalid(INVALID_CODE_MESSAGE);
        }
        log.info("OTP verified successfully (userId={})", user.get("_id"));
        return true;
    }

    /** {@code _codesMatch}: a hashed code compared by hash, a legacy plain one as stored; constant time. */
    static boolean codesMatch(String stored, @Nullable Object given) {
        String raw = given == null ? "" : JsValues.string(given);
        String candidate = HASHED.matcher(stored).matches() ? sha256(raw) : raw;
        return MessageDigest.isEqual(
                stored.getBytes(StandardCharsets.UTF_8), candidate.getBytes(StandardCharsets.UTF_8));
    }

    /** {@code _recordWrongGuess}: counted under the stored code; at the cap the code is discarded. Never throws. */
    private void recordWrongGuess(Document user, Object stored, String userType) {
        int maxAttempts = security.otpMaxAttempts() != 0 ? security.otpMaxAttempts() : DEFAULT_MAX_OTP_ATTEMPTS;
        String model = UserAccounts.modelFor(userType);
        try {
            Map<String, Object> filter = new LinkedHashMap<>();
            filter.put("_id", user.get("_id"));
            filter.put("resetPasswordToken", stored);
            Document updated = compat.findOneAndUpdate(
                    mongo.getDb(),
                    model,
                    filter,
                    Map.of("$inc", Map.of("resetPasswordAttempts", 1)),
                    "resetPasswordAttempts");
            double attempts =
                    updated != null && updated.get("resetPasswordAttempts") instanceof Number n ? n.doubleValue() : 0;
            log.warn("OTP verification failed: wrong code (userId={}, attempts={})", user.get("_id"), (long) attempts);
            if (attempts >= maxAttempts) {
                Map<String, Object> set = new LinkedHashMap<>();
                set.put("resetPasswordToken", null);
                set.put("resetPasswordExpires", null);
                set.put("resetPasswordAttempts", 0);
                compat.updateOne(mongo.getDb(), model, filter, Map.of("$set", set), false);
                log.warn("OTP discarded after too many wrong guesses (userId={})", user.get("_id"));
                resetLog.close(
                        PasswordResetRequestKind.PASSWORD_RESET,
                        userType,
                        user.get("_id"),
                        PasswordResetRequestClosedReason.TOO_MANY_GUESSES);
            }
        } catch (RuntimeException e) {
            log.error("Failed to record wrong OTP guess (userId={}): {}", user.get("_id"), e.getMessage());
        }
    }

    // ---- lookup ----------------------------------------------------------------------------------------------------

    /**
     * {@code findUserAcrossTypes(email, onlyType, options)}: a Player ID finds a player only; an address the first
     * account that owns it (player, coach, admin, judge account). Any error finds nothing.
     */
    @Nullable Found findUserAcrossTypes(@Nullable Object email, @Nullable Object onlyType, @Nullable String select) {
        try {
            if (!looksLikeEmail(email)) {
                if (JsValues.truthy(onlyType) && !"player".equals(onlyType)) {
                    return null;
                }
                Document user = accounts.findPlayerByLoginId(email, select);
                return user == null ? null : new Found(user, "player");
            }
            for (String type : LOOKUP_ORDER) {
                if (JsValues.truthy(onlyType) && !type.equals(onlyType)) {
                    continue;
                }
                Document user = accounts.findByEmail(type, email, select);
                if (user != null) {
                    return new Found(user, type);
                }
            }
            return null;
        } catch (RuntimeException e) {
            log.error("Find user across types error: {}", e.getMessage());
            return null;
        }
    }
}
