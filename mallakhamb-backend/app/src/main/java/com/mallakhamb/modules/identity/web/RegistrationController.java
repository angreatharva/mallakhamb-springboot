package com.mallakhamb.modules.identity.web;

import static com.mallakhamb.platform.web.validation.BodyChain.body;

import com.mallakhamb.modules.identity.application.LoginService;
import com.mallakhamb.modules.identity.application.RegistrationService;
import com.mallakhamb.platform.access.Capability;
import com.mallakhamb.platform.access.Requires;
import com.mallakhamb.platform.error.MessageKey;
import com.mallakhamb.platform.error.MessageTexts;
import com.mallakhamb.platform.web.ApiController;
import com.mallakhamb.platform.web.ApiRoutes;
import com.mallakhamb.platform.web.body.BodyParserFilter;
import com.mallakhamb.platform.web.validation.BodyChain;
import com.mallakhamb.platform.web.validation.CommonRules;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.List;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;

/**
 * Registration (I6a-1): coach and judge self-registration, and the super admin's admin registration. Each answers as
 * a login does (the new account's cookies, a refresh record) with 201. Hand-written until the controller generator
 * exists (milestone 2b); the body is Node's {@code req.body}, which the validators rewrite.
 */
@ApiController
class RegistrationController {

    /** judge.validator.js CERTIFICATION_LEVELS. */
    private static final List<String> CERTIFICATION_LEVELS = List.of("International", "National", "State", "District");

    private final RegistrationService registrations;
    private final LoginService logins;
    private final java.time.Clock clock;

    private final com.mallakhamb.engines.rulebook.RulebookRegistry rulebooks;

    RegistrationController(
            RegistrationService registrations,
            LoginService logins,
            java.time.Clock clock,
            com.mallakhamb.engines.rulebook.RulebookRegistry rulebooks) {
        this.rulebooks = rulebooks;
        this.registrations = registrations;
        this.logins = logins;
        this.clock = clock;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> reqBody(HttpServletRequest request) {
        Object b = request.getAttribute(BodyParserFilter.BODY);
        return b instanceof Map<?, ?> m ? (Map<String, Object>) m : new java.util.LinkedHashMap<>();
    }

    private ResponseEntity<Map<String, Object>> created(
            HttpServletResponse response,
            Map<String, Object> data,
            String userType,
            @org.jspecify.annotations.Nullable MessageKey message) {
        return ResponseEntity.status(201)
                .body(logins.sendLoginResponse(
                        response, data, userType, message == null ? null : MessageTexts.format(message)));
    }

    /** coach.routes.js registerValidation, coach.controller.js:27-34. */
    @PostMapping(ApiRoutes.REGISTER_COACH)
    @Requires(Capability.PUBLIC)
    ResponseEntity<Map<String, Object>> registerCoach(HttpServletRequest request, HttpServletResponse response) {
        Map<String, Object> body = reqBody(request);
        BodyChain.validate(
                body,
                body("firstName").trim().notEmpty().withMessage(MessageKey.FIRST_NAME_IS_REQUIRED),
                body("lastName").trim().notEmpty().withMessage(MessageKey.LAST_NAME_IS_REQUIRED),
                body("email").isEmail().withMessage(MessageKey.VALID_EMAIL_IS_REQUIRED),
                CommonRules.phone("phone", false),
                body("password").isLength(8, null).withMessage(MessageKey.PASSWORD_MUST_BE_AT_LEAST_8_CHARACTERS));
        return created(
                response,
                registrations.register(body, "coach"),
                "coach",
                MessageKey.COACH_REGISTERED_SUCCESSFULLY_PLEASE_CREATE_YOUR_TEAM);
    }

    /** judge.validator.js register, judge.controller.js:49-57. */
    @PostMapping(ApiRoutes.REGISTER_JUDGE)
    @Requires(Capability.PUBLIC)
    ResponseEntity<Map<String, Object>> registerJudge(HttpServletRequest request, HttpServletResponse response) {
        Map<String, Object> body = reqBody(request);
        BodyChain.validate(
                body,
                body("firstName")
                        .trim()
                        .notEmpty()
                        .withMessage(MessageKey.FIRST_NAME_IS_REQUIRED)
                        .isLength(2, 50)
                        .withMessage(MessageKey.FIRST_NAME_MUST_BE_BETWEEN_2_AND),
                body("lastName")
                        .trim()
                        .notEmpty()
                        .withMessage(MessageKey.LAST_NAME_IS_REQUIRED)
                        .isLength(1, 50)
                        .withMessage(MessageKey.LAST_NAME_MUST_BE_AT_MOST_50),
                CommonRules.email("email"),
                CommonRules.phone("phone", false),
                CommonRules.password("password"),
                body("stateUnit").optional(BodyChain.Optional.FALSY).trim().isLength(0, 100),
                body("registrationNumber")
                        .optional(BodyChain.Optional.FALSY)
                        .trim()
                        .isLength(0, 50),
                body("certificationLevel")
                        .optional(BodyChain.Optional.FALSY)
                        .isIn(CERTIFICATION_LEVELS)
                        .withMessage(MessageTexts.format(
                                MessageKey.CERTIFICATION_LEVEL_MUST_BE_ONE_OF,
                                String.join(", ", CERTIFICATION_LEVELS))));
        return created(response, registrations.registerJudge(body), "judge", MessageKey.REGISTRATION_SUCCESSFUL);
    }

    /** admin.routes.js: authenticate, requireSuperAdmin (the route chain), admin.controller.js:71-78. */
    @PostMapping(ApiRoutes.REGISTER_ADMIN)
    @Requires(Capability.PUBLIC)
    ResponseEntity<Map<String, Object>> registerAdmin(HttpServletRequest request, HttpServletResponse response) {
        return created(response, registrations.register(reqBody(request), "admin"), "admin", null);
    }

    /** player.validator.js EMAIL_TYPES and cop-rules.js GENDERS. */
    private static final List<String> EMAIL_TYPES = List.of("self", "guardian", "none");

    private static final List<String> GENDERS = List.of("Male", "Female");

    /** {@code emailTypeOfBody(req)}: {@code req.body.emailType || 'self'}. */
    private static @org.jspecify.annotations.Nullable Object emailTypeOf(Map<String, Object> body) {
        return com.mallakhamb.platform.json.JsValues.or(body.get("emailType"), "self");
    }

    /** player.validator.js phoneDigits. */
    private static boolean phoneDigits(@org.jspecify.annotations.Nullable Object value) {
        int digits = 0;
        for (char c : com.mallakhamb.platform.json.JsValues.string(value == BodyChain.UNDEFINED ? "undefined" : value)
                .toCharArray()) {
            if (c >= '0' && c <= '9') {
                digits++;
            }
        }
        if (digits < 10 || digits > 15) {
            throw new BodyChain.JsError("Phone number must contain between 10 and 15 digits");
        }
        return true;
    }

    /** {@code new Date(value).getTime()} for a body value: NaN where JS (or Java's JsDate) cannot read it. */
    private static double jsTime(@org.jspecify.annotations.Nullable Object value) {
        if (value instanceof Double d) {
            return d;
        }
        if (value instanceof java.util.Date d) {
            return d.getTime();
        }
        if (value instanceof String str) {
            try {
                return com.mallakhamb.kernel.time.JsDate.parse(str, java.time.ZoneId.systemDefault());
            } catch (com.mallakhamb.kernel.time.JsDate.UnsupportedDateFormatException e) {
                return Double.NaN; // V8's legacy formats: K70
            }
        }
        return value == null ? 0 : Double.NaN; // new Date(null) is the epoch
    }

    /** player.validator.js ageOn(dateOfBirth, now): whole years, by UTC fields. */
    private int ageOn(double born) {
        java.time.ZonedDateTime b = java.time.Instant.ofEpochMilli((long) born).atZone(java.time.ZoneOffset.UTC);
        java.time.ZonedDateTime n =
                java.time.Instant.ofEpochMilli(clock.millis()).atZone(java.time.ZoneOffset.UTC);
        int age = n.getYear() - b.getYear();
        boolean beforeBirthday = n.getMonthValue() < b.getMonthValue()
                || (n.getMonthValue() == b.getMonthValue() && n.getDayOfMonth() < b.getDayOfMonth());
        return beforeBirthday ? age - 1 : age;
    }

    private static boolean needsGuardian(@org.jspecify.annotations.Nullable Object value, Map<String, Object> body) {
        return !"self".equals(emailTypeOf(body));
    }

    /** player.validator.js createPlayer. */
    private BodyChain[] playerRules() {
        return new BodyChain[] {
            body("firstName")
                    .trim()
                    .notEmpty()
                    .withMessage(MessageKey.FIRST_NAME_IS_REQUIRED)
                    .isLength(2, 50)
                    .withMessage(MessageKey.FIRST_NAME_MUST_BE_BETWEEN_2_AND)
                    .escape(),
            body("lastName")
                    .trim()
                    .notEmpty()
                    .withMessage(MessageKey.LAST_NAME_IS_REQUIRED)
                    .isLength(2, 50)
                    .withMessage(MessageKey.LAST_NAME_MUST_BE_BETWEEN_2_AND)
                    .escape(),
            body("emailType")
                    .optional()
                    .isIn(EMAIL_TYPES)
                    .withMessage(
                            MessageTexts.format(MessageKey.EMAILTYPE_MUST_BE_ONE_OF, String.join(", ", EMAIL_TYPES))),
            body("email")
                    .onlyIf((v, b) -> !"none".equals(emailTypeOf(b)))
                    .trim()
                    .notEmpty()
                    .withMessage(MessageKey.EMAIL_IS_REQUIRED)
                    .isEmail()
                    .withMessage(MessageKey.PLEASE_PROVIDE_A_VALID_EMAIL_ADDRESS)
                    .toLowerCase(),
            body("phone")
                    .onlyIf((v, b) -> "self".equals(emailTypeOf(b))
                            || com.mallakhamb.platform.json.JsValues.truthy(v == BodyChain.UNDEFINED ? null : v))
                    .trim()
                    .notEmpty()
                    .withMessage(MessageKey.PHONE_NUMBER_IS_REQUIRED)
                    .custom(RegistrationController::phoneDigits),
            body("guardian.name")
                    .onlyIf(RegistrationController::needsGuardian)
                    .trim()
                    .notEmpty()
                    .withMessage(MessageKey.PARENT_GUARDIAN_NAME_IS_REQUIRED)
                    .isLength(2, 100)
                    .withMessage(MessageKey.PARENT_GUARDIAN_NAME_MUST_BE_BETWEEN_2)
                    .escape(),
            body("guardian.relation")
                    .onlyIf(RegistrationController::needsGuardian)
                    .trim()
                    .notEmpty()
                    .withMessage(MessageKey.RELATION_TO_THE_PLAYER_IS_REQUIRED)
                    .isLength(0, 40)
                    .withMessage(MessageKey.RELATION_MUST_BE_AT_MOST_40_CHARACTERS)
                    .escape(),
            body("guardian.phone")
                    .onlyIf(RegistrationController::needsGuardian)
                    .trim()
                    .notEmpty()
                    .withMessage(MessageKey.PARENT_GUARDIAN_PHONE_NUMBER_IS_REQUIRED)
                    .custom(RegistrationController::phoneDigits),
            body("guardianConsent").customWithBody((value, b) -> {
                Object born = b.get("dateOfBirth");
                double t = jsTime(born);
                if (!com.mallakhamb.platform.json.JsValues.truthy(born) || Double.isNaN(t)) {
                    return true; // reported by dateOfBirth
                }
                if (ageOn(t) < 18 && !(Boolean.TRUE.equals(value) || "true".equals(value))) {
                    throw new BodyChain.JsError("A parent or guardian must consent to registering a player under 18");
                }
                return true;
            }),
            body("dateOfBirth")
                    .trim()
                    .notEmpty()
                    .withMessage(MessageKey.DATE_OF_BIRTH_IS_REQUIRED)
                    .isISO8601()
                    .withMessage(MessageKey.DATE_OF_BIRTH_MUST_BE_A_VALID)
                    .toDate()
                    .custom(value -> {
                        double years = (clock.millis() - jsTime(value)) / (365.25 * 24 * 60 * 60 * 1000);
                        int age = (int) Math.floor(years);
                        if (age < 5 || age > 100) {
                            throw new BodyChain.JsError("Age must be between 5 and 100 years");
                        }
                        return true;
                    }),
            CommonRules.password("password"),
            body("gender")
                    .trim()
                    .notEmpty()
                    .withMessage("gender is required")
                    .isIn(GENDERS)
                    .withMessage(MessageTexts.format(MessageKey.GENDER_MUST_BE_ONE_OF, String.join(", ", GENDERS))),
            body("ageGroup")
                    .optional()
                    .trim()
                    .matches(v -> {
                        try {
                            com.mallakhamb.kernel.vocabulary.AgeGroup.entry(v);
                            return true;
                        } catch (com.mallakhamb.kernel.wire.UnknownWireValueException e) {
                            return false;
                        }
                    })
                    .withMessage(MessageKey.INVALID_AGE_GROUP)
                    .bail()
                    .customWithBody((value, b) -> {
                        // player.validator.js ownAgeGroupAllowed: their own bracket or a higher one, on 31 Dec this
                        // year
                        if (!com.mallakhamb.platform.json.JsValues.truthy(value)
                                || !com.mallakhamb.platform.json.JsValues.truthy(b.get("dateOfBirth"))
                                || !com.mallakhamb.platform.json.JsValues.truthy(b.get("gender"))
                                || com.mallakhamb.kernel.vocabulary.AgeGroup.entry(String.valueOf(value))
                                        .isCustom()) {
                            return true;
                        }
                        ownAgeGroupAllowed(value, b);
                        return true;
                    }),
            body("team").optional().custom(value -> {
                // mongoose.Types.ObjectId.isValid: a 24-hex string (other shapes: K70)
                if (com.mallakhamb.platform.json.JsValues.truthy(value)
                        && !(value instanceof String t && t.length() == 24 && org.bson.types.ObjectId.isValid(t))) {
                    throw new BodyChain.JsError("Invalid team ID format");
                }
                return true;
            })
        };
    }

    /** player.routes.js, player.controller.js:25-32. */
    @PostMapping(ApiRoutes.REGISTER_PLAYER)
    @Requires(Capability.PUBLIC)
    ResponseEntity<Map<String, Object>> registerPlayer(HttpServletRequest request, HttpServletResponse response) {
        Map<String, Object> body = reqBody(request);
        BodyChain.validate(body, playerRules());
        return created(
                response, registrations.register(body, "player"), "player", MessageKey.PLAYER_REGISTERED_SUCCESSFULLY);
    }

    /**
     * player.validator.js {@code ownAgeGroupAllowed}: with no competition, the cut-off is 31 December of this year
     * (the clock's); a refusal names the age, the problem and the youngest bracket they may choose.
     */
    private void ownAgeGroupAllowed(@org.jspecify.annotations.Nullable Object value, Map<String, Object> body) {
        double year = java.time.Instant.ofEpochMilli(clock.millis())
                .atZone(java.time.ZoneOffset.UTC)
                .getYear();
        Map<String, Object> args = new java.util.LinkedHashMap<>();
        args.put("dateOfBirth", body.get("dateOfBirth"));
        args.put("gender", body.get("gender"));
        args.put("ageGroup", value);
        args.put("cutoffYear", year);
        Map<String, Object> result =
                com.mallakhamb.engines.eligibility.Eligibility.checkAgeGroup(rulebooks.current(), args, year);
        if (Boolean.TRUE.equals(result.get("ok"))) {
            return;
        }
        List<?> eligible = (List<?>) java.util.Objects.requireNonNull(result.get("eligible"));
        String message = "Age " + com.mallakhamb.engines.js.Js.string(result.get("age")) + " on 31 Dec "
                + com.mallakhamb.engines.js.Js.string(result.get("cutoffYear")) + " is " + result.get("problem")
                + (eligible.isEmpty()
                        ? ""
                        : "; choose "
                                + com.mallakhamb.engines.eligibility.Eligibility.ageGroupLabel(
                                        eligible.get(0), List.of())
                                + " or higher");
        throw new BodyChain.JsError(message);
    }
}
