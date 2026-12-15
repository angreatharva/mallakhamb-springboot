package com.mallakhamb.modules.registration.web;

import static com.mallakhamb.platform.web.validation.BodyChain.body;

import com.mallakhamb.kernel.vocabulary.CompetitionLevel;
import com.mallakhamb.modules.registration.application.PlayerTeamsAdmin;
import com.mallakhamb.platform.access.Capability;
import com.mallakhamb.platform.access.Requires;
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

    PlayerTeamsAdminController(PlayerTeamsAdmin playerTeams) {
        this.playerTeams = playerTeams;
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
