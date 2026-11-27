package com.mallakhamb.platform.security.auth;

import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * Who a request is, as Node's {@code authenticate} leaves it on {@code req}: {@code req.user} (the account document,
 * with {@code currentCompetition} from the token), {@code req.userType} (the token's), {@code req.authTime}, and,
 * for a judge, the seats of {@code req.judgeAssignments}; plus the decoded token.
 *
 * @param judgeSeats the {@code judgeType} of each of the judge's assignments (empty for other users)
 */
public record Principal(
        Map<String, Object> user,
        String userType,
        @Nullable Object authTime,
        List<String> judgeSeats,
        Map<?, ?> claims) {

    /** Request attribute holding the principal of an authenticated request. */
    public static final String ATTRIBUTE = Principal.class.getName();

    public static @Nullable Principal of(HttpServletRequest request) {
        return request.getAttribute(ATTRIBUTE) instanceof Principal p ? p : null;
    }

    /** {@code req.user.role} (an admin's role), or null. */
    public @Nullable String role() {
        return user.get("role") instanceof String r && !r.isEmpty() ? r : null;
    }

    /** {@code req.user._id}. */
    public @Nullable Object id() {
        return user.get("_id");
    }
}
