package com.mallakhamb.modules.panel.web;

import com.mallakhamb.modules.identity.application.SessionService;
import com.mallakhamb.modules.panel.application.PanelJudge;
import com.mallakhamb.platform.access.Capability;
import com.mallakhamb.platform.access.Requires;
import com.mallakhamb.platform.security.auth.Principal;
import com.mallakhamb.platform.web.ApiController;
import com.mallakhamb.platform.web.ApiEnvelope;
import com.mallakhamb.platform.web.ApiRoutes;
import com.mallakhamb.platform.web.query.NodeQuery;
import com.mallakhamb.platform.web.validation.BodyChain;
import com.mallakhamb.platform.web.validation.CommonRules;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;

/**
 * judge.controller.js {@code getAssignments}, {@code getAssignedCompetitions}, {@code setCompetitionContext} (which
 * moves the judge's access cookie to the new meet too), {@code getCompetitionDetails} and {@code getTeamPlayers},
 * with judge.validator.js's id checks.
 */
@ApiController
class PanelJudgeController {

    private final PanelJudge panel;
    private final SessionService sessions;

    PanelJudgeController(PanelJudge panel, SessionService sessions) {
        this.panel = panel;
        this.sessions = sessions;
    }

    private static Principal principal(HttpServletRequest request) {
        return Objects.requireNonNull(Principal.of(request), "authenticate runs first");
    }

    private static Object me(HttpServletRequest request) {
        return Objects.requireNonNull(principal(request).id());
    }

    /** {@code mongoId(field, 'param').withMessage(message)}. */
    private static void validId(String field, String value, String message) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put(field, value);
        BodyChain.validate(params, CommonRules.objectId(field).withMessage(message));
    }

    @GetMapping(ApiRoutes.JUDGE_ASSIGNMENTS)
    @Requires(Capability.JUDGE)
    ApiEnvelope<?> assignments(HttpServletRequest request) {
        return ApiEnvelope.ok(panel.assignments(me(request)), null);
    }

    @GetMapping(ApiRoutes.JUDGE_COMPETITIONS)
    @Requires(Capability.JUDGE)
    ApiEnvelope<?> competitions(HttpServletRequest request) {
        return ApiEnvelope.ok(panel.competitionsOf(me(request)), null);
    }

    @PutMapping(ApiRoutes.JUDGE_SET_COMPETITION)
    @Requires(Capability.JUDGE)
    ApiEnvelope<?> setCompetition(
            HttpServletRequest request, HttpServletResponse response, @PathVariable String competitionId) {
        validId("competitionId", competitionId, "Valid competition ID is required");
        Map<String, Object> result = panel.setCompetition(
                me(request), competitionId, principal(request).authTime());
        if (result.get("token") instanceof String token && !token.isEmpty()) {
            sessions.setAccessCookie(response, token, null);
        }
        return ApiEnvelope.ok(result, "Competition context set successfully");
    }

    @GetMapping(ApiRoutes.JUDGE_COMPETITION_DETAILS)
    @Requires(Capability.JUDGE)
    ApiEnvelope<?> details(HttpServletRequest request, @PathVariable String competitionId) {
        validId("competitionId", competitionId, "Valid competition ID is required");
        return ApiEnvelope.ok(panel.details(me(request), competitionId), null);
    }

    @GetMapping(ApiRoutes.JUDGE_TEAM_PLAYERS)
    @Requires(Capability.JUDGE)
    ApiEnvelope<?> teamPlayers(HttpServletRequest request, @PathVariable String teamId) {
        validId("teamId", teamId, "Valid team ID is required");
        Map<String, Object> q = NodeQuery.of(request);
        Object session = principal(request).user().get("currentCompetition");
        return ApiEnvelope.ok(
                panel.teamPlayers(
                        me(request), teamId, q.get("gender"), q.get("ageGroup"), q.get("competitionType"), session),
                null);
    }
}
