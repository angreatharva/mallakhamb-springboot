package com.mallakhamb.modules.identity.domain;

import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import org.jspecify.annotations.Nullable;
import org.springframework.security.crypto.bcrypt.BCrypt;

/**
 * Node's password check: {@code bcrypt.compare(password, hash)} from bcryptjs 2.4.3, with any error counted as a
 * mismatch as {@code AuthenticationService.verifyPassword} does. Held to {@code contract/identity.json}.
 *
 * <p>bcryptjs's own front end is ported here (argument types, the 60-character rule, the salt checks, and its UTF-16 to
 * UTF-8 loop, which pairs any two surrogates and writes an unpaired one as three bytes); the Blowfish rounds are Spring
 * Security's {@link BCrypt}. One deliberate difference (F39, K62): on an unpaired surrogate bcryptjs loops until memory
 * runs out, blocking Node for seconds and then failing (Node then says "wrong password") or dying at the heap limit.
 * This class says "wrong password" at once.
 */
public final class BcryptJs {

    /**
     * login-security.util.js's DUMMY_PASSWORD_HASH (cost 12): what an unknown account is compared against, so its
     * answer takes as long as a real one (LOW-4).
     */
    public static final String DUMMY_PASSWORD_HASH = "$2a$12$xkzf6jGVSx6.qXQ/GXY93OiYAmFAjB7Q9ph2ciDNL8cuW.PNc94Mi";

    private static final String SALT_ALPHABET = "./ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789";

    private BcryptJs() {}

    /** {@code verifyPassword(user, password)}: true only when bcryptjs would say the password matches. */
    public static boolean matches(@Nullable Object password, @Nullable Object hash) {
        if (!(password instanceof String s) || !(hash instanceof String h)) {
            return false; // bcryptjs: "Illegal arguments"
        }
        if (h.length() != 60 || !saltIsValid(h)) {
            return false; // wrong length: false; a bad salt: an error
        }
        byte[] bytes = utf8(s + "\0");
        if (bytes == null) {
            return false; // F39: bcryptjs would never return
        }
        try {
            // without the NUL: BCrypt appends it for the 'a', 'b' and 'y' revisions
            return BCrypt.checkpw(Arrays.copyOf(bytes, bytes.length - 1), h);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /**
     * {@code bcrypt.compare(password, hash)} itself, errors and all, for a caller that does not catch them
     * (judge.service.js loginJudge: Node answers 500): non-string arguments and a malformed salt throw; a hash that is
     * not 60 characters is a mismatch. F39 aside (no match, at once), as {@link #matches}.
     */
    public static boolean compare(@Nullable Object password, @Nullable Object hash) {
        if (!(password instanceof String) || !(hash instanceof String h)) {
            throw new IllegalArgumentException("Illegal arguments: " + typeOf(password) + ", " + typeOf(hash));
        }
        if (h.length() != 60) {
            return false;
        }
        if (!saltIsValid(h)) {
            throw new IllegalArgumentException("Invalid salt");
        }
        return matches(password, h);
    }

    /**
     * {@code equalizeFailedLoginTiming(password)}: {@code bcrypt.compare(password || '', DUMMY_PASSWORD_HASH)}. A
     * truthy password that is not a string makes bcryptjs throw, which Node does not catch here; so does this.
     */
    public static void equalizeFailedLoginTiming(@Nullable Object password) {
        Object p = falsy(password) ? "" : password;
        if (!(p instanceof String)) {
            throw new IllegalArgumentException("Illegal arguments: " + typeOf(p) + ", string");
        }
        matches(p, DUMMY_PASSWORD_HASH); // only the time it takes matters
    }

    /** {@code hash.substr(0, 29)} as bcryptjs's {@code _hash} checks it: {@code $2a$}, {@code $2b$} or {@code $2y$}, rounds 04-31, 22 salt characters. */
    private static boolean saltIsValid(String h) {
        if (h.charAt(0) != '$' || h.charAt(1) != '2') {
            return false;
        }
        char minor = h.charAt(2);
        if ((minor != 'a' && minor != 'b' && minor != 'y') || h.charAt(3) != '$') {
            return false; // '$2$' (no revision) is 59 characters long, so never equal to a 60-character hash
        }
        char r1 = h.charAt(4);
        char r2 = h.charAt(5);
        if (r1 < '0' || r1 > '9' || r2 < '0' || r2 > '9' || h.charAt(6) != '$') {
            return false;
        }
        int rounds = (r1 - '0') * 10 + (r2 - '0');
        if (rounds < 4 || rounds > 31) {
            return false;
        }
        for (int i = 7; i < 29; i++) {
            if (SALT_ALPHABET.indexOf(h.charAt(i)) < 0) {
                return false;
            }
        }
        return true;
    }

    /**
     * bcryptjs's {@code stringToBytes}: utfx {@code UTF16toUTF8} then {@code encodeUTF8}, ported loop for loop. Null
     * when the loop would never end: after an unpaired surrogate, {@code c2} keeps the next unit and the loop re-reads
     * it forever once it is not a surrogate.
     */
    static byte @Nullable [] utf8(String str) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int i = 0;
        int n = str.length();
        int c2 = -1; // -1: null
        while (true) {
            int c1;
            boolean fromC2 = c2 >= 0;
            if (fromC2) {
                c1 = c2;
            } else if (i >= n) {
                break;
            } else {
                c1 = str.charAt(i++);
            }
            if (c1 >= 0xD800 && c1 <= 0xDFFF) {
                c2 = i < n ? str.charAt(i++) : -1;
                if (c2 >= 0xDC00 && c2 <= 0xDFFF) {
                    encode((c1 - 0xD800) * 0x400 + c2 - 0xDC00 + 0x10000, out);
                    c2 = -1;
                    continue;
                }
            } else if (fromC2) {
                return null; // c1 == c2, not a surrogate, and c2 is never cleared: bcryptjs loops here forever
            }
            encode(c1, out);
        }
        return out.toByteArray();
    }

    private static void encode(int cp, ByteArrayOutputStream out) {
        if (cp < 0x80) {
            out.write(cp & 0x7F);
        } else if (cp < 0x800) {
            out.write(((cp >> 6) & 0x1F) | 0xC0);
            out.write((cp & 0x3F) | 0x80);
        } else if (cp < 0x10000) {
            out.write(((cp >> 12) & 0x0F) | 0xE0);
            out.write(((cp >> 6) & 0x3F) | 0x80);
            out.write((cp & 0x3F) | 0x80);
        } else {
            out.write(((cp >> 18) & 0x07) | 0xF0);
            out.write(((cp >> 12) & 0x3F) | 0x80);
            out.write(((cp >> 6) & 0x3F) | 0x80);
            out.write((cp & 0x3F) | 0x80);
        }
    }

    private static boolean falsy(@Nullable Object v) {
        return v == null
                || Boolean.FALSE.equals(v)
                || (v instanceof String s && s.isEmpty())
                || (v instanceof Number num && (num.doubleValue() == 0 || Double.isNaN(num.doubleValue())));
    }

    private static String typeOf(@Nullable Object v) {
        if (v instanceof Number) {
            return "number";
        }
        if (v instanceof Boolean) {
            return "boolean";
        }
        if (v instanceof String) {
            return "string";
        }
        return "object";
    }
}
