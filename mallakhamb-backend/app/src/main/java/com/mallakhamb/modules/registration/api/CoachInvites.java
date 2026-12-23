package com.mallakhamb.modules.registration.api;

import com.mallakhamb.kernel.vocabulary.CompetitionLevel;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * coach-invite.util.js: State, National and International meets are entered by invitation (user rule 2026-12-14). A
 * coach whose team is already entered stays in; the walk-in desk is exempt.
 */
public final class CoachInvites {

    private static final List<String> INVITE_ONLY = List.of(
            CompetitionLevel.STATE.wire(), CompetitionLevel.NATIONAL.wire(), CompetitionLevel.INTERNATIONAL.wire());

    public static final String INVITE_ONLY_MESSAGE =
            "This competition is by invitation only. Ask the competition office to invite you.";

    private CoachInvites() {}

    /** isInviteOnly(competition). */
    public static boolean isInviteOnly(Map<String, ?> competition) {
        return INVITE_ONLY.contains(competition.get("level"));
    }

    /** coachMayEnter(competition, coachId): the invite list or an existing entry; any coach at an open level. */
    public static boolean mayEnter(Map<String, ?> competition, @Nullable Object coachId) {
        if (!isInviteOnly(competition)) {
            return true;
        }
        return anyIs(competition.get("invitedCoaches"), null, coachId)
                || anyIs(competition.get("registeredTeams"), "coach", coachId);
    }

    private static boolean anyIs(@Nullable Object list, @Nullable String key, @Nullable Object coachId) {
        if (coachId == null || !(list instanceof List<?> l)) {
            return false;
        }
        for (Object item : l) {
            Object ref = key == null ? item : item instanceof Map<?, ?> m ? m.get(key) : null;
            if (ref != null && id(ref).equals(id(coachId))) {
                return true;
            }
        }
        return false;
    }

    /** {@code String(a._id || a)}. */
    private static String id(Object value) {
        Object id = value instanceof Map<?, ?> m && m.get("_id") != null ? m.get("_id") : value;
        return String.valueOf(id);
    }
}
