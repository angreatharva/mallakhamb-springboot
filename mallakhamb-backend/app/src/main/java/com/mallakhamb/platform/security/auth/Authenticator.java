package com.mallakhamb.platform.security.auth;

import com.mallakhamb.kernel.number.JsNumber;
import com.mallakhamb.platform.security.AuthCookies;
import com.mallakhamb.platform.security.NodeCookies;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Node's {@code authenticate} (middleware/auth.middleware.js {@code createAuthMiddleware}), step for step:
 *
 * <ol>
 *   <li>the token: the role's session cookie (it outranks the header), else {@code Authorization: Bearer};
 *   <li>none: 401 {@code NO_TOKEN}; one that does not verify: 401 with TokenService's message;
 *   <li>a cookie session and a Bearer token of another user: 401 {@code IDENTITY_MISMATCH};
 *   <li>issued before the user's last logout: 401 {@code TOKEN_INVALIDATED_LOGOUT};
 *   <li>no such account: 401 {@code USER_NOT_FOUND}; {@code isActive: false}: 401 {@code ACCOUNT_INACTIVE};
 *   <li>the principal, the token's competition as {@code user.currentCompetition}, the user type's extension;
 *   <li>a token 12 hours old is rotated: a new access cookie and {@code X-New-Token};
 *   <li>anything thrown on the way: 500 {@code AUTH_ERROR}.
 * </ol>
 *
 * <p>Its refusals are its own {@code res.json}: {@code { success, message, error: { message, code } }}.
 */
public final class Authenticator {

    /** What {@code authenticate} answered. */
    public sealed interface Outcome permits Authenticated, Refused {}

    public record Authenticated(Principal principal) implements Outcome {}

    /** Status and Node's body, in its key order. */
    public record Refused(int status, Map<String, Object> body) implements Outcome {}

    private static final Logger log = LoggerFactory.getLogger(Authenticator.class);
    static final String MISMATCH = "This tab is signed in as a different user than the browser session. "
            + "Sign in again in this tab, or use a separate browser profile per user.";
    private static final long ACCESS_COOKIE_MS = 15L * 60 * 1000;

    private final TokenService tokens;
    private final SessionRevocations revocations;
    private final UserDirectory users;
    private final Map<String, SessionExtension> extensions = new LinkedHashMap<>();
    private final Clock clock;
    private final boolean productionLike;

    public Authenticator(
            TokenService tokens,
            SessionRevocations revocations,
            UserDirectory users,
            List<SessionExtension> extensions,
            Clock clock,
            String nodeEnv) {
        this.tokens = tokens;
        this.revocations = revocations;
        this.users = users;
        extensions.forEach(e -> this.extensions.put(e.userType(), e));
        this.clock = clock;
        this.productionLike = "production".equals(nodeEnv) || "staging".equals(nodeEnv); // isProductionLike
    }

    public Outcome authenticate(HttpServletRequest request, HttpServletResponse response) {
        try {
            return run(request, response);
        } catch (Exception e) {
            log.atError()
                    .setCause(e)
                    .addKeyValue("path", request.getRequestURI())
                    .log("Authentication middleware error");
            return refuse(500, "Authentication failed", "AUTH_ERROR");
        }
    }

    private Outcome run(HttpServletRequest request, HttpServletResponse response) throws Exception {
        Map<String, Object> cookies = NodeCookies.of(request);
        String originalUrl = com.mallakhamb.platform.web.CorrelationIdFilter.originalUrl(request);
        Object token = AccessTokens.readAccess(
                cookies, AccessTokens.requestRole(request.getHeader("x-user-type"), originalUrl));
        boolean fromCookie = AccessTokens.truthy(token);
        String authorization = request.getHeader("Authorization");
        if (!fromCookie) {
            token = authorization != null && authorization.startsWith("Bearer ") ? authorization.substring(7) : null;
        }
        if (!AccessTokens.truthy(token)) {
            log.atWarn().addKeyValue("path", request.getRequestURI()).log("Authentication failed: No token provided");
            return refuse(401, "No token, authorization denied", "NO_TOKEN");
        }
        Object decoded;
        try {
            decoded = tokens.verify(token);
        } catch (TokenService.InvalidToken e) {
            log.atWarn()
                    .addKeyValue("tokenSource", fromCookie ? "cookie" : "header")
                    .log("Authentication failed: Invalid token");
            return refuse(401, e.getMessage() == null ? "Token is not valid" : e.getMessage(), "AUTHENTICATION_ERROR");
        }
        Map<?, ?> claims = decoded instanceof Map<?, ?> m ? m : Map.of();
        Object userId = claims.get("userId");

        if (fromCookie && authorization != null && authorization.startsWith("Bearer ")) {
            String headerToken = authorization.substring(7);
            if (!headerToken.isEmpty() && !headerToken.equals(token)) {
                Object headerUserId = null;
                try {
                    if (tokens.verify(headerToken) instanceof Map<?, ?> h) {
                        headerUserId = h.get("userId");
                    }
                } catch (TokenService.InvalidToken e) {
                    headerUserId = null;
                }
                if (headerUserId != null
                        && userId != null
                        && !jsString(headerUserId).equals(jsString(userId))) {
                    log.atWarn().log("Authentication failed: cookie and Authorization header disagree");
                    return refuse(401, MISMATCH, "IDENTITY_MISMATCH");
                }
            }
        }

        Object iat = claims.get("iat");
        if (userId != null && iat instanceof Double issuedAt && revocations.isLoggedOut(jsString(userId), issuedAt)) {
            log.atWarn().log("Authentication failed: Token invalidated after logout");
            return refuse(401, "Session ended. Please log in again.", "TOKEN_INVALIDATED_LOGOUT");
        }

        Object userType = claims.get("userType");
        Map<String, Object> found = users.findById(userType, userId);
        if (found == null) {
            log.atWarn().log("Authentication failed: User not found");
            return refuse(401, "User not found", "USER_NOT_FOUND");
        }
        if (Boolean.FALSE.equals(found.get("isActive"))) {
            log.atWarn().log("Authentication failed: User inactive");
            return refuse(401, "Account is inactive", "ACCOUNT_INACTIVE");
        }
        Map<String, Object> user = new LinkedHashMap<>(found);
        Object authTime = AccessTokens.truthy(claims.get("auth_time")) ? claims.get("auth_time") : iat;
        Object competitionId = claims.get("competitionId");
        if (AccessTokens.truthy(competitionId)) {
            user.put("currentCompetition", competitionId);
        }
        List<Map<String, Object>> assignments = List.of();
        SessionExtension extension = userType instanceof String t ? extensions.get(t) : null;
        if (extension != null) {
            assignments = List.copyOf(extension.extend(request, user, claims));
        }
        String type = String.valueOf(userType);
        Principal principal = new Principal(user, type, authTime, assignments, claims);

        String rotated = tokens.rotateIfNeeded(claims);
        if (rotated != null) {
            AuthCookies.Policy policy = AuthCookies.crossSitePolicy(productionLike);
            String role = AccessTokens.roleOfToken(rotated);
            NodeCookies.set(
                    response,
                    clock,
                    AuthCookies.accessCookieName(role == null ? "" : role),
                    rotated,
                    new NodeCookies.Options(ACCESS_COOKIE_MS, "/", true, policy.secure(), policy.sameSite()));
            response.setHeader("X-New-Token", rotated);
        }
        return new Authenticated(principal);
    }

    /** {@code String(value)} for a claim. */
    static String jsString(Object v) {
        return v instanceof Double d ? JsNumber.toString(d) : String.valueOf(v);
    }

    private static Refused refuse(int status, String message, String code) {
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("message", message);
        error.put("code", code);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("success", false);
        body.put("message", message);
        body.put("error", error);
        return new Refused(status, body);
    }

    /** The principal's claims, for callers that need one ({@code competitionId}, for example). */
    static @Nullable Object claim(Principal p, String name) {
        return p.claims().get(name);
    }
}
