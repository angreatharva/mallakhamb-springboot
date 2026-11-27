package com.mallakhamb.platform.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ContentCachingResponseWrapper;

/**
 * What Express's {@code res.send} (express 4.22, {@code etag} 1.8, {@code fresh} 0.5) does to every body Node sends,
 * {@code res.json} included, done to every body Java sends:
 *
 * <ul>
 *   <li>a weak {@code ETag} of the bytes sent ({@code W/"<length hex>-<sha1 base64, 27 chars>"}) unless one is set;
 *   <li>a GET or HEAD whose {@code If-None-Match} matches it (or is {@code *}) and whose status is 2xx gets
 *       {@code 304} with no body and no {@code Content-Type} or {@code Content-Length}; {@code Cache-Control:
 *       no-cache} in the request turns that off, and {@code If-Modified-Since} never matches (no API response has a
 *       {@code Last-Modified});
 *   <li>a HEAD gets the headers only.
 * </ul>
 *
 * <p>A response with no body (Express's {@code res.end()}) gets no ETag. Browsers revalidate cached GETs this way,
 * so the SPA sees these 304s.
 */
public class ExpressSendFilter extends OncePerRequestFilter {

    @Override
    protected boolean shouldNotFilterErrorDispatch() {
        return false;
    }

    /**
     * Request attribute: the response was ended with {@code res.end} (a redirect, for one), not {@code res.send}, so
     * Express adds no ETag and makes no freshness check.
     */
    public static final String ENDED = ExpressSendFilter.class.getName() + ".ended";

    private static final Pattern NO_CACHE = Pattern.compile("(?:^|,)\\s*?no-cache\\s*?(?:,|$)");

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        ContentCachingResponseWrapper wrapper = new ContentCachingResponseWrapper(response);
        try {
            chain.doFilter(request, wrapper);
        } finally {
            send(request, wrapper);
        }
    }

    private static void send(HttpServletRequest request, ContentCachingResponseWrapper wrapper) throws IOException {
        if (request.isAsyncStarted()) {
            wrapper.copyBodyToResponse();
            return;
        }
        byte[] body = wrapper.getContentAsByteArray();
        if (body.length == 0 || request.getAttribute(ENDED) != null) {
            wrapper.copyBodyToResponse(); // res.end(): no send, so no ETag and no freshness check
            return;
        }
        if (wrapper.getHeader("ETag") == null) {
            wrapper.setHeader("ETag", etag(body));
        }
        String method = request.getMethod();
        int status = wrapper.getStatus();
        boolean getOrHead = "GET".equals(method) || "HEAD".equals(method);
        if (getOrHead
                && ((status >= 200 && status < 300) || status == 304)
                && fresh(request, wrapper.getHeader("ETag"))) {
            wrapper.setStatus(304);
        }
        if (wrapper.getStatus() == 304 || wrapper.getStatus() == 204) {
            wrapper.resetBuffer();
            HttpServletResponse raw = (HttpServletResponse) wrapper.getResponse();
            raw.setStatus(wrapper.getStatus());
            raw.setContentType(null);
            raw.setHeader("Content-Length", null);
            raw.setHeader("Transfer-Encoding", null);
            return;
        }
        if ("HEAD".equals(method)) {
            ((HttpServletResponse) wrapper.getResponse()).setContentLength(body.length);
            wrapper.resetBuffer();
            return;
        }
        wrapper.copyBodyToResponse();
    }

    /** {@code etag(body, { weak: true })}. */
    static String etag(byte[] body) {
        try {
            byte[] sha1 = MessageDigest.getInstance("SHA-1").digest(body);
            String hash = Base64.getEncoder().encodeToString(sha1).substring(0, 27);
            return "W/\"" + Integer.toHexString(body.length) + "-" + hash + "\"";
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** {@code fresh(req.headers, { etag })}: no {@code Last-Modified} is ever set, so a date condition is stale. */
    static boolean fresh(HttpServletRequest request, @Nullable String etag) {
        String modifiedSince = request.getHeader("If-Modified-Since");
        String noneMatch = request.getHeader("If-None-Match");
        if ((modifiedSince == null || modifiedSince.isEmpty()) && (noneMatch == null || noneMatch.isEmpty())) {
            return false;
        }
        String cacheControl = request.getHeader("Cache-Control");
        if (cacheControl != null
                && !cacheControl.isEmpty()
                && NO_CACHE.matcher(cacheControl).find()) {
            return false;
        }
        if (noneMatch != null && !noneMatch.isEmpty() && !"*".equals(noneMatch)) {
            if (etag == null) {
                return false;
            }
            boolean stale = true;
            for (String match : tokens(noneMatch)) {
                if (match.equals(etag) || match.equals("W/" + etag) || ("W/" + match).equals(etag)) {
                    stale = false;
                    break;
                }
            }
            if (stale) {
                return false;
            }
        }
        return modifiedSince == null || modifiedSince.isEmpty();
    }

    /** {@code parseTokenList}: split on spaces and commas. */
    private static java.util.List<String> tokens(String s) {
        java.util.List<String> out = new java.util.ArrayList<>();
        int start = 0;
        int end = 0;
        for (int i = 0; i < s.length(); i++) {
            switch (s.charAt(i)) {
                case ' ' -> {
                    if (start == end) {
                        start = end = i + 1;
                    }
                }
                case ',' -> {
                    out.add(s.substring(start, end));
                    start = end = i + 1;
                }
                default -> end = i + 1;
            }
        }
        out.add(s.substring(start, end));
        return out;
    }
}
