package com.mallakhamb.realtime.api;

import com.mallakhamb.kernel.id.CompetitionId;
import com.mallakhamb.kernel.value.Category;
import com.mallakhamb.kernel.vocabulary.CompetitionType;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * The only place a room id is built (03 §4), with Node's exact rules (utils/data/scoring-room.util and the
 * {@code competition_<id>} rooms). Pinned by the {@code rooms} golden vectors, quirks included.
 */
public final class Rooms {

    public static final String SCORING_PREFIX = "scoring_";
    public static final String COMPETITION_PREFIX = "competition_";

    /** Which form of the competition type the caller holds: Node builds the raw room from whatever it is given. */
    public enum TypeForm {
        /** {@code competition_1}: most documents. */
        SLUG,
        /** {@code Competition I}: score sheets. */
        DISPLAY
    }

    /** Node's COMPETITION_TYPE_DISPLAYS: longest first, so "Competition III" is matched before "Competition I". */
    private static final List<CompetitionType> BY_DISPLAY_LENGTH = Arrays.stream(CompetitionType.values())
            .sorted(Comparator.comparingInt((CompetitionType t) -> t.display().length())
                    .reversed())
            .toList();

    private Rooms() {}

    /** The scoring rooms of a category: the raw form first, then the display form when it differs. */
    public static List<RoomId> scoring(Category category, TypeForm form) {
        String type = form == TypeForm.SLUG
                ? category.competitionType().wire()
                : category.competitionType().display();
        return scoringRoomIds(category.gender().wire(), category.ageGroup().wire(), type).stream()
                .map(RoomId::new)
                .toList();
    }

    /** {@code competition_<id>}. */
    public static RoomId competition(CompetitionId id) {
        return new RoomId(COMPETITION_PREFIX + id.value());
    }

    /**
     * Node's scoringRoomIds on raw values; {@code null} means absent (JS {@code undefined}, which Node's template
     * literal writes as "undefined"). No gender or age group: no rooms.
     */
    public static List<String> scoringRoomIds(
            @org.jspecify.annotations.Nullable String gender,
            @org.jspecify.annotations.Nullable String ageGroup,
            @org.jspecify.annotations.Nullable String competitionType) {
        if (gender == null || gender.isEmpty() || ageGroup == null || ageGroup.isEmpty()) {
            return List.of();
        }
        String base = SCORING_PREFIX + gender + "_" + ageGroup;
        String raw = base + "_" + (competitionType == null ? "undefined" : competitionType);
        String display = base + "_" + normalizeCompetitionType(competitionType);
        return display.equals(raw) ? List.of(raw) : List.of(raw, display);
    }

    /** Node's normalizeCompetitionType: missing or empty is "Competition I"; a slug becomes its display form. */
    static String normalizeCompetitionType(@org.jspecify.annotations.Nullable String competitionType) {
        if (competitionType == null || competitionType.isEmpty()) {
            return CompetitionType.COMPETITION_1.display();
        }
        for (CompetitionType t : CompetitionType.values()) {
            if (t.wire().equals(competitionType)) {
                return t.display();
            }
        }
        return competitionType;
    }

    /**
     * Node's alternateRoomId: the same scoring room under the other form of its competition type. Like Node, it
     * replaces the FIRST occurrence of a type anywhere in the id (a custom age group containing that text is
     * rewritten too).
     */
    public static Optional<String> alternate(String roomId) {
        if (roomId == null || !roomId.startsWith(SCORING_PREFIX)) {
            return Optional.empty();
        }
        for (CompetitionType t : CompetitionType.values()) {
            if (roomId.contains(t.wire())) {
                return Optional.of(roomId.replaceFirst(java.util.regex.Pattern.quote(t.wire()), t.display()));
            }
        }
        for (CompetitionType t : BY_DISPLAY_LENGTH) {
            if (roomId.contains(t.display())) {
                return Optional.of(roomId.replaceFirst(java.util.regex.Pattern.quote(t.display()), t.wire()));
            }
        }
        return Optional.empty();
    }
}
