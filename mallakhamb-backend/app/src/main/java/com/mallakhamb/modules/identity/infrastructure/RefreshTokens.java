package com.mallakhamb.modules.identity.infrastructure;

import com.mallakhamb.platform.mongo.MongooseCompat;
import java.security.SecureRandom;
import java.time.Clock;
import java.util.Date;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Component;

/**
 * The refresh-token store (token.service.js, refresh-token.repository.js): a new token is 40 random bytes in hex,
 * stored only as its SHA-256 hex, in a family (a new UUID for a new sign-in), with the competition the session is
 * scoped to and when the person signed in. Written through MongooseCompat (contract:mongoose, K60).
 */
@Component
public class RefreshTokens {

    /** REFRESH_TOKEN_DAYS. */
    static final long LIFETIME_MS = 7L * 24 * 60 * 60 * 1000;

    private final MongoTemplate mongo;
    private final MongooseCompat compat;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    public RefreshTokens(MongoTemplate mongo, MongooseCompat compat, Clock clock) {
        this.mongo = mongo;
        this.compat = compat;
        this.clock = clock;
    }

    /** A new token, and the family it belongs to. */
    public record Issued(String token, String family) {}

    /**
     * {@code generateRefreshToken(userId, userType, family, competitionId, authTime)}: stores the record and returns
     * the raw token (never stored).
     */
    public Issued generate(
            String userId,
            String userType,
            @Nullable String family,
            @Nullable String competitionId,
            @Nullable Date authTime) {
        byte[] bytes = new byte[40];
        random.nextBytes(bytes);
        String raw = HexFormat.of().formatHex(bytes);
        String tokenFamily =
                family != null && !family.isEmpty() ? family : UUID.randomUUID().toString();
        long now = clock.millis();
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("tokenHash", hash(raw));
        doc.put("userId", userId);
        doc.put("userType", userType);
        doc.put("family", tokenFamily);
        doc.put("expiresAt", new Date(now + LIFETIME_MS));
        doc.put("competitionId", competitionId != null && !competitionId.isEmpty() ? competitionId : null);
        doc.put("authTime", authTime != null ? authTime : new Date(now));
        compat.insertOne(mongo.getDb(), "RefreshToken", doc);
        return new Issued(raw, tokenFamily);
    }

    /** {@code refreshTokenRepository.findByHash(tokenHash)}: the record in whatever state it is in, or null. */
    public org.bson.@Nullable Document findByHash(String tokenHash) {
        return compat.findOne(mongo.getDb(), "RefreshToken", Map.of("tokenHash", tokenHash), null);
    }

    /** {@code markUsed(tokenHash)}. */
    public void markUsed(String tokenHash) {
        compat.updateOne(
                mongo.getDb(),
                "RefreshToken",
                Map.of("tokenHash", tokenHash),
                Map.of("$set", Map.of("isUsed", true)),
                false);
    }

    /** {@code RefreshToken.revokeFamily(family)}: every token of the family revoked. */
    public void revokeFamily(@Nullable Object family) {
        Map<String, Object> filter = new LinkedHashMap<>();
        filter.put("family", family);
        compat.updateMany(mongo.getDb(), "RefreshToken", filter, Map.of("$set", Map.of("isRevoked", true)));
    }

    /** {@code RefreshToken.revokeAllForUser(userId)}: the user's tokens not yet revoked, revoked. */
    public void revokeAllForUser(Object userId) {
        Map<String, Object> filter = new LinkedHashMap<>();
        filter.put("userId", userId);
        filter.put("isRevoked", false);
        compat.updateMany(mongo.getDb(), "RefreshToken", filter, Map.of("$set", Map.of("isRevoked", true)));
    }

    /** {@code _hashToken(raw)}: SHA-256, lower-case hex. */
    public static String hash(String raw) {
        try {
            return HexFormat.of()
                    .formatHex(java.security.MessageDigest.getInstance("SHA-256")
                            .digest(raw.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
