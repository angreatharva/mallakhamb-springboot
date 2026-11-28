package com.mallakhamb.modules.identity.domain;

import com.mallakhamb.kernel.number.JsNumber;
import java.util.Date;
import org.jspecify.annotations.Nullable;

/**
 * The five-strike account lockout (MED-1), as Node's {@code utils/security/account-lockout.util.js} and
 * {@code login-security.util.js} decide it, held to {@code contract/identity.json}. Pure: the caller reads the counters
 * (they are {@code select: false}) and persists what this returns. Numbers are JS numbers: a stored
 * {@code loginAttempts} of 2.5 becomes 3.5, and the policy's minutes may be fractional.
 */
public final class Lockout {

    /** {@code getLockoutState}'s answer. {@code lockUntil} is epoch ms, null when not locked. */
    public record State(
            boolean isLocked,
            double remainingMinutes,
            @Nullable Long lockUntil) {}

    /** {@code registerFailedAttempt}'s answer: the counters to persist, and whether they lock the account. */
    public record Failed(double loginAttempts, @Nullable Long lockUntil, boolean isLocked, double remainingMinutes) {}

    /** The configured policy ({@code security.maxLoginAttempts}, {@code security.lockoutDuration}). */
    public record Policy(double maxAttempts, double lockoutMinutes) {}

    private static final State NOT_LOCKED = new State(false, 0, null);

    private Lockout() {}

    /**
     * {@code getLockoutState(user, now)}. Off BSON, {@code lockUntil} is a Date, null or absent; anything else is a
     * value Node's {@code new Date(x)} would not make a lock of either (only Dates are written there).
     */
    public static State state(@Nullable Object lockUntil, long now) {
        if (!(lockUntil instanceof Date d) || d.getTime() <= now) {
            return NOT_LOCKED;
        }
        return new State(true, Math.ceil((d.getTime() - now) / 60000.0), d.getTime());
    }

    /** {@code checkLockout}: the state, or "not locked" while the lockout is switched off (D6). */
    public static State check(boolean enabled, @Nullable Object lockUntil, long now) {
        return enabled ? state(lockUntil, now) : NOT_LOCKED;
    }

    /** {@code registerFailedAttempt(user, policy, now)}. */
    public static Failed failedAttempt(
            @Nullable Object loginAttempts, @Nullable Object lockUntil, Policy policy, long now) {
        boolean previouslyLocked = state(lockUntil, now).isLocked();
        boolean hadExpiredLock = truthy(lockUntil) && !previouslyLocked;
        double prior = hadExpiredLock ? 0 : orZero(numberOf(loginAttempts));
        double attempts = prior + 1;
        if (attempts >= policy.maxAttempts()) {
            return new Failed(attempts, (long) (now + policy.lockoutMinutes() * 60000), true, policy.lockoutMinutes());
        }
        return new Failed(attempts, null, false, 0);
    }

    /** {@code nextFailedAttempt}: the failed attempt, or a cleared counter while the lockout is switched off. */
    public static Failed nextFailedAttempt(
            boolean enabled, @Nullable Object loginAttempts, @Nullable Object lockUntil, Policy policy, long now) {
        return enabled ? failedAttempt(loginAttempts, lockUntil, policy, now) : new Failed(0, null, false, 0);
    }

    /**
     * {@code lockoutMessage(remainingMinutes)}. Must contain "locked": the Web login page matches on it
     * (UnifiedLogin.jsx).
     */
    public static String message(@Nullable Double remainingMinutes) {
        // Math.max(1, Number(remainingMinutes) || 1)
        double n = orZero(remainingMinutes == null ? 0 : remainingMinutes);
        double minutes = Math.max(1, n == 0 ? 1 : n);
        return "Account locked due to too many failed login attempts. Try again in " + JsNumber.toString(minutes)
                + " minute" + (minutes == 1 ? "" : "s") + ".";
    }

    /** JS truthiness of a BSON value as it comes off a lean read. */
    private static boolean truthy(@Nullable Object v) {
        if (v == null || Boolean.FALSE.equals(v)) {
            return false;
        }
        if (v instanceof Number n) {
            double d = n.doubleValue();
            return d != 0 && !Double.isNaN(d);
        }
        return !(v instanceof String s) || !s.isEmpty();
    }

    /** JS {@code Number(v)} for what a BSON counter can hold; NaN for anything Number() would not read. */
    private static double numberOf(@Nullable Object v) {
        if (v == null) {
            return 0;
        }
        if (v instanceof Number n) {
            return n.doubleValue();
        }
        if (v instanceof Boolean b) {
            return b ? 1 : 0;
        }
        if (v instanceof String s) {
            return JsNumber.numberOf(s);
        }
        if (v instanceof Date d) {
            return d.getTime();
        }
        return Double.NaN;
    }

    /** {@code x || 0} on a number. */
    private static double orZero(double d) {
        return Double.isNaN(d) || d == 0 ? 0 : d;
    }
}
