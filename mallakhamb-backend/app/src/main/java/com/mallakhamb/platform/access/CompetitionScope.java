package com.mallakhamb.platform.access;

import com.mallakhamb.platform.json.JsValues;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * Node's competition scope (middleware/competition-context.middleware.js, utils/security/competition-access.util.js):
 * {@code validateCompetitionContext} (which competition the request is about, and may this user act on it) and
 * {@code requireCompetitionAccess} (the same check on a route parameter or query field). An admin acts on the
 * competitions assigned to them; a super admin, a coach and a player on any; a judge where they hold a seat.
 */
public final class CompetitionScope {

    private static final Set<String> SUPERADMIN = Set.of("superadmin", "super_admin");
    private static final Set<String> SCOPED = Set.of("admin", "superadmin", "super_admin");

    private CompetitionScope() {}

    /** {@code req.competitionId}, as {@code validateCompetitionContext} (or the scope step) set it. */
    public static @Nullable Object competitionId(jakarta.servlet.http.HttpServletRequest request) {
        return request.getAttribute(ServletRouteContext.COMPETITION_ID);
    }

    /** request-context.util.js {@code competitionIdFromRequest(req)}: req.competitionId, else the query, body, user. */
    public static @Nullable Object fromRequest(jakarta.servlet.http.HttpServletRequest request) {
        return CompetitionLock.fromRequest(new ServletRouteContext(request));
    }

    /** {@code validateCompetitionContext}: sets {@code req.competitionId}, or refuses. */
    public static AccessMatrix.@Nullable Refusal validateContext(RouteContext ctx) {
        Object competitionId = JsValues.or(
                JsValues.get(ctx.user(), "currentCompetition"),
                ctx.header("x-competition-id"),
                JsValues.get(ctx.body(), "competitionId"),
                ctx.query().get("competitionId"));
        if (!JsValues.truthy(competitionId)) {
            return refusal(
                    400,
                    "Competition context is required. Please set a competition first.",
                    "COMPETITION_CONTEXT_REQUIRED");
        }
        boolean permitted = "judge".equals(ctx.userType())
                ? competitionsFor(ctx.judgeAssignments()).contains(idStr(competitionId))
                : mayActOnCompetition(ctx.user(), ctx.userType(), competitionId);
        if (!permitted) {
            return denied();
        }
        ctx.competitionId(competitionId);
        return null;
    }

    /** {@code requireCompetitionAccess({ param, query })}: no competition named there, no check. */
    public static AccessMatrix.@Nullable Refusal requireAccess(
            RouteContext ctx, @Nullable String param, @Nullable String query) {
        Object competitionId = null;
        if (param != null && JsValues.truthy(ctx.params().get(param))) {
            competitionId = ctx.params().get(param);
        } else if (query != null && JsValues.truthy(ctx.query().get(query))) {
            competitionId = ctx.query().get(query);
        }
        if (competitionId == null) {
            return null;
        }
        return mayActOnCompetition(ctx.user(), ctx.userType(), competitionId) ? null : denied();
    }

    /** {@code isSuperAdmin(user, userType)}. */
    public static boolean isSuperAdmin(@Nullable Map<String, Object> user, @Nullable String userType) {
        String type = userType == null ? "" : userType.toLowerCase(Locale.ROOT);
        Object role = JsValues.get(user, "role");
        String r = JsValues.truthy(role) ? JsValues.string(role).toLowerCase(Locale.ROOT) : "";
        return SUPERADMIN.contains(type) || SUPERADMIN.contains(r);
    }

    /** {@code isCompetitionScoped(userType)}: admins and super admins act on one meet at a time. */
    public static boolean isCompetitionScoped(@Nullable String userType) {
        return SCOPED.contains(userType == null ? "" : userType.toLowerCase(Locale.ROOT));
    }

    /** {@code mayActOnCompetition(user, userType, competitionId)}. */
    public static boolean mayActOnCompetition(
            @Nullable Map<String, Object> user, @Nullable String userType, @Nullable Object competitionId) {
        if (!SCOPED.contains(userType == null ? "" : userType.toLowerCase(Locale.ROOT))) {
            return true;
        }
        if (isSuperAdmin(user, userType)) {
            return true;
        }
        if (!JsValues.truthy(competitionId)) {
            return false;
        }
        String wanted = JsValues.string(competitionId);
        if (JsValues.get(user, "competitions") instanceof List<?> ids) {
            for (Object id : ids) {
                if (JsValues.string(id).equals(wanted)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** {@code idStr(value)}: {@code String(value._id ?? value)}, or "" for none. */
    static String idStr(@Nullable Object value) {
        if (value == null) {
            return "";
        }
        Object id = value instanceof Map<?, ?> m && m.get("_id") != null ? m.get("_id") : value;
        return JsValues.string(id);
    }

    /** {@code competitionsFor(assignments)}: each assignment's competition, once, in order. */
    public static Set<String> competitionsFor(List<Map<String, Object>> assignments) {
        Set<String> out = new LinkedHashSet<>();
        for (Map<String, Object> a : assignments) {
            String id = idStr(a.get("competition"));
            if (!id.isEmpty()) {
                out.add(id);
            }
        }
        return out;
    }

    private static AccessMatrix.Refusal denied() {
        return refusal(403, "You are not assigned to this competition.", "COMPETITION_ACCESS_DENIED");
    }

    static AccessMatrix.Refusal refusal(int status, String message, String code) {
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("message", message);
        error.put("code", code);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("success", false);
        body.put("error", error);
        return new AccessMatrix.Refusal(status, body);
    }
}
