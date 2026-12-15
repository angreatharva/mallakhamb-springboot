package com.mallakhamb.platform.access;

import com.mallakhamb.kernel.vocabulary.JudgeSeat;
import com.mallakhamb.kernel.vocabulary.Role;
import com.mallakhamb.platform.security.auth.Principal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * Decides Node's role guards ({@link NodeGuard}, middleware/auth.middleware.js) for a principal: no principal is
 * 401 {@code AUTH_REQUIRED}; one whose user type or admin role is not among the guard's roles, and who is not a judge
 * holding one of its seats, gets the guard's 403 (requireRole's carries {@code requiredRoles}).
 */
public final class AccessMatrix {

    /** A refusal: status and Node's body, in its key order. */
    public record Refusal(int status, Map<String, Object> body) {}

    private AccessMatrix() {}

    /** The first refusal of a capability's guards, in Node's order, or null when every guard admits. */
    public static @Nullable Refusal check(Capability capability, @Nullable Principal principal) {
        for (NodeGuard guard : capability.guards()) {
            Refusal r = check(guard, principal);
            if (r != null) {
                return r;
            }
        }
        return null;
    }

    public static @Nullable Refusal check(NodeGuard guard, @Nullable Principal principal) {
        if (principal == null) {
            return refusal(401, "Authentication required", "AUTH_REQUIRED", null);
        }
        if (admits(guard, principal)) {
            return null;
        }
        List<String> required = guard.sendsRequiredRoles()
                ? guard.roles().stream().map(Role::wire).toList()
                : null;
        return refusal(
                guard.refusal().status(), guard.message(), guard.refusal().wire(), required);
    }

    static boolean admits(NodeGuard guard, Principal principal) {
        for (Role r : guard.roles()) {
            if (r.wire().equals(principal.userType()) || r.wire().equals(principal.role())) {
                return true;
            }
        }
        if ("judge".equals(principal.userType())) {
            for (JudgeSeat seat : guard.orSeats()) {
                if (principal.judgeSeats().contains(seat.wire())) {
                    return true;
                }
            }
        }
        return false;
    }

    private static Refusal refusal(int status, String message, String code, @Nullable List<String> requiredRoles) {
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("message", message);
        error.put("code", code);
        if (requiredRoles != null) {
            error.put("requiredRoles", requiredRoles);
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("success", false);
        body.put("error", error);
        return new Refusal(status, body);
    }
}
