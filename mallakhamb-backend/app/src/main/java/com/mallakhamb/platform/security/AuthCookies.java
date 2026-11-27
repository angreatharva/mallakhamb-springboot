package com.mallakhamb.platform.security;

import java.util.List;
import java.util.Map;

/**
 * Node's session cookie names (utils/security/cookie.util.js): one access/refresh pair per role
 * ({@code access_token_coach}, ...) and the legacy unscoped pair; and its cross-site policy (production: Secure and
 * SameSite=None, since the SPA is on another site; elsewhere SameSite=Lax).
 */
public final class AuthCookies {

    public static final String ACCESS_TOKEN = "access_token";
    public static final String REFRESH_TOKEN = "refresh_token";

    /** cookie.util's {@code ROLES}, in its order. */
    public static final List<String> ROLES = List.of("player", "coach", "judge", "admin", "superadmin");

    private AuthCookies() {}

    public static String accessCookieName(String role) {
        return ROLES.contains(role) ? ACCESS_TOKEN + "_" + role : ACCESS_TOKEN;
    }

    public static String refreshCookieName(String role) {
        return ROLES.contains(role) ? REFRESH_TOKEN + "_" + role : REFRESH_TOKEN;
    }

    /** {@code isAuthCookieName}. */
    public static boolean isAuthCookieName(String name) {
        if (name.equals(ACCESS_TOKEN) || name.equals(REFRESH_TOKEN)) {
            return true;
        }
        for (String r : ROLES) {
            if (name.equals(accessCookieName(r)) || name.equals(refreshCookieName(r))) {
                return true;
            }
        }
        return false;
    }

    /** {@code crossSiteCookiePolicy(isProduction)}: secure and SameSite. */
    public record Policy(boolean secure, String sameSite) {}

    public static Policy crossSitePolicy(boolean production) {
        return production ? new Policy(true, "none") : new Policy(false, "lax");
    }

    /** A cookie value is "there" as JS truthiness has it (an empty value is not). */
    static boolean present(Map<String, Object> cookies, String name) {
        Object v = cookies.get(name);
        return v != null
                && !"".equals(v)
                && !Boolean.FALSE.equals(v)
                && !(v instanceof Double d && (d == 0 || d.isNaN()));
    }
}
