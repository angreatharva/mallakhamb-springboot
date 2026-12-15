package com.mallakhamb.modules.identity.web;

import static com.mallakhamb.platform.web.validation.BodyChain.body;

import com.mallakhamb.modules.identity.application.AccountRequestService;
import com.mallakhamb.modules.identity.application.PasswordResetService;
import com.mallakhamb.platform.access.Capability;
import com.mallakhamb.platform.access.Requires;
import com.mallakhamb.platform.error.MessageKey;
import com.mallakhamb.platform.error.MessageTexts;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.web.ApiController;
import com.mallakhamb.platform.web.ApiRoutes;
import com.mallakhamb.platform.web.body.BodyParserFilter;
import com.mallakhamb.platform.web.validation.BodyChain;
import com.mallakhamb.platform.web.validation.CommonRules;
import jakarta.servlet.http.HttpServletRequest;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.PostMapping;

/**
 * Password reset (I6c): the emailed code (auth.routes.js forgot-password, verify-otp, reset-password-otp) and the
 * coach's code for a player with no email (reset-password-coach). Public routes; the per-IP and per-account guess
 * limiters run before them (platform/access/limits). Hand-written until the controller generator exists.
 */
@ApiController
class PasswordResetController {

    /** auth.validator.js RESET_USER_TYPES. */
    private static final List<String> RESET_USER_TYPES = List.of("player", "coach", "admin", "judge");

    private final PasswordResetService resets;
    private final AccountRequestService requests;

    PasswordResetController(PasswordResetService resets, AccountRequestService requests) {
        this.resets = resets;
        this.requests = requests;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> reqBody(HttpServletRequest request) {
        Object b = request.getAttribute(BodyParserFilter.BODY);
        return b instanceof Map<?, ?> m ? (Map<String, Object>) m : new LinkedHashMap<>();
    }

    private static Map<String, Object> ok(String key, Object value) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("success", true);
        out.put(key, value);
        return out;
    }

    /** auth.validator.js {@code userType()}. */
    private static BodyChain userType() {
        return body("userType")
                .optional(BodyChain.Optional.FALSY)
                .isIn(RESET_USER_TYPES)
                .withMessage(
                        MessageTexts.format(MessageKey.USERTYPE_MUST_BE_ONE_OF, String.join(", ", RESET_USER_TYPES)));
    }

    /** auth.validator.js's six-digit {@code otp} rule. */
    private static BodyChain otp() {
        return body("otp")
                .trim()
                .notEmpty()
                .withMessage(MessageKey.OTP_IS_REQUIRED)
                .isLength(6, 6)
                .withMessage(MessageKey.OTP_MUST_BE_6_DIGITS)
                .isNumeric()
                .withMessage(MessageKey.OTP_MUST_CONTAIN_ONLY_NUMBERS);
    }

    /** auth.controller.js:39-51: the same answer whatever the account. */
    @PostMapping(ApiRoutes.FORGOT_PASSWORD)
    @Requires(Capability.PUBLIC)
    Map<String, Object> forgotPassword(HttpServletRequest request) {
        Map<String, Object> body = reqBody(request);
        BodyChain.validate(body, LoginValidators.accountIdentifier(), userType());
        Object userType = body.get("userType");
        resets.forgotPassword(body.get("identifier"), userType);
        if (!JsValues.truthy(userType) || "player".equals(userType)) {
            requests.openPasswordResetIfNoEmail(body.get("identifier"));
        }
        return ok("message", MessageTexts.format(MessageKey.IF_AN_ACCOUNT_WITH_THAT_EMAIL_OR));
    }

    /** auth.controller.js:54-58. */
    @PostMapping(ApiRoutes.VERIFY_OTP)
    @Requires(Capability.PUBLIC)
    Map<String, Object> verifyOtp(HttpServletRequest request) {
        Map<String, Object> body = reqBody(request);
        BodyChain.validate(body, LoginValidators.accountIdentifier(), otp(), userType());
        return ok("data", resets.verifyOtp(body.get("identifier"), body.get("otp"), body.get("userType")));
    }

    /** auth.controller.js:61-68. */
    @PostMapping(ApiRoutes.RESET_PASSWORD_OTP)
    @Requires(Capability.PUBLIC)
    Map<String, Object> resetPasswordOtp(HttpServletRequest request) {
        Map<String, Object> body = reqBody(request);
        BodyChain.validate(
                body, LoginValidators.accountIdentifier(), otp(), CommonRules.password("password"), userType());
        resets.resetPasswordWithOtp(
                body.get("identifier"), body.get("otp"), body.get("password"), body.get("userType"));
        return ok("message", MessageTexts.format(MessageKey.PASSWORD_RESET_SUCCESSFULLY_YOU_CAN_NOW_LOG));
    }

    /** account.validator.js completeCoachReset, account-request.controller.js:48-52. */
    @PostMapping(ApiRoutes.RESET_PASSWORD_COACH)
    @Requires(Capability.PUBLIC)
    Map<String, Object> resetPasswordCoach(HttpServletRequest request) {
        Map<String, Object> body = reqBody(request);
        BodyChain.validate(
                body,
                LoginValidators.accountIdentifier(),
                // /^\d{6}$/
                body("code").trim().matches(s -> s.matches("[0-9]{6}")).withMessage(MessageKey.THE_CODE_IS_6_DIGITS),
                CommonRules.password("password"));
        requests.completePasswordReset(body.get("identifier"), body.get("code"), body.get("password"));
        return ok("message", MessageTexts.format(MessageKey.PASSWORD_RESET_YOU_CAN_NOW_SIGN_IN));
    }
}
