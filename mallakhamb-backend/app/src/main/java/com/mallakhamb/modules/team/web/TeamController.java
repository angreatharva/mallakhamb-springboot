package com.mallakhamb.modules.team.web;

import static com.mallakhamb.platform.web.validation.BodyChain.body;

import com.mallakhamb.modules.identity.api.TeamCoach;
import com.mallakhamb.modules.team.application.TeamMembership;
import com.mallakhamb.modules.team.application.TeamService;
import com.mallakhamb.platform.access.Capability;
import com.mallakhamb.platform.access.Requires;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.security.auth.Principal;
import com.mallakhamb.platform.web.ApiController;
import com.mallakhamb.platform.web.ApiRoutes;
import com.mallakhamb.platform.web.body.BodyParserFilter;
import com.mallakhamb.platform.web.validation.BodyChain;
import com.mallakhamb.platform.web.validation.CommonRules;
import jakarta.servlet.http.HttpServletRequest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;

/**
 * team.routes.js and team.controller.js: {@code /api/teams}. The list and every write are a coach's; a team's detail
 * and stats any signed-in user's. Each answer carries its value twice, under {@code data} and a legacy alias
 * ({@code teams}, {@code team}, {@code stats}).
 *
 * <p>These routes validate with their own {@code validate()}, not handleValidationErrors: a 400 written in place (no
 * correlation id) whose {@code details} are keyed by {@code err.param}, which express-validator 7 no longer sets, so
 * every message lands on {@code "undefined"} and the last one wins.
 */
@ApiController
class TeamController {

    /** validator.js {@code isBoolean} (strict). */
    private static final Set<String> BOOLEANS = Set.of("true", "false", "1", "0");

    private final TeamService teams;
    private final TeamMembership membership;

    TeamController(TeamService teams, TeamMembership membership) {
        this.teams = teams;
        this.membership = membership;
    }

    private static Principal principal(HttpServletRequest request) {
        return Objects.requireNonNull(Principal.of(request), "authenticate runs first");
    }

    /** An optional id in the body: checked only when present and truthy. */
    private static BodyChain optionalId(String field, String message) {
        return body(field).optional().trim().custom(v -> {
            if (v instanceof String s && !s.isEmpty() && !CommonRules.isObjectId(s)) {
                throw new BodyChain.JsError(message);
            }
            return true;
        });
    }

    /** team.routes.js {@code validate}: null when the chains pass, else the 400 Node writes. */
    private static @Nullable ResponseEntity<Map<String, Object>> validate(
            Map<String, Object> input, BodyChain... chains) {
        List<BodyChain.FieldError> errors = new ArrayList<>();
        for (BodyChain c : chains) {
            c.run(input, errors);
        }
        if (errors.isEmpty()) {
            return null;
        }
        Map<String, Object> details = new LinkedHashMap<>();
        for (BodyChain.FieldError e : errors) {
            details.put("undefined", e.msg());
        }
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("message", "Validation failed");
        error.put("code", "VALIDATION_ERROR");
        error.put("details", details);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("success", false);
        out.put("error", error);
        return ResponseEntity.status(400).body(out);
    }

    /** {@code req.params.id} after the chain's {@code trim()}. */
    private static String checkedId(Map<String, Object> params) {
        return JsValues.string(Objects.requireNonNull(params.get("id")));
    }

    private static Map<String, Object> params(String id) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("id", id);
        return p;
    }

    private static Map<String, Object> answer(@Nullable Object data, @Nullable String message, String alias) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("success", true);
        out.put("data", data);
        if (message != null) {
            out.put("message", message);
        }
        out.put(alias, data);
        return out;
    }

    /** GET /teams: the calling coach's teams (a co-coach's main coach's). */
    @GetMapping(ApiRoutes.LIST_TEAMS)
    @Requires(Capability.COACH)
    Map<String, Object> list(HttpServletRequest request) {
        return answer(teams.getTeamsByCoach(TeamCoach.of(request, principal(request))), null, "teams");
    }

    /** GET /teams/:id. */
    @GetMapping(ApiRoutes.GET_TEAM)
    @Requires(Capability.AUTHENTICATED)
    ResponseEntity<Map<String, Object>> get(@PathVariable String id) {
        Map<String, Object> p = params(id);
        ResponseEntity<Map<String, Object>> invalid = validate(p, CommonRules.objectId("id"));
        if (invalid != null) {
            return invalid;
        }
        return ResponseEntity.ok(answer(teams.getTeamById(checkedId(p)), null, "team"));
    }

    /** GET /teams/:id/stats: the service's stats; for a hidden team, the detail's 404. */
    @GetMapping(ApiRoutes.TEAM_STATS)
    @Requires(Capability.AUTHENTICATED)
    ResponseEntity<Map<String, Object>> stats(@PathVariable String id) {
        Map<String, Object> p = params(id);
        ResponseEntity<Map<String, Object>> invalid = validate(p, CommonRules.objectId("id"));
        if (invalid != null) {
            return invalid;
        }
        String teamId = checkedId(p);
        Map<String, Object> stats = teams.getTeamStats(teamId);
        Object out = stats != null ? stats : fallbackStats(teams.getTeamById(teamId));
        return ResponseEntity.ok(answer(out, null, "stats"));
    }

    /**
     * team.controller.js getTeamStats's fallback: the counts from the team's detail (which throws the 404 for a hidden
     * team unless a detail is still cached), keyed {@code byAgeGroup} as the controller keys it.
     */
    private static Map<String, Object> fallbackStats(Object team) {
        Object players = JsValues.get(team, "players");
        List<?> list = players instanceof List<?> l ? l : List.of();
        double male = 0;
        double female = 0;
        Map<String, Object> byAgeGroup = new LinkedHashMap<>();
        for (Object entry : list) {
            Object player = JsValues.truthy(JsValues.get(entry, "player")) ? JsValues.get(entry, "player") : entry;
            Object g = JsValues.get(player, "gender");
            String gender = JsValues.truthy(g) ? JsValues.string(g).toLowerCase(java.util.Locale.ROOT) : "";
            if (gender.equals("male")) {
                male++;
            }
            if (gender.equals("female")) {
                female++;
            }
            Object a = JsValues.get(player, "ageGroup");
            String key = JsValues.truthy(a) ? JsValues.string(a) : "unknown";
            byAgeGroup.put(key, (byAgeGroup.get(key) instanceof Double d ? d : 0d) + 1);
        }
        Map<String, Object> byGender = new LinkedHashMap<>();
        byGender.put("male", male);
        byGender.put("female", female);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("totalPlayers", (double) list.size());
        out.put("byGender", byGender);
        out.put("byAgeGroup", byAgeGroup);
        return out;
    }

    /** POST /teams. */
    @PostMapping(ApiRoutes.CREATE_TEAM)
    @Requires(Capability.COACH)
    ResponseEntity<Map<String, Object>> create(HttpServletRequest request) {
        Map<String, Object> body = BodyParserFilter.bodyOf(request);
        ResponseEntity<Map<String, Object>> invalid = validate(
                body,
                body("name")
                        .trim()
                        .notEmpty()
                        .withMessage("Team name is required")
                        .isLength(3, 100)
                        .withMessage("Team name must be between 3 and 100 characters")
                        .escape(),
                optionalId("coachId", "Invalid coach ID format"),
                body("description")
                        .optional()
                        .trim()
                        .isLength(0, 500)
                        .withMessage("Description must not exceed 500 characters")
                        .escape(),
                optionalId("competitionId", "Invalid competition ID format"));
        if (invalid != null) {
            return invalid;
        }
        Object coachId = Objects.requireNonNull(principal(request).id());
        return ResponseEntity.status(201)
                .body(answer(teams.createTeam(body, coachId), "Team created successfully", "team"));
    }

    /** PUT /teams/:id. */
    @PutMapping(ApiRoutes.UPDATE_TEAM)
    @Requires(Capability.COACH)
    ResponseEntity<Map<String, Object>> update(HttpServletRequest request, @PathVariable String id) {
        Map<String, Object> body = BodyParserFilter.bodyOf(request);
        ResponseEntity<Map<String, Object>> invalid = validate(
                body,
                body("name")
                        .optional()
                        .trim()
                        .isLength(3, 100)
                        .withMessage("Team name must be between 3 and 100 characters")
                        .escape(),
                body("description")
                        .optional()
                        .trim()
                        .isLength(0, 500)
                        .withMessage("Description must not exceed 500 characters")
                        .escape(),
                body("isActive")
                        .optional()
                        .matches(BOOLEANS::contains)
                        .withMessage("isActive must be a boolean value"));
        if (invalid != null) {
            return invalid;
        }
        Object updated = teams.updateTeam(id, TeamCoach.of(request, principal(request)), body);
        return ResponseEntity.ok(answer(updated, "Team updated successfully", "team"));
    }

    /** DELETE /teams/:id. */
    @DeleteMapping(ApiRoutes.DELETE_TEAM)
    @Requires(Capability.COACH)
    ResponseEntity<Map<String, Object>> delete(HttpServletRequest request, @PathVariable String id) {
        Map<String, Object> p = params(id);
        ResponseEntity<Map<String, Object>> invalid = validate(p, CommonRules.objectId("id"));
        if (invalid != null) {
            return invalid;
        }
        teams.deleteTeam(checkedId(p), Objects.requireNonNull(principal(request).id()));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("success", true);
        out.put("message", "Team deleted successfully");
        return ResponseEntity.ok(out);
    }

    /** {@code field}: trimmed, required, a 24-hex id (mongoose isValid; other shapes: K70). */
    private static BodyChain requiredId(String field, String required, String invalid) {
        return body(field).trim().notEmpty().withMessage(required).custom(v -> {
            if (!(v instanceof String t && t.length() == 24 && org.bson.types.ObjectId.isValid(t))) {
                throw new BodyChain.JsError(invalid);
            }
            return true;
        });
    }

    /** team.validator.js addPlayer / removePlayer: {@code param('id')} and {@code body('playerId')}. */
    private static @Nullable ResponseEntity<Map<String, Object>> rosterInvalid(
            Map<String, Object> input, HttpServletRequest request) {
        input.put("playerId", BodyParserFilter.bodyOf(request).get("playerId"));
        return validate(
                input,
                requiredId("id", "Team ID is required", "Invalid team ID format"),
                requiredId("playerId", "Player ID is required", "Invalid player ID format"));
    }

    /** POST /teams/:id/players: the coach adds an athlete to their own active team. */
    @PostMapping(ApiRoutes.TEAM_ADD_PLAYER)
    @Requires(Capability.COACH)
    ResponseEntity<Map<String, Object>> addPlayer(HttpServletRequest request, @PathVariable String id) {
        Map<String, Object> input = params(id);
        ResponseEntity<Map<String, Object>> invalid = rosterInvalid(input, request);
        if (invalid != null) {
            return invalid;
        }
        Object team = membership.addPlayer(
                checkedId(input),
                JsValues.string(Objects.requireNonNull(input.get("playerId"))),
                TeamCoach.of(request, principal(request)));
        return ResponseEntity.ok(answer(team, "Player added to team successfully", "team"));
    }

    /** DELETE /teams/:id/players: the coach takes an athlete off their own active team. */
    @DeleteMapping(ApiRoutes.TEAM_REMOVE_PLAYER)
    @Requires(Capability.COACH)
    ResponseEntity<Map<String, Object>> removePlayer(HttpServletRequest request, @PathVariable String id) {
        Map<String, Object> input = params(id);
        ResponseEntity<Map<String, Object>> invalid = rosterInvalid(input, request);
        if (invalid != null) {
            return invalid;
        }
        Object team = membership.removePlayer(
                checkedId(input),
                JsValues.string(Objects.requireNonNull(input.get("playerId"))),
                TeamCoach.of(request, principal(request)));
        return ResponseEntity.ok(answer(team, "Player removed from team successfully", "team"));
    }
}
