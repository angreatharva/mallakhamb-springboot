package com.mallakhamb.platform.security.csrf;

import com.mallakhamb.platform.json.JsJson;
import com.mallakhamb.platform.json.JsJsonHttpMessageConverter;
import com.mallakhamb.platform.security.AuthCookies;
import com.mallakhamb.platform.security.NodeCookies;
import com.mallakhamb.platform.web.ApiRoutes;
import com.mallakhamb.platform.web.CorrelationIdFilter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * createApp's {@code createCsrfMiddleware()} (on unless CSRF_ENABLED=false), rule for rule:
 *
 * <ol>
 *   <li>GET, HEAD and OPTIONS pass;
 *   <li>Razorpay's webhook, POST at its two exact addresses: a server with no cookie and no way to get a token; its
 *       body is HMAC-signed and checked by {@code PaymentWebhooks};
 *   <li>a request with {@code Authorization: Bearer ...} passes (no ambient credentials to forge);
 *   <li>no {@code X-CSRF-Token}: 403 {@code CSRF_TOKEN_MISSING};
 *   <li>with the {@code csrf-token} cookie: the header must equal it (double submit), else {@code CSRF_TOKEN_INVALID};
 *   <li>no csrf cookie but a session cookie (iPhones drop third-party cookies, but not always all of them):
 *       {@code CSRF_TOKEN_MISSING};
 *   <li>no cookies at all: the header must be a token Node signed and that has not expired.
 * </ol>
 *
 * <p>The refusals are the middleware's own {@code res.json}, without a correlation id in the body.
 */
public class CsrfFilter extends OncePerRequestFilter {

    public static final String COOKIE = "csrf-token";
    public static final String HEADER = "x-csrf-token";
    private static final Set<String> SAFE_METHODS = Set.of("GET", "HEAD", "OPTIONS");
    private static final Set<String> WEBHOOK_PATHS =
            Set.of("/api" + ApiRoutes.RAZORPAY_WEBHOOK, "/api" + ApiRoutes.RAZORPAY_WEBHOOK_PUBLIC);

    private final CsrfTokens tokens;

    public CsrfFilter(CsrfTokens tokens) {
        this.tokens = tokens;
    }

    /** Express's req.path: the trailing-slash filter has already changed what getRequestURI answers. */
    private static String pathAsSent(HttpServletRequest request) {
        String url = CorrelationIdFilter.originalUrl(request);
        int query = url.indexOf('?');
        return query < 0 ? url : url.substring(0, query);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (SAFE_METHODS.contains(request.getMethod())) {
            chain.doFilter(request, response);
            return;
        }
        if ("POST".equals(request.getMethod()) && WEBHOOK_PATHS.contains(pathAsSent(request))) {
            chain.doFilter(request, response);
            return;
        }
        String auth = joined(request, "authorization");
        if (auth != null && auth.startsWith("Bearer ")) {
            chain.doFilter(request, response);
            return;
        }
        Map<String, Object> cookies = NodeCookies.of(request);
        Object cookieToken = cookies.get(COOKIE);
        String headerToken = joined(request, HEADER);
        if (headerToken == null || headerToken.isEmpty()) {
            reject(response, "CSRF_TOKEN_MISSING", "CSRF token missing");
            return;
        }
        if (truthy(cookieToken)) {
            if (CsrfTokens.safeCompare(cookieToken, headerToken)) {
                chain.doFilter(request, response);
            } else {
                reject(response, "CSRF_TOKEN_INVALID", "CSRF token invalid");
            }
            return;
        }
        if (hasAmbientAuthCookie(cookies)) {
            reject(response, "CSRF_TOKEN_MISSING", "CSRF token missing");
            return;
        }
        if (tokens.verifySigned(headerToken)) {
            chain.doFilter(request, response);
        } else {
            reject(response, "CSRF_TOKEN_INVALID", "CSRF token invalid");
        }
    }

    /** {@code hasAmbientAuthCookie}: the legacy pair, or any role's session cookie, with a value. */
    static boolean hasAmbientAuthCookie(Map<String, Object> cookies) {
        for (String name : cookies.keySet()) {
            if (AuthCookies.isAuthCookieName(name) && truthy(cookies.get(name))) {
                return true;
            }
        }
        return false;
    }

    private static boolean truthy(@Nullable Object v) {
        return v != null
                && !"".equals(v)
                && !Boolean.FALSE.equals(v)
                && !(v instanceof Double d && (d == 0 || d.isNaN()));
    }

    /** {@code req.headers[name]}: repeated headers joined with {@code ", "}. */
    private static @Nullable String joined(HttpServletRequest request, String name) {
        var values = Collections.list(request.getHeaders(name));
        return values.isEmpty() ? null : String.join(", ", values);
    }

    private static void reject(HttpServletResponse response, String code, String message) throws IOException {
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("message", message);
        error.put("code", code);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("success", false);
        body.put("error", error);
        byte[] bytes = JsJson.stringify(body).getBytes(StandardCharsets.UTF_8);
        response.setStatus(403);
        response.setHeader("Content-Type", JsJsonHttpMessageConverter.CONTENT_TYPE);
        response.setContentLength(bytes.length);
        response.getOutputStream().write(bytes);
    }
}
