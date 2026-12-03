package com.mallakhamb.modules.team.web;

import static com.mallakhamb.platform.web.validation.BodyChain.body;

import com.mallakhamb.modules.team.application.TeamAdminService;
import com.mallakhamb.platform.access.Capability;
import com.mallakhamb.platform.access.Requires;
import com.mallakhamb.platform.audit.Corrections;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.security.auth.Principal;
import com.mallakhamb.platform.web.ApiController;
import com.mallakhamb.platform.web.ApiRoutes;
import com.mallakhamb.platform.web.body.BodyParserFilter;
import com.mallakhamb.platform.web.query.NodeQuery;
import com.mallakhamb.platform.web.validation.BodyChain;
import jakarta.servlet.http.HttpServletRequest;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;

/** superadmin-corrections.routes.js Phase 4: {@code /superadmin/fix/teams} (team-admin.service.js). */
@ApiController
class TeamAdminController {

    /** validator.js {@code isMongoId}. */
    private static final Pattern MONGO_ID = Pattern.compile("(?i)(0x|0h)?[0-9a-f]+");

    private final TeamAdminService teams;

    TeamAdminController(TeamAdminService teams) {
        this.teams = teams;
    }

    /** {@code actorOf(req)}: the super admin's id and name. */
    private static Corrections.Actor actor(HttpServletRequest request) {
        Principal p = Objects.requireNonNull(Principal.of(request), "authenticate runs first");
        Object name = p.user().get("name");
        return new Corrections.Actor(
                JsValues.string(Objects.requireNonNull(p.id())),
                JsValues.truthy(name) ? JsValues.string(name) : null,
                null);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> reqBody(HttpServletRequest request) {
        Object b = request.getAttribute(BodyParserFilter.BODY);
        return b instanceof Map<?, ?> m ? (Map<String, Object>) m : new LinkedHashMap<>();
    }

    /** {@code id(name)}: {@code param(name).isMongoId().withMessage('Invalid <name>')}, handleValidationErrors. */
    private static void ids(String... nameValue) {
        Map<String, Object> params = new LinkedHashMap<>();
        BodyChain[] chains = new BodyChain[nameValue.length / 2];
        for (int i = 0; i < nameValue.length; i += 2) {
            params.put(nameValue[i], nameValue[i + 1]);
            chains[i / 2] = body(nameValue[i])
                    .matches(s -> s.length() == 24 && MONGO_ID.matcher(s).matches())
                    .withMessage("Invalid " + nameValue[i]);
        }
        BodyChain.validate(params, chains);
    }

    private static Map<String, Object> ok(Object data, @Nullable String message) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("success", true);
        out.put("data", data);
        if (message != null) {
            out.put("message", message);
        }
        return out;
    }

    @GetMapping(ApiRoutes.SA_SEARCH_TEAMS)
    @Requires(Capability.SUPERADMIN)
    Map<String, Object> search(HttpServletRequest request) {
        Map<String, Object> q = NodeQuery.of(request);
        return ok(teams.search(q.get("q"), q.containsKey("includeDeleted") ? q.get("includeDeleted") : "true"), null);
    }

    @GetMapping(ApiRoutes.SA_TEAM_DETAIL)
    @Requires(Capability.SUPERADMIN)
    Map<String, Object> detail(@PathVariable String teamId) {
        ids("teamId", teamId);
        return ok(teams.detail(teamId), null);
    }

    @PutMapping(ApiRoutes.SA_RENAME_TEAM)
    @Requires(Capability.SUPERADMIN)
    Map<String, Object> rename(HttpServletRequest request, @PathVariable String teamId) {
        ids("teamId", teamId);
        return ok(teams.update(actor(request), teamId, reqBody(request)), null);
    }

    @PostMapping(ApiRoutes.SA_DELETE_TEAM)
    @Requires(Capability.SUPERADMIN)
    Map<String, Object> delete(HttpServletRequest request, @PathVariable String teamId) {
        ids("teamId", teamId);
        return ok(
                teams.setDeleted(actor(request), teamId, true, reqBody(request).get("reason")), null);
    }

    @PostMapping(ApiRoutes.SA_RESTORE_TEAM)
    @Requires(Capability.SUPERADMIN)
    Map<String, Object> restore(HttpServletRequest request, @PathVariable String teamId) {
        ids("teamId", teamId);
        return ok(
                teams.setDeleted(actor(request), teamId, false, reqBody(request).get("reason")), null);
    }

    @PostMapping(ApiRoutes.SA_CHANGE_COACH)
    @Requires(Capability.SUPERADMIN)
    Map<String, Object> changeCoach(HttpServletRequest request, @PathVariable String teamId) {
        ids("teamId", teamId);
        return ok(teams.changeCoach(actor(request), teamId, reqBody(request)), "Coach changed.");
    }

    /** super-admin.controller.js getAllTeams: {@code gender}, {@code ageGroup}, {@code competition} when given. */
    @GetMapping(ApiRoutes.SUPER_ADMIN_LIST_TEAMS)
    @Requires(Capability.SUPERADMIN)
    Map<String, Object> listTeams(HttpServletRequest request) {
        Map<String, Object> q = NodeQuery.of(request);
        return ok(teams.allTeams(q.get("gender"), q.get("ageGroup"), q.get("competition")), null);
    }

    /** super-admin.controller.js getTeamDetails (admin.service.js). */
    @GetMapping(ApiRoutes.SUPER_ADMIN_TEAM_DETAILS)
    @Requires(Capability.SUPERADMIN)
    Map<String, Object> teamDetails(HttpServletRequest request, @PathVariable String teamId) {
        Map<String, Object> q = NodeQuery.of(request);
        return ok(teams.teamDetails(teamId, q.get("gender"), q.get("ageGroup"), q.get("competition")), null);
    }

    /** super-admin.controller.js deleteTeam. */
    @DeleteMapping(ApiRoutes.SUPER_ADMIN_DELETE_TEAM)
    @Requires(Capability.SUPERADMIN)
    Map<String, Object> hideTeam(@PathVariable String teamId) {
        teams.hideTeam(teamId);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("success", true);
        out.put("message", "Team deleted successfully.");
        return out;
    }

    @PostMapping(ApiRoutes.SA_REMOVE_CO_COACH)
    @Requires(Capability.SUPERADMIN)
    Map<String, Object> removeCoCoach(
            HttpServletRequest request, @PathVariable String teamId, @PathVariable String coachId) {
        ids("teamId", teamId);
        ids("coachId", coachId);
        return ok(
                teams.removeCoCoach(
                        actor(request), teamId, coachId, reqBody(request).get("reason")),
                null);
    }
}
