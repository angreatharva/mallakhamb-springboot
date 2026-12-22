package com.mallakhamb.modules.competition.web;

import static com.mallakhamb.platform.web.validation.BodyChain.body;

import com.mallakhamb.modules.competition.application.InvitedCoachService;
import com.mallakhamb.platform.access.Capability;
import com.mallakhamb.platform.access.CompetitionScope;
import com.mallakhamb.platform.access.Requires;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.web.ApiController;
import com.mallakhamb.platform.web.ApiEnvelope;
import com.mallakhamb.platform.web.ApiRoutes;
import com.mallakhamb.platform.web.body.BodyParserFilter;
import com.mallakhamb.platform.web.query.NodeQuery;
import com.mallakhamb.platform.web.validation.BodyChain;
import com.mallakhamb.platform.web.validation.CommonRules;
import jakarta.servlet.http.HttpServletRequest;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;

/** admin.routes.js and super-admin.routes.js, the invited coaches of an invite-only meet. */
@ApiController
class InvitedCoachController {

    private final InvitedCoachService service;

    InvitedCoachController(InvitedCoachService service) {
        this.service = service;
    }

    private static BodyChain competitionIdRule() {
        return body("competitionId").matches(CommonRules::isMongoId);
    }

    private static List<BodyChain> coachIds() {
        return List.of(
                body("coachIds").isArray(0, 5000).withMessage("coachIds must be a list"),
                body("coachIds.*").matches(CommonRules::isMongoId).withMessage("Each coach id must be valid"));
    }

    @GetMapping(ApiRoutes.ADMIN_GET_INVITED_COACHES)
    @Requires(Capability.ADMIN)
    ApiEnvelope<?> adminGet(HttpServletRequest request) {
        return ApiEnvelope.ok(service.get(meet(request, NodeQuery.of(request))));
    }

    @GetMapping(ApiRoutes.SUPER_ADMIN_GET_INVITED_COACHES)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> superGet(HttpServletRequest request) {
        Map<String, Object> query = NodeQuery.of(request);
        BodyChain.validate(query, competitionIdRule());
        return ApiEnvelope.ok(service.get(meet(request, query)));
    }

    @PutMapping(ApiRoutes.ADMIN_SET_INVITED_COACHES)
    @Requires(Capability.ADMIN)
    ApiEnvelope<?> adminSet(HttpServletRequest request) {
        Map<String, Object> b = BodyParserFilter.bodyOf(request);
        BodyChain.validate(b, coachIds().toArray(BodyChain[]::new));
        return save(request, b);
    }

    @PutMapping(ApiRoutes.SUPER_ADMIN_SET_INVITED_COACHES)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> superSet(HttpServletRequest request) {
        Map<String, Object> b = BodyParserFilter.bodyOf(request);
        List<BodyChain> chains = new ArrayList<>();
        chains.add(competitionIdRule());
        chains.addAll(coachIds());
        BodyChain.validate(b, chains.toArray(BodyChain[]::new));
        return save(request, b);
    }

    private ApiEnvelope<?> save(HttpServletRequest request, Map<String, Object> b) {
        return ApiEnvelope.ok(service.set(meet(request, b), b.get("coachIds")), "Invited coaches saved");
    }

    /** {@code req.competitionId || req.query.competitionId} (or the body's). */
    private static @Nullable Object meet(HttpServletRequest request, Map<String, Object> source) {
        Object scoped = CompetitionScope.competitionId(request);
        return JsValues.truthy(scoped) ? scoped : source.get("competitionId");
    }
}
