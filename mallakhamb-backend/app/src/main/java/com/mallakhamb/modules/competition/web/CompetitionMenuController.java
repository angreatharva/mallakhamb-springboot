package com.mallakhamb.modules.competition.web;

import com.mallakhamb.modules.competition.application.CompetitionMenuService;
import com.mallakhamb.modules.identity.api.TeamCoach;
import com.mallakhamb.platform.access.Capability;
import com.mallakhamb.platform.access.CompetitionScope;
import com.mallakhamb.platform.access.Requires;
import com.mallakhamb.platform.security.auth.Principal;
import com.mallakhamb.platform.web.ApiController;
import com.mallakhamb.platform.web.ApiEnvelope;
import com.mallakhamb.platform.web.ApiRoutes;
import com.mallakhamb.platform.web.body.BodyParserFilter;
import jakarta.servlet.http.HttpServletRequest;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.bson.Document;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;

/** The meets each role is offered, and the coach's competition context (auth, coach and player routes). */
@ApiController
class CompetitionMenuController {

    private final CompetitionMenuService menus;

    CompetitionMenuController(CompetitionMenuService menus) {
        this.menus = menus;
    }

    private static Principal principal(HttpServletRequest request) {
        return Objects.requireNonNull(Principal.of(request), "authenticate runs first");
    }

    /** auth.controller.js getAssignedCompetitions: {@code { competitions, count }}. */
    @GetMapping(ApiRoutes.ASSIGNED_COMPETITIONS)
    @Requires(Capability.AUTHENTICATED)
    ApiEnvelope<?> assigned(HttpServletRequest request) {
        List<Document> found = menus.assigned(principal(request));
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("competitions", found);
        data.put("count", found.size());
        return ApiEnvelope.ok(data);
    }

    @GetMapping(ApiRoutes.COACH_OPEN_COMPETITIONS)
    @Requires(Capability.COACH)
    ApiEnvelope<?> coachOpen(HttpServletRequest request) {
        return ApiEnvelope.ok(menus.coachOpen(TeamCoach.of(request, principal(request))));
    }

    @GetMapping(ApiRoutes.PLAYER_OPEN_COMPETITIONS)
    @Requires(Capability.PLAYER)
    ApiEnvelope<?> playerOpen() {
        return ApiEnvelope.ok(menus.open());
    }

    /**
     * coach.service.js selectCompetitionForTeam: writes nothing; the coach, the meet as sent (absent when not sent) and
     * their newest active team.
     */
    @PostMapping(ApiRoutes.COACH_SELECT_COMPETITION)
    @Requires(Capability.COACH)
    Map<String, Object> select(HttpServletRequest request) {
        Object coachId = TeamCoach.of(request, principal(request));
        Map<String, Object> body = BodyParserFilter.bodyOf(request);
        List<Document> teams = menus.coachTeams(coachId);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("coachId", coachId);
        if (body.get("competitionId") != null) {
            data.put("competitionId", body.get("competitionId"));
        }
        data.put("teamId", teams.isEmpty() ? null : teams.getFirst().get("_id"));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("success", true);
        out.put("data", data);
        out.put("message", "Competition selected successfully. You can now add players.");
        return out;
    }

    /** coach.service.js getTeamStatus: whether the coach has a team; {@code submitted} is always false. */
    @GetMapping(ApiRoutes.COACH_TEAM_STATUS)
    @Requires(Capability.COACH)
    ApiEnvelope<?> teamStatus(HttpServletRequest request) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("competitionId", CompetitionScope.competitionId(request));
        data.put(
                "hasTeam",
                !menus.coachTeams(TeamCoach.of(request, principal(request))).isEmpty());
        data.put("submitted", false);
        return ApiEnvelope.ok(data);
    }
}
