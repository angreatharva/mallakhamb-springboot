package com.mallakhamb.modules.identity.web;

import com.mallakhamb.modules.identity.application.SuperAdminService;
import com.mallakhamb.platform.access.Capability;
import com.mallakhamb.platform.access.Requires;
import com.mallakhamb.platform.security.auth.Principal;
import com.mallakhamb.platform.web.ApiController;
import com.mallakhamb.platform.web.ApiRoutes;
import com.mallakhamb.platform.web.body.BodyParserFilter;
import jakarta.servlet.http.HttpServletRequest;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;

/**
 * The super admin's admin and coach tables (super-admin.controller.js, Admin and Coach Management). super-admin.routes.js
 * runs no validators on these: the service decides.
 */
@ApiController
class SuperAdminController {

    private final SuperAdminService service;

    SuperAdminController(SuperAdminService service) {
        this.service = service;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> reqBody(HttpServletRequest request) {
        Object b = request.getAttribute(BodyParserFilter.BODY);
        return b instanceof Map<?, ?> m ? (Map<String, Object>) m : new LinkedHashMap<>();
    }

    private static Object actorId(HttpServletRequest request) {
        return Objects.requireNonNull(Objects.requireNonNull(Principal.of(request), "authenticate runs first")
                .id());
    }

    private static Map<String, Object> ok(@Nullable Object data, @Nullable String message, boolean withData) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("success", true);
        if (withData) {
            out.put("data", data);
        }
        if (message != null) {
            out.put("message", message);
        }
        return out;
    }

    @GetMapping(ApiRoutes.SUPER_ADMIN_LIST_ADMINS)
    @Requires(Capability.SUPERADMIN)
    Map<String, Object> listAdmins() {
        List<Map<String, Object>> admins = service.listAdmins();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("admins", admins);
        data.put("total", admins.size());
        return ok(data, null, true);
    }

    @PostMapping(ApiRoutes.SUPER_ADMIN_CREATE_ADMIN)
    @Requires(Capability.SUPERADMIN)
    ResponseEntity<Map<String, Object>> createAdmin(HttpServletRequest request) {
        return ResponseEntity.status(201)
                .body(ok(service.createAdmin(reqBody(request)), "Admin created successfully.", true));
    }

    @PutMapping(ApiRoutes.SUPER_ADMIN_UPDATE_ADMIN)
    @Requires(Capability.SUPERADMIN)
    Map<String, Object> updateAdmin(HttpServletRequest request, @PathVariable String adminId) {
        return ok(
                service.updateAdmin(adminId, reqBody(request), actorId(request)), "Admin updated successfully.", true);
    }

    @DeleteMapping(ApiRoutes.SUPER_ADMIN_DELETE_ADMIN)
    @Requires(Capability.SUPERADMIN)
    Map<String, Object> deleteAdmin(HttpServletRequest request, @PathVariable String adminId) {
        service.deleteAdmin(adminId, actorId(request));
        return ok(null, "Admin deleted successfully.", false);
    }

    @GetMapping(ApiRoutes.SUPER_ADMIN_LIST_COACHES)
    @Requires(Capability.SUPERADMIN)
    Map<String, Object> listCoaches() {
        return ok(service.listCoaches(), null, true);
    }

    @PutMapping(ApiRoutes.SUPER_ADMIN_COACH_STATUS)
    @Requires(Capability.SUPERADMIN)
    Map<String, Object> coachStatus(HttpServletRequest request, @PathVariable String coachId) {
        return ok(
                service.activateCoach(coachId, reqBody(request).get("isActive"), actorId(request)),
                "Coach status updated successfully.",
                true);
    }
}
