package com.mallakhamb.platform.web.edge;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.List;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * createApp's first two layers: {@code generateNonceMiddleware} (16 random bytes, base64, per request) and
 * {@code createHelmetMiddleware} (Helmet 8): the headers Node's Helmet sets, in its order, from
 * {@link NodeHeaders} ({@code {nonce}} filled in). Development's CSP allows inline and eval scripts instead of the
 * nonce, as Node's does; every other NODE_ENV gets production's list.
 */
public class HelmetFilter extends OncePerRequestFilter {

    /** Request attribute: {@code res.locals.nonce}. */
    public static final String NONCE = HelmetFilter.class.getName() + ".nonce";

    private final List<NodeHeaders.Header> headers;
    private final int nonceBytes;
    private final SecureRandom random = new SecureRandom();

    public HelmetFilter(NodeHeaders node, String nodeEnv) {
        this.headers = "development".equals(nodeEnv) ? node.helmetDevelopment() : node.helmetProduction();
        this.nonceBytes = node.nonceBytes();
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        byte[] bytes = new byte[nonceBytes];
        random.nextBytes(bytes);
        String nonce = Base64.getEncoder().encodeToString(bytes);
        request.setAttribute(NONCE, nonce);
        for (NodeHeaders.Header h : headers) {
            response.setHeader(h.name(), h.value().replace("{nonce}", nonce));
        }
        chain.doFilter(request, response);
    }
}
