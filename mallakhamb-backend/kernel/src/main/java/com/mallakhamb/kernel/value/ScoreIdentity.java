package com.mallakhamb.kernel.value;

import com.mallakhamb.kernel.id.CompetitionId;
import com.mallakhamb.kernel.id.TeamId;
import java.util.Objects;

/**
 * What identifies one score sheet: Node's unique index {@code score_identity_unique} on {@code scores}, {teamId,
 * gender, ageGroup, competition, competitionType} (no apparatus: one sheet holds all three).
 */
public record ScoreIdentity(TeamId team, Category category, CompetitionId competition) {

    public ScoreIdentity {
        Objects.requireNonNull(team, "team");
        Objects.requireNonNull(category, "category");
        Objects.requireNonNull(competition, "competition");
    }
}
