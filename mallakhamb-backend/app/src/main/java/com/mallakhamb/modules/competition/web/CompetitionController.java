package com.mallakhamb.modules.competition.web;

import com.mallakhamb.kernel.number.JsNumber;
import com.mallakhamb.modules.competition.application.CompetitionService;
import com.mallakhamb.platform.access.Capability;
import com.mallakhamb.platform.access.Requires;
import com.mallakhamb.platform.json.JsStrings;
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
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.bson.Document;
import org.jspecify.annotations.Nullable;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;

/** competition.routes.js with competition.controller.js: the competition itself (reads, create, update, status, delete). */
@ApiController
class CompetitionController {

    private final CompetitionService competitions;

    CompetitionController(CompetitionService competitions) {
        this.competitions = competitions;
    }

    private static Object userId(HttpServletRequest request) {
        return java.util.Objects.requireNonNull(
                java.util.Objects.requireNonNull(Principal.of(request), "authenticate runs first")
                        .id());
    }

    /** createCompetition: 201 with the new meet. */
    @PostMapping(ApiRoutes.CREATE_COMPETITION)
    @Requires(Capability.SUPERADMIN)
    ResponseEntity<?> create(HttpServletRequest request) {
        Map<String, Object> body = BodyParserFilter.bodyOf(request);
        BodyChain.validate(body, CompetitionValidators.create());
        return ResponseEntity.status(201)
                .body(ApiEnvelope.ok(competitions.create(body, userId(request)), "Competition created successfully"));
    }

    /** updateCompetition: the id is not validated (a bad one answers Mongoose's cast error). */
    @PutMapping(ApiRoutes.UPDATE_COMPETITION)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> update(HttpServletRequest request, @PathVariable String id) {
        Map<String, Object> body = BodyParserFilter.bodyOf(request);
        BodyChain.validate(body, CompetitionValidators.update());
        return ApiEnvelope.ok(competitions.update(id, body), "Competition updated successfully");
    }

    /** updateCompetitionStatus. */
    @PatchMapping(ApiRoutes.UPDATE_COMPETITION_STATUS)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> setStatus(HttpServletRequest request, @PathVariable String id) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("id", id);
        Map<String, Object> body = BodyParserFilter.bodyOf(request);
        List<BodyChain.FieldError> errors = new java.util.ArrayList<>();
        CommonRules.objectId("id").run(params, errors);
        CompetitionValidators.status().run(body, errors);
        BodyChain.handleValidationErrors(errors);
        return ApiEnvelope.ok(
                competitions.setStatus(JsValues.string(params.get("id")), String.valueOf(body.get("status"))),
                "Competition status updated successfully");
    }

    /** assignAdmin: both sides of the link; the meet with its admins' cards. */
    @PostMapping(ApiRoutes.COMPETITION_ASSIGN_ADMIN)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> assignAdmin(HttpServletRequest request, @PathVariable String id) {
        return ApiEnvelope.ok(
                competitions.linkAdmin(id, BodyParserFilter.bodyOf(request).get("adminId"), true, true),
                "Admin assigned successfully");
    }

    /** removeAdmin. */
    @DeleteMapping(ApiRoutes.COMPETITION_REMOVE_ADMIN)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> removeAdmin(@PathVariable String id, @PathVariable String adminId) {
        return ApiEnvelope.ok(competitions.linkAdmin(id, adminId, false, true), "Admin removed successfully");
    }

    /** deleteCompetition. */
    @DeleteMapping(ApiRoutes.DELETE_COMPETITION)
    @Requires(Capability.SUPERADMIN)
    Map<String, Object> delete(@PathVariable String id) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("id", id);
        BodyChain.validate(params, CommonRules.objectId("id"));
        competitions.delete(JsValues.string(params.get("id")));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("success", true);
        out.put("message", "Competition deleted successfully");
        return out;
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
