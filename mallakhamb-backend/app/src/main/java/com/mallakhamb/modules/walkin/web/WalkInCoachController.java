package com.mallakhamb.modules.walkin.web;

import static com.mallakhamb.platform.web.validation.BodyChain.body;

import com.mallakhamb.modules.walkin.application.OcrClient;
import com.mallakhamb.modules.walkin.application.WalkInDesk;
import com.mallakhamb.platform.access.Capability;
import com.mallakhamb.platform.access.Requires;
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
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;

/**
 * walk-in.routes.js / walk-in.controller.js, the coach steps at /api/desk: the open meets, finding and creating a
 * coach, their default player password and their team, with walk-in.validator.js's checks. The admin guard and the
 * per-user limiter run from route-security.json.
 */
@ApiController
class WalkInCoachController {

    private final WalkInDesk desk;
    private final OcrClient ocr;

    WalkInCoachController(WalkInDesk desk, OcrClient ocr) {
        this.desk = desk;
        this.ocr = ocr;
    }

    private static Principal actor(HttpServletRequest request) {
        return Objects.requireNonNull(Principal.of(request), "authenticate runs first");
    }

    /** {@code objectId('coachId')} on the path, then the body's chains; every error reported together. */
    private static void check(String coachId, Map<String, Object> body, BodyChain... chains) {
        List<BodyChain.FieldError> errors = new ArrayList<>();
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("coachId", coachId);
        CommonRules.objectId("coachId").run(params, errors);
        for (BodyChain chain : chains) {
            chain.run(body, errors);
        }
        BodyChain.handleValidationErrors(errors);
    }

    @GetMapping(ApiRoutes.DESK_OPEN_MEETS)
    @Requires(Capability.ADMIN)
    ApiEnvelope<?> meets(HttpServletRequest request) {
        return ApiEnvelope.ok(desk.listOpenMeets(actor(request)), null);
    }

    @GetMapping(ApiRoutes.DESK_OCR_STATUS)
    @Requires(Capability.ADMIN)
    ApiEnvelope<?> ocrStatus() {
        return ApiEnvelope.ok(ocr.health(), null);
    }

    @GetMapping(ApiRoutes.DESK_FIND_COACH)
    @Requires(Capability.ADMIN)
    ApiEnvelope<?> findCoach(HttpServletRequest request) {
        Map<String, Object> query = new LinkedHashMap<>(NodeQuery.of(request));
        boolean hasQ = query.containsKey("q");
        BodyChain.validate(
                query,
                body("q").optional().trim().isLength(2, 100).withMessage("Type at least 2 characters"),
                body("email")
                        .onlyIf((v, b) -> !hasQ)
                        .trim()
                        .isEmail()
                        .withMessage("Enter the coach's email address")
                        .toLowerCase());
        Map<String, Object> data = new LinkedHashMap<>();
        if (hasQ) {
            data.put("coaches", desk.searchCoaches(query.get("q")));
        } else {
            data.put("coach", desk.findCoach(query.get("email")));
        }
        return ApiEnvelope.ok(data, null);
    }

    @PostMapping(ApiRoutes.DESK_CREATE_COACH)
    @Requires(Capability.ADMIN)
    ResponseEntity<ApiEnvelope<?>> createCoach(HttpServletRequest request, HttpServletResponse response) {
        Map<String, Object> body = BodyParserFilter.bodyOf(request);
        BodyChain.validate(
                body,
                body("firstName")
                        .trim()
                        .notEmpty()
                        .withMessage("First name is required")
                        .isLength(0, 50)
                        .escape(),
                body("lastName")
                        .trim()
                        .notEmpty()
                        .withMessage("Last name is required")
                        .isLength(0, 50)
                        .escape(),
                body("email")
                        .trim()
                        .isEmail()
                        .withMessage("Valid email is required")
                        .toLowerCase(),
                CommonRules.phone("phone", false),
                body("password").isLength(8, null).withMessage("Password must be at least 8 characters long"),
                CommonRules.password("playerDefaultPassword"));
        response.setHeader("Cache-Control", "no-store");
        return ResponseEntity.status(201)
                .body(ApiEnvelope.ok(desk.createCoach(actor(request), body), "Coach account created"));
    }

    @PutMapping(ApiRoutes.DESK_SET_COACH_DEFAULT_PASSWORD)
    @Requires(Capability.ADMIN)
    ApiEnvelope<?> setDefaultPassword(
            HttpServletRequest request, HttpServletResponse response, @PathVariable String coachId) {
        Map<String, Object> body = BodyParserFilter.bodyOf(request);
        check(coachId, body, CommonRules.password("playerDefaultPassword"), CommonRules.phone("phone", true));
        response.setHeader("Cache-Control", "no-store");
        return ApiEnvelope.ok(
                desk.setCoachDefaultPassword(actor(request), coachId, body), "Default player password saved");
    }

    @GetMapping(ApiRoutes.DESK_GET_COACH_DEFAULT_PASSWORD)
    @Requires(Capability.ADMIN)
    ApiEnvelope<?> getDefaultPassword(
            HttpServletRequest request, HttpServletResponse response, @PathVariable String coachId) {
        check(coachId, new LinkedHashMap<>());
        response.setHeader("Cache-Control", "no-store");
        return ApiEnvelope.ok(desk.coachDefaultPassword(actor(request), coachId), null);
    }

    @PostMapping(ApiRoutes.DESK_ENSURE_TEAM)
    @Requires(Capability.ADMIN)
    ResponseEntity<ApiEnvelope<?>> ensureTeam(HttpServletRequest request, @PathVariable String coachId) {
        Map<String, Object> body = BodyParserFilter.bodyOf(request);
        check(
                coachId,
                body,
                body("name")
                        .trim()
                        .notEmpty()
                        .withMessage("Team name is required")
                        .isLength(0, 100)
                        .escape(),
                body("description").optional().trim().isLength(0, 500).escape());
        Map<String, Object> data = desk.ensureTeam(actor(request), coachId, body);
        boolean created = Boolean.TRUE.equals(data.get("created"));
        return ResponseEntity.status(created ? 201 : 200)
                .body(ApiEnvelope.ok(data, created ? "Team created" : "The coach already has a team"));
    }
}
