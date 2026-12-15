package com.mallakhamb.modules.identity.web;

import static com.mallakhamb.platform.web.validation.BodyChain.body;

import com.mallakhamb.modules.identity.application.AccountsAdminService;
import com.mallakhamb.platform.access.Capability;
import com.mallakhamb.platform.access.Requires;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.security.auth.Principal;
import com.mallakhamb.platform.web.ApiController;
import com.mallakhamb.platform.web.ApiEnvelope;
import com.mallakhamb.platform.web.ApiRoutes;
import com.mallakhamb.platform.web.body.BodyParserFilter;
import com.mallakhamb.platform.web.validation.BodyChain;
import com.mallakhamb.platform.web.validation.CommonRules;
import jakarta.servlet.http.HttpServletRequest;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;

/**
 * The owner's account tools (superadmin-corrections.routes.js, /accounts): behind {@code auth, requireSuperAdmin}; the
 * {@code typed} guard checks {@code :type} and {@code :accountId}.
 */
@ApiController
class AccountsAdminController {

    private static final List<String> TYPES = List.of("player", "coach", "judge", "admin");

    private final AccountsAdminService service;

    AccountsAdminController(AccountsAdminService service) {
        this.service = service;
    }

    /** {@code actorOf(req)}. */
    private static AccountsAdminService.Actor actor(HttpServletRequest request) {
        Principal p = Objects.requireNonNull(Principal.of(request), "authenticate runs first");
        Object name = p.user().get("name");
        return new AccountsAdminService.Actor(
                JsValues.string(Objects.requireNonNull(p.id())), JsValues.truthy(name) ? JsValues.string(name) : null);
    }

    /** {@code typed}: the type one of the four, the id a Mongo id. */
    private static void typed(String type, String accountId) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("type", type);
        params.put("accountId", accountId);
        BodyChain.validate(
                params,
                body("type").isIn(TYPES).withMessage("Unknown account type"),
                body("accountId").matches(CommonRules::isMongoId).withMessage("Invalid account id"));
    }

    /** req.query's value as Express's qs reads it: one value, or several joined as String(array) joins them. */
    private static @Nullable Object query(HttpServletRequest request, String name) {
        String[] values = request.getParameterValues(name);
        if (values == null) {
            return null;
        }
        return values.length == 1 ? values[0] : String.join(",", values);
    }

    @GetMapping(ApiRoutes.SA_SEARCH_ACCOUNTS)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> search(HttpServletRequest request) {
        return ApiEnvelope.ok(service.search(query(request, "q"), query(request, "type")), null);
    }

    @GetMapping(ApiRoutes.SA_GET_ACCOUNT)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> get(@PathVariable String type, @PathVariable String accountId) {
        typed(type, accountId);
        return ApiEnvelope.ok(service.get(type, accountId), null);
    }

    @PutMapping(ApiRoutes.SA_UPDATE_ACCOUNT)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> update(HttpServletRequest request, @PathVariable String type, @PathVariable String accountId) {
        typed(type, accountId);
        return ApiEnvelope.ok(
                service.update(actor(request), type, accountId, BodyParserFilter.bodyOf(request)), "Saved.");
    }

    @PostMapping(ApiRoutes.SA_RESET_PASSWORD)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> resetPassword(
            HttpServletRequest request, @PathVariable String type, @PathVariable String accountId) {
        typed(type, accountId);
        return ApiEnvelope.ok(
                service.resetPassword(actor(request), type, accountId, BodyParserFilter.bodyOf(request)),
                "Temporary password set.");
    }

    @PostMapping(ApiRoutes.SA_SIGN_OUT_EVERYWHERE)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> signOut(HttpServletRequest request, @PathVariable String type, @PathVariable String accountId) {
        typed(type, accountId);
        return ApiEnvelope.ok(
                service.signOutEverywhere(actor(request), type, accountId, BodyParserFilter.bodyOf(request)),
                "Signed out everywhere.");
    }

    @PostMapping(ApiRoutes.SA_SET_ACTIVE)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> setActive(HttpServletRequest request, @PathVariable String type, @PathVariable String accountId) {
        typed(type, accountId);
        return ApiEnvelope.ok(
                service.setActive(actor(request), type, accountId, BodyParserFilter.bodyOf(request)), null);
    }
}
