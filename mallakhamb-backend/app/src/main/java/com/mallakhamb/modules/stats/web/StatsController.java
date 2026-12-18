package com.mallakhamb.modules.stats.web;

import static com.mallakhamb.platform.web.validation.BodyChain.body;

import com.mallakhamb.modules.stats.application.AthleteStats;
import com.mallakhamb.modules.stats.application.JudgeStats;
import com.mallakhamb.platform.access.Capability;
import com.mallakhamb.platform.access.Requires;
import com.mallakhamb.platform.security.auth.Principal;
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
import java.util.Objects;
import org.springframework.web.bind.annotation.GetMapping;

/** stats.controller.js: the player's, the coach's and the judge's stats, and the admin judge fairness board. */
@ApiController
class StatsController {

    private final AthleteStats athletes;
    private final JudgeStats judges;

    StatsController(AthleteStats athletes, JudgeStats judges) {
        this.athletes = athletes;
        this.judges = judges;
    }

    /** stats.routes.js {@code optionalCompetition}: the meet, when given, an id; its raw value (or null) back. */
    private static @org.jspecify.annotations.Nullable Object competition(HttpServletRequest request) {
        Map<String, Object> q = QueryRules.validated(
                NodeQuery.of(request),
                List.of(body("competition")
                        .optional(BodyChain.Optional.FALSY)
                        .matches(CommonRules::isMongoId)
                        .withMessage("competition must be an id")));
        Object competition = q.get("competition");
        return com.mallakhamb.platform.json.JsValues.truthy(competition) ? competition : null;
    }

    @GetMapping(ApiRoutes.STATS_JUDGE)
    @Requires(Capability.JUDGE)
    ApiEnvelope<?> judge(HttpServletRequest request) {
        Object competition = competition(request);
        return ApiEnvelope.ok(
                judges.judge(Objects.requireNonNull(Principal.of(request)).user(), competition));
    }

    @GetMapping(ApiRoutes.STATS_JUDGE_FAIRNESS)
    @Requires(Capability.ADMIN)
    ApiEnvelope<?> judgeFairness(HttpServletRequest request) {
        Object competition = competition(request);
        Principal p = Objects.requireNonNull(Principal.of(request));
        return ApiEnvelope.ok(judges.fairness(p.user(), p.userType(), competition));
    }

    @GetMapping(ApiRoutes.STATS_PLAYER)
    @Requires(Capability.PLAYER)
    ApiEnvelope<?> player(HttpServletRequest request) {
        return ApiEnvelope.ok(
                athletes.player(Objects.requireNonNull(Principal.of(request)).user()));
    }

    @GetMapping(ApiRoutes.STATS_COACH)
    @Requires(Capability.COACH)
    ApiEnvelope<?> coach(HttpServletRequest request) {
        return ApiEnvelope.ok(
                athletes.coach(Objects.requireNonNull(Principal.of(request)).user()));
    }
}
