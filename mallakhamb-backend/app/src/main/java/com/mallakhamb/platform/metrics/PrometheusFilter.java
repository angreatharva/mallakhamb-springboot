package com.mallakhamb.platform.metrics;

import com.mallakhamb.platform.access.AccessInterceptor;
import com.mallakhamb.platform.web.FilterOrder;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.DispatcherServlet;

/**
 * createApp's two layers ahead of CORS: {@code GET /metrics} behind its token (404 when METRICS_TOKEN is unset, 401 for
 * a wrong one), then prometheus.middleware.js timing every other request.
 */
class PrometheusFilter extends OncePerRequestFilter {

    /** prom-client's registry.contentType (Express sends its two parameters the other way round; Tomcat does not). */
    static final String CONTENT_TYPE = "text/plain; version=0.0.4; charset=utf-8";

    /** The scrape itself, the two probes that would dominate the counts, and the service root. */
    private static final Set<String> EXCLUDED = Set.of(
            "/", "/metrics", "/api/health/ping", "/api/health/live", "/api/v1/health/ping", "/api/v1/health/live");

    private static final Pattern SCRAPE = Pattern.compile("/metrics/?", Pattern.CASE_INSENSITIVE);

    private final Metrics metrics;
    private final RouteLabels labels;
    private final List<String> tokens;

    PrometheusFilter(Metrics metrics, RouteLabels labels, List<String> tokens) {
        this.metrics = metrics;
        this.labels = labels;
        this.tokens = tokens.stream().filter(t -> !t.isEmpty()).toList();
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String path = request.getRequestURI();
        String method = request.getMethod();
        if (("GET".equals(method) || "HEAD".equals(method))
                && SCRAPE.matcher(path).matches()) {
            scrape(request, response);
            return;
        }
        if (EXCLUDED.contains(path)) {
            chain.doFilter(request, response);
            return;
        }
        long start = System.nanoTime();
        int status = 500; // a throw leaves the container to answer 500
        try {
            chain.doFilter(request, response);
            status = response.getStatus();
        } catch (IOException e) {
            if ("ClientAbortException".equals(e.getClass().getSimpleName())) {
                status = 499;
            }
            throw e;
        } finally {
            // routed requests reached the DispatcherServlet; the rest were answered by a layer before routing
            boolean routed = request.getAttribute(DispatcherServlet.WEB_APPLICATION_CONTEXT_ATTRIBUTE) != null;
            String uri = routed
                    ? labels.label(method, path, (Integer) request.getAttribute(AccessInterceptor.REFUSED_STEP))
                    : labels.unrouted(path, request.getAttribute(FilterOrder.ERROR_BEFORE_ROUTING) != null);
            metrics.httpRequest(method, uri, status, (System.nanoTime() - start) / 1e9);
        }
    }

    private void scrape(HttpServletRequest request, HttpServletResponse response) throws IOException {
        response.setHeader("Cache-Control", "no-store");
        if (tokens.isEmpty()) {
            json(response, 404, "{\"success\":false,\"message\":\"Not found\"}");
            return;
        }
        if (!MetricsToken.matches(request.getHeader("Authorization"), tokens)) {
            response.setHeader("WWW-Authenticate", "Bearer realm=\"metrics\"");
            json(response, 401, "{\"success\":false,\"message\":\"Unauthorized\"}");
            return;
        }
        write(response, 200, CONTENT_TYPE, metrics.scrape());
    }

    private static void json(HttpServletResponse response, int status, String body) throws IOException {
        write(response, status, "application/json; charset=utf-8", body.getBytes(StandardCharsets.UTF_8));
    }

    private static void write(HttpServletResponse response, int status, String type, byte[] body) throws IOException {
        response.setStatus(status);
        response.setHeader("Content-Type", type);
        response.setContentLength(body.length);
        response.getOutputStream().write(body);
    }
}
