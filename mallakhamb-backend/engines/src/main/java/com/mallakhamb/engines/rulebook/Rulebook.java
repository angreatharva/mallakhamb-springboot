package com.mallakhamb.engines.rulebook;

import com.mallakhamb.kernel.vocabulary.AgeGroup;
import com.mallakhamb.kernel.vocabulary.Apparatus;
import com.mallakhamb.kernel.vocabulary.CompetitionType;
import com.mallakhamb.kernel.vocabulary.ElementClass;
import com.mallakhamb.kernel.vocabulary.Gender;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * One edition of the Code of Points (09 §2): the rule values the engines take as an argument, never a global. Read
 * from {@code rulebooks/<edition>.json} (generated from Node by tools/node/gen/rulebook.js) by {@link RulebookReader}
 * and checked by {@link RulebookValidator}. Maps are unmodifiable and keep the file's order.
 */
public record Rulebook(
        Edition edition,
        AgeRules ageGroups,
        ApparatusRules apparatus,
        PointCeilings pointCeilings,
        Map<ElementClass, Double> elementValues,
        Map<CompetitionType, DifficultyRequirement> difficultyRequirements,
        Tolerance tolerance,
        TimeRules time,
        ExecutionRules execution,
        Map<Apparatus, List<ChecklistItem>> combinationChecklists,
        TeamChampionship teamChampionship) {

    /** The edition's identity: {@code id} names the file; {@code label} is what {@code Competition.editionRef} holds. */
    public record Edition(String id, String label, LocalDate effectiveFrom) {}

    /**
     * The COP age brackets: their order, which a gender contests, the ages each admits (inclusive; {@code max} null for
     * an open-ended bracket), and the day ages are measured on (31 December of the competition's start year).
     */
    public record AgeRules(
            List<AgeGroup> order,
            Map<Gender, List<AgeGroup>> byGender,
            Map<AgeGroup, AgeRange> ranges,
            Cutoff cutoff) {}

    /** Ages admitted, inclusive; {@code max} null means no upper bound. */
    public record AgeRange(int min, @Nullable Integer max) {}

    /** The measuring day: {@code month}/{@code day} of the competition's start year. */
    public record Cutoff(int month, int day, String year) {}

    /** The apparatus contested, and those a gender does not contest (COP §1.4). */
    public record ApparatusRules(List<Apparatus> all, Map<Apparatus, Set<Gender>> blockedForGenders) {}

    /** The most each part of a score can be worth (COP §2). */
    public record PointCeilings(double difficulty, double combination, double execution, double bonus, double total) {}

    /** The element mix a competition type requires (COP §3.2). */
    public record DifficultyRequirement(int a, int b, int c) {}

    /** The allowed spread of judges' scores by average (COP execution tolerance). */
    public record Tolerance(List<ToleranceTier> tiers, double belowMinimum) {}

    /** From {@code minAverage} up, a spread of {@code allowed} is tolerated. */
    public record ToleranceTier(double minAverage, double allowed) {}

    /** The time window and the deduction for going over the limit. */
    public record TimeRules(
            double minimumSeconds, double limitSeconds, List<DeductionTier> deductionTiers, double maximumDeduction) {}

    /** Over the limit by up to {@code overUpToSeconds}: {@code deduction}. */
    public record DeductionTier(double overUpToSeconds, double deduction) {}

    /** The lowest execution a judge may give. */
    public record ExecutionRules(double minimum) {}

    /** The team championship: a team of each allowed size counts its best {@code counted} scores per apparatus. */
    public record TeamChampionship(Map<Integer, Integer> countedBySize, int defaultSize) {}

    /** One line of an apparatus's combination checklist, in the COP's own words. */
    public record ChecklistItem(int id, String rule, double penalty) {}
}
