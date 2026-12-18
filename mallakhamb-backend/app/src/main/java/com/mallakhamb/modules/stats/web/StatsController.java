package com.mallakhamb.modules.stats.web;

import com.mallakhamb.modules.stats.application.AthleteStats;
import com.mallakhamb.platform.access.Capability;
import com.mallakhamb.platform.access.Requires;
import com.mallakhamb.platform.security.auth.Principal;
import com.mallakhamb.platform.web.ApiController;
import com.mallakhamb.platform.web.ApiEnvelope;
import com.mallakhamb.platform.web.ApiRoutes;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Objects;
import org.springframework.web.bind.annotation.GetMapping;

/** stats.controller.js {@code getPlayerStats} and {@code getCoachStats}. */
@ApiController
class StatsController {

    private final AthleteStats athletes;

    StatsController(AthleteStats athletes) {
        this.athletes = athletes;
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
