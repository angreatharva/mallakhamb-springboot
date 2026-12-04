package com.mallakhamb.modules.team.web;

import com.mallakhamb.modules.team.application.SubmittedTeams;
import com.mallakhamb.platform.access.Capability;
import com.mallakhamb.platform.access.CompetitionScope;
import com.mallakhamb.platform.access.Requires;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.web.ApiController;
import com.mallakhamb.platform.web.ApiEnvelope;
import com.mallakhamb.platform.web.ApiRoutes;
import com.mallakhamb.platform.web.query.NodeQuery;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.web.bind.annotation.GetMapping;

/**
 * admin.controller.js {@code getSubmittedTeams} on its four routes: the admin's (meet from the context), the judges'
 * and admins' public one, and the Super Admin's two (meet from the query).
 */
@ApiController
class SubmittedTeamsController {

    private final SubmittedTeams submitted;

    SubmittedTeamsController(SubmittedTeams submitted) {
        this.submitted = submitted;
    }

    private static @Nullable Object truthy(Map<String, Object> q, String key) {
        return JsValues.truthy(q.get(key)) ? q.get(key) : null;
    }

    private ApiEnvelope<?> answer(HttpServletRequest request) {
        Map<String, Object> q = NodeQuery.of(request);
        SubmittedTeams.Filters filters = new SubmittedTeams.Filters(
                truthy(q, "gender"), truthy(q, "ageGroup"), truthy(q, "competitionType"), truthy(q, "apparatus"));
        return ApiEnvelope.ok(submitted.submitted(CompetitionScope.fromRequest(request), filters), null);
    }

    @GetMapping(ApiRoutes.ADMIN_SUBMITTED_TEAMS)
    @Requires(Capability.ADMIN)
    ApiEnvelope<?> admin(HttpServletRequest request) {
        return answer(request);
    }

    @GetMapping(ApiRoutes.PUBLIC_SUBMITTED_TEAMS)
    @Requires(Capability.JUDGE_OR_ADMIN)
    ApiEnvelope<?> scoring(HttpServletRequest request) {
        return answer(request);
    }

    @GetMapping(ApiRoutes.SUPER_ADMIN_SUBMITTED_TEAMS)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> superAdmin(HttpServletRequest request) {
        return answer(request);
    }

    @GetMapping(ApiRoutes.SUPER_ADMIN_SUBMITTED_TEAMS_ALIAS)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> superAdminAlias(HttpServletRequest request) {
        return answer(request);
    }
}
