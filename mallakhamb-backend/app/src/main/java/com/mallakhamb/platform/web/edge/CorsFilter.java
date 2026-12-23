package com.mallakhamb.platform.web.edge;

import com.mallakhamb.platform.error.ErrorCode;
import com.mallakhamb.platform.web.CorrelationIdFilter;
import com.mallakhamb.platform.web.ErrorBody;
import com.mallakhamb.platform.web.FilterOrder;
import com.mallakhamb.platform.web.body.BodyParserFilter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * createApp's {@code createCorsMiddleware} ({@code cors} 2.8.6 with an origin callback): in production and staging an
 * Origin outside CORS_ORIGINS is refused with Node's error handler (403 {@code AUTHORIZATION_ERROR} "Not allowed by
 * CORS", no CORS headers, {@code correlationId: "unknown"}), on preflights too; a request without Origin, an allowed
 * one, and every origin in other environments get the request's Origin reflected, with credentials. A preflight is
 * answered here (204, {@code Content-Length: 0}); anything else goes on. Header values and order: {@link NodeHeaders}.
 */
public class CorsFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(CorsFilter.class);

    private final NodeHeaders.Cors cors;
    private final boolean restricted;
    private final List<String> origins;
    private final String nodeEnv;

    public CorsFilter(NodeHeaders node, String nodeEnv, List<String> origins) {
        this.cors = node.cors();
        this.nodeEnv = nodeEnv;
        this.restricted = "production".equals(nodeEnv) || "staging".equals(nodeEnv);
        this.origins = List.copyOf(origins);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String origin = request.getHeader("Origin");
        if (origin != null && origin.isEmpty()) {
            origin = null; // the callback's !origin
        }
        if (origin != null && restricted && !origins.contains(origin)) {
            log.atWarn()
                    .addKeyValue("origin", origin)
                    .addKeyValue("nodeEnv", nodeEnv)
                    .log("CORS blocked request");
            request.setAttribute(FilterOrder.ERROR_BEFORE_ROUTING, true);
            BodyParserFilter.writeError(
                    response,
                    403,
                    ErrorBody.of(
                            ErrorCode.AUTHORIZATION_ERROR,
                            403,
                            "Not allowed by CORS",
                            Map.of(),
                            CorrelationIdFilter.UNKNOWN));
            return;
        }
        String requestOrigin = request.getHeader("Origin");
        if (requestOrigin != null && !requestOrigin.isEmpty()) {
            response.setHeader("Access-Control-Allow-Origin", requestOrigin);
        }
        NodeHttp.vary(response, "Origin");
        response.setHeader("Access-Control-Allow-Credentials", cors.credentials());
        if ("OPTIONS".equals(request.getMethod().toUpperCase(Locale.ROOT))) {
            response.setHeader("Access-Control-Allow-Methods", cors.methods());
            response.setHeader("Access-Control-Allow-Headers", cors.allowedHeaders());
            response.setHeader("Access-Control-Max-Age", cors.maxAge());
            response.setHeader("Access-Control-Expose-Headers", cors.exposedHeaders());
            response.setStatus(cors.preflightStatus());
            response.setHeader("Content-Length", "0");
            return;
        }
        response.setHeader("Access-Control-Expose-Headers", cors.exposedHeaders());
        chain.doFilter(request, response);
    }
}
