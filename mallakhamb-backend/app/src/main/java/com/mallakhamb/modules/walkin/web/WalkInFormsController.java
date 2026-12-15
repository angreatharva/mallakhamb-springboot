package com.mallakhamb.modules.walkin.web;

import static com.mallakhamb.platform.web.validation.BodyChain.body;

import com.mallakhamb.modules.walkin.application.WalkInForms;
import com.mallakhamb.modules.walkin.application.WalkInView;
import com.mallakhamb.platform.access.Capability;
import com.mallakhamb.platform.access.Requires;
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
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;

/**
 * walk-in.routes.js / walk-in.controller.js at /api/desk: a coach's team status and unlocking it, the forms at a meet
 * and discarding one, with walk-in.validator.js's checks.
 */
@ApiController
class WalkInFormsController {

    private final WalkInForms forms;
    private final WalkInView view;

    WalkInFormsController(WalkInForms forms, WalkInView view) {
        this.forms = forms;
        this.view = view;
    }

    private static Principal actor(HttpServletRequest request) {
        return Objects.requireNonNull(Principal.of(request), "authenticate runs first");
    }

    @GetMapping(ApiRoutes.DESK_TEAM_STATUS)
    @Requires(Capability.ADMIN)
    ApiEnvelope<?> teamStatus(HttpServletRequest request) {
        Map<String, Object> q = new LinkedHashMap<>(NodeQuery.of(request));
        BodyChain.validate(q, CommonRules.objectId("competitionId"), CommonRules.objectId("coachId"));
        return ApiEnvelope.ok(
                forms.teamStatus(
                        actor(request),
                        Objects.requireNonNull(q.get("competitionId")),
                        Objects.requireNonNull(q.get("coachId"))),
                null);
    }

    @PostMapping(ApiRoutes.DESK_UNLOCK_TEAM)
    @Requires(Capability.ADMIN)
    ApiEnvelope<?> unlockTeam(HttpServletRequest request) {
        Map<String, Object> b = BodyParserFilter.bodyOf(request);
        BodyChain.validate(
                b,
                CommonRules.objectId("competitionId"),
                CommonRules.objectId("coachId"),
                body("reason").trim().isLength(5, 300).withMessage("Give a reason (5 to 300 characters)"));
        return ApiEnvelope.ok(
                forms.unlockTeam(
                        actor(request),
                        Objects.requireNonNull(b.get("competitionId")),
                        Objects.requireNonNull(b.get("coachId")),
                        b.get("reason")),
                "Team unlocked");
    }

    @GetMapping(ApiRoutes.DESK_LIST_DRAFTS)
    @Requires(Capability.ADMIN)
    ApiEnvelope<?> listDrafts(HttpServletRequest request) {
        Map<String, Object> q = new LinkedHashMap<>(NodeQuery.of(request));
        BodyChain.validate(q, CommonRules.objectId("competitionId"));
        return ApiEnvelope.ok(forms.listDrafts(actor(request), Objects.requireNonNull(q.get("competitionId"))), null);
    }

    @DeleteMapping(ApiRoutes.DESK_CANCEL_DRAFT)
    @Requires(Capability.ADMIN)
    ApiEnvelope<?> cancelDraft(HttpServletRequest request, @PathVariable String draftId) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("draftId", draftId);
        BodyChain.validate(params, CommonRules.objectId("draftId"));
        return ApiEnvelope.ok(forms.cancelDraft(actor(request), draftId), "Form discarded");
    }

    @PostMapping(ApiRoutes.DESK_OPEN_DRAFT)
    @Requires(Capability.ADMIN)
    ResponseEntity<?> openDraft(HttpServletRequest request) {
        Map<String, Object> b = BodyParserFilter.bodyOf(request);
        BodyChain.validate(b, CommonRules.objectId("competitionId"), CommonRules.objectId("coachId"));
        return ResponseEntity.status(201)
                .body(ApiEnvelope.ok(
                        view.openDraft(
                                actor(request),
                                Objects.requireNonNull(b.get("competitionId")),
                                Objects.requireNonNull(b.get("coachId"))),
                        null));
    }

    @GetMapping(ApiRoutes.DESK_GET_DRAFT)
    @Requires(Capability.ADMIN)
    ApiEnvelope<?> getDraft(HttpServletRequest request, @PathVariable String draftId) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("draftId", draftId);
        BodyChain.validate(params, CommonRules.objectId("draftId"));
        return ApiEnvelope.ok(view.view(actor(request), draftId), null);
    }
}
