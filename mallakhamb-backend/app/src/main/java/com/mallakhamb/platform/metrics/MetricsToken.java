package com.mallakhamb.platform.metrics;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.List;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** metrics-auth.middleware.js: the credential an {@code Authorization} header presents, checked in constant time. */
public final class MetricsToken {

    private static final Pattern SPACES = Pattern.compile("[\\s\\u00a0]+");

    private MetricsToken() {}

    /** A Bearer value, or the password of a Basic pair; null when there is none. */
    static @Nullable String presented(@Nullable String header) {
        if (header == null) {
            return null;
        }
        String[] parts = SPACES.split(header.strip(), 2);
        if (parts.length < 2) {
            return null;
        }
        // rest.join(' '): every run of spaces becomes one
        String value = SPACES.matcher(parts[1]).replaceAll(" ");
        if ("bearer".equalsIgnoreCase(parts[0])) {
            return value;
        }
        if (!"basic".equalsIgnoreCase(parts[0])) {
            return null;
        }
        try {
            String decoded = new String(Base64.getMimeDecoder().decode(value), StandardCharsets.UTF_8);
            int colon = decoded.indexOf(':');
            return colon < 0 ? null : decoded.substring(colon + 1);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /**
     * {@code hasMetricsToken}: does the header carry one of the tokens? Every token is compared, on SHA-256 digests, so
     * neither a token's length nor its place in the list shows.
     */
    public static boolean matches(@Nullable String authorization, List<String> tokens) {
        String presented = presented(authorization);
        if (presented == null || presented.isEmpty()) {
            return false;
        }
        byte[] candidate = sha256(presented);
        boolean ok = false;
        for (String token : tokens) {
            if (!token.isEmpty()) {
                ok |= MessageDigest.isEqual(candidate, sha256(token));
            }
        }
        return ok;
    }

    private static byte[] sha256(String value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
