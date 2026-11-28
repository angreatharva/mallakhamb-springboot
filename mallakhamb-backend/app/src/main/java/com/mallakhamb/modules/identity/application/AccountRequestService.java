package com.mallakhamb.modules.identity.application;

import com.mallakhamb.modules.identity.domain.BcryptJs;
import com.mallakhamb.modules.identity.infrastructure.AccountRequests;
import com.mallakhamb.modules.identity.infrastructure.UserAccounts;
import com.mallakhamb.platform.config.AppProperties;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.mongo.MongooseCompat;
import java.security.MessageDigest;
import java.time.Clock;
import java.util.Date;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import org.bson.Document;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Service;

/**
 * Coach approval for players with no email (account-request.service.js). I6c ports the reset half a player sees:
 * {@code openPasswordResetIfNoEmail} (called by forgot-password) and {@code completePasswordReset} (the coach's code).
 * Listing, approving and rejecting are I6e. Held to {@code contract/reset.json} (K73).
 */
@Service
public class AccountRequestService {

    private static final Logger log = LoggerFactory.getLogger(AccountRequestService.class);

    static final String PASSWORD_RESET = AccountRequests.PASSWORD_RESET;
    /** REQUEST_LIFETIME_MS: how long a request waits for a coach. */
    static final long REQUEST_LIFETIME_MS = 48L * 60 * 60 * 1000;

    static final int MAX_CODE_ATTEMPTS = 5;

    /** INVALID_RESET_MESSAGE: one answer for every failed coach-code reset. */
    public static final String INVALID_RESET_MESSAGE =
            "That Player ID and code do not match an approved reset. Check them, or ask your coach again.";

    private final MongoTemplate mongo;
    private final MongooseCompat compat;
    private final UserAccounts accounts;
    private final AccountRequests requests;
    private final PasswordResetService resets;
    private final Clock clock;
    private final AppProperties.Security security;

    public AccountRequestService(
            MongoTemplate mongo,
            MongooseCompat compat,
            UserAccounts accounts,
            AccountRequests requests,
            PasswordResetService resets,
            Clock clock,
            AppProperties properties) {
        this.mongo = mongo;
        this.compat = compat;
        this.accounts = accounts;
        this.requests = requests;
        this.resets = resets;
        this.clock = clock;
        this.security = properties.security();
    }

    /**
     * {@code openPasswordResetIfNoEmail(identifier)}: the Player ID of an active player with no email opens a reset
     * request for their coach, unless one is open. Silent either way, and never throws.
     */
    public void openPasswordResetIfNoEmail(@Nullable Object identifier) {
        try {
            if (!JsValues.truthy(identifier) || PasswordResetService.looksLikeEmail(identifier)) {
                return;
            }
            Document player = accounts.findPlayerByLoginId(identifier, null);
            if (player == null || Boolean.FALSE.equals(player.get("isActive"))) {
                return;
            }
            if (JsValues.truthy(player.get("email")) && !"none".equals(PasswordResetService.emailTypeOf(player))) {
                return;
            }
            if (requests.findOpen(Objects.requireNonNull(player.get("_id")), "player", PASSWORD_RESET, null) != null) {
                return;
            }
            Map<String, Object> request = new LinkedHashMap<>();
            request.put("kind", PASSWORD_RESET);
            request.put("userType", "player");
            request.put("user", player.get("_id"));
            request.put("status", "awaiting-coach");
            request.put("expiresAt", new Date(clock.millis() + REQUEST_LIFETIME_MS));
            requests.create(request);
            log.info("Coach password-reset request opened (playerId={})", player.get("_id"));
        } catch (RuntimeException e) {
            log.error("Could not open a coach password-reset request: {}", e.getMessage());
        }
    }

    /**
     * {@code completePasswordReset(identifier, code, newPassword)}: the Player ID and the coach's code against the
     * approved request; a wrong code counts (five void it); the request claimed before the password is written; every
     * session ended.
     */
    public void completePasswordReset(
            @Nullable Object identifier, @Nullable Object code, @Nullable Object newPassword) {
        Document player =
                PasswordResetService.looksLikeEmail(identifier) ? null : accounts.findPlayerByLoginId(identifier, null);
        Document request = player == null
                ? null
                : requests.findOpen(Objects.requireNonNull(player.get("_id")), "player", PASSWORD_RESET, "+codeHash");
        Date now = new Date(clock.millis());
        if (player == null
                || request == null
                || !"approved".equals(request.get("status"))
                || !(request.get("codeExpiresAt") instanceof Date expires)
                || !expires.after(now)) {
            throw PasswordResetService.invalid(INVALID_RESET_MESSAGE);
        }
        if (!sameHash(PasswordResetService.sha256(JsValues.string(code)), request.get("codeHash"))) {
            int attempts = (request.get("attempts") instanceof Number n ? n.intValue() : 0) + 1;
            Map<String, Object> set = new LinkedHashMap<>();
            set.put("attempts", attempts);
            if (attempts >= MAX_CODE_ATTEMPTS) {
                set.put("status", "expired");
                set.put("codeHash", null);
            }
            requests.updateById(Objects.requireNonNull(request.get("_id")), set);
            throw PasswordResetService.invalid(INVALID_RESET_MESSAGE);
        }

        Map<String, Object> claimFilter = new LinkedHashMap<>();
        claimFilter.put("_id", request.get("_id"));
        claimFilter.put("status", "approved");
        Map<String, Object> claim = new LinkedHashMap<>();
        claim.put("status", "done");
        claim.put("codeHash", null);
        if (requests.findOneAndSet(claimFilter, claim) == null) {
            throw PasswordResetService.invalid(INVALID_RESET_MESSAGE);
        }

        String hashed = BcryptJs.hash(JsValues.string(newPassword), security.bcryptRounds());
        Map<String, Object> set = new LinkedHashMap<>();
        set.put("password", hashed);
        set.put("loginAttempts", 0);
        set.put("lockUntil", null);
        compat.updateOne(mongo.getDb(), "Player", Map.of("_id", player.get("_id")), Map.of("$set", set), false);
        resets.endSessions(Objects.requireNonNull(player.get("_id")), "player");
        log.info("Password reset with a coach code (playerId={})", player.get("_id"));
    }

    /** {@code sameHash(a, b)}: both hex-decoded as Node's Buffer does (up to the first non-hex pair), same length, not empty. */
    static boolean sameHash(@Nullable Object a, @Nullable Object b) {
        byte[] left = hex(JsValues.truthy(a) ? JsValues.string(a) : "");
        byte[] right = hex(JsValues.truthy(b) ? JsValues.string(b) : "");
        return left.length == right.length && left.length > 0 && MessageDigest.isEqual(left, right);
    }

    /** {@code Buffer.from(s, 'hex')}: whole hex pairs from the start, stopping at the first that is not one. */
    static byte[] hex(String s) {
        int pairs = 0;
        while (pairs * 2 + 1 < s.length()
                && HexFormat.isHexDigit(s.charAt(pairs * 2))
                && HexFormat.isHexDigit(s.charAt(pairs * 2 + 1))) {
            pairs++;
        }
        return HexFormat.of().parseHex(s, 0, pairs * 2);
    }
}
