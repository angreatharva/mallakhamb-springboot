package com.mallakhamb.platform.web.body;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * createApp's {@code mongoSanitize({ replaceWith: '_' })}, where Node mounts it (after CSRF), over {@code req.query} and
 * {@code req.body} ({@link MongoSanitize}). Node sanitises {@code req.headers} too: no header Node reads has a
 * {@code $} or {@code .} in its name. Too deep a body is the 500 Node's
 * stack overflow gives, with the correlation id (the correlation middleware ran by then).
 */
public class MongoSanitizeFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(MongoSanitizeFilter.class);

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (MongoSanitize.sanitize(com.mallakhamb.platform.web.query.NodeQuery.of(request))) {
            log.atWarn().addKeyValue("key", "query").log("Sanitized potentially malicious input");
        }
        if (MongoSanitize.sanitize(request.getAttribute(BodyParserFilter.BODY))) {
            log.atWarn()
                    .addKeyValue("key", "body")
                    .addKeyValue("path", request.getRequestURI())
                    .addKeyValue("method", request.getMethod())
                    .log("Sanitized potentially malicious input");
        }
        chain.doFilter(request, response);
    }
}
