package com.mallakhamb.modules.payment.application;

import com.mallakhamb.engines.js.Js;
import com.mallakhamb.platform.config.AppProperties;
import com.mallakhamb.platform.error.ApiException;
import com.mallakhamb.platform.error.ErrorCode;
import com.mallakhamb.platform.json.JsStrings;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.metrics.Metrics;
import com.mallakhamb.platform.mongo.MongooseCompat;
import com.mongodb.client.model.FindOneAndUpdateOptions;
import com.mongodb.client.model.ReturnDocument;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.util.Date;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.bson.Document;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Service;

/**
 * payment.service.js: a Razorpay webhook checked against its signature, then a captured or failed payment written to
 * the registration holding that order, and recorded as a transaction.
 */
@Service
public class PaymentWebhooks {

    private static final Logger log = LoggerFactory.getLogger(PaymentWebhooks.class);
    public static final String IGNORED = "Webhook event ignored";
    public static final String NO_MATCH = "No matching order found";

    private final MongoTemplate mongo;
    private final MongooseCompat compat;
    private final AppProperties properties;
    private final Clock clock;
    private final Metrics metrics;
    private volatile boolean warnedKeySecretFallback;

    PaymentWebhooks(
            MongoTemplate mongo, MongooseCompat compat, AppProperties properties, Clock clock, Metrics metrics) {
        this.metrics = metrics;
        this.mongo = mongo;
        this.compat = compat;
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
        Map<?, ?> entity = entityAt instanceof Map<?, ?> m ? m : Map.of();
        Object amountAt = at(entity, "amount");
        double rupees = Js.toNumber(amountAt) / 100;
        boolean hasAmount = Double.isFinite(Js.toNumber(amountAt));
        String status = event.equals("payment.captured") ? "completed" : "failed";
        Object paymentId = at(entity, "id");
        Date now = new Date(clock.millis());
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("paymentStatus", status);
        if (status.equals("completed")) {
            fields.put("paymentGateway", "razorpay");
            if (!Js.isUndefined(paymentId)) {
                fields.put("paymentId", castString(paymentId));
            }
            fields.put("paymentVerifiedAt", now);
            if (hasAmount) {
                fields.put("paymentAmount", TeamPayments.bson(rupees));
            }
        }
        Object order = castString(orderId);
        Document match = applyResult(order, fields, now);
        Map<?, ?> registration = null;
        for (Object rt : match == null ? List.of() : match.getList("registeredTeams", Object.class, List.of())) {
            // Node compares the stored id with the one it was sent, strictly
            if (rt instanceof Map<?, ?> r && java.util.Objects.equals(r.get("paymentOrderId"), orderId)) {
                registration = r;
                break;
            }
        }
        if (match == null || registration == null) {
            log.info("No matching order found for webhook");
            return NO_MATCH;
        }
        Map<String, Object> tx = new LinkedHashMap<>();
        tx.put("source", "coach");
        tx.put("type", "team_submission");
        tx.put("competition", match.get("_id"));
        tx.put("team", registration.get("team"));
        tx.put("coach", registration.get("coach"));
        if (hasAmount) {
            tx.put("amount", TeamPayments.bson(rupees));
        }
        tx.put("paymentStatus", status);
        tx.put("description", "Razorpay " + event + " reconciled from webhook");
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("razorpay_event", event);
        metadata.put("razorpay_order_id", jsBson(orderId));
        if (!Js.isUndefined(paymentId)) {
            metadata.put("razorpay_payment_id", jsBson(paymentId)); // undefined is dropped when stored
        }
        metadata.put("reconciledAt", now);
        tx.put("metadata", metadata);
        try {
            compat.insertOne(mongo.getDb(), "Transaction", tx);
        } catch (RuntimeException e) {
            // the registration is updated; a 5xx would only make Razorpay redeliver an applied event
            log.info("Webhook transaction not recorded: {}", e.getClass().getSimpleName());
        }
        log.info("Razorpay webhook reconciled");
        return null;
    }

    /**
     * CompetitionRepository {@code applyPaymentWebhookResult}: one {@code findOneAndUpdate} by order id, the
     * registration matched by an array filter, the meet's id and registrations after the write.
     */
    private @Nullable Document applyResult(Object orderId, Map<String, Object> fields, Date now) {
        Document set = new Document();
        fields.forEach((k, v) -> set.put("registeredTeams.$[registration]." + k, v));
        set.put("updatedAt", now);
        return mongo.getDb()
                .getCollection("competitions")
                .findOneAndUpdate(
                        new Document("registeredTeams.paymentOrderId", orderId)
                                .append("isDeleted", new Document("$ne", true)),
                        new Document("$set", set),
                        new FindOneAndUpdateOptions()
                                .arrayFilters(List.of(new Document("registration.paymentOrderId", orderId)))
                                .returnDocument(ReturnDocument.AFTER)
                                .projection(new Document("_id", 1).append("registeredTeams", 1)));
    }

    /** Mongoose's String cast of a {@code trim: true} path: a string trimmed, a number or boolean as JS writes it. */
    private static Object castString(Object v) {
        if (v instanceof String s) {
            return JsStrings.trim(s);
        }
        if (v instanceof Number || v instanceof Boolean) {
            return JsValues.string(v);
        }
        return v;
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
