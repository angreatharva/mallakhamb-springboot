package com.mallakhamb.platform.security.auth;

import com.mallakhamb.platform.security.AuthCookies;
import com.mallakhamb.platform.web.body.V8Json;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * Which session a request carries (utils/security/cookie.util.js): {@code requestRole} (the {@code X-User-Type}
 * header, else the path), {@code readAccessCookie} / {@code readRefreshCookie} (the role's cookie, else the legacy one;
 * with no role, the one role cookie present, never a guess between two), and {@code roleOfToken}.
 */
public final class AccessTokens {

    private static final List<Map.Entry<Pattern, String>> PATH_ROLES = List.of(
            Map.entry(Pattern.compile("^/api/superadmin(/|$)"), "superadmin"),
            Map.entry(Pattern.compile("^/api/admin(/|$)"), "admin"),
            Map.entry(Pattern.compile("^/api/coach(es)?(/|$)"), "coach"),
            Map.entry(Pattern.compile("^/api/judges?(/|$)"), "judge"),
            Map.entry(Pattern.compile("^/api/players?(/|$)"), "player"));

    private AccessTokens() {}

    /** {@code requestRole(req)}. */
    public static @Nullable String requestRole(@Nullable String userTypeHeader, String originalUrl) {
        String header = userTypeHeader == null
                ? ""
                : com.mallakhamb.platform.json.JsStrings.trim(userTypeHeader).toLowerCase(Locale.ROOT);
        if (AuthCookies.ROLES.contains(header)) {
            return header;
        }
        String path = originalUrl.split("\\?", -1)[0];
        for (Map.Entry<Pattern, String> e : PATH_ROLES) {
            if (e.getKey().matcher(path).find()) {
                return e.getValue();
            }
        }
        return null;
    }

    /** {@code readAccessCookie(req)}: a token from the right cookie, or null. */
    public static @Nullable Object readAccess(Map<String, Object> cookies, @Nullable String role) {
        Object token = pick(cookies, role, true);
        if (token != null
                && truthy(token)
                && role != null
                && !token.equals(cookies.get(AuthCookies.accessCookieName(role)))) {
            String own = roleOfToken(token);
            if (own != null && !own.equals(role)) {
                return null;
            }
        }
        return token;
    }

    /** {@code readRefreshCookie(req)}. */
    public static @Nullable Object readRefresh(Map<String, Object> cookies, @Nullable String role) {
        return pick(cookies, role, false);
    }

    /** {@code pickSessionCookie}. */
    private static @Nullable Object pick(Map<String, Object> jar, @Nullable String role, boolean access) {
        String legacy = access ? AuthCookies.ACCESS_TOKEN : AuthCookies.REFRESH_TOKEN;
        if (role != null) {
            Object own = jar.get(name(role, access));
            if (truthy(own)) {
                return own;
            }
            Object old = jar.get(legacy);
            return truthy(old) ? old : null;
        }
        List<Object> present = new ArrayList<>();
        for (String r : AuthCookies.ROLES) {
            Object v = jar.get(name(r, access));
            if (truthy(v)) {
                present.add(v);
            }
        }
        if (present.size() == 1) {
            return present.getFirst();
        }
        if (present.size() > 1) {
            return null;
        }
        Object old = jar.get(legacy);
        return truthy(old) ? old : null;
    }

    private static String name(String role, boolean access) {
        return access ? AuthCookies.accessCookieName(role) : AuthCookies.refreshCookieName(role);
    }

    /** {@code roleOfToken(token)}: the payload's userType when it is a role, else null. */
    public static @Nullable String roleOfToken(Object token) {
        String[] parts = String.valueOf(token).split("\\.", -1);
        if (parts.length < 2) {
            return null;
        }
        try {
            Object payload = V8Json.parse(new String(JwtCodec.nodeBase64(parts[1]), StandardCharsets.UTF_8));
            Object type = payload instanceof Map<?, ?> m ? m.get("userType") : null;
            return type instanceof String s && AuthCookies.ROLES.contains(s) ? s : null;
        } catch (V8Json.SyntaxError e) {
            return null;
        }
    }

    static boolean truthy(@Nullable Object v) {
        if (v == null || "".equals(v) || Boolean.FALSE.equals(v)) {
            return false;
        }
        return !(v instanceof Double d) || (d != 0 && !d.isNaN());
    }
}
