package com.mallakhamb.modules.results.web;

import com.mallakhamb.modules.results.application.Rankings;
import com.mallakhamb.platform.access.Capability;
import com.mallakhamb.platform.access.CompetitionScope;
import com.mallakhamb.platform.access.Requires;
import com.mallakhamb.platform.web.ApiController;
import com.mallakhamb.platform.web.ApiEnvelope;
import com.mallakhamb.platform.web.ApiRoutes;
import com.mallakhamb.platform.web.query.NodeQuery;
import com.mallakhamb.platform.web.validation.QueryRules;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;

/**
 * admin.controller.js {@code getTeamRankings} (the admin's two routes with admin.validator.js's age-group rule, the
 * Super Admin's with none) and {@code getIndividualRankings}.
 */
@ApiController
class RankingsController {

    private final Rankings rankings;

    RankingsController(Rankings rankings) {
        this.rankings = rankings;
    }

    private static Map<String, Object> ageGroupChecked(HttpServletRequest request) {
        return QueryRules.validated(NodeQuery.of(request), List.of(QueryRules.categoryAgeGroupRequired()));
    }

    private ApiEnvelope<?> team(HttpServletRequest request, Map<String, Object> q) {
        return ApiEnvelope.ok(rankings.team(
                CompetitionScope.fromRequest(request), q.get("ageGroup"), q.get("gender"), q.get("competitionType")));
    }

    @GetMapping(ApiRoutes.ADMIN_TEAM_RANKINGS)
    @Requires(Capability.ADMIN)
    ApiEnvelope<?> adminTeam(HttpServletRequest request) {
        return team(request, ageGroupChecked(request));
    }

    @GetMapping(ApiRoutes.ADMIN_TEAM_RANKINGS_ALIAS)
    @Requires(Capability.ADMIN)
    ApiEnvelope<?> adminTeamAlias(HttpServletRequest request) {
        return team(request, ageGroupChecked(request));
    }

    @GetMapping(ApiRoutes.SUPER_ADMIN_TEAM_RANKINGS)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> superAdminTeam(HttpServletRequest request) {
        return team(request, NodeQuery.of(request));
    }

    @GetMapping(ApiRoutes.ADMIN_INDIVIDUAL_RANKINGS)
    @Requires(Capability.ADMIN)
    ApiEnvelope<?> adminIndividual(HttpServletRequest request) {
        Map<String, Object> q = ageGroupChecked(request);
        return ApiEnvelope.ok(rankings.individual(CompetitionScope.fromRequest(request), q.get("ageGroup")));
    }
}
