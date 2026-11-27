package com.mallakhamb.platform.web.edge;

import com.mallakhamb.platform.web.ExpressSendFilter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.regex.Pattern;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * createApp's HTTPS backstop, mounted only when {@code NODE_ENV} is {@code production}: a request whose
 * {@code X-Forwarded-Proto} is not exactly {@code https} is redirected to https on its own host, unless the Host is not
 * a host name (audit L6), which gets 400 {@code BAD_HOST}. The redirect is Express's {@code res.redirect}: 302,
 * {@code Location} through {@code encodeurl}, a body chosen by {@code res.format} (so {@code Vary: Accept}), sent with
 * {@code res.end} (no ETag). Caddy answers plain HTTP itself, so this is a backstop, as in Node.
 */
public class HttpsBackstopFilter extends OncePerRequestFilter {

    private static final Pattern SAFE_HOST = Pattern.compile("^[A-Za-z0-9.-]+(:\\d{1,5})?$");
    private static final String BAD_HOST =
            "{\"success\":false,\"error\":{\"message\":\"Bad Host header\",\"code\":\"BAD_HOST\"}}";

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if ("https".equals(request.getHeader("X-Forwarded-Proto"))) {
            chain.doFilter(request, response);
            return;
        }
        String host = request.getHeader("Host");
        if (host == null) {
            host = "";
        }
        if (!SAFE_HOST.matcher(host).matches()) {
            byte[] body = BAD_HOST.getBytes(StandardCharsets.UTF_8);
            response.setStatus(400);
            response.setHeader("Content-Type", "application/json; charset=utf-8");
            response.setContentLength(body.length);
            response.getOutputStream().write(body);
            return;
        }
        String query = request.getQueryString();
        String address =
                NodeHttp.encodeUrl("https://" + host + request.getRequestURI() + (query == null ? "" : "?" + query));
        response.setHeader("Location", address);
        String chosen = NodeHttp.accepts(emptyToNull(request.getHeader("Accept")), List.of("text/plain", "text/html"));
        NodeHttp.vary(response, "Accept");
        String body;
        if ("text/plain".equals(chosen)) {
            response.setHeader("Content-Type", "text/plain; charset=utf-8");
            body = "Found. Redirecting to " + address;
        } else if ("text/html".equals(chosen)) {
            response.setHeader("Content-Type", "text/html; charset=utf-8");
            body = "<p>Found. Redirecting to " + NodeHttp.escapeHtml(address) + "</p>";
        } else {
            body = "";
        }
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        response.setStatus(302);
        response.setContentLength(bytes.length);
        request.setAttribute(ExpressSendFilter.ENDED, true);
        if (!"HEAD".equals(request.getMethod())) {
            response.getOutputStream().write(bytes);
        }
    }

    private static @org.jspecify.annotations.Nullable String emptyToNull(@org.jspecify.annotations.Nullable String s) {
        return s == null || s.isEmpty() ? null : s;
    }
}
