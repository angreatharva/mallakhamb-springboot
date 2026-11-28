package com.mallakhamb.platform.access.limits;

import com.mallakhamb.platform.access.RateLimits;
import com.mallakhamb.platform.json.JsJson;
import com.mallakhamb.platform.json.JsJsonHttpMessageConverter;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.security.NodeCookies;
import com.mallakhamb.platform.security.auth.AccessTokens;
import com.mallakhamb.platform.security.auth.Principal;
import com.mallakhamb.platform.security.auth.TokenService;
import com.mallakhamb.platform.web.CorrelationIdFilter;
import com.mallakhamb.platform.web.body.BodyParserFilter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.servlet.HandlerMapping;

/**
 * Node's limiters on servlet requests ({@link NodeLimiters}): the bucket from {@code req.ip}, the body, the user (the
 * principal, else the session token, resolved once per request as Node caches {@code req.rateLimitUserId}), or the
 * route; the RateLimit headers on the response; the 429 the limiter's handler sends; the hit given back after a
 * successful response.
 */
public final class ServletRateLimits implements RateLimits {

    private static final Logger log = LoggerFactory.getLogger(ServletRateLimits.class);
    private static final String USER_ID = ServletRateLimits.class.getName() + ".userId";
    private static final String GIVE_BACK = ServletRateLimits.class.getName() + ".giveBack";
    private static final Object NONE = new Object();

    private final NodeLimiters limiters;
    private final TokenService tokens;

    public ServletRateLimits(NodeLimiters limiters, TokenService tokens) {
        this.limiters = limiters;
        this.tokens = tokens;
    }

    @Override
    public boolean knows(String limiter) {
        return limiters.knows(limiter);
    }

    @Override
    public boolean allow(String name, HttpServletRequest request, HttpServletResponse response) throws IOException {
        NodeRateLimiter limiter = limiters.get(name);
        if (limiter == null) {
            return true;
        }
        NodeRateLimiter.Hit hit = limiter.hit(new NodeRateLimiter.Request() {
            @Override
            public String ip() {
                return NodeIp.of(request);
            }

            @Override
            public @Nullable Object body() {
                return request.getAttribute(BodyParserFilter.BODY);
            }

            @Override
            public @Nullable String userId() {
                return resolveUserId(request);
            }

            @Override
            public String routePath() {
                Object pattern = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
                String p = pattern instanceof String s ? s : request.getRequestURI();
                return p.startsWith("/api/v1/") ? "/api/" + p.substring("/api/v1/".length()) : p;
            }
        });
        if (hit == null) {
            return true;
        }
        hit.headers().forEach(response::setHeader);
        if (hit.giveBack() != null) {
            giveBacks(request).add(hit.giveBack());
        }
        if (!hit.refused()) {
            return true;
        }
        log.atWarn()
                .addKeyValue("limiter", name)
                .addKeyValue("path", request.getRequestURI())
                .log("Rate limit exceeded");
        byte[] bytes = JsJson.stringify(limiter.refusalBody()).getBytes(StandardCharsets.UTF_8);
        response.setStatus(429);
        response.setHeader("Content-Type", JsJsonHttpMessageConverter.CONTENT_TYPE);
        response.setContentLength(bytes.length);
        response.getOutputStream().write(bytes);
        return false;
    }

    @Override
    public void finish(HttpServletRequest request, HttpServletResponse response) {
        if (response.getStatus() < 400 && request.getAttribute(GIVE_BACK) instanceof List<?> list) {
            list.forEach(r -> ((Runnable) r).run());
        }
    }

    @SuppressWarnings("unchecked")
    private static List<Runnable> giveBacks(HttpServletRequest request) {
        if (!(request.getAttribute(GIVE_BACK) instanceof List<?>)) {
            request.setAttribute(GIVE_BACK, new ArrayList<Runnable>());
        }
        return (List<Runnable>) request.getAttribute(GIVE_BACK);
    }

    /** createUserRateLimitMiddleware's {@code resolveUserId}: req.user._id, else the session token's userId. */
    private @Nullable String resolveUserId(HttpServletRequest request) {
        Object cached = request.getAttribute(USER_ID);
        if (cached != null) {
            return cached == NONE ? null : (String) cached;
        }
        String userId = null;
        Principal principal = Principal.of(request);
        if (principal != null && JsValues.truthy(principal.id())) {
            userId = String.valueOf(principal.id());
        } else {
            Map<String, Object> cookies = NodeCookies.of(request);
            Object token = AccessTokens.readAccess(
                    cookies,
                    AccessTokens.requestRole(
                            request.getHeader("x-user-type"), CorrelationIdFilter.originalUrl(request)));
            if (!JsValues.truthy(token)) {
                String auth = request.getHeader("Authorization");
                token = auth != null && auth.startsWith("Bearer ") ? auth.substring(7) : null;
            }
            if (JsValues.truthy(token)) {
                try {
                    if (tokens.verify(token) instanceof Map<?, ?> claims && claims.get("userId") != null) {
                        userId = JsValues.string(claims.get("userId"));
                    }
                } catch (TokenService.InvalidToken e) {
                    userId = null;
                }
            }
        }
        request.setAttribute(USER_ID, userId == null ? NONE : userId);
        return userId;
    }
}
