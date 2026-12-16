package com.mallakhamb.modules.scoring.web;

import static com.mallakhamb.platform.web.validation.BodyChain.body;

import com.mallakhamb.kernel.vocabulary.AgeGroup;
import com.mallakhamb.kernel.wire.UnknownWireValueException;
import com.mallakhamb.modules.scoring.application.ScoreReads;
import com.mallakhamb.platform.access.Capability;
import com.mallakhamb.platform.access.CompetitionScope;
import com.mallakhamb.platform.access.Requires;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.web.ApiController;
import com.mallakhamb.platform.web.ApiEnvelope;
import com.mallakhamb.platform.web.ApiRoutes;
import com.mallakhamb.platform.web.query.NodeQuery;
import com.mallakhamb.platform.web.validation.BodyChain;
import com.mallakhamb.platform.web.validation.CommonRules;
import com.mallakhamb.platform.web.validation.QueryRules;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;

/**
 * admin.controller.js {@code getTeamScores} and {@code getIndividualScores} on the admin's routes (with
 * admin.validator.js's age-group rule), the judges' team route and the Super Admin's two.
 */
@ApiController
class ScoreReadsController {

    private final ScoreReads reads;

    ScoreReadsController(ScoreReads reads) {
        this.reads = reads;
    }

    private static boolean categoryAgeGroup(String s) {
        try {
            AgeGroup.category(s);
            return true;
        } catch (UnknownWireValueException e) {
            return false;
        }
    }

    /** admin.validator.js {@code getTeamScores()} / {@code getIndividualScores()}. */
    private static Map<String, Object> ageGroupChecked(HttpServletRequest request) {
        BodyChain rule = body("ageGroup")
                .trim()
                .notEmpty()
                .withMessage("Age group is required")
                .matches(ScoreReadsController::categoryAgeGroup)
                .withMessage("Invalid age group");
        return QueryRules.validated(NodeQuery.of(request), List.of(rule));
    }

    private ApiEnvelope<?> team(HttpServletRequest request, Map<String, Object> q) {
        // a teamId that is not an id is ignored, not turned into a query error
        String teamId = JsValues.truthy(q.get("teamId")) ? JsValues.string(q.get("teamId")) : "";
        return ApiEnvelope.ok(reads.teamScores(
                CompetitionScope.fromRequest(request),
                q.get("ageGroup"),
                q.get("gender"),
                q.get("competitionType"),
                q.get("apparatus"),
                CommonRules.isObjectId(teamId) ? teamId : null));
    }

    private ApiEnvelope<?> individual(HttpServletRequest request, Map<String, Object> q) {
        return ApiEnvelope.ok(reads.individualScores(
                CompetitionScope.fromRequest(request),
                q.get("ageGroup"),
                q.get("gender"),
                q.get("competitionType"),
                q.get("apparatus")));
    }

    /** public.validator.js {@code getPublicScores()}: the meet required, the team optional, both ids. */
    @GetMapping(ApiRoutes.PUBLIC_SCORES)
    @Requires(Capability.PUBLIC)
    ApiEnvelope<?> publicScores(HttpServletRequest request) {
        Map<String, Object> q = QueryRules.validated(
                NodeQuery.of(request),
                List.of(
                        CommonRules.objectId("competitionId"),
                        body("teamId").optional(BodyChain.Optional.FALSY).trim().custom(v -> {
                            if (!CommonRules.isObjectId(v)) {
                                throw new BodyChain.JsError("Invalid teamId format");
                            }
                            return true;
                        })));
        return ApiEnvelope.ok(reads.publicScores(
                java.util.Objects.requireNonNull(q.get("competitionId")),
                q.get("teamId"),
                q.get("gender"),
                q.get("ageGroup"),
                q.get("competitionType"),
                q.get("apparatus")));
    }

    @GetMapping(ApiRoutes.ADMIN_TEAM_SCORES)
    @Requires(Capability.ADMIN)
    ApiEnvelope<?> adminTeam(HttpServletRequest request) {
        return team(request, ageGroupChecked(request));
    }

    @GetMapping(ApiRoutes.ADMIN_INDIVIDUAL_SCORES)
    @Requires(Capability.ADMIN)
    ApiEnvelope<?> adminIndividual(HttpServletRequest request) {
        return individual(request, ageGroupChecked(request));
    }

    @GetMapping(ApiRoutes.JUDGE_TEAM_SCORES)
    @Requires(Capability.JUDGE)
    ApiEnvelope<?> judgeTeam(HttpServletRequest request) {
        return team(request, NodeQuery.of(request));
    }

    @GetMapping(ApiRoutes.SUPER_ADMIN_TEAM_SCORES)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> superAdminTeam(HttpServletRequest request) {
        return team(request, NodeQuery.of(request));
    }

    @GetMapping(ApiRoutes.SUPER_ADMIN_INDIVIDUAL_SCORES)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> superAdminIndividual(HttpServletRequest request) {
        return individual(request, NodeQuery.of(request));
    }
}
