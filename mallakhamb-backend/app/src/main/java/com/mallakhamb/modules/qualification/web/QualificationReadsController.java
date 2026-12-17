package com.mallakhamb.modules.qualification.web;

import com.mallakhamb.modules.identity.api.TeamCoach;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;

/** qualification.controller.js: {@code list} and {@code recompute} (admin and Super Admin), {@code forCoach}, {@code forPlayer}, {@code forPublic}. */
@ApiController
class QualificationReadsController {

    private final QualificationReads reads;
    private final QualificationRecompute recompute;

    QualificationReadsController(QualificationReads reads, QualificationRecompute recompute) {
        this.reads = reads;
        this.recompute = recompute;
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
        Object query = NodeQuery.of(request).get("competitionId");
        Object body = BodyParserFilter.bodyOf(request).get("competitionId");
        if (!mongoId(query) && !mongoId(body)) {
            BodyChain.handleValidationErrors(List.of(new BodyChain.FieldError("_error", "competitionId is required")));
        }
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
