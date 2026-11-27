package com.mallakhamb.platform.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.security.SecureRandom;
import java.time.Clock;
import java.util.Collections;
import java.util.HexFormat;
import org.jspecify.annotations.Nullable;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Node's correlation middleware (middleware/correlation.middleware.js): the id is the request's
 * {@code x-correlation-id}, else its {@code x-request-id}, else {@code <Date.now()>-<16 hex>}; it is sent back as
 * {@code X-Correlation-ID}. The request also keeps Node's {@code req.originalUrl} (raw path and query, before any
 * rewriting), which error messages quote.
 *
 * <p>Node runs this after CORS and the body parser, so their refusals carry {@code correlationId: "unknown"} and no
 * header (finding F37); the security slice places this filter accordingly.
 */
public class CorrelationIdFilter extends OncePerRequestFilter {

    /** Request attribute: the correlation id (String). */
    public static final String CORRELATION_ID = CorrelationIdFilter.class.getName() + ".id";
    /** Request attribute: Node's {@code req.originalUrl} (String). */
    public static final String ORIGINAL_URL = CorrelationIdFilter.class.getName() + ".originalUrl";
    /** What Node's error handler writes when no id was assigned. */
    public static final String UNKNOWN = "unknown";

    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    public CorrelationIdFilter(Clock clock) {
        this.clock = clock;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        request.setAttribute(ORIGINAL_URL, originalUrl(request));
        String id = header(request, HeaderNames.REQ_X_CORRELATION_ID);
        if (id == null) {
            id = header(request, HeaderNames.REQ_X_REQUEST_ID);
        }
        if (id == null) {
            byte[] bytes = new byte[8];
            random.nextBytes(bytes);
            id = clock.millis() + "-" + HexFormat.of().formatHex(bytes);
        }
        request.setAttribute(CORRELATION_ID, id);
        response.setHeader(HeaderNames.RES_X_CORRELATION_ID, id);
        chain.doFilter(request, response);
    }

    /** Node's header value: repeated headers joined with ", "; empty counts as absent ({@code ||}). */
    private static @Nullable String header(HttpServletRequest request, String name) {
        String joined = String.join(", ", Collections.list(request.getHeaders(name)));
        return joined.isEmpty() ? null : joined;
    }

    /** {@code req.originalUrl}: the raw request target, query included. */
    public static String originalUrl(HttpServletRequest request) {
        Object kept = request.getAttribute(ORIGINAL_URL);
        if (kept instanceof String s) {
            return s;
        }
        String query = request.getQueryString();
        return query == null ? request.getRequestURI() : request.getRequestURI() + "?" + query;
    }

    /** The id this request was given, or {@link #UNKNOWN} (Node: {@code req.correlationId || req.id || 'unknown'}). */
    public static String of(HttpServletRequest request) {
        return request.getAttribute(CORRELATION_ID) instanceof String s ? s : UNKNOWN;
    }
}
