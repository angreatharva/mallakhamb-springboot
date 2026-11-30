package com.mallakhamb.engines.rulebook;

import com.mallakhamb.kernel.vocabulary.AgeGroup;
import com.mallakhamb.kernel.vocabulary.Apparatus;
import com.mallakhamb.kernel.vocabulary.CompetitionType;
import com.mallakhamb.kernel.vocabulary.ElementClass;
import com.mallakhamb.kernel.vocabulary.Gender;
import java.util.ArrayList;
import java.util.List;

/**
 * The semantic checks of 09 §4: a rulebook that reads but contradicts itself is refused. Values are compared in whole
 * thousandths, so float noise in a JSON number cannot fail a check (or pass one).
 */
public final class RulebookValidator {

    private RulebookValidator() {}

    /** Every problem found, empty when the rulebook is consistent. */
    public static List<String> problems(Rulebook r) {
        List<String> out = new ArrayList<>();

        // ages: every bracket in the order has a range; each gender's brackets are known and in that order
        Rulebook.AgeRules ages = r.ageGroups();
        for (AgeGroup g : ages.order()) {
            if (!ages.ranges().containsKey(g)) {
                out.add("ageGroups.ranges: no range for " + g.wire());
            }
        }
        for (AgeGroup g : ages.ranges().keySet()) {
            if (!ages.order().contains(g)) {
                out.add("ageGroups.ranges: " + g.wire() + " is not in ageGroups.order");
            }
        }
        ages.ranges().forEach((g, range) -> {
            if (range.min() < 0 || (range.max() != null && range.max() < range.min())) {
                out.add("ageGroups.ranges." + g.wire() + ": min " + range.min() + ", max " + range.max());
            }
        });
        for (Gender gender : Gender.values()) {
            List<AgeGroup> list = ages.byGender().get(gender);
            if (list == null || list.isEmpty()) {
                out.add("ageGroups.byGender: no brackets for " + gender.wire());
                continue;
            }
            int last = -1;
            for (AgeGroup g : list) {
                int at = ages.order().indexOf(g);
                if (at < 0) {
                    out.add("ageGroups.byGender." + gender.wire() + ": " + g.wire() + " is not in ageGroups.order");
                } else if (at <= last) {
                    out.add("ageGroups.byGender." + gender.wire() + ": not in ageGroups.order's order");
                }
                last = Math.max(last, at);
            }
        }
        if (ages.cutoff().month() < 1
                || ages.cutoff().month() > 12
                || ages.cutoff().day() < 1
                || ages.cutoff().day() > 31) {
            out.add("ageGroups.cutoff: not a day of the year");
        }

        // apparatus: each has a checklist; a blocked gender is contested by nobody else's list
        for (Apparatus a : r.apparatus().all()) {
            List<Rulebook.ChecklistItem> list = r.combinationChecklists().get(a);
            if (list == null || list.isEmpty()) {
                out.add("combinationChecklists: no checklist for " + a.wire());
            }
        }
        r.apparatus().blockedForGenders().keySet().forEach(a -> {
            if (!r.apparatus().all().contains(a)) {
                out.add("apparatus.blockedForGenders: " + a.wire() + " is not in apparatus.all");
            }
        });
        r.combinationChecklists().forEach((a, list) -> {
            List<Integer> ids = new ArrayList<>();
            for (Rulebook.ChecklistItem item : list) {
                if (ids.contains(item.id())) {
                    out.add("combinationChecklists." + a.wire() + ": id " + item.id() + " twice");
                }
                ids.add(item.id());
                if (item.rule().isBlank() || item.penalty() <= 0) {
                    out.add("combinationChecklists." + a.wire() + "[" + item.id() + "]: empty rule or no penalty");
                }
            }
        });

        // ceilings sum to the total; every competition type's element mix reaches the difficulty ceiling
        Rulebook.PointCeilings c = r.pointCeilings();
        if (milli(c.difficulty() + c.combination() + c.execution() + c.bonus()) != milli(c.total())) {
            out.add("pointCeilings: the parts do not add up to the total");
        }
        for (ElementClass e : ElementClass.values()) {
            Double v = r.elementValues().get(e);
            if (v == null || v <= 0) {
                out.add("elementValues: no value for " + e.wire());
            }
        }
        for (CompetitionType t : CompetitionType.values()) {
            Rulebook.DifficultyRequirement req = r.difficultyRequirements().get(t);
            if (req == null) {
                out.add("difficultyRequirements: none for " + t.wire());
                continue;
            }
            double sum = req.a() * value(r, ElementClass.A)
                    + req.b() * value(r, ElementClass.B)
                    + req.c() * value(r, ElementClass.C);
            if (milli(sum) != milli(c.difficulty())) {
                out.add("difficultyRequirements." + t.wire() + ": the mix is worth " + sum + ", not the ceiling "
                        + c.difficulty());
            }
        }

        // tolerance tiers: highest average first, strictly, the allowance growing as the average falls
        List<Rulebook.ToleranceTier> tiers = r.tolerance().tiers();
        for (int i = 1; i < tiers.size(); i++) {
            if (milli(tiers.get(i).minAverage()) >= milli(tiers.get(i - 1).minAverage())) {
                out.add("tolerance.tiers[" + i + "]: not below the tier before it");
            }
            if (milli(tiers.get(i).allowed()) <= milli(tiers.get(i - 1).allowed())) {
                out.add("tolerance.tiers[" + i + "]: allows no more than the tier before it");
            }
        }
        if (!tiers.isEmpty()
                && milli(r.tolerance().belowMinimum())
                        <= milli(tiers.get(tiers.size() - 1).allowed())) {
            out.add("tolerance.belowMinimum: allows no more than the lowest tier");
        }

        // time: a window; deduction tiers increasing and below the maximum
        Rulebook.TimeRules time = r.time();
        if (time.minimumSeconds() >= time.limitSeconds()) {
            out.add("time: the minimum is not below the limit");
        }
        List<Rulebook.DeductionTier> ded = time.deductionTiers();
        for (int i = 0; i < ded.size(); i++) {
            if (i > 0
                    && (ded.get(i).overUpToSeconds() <= ded.get(i - 1).overUpToSeconds()
                            || milli(ded.get(i).deduction())
                                    <= milli(ded.get(i - 1).deduction()))) {
                out.add("time.deductionTiers[" + i + "]: not above the tier before it");
            }
            if (milli(ded.get(i).deduction()) > milli(time.maximumDeduction())) {
                out.add("time.deductionTiers[" + i + "]: more than the maximum deduction");
            }
        }
        Rulebook.TeamChampionship team = r.teamChampionship();
        if (!team.countedBySize().containsKey(team.defaultSize())) {
            out.add("teamChampionship.defaultSize: " + team.defaultSize() + " is not one of the sizes");
        }
        team.countedBySize().forEach((size, counted) -> {
            if (counted < 1 || counted > size) {
                out.add("teamChampionship.sizes." + size + ": counts " + counted + " of " + size);
            }
        });
        if (r.execution().minimum() < 0 || milli(r.execution().minimum()) > milli(c.execution())) {
            out.add("execution.minimum: outside 0 and the execution ceiling");
        }
        return out;
    }

    /** {@link #problems} as a refusal. */
    public static Rulebook check(Rulebook r) {
        List<String> found = problems(r);
        if (!found.isEmpty()) {
            throw new RulebookException(
                    "rulebook " + r.edition().id() + " is not consistent: " + String.join("; ", found));
        }
        return r;
    }

    private static double value(Rulebook r, ElementClass e) {
        Double v = r.elementValues().get(e);
        return v == null ? 0 : v;
    }

    private static long milli(double v) {
        return Math.round(v * 1000);
    }
}
