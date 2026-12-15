package com.mallakhamb.modules.competition.web;

import static com.mallakhamb.platform.web.validation.BodyChain.body;

import com.mallakhamb.kernel.vocabulary.AgeGroup;
import com.mallakhamb.kernel.vocabulary.CompetitionType;
import com.mallakhamb.kernel.vocabulary.Gender;
import com.mallakhamb.kernel.wire.UnknownWireValueException;
import com.mallakhamb.modules.competition.application.AgeGroupService;
import com.mallakhamb.modules.competition.application.DashboardService;
import com.mallakhamb.platform.access.Capability;
import com.mallakhamb.platform.access.CompetitionScope;
import com.mallakhamb.platform.access.Requires;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.web.ApiController;
import com.mallakhamb.platform.web.ApiEnvelope;
import com.mallakhamb.platform.web.ApiRoutes;
import com.mallakhamb.platform.web.body.BodyParserFilter;
import com.mallakhamb.platform.web.query.NodeQuery;
import com.mallakhamb.platform.web.validation.BodyChain;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;

/**
 * admin.routes.js (age groups, dashboard, system health) and super-admin.routes.js (the age-group starts, stats,
 * dashboard). The competition context and the lock run before these, from the route manifest.
 */
@ApiController
class AgeGroupController {

    private static final List<String> GENDERS =
            Arrays.stream(Gender.values()).map(Gender::wire).toList();
    private static final List<String> TYPES =
            Arrays.stream(CompetitionType.values()).map(CompetitionType::wire).toList();

    private final AgeGroupService ageGroups;
    private final DashboardService dashboards;

    AgeGroupController(AgeGroupService ageGroups, DashboardService dashboards) {
        this.ageGroups = ageGroups;
        this.dashboards = dashboards;
    }

    /** {@code CATEGORY_AGE_GROUP_PATTERN}: a COP bracket, All ages or a custom key. */
    private static boolean categoryAgeGroup(String s) {
        try {
            AgeGroup.category(s);
            return true;
        } catch (UnknownWireValueException e) {
            return false;
        }
    }

    private static BodyChain ageGroupRule() {
        return body("ageGroup")
                .trim()
                .notEmpty()
                .withMessage("Age group is required")
                .matches(AgeGroupController::categoryAgeGroup)
                .withMessage("Invalid age group");
    }

    @GetMapping({ApiRoutes.ADMIN_DASHBOARD, ApiRoutes.ADMIN_DASHBOARD_STATS})
    @Requires(Capability.ADMIN)
    ApiEnvelope<?> dashboard(HttpServletRequest request) {
        return ApiEnvelope.ok(dashboards.adminStats(CompetitionScope.competitionId(request)));
    }

    @GetMapping(ApiRoutes.ADMIN_SYSTEM_HEALTH)
    @Requires(Capability.ADMIN)
    ApiEnvelope<?> health() {
        return ApiEnvelope.ok(dashboards.health());
    }

    @GetMapping(ApiRoutes.ADMIN_AGE_GROUP_STATUS)
    @Requires(Capability.ADMIN)
    ApiEnvelope<?> status(HttpServletRequest request) {
        return ApiEnvelope.ok(ageGroups.status(CompetitionScope.competitionId(request)));
    }

    /** admin.validator.js startAgeGroup(). */
    @PostMapping(ApiRoutes.ADMIN_START_AGE_GROUP)
    @Requires(Capability.ADMIN)
    ApiEnvelope<?> start(HttpServletRequest request) {
        Map<String, Object> b = BodyParserFilter.bodyOf(request);
        BodyChain.validate(
                b,
                body("gender")
                        .trim()
                        .notEmpty()
                        .withMessage("Gender is required")
                        .isIn(GENDERS)
                        .withMessage("Invalid gender"),
                ageGroupRule(),
                body("competitionType")
                        .trim()
                        .notEmpty()
                        .withMessage("Competition type is required")
                        .isIn(TYPES)
                        .withMessage("Invalid competition type"));
        return startFor(request);
    }

    private ApiEnvelope<?> startFor(HttpServletRequest request) {
        Map<String, Object> b = BodyParserFilter.bodyOf(request);
        return ApiEnvelope.ok(ageGroups.start(
                CompetitionScope.competitionId(request), b.get("gender"), b.get("ageGroup"), b.get("competitionType")));
    }

    /** The Super Admin's start: no validator and no competition context, so Node's findById(undefined) finds none. */
    @PostMapping({ApiRoutes.SUPER_ADMIN_START_AGE_GROUP, ApiRoutes.SUPER_ADMIN_START_AGE_GROUP_ALIAS})
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> superAdminStart(HttpServletRequest request) {
        return startFor(request);
    }

    /** admin.validator.js endAgeGroup(): the param checked (and trimmed) first. */
    @PostMapping(ApiRoutes.ADMIN_END_AGE_GROUP)
    @Requires(Capability.ADMIN)
    ApiEnvelope<?> end(HttpServletRequest request, @PathVariable String ageGroup) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("ageGroup", ageGroup);
        BodyChain.validate(params, ageGroupRule());
        return ApiEnvelope.ok(
                ageGroups.end(CompetitionScope.competitionId(request), JsValues.string(params.get("ageGroup"))));
    }

    @GetMapping(ApiRoutes.SUPER_ADMIN_STATS)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> stats() {
        return ApiEnvelope.ok(dashboards.systemStats());
    }

    @GetMapping(ApiRoutes.SUPER_ADMIN_DASHBOARD)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> superDashboard(HttpServletRequest request) {
        return ApiEnvelope.ok(dashboards.superDashboard(NodeQuery.of(request).get("competitionId")));
    }
}
