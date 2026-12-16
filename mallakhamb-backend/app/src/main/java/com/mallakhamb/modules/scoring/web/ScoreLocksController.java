package com.mallakhamb.modules.scoring.web;

import static com.mallakhamb.platform.web.validation.BodyChain.body;

import com.mallakhamb.kernel.vocabulary.AgeGroup;
import com.mallakhamb.kernel.wire.UnknownWireValueException;
import com.mallakhamb.modules.scoring.application.ScoreLocks;
import com.mallakhamb.platform.access.Capability;
import com.mallakhamb.platform.access.CompetitionScope;
import com.mallakhamb.platform.access.Requires;
import com.mallakhamb.platform.audit.AuditOperation;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.security.auth.Principal;
import com.mallakhamb.platform.web.ApiController;
import com.mallakhamb.platform.web.ApiEnvelope;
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
import org.jspecify.annotations.Nullable;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;

/**
 * admin.controller.js {@code unlockScores}, {@code unlockPlayerForJudges}, {@code restoreSlipEdits},
 * {@code restoreSlipEditsAsSenior} and {@code lockScores}: on the admin's routes (audited, with their validators), the
 * Super Admin's (bare) and the Senior Judge's.
 */
@ApiController
class ScoreLocksController {

    /** judge-slip.util.js {@code PANEL_JUDGE_TYPES}. */
    private static final List<String> PANEL_JUDGE_TYPES =
            List.of("Senior Judge", "Judge 1", "Judge 2", "Judge 3", "Judge 4");

    private final ScoreLocks locks;
    private final AuditOperation audit;

    ScoreLocksController(ScoreLocks locks, AuditOperation audit) {
        this.locks = locks;
        this.audit = audit;
    }

    private static Principal principal(HttpServletRequest request) {
        return Objects.requireNonNull(Principal.of(request));
    }

    private static Object actor(HttpServletRequest request) {
        return ScoreLocks.actorId(principal(request).id());
    }

    /** {@code scoreScope(req)}: a Super Admin reaches every meet; an admin only the one they work in. */
    private static @Nullable String scope(HttpServletRequest request) {
        Principal p = principal(request);
        return "superadmin".equals(p.userType()) || "superadmin".equals(p.role()) ? null : meet(request);
    }

    /** {@code req.competitionId} as a string, or null. */
    private static @Nullable String meet(HttpServletRequest request) {
        Object id = CompetitionScope.competitionId(request);
        return JsValues.truthy(id) ? JsValues.string(id) : null;
    }

    /** {@code typeof req.body?.x === 'string' ? req.body.x : undefined}. */
    private static @Nullable String text(Map<String, Object> body, String key) {
        return body.get(key) instanceof String s ? s : null;
    }

    /** The handler's own 400: Node's bare {@code { success: false, error: { message, code } }}. */
    private static ResponseEntity<Object> invalid(String message) {
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("message", message);
        error.put("code", "VALIDATION_ERROR");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("success", false);
        out.put("error", error);
        return ResponseEntity.status(400).body(out);
    }

    private static boolean ids(String scoreId, String playerId) {
        return CommonRules.isObjectId(scoreId) && CommonRules.isObjectId(playerId);
    }

    /** auditScoreUpdated: {@code { scoreId, updatedFields: Object.keys(req.body) }}. */
    private void audited(HttpServletRequest request, String scoreId, Map<String, Object> body) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("scoreId", scoreId);
        details.put("updatedFields", new ArrayList<>(body.keySet()));
        audit.record(request, "SCORE_UPDATED", details, 200);
    }

    // ---- the sheet unlock

    @PutMapping(ApiRoutes.ADMIN_UNLOCK_SCORE)
    @Requires(Capability.ADMIN)
    ApiEnvelope<?> adminUnlock(HttpServletRequest request, @PathVariable String scoreId) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("scoreId", scoreId);
        BodyChain.validate(params, CommonRules.objectId("scoreId")); // scoringValidator.getScoreById()
        String id = String.valueOf(params.get("scoreId"));
        ApiEnvelope<?> out = ApiEnvelope.ok(locks.unlockSheet(id, actor(request), scope(request)));
        audited(request, id, BodyParserFilter.bodyOf(request));
        return out;
    }

    @PutMapping(ApiRoutes.SUPER_ADMIN_UNLOCK_SCORE)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> superUnlock(HttpServletRequest request, @PathVariable String scoreId) {
        return ApiEnvelope.ok(locks.unlockSheet(scoreId, actor(request), scope(request)));
    }

    // ---- the athlete unlock

    private ResponseEntity<?> unlockAthlete(HttpServletRequest request, String scoreId, String playerId) {
        if (!ids(scoreId, playerId)) {
            return invalid("Invalid score or player id");
        }
        Map<String, Object> body = BodyParserFilter.bodyOf(request);
        return ResponseEntity.ok(ApiEnvelope.ok(
                locks.unlockAthlete(scoreId, playerId, text(body, "apparatus"), actor(request), scope(request))));
    }

    @PutMapping(ApiRoutes.ADMIN_UNLOCK_PLAYER_FOR_JUDGES)
    @Requires(Capability.ADMIN)
    ResponseEntity<?> adminUnlockAthlete(
            HttpServletRequest request, @PathVariable String scoreId, @PathVariable String playerId) {
        ResponseEntity<?> out = unlockAthlete(request, scoreId, playerId);
        if (out.getStatusCode().is2xxSuccessful()) {
            audited(request, scoreId, BodyParserFilter.bodyOf(request));
        }
        return out;
    }

    @PutMapping(ApiRoutes.SUPER_ADMIN_UNLOCK_PLAYER_FOR_JUDGES)
    @Requires(Capability.SUPERADMIN)
    ResponseEntity<?> superUnlockAthlete(
            HttpServletRequest request, @PathVariable String scoreId, @PathVariable String playerId) {
        return unlockAthlete(request, scoreId, playerId);
    }

    // ---- the Edit My Score restore

    private ResponseEntity<?> restore(HttpServletRequest request, String scoreId, String playerId) {
        if (!ids(scoreId, playerId)) {
            return invalid("Invalid score or player id");
        }
        Map<String, Object> body = BodyParserFilter.bodyOf(request);
        String judgeType = text(body, "judgeType");
        if (judgeType != null && !judgeType.isEmpty() && !PANEL_JUDGE_TYPES.contains(judgeType)) {
            return invalid("Unknown judge seat");
        }
        return ResponseEntity.ok(ApiEnvelope.ok(
                locks.restoreEdits(scoreId, playerId, text(body, "apparatus"), judgeType, scope(request))));
    }

    @PutMapping(ApiRoutes.APIADMIN_RESTORE_SLIP_EDITS)
    @Requires(Capability.ADMIN)
    ResponseEntity<?> adminRestore(
            HttpServletRequest request, @PathVariable String scoreId, @PathVariable String playerId) {
        ResponseEntity<?> out = restore(request, scoreId, playerId);
        if (out.getStatusCode().is2xxSuccessful()) {
            audited(request, scoreId, BodyParserFilter.bodyOf(request));
        }
        return out;
    }

    @PutMapping(ApiRoutes.APISUPERADMIN_RESTORE_SLIP_EDITS)
    @Requires(Capability.SUPERADMIN)
    ResponseEntity<?> superRestore(
            HttpServletRequest request, @PathVariable String scoreId, @PathVariable String playerId) {
        return restore(request, scoreId, playerId);
    }

    @PutMapping(ApiRoutes.JUDGE_RESTORE_SLIP_EDITS)
    @Requires(Capability.JUDGE)
    ResponseEntity<?> seniorRestore(
            HttpServletRequest request, @PathVariable String scoreId, @PathVariable String playerId) {
        if (!ids(scoreId, playerId)) {
            return invalid("Invalid score or player id");
        }
        Map<String, Object> body = BodyParserFilter.bodyOf(request);
        String judgeType = text(body, "judgeType");
        if (judgeType == null || !PANEL_JUDGE_TYPES.contains(judgeType)) {
            return invalid("Choose which judge to unlock");
        }
        return ResponseEntity.ok(ApiEnvelope.ok(locks.restoreEditsAsSenior(
                scoreId,
                playerId,
                text(body, "apparatus"),
                judgeType,
                principal(request).judgeAssignments())));
    }

    // ---- the category lock

    private static boolean categoryAgeGroup(String s) {
        try {
            AgeGroup.category(s);
            return true;
        } catch (UnknownWireValueException e) {
            return false;
        }
    }

    /** admin.validator.js's age-group rule on the body (lockScores, recalculateScores). */
    private static BodyChain ageGroupRule() {
        return body("ageGroup")
                .trim()
                .notEmpty()
                .withMessage("Age group is required")
                .matches(ScoreLocksController::categoryAgeGroup)
                .withMessage("Invalid age group");
    }

    @PutMapping(ApiRoutes.ADMIN_LOCK_SCORES)
    @Requires(Capability.ADMIN)
    ApiEnvelope<?> adminLock(HttpServletRequest request) {
        Map<String, Object> body = BodyParserFilter.bodyOf(request);
        BodyChain.validate(body, ageGroupRule()); // admin.validator.js lockScores()
        return ApiEnvelope.ok(locks.lockAgeGroup(meet(request), body.get("ageGroup"), actor(request)));
    }

    @PostMapping(ApiRoutes.ADMIN_RECALCULATE_SCORES)
    @Requires(Capability.ADMIN)
    ApiEnvelope<?> adminRecalculate(HttpServletRequest request) {
        Map<String, Object> body = BodyParserFilter.bodyOf(request);
        BodyChain.validate(body, ageGroupRule()); // admin.validator.js recalculateScores()
        return ApiEnvelope.ok(locks.recalculate(meet(request), body.get("ageGroup"), actor(request)));
    }

    @PostMapping(ApiRoutes.SUPER_ADMIN_RECALCULATE_SCORES)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> superRecalculate(HttpServletRequest request) {
        return ApiEnvelope.ok(locks.recalculate(
                meet(request), BodyParserFilter.bodyOf(request).get("ageGroup"), actor(request)));
    }

    @PutMapping(ApiRoutes.SUPER_ADMIN_LOCK_SCORE)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> superLock(HttpServletRequest request) {
        return ApiEnvelope.ok(locks.lockAgeGroup(
                meet(request), BodyParserFilter.bodyOf(request).get("ageGroup"), actor(request)));
    }
}
