package com.mallakhamb.modules.identity.web;

import static com.mallakhamb.platform.web.validation.BodyChain.body;

import com.mallakhamb.modules.identity.application.PasswordHelpdeskService;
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
import com.mallakhamb.platform.web.query.NodeQuery;
import com.mallakhamb.platform.web.validation.BodyChain;
import com.mallakhamb.platform.web.validation.CommonRules;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;

/**
 * password-helpdesk.routes.js, mounted twice with the same handlers ({@code /api/admin/helpdesk} behind auth and
 * requireAdmin, {@code /api/superadmin/helpdesk} behind requireSuperAdmin). PASSWORD_HELPDESK_ENABLED=false answers every
 * route 404; the writes are limited to 30 an hour per signed-in user, one limiter per mount. Who may act on which account
 * is the service's decision, per call.
 */
@ApiController
class PasswordHelpdeskController {

    private static final List<String> ACCOUNT_TYPES = PasswordHelpdeskService.ACCOUNT_TYPES;
    private static final List<String> EMAIL_TYPES = List.of("player", "coach", "judge");
    private static final String REASON_MESSAGE = "Give a reason (at least 5 characters)";

    private final PasswordHelpdeskService service;
    private final @Nullable NodeRateLimiter adminLimit;
    private final @Nullable NodeRateLimiter ownerLimit;

    PasswordHelpdeskController(PasswordHelpdeskService service, AppProperties properties, Clock clock) {
        this.service = service;
        boolean skipped = "test".equals(properties.server().nodeEnv());
        this.adminLimit = skipped ? null : writeLimit(clock);
        this.ownerLimit = skipped ? null : writeLimit(clock);
    }

    private static NodeRateLimiter writeLimit(Clock clock) {
        return new NodeRateLimiter(
                "helpdesk",
                60 * 60 * 1000L,
                30,
                r -> "helpdesk:" + (r.userId() == null ? "anon" : r.userId()),
                false,
                "Too many Help Desk changes this hour. Please wait and try again.",
                "RATE_LIMIT_EXCEEDED",
                clock);
    }

    /** {@code actorOf(req)}. */
    private static PasswordHelpdeskService.Actor actor(HttpServletRequest request) {
        Principal p = Objects.requireNonNull(Principal.of(request), "authenticate runs first");
        String userType = p.userType().toLowerCase(java.util.Locale.ROOT);
        String role = p.role() == null ? "" : p.role().toLowerCase(java.util.Locale.ROOT);
        boolean owner = List.of("superadmin", "super_admin").contains(userType)
                || List.of("superadmin", "super_admin").contains(role);
        Object name = p.user().get("name");
        return new PasswordHelpdeskService.Actor(
                JsValues.string(Objects.requireNonNull(p.id())),
                JsValues.truthy(name) ? JsValues.string(name) : null,
                owner ? "superadmin" : "admin",
                owner);
    }

    /** The {@code enabled} gate, then (for a write) the limiter, then the handler. */
    private ResponseEntity<?> run(
            HttpServletRequest request,
            HttpServletResponse response,
            @Nullable NodeRateLimiter limiter,
            Supplier<ApiEnvelope<?>> handler) {
        if (!service.enabled()) {
            return ResponseEntity.status(404).body(refusal("The Password Help Desk is switched off", "NOT_FOUND"));
        }
        if (limiter != null) {
            String userId = Objects.requireNonNull(Principal.of(request)).id() == null
                    ? null
                    : JsValues.string(
                            Objects.requireNonNull(Principal.of(request)).id());
            NodeRateLimiter.Hit hit = limiter.hit(new NodeRateLimiter.Request() {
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
                    return userId;
                }

                @Override
                public String routePath() {
                    return request.getRequestURI();
                }
            });
            if (hit != null) {
                hit.headers().forEach(response::setHeader);
                if (hit.refused()) {
                    return ResponseEntity.status(429).body(limiter.refusalBody());
                }
            }
        }
        return ResponseEntity.ok(handler.get());
    }

    private static Map<String, Object> refusal(String message, String code) {
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("message", message);
        error.put("code", code);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("success", false);
        out.put("error", error);
        return out;
    }

    // ---- validators (helpdesk.validator.js)
    // ---------------------------------------------------------------------------------

    private static void check(
            Map<String, Object> params, Map<String, Object> body, List<BodyChain> onParams, List<BodyChain> onBody) {
        List<BodyChain.FieldError> errors = new ArrayList<>();
        onParams.forEach(c -> c.run(params, errors));
        onBody.forEach(c -> c.run(body, errors));
        BodyChain.handleValidationErrors(errors);
    }

    private static Map<String, Object> params(String type, String accountId) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("type", type);
        p.put("accountId", accountId);
        return p;
    }

    private static List<BodyChain> account() {
        return List.of(
                body("type").isIn(ACCOUNT_TYPES).withMessage("Unknown account type"),
                body("accountId").matches(CommonRules::isMongoId).withMessage("Invalid account id"));
    }

    private static BodyChain reason() {
        return body("reason")
                .isString()
                .withMessage(REASON_MESSAGE)
                .bail()
                .trim()
                .isLength(5, 500)
                .withMessage(REASON_MESSAGE);
    }

    // ---- the routes
    // --------------------------------------------------------------------------------------------------------

    @GetMapping(ApiRoutes.ADMIN_HELPDESK_REQUESTS)
    @Requires(Capability.ADMIN)
    ResponseEntity<?> adminRequests(HttpServletRequest request, HttpServletResponse response) {
        return requests(request, response);
    }

    @GetMapping(ApiRoutes.SA_HELPDESK_REQUESTS)
    @Requires(Capability.SUPERADMIN)
    ResponseEntity<?> saRequests(HttpServletRequest request, HttpServletResponse response) {
        return requests(request, response);
    }

    private ResponseEntity<?> requests(HttpServletRequest request, HttpServletResponse response) {
        return run(request, response, null, () -> ApiEnvelope.ok(service.list(actor(request))));
    }

    @GetMapping(ApiRoutes.ADMIN_HELPDESK_SEARCH)
    @Requires(Capability.ADMIN)
    ResponseEntity<?> adminSearch(HttpServletRequest request, HttpServletResponse response) {
        return search(request, response);
    }

    @GetMapping(ApiRoutes.SA_HELPDESK_SEARCH)
    @Requires(Capability.SUPERADMIN)
    ResponseEntity<?> saSearch(HttpServletRequest request, HttpServletResponse response) {
        return search(request, response);
    }

    private ResponseEntity<?> search(HttpServletRequest request, HttpServletResponse response) {
        return run(request, response, null, () -> {
            Map<String, Object> query = new LinkedHashMap<>(NodeQuery.of(request));
            check(
                    Map.of(),
                    query,
                    List.of(),
                    List.of(
                            body("q").isString().trim().isLength(2, 60).withMessage("Type at least two characters"),
                            body("type")
                                    .optional(BodyChain.Optional.FALSY)
                                    .isIn(ACCOUNT_TYPES)
                                    .withMessage("Unknown account type")));
            Object type = query.get("type");
            return ApiEnvelope.ok(service.search(actor(request), query.get("q"), JsValues.truthy(type) ? type : null));
        });
    }

    @PostMapping(ApiRoutes.ADMIN_HELPDESK_ISSUE_CODE)
    @Requires(Capability.ADMIN)
    ResponseEntity<?> adminIssueCode(
            HttpServletRequest request,
            HttpServletResponse response,
            @PathVariable String type,
            @PathVariable String accountId) {
        return issueCode(request, response, adminLimit, type, accountId);
    }

    @PostMapping(ApiRoutes.SA_HELPDESK_ISSUE_CODE)
    @Requires(Capability.SUPERADMIN)
    ResponseEntity<?> saIssueCode(
            HttpServletRequest request,
            HttpServletResponse response,
            @PathVariable String type,
            @PathVariable String accountId) {
        return issueCode(request, response, ownerLimit, type, accountId);
    }

    private ResponseEntity<?> issueCode(
            HttpServletRequest request,
            HttpServletResponse response,
            @Nullable NodeRateLimiter limiter,
            String type,
            String accountId) {
        return run(request, response, limiter, () -> {
            check(params(type, accountId), Map.of(), account(), List.of());
            return ApiEnvelope.ok(
                    service.issueCode(actor(request), type, accountId), "New code made. It was not emailed.");
        });
    }

    @PostMapping(ApiRoutes.ADMIN_HELPDESK_TEMPORARY_PASSWORD)
    @Requires(Capability.ADMIN)
    ResponseEntity<?> adminTemporaryPassword(
            HttpServletRequest request,
            HttpServletResponse response,
            @PathVariable String type,
            @PathVariable String accountId) {
        return temporaryPassword(request, response, adminLimit, type, accountId);
    }

    @PostMapping(ApiRoutes.SA_HELPDESK_TEMPORARY_PASSWORD)
    @Requires(Capability.SUPERADMIN)
    ResponseEntity<?> saTemporaryPassword(
            HttpServletRequest request,
            HttpServletResponse response,
            @PathVariable String type,
            @PathVariable String accountId) {
        return temporaryPassword(request, response, ownerLimit, type, accountId);
    }

    private ResponseEntity<?> temporaryPassword(
            HttpServletRequest request,
            HttpServletResponse response,
            @Nullable NodeRateLimiter limiter,
            String type,
            String accountId) {
        return run(request, response, limiter, () -> {
            Map<String, Object> b = BodyParserFilter.bodyOf(request);
            check(params(type, accountId), b, account(), List.of(reason()));
            return ApiEnvelope.ok(
                    service.temporaryPassword(actor(request), type, accountId, b.get("reason")),
                    "Temporary password set.");
        });
    }

    @PostMapping(ApiRoutes.ADMIN_HELPDESK_CHANGE_EMAIL)
    @Requires(Capability.ADMIN)
    ResponseEntity<?> adminChangeEmail(
            HttpServletRequest request,
            HttpServletResponse response,
            @PathVariable String type,
            @PathVariable String accountId) {
        return changeEmail(request, response, adminLimit, type, accountId);
    }

    @PostMapping(ApiRoutes.SA_HELPDESK_CHANGE_EMAIL)
    @Requires(Capability.SUPERADMIN)
    ResponseEntity<?> saChangeEmail(
            HttpServletRequest request,
            HttpServletResponse response,
            @PathVariable String type,
            @PathVariable String accountId) {
        return changeEmail(request, response, ownerLimit, type, accountId);
    }

    private ResponseEntity<?> changeEmail(
            HttpServletRequest request,
            HttpServletResponse response,
            @Nullable NodeRateLimiter limiter,
            String type,
            String accountId) {
        return run(request, response, limiter, () -> {
            Map<String, Object> b = BodyParserFilter.bodyOf(request);
            List<BodyChain> onParams = new ArrayList<>(account());
            onParams.add(body("type")
                    .isIn(EMAIL_TYPES)
                    .withMessage("Only a coach, player or judge email can be changed here"));
            check(
                    params(type, accountId),
                    b,
                    onParams,
                    List.of(
                            body("email")
                                    .isString()
                                    .trim()
                                    .isEmail()
                                    .withMessage("Enter a valid email address")
                                    .isLength(0, 254),
                            body("emailType")
                                    .optional(BodyChain.Optional.FALSY)
                                    .isIn(List.of("self", "guardian"))
                                    .withMessage("emailType must be self or guardian"),
                            reason()));
            Object emailType = b.get("emailType");
            return ApiEnvelope.ok(
                    service.changeEmail(
                            actor(request),
                            type,
                            accountId,
                            b.get("email"),
                            JsValues.truthy(emailType) ? emailType : null,
                            b.get("reason")),
                    "Email changed. They were signed out everywhere.");
        });
    }

    /** The email limit and reserve: the Super Admin's router only. */
    @PutMapping(ApiRoutes.SA_HELPDESK_EMAIL_SETTINGS)
    @Requires(Capability.SUPERADMIN)
    ResponseEntity<?> saEmailSettings(HttpServletRequest request, HttpServletResponse response) {
        return run(request, response, ownerLimit, () -> {
            Map<String, Object> b = BodyParserFilter.bodyOf(request);
            check(
                    Map.of(),
                    b,
                    List.of(),
                    List.of(
                            body("dailyLimit")
                                    .isInt(1, 100000)
                                    .withMessage("Daily limit must be a whole number from 1 to 100000")
                                    .toInt(),
                            body("reserve")
                                    .isInt(0, 100000)
                                    .withMessage("Reserve must be a whole number, 0 or more")
                                    .toInt(),
                            reason()));
            return ApiEnvelope.ok(
                    service.updateEmailSettings(actor(request), b.get("dailyLimit"), b.get("reserve"), b.get("reason")),
                    "Email limit saved.");
        });
    }
}
