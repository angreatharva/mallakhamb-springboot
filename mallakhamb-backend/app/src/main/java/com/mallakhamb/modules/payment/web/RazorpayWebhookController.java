package com.mallakhamb.modules.payment.web;

import com.mallakhamb.modules.payment.application.PaymentWebhooks;
import com.mallakhamb.platform.access.Capability;
import com.mallakhamb.platform.access.Requires;
import com.mallakhamb.platform.web.ApiController;
import com.mallakhamb.platform.web.ApiRoutes;
import com.mallakhamb.platform.web.body.BodyParserFilter;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.PostMapping;

/**
 * payment.controller.js {@code reconcileRazorpayWebhook} at payment.routes.js's {@code /api/webhooks/razorpay} and
 * public.routes.js's {@code /api/public/payments/razorpay/webhook}: no user, no meet lock; the signature is the check.
 */
@ApiController
class RazorpayWebhookController {

    private final PaymentWebhooks webhooks;

    RazorpayWebhookController(PaymentWebhooks webhooks) {
        this.webhooks = webhooks;
    }

    @PostMapping({ApiRoutes.RAZORPAY_WEBHOOK, ApiRoutes.RAZORPAY_WEBHOOK_PUBLIC})
    @Requires(Capability.PUBLIC)
    Map<String, Object> reconcile(HttpServletRequest request) {
        // Node joins a repeated header with ", "
        List<String> values = Collections.list(request.getHeaders("x-razorpay-signature"));
        String signature = values.isEmpty() ? null : String.join(", ", values);
        String message = webhooks.apply(
                (String) request.getAttribute(BodyParserFilter.RAW_BODY), signature, BodyParserFilter.bodyOf(request));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("success", true);
        out.put("message", message == null ? "Webhook processed successfully." : message);
        return out;
    }
}
