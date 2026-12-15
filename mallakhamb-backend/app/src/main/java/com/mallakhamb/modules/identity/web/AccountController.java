package com.mallakhamb.modules.identity.web;

import static com.mallakhamb.platform.web.validation.BodyChain.body;

import com.mallakhamb.modules.identity.application.AccountService;
import com.mallakhamb.modules.identity.application.LoginService;
import com.mallakhamb.modules.identity.application.ProfileService;
import com.mallakhamb.modules.identity.infrastructure.SessionExtensions;
import com.mallakhamb.platform.access.Capability;
import com.mallakhamb.platform.access.Requires;
import com.mallakhamb.platform.error.MessageKey;
import com.mallakhamb.platform.error.MessageTexts;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.security.auth.Principal;
import com.mallakhamb.platform.web.ApiController;
import com.mallakhamb.platform.web.ApiRoutes;
import com.mallakhamb.platform.web.body.BodyParserFilter;
import com.mallakhamb.platform.web.validation.BodyChain;
import com.mallakhamb.platform.web.validation.CommonRules;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;

/**
 * Own profile and account (I6b): the role profiles, coach onboarding status, the account page and the password
 * changes. Hand-written until the controller generator exists (milestone 2b). Each runs after {@code authenticate}
 * and the route's guard (the route chain).
 */
@ApiController
class AccountController {

    private static final List<String> GENDERS = List.of("Male", "Female");
    private static final List<String> EMAIL_TYPES = List.of("self", "guardian");
    private static final List<String> CERTIFICATION_LEVELS = List.of("International", "National", "State", "District");

    private final AccountService accounts;
    private final ProfileService profiles;
    private final LoginService logins;

    AccountController(AccountService accounts, ProfileService profiles, LoginService logins) {
        this.accounts = accounts;
        this.profiles = profiles;
        this.logins = logins;
    }

    private static Principal principal(HttpServletRequest request) {
        return Objects.requireNonNull(Principal.of(request), "authenticate runs first");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> reqBody(HttpServletRequest request) {
        Object b = request.getAttribute(BodyParserFilter.BODY);
        return b instanceof Map<?, ?> m ? (Map<String, Object>) m : new LinkedHashMap<>();
    }

    private static Map<String, Object> ok(
            @org.jspecify.annotations.Nullable Object data, @org.jspecify.annotations.Nullable String message) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("success", true);
        if (data != null) {
            body.put("data", data);
        }
        if (message != null) {
            body.put("message", message);
        }
        return body;
    }

    /** coach.controller.js:47-50. */
    @GetMapping(ApiRoutes.COACH_PROFILE)
    @Requires(Capability.COACH)
    Map<String, Object> coachProfile(HttpServletRequest request) {
        return ok(
                profiles.coachProfile(Objects.requireNonNull(principal(request).id())), null);
    }

    /** coach.controller.js:56-59: as the team's main coach for a co-coach (teamCoachOf). */
    @GetMapping(ApiRoutes.COACH_STATUS)
    @Requires(Capability.COACH)
    Map<String, Object> coachStatus(HttpServletRequest request) {
        Principal p = principal(request);
        return ok(
                profiles.coachStatus(
                        SessionExtensions.teamCoachOf(request, p.userType(), Objects.requireNonNull(p.id()))),
                null);
    }

    /** player.controller.js:48-51. */
    @GetMapping(ApiRoutes.PLAYER_PROFILE)
    @Requires(Capability.PLAYER)
    Map<String, Object> playerProfile(HttpServletRequest request) {
        return ok(
                profiles.playerProfile(Objects.requireNonNull(principal(request).id())), null);
    }

    /** judge.controller.js:62-65. */
    @GetMapping(ApiRoutes.JUDGE_PROFILE)
    @Requires(Capability.JUDGE)
    Map<String, Object> judgeProfile(HttpServletRequest request) {
        return ok(
                profiles.judgeProfile(Objects.requireNonNull(principal(request).id())), null);
    }

    /** judge.validator.js updateProfile, judge.controller.js:68-71. */
    @PutMapping(ApiRoutes.JUDGE_UPDATE_PROFILE)
    @Requires(Capability.JUDGE)
    Map<String, Object> judgeUpdateProfile(HttpServletRequest request) {
        Map<String, Object> body = reqBody(request);
        BodyChain.validate(
                body,
                body("firstName")
                        .optional()
                        .trim()
                        .isLength(2, 50)
                        .withMessage(MessageKey.FIRST_NAME_MUST_BE_BETWEEN_2_AND),
                body("lastName").optional().trim().isLength(0, 50).withMessage(MessageKey.LAST_NAME_MUST_BE_AT_MOST_50),
                body("email")
                        .optional()
                        .trim()
                        .isEmail()
                        .withMessage(MessageKey.PLEASE_PROVIDE_A_VALID_EMAIL_ADDRESS)
                        .toLowerCase(),
                CommonRules.phone("phone", true),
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
                                String.join(", ", CERTIFICATION_LEVELS))),
                body("photo")
                        .optional(BodyChain.Optional.NULLABLE)
                        .isString()
                        .isLength(0, 400000)
                        .withMessage("Photo must be smaller than 300 KB")
                        .custom(value -> {
                            if (JsValues.truthy(value)
                                    && !java.util.regex.Pattern.compile("^data:image/(png|jpe?g|webp);base64,")
                                            .matcher(JsValues.string(value))
                                            .find()) {
                                throw new BodyChain.JsError("Photo must be a PNG, JPEG or WebP data URL");
                            }
                            return true;
                        }));
        return ok(
                profiles.judgeUpdateProfile(
                        Objects.requireNonNull(principal(request).id()), body),
                "Profile updated successfully");
    }

    /** judge.validator.js changePassword, judge.controller.js:74-81. */
    @PutMapping(ApiRoutes.JUDGE_CHANGE_PASSWORD)
    @Requires(Capability.JUDGE)
    Map<String, Object> judgeChangePassword(HttpServletRequest request) {
        Map<String, Object> body = reqBody(request);
        BodyChain.validate(
                body,
                body("currentPassword").notEmpty().withMessage(MessageKey.CURRENT_PASSWORD_IS_REQUIRED),
                CommonRules.password("newPassword"));
        profiles.judgeChangePassword(
                Objects.requireNonNull(principal(request).id()), body.get("currentPassword"), body.get("newPassword"));
        return ok(null, "Password changed successfully");
    }

    /** auth.controller.js:131-134. */
    @GetMapping(ApiRoutes.GET_OWN_ACCOUNT)
    @Requires(Capability.AUTHENTICATED)
    Map<String, Object> getOwnAccount(HttpServletRequest request) {
        Principal p = principal(request);
        return ok(accounts.getAccount(Objects.requireNonNull(p.id()), p.userType()), null);
    }

    /** account.validator.js updateMe, auth.controller.js:137-140. */
    @PutMapping(ApiRoutes.UPDATE_OWN_ACCOUNT)
    @Requires(Capability.AUTHENTICATED)
    Map<String, Object> updateOwnAccount(HttpServletRequest request) {
        Map<String, Object> body = reqBody(request);
        BodyChain.Custom phoneDigits = value -> {
            int digits = 0;
            for (char c : JsValues.string(value).toCharArray()) {
                digits += c >= '0' && c <= '9' ? 1 : 0;
            }
            if (digits < 10 || digits > 15) {
                throw new BodyChain.JsError("Phone number must contain between 10 and 15 digits");
            }
            return true;
        };
        BodyChain.validate(
                body,
                name("firstName", "First name"),
                name("lastName", "Last name"),
                body("name")
                        .optional()
                        .trim()
                        .isLength(2, 100)
                        .withMessage("Name must be between 2 and 100 characters")
                        .escape(),
                body("phone").optional(BodyChain.Optional.FALSY).trim().custom(phoneDigits),
                body("guardian").optional().isObject().withMessage("guardian must be an object"),
                body("guardian.name")
                        .optional(BodyChain.Optional.FALSY)
                        .trim()
                        .isLength(0, 100)
                        .escape(),
                body("guardian.relation")
                        .optional(BodyChain.Optional.FALSY)
                        .trim()
                        .isLength(0, 40)
                        .escape(),
                body("guardian.phone").optional(BodyChain.Optional.FALSY).trim().custom(phoneDigits),
                body("dateOfBirth")
                        .optional()
                        .isISO8601()
                        .withMessage(MessageKey.DATE_OF_BIRTH_MUST_BE_A_VALID)
                        .toDate(),
                body("gender").optional().isIn(GENDERS).withMessage("Gender must be Male or Female"),
                upTo100("stateUnit"),
                upTo100("registrationNumber"),
                upTo100("certificationLevel"));
        Principal p = principal(request);
        return ok(accounts.updateProfile(Objects.requireNonNull(p.id()), p.userType(), body), "Profile updated.");
    }

    /** account.validator.js's {@code name(field, label)}. */
    private static BodyChain name(String field, String label) {
        return body(field)
                .optional()
                .trim()
                .isLength(1, 50)
                .withMessage(label + " must be between 1 and 50 characters")
                .escape();
    }

    /** {@code body([...]).optional({ values: 'null' }).trim().isLength({ max: 100 }).escape()}, one field. */
    private static BodyChain upTo100(String field) {
        return body(field)
                .optional(BodyChain.Optional.NULLABLE)
                .trim()
                .isLength(0, 100)
                .escape();
    }

    /** account.validator.js changePassword, auth.controller.js:147-159: answers as a login. */
    @PutMapping(ApiRoutes.CHANGE_OWN_PASSWORD)
    @Requires(Capability.AUTHENTICATED)
    Map<String, Object> changeOwnPassword(HttpServletRequest request, HttpServletResponse response) {
        Map<String, Object> body = reqBody(request);
        BodyChain.validate(
                body,
                body("currentPassword").notEmpty().withMessage(MessageKey.CURRENT_PASSWORD_IS_REQUIRED),
                CommonRules.password("newPassword"));
        Principal p = principal(request);
        Object current = p.claims().get("competitionId");
        String competition = JsValues.truthy(current) ? JsValues.string(current) : null;
        AccountService.PasswordChanged changed = accounts.changePassword(
                Objects.requireNonNull(p.id()),
                p.userType(),
                body.get("currentPassword"),
                body.get("newPassword"),
                competition);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("user", changed.user());
        data.put("token", changed.token());
        data.put("competition", competition);
        return logins.sendLoginResponse(
                response, data, p.userType(), "Password changed. Other devices have been signed out.");
    }

    /** account.validator.js requestEmailChange, auth.controller.js:162-165. */
    @PostMapping(ApiRoutes.REQUEST_OWN_EMAIL_CHANGE)
    @Requires(Capability.AUTHENTICATED)
    Map<String, Object> requestOwnEmailChange(HttpServletRequest request) {
        Map<String, Object> body = reqBody(request);
        BodyChain.validate(
                body,
                body("newEmail")
                        .trim()
                        .notEmpty()
                        .withMessage("New email is required")
                        .isEmail()
                        .withMessage(MessageKey.PLEASE_PROVIDE_A_VALID_EMAIL_ADDRESS)
                        .toLowerCase(),
                body("emailType").optional().isIn(EMAIL_TYPES).withMessage("emailType must be self or guardian"),
                body("currentPassword").notEmpty().withMessage(MessageKey.CURRENT_PASSWORD_IS_REQUIRED));
        Principal p = principal(request);
        Map<String, Object> data = accounts.requestEmailChange(Objects.requireNonNull(p.id()), p.userType(), body);
        return ok(data, "We sent a 6-digit code to " + JsValues.string(data.get("newEmail")) + ".");
    }

    /** account.validator.js confirmEmailChange, auth.controller.js:168-177. */
    @PostMapping(ApiRoutes.CONFIRM_OWN_EMAIL_CHANGE)
    @Requires(Capability.AUTHENTICATED)
    Map<String, Object> confirmOwnEmailChange(HttpServletRequest request) {
        Map<String, Object> body = reqBody(request);
        BodyChain.validate(
                body,
                body("code")
                        .trim()
                        .notEmpty()
                        .withMessage("Code is required")
                        // /^\d{6}$/
                        .matches(s -> s.matches("[0-9]{6}"))
                        .withMessage(MessageKey.THE_CODE_IS_6_DIGITS));
        Principal p = principal(request);
        Map<String, Object> data =
                accounts.confirmEmailChange(Objects.requireNonNull(p.id()), p.userType(), body.get("code"));
        return ok(
                data,
                "awaiting-coach".equals(data.get("status"))
                        ? "Address confirmed. Your coach now needs to approve it."
                        : "Email changed.");
    }

    /** auth.controller.js:180-183. */
    @DeleteMapping(ApiRoutes.CANCEL_OWN_EMAIL_CHANGE)
    @Requires(Capability.AUTHENTICATED)
    Map<String, Object> cancelOwnEmailChange(HttpServletRequest request) {
        Principal p = principal(request);
        accounts.cancelEmailChange(Objects.requireNonNull(p.id()), p.userType());
        return ok(null, "Email change cancelled.");
    }
}
