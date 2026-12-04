package com.mallakhamb.modules.registration.web;

import static com.mallakhamb.platform.web.validation.BodyChain.body;

import com.mallakhamb.modules.registration.application.EntriesAdmin;
import com.mallakhamb.platform.access.Capability;
import com.mallakhamb.platform.access.Requires;
import com.mallakhamb.platform.audit.Corrections;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.security.auth.Principal;
import com.mallakhamb.platform.web.ApiController;
import com.mallakhamb.platform.web.ApiEnvelope;
import com.mallakhamb.platform.web.ApiRoutes;
import com.mallakhamb.platform.web.body.BodyParserFilter;
import com.mallakhamb.platform.web.validation.BodyChain;
import com.mallakhamb.platform.web.validation.CommonRules;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import java.util.Objects;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;

/** superadmin-corrections.routes.js Phase 6: {@code /superadmin/fix/entries} (entries-admin.service.js). */
@ApiController
class EntriesAdminController {

    private final EntriesAdmin entries;

    EntriesAdminController(EntriesAdmin entries) {
        this.entries = entries;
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

    /** {@code id(name)}: {@code param(name).isMongoId().withMessage('Invalid <name>')}, then its own 400. */
    private static void id(String name, String value) {
        BodyChain.validate(
                Map.of(name, value), body(name).matches(CommonRules::isMongoId).withMessage("Invalid " + name));
    }

    /** {@code meetTeam}: the meet's id, then the team's, each answered on its own. */
    private static void meetTeam(String competitionId, String teamId) {
        id("competitionId", competitionId);
        id("teamId", teamId);
    }

    @GetMapping(ApiRoutes.SA_ENTRY_TEAMS)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> teams(@PathVariable String competitionId) {
        id("competitionId", competitionId);
        return ApiEnvelope.ok(entries.teams(competitionId), null);
    }

    @GetMapping(ApiRoutes.SA_ENTRY)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> entry(@PathVariable String competitionId, @PathVariable String teamId) {
        meetTeam(competitionId, teamId);
        return ApiEnvelope.ok(entries.entry(competitionId, teamId), null);
    }

    @PostMapping(ApiRoutes.SA_ENTRY_ADD_PLAYER)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> addPlayer(
            HttpServletRequest request, @PathVariable String competitionId, @PathVariable String teamId) {
        meetTeam(competitionId, teamId);
        return ApiEnvelope.ok(
                entries.addPlayer(actor(request), competitionId, teamId, BodyParserFilter.bodyOf(request)), null);
    }

    @PutMapping(ApiRoutes.SA_ENTRY_UPDATE_PLAYER)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> updatePlayer(
            HttpServletRequest request,
            @PathVariable String competitionId,
            @PathVariable String teamId,
            @PathVariable String playerId) {
        meetTeam(competitionId, teamId);
        id("playerId", playerId);
        return ApiEnvelope.ok(
                entries.updatePlayer(actor(request), competitionId, teamId, playerId, BodyParserFilter.bodyOf(request)),
                null);
    }

    @PostMapping(ApiRoutes.SA_ENTRY_REMOVE_PLAYER)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> removePlayer(
            HttpServletRequest request,
            @PathVariable String competitionId,
            @PathVariable String teamId,
            @PathVariable String playerId) {
        meetTeam(competitionId, teamId);
        id("playerId", playerId);
        return ApiEnvelope.ok(
                entries.removePlayer(actor(request), competitionId, teamId, playerId, BodyParserFilter.bodyOf(request)),
                null);
    }

    @PostMapping(ApiRoutes.SA_ENTRY_STATUS)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> status(HttpServletRequest request, @PathVariable String competitionId, @PathVariable String teamId) {
        meetTeam(competitionId, teamId);
        return ApiEnvelope.ok(
                entries.setStatus(actor(request), competitionId, teamId, BodyParserFilter.bodyOf(request)), null);
    }

    @PostMapping(ApiRoutes.SA_ENTRY_MONEY)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> money(HttpServletRequest request, @PathVariable String competitionId, @PathVariable String teamId) {
        meetTeam(competitionId, teamId);
        return ApiEnvelope.ok(
                entries.recordMoney(actor(request), competitionId, teamId, BodyParserFilter.bodyOf(request)), null);
    }
}
