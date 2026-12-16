package com.mallakhamb.modules.walkin.web;

import com.mallakhamb.modules.identity.api.TeamCoach;
import com.mallakhamb.modules.walkin.application.FormPdf;
import com.mallakhamb.modules.walkin.application.OcrClient;
import com.mallakhamb.modules.walkin.application.WalkInForms;
import com.mallakhamb.modules.walkin.application.WalkInScans;
import com.mallakhamb.modules.walkin.application.WalkInView;
import com.mallakhamb.platform.access.Capability;
import com.mallakhamb.platform.access.CompetitionScope;
import com.mallakhamb.platform.access.Requires;
import com.mallakhamb.platform.security.auth.Principal;
import com.mallakhamb.platform.web.ApiController;
import com.mallakhamb.platform.web.ApiEnvelope;
import com.mallakhamb.platform.web.ApiRoutes;
import com.mallakhamb.platform.web.validation.BodyChain;
import com.mallakhamb.platform.web.validation.CommonRules;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;

/**
 * coach.routes.js {@code /paper-form}: the coach fills in their own walk-in form, through the desk's service with the
 * team's coach as the actor (walk-in.controller.js {@code actorOf}). Off unless {@code COACH_PAPER_FORM_ENABLED}; the
 * feature gate, the competition context and the lock come from route-security.json.
 */
@ApiController
class PaperFormController {

    private final WalkInForms forms;
    private final WalkInView view;
    private final OcrClient ocr;
    private final FormPdf pdf;
    private final WalkInScans scans;

    PaperFormController(WalkInForms forms, WalkInView view, OcrClient ocr, FormPdf pdf, WalkInScans scans) {
        this.forms = forms;
        this.view = view;
        this.ocr = ocr;
        this.pdf = pdf;
        this.scans = scans;
    }

    @GetMapping(ApiRoutes.PAPER_FORM_PDF)
    @Requires(Capability.COACH)
    ResponseEntity<byte[]> formPdf() {
        return WalkInFormsController.pdf(pdf);
    }

    /** {@code actorOf(req)} for a coach: {@code id} is {@code teamCoachOf(req)}, so a co-coach acts as the team's coach. */
    private static Principal coach(HttpServletRequest request) {
        Principal p = Objects.requireNonNull(Principal.of(request), "authenticate runs first");
        Map<String, Object> user = new LinkedHashMap<>(p.user());
        user.put("_id", TeamCoach.of(request, p));
        return new Principal(user, p.userType(), p.authTime(), p.judgeAssignments(), p.claims());
    }

    private static Object competitionId(HttpServletRequest request) {
        return Objects.requireNonNull(CompetitionScope.competitionId(request), "validateCompetitionContext runs first");
    }

    private static void draftId(String draftId) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("draftId", draftId);
        BodyChain.validate(params, CommonRules.objectId("draftId"));
    }

    @GetMapping(ApiRoutes.PAPER_FORM_OCR_STATUS)
    @Requires(Capability.COACH)
    ApiEnvelope<?> ocrStatus() {
        return ApiEnvelope.ok(ocr.health(), null);
    }

    @GetMapping(ApiRoutes.PAPER_FORM_CURRENT)
    @Requires(Capability.COACH)
    ApiEnvelope<?> current(HttpServletRequest request) {
        return ApiEnvelope.ok(view.coachPaperForm(coach(request), competitionId(request)), null);
    }

    @PostMapping(ApiRoutes.PAPER_FORM_OPEN)
    @Requires(Capability.COACH)
    ResponseEntity<?> open(HttpServletRequest request) {
        Principal actor = coach(request);
        return ResponseEntity.status(201)
                .body(ApiEnvelope.ok(
                        view.openDraft(actor, competitionId(request), Objects.requireNonNull(actor.id())), null));
    }

    @GetMapping(ApiRoutes.PAPER_FORM_GET)
    @Requires(Capability.COACH)
    ApiEnvelope<?> get(HttpServletRequest request, @PathVariable String draftId) {
        draftId(draftId);
        return ApiEnvelope.ok(view.view(coach(request), draftId), null);
    }

    @DeleteMapping(ApiRoutes.PAPER_FORM_CANCEL)
    @Requires(Capability.COACH)
    ApiEnvelope<?> cancel(HttpServletRequest request, @PathVariable String draftId) {
        draftId(draftId);
        return ApiEnvelope.ok(forms.cancelDraft(coach(request), draftId), "Form discarded");
    }

    @PostMapping(ApiRoutes.PAPER_FORM_SCAN)
    @Requires(Capability.COACH)
    ApiEnvelope<?> scan(HttpServletRequest request, HttpServletResponse response, @PathVariable String draftId)
            throws IOException {
        return WalkInFormsController.scan(scans, coach(request), request, response, draftId);
    }

    @PutMapping(ApiRoutes.PAPER_FORM_SAVE_ROWS)
    @Requires(Capability.COACH)
    ApiEnvelope<?> saveRows(HttpServletRequest request, @PathVariable String draftId) {
        return WalkInFormsController.saveRows(view, coach(request), request, draftId);
    }

    @PostMapping(ApiRoutes.PAPER_FORM_SUBMIT)
    @Requires(Capability.COACH)
    ApiEnvelope<?> submit(HttpServletRequest request, @PathVariable String draftId) {
        draftId(draftId);
        return ApiEnvelope.ok(view.submit(coach(request), draftId), "Players registered and entered");
    }

    @GetMapping(ApiRoutes.PAPER_FORM_SLIP)
    @Requires(Capability.COACH)
    ApiEnvelope<?> slip(HttpServletRequest request, HttpServletResponse response, @PathVariable String draftId) {
        draftId(draftId);
        response.setHeader("Cache-Control", "no-store");
        return ApiEnvelope.ok(view.slip(coach(request), draftId), null);
    }
}
