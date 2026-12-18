package com.mallakhamb.modules.results.web;

import static com.mallakhamb.platform.web.validation.BodyChain.body;

import com.mallakhamb.modules.results.application.TieBreakDraws;
import com.mallakhamb.platform.access.Capability;
import com.mallakhamb.platform.access.CompetitionScope;
import com.mallakhamb.platform.access.Requires;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.security.auth.Principal;
import com.mallakhamb.platform.web.ApiController;
import com.mallakhamb.platform.web.ApiEnvelope;
import com.mallakhamb.platform.web.ApiRoutes;
import com.mallakhamb.platform.web.body.BodyParserFilter;
import com.mallakhamb.platform.web.query.NodeQuery;
import com.mallakhamb.platform.web.validation.BodyChain;
import com.mallakhamb.platform.web.validation.CommonRules;
import com.mallakhamb.platform.web.validation.QueryRules;
import jakarta.servlet.http.HttpServletRequest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PostMapping;

/** tie-break-draw.controller.js {@code recordDraw} and {@code clearDraw} on the admin's and the Super Admin's routes. */
@ApiController
class TieBreakDrawsController {

    // Both encodings are accepted on the wire; the service stores the slug.
    private static final List<String> COMPETITION_TYPES = List.of(
            "competition_1", "competition_2", "competition_3", "Competition I", "Competition II", "Competition III");
    private static final List<String> APPARATUS = List.of("Pole Mallakhamb", "Hanging Mallakhamb", "Rope Mallakhamb");

    private final TieBreakDraws draws;

    TieBreakDrawsController(TieBreakDraws draws) {
        this.draws = draws;
    }

    /** tie-break-draw.validator.js {@code standing()}. */
    private static List<BodyChain> standing() {
        return new ArrayList<>(List.of(
                body("gender")
                        .trim()
                        .notEmpty()
                        .withMessage("gender is required")
                        .isIn(List.of("Male", "Female"))
                        .withMessage("gender must be Male or Female"),
                body("ageGroup")
                        .trim()
                        .notEmpty()
                        .withMessage("ageGroup is required")
                        .matches(QueryRules::isCategoryAgeGroup)
                        .withMessage("Invalid age group"),
                body("competitionType")
                        .trim()
                        .notEmpty()
                        .withMessage("competitionType is required")
                        .isIn(COMPETITION_TYPES)
                        .withMessage("Invalid competition type"),
                body("apparatus")
                        .trim()
                        .notEmpty()
                        .withMessage("apparatus is required")
                        .isIn(APPARATUS)
                        .withMessage("Invalid apparatus")));
    }

    /** {@code mongoose.Types.ObjectId.isValid(value)}: any number, or 24 hex digits. */
    private static boolean objectIdValid(@Nullable Object v) {
        return v instanceof Number || (v instanceof String s && CommonRules.isMongoId(s));
    }

    /** tie-break-draw.controller.js {@code standingFrom(req)}: {@code { ...req.query, ...req.body }}. */
    private static TieBreakDraws.Standing standingFrom(HttpServletRequest request, Map<String, Object> body) {
        Map<String, Object> src = new LinkedHashMap<>(NodeQuery.of(request));
        src.putAll(body);
        return new TieBreakDraws.Standing(
                src.get("gender"), src.get("ageGroup"), src.get("competitionType"), src.get("apparatus"));
    }

    /** tie-break-draw.controller.js {@code actorFrom(req)}. */
    private static TieBreakDraws.Actor actorFrom(HttpServletRequest request) {
        Principal p = Objects.requireNonNull(Principal.of(request));
        Map<String, Object> user = p.user();
        // shortcut: fullName(user) and user.username are skipped; only admins (name required) reach these routes
        Object name = JsValues.truthy(user.get("name")) ? user.get("name") : "";
        Object role = JsValues.truthy(user.get("role")) ? user.get("role") : p.userType();
        return new TieBreakDraws.Actor(user.get("_id"), name, role);
    }

    private ApiEnvelope<?> record(HttpServletRequest request) {
        Map<String, Object> body = BodyParserFilter.bodyOf(request);
        List<BodyChain> chains = standing();
        chains.add(body("order").isArray(2, 100).withMessage("order must list at least two athletes"));
        chains.add(body("order.*").custom(v -> {
            if (!objectIdValid(v)) {
                throw new BodyChain.JsError("order contains an invalid id");
            }
            return true;
        }));
        chains.add(body("notes")
                .optional()
                .isString()
                .isLength(0, 500)
                .withMessage("notes must be at most 500 characters"));
        BodyChain.validate(body, chains.toArray(BodyChain[]::new));
        return ApiEnvelope.ok(
                draws.record(
                        CompetitionScope.fromRequest(request),
                        standingFrom(request, body),
                        body.get("order"),
                        actorFrom(request),
                        body.get("notes")),
                "Lucky draw recorded");
    }

    /** The clear validator's {@code groupKey} custom: V8's TypeError text when there is nothing to split. */
    private static boolean groupKeyValid(@Nullable Object value) {
        if (value == BodyChain.UNDEFINED || value == null) {
            throw new BodyChain.JsError(
                    "Cannot read properties of " + (value == null ? "null" : "undefined") + " (reading 'split')");
        }
        if (!(value instanceof String s)) {
            throw new BodyChain.JsError("value.split is not a function");
        }
        String[] ids = s.split(",", -1);
        if (ids.length < 2 || ids.length > 100) {
            throw new BodyChain.JsError("groupKey must name at least two athletes");
        }
        for (String id : ids) {
            if (!objectIdValid(id)) {
                throw new BodyChain.JsError("groupKey contains an invalid id");
            }
        }
        return true;
    }

    private Map<String, Object> clear(HttpServletRequest request) {
        Map<String, Object> body = BodyParserFilter.bodyOf(request);
        List<BodyChain> chains = standing();
        chains.add(body("groupKey")
                .isString()
                .notEmpty()
                .withMessage("groupKey is required")
                .custom(TieBreakDrawsController::groupKeyValid));
        BodyChain.validate(body, chains.toArray(BodyChain[]::new));
        draws.clear(CompetitionScope.fromRequest(request), standingFrom(request, body), body.get("groupKey"));
        Map<String, Object> out = new LinkedHashMap<>(); // { success, message }: no data key
        out.put("success", true);
        out.put("message", "Lucky draw cleared");
        return out;
    }

    @PostMapping(ApiRoutes.ADMIN_RECORD_TIE_BREAK_DRAW)
    @Requires(Capability.ADMIN)
    ApiEnvelope<?> adminRecord(HttpServletRequest request) {
        return record(request);
    }

    @DeleteMapping(ApiRoutes.ADMIN_CLEAR_TIE_BREAK_DRAW)
    @Requires(Capability.ADMIN)
    Map<String, Object> adminClear(HttpServletRequest request) {
        return clear(request);
    }

    @PostMapping(ApiRoutes.SUPER_ADMIN_RECORD_TIE_BREAK_DRAW)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> superAdminRecord(HttpServletRequest request) {
        return record(request);
    }

    @DeleteMapping(ApiRoutes.SUPER_ADMIN_CLEAR_TIE_BREAK_DRAW)
    @Requires(Capability.SUPERADMIN)
    Map<String, Object> superAdminClear(HttpServletRequest request) {
        return clear(request);
    }
}
