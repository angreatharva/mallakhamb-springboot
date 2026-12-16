package com.mallakhamb.modules.payment.web;

import static com.mallakhamb.platform.web.validation.BodyChain.body;

import com.mallakhamb.modules.identity.api.TeamCoach;
import com.mallakhamb.modules.payment.application.TeamPayments;
import com.mallakhamb.platform.access.Capability;
import com.mallakhamb.platform.access.CompetitionScope;
import com.mallakhamb.platform.access.Requires;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.security.auth.Principal;
import com.mallakhamb.platform.web.ApiController;
import com.mallakhamb.platform.web.ApiEnvelope;
import com.mallakhamb.platform.web.ApiRoutes;
import com.mallakhamb.platform.web.body.BodyParserFilter;
import com.mallakhamb.platform.web.validation.BodyChain;
import jakarta.servlet.http.HttpServletRequest;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import org.springframework.web.bind.annotation.PostMapping;

/**
 * coach.routes.js {@code /payments/*} over coach.controller.js: the coach's own Razorpay order and verify, the
 * no-charge resubmit, and the discount code. The competition context, its lock and the per-coach limiter come from
 * the route's guards.
 */
@ApiController
class CoachPaymentController {

    private static final String ENTER_CODE = "Enter a discount code";

    private final TeamPayments payments;

    CoachPaymentController(TeamPayments payments) {
        this.payments = payments;
    }

    @PostMapping(ApiRoutes.COACH_CREATE_ORDER)
    @Requires(Capability.COACH)
    ApiEnvelope<?> createOrder(HttpServletRequest request) {
        return ApiEnvelope.ok(payments.createOrder(coach(request), competitionId(request), null));
    }

    @PostMapping(ApiRoutes.COACH_VERIFY_AND_SUBMIT)
    @Requires(Capability.COACH)
    ApiEnvelope<?> verify(HttpServletRequest request) {
        Map<String, Object> payload = BodyParserFilter.bodyOf(request);
        return ApiEnvelope.ok(
                payments.verify(coach(request), competitionId(request), payload, null), "Team submitted successfully.");
    }

    @PostMapping(ApiRoutes.COACH_RESUBMIT_PAID_TEAM)
    @Requires(Capability.COACH)
    ApiEnvelope<?> resubmit(HttpServletRequest request) {
        return ApiEnvelope.ok(
                payments.resubmit(coach(request), competitionId(request)),
                "Team submitted again — nothing new to pay.");
    }

    @PostMapping(ApiRoutes.COACH_VALIDATE_DISCOUNT)
    @Requires(Capability.COACH)
    ApiEnvelope<?> validateDiscount(HttpServletRequest request) {
        Map<String, Object> b = discountCode(request);
        return ApiEnvelope.ok(payments.quote(coach(request), competitionId(request), b.get("discountCode")));
    }

    @PostMapping(ApiRoutes.COACH_REDEEM_DISCOUNT)
    @Requires(Capability.COACH)
    ApiEnvelope<?> redeemDiscount(HttpServletRequest request) {
        Map<String, Object> b = discountCode(request);
        return ApiEnvelope.ok(
                payments.redeem(coach(request), competitionId(request), b.get("discountCode"), null),
                "Discount code applied. Team submitted successfully.");
    }

    /**
     * coach.routes.js {@code discountCodeValidation}. Its {@code exists({ checkNull: true })} is folded into
     * {@code isString}: both carry the same message and bail, so a missing or null code answers the same.
     */
    private static Map<String, Object> discountCode(HttpServletRequest request) {
        Map<String, Object> b = new LinkedHashMap<>(BodyParserFilter.bodyOf(request));
        BodyChain.validate(
                b,
                body("discountCode")
                        .isString()
                        .withMessage(ENTER_CODE)
                        .bail()
                        .trim()
                        .notEmpty()
                        .withMessage(ENTER_CODE)
                        .isLength(0, 128)
                        .withMessage("That discount code is not valid"));
        return b;
    }

    private static String coach(HttpServletRequest request) {
        return JsValues.string(
                TeamCoach.of(request, Objects.requireNonNull(Principal.of(request), "authenticate runs first")));
    }

    private static String competitionId(HttpServletRequest request) {
        return JsValues.string(Objects.requireNonNull(
                CompetitionScope.competitionId(request), "validateCompetitionContext runs first"));
    }
}
