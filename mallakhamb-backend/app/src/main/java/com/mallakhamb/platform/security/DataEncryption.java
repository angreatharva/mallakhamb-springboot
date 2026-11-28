package com.mallakhamb.platform.security;

import com.mallakhamb.platform.config.AppProperties;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

/**
 * data-encryption.util.js: secrets that must be read back (a coach's default player password) are encrypted, not
 * hashed. AES-256-GCM under a key derived by HKDF-SHA256 from DATA_ENCRYPTION_KEY (else JWT_SECRET), no salt, info
 * {@code mallakhamb:data-encryption:v1}; stored as {@code v1:<iv>:<tag>:<ciphertext>}, each part base64. Either stack
 * reads what the other wrote.
 */
@Component
public class DataEncryption {

    static final String VERSION = "v1";
    static final String HKDF_INFO = "mallakhamb:data-encryption:v1";
    private static final SecureRandom RANDOM = new SecureRandom();

    private final byte[] key;

    @org.springframework.beans.factory.annotation.Autowired
    public DataEncryption(AppProperties properties) {
        this(properties.security().dataEncryptionKey(), properties.jwt().secret());
    }

    /** {@code keyFrom(config)}: DATA_ENCRYPTION_KEY when set, else JWT_SECRET. */
    DataEncryption(@Nullable String dataEncryptionKey, @Nullable String jwtSecret) {
        String base = dataEncryptionKey != null && !dataEncryptionKey.isEmpty() ? dataEncryptionKey : jwtSecret;
        if (base == null || base.isEmpty()) {
            throw new IllegalStateException(
                    "No key material for data encryption (set DATA_ENCRYPTION_KEY or JWT_SECRET)");
        }
        this.key = hkdfSha256(base.getBytes(StandardCharsets.UTF_8), HKDF_INFO.getBytes(StandardCharsets.UTF_8), 32);
    }

    /** RFC 5869 with an empty salt (HashLen zero bytes), as {@code crypto.hkdfSync('sha256', ikm, <empty>, info, n)}. */
    static byte[] hkdfSha256(byte[] ikm, byte[] info, int length) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(new byte[32], "HmacSHA256"));
            byte[] prk = mac.doFinal(ikm);
            mac.init(new SecretKeySpec(prk, "HmacSHA256"));
            byte[] out = new byte[length];
            byte[] t = new byte[0];
            int done = 0;
            for (int i = 1; done < length; i++) {
                mac.update(t);
                mac.update(info);
                mac.update((byte) i);
                t = mac.doFinal();
                int n = Math.min(t.length, length - done);
                System.arraycopy(t, 0, out, done, n);
                done += n;
            }
            return out;
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** {@code encrypt(plaintext)}: a fresh 12-byte IV each time. */
    public String encrypt(String plaintext) {
        try {
            byte[] iv = new byte[12];
            RANDOM.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, iv));
            byte[] sealed = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            int bodyLength = sealed.length - 16;
            byte[] body = java.util.Arrays.copyOfRange(sealed, 0, bodyLength);
            byte[] tag = java.util.Arrays.copyOfRange(sealed, bodyLength, sealed.length);
            Base64.Encoder b64 = Base64.getEncoder();
            return String.join(":", VERSION, b64.encodeToString(iv), b64.encodeToString(tag), b64.encodeToString(body));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** {@code decrypt(stored)}: the plaintext, or null for anything it cannot read (another key, another format). */
    public @Nullable String decrypt(@Nullable Object stored) {
        if (!(stored instanceof String s) || s.isEmpty()) {
            return null;
        }
        String[] parts = s.split(":", -1);
        if (parts.length < 4 || !VERSION.equals(parts[0]) || parts[1].isEmpty() || parts[2].isEmpty()) {
            return null;
        }
        try {
            Base64.Decoder b64 = Base64.getMimeDecoder(); // lenient, as Buffer.from(_, 'base64') is
            byte[] iv = b64.decode(parts[1]);
            byte[] tag = b64.decode(parts[2]);
            byte[] body = b64.decode(parts[3]);
            if (tag.length != 16 || iv.length == 0) {
                return null;
            }
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, iv));
            byte[] sealed = new byte[body.length + tag.length];
            System.arraycopy(body, 0, sealed, 0, body.length);
            System.arraycopy(tag, 0, sealed, body.length, tag.length);
            return new String(cipher.doFinal(sealed), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            return null;
        }
    }
}
