package com.mallakhamb.realtime.socketio;

import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.security.NodeCookies;
import com.mallakhamb.platform.security.auth.AccessTokens;
import com.mallakhamb.platform.security.auth.SessionRevocations;
import com.mallakhamb.platform.security.auth.TokenService;
import com.mallakhamb.platform.security.auth.UserDirectory;
import com.socketio4j.socketio.AuthTokenListener;
import com.socketio4j.socketio.AuthTokenResult;
import com.socketio4j.socketio.AuthorizationListener;
import com.socketio4j.socketio.AuthorizationResult;
import com.socketio4j.socketio.HandshakeData;
import com.socketio4j.socketio.SocketIOClient;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * socket.manager.js's two checks (03 §3.1 S3–S5):
 *
 * <ul>
 *   <li>the Engine.IO handshake ({@code allowRequest}): in production or staging with an origin list, an Origin not on
 *       it is refused (no Origin is allowed);
 *   <li>the v4 CONNECT packet ({@code io.use}): the token from {@code auth.token}, else the role cookie named by {@code
 *       auth.userType}; verified, issued after the user's last logout, the account there and active. A refusal is
 *       CONNECT_ERROR {@code { message }}, as Node's {@code next(new Error(message))}.
 * </ul>
 *
 * On success the socket carries {@code userId}, {@code userType} and {@code competitionId}, and Node's connection work
 * runs ({@code onConnected}): the connect listener fires before this check, so it can't hold that work (S8).
 */
final class SocketAuthenticator implements AuthorizationListener, AuthTokenListener {

    private static final Logger log = LoggerFactory.getLogger(SocketAuthenticator.class);

    static final String USER_ID = "userId";
    static final String USER_TYPE = "userType";
    static final String COMPETITION_ID = "competitionId";

    private final boolean strictOrigin;
    private final List<String> origins;
    private final TokenService tokens;
    private final SessionRevocations revocations;
    private final UserDirectory users;
    private final Consumer<SocketIOClient> onConnected;

    SocketAuthenticator(
            String nodeEnv,
            List<String> origins,
            TokenService tokens,
            SessionRevocations revocations,
            UserDirectory users,
            Consumer<SocketIOClient> onConnected) {
        this.strictOrigin = ("production".equals(nodeEnv) || "staging".equals(nodeEnv)) && !origins.isEmpty();
        this.origins = origins;
        this.tokens = tokens;
        this.revocations = revocations;
        this.users = users;
        this.onConnected = onConnected;
    }

    @Override
    public AuthorizationResult getAuthorizationResult(HandshakeData data) {
        String origin = data.getHttpHeaders().get("Origin");
        if (!strictOrigin || origin == null || origin.isEmpty() || origins.contains(origin)) {
            return AuthorizationResult.SUCCESSFUL_AUTHORIZATION;
        }
        log.atWarn().log("Socket connection refused: origin not allowed");
        return AuthorizationResult.FAILED_AUTHORIZATION;
    }

    @Override
    public AuthTokenResult getAuthTokenResult(Object authData, SocketIOClient client) {
        try {
            Map<?, ?> auth = authData instanceof Map<?, ?> m ? m : Map.of();
            Object token = auth.get("token");
            if (!JsValues.truthy(token)) {
                String header = client.getHandshakeData().getHttpHeaders().get("Cookie");
                if (header != null && !header.isEmpty()) {
                    Object userType = auth.get("userType");
                    token = AccessTokens.readAccess(
                            NodeCookies.parse(header),
                            AccessTokens.requestRole(userType == null ? null : JsValues.string(userType), ""));
                }
            }
            if (!JsValues.truthy(token)) {
                log.atWarn().log("Socket connection attempt without token");
                return refuse("Authentication token required");
            }
            Object decoded;
            try {
                decoded = tokens.verify(token);
            } catch (TokenService.InvalidToken e) {
                return refuse(e.getMessage() == null ? "Authentication failed" : e.getMessage());
            }
            Map<?, ?> claims = decoded instanceof Map<?, ?> m ? m : Map.of();
            Object userId = claims.get("userId");
            if (userId != null
                    && claims.get("iat") instanceof Double iat
                    && revocations.isLoggedOut(JsValues.string(userId), iat)) {
                log.atWarn().log("Socket connection rejected: token invalidated after logout");
                return refuse("Session ended. Please log in again.");
            }
            if (userId != null) {
                Map<String, Object> user = users.findById(claims.get("userType"), userId);
                if (user == null || Boolean.FALSE.equals(user.get("isActive"))) {
                    log.atWarn().log("Socket connection rejected: account missing or inactive");
                    return refuse("Account is inactive");
                }
            }
            // the store holds no nulls: an absent attribute reads as null
            Object userType = claims.get("userType");
            Object competitionId = claims.get("competitionId");
            if (userId != null) {
                client.set(USER_ID, JsValues.string(userId));
            }
            if (userType != null) {
                client.set(USER_TYPE, JsValues.string(userType));
            }
            if (JsValues.truthy(competitionId)) {
                client.set(COMPETITION_ID, JsValues.string(competitionId));
            }
            onConnected.accept(client);
            return AuthTokenResult.AUTH_TOKEN_RESULT_SUCCESS;
        } catch (RuntimeException e) {
            log.atError().setCause(e).log("Socket authentication failed");
            return refuse("Authentication failed");
        }
    }

    private static AuthTokenResult refuse(String message) {
        return new AuthTokenResult(false, Map.of("message", message));
    }

    static @Nullable String attr(SocketIOClient client, String key) {
        return client.get(key);
    }
}
