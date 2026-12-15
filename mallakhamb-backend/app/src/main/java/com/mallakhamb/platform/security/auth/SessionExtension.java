package com.mallakhamb.platform.security.auth;

import java.util.List;
import java.util.Map;

/**
 * What {@code authenticate} adds for one user type after the account is found, owned by that type's module: a
 * coach's team seat ({@code req.teamCoachId}, Node logs a failure and goes on) and a judge's assignments
 * ({@code req.judgeAssignments}, a failure is the middleware's 500).
 */
public interface SessionExtension {

    /** The user type this extends ({@code coach}, {@code judge}). */
    String userType();

    /**
     * Runs for a principal of {@link #userType()}; may add request attributes; returns the judge's assignments
     * ({@code judgeType}, {@code competition}) or an empty list.
     */
    List<Map<String, Object>> extend(
            jakarta.servlet.http.HttpServletRequest request, Map<String, Object> user, Map<?, ?> claims)
            throws Exception;
}
