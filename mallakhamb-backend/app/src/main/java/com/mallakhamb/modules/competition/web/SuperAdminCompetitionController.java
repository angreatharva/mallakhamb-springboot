package com.mallakhamb.modules.competition.web;

import static com.mallakhamb.platform.web.validation.BodyChain.body;

import com.mallakhamb.modules.competition.application.CompetitionService;
import com.mallakhamb.modules.competition.application.SuperAdminCompetitionService;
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
import java.util.Map;
import java.util.Objects;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;

/**
 * super-admin.routes.js and superadmin-corrections.routes.js, the competitions: no request validator on create and
 * update (the service checks); restore's id by {@code isMongoId}.
 */
@ApiController
class SuperAdminCompetitionController {

    private final SuperAdminCompetitionService service;
    private final CompetitionService competitions;

    SuperAdminCompetitionController(SuperAdminCompetitionService service, CompetitionService competitions) {
        this.service = service;
        this.competitions = competitions;
    }

    private static Object userId(HttpServletRequest request) {
        return Objects.requireNonNull(Objects.requireNonNull(Principal.of(request), "authenticate runs first")
                .id());
    }

    @PostMapping(ApiRoutes.SUPER_ADMIN_CREATE_COMPETITION)
    @Requires(Capability.SUPERADMIN)
    ResponseEntity<?> create(HttpServletRequest request) {
        return ResponseEntity.status(201)
                .body(ApiEnvelope.ok(
                        service.create(BodyParserFilter.bodyOf(request), userId(request)),
                        "Competition created successfully."));
    }

    @GetMapping(ApiRoutes.SUPER_ADMIN_LIST_COMPETITIONS)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> list() {
        return ApiEnvelope.ok(service.list());
    }

    /** getCompetitionById: null (not a 404) when there is no live meet. */
    @GetMapping(ApiRoutes.SUPER_ADMIN_GET_COMPETITION)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> get(@PathVariable String id) {
        return ApiEnvelope.ok(service.get(id));
    }

    @PutMapping(ApiRoutes.SUPER_ADMIN_UPDATE_COMPETITION)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> update(HttpServletRequest request, @PathVariable String id) {
        return ApiEnvelope.ok(
                service.update(id, BodyParserFilter.bodyOf(request), userId(request)),
                "Competition updated successfully.");
    }

    @DeleteMapping(ApiRoutes.SUPER_ADMIN_DELETE_COMPETITION)
    @Requires(Capability.SUPERADMIN)
    Map<String, Object> delete(HttpServletRequest request, @PathVariable String id) {
        service.delete(id, userId(request));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("success", true);
        out.put("message", "Competition deleted successfully.");
        return out;
    }

    @PostMapping(ApiRoutes.SUPER_ADMIN_ASSIGN_ADMIN)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> assignAdmin(HttpServletRequest request, @PathVariable String id) {
        return ApiEnvelope.ok(
                competitions.linkAdmin(id, BodyParserFilter.bodyOf(request).get("adminId"), true, false),
                "Admin assigned to competition successfully.");
    }

    @DeleteMapping(ApiRoutes.SUPER_ADMIN_REMOVE_ADMIN)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> removeAdmin(@PathVariable String id, @PathVariable String adminId) {
        return ApiEnvelope.ok(
                competitions.linkAdmin(id, adminId, false, false), "Admin removed from competition successfully.");
    }

    @GetMapping(ApiRoutes.SA_DELETED_COMPETITIONS)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> deleted() {
        return ApiEnvelope.ok(service.deleted());
    }

    /** {@code id('id')}: {@code param('id').isMongoId().withMessage('Invalid id')}. */
    @PostMapping(ApiRoutes.SA_RESTORE_COMPETITION)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> restore(HttpServletRequest request, @PathVariable String id) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("id", id);
        BodyChain.validate(params, body("id").matches(CommonRules::isMongoId).withMessage("Invalid id"));
        return ApiEnvelope.ok(
                service.restore(
                        id,
                        JsValues.string(userId(request)),
                        BodyParserFilter.bodyOf(request).get("reason")),
                "Competition restored.");
    }
}
