package com.mallakhamb.modules.identity.api;

import com.mallakhamb.modules.identity.infrastructure.SessionExtensions;
import com.mallakhamb.platform.security.auth.Principal;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Objects;

/** The coach a request acts as, for other modules: team-coach.util.js {@code teamCoachOf(req)}. */
public final class TeamCoach {

    private TeamCoach() {}

    /** A co-coach acts as the team's main coach (until they have an active team of their own); anyone else as themself. */
    public static Object of(HttpServletRequest request, Principal principal) {
        return SessionExtensions.teamCoachOf(request, principal.userType(), Objects.requireNonNull(principal.id()));
    }
}
