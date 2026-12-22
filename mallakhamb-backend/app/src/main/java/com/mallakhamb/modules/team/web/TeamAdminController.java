package com.mallakhamb.modules.team.web;

import static com.mallakhamb.platform.web.validation.BodyChain.body;

import com.mallakhamb.modules.team.application.TeamAdminService;
import com.mallakhamb.platform.access.Capability;
import com.mallakhamb.platform.access.CompetitionScope;
import com.mallakhamb.platform.access.Requires;
import com.mallakhamb.platform.audit.Corrections;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.security.auth.Principal;
import com.mallakhamb.platform.web.ApiController;
import com.mallakhamb.platform.web.ApiEnvelope;
import com.mallakhamb.platform.web.ApiRoutes;
import com.mallakhamb.platform.web.body.BodyParserFilter;
import com.mallakhamb.platform.web.query.NodeQuery;
import com.mallakhamb.platform.web.validation.BodyChain;
import com.mallakhamb.platform.web.validation.CommonRules;
import com.mallakhamb.platform.web.validation.QueryRules;
import jakarta.servlet.http.HttpServletRequest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;

/** superadmin-corrections.routes.js Phase 4: {@code /superadmin/fix/teams} (team-admin.service.js). */
@ApiController
class TeamAdminController {

    private final TeamAdminService teams;
    private final java.time.Clock clock;

    private final com.mallakhamb.realtime.api.RealtimePublisher publisher;

    TeamAdminController(
            TeamAdminService teams, java.time.Clock clock, com.mallakhamb.realtime.api.RealtimePublisher publisher) {
        this.teams = teams;
        this.clock = clock;
        this.publisher = publisher;
    }

    /**
     * admin.service.js's {@code TEAM_APPROVED} / {@code TEAM_REJECTED} to {@code competition_<team.competition>}: a
     * team has no {@code competition} path, so Node's room is {@code competition_undefined}, kept.
     */
    private void reviewed(
            org.bson.Document team, String teamId, String event, @org.jspecify.annotations.Nullable Object reason) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("teamId", teamId);
        if (team.containsKey("name")) {
            p.put("teamName", team.get("name"));
        }
        if (reason != null) {
            p.put("reason", reason);
        }
        Object competition = team.get("competition");
        publisher.toRoom("competition_" + (competition == null ? "undefined" : JsValues.string(competition)), event, p);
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

    /** {@code id(name)}: {@code param(name).isMongoId().withMessage('Invalid <name>')}, handleValidationErrors. */
    private static void ids(String... nameValue) {
        Map<String, Object> params = new LinkedHashMap<>();
        BodyChain[] chains = new BodyChain[nameValue.length / 2];
        for (int i = 0; i < nameValue.length; i += 2) {
            params.put(nameValue[i], nameValue[i + 1]);
            chains[i / 2] = body(nameValue[i]).matches(CommonRules::isMongoId).withMessage("Invalid " + nameValue[i]);
        }
        BodyChain.validate(params, chains);
    }

    @GetMapping(ApiRoutes.SA_SEARCH_TEAMS)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> search(HttpServletRequest request) {
        Map<String, Object> q = NodeQuery.of(request);
        return ApiEnvelope.ok(
                teams.search(q.get("q"), q.containsKey("includeDeleted") ? q.get("includeDeleted") : "true"), null);
    }

    @GetMapping(ApiRoutes.SA_TEAM_DETAIL)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> detail(@PathVariable String teamId) {
        ids("teamId", teamId);
        return ApiEnvelope.ok(teams.detail(teamId), null);
    }

    @PutMapping(ApiRoutes.SA_RENAME_TEAM)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> rename(HttpServletRequest request, @PathVariable String teamId) {
        ids("teamId", teamId);
        return ApiEnvelope.ok(teams.update(actor(request), teamId, BodyParserFilter.bodyOf(request)), null);
    }

    @PostMapping(ApiRoutes.SA_DELETE_TEAM)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> delete(HttpServletRequest request, @PathVariable String teamId) {
        ids("teamId", teamId);
        return ApiEnvelope.ok(
                teams.setDeleted(
                        actor(request),
                        teamId,
                        true,
                        BodyParserFilter.bodyOf(request).get("reason")),
                null);
    }

    @PostMapping(ApiRoutes.SA_RESTORE_TEAM)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> restore(HttpServletRequest request, @PathVariable String teamId) {
        ids("teamId", teamId);
        return ApiEnvelope.ok(
                teams.setDeleted(
                        actor(request),
                        teamId,
                        false,
                        BodyParserFilter.bodyOf(request).get("reason")),
                null);
    }

    @PostMapping(ApiRoutes.SA_CHANGE_COACH)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> changeCoach(HttpServletRequest request, @PathVariable String teamId) {
        ids("teamId", teamId);
        return ApiEnvelope.ok(
                teams.changeCoach(actor(request), teamId, BodyParserFilter.bodyOf(request)), "Coach changed.");
    }

    /** super-admin.controller.js getAllTeams: {@code gender}, {@code ageGroup}, {@code competition} when given. */
    @GetMapping(ApiRoutes.SUPER_ADMIN_LIST_TEAMS)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> listTeams(HttpServletRequest request) {
        Map<String, Object> q = NodeQuery.of(request);
        return ApiEnvelope.ok(teams.allTeams(q.get("gender"), q.get("ageGroup"), q.get("competition")), null);
    }

    /** super-admin.controller.js getTeamDetails (admin.service.js). */
    @GetMapping(ApiRoutes.SUPER_ADMIN_TEAM_DETAILS)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> teamDetails(HttpServletRequest request, @PathVariable String teamId) {
        Map<String, Object> q = NodeQuery.of(request);
        return ApiEnvelope.ok(
                teams.teamDetails(teamId, q.get("gender"), q.get("ageGroup"), q.get("competition")), null);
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
    ApiEnvelope<?> removeCoCoach(
            HttpServletRequest request, @PathVariable String teamId, @PathVariable String coachId) {
        ids("teamId", teamId);
        ids("coachId", coachId);
        return ApiEnvelope.ok(
                teams.removeCoCoach(
                        actor(request),
                        teamId,
                        coachId,
                        BodyParserFilter.bodyOf(request).get("reason")),
                null);
    }

    // ---- admin.routes.js: the meet's teams (admin.service.js) ------------------------------------------------------

    /** {@code String(v).slice(0, 100)}, matched literally, case-insensitive. */
    private static Map<String, Object> literal(Object v) {
        String s = JsValues.string(v);
        s = s.length() > 100 ? s.substring(0, 100) : s;
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("$regex", s.replaceAll("[.*+?^${}()|\\[\\]\\\\]", "\\\\$0"));
        out.put("$options", "i");
        return out;
    }

    /** admin.controller.js getAllTeams: the meet's entered teams, by category and name, a page at a time. */
    @GetMapping(ApiRoutes.ADMIN_LIST_TEAMS)
    @Requires(Capability.ADMIN)
    ApiEnvelope<?> adminTeams(HttpServletRequest request) {
        List<BodyChain> chains = new ArrayList<>(QueryRules.pagination());
        chains.add(QueryRules.ageGroup());
        chains.add(QueryRules.gender());
        chains.add(body("status")
                .optional()
                .trim()
                .isIn(List.of("pending", "approved", "rejected", "submitted"))
                .withMessage("Invalid status"));
        chains.add(body("coachName")
                .optional()
                .trim()
                .isLength(1, 100)
                .withMessage("Coach name must be between 1 and 100 characters"));
        chains.add(body("teamName")
                .optional()
                .trim()
                .isLength(1, 100)
                .withMessage("Team name must be between 1 and 100 characters"));
        Map<String, Object> q = QueryRules.validated(NodeQuery.of(request), chains);
        Map<String, Object> names = new LinkedHashMap<>();
        // `status` is read and passed on; the service spreads it into the Team query, where nothing has it
        if (JsValues.truthy(q.get("status"))) {
            names.put("status", q.get("status"));
        }
        if (JsValues.truthy(q.get("coachName"))) {
            names.put("coachName", literal(Objects.requireNonNull(q.get("coachName"))));
        }
        if (JsValues.truthy(q.get("teamName"))) {
            names.put("name", literal(Objects.requireNonNull(q.get("teamName"))));
        }
        return ApiEnvelope.ok(
                teams.adminTeams(
                        Objects.requireNonNull(CompetitionScope.competitionId(request)),
                        JsValues.truthy(q.get("gender")) ? q.get("gender") : null,
                        JsValues.truthy(q.get("ageGroup")) ? q.get("ageGroup") : null,
                        names,
                        QueryRules.intOr(q.get("page"), 1),
                        QueryRules.intOr(q.get("limit"), 10)),
                null);
    }

    /** admin.controller.js getTeamDetails: the meet the caller named (checked by the chain), else their own. */
    @GetMapping(ApiRoutes.ADMIN_TEAM_DETAILS)
    @Requires(Capability.ADMIN)
    ApiEnvelope<?> adminTeam(HttpServletRequest request, @PathVariable String teamId) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("teamId", teamId);
        BodyChain.validate(params, CommonRules.objectId("teamId"));
        Map<String, Object> q = NodeQuery.of(request);
        Object competition =
                JsValues.truthy(q.get("competition")) ? q.get("competition") : CompetitionScope.competitionId(request);
        return ApiEnvelope.ok(
                teams.teamDetails(
                        teamId,
                        JsValues.truthy(q.get("gender")) ? q.get("gender") : null,
                        JsValues.truthy(q.get("ageGroup")) ? q.get("ageGroup") : null,
                        JsValues.truthy(competition) ? competition : null),
                null);
    }

    private static String reviewer(HttpServletRequest request) {
        return JsValues.string(Objects.requireNonNull(Principal.of(request)).id());
    }

    @PutMapping(ApiRoutes.ADMIN_APPROVE_TEAM)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> approve(HttpServletRequest request, @PathVariable String teamId) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("teamId", teamId);
        BodyChain.validate(params, CommonRules.objectId("teamId"));
        BodyChain.validate(
                BodyParserFilter.bodyOf(request),
                body("notes")
                        .optional()
                        .trim()
                        .isLength(0, 500)
                        .withMessage("Notes must not exceed 500 characters")
                        .escape());
        Map<String, Object> set = new LinkedHashMap<>();
        set.put("status", "approved");
        set.put("approvedBy", reviewer(request));
        set.put("approvedAt", new java.util.Date(clock.millis()));
        org.bson.Document reviewed = teams.review(teamId, set);
        reviewed(reviewed, teamId, "team_approved", null);
        return ApiEnvelope.ok(reviewed, "Team approved successfully");
    }

    @PutMapping(ApiRoutes.ADMIN_REJECT_TEAM)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> reject(HttpServletRequest request, @PathVariable String teamId) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("teamId", teamId);
        BodyChain.validate(params, CommonRules.objectId("teamId"));
        Map<String, Object> b = BodyParserFilter.bodyOf(request);
        BodyChain.validate(
                b,
                body("reason")
                        .trim()
                        .notEmpty()
                        .withMessage("Rejection reason is required")
                        .isLength(10, 500)
                        .withMessage("Reason must be between 10 and 500 characters")
                        .escape());
        Map<String, Object> set = new LinkedHashMap<>();
        set.put("status", "rejected");
        set.put("rejectionReason", b.get("reason"));
        set.put("rejectedBy", reviewer(request));
        set.put("rejectedAt", new java.util.Date(clock.millis()));
        org.bson.Document reviewed = teams.review(teamId, set);
        reviewed(reviewed, teamId, "team_rejected", b.get("reason"));
        return ApiEnvelope.ok(reviewed, "Team rejected");
    }
}
