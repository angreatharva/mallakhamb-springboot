package com.mallakhamb.platform.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HexFormat;
import org.junit.jupiter.api.Test;

/**
 * data-encryption.util.js's format. Reading Node's own ciphertext is held by {@code contract/coachteam.json} (a seed
 * Node encrypted, read back through the route); here: HKDF against RFC 5869, the round trip, and what reads as null.
 */
class DataEncryptionTest {

    @Test
    void hkdfMatchesRfc5869WithAnEmptySalt() {
        // RFC 5869 test case 3: IKM 22 x 0x0b, no salt, no info, L 42
        byte[] ikm = new byte[22];
        java.util.Arrays.fill(ikm, (byte) 0x0b);
        assertThat(HexFormat.of().formatHex(DataEncryption.hkdfSha256(ikm, new byte[0], 42)))
                .isEqualTo("8da4e775a563c18f715f802a063c5a31b8a11f5c5ee1879ec3454e5f3c738d2d" + "9d201395faa4b61a96c8");
    }

    @Test
    void whatItEncryptsItReadsBackAndEachEncryptionDiffers() {
        DataEncryption e = new DataEncryption("", "a-jwt-secret");
        String one = e.encrypt("Team-Pass-1");
        String two = e.encrypt("Team-Pass-1");
        assertThat(one).startsWith("v1:").isNotEqualTo(two);
        assertThat(e.decrypt(one)).isEqualTo("Team-Pass-1");
        assertThat(e.decrypt(two)).isEqualTo("Team-Pass-1");
    }

    @Test
    void anotherKeyAnotherFormatOrATamperedValueReadsAsNull() {
        DataEncryption e = new DataEncryption("", "a-jwt-secret");
        String stored = e.encrypt("secret");
        assertThat(new DataEncryption("rotated", "a-jwt-secret").decrypt(stored))
                .isNull();
        assertThat(e.decrypt("enc:secret")).isNull();
        assertThat(e.decrypt("v2:" + stored.substring(3))).isNull();
        assertThat(e.decrypt(null)).isNull();
        assertThat(e.decrypt(42)).isNull();
        String[] parts = stored.split(":");
        byte[] body = java.util.Base64.getDecoder().decode(parts[3]);
        body[0] ^= 1;
        String tampered = String.join(
                ":", parts[0], parts[1], parts[2], java.util.Base64.getEncoder().encodeToString(body));
        assertThat(e.decrypt(tampered)).isNull();
    }
}
