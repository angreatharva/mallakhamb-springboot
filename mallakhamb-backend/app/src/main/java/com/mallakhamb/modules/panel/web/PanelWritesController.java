package com.mallakhamb.modules.panel.web;

import static com.mallakhamb.platform.web.validation.BodyChain.body;

import com.mallakhamb.kernel.vocabulary.AgeGroup;
import com.mallakhamb.kernel.vocabulary.Apparatus;
import com.mallakhamb.kernel.vocabulary.CompetitionType;
import com.mallakhamb.kernel.vocabulary.Gender;
import com.mallakhamb.kernel.vocabulary.JudgeSeat;
import com.mallakhamb.kernel.wire.UnknownWireValueException;
import com.mallakhamb.kernel.wire.WireEnum;
import com.mallakhamb.modules.panel.application.PanelWrites;
import com.mallakhamb.platform.access.Capability;
import com.mallakhamb.platform.access.CompetitionScope;
import com.mallakhamb.platform.access.Requires;
import com.mallakhamb.platform.audit.AuditOperation;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.web.ApiController;
import com.mallakhamb.platform.web.ApiEnvelope;
import com.mallakhamb.platform.web.ApiRoutes;
import com.mallakhamb.platform.web.body.BodyParserFilter;
import com.mallakhamb.platform.web.validation.BodyChain;
import com.mallakhamb.platform.web.validation.CommonRules;
import jakarta.servlet.http.HttpServletRequest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntFunction;
import org.jspecify.annotations.Nullable;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;

/**
 * admin.controller.js {@code saveJudges}, {@code createSingleJudge}, {@code updateJudge}, {@code deleteJudge} with
 * admin.validator.js and the USER_* audit wrapper on the admin router; the Super Admin's router mounts the same
 * handlers bare (no validators, lock or audit) and its own {@code deleteJudge}, which removes the seat.
 */
@ApiController
class PanelWritesController {

    private static final List<String> GENDERS = wires(Gender.values());
    private static final List<String> APPARATUS = wires(Apparatus.values());
    private static final List<String> SEATS = wires(JudgeSeat.values());
    private static final List<String> TYPES = wires(CompetitionType.values());
    private static final int MAX_SEAT_NO =
            Arrays.stream(JudgeSeat.values()).mapToInt(JudgeSeat::seatNo).max().orElseThrow();
    private static final String SEAT_NO_MESSAGE = "Judge number must be between 1 and " + MAX_SEAT_NO;

    private final PanelWrites panel;
    private final AuditOperation audit;

    PanelWritesController(PanelWrites panel, AuditOperation audit) {
        this.panel = panel;
        this.audit = audit;
    }

    private static List<String> wires(WireEnum[] values) {
        return Arrays.stream(values).map(WireEnum::wire).toList();
    }

    private static boolean categoryAgeGroup(String s) {
        try {
            AgeGroup.category(s);
            return true;
        } catch (UnknownWireValueException e) {
            return false;
        }
    }

    private static BodyChain gender() {
        return body("gender")
                .trim()
                .notEmpty()
                .withMessage("Gender is required")
                .isIn(GENDERS)
                .withMessage("Invalid gender");
    }

    private static BodyChain ageGroup() {
        return body("ageGroup")
                .trim()
                .notEmpty()
                .withMessage("Age group is required")
                .matches(PanelWritesController::categoryAgeGroup)
                .withMessage("Invalid age group");
    }

    private static BodyChain competition() {
        return body("competition").optional().matches(CommonRules::isMongoId).withMessage("Invalid competition ID");
    }

    /** {@code panelApparatus('apparatus')}: blank is a category-wide seat; a misspelling is refused. */
    private static BodyChain apparatus() {
        return body("apparatus")
                .optional(BodyChain.Optional.FALSY)
                .trim()
                .isIn(APPARATUS)
                .withMessage("Apparatus must be one of: " + String.join(", ", APPARATUS));
    }

    private static BodyChain judgeAccountOptional(String path) {
        return body(path)
                .optional(BodyChain.Optional.FALSY)
                .matches(CommonRules::isMongoId)
                .withMessage("Invalid judge account ID");
    }

    /**
     * express-validator's {@code field.*}: the chain on each element of an array, named {@code field[i]}.
     * shortcut: arrays only (Node also walks an object's keys), enough for the admin screens' bodies.
     */
    private static void each(
            Map<String, Object> body,
            String field,
            @Nullable String leaf,
            IntFunction<BodyChain> chain,
            List<BodyChain.FieldError> errors) {
        if (!(body.get(field) instanceof List<?> list)) {
            return;
        }
        for (int i = 0; i < list.size(); i++) {
            Map<String, Object> view = new LinkedHashMap<>();
            Object element = list.get(i);
            if (leaf == null) {
                view.put(field + "[" + i + "]", element);
            } else {
                @SuppressWarnings("unchecked")
                Map<String, Object> m =
                        element instanceof Map<?, ?> e ? (Map<String, Object>) e : new LinkedHashMap<>();
                view.put(field + "[" + i + "]", m);
            }
            chain.apply(i).run(view, errors);
        }
    }

    private static void validateBulk(Map<String, Object> body) {
        List<BodyChain.FieldError> errors = new ArrayList<>();
        gender().run(body, errors);
        ageGroup().run(body, errors);
        body("competitionTypes")
                .isArray(1, null)
                .withMessage("At least one competition type is required")
                .run(body, errors);
        each(
                body,
                "competitionTypes",
                null,
                i -> body("competitionTypes[" + i + "]").isIn(TYPES).withMessage("Invalid competition type"),
                errors);
        competition().run(body, errors);
        apparatus().run(body, errors);
        int max = SEATS.size();
        body("judges")
                .notEmpty()
                .withMessage("judges is required")
                .isArray(1, max)
                .withMessage("judges must be an array with 1 to " + max + " items")
                .run(body, errors);
        each(
                body,
                "judges",
                "judgeNo",
                i -> body("judges[" + i + "].judgeNo").isInt(1, MAX_SEAT_NO).withMessage(SEAT_NO_MESSAGE),
                errors);
        each(
                body,
                "judges",
                "judgeType",
                i -> body("judges[" + i + "].judgeType").isIn(SEATS).withMessage("Invalid judge type"),
                errors);
        each(body, "judges", "judgeAccount", i -> judgeAccountOptional("judges[" + i + "].judgeAccount"), errors);
        BodyChain.handleValidationErrors(errors);
    }

    private static void validateCreate(Map<String, Object> body) {
        BodyChain.validate(
                body,
                gender(),
                ageGroup(),
                body("judgeNo").isInt(1, MAX_SEAT_NO).withMessage(SEAT_NO_MESSAGE),
                body("judgeType").isIn(SEATS).withMessage("Invalid judge type"),
                body("judgeAccount")
                        .notEmpty()
                        .withMessage("A registered judge must be selected")
                        .matches(CommonRules::isMongoId)
                        .withMessage("Invalid judge account ID"),
                competition(),
                apparatus());
    }

    /** {@code objectId('judgeId', 'param')}, run first, then the body's rules. */
    private static void validateId(String judgeId, Map<String, Object> body, BodyChain... rules) {
        List<BodyChain.FieldError> errors = new ArrayList<>();
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("judgeId", judgeId);
        CommonRules.objectId("judgeId").run(params, errors);
        for (BodyChain r : rules) {
            r.run(body, errors);
        }
        BodyChain.handleValidationErrors(errors);
    }

    /** {@code isBoolean()} then {@code toBoolean()}, as express-validator reads a string. */
    private static BodyChain isActive() {
        return body("isActive")
                .optional()
                .custom(v -> List.of("true", "false", "1", "0").contains(BodyChain.stringify(v)))
                .withMessage("isActive must be a boolean")
                .customSanitizer((v, b) -> {
                    String s = BodyChain.stringify(v);
                    return !s.equals("0") && !s.equals("false") && !s.isEmpty();
                });
    }

    /** {@code req.competitionId || req.body.competition}. */
    private static @Nullable Object meet(HttpServletRequest request, Map<String, Object> body) {
        Object scoped = CompetitionScope.competitionId(request);
        return JsValues.truthy(scoped) ? scoped : body.get("competition");
    }

    /** {@code { ...base, gender, ageGroup, competitionTypes, apparatus: apparatus || null }}: an absent field unset. */
    private static Map<String, Object> panelFields(Map<String, Object> base, Map<String, Object> body) {
        Map<String, Object> out = new LinkedHashMap<>(base);
        for (String k : List.of("gender", "ageGroup", "competitionTypes")) {
            if (body.containsKey(k)) {
                out.put(k, body.get(k));
            } else {
                out.remove(k);
            }
        }
        Object a = body.get("apparatus");
        out.put("apparatus", JsValues.truthy(a) ? a : null);
        return out;
    }

    private ResponseEntity<?> create(HttpServletRequest request, Map<String, Object> body) {
        Map<String, Object> data = new LinkedHashMap<>(body);
        Object competitionId = meet(request, body);
        if (competitionId != null) {
            data.put("competition", competitionId);
        } else {
            data.remove("competition");
        }
        Map<String, Object> judge = panel.createOne(panelFields(data, body));
        return ResponseEntity.status(201).body(ApiEnvelope.ok(judge, "Judge created successfully"));
    }

    private ApiEnvelope<?> saveAll(HttpServletRequest request, Map<String, Object> body) {
        List<Map<String, Object>> judges = new ArrayList<>();
        if (body.get("judges") instanceof List<?> list) {
            for (Object j : list) {
                @SuppressWarnings("unchecked")
                Map<String, Object> m = j instanceof Map<?, ?> e ? (Map<String, Object>) e : Map.of();
                judges.add(panelFields(m, body));
            }
        }
        Map<String, Object> result = panel.saveAll(meet(request, body), judges);
        String message = "Created: " + count(result, "created") + ", Updated: " + count(result, "updated")
                + ", Errors: " + count(result, "errors");
        return ApiEnvelope.ok(result, message);
    }

    private static int count(Map<String, Object> result, String key) {
        return result.get(key) instanceof List<?> l ? l.size() : 0;
    }

    private static Map<String, Object> messageOnly(String message) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("success", true);
        out.put("message", message);
        return out;
    }

    // ---- the admin router

    @PostMapping(ApiRoutes.ADMIN_SAVE_JUDGES_BULK)
    @Requires(Capability.ADMIN)
    ApiEnvelope<?> adminBulk(HttpServletRequest request) {
        Map<String, Object> body = BodyParserFilter.bodyOf(request);
        validateBulk(body);
        return saveAll(request, body);
    }

    @PostMapping(ApiRoutes.ADMIN_CREATE_JUDGE)
    @Requires(Capability.ADMIN)
    ResponseEntity<?> adminCreate(HttpServletRequest request) {
        Map<String, Object> body = BodyParserFilter.bodyOf(request);
        validateCreate(body);
        ResponseEntity<?> response = create(request, body);
        Object created =
                response.getBody() instanceof ApiEnvelope<?> e && e.data() instanceof Map<?, ?> m ? m.get("_id") : null;
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("createdUserId", created);
        details.put("createdUserType", body.get("userType"));
        audit.record(request, "USER_CREATED", details, 201);
        return response;
    }

    @PutMapping(ApiRoutes.ADMIN_UPDATE_JUDGE)
    @Requires(Capability.ADMIN)
    ApiEnvelope<?> adminUpdate(HttpServletRequest request, @PathVariable String judgeId) {
        Map<String, Object> body = BodyParserFilter.bodyOf(request);
        validateId(judgeId, body, judgeAccountOptional("judgeAccount"), isActive());
        ApiEnvelope<?> out = ApiEnvelope.ok(panel.update(judgeId, body), "Judge updated successfully");
        audit.record(request, "USER_UPDATED", Map.of("updatedFields", new ArrayList<>(body.keySet())), 200);
        return out;
    }

    @DeleteMapping(ApiRoutes.ADMIN_DELETE_JUDGE)
    @Requires(Capability.ADMIN)
    Map<String, Object> adminDelete(HttpServletRequest request, @PathVariable String judgeId) {
        validateId(judgeId, Map.of());
        panel.vacate(judgeId);
        audit.record(request, "USER_DELETED", Map.of(), 200);
        return messageOnly("Judge removed from the panel");
    }

    // ---- the Super Admin's router: the same handlers, bare

    @PostMapping(ApiRoutes.SUPER_ADMIN_SAVE_JUDGES_BULK)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> superBulk(HttpServletRequest request) {
        return saveAll(request, BodyParserFilter.bodyOf(request));
    }

    @PostMapping(ApiRoutes.SUPER_ADMIN_CREATE_JUDGE)
    @Requires(Capability.SUPERADMIN)
    ResponseEntity<?> superCreate(HttpServletRequest request) {
        return create(request, BodyParserFilter.bodyOf(request));
    }

    @PutMapping(ApiRoutes.SUPER_ADMIN_UPDATE_JUDGE)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> superUpdate(HttpServletRequest request, @PathVariable String judgeId) {
        return ApiEnvelope.ok(panel.update(judgeId, BodyParserFilter.bodyOf(request)), "Judge updated successfully");
    }

    @DeleteMapping(ApiRoutes.SUPER_ADMIN_DELETE_JUDGE)
    @Requires(Capability.SUPERADMIN)
    Map<String, Object> superDelete(@PathVariable String judgeId) {
        panel.remove(judgeId);
        return messageOnly("Judge deleted successfully.");
    }
}
