package com.mallakhamb.platform.access;

import com.mallakhamb.platform.json.JsJson;
import com.mallakhamb.platform.json.JsJsonHttpMessageConverter;
import com.mallakhamb.platform.security.auth.Authenticator;
import com.mallakhamb.platform.security.auth.Principal;
import com.mallakhamb.platform.web.CorrelationIdFilter;
import com.mallakhamb.platform.web.ErrorBody;
import com.mallakhamb.platform.web.body.BodyParserFilter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;

/**
 * A route's own middleware, where Node runs it: after routing (an unknown route stays a 404), in the order of the
 * route's chain ({@link RouteChains}, from Node's router): rate limiters, feature gates, {@code authenticate}, role
 * guards, competition scope and access, the lock. The module's steps (validation, uploads) come after, in the handler.
 * A route's {@link Requires} must name the capability Node's route has; a route Node does not have (a test probe)
 * runs its {@link Requires} alone.
 */
public class AccessInterceptor implements HandlerInterceptor {

    /** Request attribute: the index of the chain step that answered in place of the route (platform.metrics). */
    public static final String REFUSED_STEP = AccessInterceptor.class.getName() + ".refusedStep";

    private final Authenticator authenticator;
    private final RouteChains chains;
    private final CompetitionLock lock;
    private final RateLimits limits;
    private final Predicate<String> features;

    public AccessInterceptor(
            Authenticator authenticator,
            RouteChains chains,
            CompetitionLock lock,
            RateLimits limits,
            Predicate<String> features) {
        this.authenticator = authenticator;
        this.chains = chains;
        this.lock = lock;
        this.limits = limits;
        this.features = features;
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
        Object pattern = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
        String verb = "HEAD".equals(request.getMethod()) ? "GET" : request.getMethod(); // Express routes GET for HEAD
        RouteChains.Route route = pattern instanceof String p ? chains.find(verb, p) : null;
        if (route == null) {
            return requires == null || runRequires(requires.value(), request, response);
        }
        if (requires != null && requires.value() != route.capability()) {
            throw new IllegalStateException(route.operationId() + ": @Requires(" + requires.value()
                    + ") but Node's route is " + route.capability());
        }
        ServletRouteContext ctx = new ServletRouteContext(request);
        for (int i = 0; i < route.steps().size(); i++) {
            if (!run(route.steps().get(i), ctx, request, response)) {
                request.setAttribute(REFUSED_STEP, i);
                return false;
            }
        }
        return true;
    }

    private boolean run(
            RouteChains.Step step, RouteContext ctx, HttpServletRequest request, HttpServletResponse response)
            throws IOException {
        AccessMatrix.Refusal refusal = switch (step.step()) {
            case "limiter" -> limits.allow(String.valueOf(step.option("limiter")), request, response) ? null : STOP;
            case "featureGate" -> features.test(String.valueOf(step.option("feature"))) ? null : notFound();
            case "authenticate" -> authenticate(request, response);
            case "guard" ->
                AccessMatrix.check(NodeGuard.valueOf(String.valueOf(step.option("guard"))), Principal.of(request));
            case "competitionContext" -> CompetitionScope.validateContext(ctx);
            case "competitionAccess" -> CompetitionScope.requireAccess(ctx, step.option("param"), step.option("query"));
            case "lock" -> {
                try {
                    yield lock.check(ctx, step.option("param"));
                } catch (CompetitionLock.CastError e) {
                    // Node: next(CastError) -> errorHandler -> 400 INVALID_INPUT
                    BodyParserFilter.writeError(
                            response,
                            400,
                            ErrorBody.of(
                                    "INVALID_INPUT", 400, e.nodeMessage(), Map.of(), CorrelationIdFilter.of(request)));
                    yield STOP;
                }
            }
            default -> throw new IllegalStateException("unknown chain step " + step.step());
        };
        if (refusal != null && refusal.status() == ANSWERED) {
            return false;
        }
        if (refusal != null) {
            write(response, refusal.status(), refusal.body());
            return false;
        }
        return true;
    }

    /** Node's limiters give a hit back on 'finish', when the status is known. */
    @Override
    public void afterCompletion(
            HttpServletRequest request, HttpServletResponse response, Object handler, @Nullable Exception ex) {
        limits.finish(request, response);
    }

    /** A step that has already written its answer (a limiter's 429, the error handler's 400). */
    private static final int ANSWERED = 0;

    private static final AccessMatrix.Refusal STOP = new AccessMatrix.Refusal(ANSWERED, Map.of());

    private AccessMatrix.@Nullable Refusal authenticate(HttpServletRequest request, HttpServletResponse response) {
        return switch (authenticator.authenticate(request, response)) {
            case Authenticator.Refused r -> new AccessMatrix.Refusal(r.status(), r.body());
            case Authenticator.Authenticated a -> {
                request.setAttribute(Principal.ATTRIBUTE, a.principal());
                yield null;
            }
        };
    }

    /** A route Node does not have: its capability alone. */
    private boolean runRequires(Capability capability, HttpServletRequest request, HttpServletResponse response)
            throws IOException {
        if (!capability.requiresAuthentication()) {
            return true;
        }
        AccessMatrix.Refusal refusal = authenticate(request, response);
        if (refusal == null) {
            refusal = AccessMatrix.check(capability, Principal.of(request));
        }
        if (refusal != null) {
            write(response, refusal.status(), refusal.body());
            return false;
        }
        return true;
    }

    /** coach.routes.js's feature gate: {@code res.status(404).json({ success: false, message: 'Not found' })}. */
    private static AccessMatrix.Refusal notFound() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("success", false);
        body.put("message", "Not found");
        return new AccessMatrix.Refusal(404, body);
    }

    private static void write(HttpServletResponse response, int status, Map<String, Object> body) throws IOException {
        byte[] bytes = JsJson.stringify(body).getBytes(StandardCharsets.UTF_8);
        response.setStatus(status);
        response.setHeader("Content-Type", JsJsonHttpMessageConverter.CONTENT_TYPE);
        response.setContentLength(bytes.length);
        response.getOutputStream().write(bytes);
    }
}
