package com.mallakhamb.modules.identity.web;

import static com.mallakhamb.platform.web.validation.BodyChain.body;

import com.mallakhamb.modules.identity.application.AccountRequestService;
import com.mallakhamb.modules.identity.infrastructure.SessionExtensions;
import com.mallakhamb.platform.access.Capability;
import com.mallakhamb.platform.access.Requires;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.security.auth.Principal;
import com.mallakhamb.platform.web.ApiController;
import com.mallakhamb.platform.web.ApiRoutes;
import com.mallakhamb.platform.web.validation.BodyChain;
import jakarta.servlet.http.HttpServletRequest;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;

/**
 * The deciding side of requests from players with no email (I6e): account-request.controller.js's {@code coach} and
 * {@code superAdmin} handlers behind coach.routes.js and super-admin.routes.js. A coach decides as their team's main
 * coach ({@code teamCoachOf}); a super admin as themself.
 */
@ApiController
class AccountRequestController {

    /** bson's {@code ObjectId.isValid} for a string: 24 hex digits. */
    private static final Pattern OBJECT_ID = Pattern.compile("[0-9a-fA-F]{24}");

    private final AccountRequestService requests;

    AccountRequestController(AccountRequestService requests) {
        this.requests = requests;
    }

    private static Map<String, Object> ok(Object data, @org.jspecify.annotations.Nullable String message) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("success", true);
        out.put("data", data);
        if (message != null) {
            out.put("message", message);
        }
        return out;
    }

    /** account.validator.js {@code decideRequest()}: common.validator.js {@code objectId('requestId', 'param')}. */
    private static Object requestId(String raw) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("requestId", raw);
        BodyChain.validate(
                params,
                body("requestId")
                        .trim()
                        .notEmpty()
                        .withMessage("requestId is required")
                        .custom(v -> {
                            if (!(v instanceof String s)
                                    || !OBJECT_ID.matcher(s).matches()) {
                                throw new BodyChain.JsError("Invalid requestId format");
                            }
                            return true;
                        }));
        return Objects.requireNonNull(params.get("requestId"));
    }

    private static AccountRequestService.Approver approver(HttpServletRequest request, String userType) {
        Principal p = Objects.requireNonNull(Principal.of(request), "authenticate runs first");
        Object id = Objects.requireNonNull(p.id());
        Object userId = userType.equals("coach") ? SessionExtensions.teamCoachOf(request, p.userType(), id) : id;
        return new AccountRequestService.Approver(userId, userType);
    }

    private static String approvedMessage(Map<String, Object> data) {
        return JsValues.truthy(data.get("code"))
                ? "Approved. Give this code to the player — it is shown only once."
                : "Approved. The email has been added.";
    }

    @GetMapping(ApiRoutes.COACH_ACCOUNT_REQUESTS)
    @Requires(Capability.COACH)
    Map<String, Object> coachList(HttpServletRequest request) {
        return ok(requests.listForCoach(approver(request, "coach").userId()), null);
    }

    @PostMapping(ApiRoutes.COACH_APPROVE_ACCOUNT_REQUEST)
    @Requires(Capability.COACH)
    Map<String, Object> coachApprove(HttpServletRequest request, @PathVariable String requestId) {
        Map<String, Object> data = requests.approve(requestId(requestId), approver(request, "coach"));
        return ok(data, approvedMessage(data));
    }

    @PostMapping(ApiRoutes.COACH_REJECT_ACCOUNT_REQUEST)
    @Requires(Capability.COACH)
    Map<String, Object> coachReject(HttpServletRequest request, @PathVariable String requestId) {
        return ok(requests.reject(requestId(requestId), approver(request, "coach")), "Request turned down.");
    }

    @GetMapping(ApiRoutes.SUPER_ADMIN_ACCOUNT_REQUESTS)
    @Requires(Capability.SUPERADMIN)
    Map<String, Object> superAdminList() {
        return ok(requests.listForSuperAdmin(), null);
    }

    @PostMapping(ApiRoutes.SUPER_ADMIN_APPROVE_ACCOUNT_REQUEST)
    @Requires(Capability.SUPERADMIN)
    Map<String, Object> superAdminApprove(HttpServletRequest request, @PathVariable String requestId) {
        Map<String, Object> data = requests.approve(requestId(requestId), approver(request, "superadmin"));
        return ok(data, approvedMessage(data));
    }

    @PostMapping(ApiRoutes.SUPER_ADMIN_REJECT_ACCOUNT_REQUEST)
    @Requires(Capability.SUPERADMIN)
    Map<String, Object> superAdminReject(HttpServletRequest request, @PathVariable String requestId) {
        return ok(requests.reject(requestId(requestId), approver(request, "superadmin")), "Request turned down.");
    }
}
