package com.mallakhamb.modules.payment.application;

import com.mallakhamb.platform.config.AppProperties;
import com.mallakhamb.platform.error.ApiException;
import com.mallakhamb.platform.error.ErrorCode;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * services/payment/razorpay.gateway.js: the Razorpay REST calls the Node SDK makes ({@code orders.create},
 * {@code payments.fetch}, {@code payments.capture}, {@code orders.fetch}; Basic auth with the key id and secret) and the checkout signature.
 * {@code mallakhamb.razorpay.host} exists only so a test can point it at a local fake.
 */
@Component
public class RazorpayGateway {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Duration TIMEOUT = Duration.ofSeconds(30);
    private static final String CONFIG_ERROR = "Payment verification failed: Configuration error";

    private final AppProperties properties;
    private final String host;
    private final HttpClient http =
            HttpClient.newBuilder().connectTimeout(TIMEOUT).build();

    RazorpayGateway(
            AppProperties properties, @Value("${mallakhamb.razorpay.host:https://api.razorpay.com}") String host) {
        this.properties = properties;
        this.host = host;
    }

    /** The SDK's rejection, {@code { statusCode, error }}: Razorpay answered, and said no. */
    public static final class Refused extends RuntimeException {
        private final @Nullable Object description;

        Refused(int status, @Nullable Object description) {
            super("Razorpay answered " + status);
            this.description = description;
        }

        public @Nullable Object description() {
            return description;
        }
    }

    /** {@code razorpay.orders.create(data)}: credentials checked first ({@code razorpayClient}). */
    public Map<String, Object> createOrder(Map<String, Object> data) {
        return post("/v1/orders", auth("Razorpay credentials are not configured"), data);
    }

    /**
     * {@code ensureCaptured(config, payment)}: an authorized payment taken, so that only money we hold pays for
     * anything (uncaptured, Razorpay gives it back). Razorpay may capture it first and refuse ours, so a refusal is
     * checked against the payment itself.
     */
    public Map<String, Object> ensureCaptured(Map<String, Object> payment) {
        if ("captured".equals(payment.get("status"))) {
            return payment;
        }
        String auth = auth(CONFIG_ERROR);
        String id = String.valueOf(payment.get("id"));
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("amount", payment.get("amount"));
        data.put("currency", "INR");
        Map<String, Object> latest;
        try {
            latest = post("/v1/payments/" + URLEncoder.encode(id, StandardCharsets.UTF_8) + "/capture", auth, data);
        } catch (RuntimeException e) {
            latest = fetchPayment(id);
        }
        if (!"captured".equals(latest.get("status"))) {
            throw invalid("Your payment is not confirmed yet. Please do not pay again. If the entry does not show as"
                    + " paid in a few minutes, contact support.");
        }
        return latest;
    }

    private Map<String, Object> post(String path, String auth, Map<String, Object> data) {
        return call(HttpRequest.newBuilder(URI.create(host + path))
                .header("Authorization", auth)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(data)))
                .timeout(TIMEOUT)
                .build());
    }

    /** {@code fetchPaymentDetails(config, paymentId)}: any failure is one ValidationError. */
    public Map<String, Object> fetchPayment(String paymentId) {
        return fetch("/v1/payments/", paymentId, "Payment verification failed: Unable to verify payment status");
    }

    /** {@code fetchOrder(config, orderId)}. */
    public Map<String, Object> fetchOrder(String orderId) {
        return fetch("/v1/orders/", orderId, "Payment verification failed: Unable to verify the order");
    }

    private Map<String, Object> fetch(String path, String id, String failure) {
        String auth = auth(CONFIG_ERROR);
        try {
            return call(HttpRequest.newBuilder(URI.create(host + path + URLEncoder.encode(id, StandardCharsets.UTF_8)))
                    .header("Authorization", auth)
                    .GET()
                    .timeout(TIMEOUT)
                    .build());
        } catch (RuntimeException e) {
            throw invalid(failure);
        }
    }

    /** {@code verifyPaymentSignature}: HMAC-SHA256 of {@code order|payment} in hex, compared in constant time. */
    public boolean signatureValid(String orderId, String paymentId, @Nullable String signature) {
        String secret = properties.razorpay().keySecret();
        if (secret.isEmpty()) {
            throw invalid(CONFIG_ERROR);
        }
        byte[] expected;
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            expected = HexFormat.of()
                    .formatHex(mac.doFinal((orderId + "|" + paymentId).getBytes(StandardCharsets.UTF_8)))
                    .getBytes(StandardCharsets.UTF_8);
        } catch (NoSuchAlgorithmException | InvalidKeyException e) {
            throw new IllegalStateException(e);
        }
        byte[] received = (signature == null ? "" : signature).getBytes(StandardCharsets.UTF_8);
        return expected.length == received.length && MessageDigest.isEqual(expected, received);
    }

    /** {@code razorpayCredentials(config, message)}: both the key id and the secret, else a ValidationError. */
    private String auth(String message) {
        AppProperties.Razorpay r = properties.razorpay();
        if (r.keyId().isEmpty() || r.keySecret().isEmpty()) {
            throw invalid(message);
        }
        return "Basic "
                + Base64.getEncoder()
                        .encodeToString((r.keyId() + ":" + r.keySecret()).getBytes(StandardCharsets.UTF_8));
    }

    private Map<String, Object> call(HttpRequest request) {
        HttpResponse<String> response;
        try {
            response = http.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (java.io.IOException e) {
            throw new IllegalStateException("Razorpay could not be reached", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted calling Razorpay", e);
        }
        Map<String, Object> body = JSON.readValue(response.body(), new TypeReference<Map<String, Object>>() {});
        if (response.statusCode() / 100 != 2) {
            Object error = body.get("error");
            throw new Refused(response.statusCode(), error instanceof Map<?, ?> m ? m.get("description") : null);
        }
        return body;
    }

    private static ApiException invalid(String message) {
        return ApiException.of(ErrorCode.VALIDATION_ERROR, message, Map.of());
    }
}
