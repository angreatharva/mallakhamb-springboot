package com.mallakhamb.modules.qualification.web;

import com.mallakhamb.modules.identity.api.TeamCoach;
import com.mallakhamb.modules.qualification.application.QualificationFinalize;
import com.mallakhamb.modules.qualification.application.QualificationReads;
import com.mallakhamb.modules.qualification.application.QualificationRecompute;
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
import jakarta.servlet.http.HttpServletRequest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;

/** qualification.controller.js: {@code list}, {@code recompute}, {@code finalize}, {@code finalizeAll}, {@code withdraw}, {@code reinstate}, {@code draw} (admin and Super Admin), {@code reopen}, {@code forCoach}, {@code forPlayer}, {@code forPublic}. */
@ApiController
class QualificationReadsController {

    private final QualificationReads reads;
    private final QualificationRecompute recompute;
    private final QualificationFinalize finalize;

    QualificationReadsController(
            QualificationReads reads, QualificationRecompute recompute, QualificationFinalize finalize) {
        this.reads = reads;
        this.recompute = recompute;
        this.finalize = finalize;
    }

    private static Principal principal(HttpServletRequest request) {
        return Objects.requireNonNull(Principal.of(request), "authenticate runs first");
    }

    private static Map<String, Object> finals(Object finals) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("finals", finals);
        return data;
    }

    /** {@code isMongoId} on a query value. shortcut: an array value is refused (Node checks each element), upgrade if a client ever sends one. */
    private static boolean mongoId(@Nullable Object value) {
        return value instanceof String s && CommonRules.isMongoId(s);
    }

    /**
     * super-admin.routes.js {@code meetRule} ({@code oneOf} query or body {@code competitionId}, "competitionId is
     * required") then {@code meetOf}: {@code req.query.competitionId || req.body?.competitionId} (a bad query value
     * still wins over a good body one).
     */
    static Object superAdminMeet(HttpServletRequest request) {
        return superAdminMeet(request, null);
    }

    /** {@code meetRule, param('finalId').isMongoId(), handleValidationErrors, meetOf}: one error list for both. */
    static Object superAdminMeet(HttpServletRequest request, @Nullable String finalId, BodyChain... bodyRules) {
        Object query = NodeQuery.of(request).get("competitionId");
        Map<String, Object> fields = BodyParserFilter.bodyOf(request);
        Object body = fields.get("competitionId");
        List<BodyChain.FieldError> errors = new ArrayList<>();
        if (!mongoId(query) && !mongoId(body)) {
            errors.add(new BodyChain.FieldError("_error", "competitionId is required"));
        }
        if (finalId != null && !CommonRules.isMongoId(finalId)) {
            errors.add(new BodyChain.FieldError("finalId", "Invalid value"));
        }
        for (BodyChain rule : bodyRules) {
            rule.run(fields, errors);
        }
        BodyChain.handleValidationErrors(errors);
        return Objects.requireNonNull(JsValues.truthy(query) ? query : body);
    }

    @GetMapping(ApiRoutes.APIADMIN_LIST_FINALS)
    @Requires(Capability.ADMIN)
    ApiEnvelope<?> adminList(HttpServletRequest request) {
        return ApiEnvelope.ok(finals(reads.list(Objects.requireNonNull(CompetitionScope.fromRequest(request)))));
    }

    @GetMapping(ApiRoutes.APISUPERADMIN_LIST_FINALS)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> superAdminList(HttpServletRequest request) {
        return ApiEnvelope.ok(finals(reads.list(superAdminMeet(request))));
    }

    @PostMapping(ApiRoutes.APIADMIN_RECOMPUTE_FINALS)
    @Requires(Capability.ADMIN)
    ApiEnvelope<?> adminRecompute(HttpServletRequest request) {
        return recomputed(Objects.requireNonNull(CompetitionScope.fromRequest(request)));
    }

    @PostMapping(ApiRoutes.APISUPERADMIN_RECOMPUTE_FINALS)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> superAdminRecompute(HttpServletRequest request) {
        return recomputed(superAdminMeet(request));
    }

    /** qualification.controller.js {@code recompute}. */
    private ApiEnvelope<?> recomputed(Object competitionId) {
        return ApiEnvelope.ok(finals(recompute.recomputeAll(competitionId)), "Finals recomputed");
    }

    @PostMapping(ApiRoutes.APIADMIN_FINALIZE_FINAL)
    @Requires(Capability.ADMIN)
    ApiEnvelope<?> adminFinalize(HttpServletRequest request, @PathVariable String finalId) {
        if (!CommonRules.isMongoId(finalId)) {
            BodyChain.handleValidationErrors(List.of(new BodyChain.FieldError("finalId", "Invalid final")));
        }
        return finalized(request, finalId, Objects.requireNonNull(CompetitionScope.fromRequest(request)));
    }

    @PostMapping(ApiRoutes.APISUPERADMIN_FINALIZE_FINAL)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> superAdminFinalize(HttpServletRequest request, @PathVariable String finalId) {
        return finalized(request, finalId, superAdminMeet(request, finalId));
    }

    /** qualification.controller.js {@code finalize}. */
    private ApiEnvelope<?> finalized(HttpServletRequest request, String finalId, Object competitionId) {
        return ApiEnvelope.ok(
                finalize.finalize(principal(request).id(), finalId, competitionId),
                "Final finalized: finalists entered");
    }

    @PostMapping(ApiRoutes.APIADMIN_FINALIZE_ALL_FINALS)
    @Requires(Capability.ADMIN)
    ApiEnvelope<?> adminFinalizeAll(HttpServletRequest request) {
        return finalizedAll(request, Objects.requireNonNull(CompetitionScope.fromRequest(request)));
    }

    @PostMapping(ApiRoutes.APISUPERADMIN_FINALIZE_ALL_FINALS)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> superAdminFinalizeAll(HttpServletRequest request) {
        return finalizedAll(request, superAdminMeet(request));
    }

    /** qualification.controller.js {@code finalizeAll}: "2 final(s) finalized, 1 not ready". */
    private ApiEnvelope<?> finalizedAll(HttpServletRequest request, Object competitionId) {
        Map<String, Object> result = finalize.finalizeAll(principal(request).id(), competitionId);
        int done = ((List<?>) Objects.requireNonNull(result.get("finalized"))).size();
        int waiting = ((List<?>) Objects.requireNonNull(result.get("notReady"))).size();
        return ApiEnvelope.ok(
                result, done + " final(s) finalized" + (waiting > 0 ? ", " + waiting + " not ready" : ""));
    }

    /** admin.routes.js {@code finalIdRule} ("Invalid final") then the route's body rules, one error list. */
    private static Object adminMeet(HttpServletRequest request, String finalId, BodyChain... bodyRules) {
        List<BodyChain.FieldError> errors = new ArrayList<>();
        if (!CommonRules.isMongoId(finalId)) {
            errors.add(new BodyChain.FieldError("finalId", "Invalid final"));
        }
        Map<String, Object> fields = BodyParserFilter.bodyOf(request);
        for (BodyChain rule : bodyRules) {
            rule.run(fields, errors);
        }
        BodyChain.handleValidationErrors(errors);
        return Objects.requireNonNull(CompetitionScope.fromRequest(request));
    }

    private static BodyChain playerIdRule() {
        return BodyChain.body("playerId").matches(CommonRules::isMongoId);
    }

    @PostMapping(ApiRoutes.APIADMIN_WITHDRAW_FINALIST)
    @Requires(Capability.ADMIN)
    ApiEnvelope<?> adminWithdraw(HttpServletRequest request, @PathVariable String finalId) {
        Object meet = adminMeet(
                request,
                finalId,
                playerIdRule(),
                BodyChain.body("reason").optional().isString().isLength(0, 300));
        return withdrawn(request, finalId, meet);
    }

    @PostMapping(ApiRoutes.APISUPERADMIN_WITHDRAW_FINALIST)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> superAdminWithdraw(HttpServletRequest request, @PathVariable String finalId) {
        return withdrawn(request, finalId, superAdminMeet(request, finalId, playerIdRule()));
    }

    /** qualification.controller.js {@code withdraw}: {@code { ...req.body, competitionId }}, reason defaulting to ''. */
    private ApiEnvelope<?> withdrawn(HttpServletRequest request, String finalId, Object competitionId) {
        Map<String, Object> body = BodyParserFilter.bodyOf(request);
        Object reason = body.containsKey("reason") ? body.get("reason") : "";
        return ApiEnvelope.ok(
                finalize.withdraw(
                        principal(request).id(),
                        finalId,
                        Objects.requireNonNull(body.get("playerId")),
                        reason,
                        competitionId),
                "Withdrawn: the next in rank fills the place");
    }

    @PostMapping(ApiRoutes.APIADMIN_REINSTATE_FINALIST)
    @Requires(Capability.ADMIN)
    ApiEnvelope<?> adminReinstate(HttpServletRequest request, @PathVariable String finalId) {
        return reinstated(request, finalId, adminMeet(request, finalId, playerIdRule()));
    }

    @PostMapping(ApiRoutes.APISUPERADMIN_REINSTATE_FINALIST)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> superAdminReinstate(HttpServletRequest request, @PathVariable String finalId) {
        return reinstated(request, finalId, superAdminMeet(request, finalId, playerIdRule()));
    }

    /** qualification.controller.js {@code reinstate}. */
    private ApiEnvelope<?> reinstated(HttpServletRequest request, String finalId, Object competitionId) {
        Object playerId =
                Objects.requireNonNull(BodyParserFilter.bodyOf(request).get("playerId"));
        return ApiEnvelope.ok(finalize.reinstate(finalId, playerId, competitionId), "Reinstated");
    }

    @PostMapping(ApiRoutes.APIADMIN_DRAW_FINAL)
    @Requires(Capability.ADMIN)
    ApiEnvelope<?> adminDraw(HttpServletRequest request, @PathVariable String finalId) {
        Object meet = adminMeet(
                request,
                finalId,
                BodyChain.body("ageGroup").isString(),
                BodyChain.body("order").isArray(2, 20),
                BodyChain.body("order.*").matches(CommonRules::isMongoId));
        return drawn(request, finalId, meet);
    }

    @PostMapping(ApiRoutes.APISUPERADMIN_DRAW_FINAL)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> superAdminDraw(HttpServletRequest request, @PathVariable String finalId) {
        return drawn(
                request,
                finalId,
                superAdminMeet(request, finalId, BodyChain.body("order").isArray(2, 20)));
    }

    /** qualification.controller.js {@code draw}. */
    private ApiEnvelope<?> drawn(HttpServletRequest request, String finalId, Object competitionId) {
        Map<String, Object> body = BodyParserFilter.bodyOf(request);
        return ApiEnvelope.ok(
                finalize.recordAllRoundDraw(
                        principal(request).id(), finalId, body.get("ageGroup"), body.get("order"), competitionId),
                "Draw recorded");
    }

    @PostMapping(ApiRoutes.SUPERADMIN_REOPEN_FINAL)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> superAdminReopen(HttpServletRequest request, @PathVariable String finalId) {
        return ApiEnvelope.ok(finalize.reopen(finalId, superAdminMeet(request, finalId)), "Final reopened");
    }

    @GetMapping(ApiRoutes.COACH_FINALS)
    @Requires(Capability.COACH)
    ApiEnvelope<?> coach(HttpServletRequest request) {
        return ApiEnvelope.ok(finals(reads.forCoach(
                TeamCoach.of(request, principal(request)),
                Objects.requireNonNull(CompetitionScope.fromRequest(request)))));
    }

    @GetMapping(ApiRoutes.PLAYER_FINALS)
    @Requires(Capability.PLAYER)
    ApiEnvelope<?> player(HttpServletRequest request) {
        return ApiEnvelope.ok(
                finals(reads.forPlayer(Objects.requireNonNull(principal(request).id()))));
    }

    /** public.routes.js: {@code query('competitionId').isMongoId()}; only finalized finals with qualifiers, a short shape. */
    @GetMapping(ApiRoutes.PUBLIC_FINALS)
    @Requires(Capability.PUBLIC)
    ApiEnvelope<?> publicFinals(HttpServletRequest request) {
        Object id = NodeQuery.of(request).get("competitionId");
        if (!mongoId(id)) {
            BodyChain.handleValidationErrors(
                    List.of(new BodyChain.FieldError("competitionId", "A valid competitionId is required")));
        }
        List<Object> out = new java.util.ArrayList<>();
        for (Map<String, Object> f : reads.list(Objects.requireNonNull(id))) {
            List<?> qualifiers = (List<?>) Objects.requireNonNull(f.get("qualifiers"));
            if (f.get("finalizedAt") == null || qualifiers.isEmpty()) {
                continue;
            }
            Map<String, Object> p = new LinkedHashMap<>();
            for (String key : List.of("_id", "label", "competitionType", "gender", "ageGroup", "apparatus", "status")) {
                if (f.containsKey(key)) {
                    p.put(key, f.get(key));
                }
            }
            List<Object> people = new java.util.ArrayList<>();
            for (Object o : qualifiers) {
                Map<?, ?> q = (Map<?, ?>) o;
                Map<String, Object> row = new LinkedHashMap<>();
                putIfPresent(row, "playerName", q);
                Object team = q.get("team");
                Object name = team instanceof Map<?, ?> t ? t.get("name") : null;
                row.put("team", name instanceof String s && !s.isEmpty() ? s : null);
                putIfPresent(row, "rank", q);
                putIfPresent(row, "score", q);
                putIfPresent(row, "ageGroup", q);
                people.add(row);
            }
            p.put("qualifiers", people);
            out.add(p);
        }
        return ApiEnvelope.ok(finals(out));
    }

    private static void putIfPresent(Map<String, Object> row, String key, Map<?, ?> from) {
        if (from.containsKey(key)) {
            row.put(key, from.get(key));
        }
    }
}
