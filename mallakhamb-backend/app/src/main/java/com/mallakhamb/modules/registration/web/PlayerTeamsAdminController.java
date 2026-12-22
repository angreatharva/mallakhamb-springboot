package com.mallakhamb.modules.registration.web;

import static com.mallakhamb.platform.web.validation.BodyChain.body;

import com.mallakhamb.kernel.vocabulary.CompetitionLevel;
import com.mallakhamb.modules.registration.application.PlayerTeamsAdmin;
import com.mallakhamb.platform.access.Capability;
import com.mallakhamb.platform.access.Requires;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.security.auth.Principal;
import com.mallakhamb.platform.web.ApiController;
import com.mallakhamb.platform.web.ApiEnvelope;
import com.mallakhamb.platform.web.ApiRoutes;
import com.mallakhamb.platform.web.body.BodyParserFilter;
import com.mallakhamb.platform.web.validation.BodyChain;
import com.mallakhamb.platform.web.validation.CommonRules;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;

/**
 * super-admin.routes.js "Player teams": {@code GET /superadmin/player-teams/players/:playerId} and {@code POST
 * .../remove-entries} (player-team-admin.controller.js, player-team-admin.validator.js).
 */
@ApiController
class PlayerTeamsAdminController {

    private static final List<String> LEVELS =
            Arrays.stream(CompetitionLevel.values()).map(CompetitionLevel::wire).toList();

    private final PlayerTeamsAdmin playerTeams;
    private final com.mallakhamb.modules.registration.application.PlayerTransfers transfers;

    PlayerTeamsAdminController(
            PlayerTeamsAdmin playerTeams, com.mallakhamb.modules.registration.application.PlayerTransfers transfers) {
        this.playerTeams = playerTeams;
        this.transfers = transfers;
    }

    private static Object actorId(HttpServletRequest request) {
        return Objects.requireNonNull(Objects.requireNonNull(Principal.of(request), "authenticate runs first")
                .id());
    }

    /** {@code id(field, where)}: isMongoId, "<field> is not a valid id". */
    private static BodyChain id(String field) {
        return body(field).matches(CommonRules::isMongoId).withMessage(field + " is not a valid id");
    }

    /** player-team-admin.validator.js {@code search()}: q, when given, a string of 80 characters at most. */
    @GetMapping(ApiRoutes.SA_PLAYER_TEAMS_SEARCH)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> search(HttpServletRequest request) {
        Map<String, Object> q = com.mallakhamb.platform.web.validation.QueryRules.validated(
                com.mallakhamb.platform.web.query.NodeQuery.of(request),
                List.of(body("q").optional().isString().isLength(0, 80)));
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("players", playerTeams.search(q.get("q")));
        return ApiEnvelope.ok(data, null);
    }

    @PostMapping(ApiRoutes.SA_PLAYER_TEAMS_CORRECT)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> correct(HttpServletRequest request, @PathVariable String playerId) {
        Map<String, Object> body = BodyParserFilter.bodyOf(request);
        Map<String, Object> input = new LinkedHashMap<>(body);
        input.put("playerId", playerId);
        BodyChain.validate(
                input,
                playerId(),
                body("level").isIn(LEVELS).withMessage("Choose a competition level"),
                id("teamId"),
                body("reason").isString().trim().isLength(5, 500).withMessage("Give a reason (5 to 500 characters)"));
        return ApiEnvelope.ok(
                playerTeams.correct(
                        actorId(request), playerId, input.get("level"), input.get("teamId"), input.get("reason")),
                "Team corrected");
    }

    @GetMapping(ApiRoutes.SA_PLAYER_TEAMS_CONFLICTS)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> conflicts() {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("conflicts", playerTeams.listConflicts());
        return ApiEnvelope.ok(data, null);
    }

    @PostMapping(ApiRoutes.SA_PLAYER_TEAMS_RESOLVE)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> resolve(HttpServletRequest request, @PathVariable String conflictId) {
        Map<String, Object> body = BodyParserFilter.bodyOf(request);
        Map<String, Object> input = new LinkedHashMap<>(body);
        input.put("conflictId", conflictId);
        BodyChain.validate(input, id("conflictId"), id("teamId"));
        return ApiEnvelope.ok(
                playerTeams.resolveConflict(actorId(request), conflictId, input.get("teamId")), "Conflict resolved");
    }

    /** player-team-admin.validator.js {@code history()}: each filter, when given, a level, an id or a page. */
    @GetMapping(ApiRoutes.SA_PLAYER_TEAMS_HISTORY)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> history(HttpServletRequest request) {
        Map<String, Object> q = com.mallakhamb.platform.web.validation.QueryRules.validated(
                com.mallakhamb.platform.web.query.NodeQuery.of(request),
                List.of(
                        body("level").optional().isIn(LEVELS),
                        body("teamId").optional().matches(CommonRules::isMongoId),
                        body("playerId").optional().matches(CommonRules::isMongoId),
                        body("page").optional().isInt(1, 10000)));
        return ApiEnvelope.ok(
                playerTeams.history(q.get("level"), q.get("teamId"), q.get("playerId"), q.get("page")), null);
    }

    /** superadmin-corrections.routes.js {@code /fix/transfer/preview}: no validator, the service checks. */
    @GetMapping(ApiRoutes.SA_TRANSFER_PREVIEW)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> transferPreview(HttpServletRequest request) {
        Map<String, Object> q = com.mallakhamb.platform.web.query.NodeQuery.of(request);
        return ApiEnvelope.ok(transfers.preview(q.get("playerId"), q.get("toTeamId"), q.get("level")), null);
    }

    @PostMapping(ApiRoutes.SA_TRANSFER)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> transfer(HttpServletRequest request) {
        Principal p = Objects.requireNonNull(Principal.of(request), "authenticate runs first");
        Object name = p.user().get("name");
        com.mallakhamb.platform.audit.Corrections.Actor actor = new com.mallakhamb.platform.audit.Corrections.Actor(
                JsValues.string(Objects.requireNonNull(p.id())),
                JsValues.truthy(name) ? JsValues.string(name) : null,
                null);
        return ApiEnvelope.ok(transfers.transfer(actor, BodyParserFilter.bodyOf(request)), "Player moved.");
    }

    /** {@code id('playerId')}: isMongoId, "playerId is not a valid id". */
    private static BodyChain playerId() {
        return body("playerId").matches(CommonRules::isMongoId).withMessage("playerId is not a valid id");
    }

    @GetMapping(ApiRoutes.SA_PLAYER_TEAMS_DETAIL)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> detail(@PathVariable String playerId) {
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("playerId", playerId);
        BodyChain.validate(input, playerId());
        return ApiEnvelope.ok(playerTeams.detail(playerId), null);
    }

    @PostMapping(ApiRoutes.SA_PLAYER_TEAMS_REMOVE_ENTRIES)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> removeEntries(HttpServletRequest request, @PathVariable String playerId) {
        Map<String, Object> body = BodyParserFilter.bodyOf(request);
        Map<String, Object> input = new LinkedHashMap<>(body);
        input.put("playerId", playerId);
        BodyChain.validate(input, playerId(), body("level").isIn(LEVELS).withMessage("Choose a competition level"));
        Principal p = Objects.requireNonNull(Principal.of(request), "authenticate runs first");
        return ApiEnvelope.ok(
                playerTeams.removeEntries(Objects.requireNonNull(p.id()), playerId, body.get("level")),
                "Removed from those squads");
    }
}
