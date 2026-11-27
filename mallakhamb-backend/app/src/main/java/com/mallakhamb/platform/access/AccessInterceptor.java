package com.mallakhamb.platform.access;

import com.mallakhamb.platform.json.JsJson;
import com.mallakhamb.platform.json.JsJsonHttpMessageConverter;
import com.mallakhamb.platform.security.auth.Authenticator;
import com.mallakhamb.platform.security.auth.Principal;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * A route's guards, where Node runs them: after routing (an unknown route is a 404, never a 401), as route
 * middleware. {@link Requires} names the capability; an authenticated one runs {@link Authenticator} (Node's
 * {@code authenticate}) and then each role guard ({@link AccessMatrix}), answering the first refusal.
 */
public class AccessInterceptor implements HandlerInterceptor {

    private final Authenticator authenticator;

    public AccessInterceptor(Authenticator authenticator) {
        this.authenticator = authenticator;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler)
            throws IOException {
        if (!(handler instanceof HandlerMethod method)) {
            return true;
        }
        Requires requires = AnnotatedElementUtils.findMergedAnnotation(method.getMethod(), Requires.class);
        if (requires == null) {
            requires = AnnotatedElementUtils.findMergedAnnotation(method.getBeanType(), Requires.class);
        }
        if (requires == null || !requires.value().requiresAuthentication()) {
            return true;
        }
        switch (authenticator.authenticate(request, response)) {
            case Authenticator.Refused r -> {
                write(response, r.status(), r.body());
                return false;
            }
            case Authenticator.Authenticated a -> request.setAttribute(Principal.ATTRIBUTE, a.principal());
        }
        AccessMatrix.Refusal refusal = AccessMatrix.check(requires.value(), Principal.of(request));
        if (refusal != null) {
            write(response, refusal.status(), refusal.body());
            return false;
        }
        return true;
    }

    private static void write(HttpServletResponse response, int status, Map<String, Object> body) throws IOException {
        byte[] bytes = JsJson.stringify(body).getBytes(StandardCharsets.UTF_8);
        response.setStatus(status);
        response.setHeader("Content-Type", JsJsonHttpMessageConverter.CONTENT_TYPE);
        response.setContentLength(bytes.length);
        response.getOutputStream().write(bytes);
    }
}
