package com.mallakhamb.modules.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.mallakhamb.modules.identity.domain.BcryptJs;
import com.mallakhamb.modules.identity.domain.Lockout;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Date;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Java's password check and lockout against Node's own (bcryptjs 2.4.3 and account-lockout.util), recorded by
 * tools/node/contract/identity.js in {@code contract/identity.json}.
 */
class IdentityNodeParityTest {

    private static JsonNode root;

    @BeforeAll
    static void load() throws Exception {
        root = JsonMapper.builder()
                .build()
                .readTree(Files.readString(Path.of(System.getProperty("contract.dir"), "identity.json")));
    }

    private static @Nullable Object value(JsonNode n) {
        if (n == null || n.isMissingNode() || n.isNull()) {
            return null;
        }
        if (n.isObject() && n.has("$date")) {
            return new Date(n.get("$date").asLong());
        }
        if (n.isString()) {
            return n.asString();
        }
        if (n.isNumber()) {
            return n.isIntegralNumber() ? (Object) n.asInt() : (Object) n.asDouble();
        }
        throw new AssertionError("value " + n);
    }

    private static @Nullable Long ms(JsonNode n) {
        return n == null || n.isNull() ? null : n.get("$date").asLong();
    }

    @Test
    void bcryptAnswersAsBcryptjs() {
        int cases = 0;
        for (JsonNode c : root.get("bcrypt")) {
            String password = c.get("password").asString();
            Object hash = value(c.get("hash"));
            String what = c.get("note").asString() + " " + password.length() + " chars";
            if (c.has("node")) {
                // F39: Node never returns; Java says "wrong password", at once
                long start = System.nanoTime();
                assertThat(BcryptJs.matches(password, hash)).as(what).isFalse();
                assertThat((System.nanoTime() - start) / 1_000_000)
                        .as(what + " ms")
                        .isLessThan(1000);
            } else {
                assertThat(BcryptJs.matches(password, hash))
                        .as(what)
                        .isEqualTo(c.get("result").asBoolean());
            }
            cases++;
        }
        assertThat(cases).isGreaterThan(40);
    }

    @Test
    void nonStringPasswordsNeverMatch() {
        String hash = root.get("bcrypt").get(1).get("hash").asString(); // 'secret'
        assertThat(BcryptJs.matches(42, hash)).isFalse();
        assertThat(BcryptJs.matches(null, hash)).isFalse();
        BcryptJs.equalizeFailedLoginTiming(null);
        BcryptJs.equalizeFailedLoginTiming("");
        assertThatThrownBy(() -> BcryptJs.equalizeFailedLoginTiming(42))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Illegal arguments: number, string");
    }

    @Test
    void lockoutDecidesAsNode() {
        long now = root.get("now").asLong();
        for (JsonNode c : root.get("lockout")) {
            JsonNode stored = c.get("stored");
            Object attempts = value(stored.get("loginAttempts"));
            Object lockUntil = value(stored.get("lockUntil"));
            String what = stored.toString();
            Lockout.State state = Lockout.state(lockUntil, now);
            JsonNode s = c.get("state");
            assertThat(state.isLocked()).as(what).isEqualTo(s.get("isLocked").asBoolean());
            assertThat(state.remainingMinutes())
                    .as(what)
                    .isEqualTo(s.get("remainingMinutes").asDouble());
            assertThat(state.lockUntil()).as(what).isEqualTo(ms(s.get("lockUntil")));
            for (JsonNode f : c.get("failed")) {
                JsonNode p = f.get("policy");
                Lockout.Failed got = Lockout.failedAttempt(
                        attempts,
                        lockUntil,
                        new Lockout.Policy(
                                p.get("maxAttempts").asDouble(),
                                p.get("lockoutMinutes").asDouble()),
                        now);
                String w = what + " " + p;
                assertThat(got.loginAttempts())
                        .as(w)
                        .isEqualTo(f.get("loginAttempts").asDouble());
                assertThat(got.lockUntil()).as(w).isEqualTo(ms(f.get("lockUntil")));
                assertThat(got.isLocked()).as(w).isEqualTo(f.get("isLocked").asBoolean());
                assertThat(got.remainingMinutes())
                        .as(w)
                        .isEqualTo(f.get("remainingMinutes").asDouble());
            }
        }
        assertThat(Lockout.check(false, new Date(now + 60000), now).isLocked()).isFalse();
        Lockout.Failed off = Lockout.nextFailedAttempt(false, 4, null, new Lockout.Policy(5, 15), now);
        assertThat(off.loginAttempts()).isZero();
        assertThat(off.lockUntil()).isNull();
        assertThat(root.get("cleared").toString()).isEqualTo("{\"loginAttempts\":0,\"lockUntil\":null}");
    }

    @Test
    void lockoutMessagesAsNode() {
        for (JsonNode c : root.get("messages")) {
            JsonNode m = c.get("remainingMinutes");
            assertThat(Lockout.message(m.isNull() ? null : m.asDouble()))
                    .as(m.toString())
                    .isEqualTo(c.get("message").asString());
        }
    }
}
