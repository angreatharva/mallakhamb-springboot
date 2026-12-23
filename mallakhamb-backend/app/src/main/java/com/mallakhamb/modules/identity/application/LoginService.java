package com.mallakhamb.modules.identity.application;

import com.mallakhamb.modules.identity.domain.BcryptJs;
import com.mallakhamb.modules.identity.domain.Lockout;
import com.mallakhamb.modules.identity.infrastructure.RefreshTokens;
import com.mallakhamb.modules.identity.infrastructure.UserAccounts;
import com.mallakhamb.platform.config.AppProperties;
import com.mallakhamb.platform.error.AuthenticationException;
import com.mallakhamb.platform.error.MessageKey;
import com.mallakhamb.platform.json.JsStrings;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.metrics.Metrics;
import com.mallakhamb.platform.security.AuthCookies;
import com.mallakhamb.platform.security.NodeCookies;
import com.mallakhamb.platform.security.auth.AccessTokens;
import com.mallakhamb.platform.security.auth.TokenService;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.bson.Document;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * The password logins: {@code AuthenticationService.login} (authentication.service.js:135-246) behind
 * {@code loginAdmin}, {@code loginSuperAdmin}, {@code loginCoach} and {@code loginPlayer}, and
 * {@code sendLoginResponse} (login-response.util.js:30-72). Held to {@code contract/login.json} (K64).
 */
@Service
public class LoginService {

    private static final Logger log = LoggerFactory.getLogger(LoginService.class);

    /** user-projection.util.js SENSITIVE_USER_FIELDS. */
    static final List<String> SENSITIVE_USER_FIELDS = List.of(
            "password",
            "resetPasswordToken",
            "resetPasswordExpires",
            "resetPasswordAttempts",
            "loginAttempts",
            "lockUntil",
            "playerDefaultPassword");

    /** setAccessTokenCookie's and setRefreshTokenCookie's default lifetimes. */
    static final long ACCESS_COOKIE_MS = 15L * 60 * 1000;

    static final long REFRESH_COOKIE_MS = 7L * 24 * 60 * 60 * 1000;

    private final UserAccounts accounts;
    private final RefreshTokens refreshTokens;
    private final TokenService tokens;
    private final Clock clock;
    private final boolean lockoutEnabled;
    private final Lockout.Policy policy;
    private final boolean productionLike;
    private final Metrics metrics;

    public LoginService(
            UserAccounts accounts,
            RefreshTokens refreshTokens,
            TokenService tokens,
            Clock clock,
            AppProperties properties,
            Metrics metrics) {
        this.metrics = metrics;
        this.accounts = accounts;
        this.refreshTokens = refreshTokens;
        this.tokens = tokens;
        this.clock = clock;
        this.lockoutEnabled = properties.security().accountRateLimitEnabled();
        this.policy = new Lockout.Policy(
                properties.security().maxLoginAttempts(), properties.security().lockoutDuration());
        String env = properties.server().nodeEnv();
        this.productionLike = "production".equals(env) || "staging".equals(env); // isProductionLike
    }

    /** {@code { user, token }}. */
    public record LoginResult(Map<String, Object> user, String token) {}

    /** {@code authenticationService.login(email, password, userType)}. */
    public LoginResult login(@Nullable Object email, @Nullable Object password, String userType) {
        String outcome = "failure";
        try {
            Object sanitizedEmail =
                    email instanceof String s ? JsStrings.trim(s).toLowerCase(Locale.ROOT) : email;
            Document user = findUserByType(sanitizedEmail, userType);
            if (user == null) {
                BcryptJs.equalizeFailedLoginTiming(password);
                log.warn("Login failed: User not found (userType={})", userType);
                throw new AuthenticationException(MessageKey.INVALID_CREDENTIALS);
            }
            Object id = user.get("_id");
            if (Boolean.FALSE.equals(user.get("isActive"))) {
                log.warn("Login failed: Account inactive (userId={}, userType={})", id, userType);
                throw new AuthenticationException(MessageKey.ACCOUNT_IS_INACTIVE);
            }
            long now = clock.millis();
            Lockout.State lockout = Lockout.check(lockoutEnabled, user.get("lockUntil"), now);
            if (lockout.isLocked()) {
                log.warn("Login failed: Account locked (userId={}, userType={})", id, userType);
                throw LoginRefused.authentication(Lockout.message(lockout.remainingMinutes()));
            }
            if (!BcryptJs.matches(password, user.get("password"))) {
                Lockout.Failed next = Lockout.nextFailedAttempt(
                        lockoutEnabled, user.get("loginAttempts"), user.get("lockUntil"), policy, now);
                accounts.persistLockoutState(userType, java.util.Objects.requireNonNull(id), next);
                log.warn(
                        "Login failed: Invalid password (userId={}, userType={}, locked={})",
                        id,
                        userType,
                        next.isLocked());
                if (next.isLocked()) {
                    throw LoginRefused.authentication(Lockout.message(next.remainingMinutes()));
                }
                throw new AuthenticationException(MessageKey.INVALID_CREDENTIALS);
            }
            if (JsValues.truthy(user.get("loginAttempts")) || JsValues.truthy(user.get("lockUntil"))) {
                accounts.clearLockoutState(userType, java.util.Objects.requireNonNull(id));
            }
            String token = tokens.generate(String.valueOf(id), userType, null, null, null);
            log.info("Login successful (userId={}, userType={})", id, userType);
            LoginResult result = new LoginResult(stripSensitiveFields(user), token);
            outcome = "success";
            return result;
        } catch (LoginRefused e) {
            outcome = "locked"; // the only refusal this method raises
            throw e;
        } catch (AuthenticationException e) {
            throw e;
        } catch (RuntimeException e) {
            log.error("Login error (userType={}): {}", userType, e.getMessage());
            throw new AuthenticationException(MessageKey.LOGIN_FAILED);
        } finally {
            metrics.login(userType, outcome);
        }
    }

    /** {@code superAdminService.loginSuperAdmin}: an admin login that only a super admin passes. */
    public LoginResult loginSuperAdmin(@Nullable Object email, @Nullable Object password) {
        LoginResult result = login(email, password, "admin");
        if (!"superadmin".equals(result.user().get("role"))) {
            throw LoginRefused.notFound("Super admin account");
        }
        return result;
    }

    /**
     * {@code findUserByType}: a player may sign in with a Player ID; nobody else has one. Any failure (a non-string
     * email, a cast error) is "no such account".
     */
    private @Nullable Document findUserByType(@Nullable Object email, String userType) {
        try {
            if (userType.equals("player") && !(email instanceof String s && s.contains("@"))) {
                return accounts.findPlayerByLoginId(email, UserAccounts.LOGIN_SELECT);
            }
            return accounts.findByEmail(userType, email, UserAccounts.LOGIN_SELECT);
        } catch (RuntimeException e) {
            log.error("Find user by type error (userType={}): {}", userType, e.getMessage());
            return null;
        }
    }

    /** {@code stripSensitiveFields(user)}: a copy without the credential, counter and reset fields. */
    public static Map<String, Object> stripSensitiveFields(Map<String, Object> user) {
        Map<String, Object> safe = new LinkedHashMap<>(user);
        SENSITIVE_USER_FIELDS.forEach(safe::remove);
        return safe;
    }

    /**
     * {@code sendLoginResponse({ res, data, userType, message })}: the role's access cookie, a new refresh record and
     * its cookie, then {@code { success: true, data[, message] }}.
     */
    public Map<String, Object> sendLoginResponse(
            HttpServletResponse res, Map<String, Object> data, String userType, @Nullable String message) {
        AuthCookies.Policy cookies = AuthCookies.crossSitePolicy(productionLike);
        Object token = data.get("token");
        if (JsValues.truthy(token)) {
            String role =
                    AuthCookies.ROLES.contains(userType) ? userType : AccessTokens.roleOfToken(String.valueOf(token));
            NodeCookies.set(
                    res,
                    clock,
                    AuthCookies.accessCookieName(role == null ? "" : role),
                    String.valueOf(token),
                    new NodeCookies.Options(ACCESS_COOKIE_MS, "/", true, cookies.secure(), cookies.sameSite()));
        }
        Object userObj = JsValues.or(
                data.get("user"),
                data.get("admin"),
                data.get("coach"),
                data.get("player"),
                data.get("judge"),
                data.get(userType));
        Object userId = JsValues.or(JsValues.get(userObj, "_id"), JsValues.get(userObj, "id"));
        Object competition = data.get("competition");
        Object competitionId =
                JsValues.or(JsValues.get(competition, "_id"), competition, JsValues.get(userObj, "competition"), null);
        RefreshTokens.Issued refresh = refreshTokens.generate(
                userId == null ? "" : JsValues.string(userId),
                userType,
                null,
                JsValues.truthy(competitionId) ? JsValues.string(competitionId) : null,
                null);
        NodeCookies.set(
                res,
                clock,
                AuthCookies.refreshCookieName(userType),
                refresh.token(),
                new NodeCookies.Options(
                        REFRESH_COOKIE_MS, "/api/auth/refresh", true, cookies.secure(), cookies.sameSite()));
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("success", true);
        body.put("data", data);
        if (message != null && !message.isEmpty()) {
            body.put("message", message);
        }
        return body;
    }

    /** {@code { user, token }} as the login services return it. */
    public static Map<String, Object> data(LoginResult result) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("user", result.user());
        data.put("token", result.token());
        return data;
    }
}
