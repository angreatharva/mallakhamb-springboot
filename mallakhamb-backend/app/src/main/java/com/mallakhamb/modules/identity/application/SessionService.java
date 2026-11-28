package com.mallakhamb.modules.identity.application;

import com.mallakhamb.modules.identity.infrastructure.RefreshTokens;
import com.mallakhamb.modules.identity.infrastructure.UserAccounts;
import com.mallakhamb.platform.access.CompetitionScope;
import com.mallakhamb.platform.config.AppProperties;
import com.mallakhamb.platform.error.AuthenticationException;
import com.mallakhamb.platform.error.MessageKey;
import com.mallakhamb.platform.error.MessageTexts;
import com.mallakhamb.platform.error.NotFoundException;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.mongo.MongooseCompat;
import com.mallakhamb.platform.security.AuthCookies;
import com.mallakhamb.platform.security.NodeCookies;
import com.mallakhamb.platform.security.auth.AccessTokens;
import com.mallakhamb.platform.security.auth.SessionRevocations;
import com.mallakhamb.platform.security.auth.TokenService;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Clock;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Service;

/**
 * What a signed-in session does after the login (auth.controller.js): {@code me}, {@code setCompetition}
 * (authenticationService.setCompetitionContext), {@code refresh} (tokenService.rotateRefreshToken) and
 * {@code logout}. Held to {@code contract/session.json} (K66).
 */
@Service
public class SessionService {

    private static final Logger log = LoggerFactory.getLogger(SessionService.class);

    /** MAX_SESSION_MS: a family ends 30 days after its sign-in, however often it is refreshed. */
    static final long MAX_SESSION_MS = 30L * 24 * 60 * 60 * 1000;

    private final RefreshTokens refreshTokens;
    private final UserAccounts accounts;
    private final TokenService tokens;
    private final SessionRevocations revocations;
    private final MongoTemplate mongo;
    private final MongooseCompat compat;
    private final Clock clock;
    private final boolean productionLike;

    public SessionService(
            RefreshTokens refreshTokens,
            UserAccounts accounts,
            TokenService tokens,
            SessionRevocations revocations,
            MongoTemplate mongo,
            MongooseCompat compat,
            Clock clock,
            AppProperties properties) {
        this.refreshTokens = refreshTokens;
        this.accounts = accounts;
        this.tokens = tokens;
        this.revocations = revocations;
        this.mongo = mongo;
        this.compat = compat;
        this.clock = clock;
        String env = properties.server().nodeEnv();
        this.productionLike = "production".equals(env) || "staging".equals(env);
    }

    /** {@code GET /auth/me}: the account without its sensitive fields, and the token's user type. */
    public Map<String, Object> me(Map<String, Object> user, String userType) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("user", LoginService.stripSensitiveFields(user));
        data.put("userType", userType);
        return data;
    }

    /**
     * {@code setCompetitionContext(userId, userType, competitionId, authTime)}: the competition must exist (not
     * deleted); a judge is sent to their own route; an admin must be assigned to it. Returns {@code { token,
     * competition }}.
     */
    public Map<String, Object> setCompetition(
            Object userId, String userType, @Nullable Object competitionId, @Nullable Object authTime) {
        Document competition = compat.findOne(
                mongo.getDb(),
                "Competition",
                compat.notDeleted("Competition", byId(competitionIdForQuery(competitionId))),
                null);
        if (competition == null) {
            throw new NotFoundException(MessageKey.COMPETITION_NOT_FOUND);
        }
        String type = userType.toLowerCase(Locale.ROOT);
        if (type.equals("judge")) {
            throw LoginRefused.authorization(
                    "Judges switch competitions through /api/judge/competition/:competitionId/set, "
                            + "which checks panel assignments.");
        }
        if (CompetitionScope.isCompetitionScoped(userType)) {
            Document admin = accounts.findById("admin", userId, null);
            if (!CompetitionScope.mayActOnCompetition(admin, userType, competitionId)) {
                log.warn("Competition context refused: not assigned (userId={}, userType={})", userId, userType);
                throw LoginRefused.authorization(
                        MessageTexts.format(MessageKey.YOU_ARE_NOT_ASSIGNED_TO_THIS_COMPETITION_D8127C));
            }
        }
        Long auth = authTime instanceof Number n && n.doubleValue() != 0 ? n.longValue() : null;
        String token = tokens.generate(
                JsValues.string(userId),
                userType,
                JsValues.truthy(competitionId) ? JsValues.string(competitionId) : null,
                null,
                auth);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("token", token);
        data.put("competition", competition);
        return data;
    }

    private static Map<String, Object> byId(@Nullable Object id) {
        Map<String, Object> filter = new LinkedHashMap<>();
        filter.put("_id", id);
        return filter;
    }

    /** {@code findById(id)}'s cast: none is {@code _id: null}; a non-ObjectId is the CastError Node answers 400. */
    private static @Nullable Object competitionIdForQuery(@Nullable Object id) {
        if (id == null) {
            return null;
        }
        if (id instanceof String s && s.length() == 24 && ObjectId.isValid(s)) {
            return new ObjectId(s);
        }
        throw LoginRefused.invalidInput("Invalid _id: " + JsValues.string(id));
    }

    /** {@code setAccessTokenCookie(res, token, isProduction[, maxAge, role])}. */
    public void setAccessCookie(HttpServletResponse res, String token, @Nullable String role) {
        AuthCookies.Policy policy = AuthCookies.crossSitePolicy(productionLike);
        String name = role != null && AuthCookies.ROLES.contains(role) ? role : AccessTokens.roleOfToken(token);
        NodeCookies.set(
                res,
                clock,
                AuthCookies.accessCookieName(name == null ? "" : name),
                token,
                new NodeCookies.Options(LoginService.ACCESS_COOKIE_MS, "/", true, policy.secure(), policy.sameSite()));
    }

    /** A rotation: the new access token and refresh token, and the session's role. */
    public record Rotated(String accessToken, String refreshToken, String role) {}

    /** {@code tokenService.rotateRefreshToken(rawToken)}. */
    public Rotated rotate(String raw) {
        String hash = RefreshTokens.hash(raw);
        Document record = refreshTokens.findByHash(hash);
        if (record == null) {
            log.warn("Refresh token not found");
            throw new AuthenticationException(MessageKey.INVALID_REFRESH_TOKEN);
        }
        if (JsValues.truthy(record.get("isUsed")) || JsValues.truthy(record.get("isRevoked"))) {
            log.warn("Refresh token reuse detected, revoking the family (userId={})", record.get("userId"));
            refreshTokens.revokeFamily(record.get("family"));
            throw new AuthenticationException(MessageKey.REFRESH_TOKEN_REUSE_DETECTED_PLEASE_LOG_IN);
        }
        long now = clock.millis();
        if (record.get("expiresAt") instanceof Date expires && expires.getTime() < now) {
            throw new AuthenticationException(MessageKey.REFRESH_TOKEN_EXPIRED);
        }
        // new Date(record.authTime || record.createdAt || Date.now())
        Object started = JsValues.or(record.get("authTime"), record.get("createdAt"));
        long authTime = started instanceof Date d ? d.getTime() : now;
        if (now - authTime >= MAX_SESSION_MS) {
            refreshTokens.revokeFamily(record.get("family"));
            throw new AuthenticationException(MessageKey.SESSION_EXPIRED_PLEASE_LOG_IN_AGAIN);
        }
        refreshTokens.markUsed(hash);
        String userType = JsValues.string(record.get("userType"));
        Object competitionId = record.get("competitionId");
        String access = tokens.generate(
                JsValues.string(record.get("userId")),
                userType.equals("superadmin") ? "admin" : userType, // identityTypeOf
                JsValues.truthy(competitionId) ? JsValues.string(competitionId) : null,
                null,
                Math.floorDiv(authTime, 1000L));
        RefreshTokens.Issued next = refreshTokens.generate(
                JsValues.string(record.get("userId")),
                userType,
                JsValues.string(record.get("family")),
                JsValues.truthy(competitionId) ? JsValues.string(competitionId) : null,
                new Date(authTime));
        log.info("Refresh token rotated (userId={}, userType={})", record.get("userId"), userType);
        return new Rotated(access, next.token(), userType);
    }

    /** {@code setRefreshTokenCookie(res, token, isProduction, undefined, role)}. */
    public void setRefreshCookie(HttpServletResponse res, String token, @Nullable String role) {
        AuthCookies.Policy policy = AuthCookies.crossSitePolicy(productionLike);
        NodeCookies.set(
                res,
                clock,
                AuthCookies.refreshCookieName(role == null ? "" : role),
                token,
                new NodeCookies.Options(
                        LoginService.REFRESH_COOKIE_MS, "/api/auth/refresh", true, policy.secure(), policy.sameSite()));
    }

    /** {@code authenticationService.logout} and {@code revokeAllRefreshTokens}: the session ends, everywhere. */
    public void logout(Object userId) {
        revocations.recordLogout(JsValues.string(userId));
        refreshTokens.revokeAllForUser(userId);
        log.info("Logout successful (userId={})", userId);
    }

    /** {@code clearAuthCookies(res, isProduction, role)}: the role's pair (every role's without one), then the legacy pair. */
    public void clearAuthCookies(HttpServletResponse res, @Nullable String role) {
        AuthCookies.Policy policy = AuthCookies.crossSitePolicy(productionLike);
        NodeCookies.Options root = new NodeCookies.Options(null, "/", true, policy.secure(), policy.sameSite());
        NodeCookies.Options refresh =
                new NodeCookies.Options(null, "/api/auth/refresh", true, policy.secure(), policy.sameSite());
        for (String r : role != null && !role.isEmpty() ? java.util.List.of(role) : AuthCookies.ROLES) {
            NodeCookies.clear(res, AuthCookies.accessCookieName(r), root);
            NodeCookies.clear(res, AuthCookies.refreshCookieName(r), refresh);
        }
        NodeCookies.clear(res, AuthCookies.ACCESS_TOKEN, root);
        NodeCookies.clear(res, AuthCookies.REFRESH_TOKEN, refresh);
    }
}
