package com.mallakhamb.modules.competition.web;

import static com.mallakhamb.platform.web.validation.BodyChain.body;

import com.mallakhamb.modules.competition.application.CompetitionRequestService;
import com.mallakhamb.platform.access.Capability;
import com.mallakhamb.platform.access.Requires;
import com.mallakhamb.platform.access.limits.NodeIp;
import com.mallakhamb.platform.access.limits.NodeRateLimiter;
import com.mallakhamb.platform.config.AppProperties;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.security.auth.Principal;
import com.mallakhamb.platform.web.ApiController;
import com.mallakhamb.platform.web.ApiEnvelope;
import com.mallakhamb.platform.web.ApiRoutes;
import com.mallakhamb.platform.web.body.BodyParserFilter;
import com.mallakhamb.platform.web.validation.BodyChain;
import com.mallakhamb.platform.web.validation.CommonRules;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;

/**
 * competition-request.routes.js: the public form, and the Super Admin's list and decisions. The form's limiter is its
 * own (5 an hour per address, always on but in a test environment); a refused form is not counted.
 */
@ApiController
class CompetitionRequestController {

    private final CompetitionRequestService service;
    private final @Nullable NodeRateLimiter limiter;

    CompetitionRequestController(CompetitionRequestService service, AppProperties properties, Clock clock) {
        this.service = service;
        this.limiter = "test".equals(properties.server().nodeEnv())
                ? null
                : new NodeRateLimiter(
                        "competition-requests",
                        60 * 60 * 1000L,
                        5,
                        r -> NodeIp.key(r.ip()),
                        true,
                        "Too many requests from this connection. Please try again in an hour.",
                        "RATE_LIMIT_EXCEEDED",
                        clock);
    }

    @PostMapping(ApiRoutes.PUBLIC_COMPETITION_REQUEST)
    ResponseEntity<?> submit(HttpServletRequest request, HttpServletResponse response) {
        if (limiter == null) {
            return submit(request);
        }
        NodeRateLimiter.Hit hit = Objects.requireNonNull(limiter.hit(new NodeRateLimiter.Request() {
            @Override
            public String ip() {
                return NodeIp.of(request);
            }

            @Override
            public @Nullable Object body() {
                return null;
            }

            @Override
            public @Nullable String userId() {
                return null;
            }

            @Override
            public String routePath() {
                return request.getRequestURI();
            }
        }));
        hit.headers().forEach(response::setHeader);
        boolean counted = false;
        try {
            if (hit.refused()) {
                return ResponseEntity.status(429).body(limiter.refusalBody());
            }
            ResponseEntity<?> sent = submit(request);
            counted = true;
            return sent;
        } finally {
            if (!counted) { // skipFailedRequests: a refused form is not a request sent
                Objects.requireNonNull(hit.giveBack()).run();
            }
        }
    }

    private ResponseEntity<?> submit(HttpServletRequest request) {
        Map<String, Object> b = BodyParserFilter.bodyOf(request);
        // `website` is a hidden field no person fills. A bot is told it worked.
        if (!JsValues.truthy(b.get("website"))) {
            service.submit(b);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("success", true);
        out.put("message", "Request sent.");
        return ResponseEntity.status(201).body(out);
    }

    private static Object userId(HttpServletRequest request) {
        return Objects.requireNonNull(Objects.requireNonNull(Principal.of(request), "authenticate runs first")
                .id());
    }

    private static BodyChain id() {
        return body("requestId").matches(CommonRules::isMongoId).withMessage("Invalid request id");
    }

    @GetMapping(ApiRoutes.SUPER_ADMIN_COMPETITION_REQUESTS)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> list() {
        return ApiEnvelope.ok(service.list());
    }

    @PostMapping(ApiRoutes.SUPER_ADMIN_APPROVE_COMPETITION_REQUEST)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> approve(HttpServletRequest request, @PathVariable String requestId) {
        Map<String, Object> b = new LinkedHashMap<>(BodyParserFilter.bodyOf(request));
        b.put("requestId", requestId);
        BodyChain.validate(
                b,
                id(),
                body("giveRequesterAccess").optional().isStrictBoolean(),
                body("adminIds").optional().isArray(0, 100),
                body("adminIds.*").matches(CommonRules::isMongoId).withMessage("Each admin id must be valid"));
        return ApiEnvelope.ok(
                service.approve(
                        requestId,
                        !Boolean.FALSE.equals(b.get("giveRequesterAccess")),
                        b.get("adminIds") instanceof List<?> l ? l : List.of(),
                        userId(request)),
                "Approved. The competition has been created.");
    }

    @PostMapping(ApiRoutes.SUPER_ADMIN_REJECT_COMPETITION_REQUEST)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> reject(HttpServletRequest request, @PathVariable String requestId) {
        BodyChain.validate(new LinkedHashMap<>(Map.of("requestId", requestId)), id());
        return ApiEnvelope.ok(
                service.reject(requestId, BodyParserFilter.bodyOf(request).get("reason"), userId(request)),
                "Request rejected.");
    }
}
