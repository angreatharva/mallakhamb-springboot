package com.mallakhamb.modules.team.web;

import static com.mallakhamb.platform.web.validation.BodyChain.body;

import com.mallakhamb.kernel.vocabulary.CompetitionLevel;
import com.mallakhamb.modules.identity.api.TeamCoach;
import com.mallakhamb.modules.team.application.TeamMembership;
import com.mallakhamb.modules.team.application.TeamService;
import com.mallakhamb.platform.access.Capability;
import com.mallakhamb.platform.access.CompetitionScope;
import com.mallakhamb.platform.access.Requires;
import com.mallakhamb.platform.security.auth.Principal;
import com.mallakhamb.platform.web.ApiController;
import com.mallakhamb.platform.web.ApiEnvelope;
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
    private final TeamMembership membership;

    RoleTeamController(TeamService teams, TeamMembership membership) {
        this.teams = teams;
        this.membership = membership;
    }

    private static String levelMessage() {
        return "Level must be " + String.join(", ", LEVELS.subList(0, LEVELS.size() - 1)) + ", or "
                + LEVELS.get(LEVELS.size() - 1);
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

    /** POST /coaches/team: {@code name} required, {@code description} trimmed; as the signed-in coach. */
    @PostMapping(ApiRoutes.COACH_CREATE_TEAM)
    @Requires(Capability.COACH)
    ResponseEntity<?> create(HttpServletRequest request) {
        Map<String, Object> body = BodyParserFilter.bodyOf(request);
        BodyChain.validate(
                body,
                body("name").trim().notEmpty().withMessage("Team name is required"),
                body("description").optional().trim());
        return ResponseEntity.status(201)
                .body(ApiEnvelope.ok(
                        teams.coachCreateTeam(
                                Objects.requireNonNull(principal(request).id()), body),
                        "Team created successfully. You can now register it for competitions."));
    }

    /** GET /coaches/teams: the team coach's active teams, newest first. */
    @GetMapping(ApiRoutes.COACH_TEAMS)
    @Requires(Capability.COACH)
    ApiEnvelope<?> list(HttpServletRequest request) {
        return ApiEnvelope.ok(teams.coachTeams(TeamCoach.of(request, principal(request))));
    }

    /** GET /players/team/level?level=: {@code query('level').isIn(COMPETITION_LEVELS)}. */
    @GetMapping(ApiRoutes.PLAYER_TEAM_AT_LEVEL)
    @Requires(Capability.PLAYER)
    ApiEnvelope<?> atLevel(HttpServletRequest request) {
        Map<String, Object> query = new LinkedHashMap<>(NodeQuery.of(request));
        BodyChain.validate(
                query,
                body("level")
                        .isIn(LEVELS)
                        .withMessage("Level must be " + String.join(", ", LEVELS.subList(0, LEVELS.size() - 1))
                                + ", or " + LEVELS.get(LEVELS.size() - 1)));
        return ApiEnvelope.ok(
                teams.teamAtLevel(Objects.requireNonNull(principal(request).id()), query.get("level")));
    }

    /** GET /players/teams: teams to choose from ({@code level} only when the query gives one string). */
    @GetMapping(ApiRoutes.PLAYER_AVAILABLE_TEAMS)
    @Requires(Capability.PLAYER)
    ApiEnvelope<?> available(HttpServletRequest request) {
        Object level = NodeQuery.of(request).get("level");
        return ApiEnvelope.ok(membership.availableTeams(level instanceof String s ? s : null));
    }

    /** GET /players/team: the athlete's team in the meet of the context. */
    @GetMapping(ApiRoutes.PLAYER_TEAM)
    @Requires(Capability.PLAYER)
    ApiEnvelope<?> playerTeam(HttpServletRequest request) {
        return ApiEnvelope.ok(membership.playerTeam(
                Objects.requireNonNull(principal(request).id()), CompetitionScope.competitionId(request)));
    }

    /** POST /players/team/join: player.validator.js joinTeam. */
    @PostMapping(ApiRoutes.PLAYER_JOIN_TEAM)
    @Requires(Capability.PLAYER)
    ApiEnvelope<?> join(HttpServletRequest request) {
        Map<String, Object> body = BodyParserFilter.bodyOf(request);
        BodyChain.validate(
                body,
                body("teamId")
                        .trim()
                        .notEmpty()
                        .withMessage("Team ID is required")
                        .custom(v -> {
                            if (!(v instanceof String t && t.length() == 24 && org.bson.types.ObjectId.isValid(t))) {
                                throw new BodyChain.JsError("Invalid team ID format");
                            }
                            return true;
                        }),
                body("competitionId").optional().trim().custom(v -> {
                    if (com.mallakhamb.platform.json.JsValues.truthy(v)
                            && !(v instanceof String t && t.length() == 24 && org.bson.types.ObjectId.isValid(t))) {
                        throw new BodyChain.JsError("Invalid competition ID format");
                    }
                    return true;
                }),
                body("level").optional(BodyChain.Optional.FALSY).isIn(LEVELS).withMessage(levelMessage()));
        return ApiEnvelope.ok(
                membership.join(
                        Objects.requireNonNull(principal(request).id()),
                        Objects.requireNonNull(body.get("teamId")),
                        body.get("competitionId"),
                        body.get("level")),
                "Successfully joined team.");
    }
}
