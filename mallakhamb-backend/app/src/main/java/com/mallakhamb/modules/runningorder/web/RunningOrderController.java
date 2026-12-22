package com.mallakhamb.modules.runningorder.web;

import static com.mallakhamb.platform.web.validation.BodyChain.body;

import com.mallakhamb.kernel.vocabulary.AgeGroup;
import com.mallakhamb.kernel.vocabulary.Gender;
import com.mallakhamb.kernel.wire.UnknownWireValueException;
import com.mallakhamb.modules.runningorder.application.EntriesLotsExport;
import com.mallakhamb.modules.runningorder.application.RunningOrders;
import com.mallakhamb.platform.access.Capability;
import com.mallakhamb.platform.access.CompetitionScope;
import com.mallakhamb.platform.access.Requires;
import com.mallakhamb.platform.error.ApiException;
import com.mallakhamb.platform.error.ErrorCode;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.security.auth.Principal;
import com.mallakhamb.platform.web.ApiController;
import com.mallakhamb.platform.web.ApiEnvelope;
import com.mallakhamb.platform.web.ApiRoutes;
import com.mallakhamb.platform.web.body.BodyParserFilter;
import com.mallakhamb.platform.web.query.NodeQuery;
import com.mallakhamb.platform.web.validation.BodyChain;
import com.mallakhamb.platform.web.validation.CommonRules;
import com.mallakhamb.platform.web.validation.QueryRules;
import jakarta.servlet.http.HttpServletRequest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;

/**
 * performance-order.controller.js and performance-order.validator.js: one set of handlers on the admin, Super Admin
 * and judge routes. The guards, the meet context and the lock run before these, from the route manifest.
 */
@ApiController
class RunningOrderController {

    private static final List<String> GENDERS =
            Arrays.stream(Gender.values()).map(Gender::wire).toList();
    /** Both encodings are accepted; the service stores the slug. */
    private static final List<String> COMPETITION_TYPES = List.of(
            "competition_1", "competition_2", "competition_3", "Competition I", "Competition II", "Competition III");
    /** validator.js {@code isBoolean} (strict). */
    private static final Set<String> BOOLEANS = Set.of("true", "false", "1", "0");

    private final RunningOrders orders;
    private final EntriesLotsExport exports;

    RunningOrderController(RunningOrders orders, EntriesLotsExport exports) {
        this.orders = orders;
        this.exports = exports;
    }

    /** performance-order.controller.js {@code exportMeet}: the admin's meet, or the Super Admin's {@code ?competitionId}. */
    private static Object exportMeet(HttpServletRequest request) {
        Object id = CompetitionScope.fromRequest(request);
        if (!JsValues.truthy(id) || !CommonRules.isMongoId(JsValues.string(id))) {
            throw ApiException.of(ErrorCode.VALIDATION_ERROR, "competitionId is required", Map.of());
        }
        return JsValues.string(id);
    }

    private static ResponseEntity<byte[]> file(EntriesLotsExport.Download d) {
        return ResponseEntity.ok()
                .header("Content-Type", d.contentType())
                .header("Content-Disposition", EntriesLotsExport.disposition(d.fileName()))
                .header("Cache-Control", "private, no-store")
                .body(d.bytes());
    }

    @GetMapping(ApiRoutes.ADMIN_EXPORT_LOTS)
    @Requires(Capability.ADMIN)
    ResponseEntity<byte[]> adminExportLots(HttpServletRequest request) {
        return file(exports.lots(exportMeet(request)));
    }

    @GetMapping(ApiRoutes.SUPER_ADMIN_EXPORT_LOTS)
    @Requires(Capability.SUPERADMIN)
    ResponseEntity<byte[]> superAdminExportLots(HttpServletRequest request) {
        return file(exports.lots(exportMeet(request)));
    }

    @GetMapping(ApiRoutes.SUPER_ADMIN_EXPORT_ENTRIES)
    @Requires(Capability.SUPERADMIN)
    ResponseEntity<byte[]> superAdminExportEntries(HttpServletRequest request) {
        return file(exports.entries(exportMeet(request)));
    }

    // ---- the validator

    private static boolean categoryAgeGroup(String s) {
        try {
            AgeGroup.category(s);
            return true;
        } catch (UnknownWireValueException e) {
            return false;
        }
    }

    private static List<BodyChain> category() {
        List<BodyChain> chains = new ArrayList<>();
        chains.add(body("gender")
                .trim()
                .notEmpty()
                .withMessage("gender is required")
                .isIn(GENDERS)
                .withMessage("gender must be Male or Female"));
        chains.add(body("ageGroup")
                .trim()
                .notEmpty()
                .withMessage("ageGroup is required")
                .matches(RunningOrderController::categoryAgeGroup)
                .withMessage("Invalid age group"));
        chains.add(body("competitionType")
                .trim()
                .notEmpty()
                .withMessage("competitionType is required")
                .isIn(COMPETITION_TYPES)
                .withMessage("Invalid competition type"));
        return chains;
    }

    private static List<BodyChain> objectIdArray(String field) {
        return List.of(
                body(field).isArray(1, 500).withMessage(field + " must be a non-empty array"),
                body(field + ".*").custom(value -> {
                    if (!CommonRules.isObjectId(value)) {
                        throw new BodyChain.JsError(field + " contains an invalid id");
                    }
                    return true;
                }));
    }

    /** The body checked, then {@code { ...req.query, ...req.body }}. */
    private static Map<String, Object> validatedBody(HttpServletRequest request, List<BodyChain> chains) {
        Map<String, Object> b = BodyParserFilter.bodyOf(request);
        BodyChain.validate(b, chains.toArray(BodyChain[]::new));
        Map<String, Object> filters = new LinkedHashMap<>(NodeQuery.of(request));
        filters.putAll(b);
        return filters;
    }

    // ---- the caller

    private static Principal principal(HttpServletRequest request) {
        return Objects.requireNonNull(Principal.of(request), "authenticate runs first");
    }

    /** {@code actorFrom(req)}. */
    private static RunningOrders.Actor actor(HttpServletRequest request) {
        Principal p = principal(request);
        Map<String, Object> user = p.user();
        Object name = user.get("name");
        if (!JsValues.truthy(name)) {
            String full = fullName(user);
            name = !full.isEmpty() ? full : JsValues.truthy(user.get("username")) ? user.get("username") : "";
        }
        Object role = "judge".equals(p.userType())
                ? (JsValues.truthy(user.get("judgeType")) ? user.get("judgeType") : "judge")
                : JsValues.truthy(user.get("role")) ? user.get("role") : p.userType();
        return new RunningOrders.Actor(
                JsValues.truthy(user.get("_id")) ? user.get("_id") : null,
                JsValues.string(name),
                JsValues.string(role));
    }

    private static String fullName(Map<String, Object> doc) {
        List<String> parts = new ArrayList<>();
        for (String k : List.of("firstName", "lastName")) {
            if (JsValues.truthy(doc.get(k))) {
                parts.add(JsValues.string(doc.get(k)));
            }
        }
        return String.join(" ", parts).strip();
    }

    /** {@code authorizeWrite}: a judge must hold a sequencing seat on this panel. */
    private void authorizeWrite(
            HttpServletRequest request, Map<String, Object> filters, @Nullable Object competitionId) {
        Principal p = principal(request);
        if (!"judge".equals(p.userType())) {
            return;
        }
        orders.assertJudgeMaySequence(p.user(), RunningOrders.identity(competitionId, filters), p.judgeAssignments());
    }

    // ---- the handlers

    private ApiEnvelope<?> getOrder(HttpServletRequest request) {
        Map<String, Object> q = QueryRules.validated(NodeQuery.of(request), category());
        return ApiEnvelope.ok(orders.roster(CompetitionScope.fromRequest(request), q));
    }

    private ApiEnvelope<?> drawLots(HttpServletRequest request) {
        List<BodyChain> chains = category();
        chains.add(body("includePlayers")
                .optional()
                .custom(v -> BOOLEANS.contains(BodyChain.stringify(v)))
                .withMessage("includePlayers must be a boolean"));
        Map<String, Object> filters = validatedBody(request, chains);
        boolean includePlayers =
                !Boolean.FALSE.equals(BodyParserFilter.bodyOf(request).get("includePlayers"));
        return ApiEnvelope.ok(
                orders.drawLots(CompetitionScope.fromRequest(request), filters, actor(request), includePlayers),
                "Lots drawn successfully");
    }

    private ApiEnvelope<?> setTeamOrder(HttpServletRequest request) {
        List<BodyChain> chains = category();
        chains.addAll(objectIdArray("teamIds"));
        Map<String, Object> filters = validatedBody(request, chains);
        Object competitionId = CompetitionScope.fromRequest(request);
        authorizeWrite(request, filters, competitionId);
        return ApiEnvelope.ok(
                orders.setTeamOrder(
                        competitionId, filters, BodyParserFilter.bodyOf(request).get("teamIds"), actor(request)),
                "Team order updated");
    }

    private ApiEnvelope<?> setPlayerOrder(HttpServletRequest request) {
        List<BodyChain> chains = category();
        chains.add(body("teamId").optional(BodyChain.Optional.FALSY).trim().custom(value -> {
            if (!CommonRules.isObjectId(value)) {
                throw new BodyChain.JsError("Invalid teamId format");
            }
            return true;
        }));
        chains.addAll(objectIdArray("playerIds"));
        Map<String, Object> filters = validatedBody(request, chains);
        Object competitionId = CompetitionScope.fromRequest(request);
        authorizeWrite(request, filters, competitionId);
        Map<String, Object> b = BodyParserFilter.bodyOf(request);
        return ApiEnvelope.ok(
                orders.setPlayerOrder(competitionId, filters, b.get("teamId"), b.get("playerIds"), actor(request)),
                "Player order updated");
    }

    // ---- the routes

    @GetMapping(ApiRoutes.ADMIN_GET_LOTS)
    @Requires(Capability.ADMIN)
    ApiEnvelope<?> adminGet(HttpServletRequest request) {
        return getOrder(request);
    }

    @PostMapping(ApiRoutes.ADMIN_DRAW_LOTS)
    @Requires(Capability.ADMIN)
    ApiEnvelope<?> adminDraw(HttpServletRequest request) {
        return drawLots(request);
    }

    @PutMapping(ApiRoutes.ADMIN_SET_TEAM_ORDER)
    @Requires(Capability.ADMIN)
    ApiEnvelope<?> adminTeams(HttpServletRequest request) {
        return setTeamOrder(request);
    }

    @PutMapping(ApiRoutes.ADMIN_SET_PLAYER_ORDER)
    @Requires(Capability.ADMIN)
    ApiEnvelope<?> adminPlayers(HttpServletRequest request) {
        return setPlayerOrder(request);
    }

    @GetMapping(ApiRoutes.SUPER_ADMIN_GET_LOTS)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> superAdminGet(HttpServletRequest request) {
        return getOrder(request);
    }

    @PostMapping(ApiRoutes.SUPER_ADMIN_DRAW_LOTS)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> superAdminDraw(HttpServletRequest request) {
        return drawLots(request);
    }

    @PutMapping(ApiRoutes.SUPER_ADMIN_SET_TEAM_ORDER)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> superAdminTeams(HttpServletRequest request) {
        return setTeamOrder(request);
    }

    @PutMapping(ApiRoutes.SUPER_ADMIN_SET_PLAYER_ORDER)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> superAdminPlayers(HttpServletRequest request) {
        return setPlayerOrder(request);
    }

    @GetMapping(ApiRoutes.JUDGE_GET_LOTS)
    @Requires(Capability.JUDGE)
    ApiEnvelope<?> judgeGet(HttpServletRequest request) {
        return getOrder(request);
    }

    @PutMapping(ApiRoutes.JUDGE_SET_TEAM_ORDER)
    @Requires(Capability.SEQUENCE_MANAGER_JUDGE)
    ApiEnvelope<?> judgeTeams(HttpServletRequest request) {
        return setTeamOrder(request);
    }

    @PutMapping(ApiRoutes.JUDGE_SET_PLAYER_ORDER)
    @Requires(Capability.SEQUENCE_MANAGER_JUDGE)
    ApiEnvelope<?> judgePlayers(HttpServletRequest request) {
        return setPlayerOrder(request);
    }
}
