package com.mallakhamb.modules.identity.application;

import com.mallakhamb.modules.identity.domain.BcryptJs;
import com.mallakhamb.modules.identity.infrastructure.AccountRequests;
import com.mallakhamb.modules.identity.infrastructure.UserAccounts;
import com.mallakhamb.platform.audit.AuditLogs;
import com.mallakhamb.platform.config.AppProperties;
import com.mallakhamb.platform.error.ApiException;
import com.mallakhamb.platform.error.ErrorCode;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.mongo.MongooseCompat;
import java.security.MessageDigest;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Date;
import java.util.HexFormat;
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
 * Coach approval for players with no email (account-request.service.js): the player's half
 * ({@code openPasswordResetIfNoEmail}, called by forgot-password, and {@code completePasswordReset}, the coach's code;
 * I6c, {@code contract/reset.json}, K73) and the deciding half (the coach's and the super admin's lists, approve and
 * reject; I6e, {@code contract/requests.json}, K75).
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
    private final AccountService accountService;
    private final AuditLogs auditLogs;
    private final Clock clock;
    private final AppProperties.Security security;

    public AccountRequestService(
            MongoTemplate mongo,
            MongooseCompat compat,
            UserAccounts accounts,
            AccountRequests requests,
            PasswordResetService resets,
            AccountService accountService,
            AuditLogs auditLogs,
            Clock clock,
            AppProperties properties) {
        this.mongo = mongo;
        this.compat = compat;
        this.accounts = accounts;
        this.requests = requests;
        this.resets = resets;
        this.accountService = accountService;
        this.auditLogs = auditLogs;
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

    // ---- the coach's and the super admin's side (I6e)
    // ----------------------------------------------------------------

    /** RESET_CODE_LIFETIME_MS: how long the code a coach hands over stays usable. */
    static final long RESET_CODE_LIFETIME_MS = 24L * 60 * 60 * 1000;

    /** The statuses that wait on a person. */
    static final List<String> WAITING = List.of("awaiting-coach", "approved");

    /** COACH_RELATION. */
    static final String COACH_RELATION = "Coach";

    private static final java.security.SecureRandom RANDOM = new java.security.SecureRandom();

    /** Who decides: a coach (as their team's main coach) or a super admin. */
    public record Approver(Object userId, String userType) {}

    /** {@code isCoachRegistered(player)}. */
    static boolean isCoachRegistered(@Nullable Map<String, Object> player) {
        if (player == null) {
            return false;
        }
        Object guardian = player.get("guardian");
        return JsValues.truthy(player.get("registeredByCoach"))
                || (guardian instanceof Map<?, ?> g && COACH_RELATION.equals(g.get("relation")));
    }

    /** {@code listForCoach(coachId)}: open requests from players on any of the coach's active teams. */
    public List<Map<String, Object>> listForCoach(Object coachId) {
        Map<String, Object> tq = new LinkedHashMap<>();
        tq.put("coach", coachId);
        tq.put("isActive", true);
        List<Object> teamIds = new ArrayList<>();
        for (Document t : compat.find(mongo.getDb(), "Team", compat.notDeleted("Team", tq), null)) {
            teamIds.add(t.get("_id"));
        }
        if (teamIds.isEmpty()) {
            return List.of();
        }
        Map<String, Object> pq = new LinkedHashMap<>();
        pq.put("team", Map.of("$in", teamIds));
        List<Object> ids = new ArrayList<>();
        for (Document p : compat.find(mongo.getDb(), "Player", compat.notDeleted("Player", pq), "_id")) {
            ids.add(p.get("_id"));
        }
        Map<String, Object> criteria = new LinkedHashMap<>();
        criteria.put("user", Map.of("$in", ids));
        return listOpen(criteria);
    }

    /** {@code listForSuperAdmin()}: every open request except those from players a coach registered. */
    public List<Map<String, Object>> listForSuperAdmin() {
        Map<String, Object> clause = new LinkedHashMap<>();
        Map<String, Object> byCoach = new LinkedHashMap<>();
        Map<String, Object> notNull = new LinkedHashMap<>();
        notNull.put("$ne", null);
        byCoach.put("registeredByCoach", notNull);
        Map<String, Object> coachGuardian = new LinkedHashMap<>();
        coachGuardian.put("guardian.relation", COACH_RELATION);
        clause.put("$or", List.of(byCoach, coachGuardian));
        List<Object> excluded = new ArrayList<>();
        for (Document p : compat.find(mongo.getDb(), "Player", compat.notDeleted("Player", clause), "_id")) {
            excluded.add(p.get("_id"));
        }
        Map<String, Object> criteria = new LinkedHashMap<>();
        if (!excluded.isEmpty()) {
            criteria.put("user", Map.of("$nin", excluded));
        }
        return listOpen(criteria);
    }

    /** {@code _listOpen(criteria)}: oldest first, at most 200, each with its player. */
    private List<Map<String, Object>> listOpen(Map<String, Object> criteria) {
        Map<String, Object> q = new LinkedHashMap<>(criteria);
        q.put("userType", "player");
        q.put("status", Map.of("$in", WAITING));
        q.put("expiresAt", Map.of("$gt", new Date(clock.millis())));
        List<Document> found = compat.find(
                mongo.getDb(),
                "AccountRequest",
                compat.notDeleted("AccountRequest", q),
                null,
                new Document("createdAt", 1));
        List<Document> open = found.size() > 200 ? found.subList(0, 200) : found;
        if (open.isEmpty()) {
            return List.of();
        }
        List<Object> users = new ArrayList<>();
        open.forEach(r -> users.add(r.get("user")));
        Map<String, Object> pq = new LinkedHashMap<>();
        pq.put("_id", Map.of("$in", users));
        List<Document> players = compat.find(
                mongo.getDb(), "Player", compat.notDeleted("Player", pq), "firstName lastName loginId team");
        compat.populate(mongo.getDb(), "Player", players, "team");
        Map<String, Document> byId = new LinkedHashMap<>();
        for (Document p : players) {
            byId.put(JsValues.string(p.get("_id")), p);
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (Document r : open) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", r.get("_id"));
            putIfPresent(item, "kind", r);
            putIfPresent(item, "status", r);
            putIfPresent(item, "createdAt", r);
            putIfPresent(item, "expiresAt", r);
            if (AccountRequests.EMAIL_CHANGE.equals(r.get("kind"))) {
                putIfPresent(item, "newEmail", r);
                putIfPresent(item, "newEmailType", r);
            }
            if ("approved".equals(r.get("status"))) {
                putIfPresent(item, "codeExpiresAt", r);
            }
            Document player = byId.getOrDefault(JsValues.string(r.get("user")), new Document());
            Map<String, Object> p = new LinkedHashMap<>();
            if (player.containsKey("_id")) {
                p.put("id", player.get("_id"));
            }
            putIfPresent(p, "firstName", player);
            putIfPresent(p, "lastName", player);
            putIfPresent(p, "loginId", player);
            Object team = player.get("team") instanceof Map<?, ?> t ? t.get("name") : null;
            p.put("team", JsValues.truthy(team) ? team : null);
            item.put("player", p);
            out.add(item);
        }
        return out;
    }

    /** A value JSON would show: present on the document (a null shown as null; absent is undefined, left out). */
    private static void putIfPresent(Map<String, Object> out, String key, Map<String, Object> from) {
        if (from.containsKey(key)) {
            out.put(key, from.get(key));
        }
    }

    /** {@code _loadOpen(requestId)}: a player's request still waiting on a person, or 404 "Request not found". */
    private Document loadOpen(Object requestId) {
        Map<String, Object> q = new LinkedHashMap<>();
        q.put("_id", requestId);
        q.put("userType", "player");
        q.put("status", Map.of("$in", WAITING));
        q.put("expiresAt", Map.of("$gt", new Date(clock.millis())));
        Document request =
                compat.findOne(mongo.getDb(), "AccountRequest", compat.notDeleted("AccountRequest", q), null);
        if (request == null) {
            throw ApiException.of(ErrorCode.NOT_FOUND, "Request not found", Map.of());
        }
        return request;
    }

    /**
     * {@code _assertMayDecide(request, approver)}: a super admin for any player except one a coach registered; a coach
     * only for a player on one of their teams now.
     */
    private void assertMayDecide(Document request, Approver approver) {
        Object user = request.get("user");
        Document player = user == null ? null : accounts.findById("player", user, "team registeredByCoach guardian");
        if (approver.userType().equals("superadmin")) {
            if (isCoachRegistered(player)) {
                throw ApiException.of(
                        ErrorCode.AUTHORIZATION_ERROR, "This player’s requests are decided by their coach", Map.of());
            }
            return;
        }
        if (!approver.userType().equals("coach")) {
            throw ApiException.of(
                    ErrorCode.AUTHORIZATION_ERROR,
                    "Only the player’s coach or a super admin can decide this",
                    Map.of());
        }
        Document team = player != null && JsValues.truthy(player.get("team"))
                ? compat.findById(mongo.getDb(), "Team", Objects.requireNonNull(player.get("team")), null)
                : null;
        if (team == null || !JsValues.string(team.get("coach")).equals(JsValues.string(approver.userId()))) {
            throw ApiException.of(ErrorCode.AUTHORIZATION_ERROR, "This player is not on your team", Map.of());
        }
    }

    /** {@code _audit(approver, action, request, details)}: best-effort. */
    private void audit(Approver approver, String action, Document request, Map<String, Object> details) {
        try {
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("requestId", JsValues.string(request.get("_id")));
            d.put("kind", request.get("kind"));
            d.putAll(details);
            auditLogs.logAction(new AuditLogs.Entry(
                    approver.userId(), approver.userType(), action, "player", JsValues.string(request.get("user")), d));
        } catch (RuntimeException e) {
            log.error("Could not write the audit log for an account request: {}", e.getMessage());
        }
    }

    private Map<String, Object> decided(Approver approver) {
        Map<String, Object> by = new LinkedHashMap<>();
        by.put("user", approver.userId());
        by.put("userType", approver.userType());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("decidedBy", by);
        out.put("decidedAt", new Date(clock.millis()));
        return out;
    }

    /**
     * {@code approve(requestId, approver)}: a password reset gets a one-time code (24 h; approving again voids the old
     * one), returned in the clear this once; a verified email addition is applied now.
     */
    public Map<String, Object> approve(Object requestId, Approver approver) {
        Document request = loadOpen(requestId);
        assertMayDecide(request, approver);
        Object id = Objects.requireNonNull(request.get("_id"));
        if (PASSWORD_RESET.equals(request.get("kind"))) {
            String code = String.valueOf(100000 + RANDOM.nextInt(900000));
            Date codeExpiresAt = new Date(clock.millis() + RESET_CODE_LIFETIME_MS);
            long requestExpires = request.get("expiresAt") instanceof Date d ? d.getTime() : Long.MIN_VALUE;
            Map<String, Object> set = decided(approver);
            set.put("status", "approved");
            set.put("codeHash", PasswordResetService.sha256(code));
            set.put("codeExpiresAt", codeExpiresAt);
            set.put("attempts", 0);
            set.put("expiresAt", new Date(Math.max(requestExpires, codeExpiresAt.getTime())));
            requests.updateById(id, set);
            audit(approver, "account-request.approve", request, Map.of());
            log.info("Coach password reset approved (requestId={}, approver={})", id, approver.userType());
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("status", "approved");
            out.put("code", code);
            out.put("codeExpiresAt", codeExpiresAt);
            return out;
        }
        if (AccountRequests.EMAIL_CHANGE.equals(request.get("kind"))
                && "awaiting-coach".equals(request.get("status"))) {
            Document player = accounts.findById("player", Objects.requireNonNull(request.get("user")), null);
            if (player == null) {
                throw ApiException.of(ErrorCode.NOT_FOUND, "Player not found", Map.of());
            }
            Object playerId = Objects.requireNonNull(player.get("_id"));
            accountService.assertAddressFree(playerId, "player", request.get("newEmail"), request.get("newEmailType"));
            accountService.applyEmailChange(player, "player", request);
            requests.updateById(id, decided(approver));
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("newEmail", request.get("newEmail"));
            audit(approver, "account-request.approve", request, details);
            return Map.of("status", "done");
        }
        throw PasswordResetService.invalid("This request has nothing left to approve");
    }

    /** {@code reject(requestId, approver)}: turned down, any code voided. */
    public Map<String, Object> reject(Object requestId, Approver approver) {
        Document request = loadOpen(requestId);
        assertMayDecide(request, approver);
        Map<String, Object> set = new LinkedHashMap<>();
        set.put("status", "rejected");
        set.put("codeHash", null);
        set.putAll(decided(approver));
        requests.updateById(Objects.requireNonNull(request.get("_id")), set);
        audit(approver, "account-request.reject", request, Map.of());
        return Map.of("status", "rejected");
    }
}
