package com.mallakhamb.modules.registration.web;

import static com.mallakhamb.platform.web.validation.BodyChain.body;

import com.mallakhamb.modules.registration.application.AdminPlayers;
import com.mallakhamb.platform.access.Capability;
import com.mallakhamb.platform.access.CompetitionScope;
import com.mallakhamb.platform.access.Requires;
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
import java.time.Clock;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;

/** admin.routes.js player management (admin.controller.js, admin.service.js). */
@ApiController
class AdminPlayersController {

    private final AdminPlayers players;
    private final Clock clock;

    AdminPlayersController(AdminPlayers players, Clock clock) {
        this.players = players;
        this.clock = clock;
    }

    /** mongoose.Types.ObjectId.isValid: a 24-hex string (other shapes: K70). */
    private static BodyChain.Custom teamIdFormat() {
        return value -> {
            if (!(value instanceof String t && t.length() == 24 && org.bson.types.ObjectId.isValid(t))) {
                throw new BodyChain.JsError("Invalid team ID format");
            }
            return true;
        };
    }

    private static void playerId(String playerId) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("playerId", playerId);
        BodyChain.validate(params, CommonRules.objectId("playerId"));
    }

    private static Object userId(HttpServletRequest request) {
        return Objects.requireNonNull(
                Objects.requireNonNull(Principal.of(request)).id());
    }

    /** admin.controller.js getAllPlayers: the meet's entered athletes, a page at a time. */
    @GetMapping(ApiRoutes.ADMIN_LIST_PLAYERS)
    @Requires(Capability.ADMIN)
    ApiEnvelope<?> list(HttpServletRequest request) {
        List<BodyChain> chains = new ArrayList<>(QueryRules.pagination());
        chains.add(QueryRules.ageGroup());
        chains.add(QueryRules.gender());
        chains.add(body("teamId").optional().custom(teamIdFormat()));
        chains.add(body("status")
                .optional()
                .trim()
                .isIn(List.of("active", "inactive"))
                .withMessage("Status must be active or inactive"));
        Map<String, Object> q = QueryRules.validated(NodeQuery.of(request), chains);
        return ApiEnvelope.ok(
                players.entered(
                        Objects.requireNonNull(CompetitionScope.competitionId(request)),
                        q.get("ageGroup"),
                        q.get("gender"),
                        q.get("teamId"),
                        JsValues.truthy(q.get("status")) ? "active".equals(q.get("status")) : null,
                        QueryRules.intOr(q.get("page"), 1),
                        QueryRules.intOr(q.get("limit"), 10)),
                null);
    }

    @GetMapping(ApiRoutes.ADMIN_PLAYER_DETAILS)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> details(@PathVariable String playerId) {
        playerId(playerId);
        return ApiEnvelope.ok(players.details(playerId), null);
    }

    @PutMapping(ApiRoutes.ADMIN_UPDATE_PLAYER_STATUS)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> status(HttpServletRequest request, @PathVariable String playerId) {
        playerId(playerId);
        Map<String, Object> b = BodyParserFilter.bodyOf(request);
        BodyChain.validate(
                b,
                body("status")
                        .trim()
                        .notEmpty()
                        .withMessage("Status is required")
                        .isIn(List.of("active", "inactive", "disqualified"))
                        .withMessage("Status must be active, inactive, or disqualified"));
        Map<String, Object> set = new LinkedHashMap<>();
        set.put("status", b.get("status"));
        set.put("statusUpdatedBy", userId(request));
        set.put("statusUpdatedAt", new Date(clock.millis()));
        return ApiEnvelope.ok(players.setStatus(playerId, set), "Player status updated successfully");
    }

    @PutMapping(ApiRoutes.ADMIN_ASSIGN_PLAYER_TEAM)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> assign(HttpServletRequest request, @PathVariable String playerId) {
        playerId(playerId);
        Map<String, Object> b = BodyParserFilter.bodyOf(request);
        BodyChain.validate(
                b,
                body("teamId")
                        .trim()
                        .notEmpty()
                        .withMessage("Team ID is required")
                        .custom(teamIdFormat()));
        Object teamId = Objects.requireNonNull(b.get("teamId"));
        Map<String, Object> set = new LinkedHashMap<>();
        set.put("team", teamId);
        set.put("assignedBy", userId(request));
        set.put("assignedAt", new Date(clock.millis()));
        return ApiEnvelope.ok(players.assign(playerId, teamId, set), "Player assigned to team successfully");
    }
}
