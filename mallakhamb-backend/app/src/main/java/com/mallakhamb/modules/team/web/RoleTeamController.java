package com.mallakhamb.modules.team.web;

import static com.mallakhamb.platform.web.validation.BodyChain.body;

import com.mallakhamb.kernel.vocabulary.CompetitionLevel;
import com.mallakhamb.modules.identity.api.TeamCoach;
import com.mallakhamb.modules.team.application.TeamService;
import com.mallakhamb.platform.access.Capability;
import com.mallakhamb.platform.access.Requires;
import com.mallakhamb.platform.security.auth.Principal;
import com.mallakhamb.platform.web.ApiController;
import com.mallakhamb.platform.web.ApiRoutes;
import com.mallakhamb.platform.web.body.BodyParserFilter;
import com.mallakhamb.platform.web.query.NodeQuery;
import com.mallakhamb.platform.web.validation.BodyChain;
import jakarta.servlet.http.HttpServletRequest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;

/**
 * The team routes other roles' route files mount: coach.routes.js {@code POST /coaches/team} and
 * {@code GET /coaches/teams} (coach.controller.js createTeam, getCoachTeams), and player.routes.js
 * {@code GET /players/team/level} (player.controller.js getTeamAtLevel). These validate with handleValidationErrors.
 */
@ApiController
class RoleTeamController {

    /** competition-levels.js LEVELS_SENTENCE. */
    private static final List<String> LEVELS = levels();

    private final TeamService teams;

    RoleTeamController(TeamService teams) {
        this.teams = teams;
    }

    private static List<String> levels() {
        List<String> out = new ArrayList<>();
        for (CompetitionLevel l : CompetitionLevel.values()) {
            out.add(l.wire());
        }
        return List.copyOf(out);
    }

    private static Principal principal(HttpServletRequest request) {
        return Objects.requireNonNull(Principal.of(request), "authenticate runs first");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> reqBody(HttpServletRequest request) {
        Object b = request.getAttribute(BodyParserFilter.BODY);
        return b instanceof Map<?, ?> m ? (Map<String, Object>) m : new LinkedHashMap<>();
    }

    private static Map<String, Object> ok(Object data) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("success", true);
        out.put("data", data);
        return out;
    }

    /** POST /coaches/team: {@code name} required, {@code description} trimmed; as the signed-in coach. */
    @PostMapping(ApiRoutes.COACH_CREATE_TEAM)
    @Requires(Capability.COACH)
    ResponseEntity<Map<String, Object>> create(HttpServletRequest request) {
        Map<String, Object> body = reqBody(request);
        BodyChain.validate(
                body,
                body("name").trim().notEmpty().withMessage("Team name is required"),
                body("description").optional().trim());
        Map<String, Object> out = ok(
                teams.coachCreateTeam(Objects.requireNonNull(principal(request).id()), body));
        out.put("message", "Team created successfully. You can now register it for competitions.");
        return ResponseEntity.status(201).body(out);
    }

    /** GET /coaches/teams: the team coach's active teams, newest first. */
    @GetMapping(ApiRoutes.COACH_TEAMS)
    @Requires(Capability.COACH)
    Map<String, Object> list(HttpServletRequest request) {
        return ok(teams.coachTeams(TeamCoach.of(request, principal(request))));
    }

    /** GET /players/team/level?level=: {@code query('level').isIn(COMPETITION_LEVELS)}. */
    @GetMapping(ApiRoutes.PLAYER_TEAM_AT_LEVEL)
    @Requires(Capability.PLAYER)
    Map<String, Object> atLevel(HttpServletRequest request) {
        Map<String, Object> query = new LinkedHashMap<>(NodeQuery.of(request));
        BodyChain.validate(
                query,
                body("level")
                        .isIn(LEVELS)
                        .withMessage("Level must be " + String.join(", ", LEVELS.subList(0, LEVELS.size() - 1))
                                + ", or " + LEVELS.get(LEVELS.size() - 1)));
        return ok(teams.teamAtLevel(Objects.requireNonNull(principal(request).id()), query.get("level")));
    }
}
