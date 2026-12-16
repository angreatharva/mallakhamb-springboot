package com.mallakhamb.modules.scoring.web;

import static com.mallakhamb.platform.web.validation.BodyChain.body;

import com.mallakhamb.modules.scoring.application.ScoreCorrections;
import com.mallakhamb.platform.access.Capability;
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
import jakarta.servlet.http.HttpServletRequest;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;

/** superadmin-corrections.routes.js Phase 5: {@code /superadmin/fix/scores} (score-correction.service.js). */
@ApiController
class ScoreCorrectionsController {

    private final ScoreCorrections scores;

    ScoreCorrectionsController(ScoreCorrections scores) {
        this.scores = scores;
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

    @GetMapping(ApiRoutes.SA_LIST_SCORES)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> list(HttpServletRequest request) {
        return ApiEnvelope.ok(scores.list(NodeQuery.of(request)), null);
    }

    @PostMapping(ApiRoutes.SA_CORRECT_SCORE)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> correct(HttpServletRequest request, @PathVariable String scoreId, @PathVariable String rowId) {
        ids("scoreId", scoreId, "rowId", rowId);
        return ApiEnvelope.ok(
                scores.correct(actor(request), scoreId, rowId, BodyParserFilter.bodyOf(request)), "Score corrected.");
    }

    @PostMapping(ApiRoutes.SA_UNLOCK_FOR_JUDGES)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> unlock(HttpServletRequest request, @PathVariable String scoreId, @PathVariable String playerId) {
        ids("scoreId", scoreId, "playerId", playerId);
        return ApiEnvelope.ok(
                scores.unlockPlayer(actor(request), scoreId, playerId, BodyParserFilter.bodyOf(request)),
                "Unlocked for the judges.");
    }
}
