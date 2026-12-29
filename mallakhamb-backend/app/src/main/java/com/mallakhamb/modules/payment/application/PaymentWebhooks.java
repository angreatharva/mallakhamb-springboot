package com.mallakhamb.modules.payment.application;

import com.mallakhamb.engines.js.Js;
import com.mallakhamb.platform.config.AppProperties;
import com.mallakhamb.platform.error.ApiException;
import com.mallakhamb.platform.error.ErrorCode;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.metrics.Metrics;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.util.Date;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * payment.service.js: a Razorpay webhook checked against its signature, then a captured or failed payment applied
 * to the entry that placed the order (or, for a Super Admin's order, the player added) and recorded as a transaction.
 * It does what the browser does, in either order, so a payment counts even when the browser never comes back.
 */
@Service
public class PaymentWebhooks {

    private static final Logger log = LoggerFactory.getLogger(PaymentWebhooks.class);
    public static final String IGNORED = "Webhook event ignored";
    public static final String NO_MATCH = "No matching order found";

    private static final Pattern OBJECT_ID = Pattern.compile("[0-9a-fA-F]{24}");

    private final TeamPayments teams;
    private final PlayerAdditions players;
    private final RazorpayGateway gateway;
    private final AppProperties properties;
    private final Clock clock;
    private final Metrics metrics;
    private volatile boolean warnedKeySecretFallback;

    PaymentWebhooks(
            TeamPayments teams,
            PlayerAdditions players,
            RazorpayGateway gateway,
            AppProperties properties,
            Clock clock,
            Metrics metrics) {
        this.metrics = metrics;
        this.teams = teams;
        this.players = players;
        this.gateway = gateway;
        this.properties = properties;
        this.clock = clock;
    }

    /** {@code verifySignature(rawBody, signature)}: the webhook secret, else the key secret, over the raw body. */
    boolean signatureValid(@Nullable String rawBody, @Nullable String signature) {
        String secret = properties.razorpay().webhookSecret();
        if (secret.isEmpty()) {
            secret = properties.razorpay().keySecret();
            if (!secret.isEmpty() && !warnedKeySecretFallback) {
                warnedKeySecretFallback = true;
                log.warn("RAZORPAY_WEBHOOK_SECRET is not set: verifying webhooks with the key secret. Set the webhook"
                        + " secret from Razorpay → Webhooks.");
            }
        }
        if (secret.isEmpty()) {
            throw ApiException.of(ErrorCode.VALIDATION_ERROR, "Razorpay secret is not configured", Map.of());
        }
        if (signature == null || signature.isEmpty()) {
            throw ApiException.of(ErrorCode.AUTHENTICATION_ERROR, "Missing Razorpay signature", Map.of());
        }
        byte[] computed;
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            computed = HexFormat.of()
                    .formatHex(mac.doFinal((rawBody == null ? "" : rawBody).getBytes(StandardCharsets.UTF_8)))
                    .getBytes(StandardCharsets.UTF_8);
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
        byte[] received = signature.getBytes(StandardCharsets.UTF_8);
        return computed.length == received.length && MessageDigest.isEqual(computed, received);
    }

    /** {@code applyWebhook(rawBody, signature, payload)}: the message for the reply, or null once applied. */
    public @Nullable String apply(@Nullable String rawBody, @Nullable String signature, Map<String, Object> payload) {
        String outcome = "error";
        try {
            String message = reconcile(rawBody, signature, payload);
            outcome = message == null ? "processed" : "ignored";
            return message;
        } catch (ApiException e) {
            outcome = e.code() == ErrorCode.AUTHENTICATION_ERROR ? "rejected_signature" : "error";
            throw e;
        } finally {
            metrics.paymentWebhook(payload.get("event"), outcome);
        }
    }

    private @Nullable String reconcile(
            @Nullable String rawBody, @Nullable String signature, Map<String, Object> payload) {
        if (!signatureValid(rawBody, signature)) {
            throw ApiException.of(ErrorCode.AUTHENTICATION_ERROR, "Invalid Razorpay webhook signature", Map.of());
        }
        Object event = at(payload, "event");
        Object entityAt = at(at(at(payload, "payload"), "payment"), "entity");
        Object orderId = at(entityAt, "order_id");
        if (!"payment.captured".equals(event) && !"payment.failed".equals(event)) {
            log.info("Webhook event ignored");
            return IGNORED;
        }
        if (Js.isUndefined(orderId) || !JsValues.truthy(orderId)) {
            log.warn("Webhook carried no order id");
            return NO_MATCH;
        }
        Map<?, ?> payment = (Map<?, ?>) entityAt; // it held the order id
        boolean captured = event.equals("payment.captured");
        TeamPayments.Loaded entry = teams.byOrder(orderId);
        if (entry == null) {
            // Not a team's order: perhaps the Super Admin adding one player.
            if (captured && (players.completePayment(payment) || recordUnmatched(payment, orderId))) {
                return null;
            }
            log.warn("No matching order found for webhook");
            return NO_MATCH;
        }
        // Any failure below is thrown: Razorpay redelivers until it gets a 200, and every step is safe to repeat.
        String problem = null;
        if (captured) {
            problem = applyCaptured(entry, payment, orderId);
        } else {
            teams.markPaymentFailed(entry);
        }
        Map<?, ?> registration = entry.registration();
        Map<String, Object> tx = new LinkedHashMap<>();
        tx.put("source", "coach");
        tx.put("type", problem == null ? "team_submission" : "other");
        tx.put("competition", entry.competition().get("_id"));
        tx.put("team", registration.get("team"));
        tx.put("coach", registration.get("coach"));
        Object recordedBy = Objects.requireNonNull(TeamPayments.order(registration, orderId))
                .get("recordedBy");
        if (recordedBy != null) {
            tx.put("recordedBy", recordedBy);
        }
        tx.put("amount", TeamPayments.bson(Js.toNumber(at(payment, "amount")) / 100)); // Razorpay reports paise
        tx.put("paymentStatus", captured ? "completed" : "failed");
        tx.put(
                "description",
                problem == null
                        ? "Razorpay " + event + " reconciled from webhook"
                        : "Needs review: money received but not used for the entry — " + problem);
        tx.put("metadata", metadata(event, orderId, payment, problem != null));
        teams.recordPayment(tx);
        if (problem == null) {
            log.info("Razorpay webhook reconciled (event={})", event);
        } else {
            log.error("Razorpay payment needs review (event={}): {}", event, problem);
        }
        return null;
    }

    /**
     * {@code recordUnmatchedPayment}: money for a team order no entry holds any more (the coach withdrew while paying,
     * and the saved orders went with the entry), recorded for review from the notes we wrote on Razorpay's order. False
     * when the order is not for a team at a meet here.
     */
    private boolean recordUnmatched(Map<?, ?> payment, Object orderId) {
        Object notes = gateway.fetchOrder(JsValues.string(orderId)).get("notes");
        for (String key : List.of("competitionId", "coachId", "teamId")) {
            if (!(at(notes, key) instanceof String id && OBJECT_ID.matcher(id).matches())) {
                return false;
            }
        }
        if (teams.meet(at(notes, "competitionId")) == null) {
            return false;
        }
        Map<String, Object> tx = new LinkedHashMap<>();
        tx.put("source", "coach");
        tx.put("type", "other");
        tx.put("competition", at(notes, "competitionId"));
        tx.put("team", at(notes, "teamId"));
        tx.put("coach", at(notes, "coachId"));
        if (JsValues.truthy(JsValues.get(notes, "recordedBy"))) {
            tx.put("recordedBy", at(notes, "recordedBy"));
        }
        tx.put("amount", TeamPayments.bson(Js.toNumber(at(payment, "amount")) / 100));
        tx.put("paymentStatus", "completed");
        tx.put("description", "Needs review: money received but the team is no longer entered");
        tx.put("metadata", metadata("payment.captured", orderId, payment, true));
        teams.recordPayment(tx);
        log.error("Razorpay payment needs review: the team is no longer entered");
        return true;
    }

    private Map<String, Object> metadata(Object event, Object orderId, Map<?, ?> payment, boolean needsReview) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("razorpay_event", event);
        metadata.put("razorpay_order_id", orderId);
        Object paymentId = at(payment, "id");
        if (!Js.isUndefined(paymentId)) {
            metadata.put("razorpay_payment_id", jsBson(paymentId)); // undefined is dropped when stored
        }
        metadata.put("reconciledAt", new Date(clock.millis()));
        if (needsReview) {
            metadata.put("needsReview", true);
        }
        return metadata;
    }

    /**
     * {@code applyCapturedPayment}: the team submitted as the coach's browser would have; why the money could not be
     * used (a second payment, or an amount the squad does not owe), or null when all is well.
     */
    private @Nullable String applyCaptured(TeamPayments.Loaded entry, Map<?, ?> payment, Object orderId) {
        // Already applied. Checked by payment, not by isSubmitted: a redelivery must not submit again a team the
        // Super Admin has since reopened.
        Object paymentId = at(payment, "id");
        if (Objects.equals(at(entry.registration(), "paymentId"), paymentId)
                || teams.recordedPayment(Js.isUndefined(paymentId) ? null : jsBson(paymentId)) != null) {
            return null;
        }
        if (JsValues.truthy(entry.registration().get("isSubmitted"))) {
            return "the team was already submitted";
        }
        try {
            teams.completeTeamEntry(entry, payment, orderId, Map.of());
            return null;
        } catch (ApiException e) {
            if (e.code() == ErrorCode.VALIDATION_ERROR) {
                return e.getMessage();
            }
            throw e;
        }
    }

    /** A parsed JSON value as js-bson writes it into a Mixed path: whole numbers as int32, all the way down. */
    private static @Nullable Object jsBson(@Nullable Object v) {
        if (v instanceof Number n) {
            return TeamPayments.bson(n);
        }
        if (v instanceof Map<?, ?> m) {
            Map<String, @Nullable Object> out = new LinkedHashMap<>();
            m.forEach((k, x) -> out.put(String.valueOf(k), jsBson(x)));
            return out;
        }
        if (v instanceof List<?> l) {
            return l.stream().map(PaymentWebhooks::jsBson).toList();
        }
        return v;
    }

    /** {@code value?.[key]}: undefined when the value is not an object or has no such key. */
    private static Object at(@Nullable Object value, String key) {
        return value instanceof Map<?, ?> m && m.containsKey(key) ? m.get(key) : Js.UNDEFINED;
    }
}
