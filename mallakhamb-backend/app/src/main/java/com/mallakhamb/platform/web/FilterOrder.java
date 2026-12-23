package com.mallakhamb.platform.web;

import org.springframework.core.Ordered;

/**
 * The servlet filter order, which is Node's middleware order (infrastructure/createApp.js), so a request is refused
 * by the same layer, with the same headers, as Node refuses it. The gaps leave room for the layers the security
 * slice adds (Helmet's headers and nonce, compression, the HTTPS backstop, metrics, CORS, cookies, CSRF).
 *
 * <ol>
 *   <li>nonce, Helmet, compression (security slice);
 *   <li>{@link #EXPRESS_SEND}: Express's {@code res.send} (ETag, 304, charset), inside compression (which wraps
 *       {@code res.write}, so the ETag is the uncompressed body's) and around every layer that answers with a body;
 *   <li>HTTPS backstop, metrics, CORS (security slice);
 *   <li>{@link #BODY_PARSER}: {@code express.json}: its refusals carry no correlation id;
 *   <li>{@link #CORRELATION}, then {@link #TRAILING_SLASH} (Express's non-strict routing);
 *   <li>cookies, CSRF (security slice);
 *   <li>{@link #MONGO_SANITIZE}.
 * </ol>
 */
public final class FilterOrder {

    public static final int HELMET = Ordered.HIGHEST_PRECEDENCE + 20;
    public static final int COMPRESSION = Ordered.HIGHEST_PRECEDENCE + 30;
    public static final int EXPRESS_SEND = Ordered.HIGHEST_PRECEDENCE + 35;
    public static final int HTTPS_BACKSTOP = Ordered.HIGHEST_PRECEDENCE + 40;
    public static final int METRICS = Ordered.HIGHEST_PRECEDENCE + 50;
    public static final int CORS = Ordered.HIGHEST_PRECEDENCE + 60;
    public static final int BODY_PARSER = Ordered.HIGHEST_PRECEDENCE + 70;
    public static final int CORRELATION = Ordered.HIGHEST_PRECEDENCE + 100;
    public static final int TRAILING_SLASH = Ordered.HIGHEST_PRECEDENCE + 110;
    public static final int COOKIES = Ordered.HIGHEST_PRECEDENCE + 120;
    public static final int CSRF = Ordered.HIGHEST_PRECEDENCE + 130;
    public static final int MONGO_SANITIZE = Ordered.HIGHEST_PRECEDENCE + 140;

    /**
     * Request attribute: a layer before routing refused with Node's {@code next(err)} (a bad body, a CORS origin), not
     * with an answer of its own. Express has set the API mount by then, which the metrics {@code uri} label shows.
     */
    public static final String ERROR_BEFORE_ROUTING = FilterOrder.class.getName() + ".errorBeforeRouting";

    private FilterOrder() {}
}
