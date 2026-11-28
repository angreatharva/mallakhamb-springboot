package com.mallakhamb.modules.identity.web;

import com.mallakhamb.modules.identity.application.SessionService;
import com.mallakhamb.platform.access.Capability;
import com.mallakhamb.platform.access.Requires;
import com.mallakhamb.platform.error.MessageKey;
import com.mallakhamb.platform.error.MessageTexts;
import com.mallakhamb.platform.security.NodeCookies;
import com.mallakhamb.platform.security.auth.AccessTokens;
import com.mallakhamb.platform.security.auth.Principal;
import com.mallakhamb.platform.web.ApiController;
import com.mallakhamb.platform.web.ApiRoutes;
import com.mallakhamb.platform.web.body.BodyParserFilter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;

/**
 * The session routes of auth.controller.js (I4): me, set-competition, refresh, logout. Hand-written until the
 * controller generator exists (milestone 2b). me, set-competition and logout run after {@code authenticate} (the
 * route chain); refresh has no chain and reads the role's refresh cookie itself.
 */
@ApiController
class SessionController {

    private final SessionService sessions;

    SessionController(SessionService sessions) {
        this.sessions = sessions;
    }

    private static Principal principal(HttpServletRequest request) {
        return Objects.requireNonNull(Principal.of(request), "authenticate runs first");
    }

    /** {@code requestRole(req)}: X-User-Type, else the path's role. */
    private static @Nullable String requestRole(HttpServletRequest request) {
        String query = request.getQueryString();
        return AccessTokens.requestRole(
                request.getHeader("X-User-Type"), request.getRequestURI() + (query == null ? "" : "?" + query));
    }

    /** auth.controller.js:116-126. */
    @GetMapping(ApiRoutes.AUTH_ME)
    @Requires(Capability.AUTHENTICATED)
    Map<String, Object> me(HttpServletRequest request) {
        Principal p = principal(request);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("success", true);
        body.put("data", sessions.me(p.user(), p.userType()));
        return body;
    }

    /** auth.controller.js:73-88. */
    @PostMapping(ApiRoutes.SET_COMPETITION)
    @Requires(Capability.AUTHENTICATED)
    Map<String, Object> setCompetition(HttpServletRequest request, HttpServletResponse response) {
        Principal p = principal(request);
        Object competitionId =
                request.getAttribute(BodyParserFilter.BODY) instanceof Map<?, ?> b ? b.get("competitionId") : null;
        Map<String, Object> data =
                sessions.setCompetition(Objects.requireNonNull(p.id()), p.userType(), competitionId, p.authTime());
        if (data.get("token") instanceof String token && !token.isEmpty()) {
            sessions.setAccessCookie(response, token, null);
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("success", true);
        body.put("data", data);
        return body;
    }

    /** auth.controller.js:209-250. */
    @PostMapping(ApiRoutes.AUTH_REFRESH)
    @Requires(Capability.PUBLIC)
    ResponseEntity<Map<String, Object>> refresh(HttpServletRequest request, HttpServletResponse response) {
        String asked = requestRole(request);
        Object raw = AccessTokens.readRefresh(NodeCookies.of(request), asked);
        if (!(raw instanceof String token) || token.isEmpty()) {
            return noRefreshToken();
        }
        SessionService.Rotated rotated = sessions.rotate(token);
        String role = !rotated.role().isEmpty() ? rotated.role() : AccessTokens.roleOfToken(rotated.accessToken());
        sessions.setAccessCookie(response, rotated.accessToken(), role);
        sessions.setRefreshCookie(response, rotated.refreshToken(), role);
        // an older single-session cookie of another role: its cookies are set, but this tab gets no session
        if (asked != null && role != null && !role.equals(asked)) {
            return noRefreshToken();
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("success", true);
        body.put("message", MessageTexts.format(MessageKey.TOKEN_REFRESHED_SUCCESSFULLY));
        body.put("data", Map.of("token", rotated.accessToken()));
        return ResponseEntity.ok(body);
    }

    /** The refusal the handler writes itself (no correlation id: it never reaches the error handler). */
    private static ResponseEntity<Map<String, Object>> noRefreshToken() {
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("message", MessageTexts.format(MessageKey.NO_REFRESH_TOKEN_PROVIDED));
        error.put("code", "NO_REFRESH_TOKEN");
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("success", false);
        body.put("error", error);
        return ResponseEntity.status(401).body(body);
    }

    /** auth.controller.js:185-199. */
    @PostMapping(ApiRoutes.AUTH_LOGOUT)
    @Requires(Capability.AUTHENTICATED)
    Map<String, Object> logout(HttpServletRequest request, HttpServletResponse response) {
        Principal p = principal(request);
        sessions.logout(Objects.requireNonNull(p.id()));
        String role = requestRole(request);
        sessions.clearAuthCookies(response, role != null ? role : p.userType());
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("success", true);
        body.put("message", MessageTexts.format(MessageKey.LOGGED_OUT_SUCCESSFULLY));
        return body;
    }
}
