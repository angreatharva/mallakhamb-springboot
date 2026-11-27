package com.mallakhamb.platform.security.csrf;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.util.Base64;
import java.util.HexFormat;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.jspecify.annotations.Nullable;

/**
 * Node's CSRF tokens (middleware/csrf.middleware.js): {@code <64 hex nonce>.<expiry ms, base 36>.<HMAC-SHA256,
 * base64url>}, signed with a key derived from JWT_SECRET ({@code HMAC(JWT_SECRET, "mallakhamb-csrf-v1")}), valid for
 * 24 hours. The same secret makes a token Node issued valid on Java and the other way round.
 */
public final class CsrfTokens {

    public static final long TTL_MS = 24L * 60 * 60 * 1000;
    private static final int TOKEN_BYTES = 32;
    private static final Pattern NONCE = Pattern.compile("^[0-9a-f]{64}$");

    private final byte[] signingKey;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    public CsrfTokens(String jwtSecret, Clock clock) {
        this.signingKey = hmac(jwtSecret.getBytes(StandardCharsets.UTF_8), "mallakhamb-csrf-v1");
        this.clock = clock;
    }

    private static byte[] hmac(byte[] key, String data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private String sign(String payload) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(hmac(signingKey, payload));
    }

    /** {@code generateCsrfToken()}. */
    public String generate() {
        byte[] nonce = new byte[TOKEN_BYTES];
        random.nextBytes(nonce);
        String payload = HexFormat.of().formatHex(nonce) + "." + Long.toString(clock.millis() + TTL_MS, 36);
        return payload + "." + sign(payload);
    }

    /** {@code verifySignedToken(token)}. */
    public boolean verifySigned(@Nullable String token) {
        if (token == null) {
            return false;
        }
        String[] parts = token.split("\\.", -1);
        if (parts.length != 3 || !NONCE.matcher(parts[0]).matches()) {
            return false;
        }
        double expiresAt = parseInt36(parts[1]);
        if (Double.isNaN(expiresAt) || Double.isInfinite(expiresAt) || expiresAt <= clock.millis()) {
            return false;
        }
        return safeCompare(parts[2], sign(parts[0] + "." + parts[1]));
    }

    /**
     * {@code safeCompare}: equal JS lengths, then {@code crypto.timingSafeEqual} on the UTF-8 bytes, which throws
     * when those lengths differ (a 500 in Node, so here too).
     */
    public static boolean safeCompare(@Nullable Object a, @Nullable Object b) {
        if (!(a instanceof String x) || !(b instanceof String y)) {
            return false;
        }
        if (x.length() != y.length()) {
            return false;
        }
        byte[] bx = x.getBytes(StandardCharsets.UTF_8);
        byte[] by = y.getBytes(StandardCharsets.UTF_8);
        if (bx.length != by.length) {
            throw new IllegalStateException("Input buffers must have the same byte length");
        }
        return MessageDigest.isEqual(bx, by);
    }

    /** JS {@code parseInt(s, 36)}: whitespace, a sign, then the longest run of base-36 digits; NaN if none. */
    static double parseInt36(String s) {
        int i = 0;
        while (i < s.length() && isJsSpace(s.charAt(i))) {
            i++;
        }
        boolean negative = false;
        if (i < s.length() && (s.charAt(i) == '+' || s.charAt(i) == '-')) {
            negative = s.charAt(i) == '-';
            i++;
        }
        double value = 0;
        int start = i;
        while (i < s.length()) {
            int d = Character.digit(s.charAt(i), 36);
            if (d < 0 || s.charAt(i) > 0x7F) {
                break;
            }
            value = value * 36 + d;
            i++;
        }
        if (i == start) {
            return Double.NaN;
        }
        return negative ? -value : value;
    }

    private static boolean isJsSpace(char c) {
        return switch (c) {
            case '\t', '\n', 0x0B, '\f', '\r', ' ', 0xA0, 0x1680, 0x2028, 0x2029, 0x202F, 0x205F, 0x3000, 0xFEFF ->
                true;
            default -> c >= 0x2000 && c <= 0x200A;
        };
    }
}
