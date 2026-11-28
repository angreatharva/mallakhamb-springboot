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

    RegistrationController(RegistrationService registrations, LoginService logins) {
        this.registrations = registrations;
        this.logins = logins;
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
}
