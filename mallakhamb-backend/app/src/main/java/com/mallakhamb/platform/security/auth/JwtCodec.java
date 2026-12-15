package com.mallakhamb.platform.security.auth;

import com.mallakhamb.platform.json.JsJson;
import com.mallakhamb.platform.web.body.V8Json;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.jspecify.annotations.Nullable;

/**
 * HS256 JWTs as {@code jsonwebtoken} 9.0.3 (over {@code jws} 4.0.1) signs and verifies them, with
 * {@code algorithms: ['HS256']}: the header is {@code {"alg":"HS256","typ":"JWT"}}, the payload is the claims'
 * {@code JSON.stringify} in their order, and verification makes the same checks in the same order (parts, decode,
 * signature presence, algorithm, signature, {@code nbf}, {@code exp}), failing with the same error class. Node's
 * TokenService only tells those classes apart, so that is what {@link Failure} carries.
 */
public final class JwtCodec {

    /** jsonwebtoken's error classes; anything else thrown on the way (a SyntaxError) is {@link #OTHER}. */
    public enum Kind {
        JSON_WEB_TOKEN,
        TOKEN_EXPIRED,
        NOT_BEFORE,
        OTHER
    }

    /** A failed {@code jwt.verify}. */
    public static final class Failure extends Exception {
        private static final long serialVersionUID = 1L;
        private final Kind kind;

        Failure(Kind kind, String message) {
            super(message, null, false, false);
            this.kind = kind;
        }

        public Kind kind() {
            return kind;
        }
    }

    private static final Pattern JWS = Pattern.compile("^[a-zA-Z0-9\\-_]+?\\.[a-zA-Z0-9\\-_]+?\\.([a-zA-Z0-9\\-_]+)?$");
    private static final String HEADER = "{\"alg\":\"HS256\",\"typ\":\"JWT\"}";

    private final byte[] secret;

    public JwtCodec(String secret) {
        this.secret = secret.getBytes(StandardCharsets.UTF_8);
    }

    /** {@code jws.sign} of a payload already in its final claim order. */
    public String sign(Map<String, ?> payload) {
        String input = b64url(HEADER.getBytes(StandardCharsets.UTF_8)) + "."
                + b64url(JsJson.stringify(payload).getBytes(StandardCharsets.UTF_8));
        return input + "." + b64url(hmac(input));
    }

    private byte[] hmac(String input) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            return mac.doFinal(input.getBytes(StandardCharsets.UTF_8));
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String b64url(byte[] b) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    /**
     * {@code jwt.verify(token, secret, { algorithms: ['HS256'] })} at {@code nowSeconds}; returns the payload as
     * JavaScript has it (usually a {@link V8Json.JsObject}; a string or array when the token says so).
     */
    public @Nullable Object verify(@Nullable Object token, long nowSeconds) throws Failure {
        if (token == null || "".equals(token) || Boolean.FALSE.equals(token)) {
            throw new Failure(Kind.JSON_WEB_TOKEN, "jwt must be provided");
        }
        if (!(token instanceof String jwt)) {
            throw new Failure(Kind.JSON_WEB_TOKEN, "jwt must be a string");
        }
        String[] parts = jwt.split("\\.", -1);
        if (parts.length != 3) {
            throw new Failure(Kind.JSON_WEB_TOKEN, "jwt malformed");
        }
        // jws.decode: the shape, then a truthy JSON header
        Object header = null;
        if (JWS.matcher(jwt).matches()) {
            header = safeJson(latin1(nodeBase64(parts[0])));
        }
        if (!truthy(header)) {
            throw new Failure(Kind.JSON_WEB_TOKEN, "invalid token");
        }
        String payloadText = new String(nodeBase64(parts[1]), StandardCharsets.UTF_8);
        Object payload = payloadText;
        if (header instanceof Map<?, ?> h && "JWT".equals(h.get("typ"))) {
            try {
                payload = V8Json.parse(payloadText); // jws: JSON.parse, which throws out of verify
            } catch (V8Json.SyntaxError e) {
                throw new Failure(Kind.OTHER, e.getMessage() == null ? "SyntaxError" : e.getMessage());
            }
        }
        if (payload instanceof String s) { // jsonwebtoken decode: an object if it parses to one
            try {
                Object parsed = V8Json.parse(s);
                if (parsed instanceof Map || parsed instanceof List) {
                    payload = parsed;
                }
            } catch (V8Json.SyntaxError e) {
                // stays a string
            }
        }
        if (parts[2].strip().isEmpty()) {
            throw new Failure(Kind.JSON_WEB_TOKEN, "jwt signature is required");
        }
        Object alg = header instanceof Map<?, ?> h ? h.get("alg") : null;
        if (!"HS256".equals(alg)) {
            throw new Failure(Kind.JSON_WEB_TOKEN, "invalid algorithm");
        }
        // jwa compares in constant time (buffer-equal-constant-time), on the signature text as sent
        if (!java.security.MessageDigest.isEqual(
                parts[2].getBytes(StandardCharsets.UTF_8),
                b64url(hmac(parts[0] + "." + parts[1])).getBytes(StandardCharsets.UTF_8))) {
            throw new Failure(Kind.JSON_WEB_TOKEN, "invalid signature");
        }
        if (payload == null) {
            throw new Failure(Kind.OTHER, "Cannot read properties of null (reading 'nbf')");
        }
        if (payload instanceof Map<?, ?> claims) {
            if (claims.containsKey("nbf")) {
                if (!(claims.get("nbf") instanceof Double nbf)) {
                    throw new Failure(Kind.JSON_WEB_TOKEN, "invalid nbf value");
                }
                if (nbf > nowSeconds) {
                    throw new Failure(Kind.NOT_BEFORE, "jwt not active");
                }
            }
            if (claims.containsKey("exp")) {
                if (!(claims.get("exp") instanceof Double exp)) {
                    throw new Failure(Kind.JSON_WEB_TOKEN, "invalid exp value");
                }
                if (nowSeconds >= exp) {
                    throw new Failure(Kind.TOKEN_EXPIRED, "jwt expired");
                }
            }
        }
        return payload;
    }

    /** jws's {@code safeJsonParse}: undefined (null here) when it does not parse. */
    private static @Nullable Object safeJson(String text) {
        try {
            Object v = V8Json.parse(text);
            return v == null ? NULL : v;
        } catch (V8Json.SyntaxError e) {
            return null;
        }
    }

    /** JSON {@code null} as a header: parsed, but falsy. */
    private static final Object NULL = new Object();

    private static boolean truthy(@Nullable Object v) {
        if (v == null || v == NULL || Boolean.FALSE.equals(v) || "".equals(v)) {
            return false;
        }
        return !(v instanceof Double d) || (d != 0 && !d.isNaN());
    }

    private static String latin1(byte[] b) {
        return new String(b, StandardCharsets.ISO_8859_1);
    }

    /** {@code Buffer.from(s, 'base64')} over base64url characters (the JWS pattern allows no others). */
    static byte[] nodeBase64(String s) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int acc = 0;
        int bits = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            int v;
            if (c >= 'A' && c <= 'Z') {
                v = c - 'A';
            } else if (c >= 'a' && c <= 'z') {
                v = c - 'a' + 26;
            } else if (c >= '0' && c <= '9') {
                v = c - '0' + 52;
            } else if (c == '+' || c == '-') {
                v = 62;
            } else if (c == '/' || c == '_') {
                v = 63;
            } else if (c == '=') {
                break;
            } else {
                continue;
            }
            acc = (acc << 6) | v;
            bits += 6;
            if (bits >= 8) {
                bits -= 8;
                out.write((acc >> bits) & 0xFF);
            }
        }
        return out.toByteArray();
    }

    /** Claims in insertion order, for building payloads. */
    public static Map<String, Object> claims() {
        return new LinkedHashMap<>();
    }
}
