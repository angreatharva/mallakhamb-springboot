package com.mallakhamb.kernel.value;

import com.mallakhamb.kernel.vocabulary.AgeGroup;
import com.mallakhamb.kernel.vocabulary.CompetitionType;
import com.mallakhamb.kernel.vocabulary.Gender;
import java.util.Objects;

/**
 * A judged category: gender, age group (a COP bracket, AllAges or a custom key) and competition type. Panels, score
 * sheets, running orders and scoring rooms are keyed by it.
 */
public record Category(Gender gender, AgeGroup ageGroup, CompetitionType competitionType) {

    public Category {
        Objects.requireNonNull(gender, "gender");
        Objects.requireNonNull(ageGroup, "ageGroup");
        Objects.requireNonNull(competitionType, "competitionType");
    }
}
