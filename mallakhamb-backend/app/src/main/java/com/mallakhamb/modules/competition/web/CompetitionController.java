package com.mallakhamb.modules.competition.web;

import com.mallakhamb.kernel.number.JsNumber;
import com.mallakhamb.modules.competition.application.CompetitionService;
import com.mallakhamb.platform.access.Capability;
import com.mallakhamb.platform.access.Requires;
import com.mallakhamb.platform.json.JsStrings;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.web.ApiController;
import com.mallakhamb.platform.web.ApiEnvelope;
import com.mallakhamb.platform.web.ApiRoutes;
import com.mallakhamb.platform.web.query.NodeQuery;
import com.mallakhamb.platform.web.validation.BodyChain;
import com.mallakhamb.platform.web.validation.CommonRules;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.bson.Document;
import org.jspecify.annotations.Nullable;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;

/** competition.routes.js with competition.controller.js: the reads. */
@ApiController
class CompetitionController {

    private final CompetitionService competitions;

    CompetitionController(CompetitionService competitions) {
        this.competitions = competitions;
    }

    /** {@code parseInt(value)}: JS's, on the value's string form (NaN for an absent one). */
    private static double parseInt(@Nullable Object value) {
        return value == null ? Double.NaN : JsNumber.parseInt(JsValues.string(value));
    }

    /** {@code parseInt(value) || fallback}. */
    private static double parseIntOr(@Nullable Object value, double fallback) {
        double n = parseInt(value);
        return Double.isNaN(n) || n == 0 ? fallback : n;
    }

    /** getAllCompetitions: page 1, limit 10, newest {@code createdAt} first unless the query says otherwise. */
    @GetMapping(ApiRoutes.LIST_COMPETITIONS)
    @Requires(Capability.AUTHENTICATED)
    ApiEnvelope<?> list(HttpServletRequest request) {
        Map<String, Object> q = NodeQuery.of(request);
        Object year = q.get("year");
        Object sortBy = q.containsKey("sortBy") ? q.get("sortBy") : "createdAt";
        Object sortOrder = q.containsKey("sortOrder") ? q.get("sortOrder") : "desc";
        return ApiEnvelope.ok(competitions.list(
                q.get("status"),
                q.get("level"),
                JsValues.truthy(year) ? parseInt(year) : Double.NaN,
                q.get("search"),
                q.containsKey("page") ? parseInt(q.get("page")) : 1,
                q.containsKey("limit") ? parseInt(q.get("limit")) : 10,
                new Document(JsValues.string(sortBy), "desc".equals(sortOrder) ? -1 : 1)));
    }

    /** getUpcomingCompetitions: no sign-in. */
    @GetMapping(ApiRoutes.UPCOMING_COMPETITIONS)
    @Requires(Capability.PUBLIC)
    ApiEnvelope<?> upcoming(HttpServletRequest request) {
        List<Document> found =
                competitions.upcoming(parseIntOr(NodeQuery.of(request).get("limit"), 10));
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("competitions", found);
        data.put("count", found.size());
        return ApiEnvelope.ok(data);
    }

    /** getCompetitionsByStatus. */
    @GetMapping(ApiRoutes.COMPETITIONS_BY_STATUS)
    @Requires(Capability.AUTHENTICATED)
    ApiEnvelope<?> byStatus(HttpServletRequest request, @PathVariable String status) {
        return ApiEnvelope.ok(
                competitions.byStatus(status, parseIntOr(NodeQuery.of(request).get("limit"), 10)));
    }

    /** getCompetitionById: {@code ?include=registeredTeams} adds the entries. */
    @GetMapping(ApiRoutes.GET_COMPETITION)
    @Requires(Capability.AUTHENTICATED)
    ApiEnvelope<?> get(HttpServletRequest request, @PathVariable String id) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("id", id);
        BodyChain.validate(params, CommonRules.objectId("id"));
        Object include = NodeQuery.of(request).get("include");
        boolean full = Arrays.stream(
                        JsValues.string(JsValues.truthy(include) ? include : "").split(",", -1))
                .anyMatch(s -> JsStrings.trim(s).equals("registeredTeams"));
        return ApiEnvelope.ok(competitions.get(JsValues.string(params.get("id")), full));
    }
}
