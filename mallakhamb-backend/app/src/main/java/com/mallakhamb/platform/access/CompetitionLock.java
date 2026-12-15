package com.mallakhamb.platform.access;

import com.mallakhamb.platform.json.JsValues;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * Node's after-the-meet lock (middleware/competition-lock.middleware.js {@code requireUnlockedCompetition},
 * utils/security/competition-lock.util.js): a write (not GET, HEAD or OPTIONS) about a competition whose end date
 * has passed, at the end of that UTC day, is refused with 423 {@code COMPETITION_LOCKED}; a super admin writes anyway.
 * No competition on the request, or none by that id: the handler decides. An id that is not an ObjectId is
 * Mongoose's CastError, which Node's error handler answers with 400 {@code INVALID_INPUT}.
 */
public final class CompetitionLock {

    /** The competitions, as {@code competitionRepository.findById(id, { select: 'name endDate status' })}. */
    public interface Competitions {
        /** The competition, or null; throws {@link CastError} for an id Mongoose cannot cast. */
        @Nullable Map<String, Object> findById(Object id);
    }

    /** Mongoose's CastError for {@code _id}. */
    public static final class CastError extends RuntimeException {
        private static final long serialVersionUID = 1L;
        private final transient Object value;

        public CastError(Object value) {
            super("Cast to ObjectId failed at path \"_id\"", null, false, false);
            this.value = value;
        }

        /** Node's error-handler text: {@code Invalid ${err.path}: ${err.value}}. */
        public String nodeMessage() {
            return "Invalid _id: " + JsValues.string(value);
        }
    }

    private static final Set<String> SAFE_METHODS = Set.of("GET", "HEAD", "OPTIONS");
    private static final DateTimeFormatter ISO =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC);

    private final Competitions competitions;
    private final Clock clock;

    public CompetitionLock(Competitions competitions, Clock clock) {
        this.competitions = competitions;
        this.clock = clock;
    }

    /** {@code requireUnlockedCompetition({ param })}: null to go on, or the 423. */
    public AccessMatrix.@Nullable Refusal check(RouteContext ctx, @Nullable String param) {
        if (SAFE_METHODS.contains(ctx.method())) {
            return null;
        }
        if (CompetitionScope.isSuperAdmin(ctx.user(), ctx.userType())) {
            return null;
        }
        Object competitionId = null;
        if (param != null && JsValues.truthy(ctx.params().get(param))) {
            competitionId = ctx.params().get(param);
        }
        if (competitionId == null) {
            competitionId = fromRequest(ctx);
        }
        if (competitionId == null || !JsValues.truthy(competitionId)) {
            return null;
        }
        Map<String, Object> competition = competitions.findById(competitionId);
        if (competition == null) {
            return null;
        }
        Instant locksAt = lockInstant(competition.get("endDate"));
        if (locksAt == null || !clock.instant().isAfter(locksAt)) {
            return null;
        }
        Object name = competition.get("name");
        String who = JsValues.truthy(name) ? "\"" + JsValues.string(name) + "\"" : "This competition";
        String message = who + " closed at the end of " + ISO.format(locksAt).substring(0, 10)
                + " and is now locked. Only a super admin can make further changes.";
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("message", message);
        error.put("code", "COMPETITION_LOCKED");
        error.put("competitionId", JsValues.string(competitionId));
        error.put("lockedAt", ISO.format(locksAt));
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("success", false);
        body.put("message", message);
        body.put("error", error);
        return new AccessMatrix.Refusal(423, body);
    }

    /** {@code competitionIdFromRequest(req)}. */
    static @Nullable Object fromRequest(RouteContext ctx) {
        Map<String, Object> user = ctx.user();
        Object competition = JsValues.get(user, "competition");
        List<Map<String, Object>> assignments = ctx.judgeAssignments();
        return JsValues.or(
                ctx.competitionId(),
                ctx.query().get("competition"),
                ctx.query().get("competitionId"),
                JsValues.get(ctx.body(), "competitionId"),
                JsValues.get(ctx.body(), "competition"),
                JsValues.get(competition, "_id"),
                competition,
                JsValues.get(user, "currentCompetition"),
                assignments.isEmpty() ? null : assignments.getFirst().get("competition"));
    }

    /** {@code lockInstant}: the end of the end date's UTC day, or null with no (valid) end date. */
    public static @Nullable Instant lockInstant(@Nullable Object endDate) {
        Instant at = toInstant(endDate);
        if (at == null) {
            return null;
        }
        LocalDate day = at.atZone(ZoneOffset.UTC).toLocalDate();
        return day.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant().minusMillis(1);
    }

    /** {@code toDate(value)}: a Date, epoch milliseconds, or an ISO string (as {@code new Date(string)} reads one). */
    private static @Nullable Instant toInstant(@Nullable Object value) {
        if (value == null || "".equals(value)) {
            return null;
        }
        if (value instanceof Date d) {
            return d.toInstant();
        }
        if (value instanceof Number n) {
            return Instant.ofEpochMilli((long) n.doubleValue());
        }
        if (value instanceof String s) {
            try {
                return s.length() == 10
                        ? LocalDate.parse(s).atStartOfDay(ZoneOffset.UTC).toInstant()
                        : Instant.parse(s);
            } catch (DateTimeParseException e) {
                return null;
            }
        }
        return null;
    }
}
