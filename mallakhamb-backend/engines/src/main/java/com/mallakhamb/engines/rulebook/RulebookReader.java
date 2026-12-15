package com.mallakhamb.engines.rulebook;

import com.mallakhamb.kernel.vocabulary.AgeGroup;
import com.mallakhamb.kernel.vocabulary.Apparatus;
import com.mallakhamb.kernel.vocabulary.CompetitionType;
import com.mallakhamb.kernel.vocabulary.ElementClass;
import com.mallakhamb.kernel.vocabulary.Gender;
import com.mallakhamb.kernel.wire.UnknownWireValueException;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;

/**
 * Reads a rulebook file into a {@link Rulebook}, as the schema has it (rulebooks/rulebook.schema.json): every section
 * and field required, nothing unknown accepted, every name one of the kernel's vocabulary, every number of the right
 * kind. A file that does not fit is a {@link RulebookException} naming the JSON path.
 */
public final class RulebookReader {

    /** Top-level keys that describe the file, not the rules. */
    static final Set<String> METADATA = Set.of("generatedBy", "source");

    private RulebookReader() {}

    public static Rulebook read(String json) {
        Map<String, Object> root = object(RulebookJson.parse(json), "$");
        Map<String, Object> rules = new LinkedHashMap<>(root);
        METADATA.forEach(rules::remove);
        keys(
                rules,
                "$",
                "edition",
                "ageGroups",
                "apparatus",
                "pointCeilings",
                "elementValues",
                "difficultyRequirements",
                "tolerance",
                "time",
                "execution",
                "combinationChecklists",
                "teamChampionship");
        return new Rulebook(
                edition(object(rules.get("edition"), "$.edition")),
                ageRules(object(rules.get("ageGroups"), "$.ageGroups")),
                apparatus(object(rules.get("apparatus"), "$.apparatus")),
                ceilings(object(rules.get("pointCeilings"), "$.pointCeilings")),
                enumMap(
                        object(rules.get("elementValues"), "$.elementValues"),
                        "$.elementValues",
                        ElementClass::fromWire,
                        RulebookReader::number),
                enumMap(
                        object(rules.get("difficultyRequirements"), "$.difficultyRequirements"),
                        "$.difficultyRequirements",
                        CompetitionType::fromWire,
                        (v, p) -> requirement(object(v, p), p)),
                tolerance(object(rules.get("tolerance"), "$.tolerance")),
                time(object(rules.get("time"), "$.time")),
                new Rulebook.ExecutionRules(number(
                        only(object(rules.get("execution"), "$.execution"), "$.execution", "minimum")
                                .get("minimum"),
                        "$.execution.minimum")),
                enumMap(
                        object(rules.get("combinationChecklists"), "$.combinationChecklists"),
                        "$.combinationChecklists",
                        Apparatus::fromWire,
                        (v, p) -> list(v, p, (item, ip) -> checklistItem(object(item, ip), ip))),
                team(object(rules.get("teamChampionship"), "$.teamChampionship")));
    }

    private static Rulebook.TeamChampionship team(Map<String, Object> o) {
        String p = "$.teamChampionship";
        keys(o, p, "sizes", "defaultSize");
        Map<Integer, Integer> counted = new LinkedHashMap<>();
        object(o.get("sizes"), p + ".sizes").forEach((size, v) -> {
            String sp = p + ".sizes." + size;
            if (!size.matches("[1-9][0-9]?")) {
                throw new RulebookException(sp + ": a team size is a whole number");
            }
            Map<String, Object> entry = object(v, sp);
            keys(entry, sp, "counted");
            counted.put(Integer.parseInt(size), integer(entry.get("counted"), sp + ".counted"));
        });
        return new Rulebook.TeamChampionship(
                Collections.unmodifiableMap(counted), integer(o.get("defaultSize"), p + ".defaultSize"));
    }

    // ---- sections -----------------------------------------------------------------------------------------------

    private static Rulebook.Edition edition(Map<String, Object> o) {
        keys(o, "$.edition", "id", "label", "effectiveFrom");
        String id = string(o.get("id"), "$.edition.id");
        if (!id.matches("cop-[0-9]{4}-[0-9]{2}(-r[0-9]+)?")) {
            throw new RulebookException("$.edition.id: \"" + id + "\" is not an edition id (cop-YYYY-MM[-rN])");
        }
        String from = string(o.get("effectiveFrom"), "$.edition.effectiveFrom");
        try {
            return new Rulebook.Edition(id, string(o.get("label"), "$.edition.label"), LocalDate.parse(from));
        } catch (DateTimeParseException e) {
            throw new RulebookException("$.edition.effectiveFrom: \"" + from + "\" is not a date");
        }
    }

    private static Rulebook.AgeRules ageRules(Map<String, Object> o) {
        keys(o, "$.ageGroups", "order", "byGender", "ranges", "cutoff");
        List<AgeGroup> order = list(o.get("order"), "$.ageGroups.order", (v, p) -> bracket(v, p));
        Map<Gender, List<AgeGroup>> byGender = enumMap(
                object(o.get("byGender"), "$.ageGroups.byGender"),
                "$.ageGroups.byGender",
                Gender::fromWire,
                (v, p) -> list(v, p, (g, gp) -> bracket(g, gp)));
        Map<String, Object> rangesIn = object(o.get("ranges"), "$.ageGroups.ranges");
        Map<AgeGroup, Rulebook.AgeRange> ranges = new LinkedHashMap<>();
        rangesIn.forEach((k, v) -> {
            String p = "$.ageGroups.ranges." + k;
            Map<String, Object> r = object(v, p);
            keys(r, p, "min", "max");
            ranges.put(
                    bracket(k, p),
                    new Rulebook.AgeRange(
                            integer(r.get("min"), p + ".min"),
                            r.get("max") == null ? null : integer(r.get("max"), p + ".max")));
        });
        Map<String, Object> c = object(o.get("cutoff"), "$.ageGroups.cutoff");
        keys(c, "$.ageGroups.cutoff", "month", "day", "year");
        String year = string(c.get("year"), "$.ageGroups.cutoff.year");
        if (!year.equals("competitionStart")) {
            throw new RulebookException("$.ageGroups.cutoff.year: only \"competitionStart\" is a known measuring year");
        }
        return new Rulebook.AgeRules(
                order,
                byGender,
                Collections.unmodifiableMap(ranges),
                new Rulebook.Cutoff(
                        integer(c.get("month"), "$.ageGroups.cutoff.month"),
                        integer(c.get("day"), "$.ageGroups.cutoff.day"),
                        year));
    }

    private static AgeGroup bracket(@Nullable Object v, String p) {
        String s = string(v, p);
        AgeGroup g = new AgeGroup(s);
        if (!g.isCopBracket()) {
            throw new RulebookException(p + ": \"" + s + "\" is not a COP age bracket");
        }
        return g;
    }

    private static Rulebook.ApparatusRules apparatus(Map<String, Object> o) {
        keys(o, "$.apparatus", "all", "blockedForGenders");
        List<Apparatus> all = list(o.get("all"), "$.apparatus.all", (v, p) -> wire(v, p, Apparatus::fromWire));
        Map<Apparatus, Set<Gender>> blocked = enumMap(
                object(o.get("blockedForGenders"), "$.apparatus.blockedForGenders"),
                "$.apparatus.blockedForGenders",
                Apparatus::fromWire,
                (v, p) -> {
                    Set<Gender> set = EnumSet.noneOf(Gender.class);
                    set.addAll(list(v, p, (g, gp) -> wire(g, gp, Gender::fromWire)));
                    return Collections.unmodifiableSet(set);
                });
        return new Rulebook.ApparatusRules(all, blocked);
    }

    private static Rulebook.PointCeilings ceilings(Map<String, Object> o) {
        String p = "$.pointCeilings";
        keys(o, p, "difficulty", "combination", "execution", "bonus", "total");
        return new Rulebook.PointCeilings(
                number(o.get("difficulty"), p + ".difficulty"),
                number(o.get("combination"), p + ".combination"),
                number(o.get("execution"), p + ".execution"),
                number(o.get("bonus"), p + ".bonus"),
                number(o.get("total"), p + ".total"));
    }

    private static Rulebook.DifficultyRequirement requirement(Map<String, Object> o, String p) {
        keys(o, p, "A", "B", "C");
        return new Rulebook.DifficultyRequirement(
                integer(o.get("A"), p + ".A"), integer(o.get("B"), p + ".B"), integer(o.get("C"), p + ".C"));
    }

    private static Rulebook.Tolerance tolerance(Map<String, Object> o) {
        keys(o, "$.tolerance", "tiers", "belowMinimum");
        List<Rulebook.ToleranceTier> tiers = list(o.get("tiers"), "$.tolerance.tiers", (v, p) -> {
            Map<String, Object> t = object(v, p);
            keys(t, p, "minAverage", "allowed");
            return new Rulebook.ToleranceTier(
                    number(t.get("minAverage"), p + ".minAverage"), number(t.get("allowed"), p + ".allowed"));
        });
        return new Rulebook.Tolerance(tiers, number(o.get("belowMinimum"), "$.tolerance.belowMinimum"));
    }

    private static Rulebook.TimeRules time(Map<String, Object> o) {
        String p = "$.time";
        keys(o, p, "minimumSeconds", "limitSeconds", "deductionTiers", "maximumDeduction");
        List<Rulebook.DeductionTier> tiers = list(o.get("deductionTiers"), p + ".deductionTiers", (v, tp) -> {
            Map<String, Object> t = object(v, tp);
            keys(t, tp, "overUpToSeconds", "deduction");
            return new Rulebook.DeductionTier(
                    number(t.get("overUpToSeconds"), tp + ".overUpToSeconds"),
                    number(t.get("deduction"), tp + ".deduction"));
        });
        return new Rulebook.TimeRules(
                number(o.get("minimumSeconds"), p + ".minimumSeconds"),
                number(o.get("limitSeconds"), p + ".limitSeconds"),
                tiers,
                number(o.get("maximumDeduction"), p + ".maximumDeduction"));
    }

    private static Rulebook.ChecklistItem checklistItem(Map<String, Object> o, String p) {
        keys(o, p, "id", "rule", "penalty");
        return new Rulebook.ChecklistItem(
                integer(o.get("id"), p + ".id"),
                string(o.get("rule"), p + ".rule"),
                number(o.get("penalty"), p + ".penalty"));
    }

    // ---- shapes -------------------------------------------------------------------------------------------------

    /** Exactly these keys, in any order: a missing or an unknown one is an error. */
    private static void keys(Map<String, Object> o, String p, String... expected) {
        List<String> want = List.of(expected);
        for (String k : o.keySet()) {
            if (!want.contains(k)) {
                throw new RulebookException(p + ": unknown field \"" + k + "\"");
            }
        }
        for (String k : want) {
            if (!o.containsKey(k)) {
                throw new RulebookException(p + ": missing field \"" + k + "\"");
            }
        }
    }

    private static Map<String, Object> only(Map<String, Object> o, String p, String... expected) {
        keys(o, p, expected);
        return o;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> object(@Nullable Object v, String p) {
        if (!(v instanceof Map<?, ?> m)) {
            throw new RulebookException(p + ": expected an object");
        }
        return (Map<String, Object>) m;
    }

    private static <T> List<T> list(
            @Nullable Object v, String p, java.util.function.BiFunction<Object, String, T> item) {
        if (!(v instanceof List<?> l)) {
            throw new RulebookException(p + ": expected an array");
        }
        List<T> out = new ArrayList<>();
        for (int k = 0; k < l.size(); k++) {
            out.add(item.apply(l.get(k), p + "[" + k + "]"));
        }
        return Collections.unmodifiableList(out);
    }

    private static <K extends Enum<K>, V> Map<K, V> enumMap(
            Map<String, Object> o,
            String p,
            Function<String, K> fromWire,
            java.util.function.BiFunction<Object, String, V> value) {
        Map<K, V> out = new LinkedHashMap<>();
        o.forEach((k, v) -> out.put(wire(k, p + "." + k, fromWire), value.apply(v, p + "." + k)));
        return Collections.unmodifiableMap(out); // the file's order, not the enum's
    }

    private static <T> T wire(@Nullable Object v, String p, Function<String, T> fromWire) {
        String s = string(v, p);
        try {
            return fromWire.apply(s);
        } catch (UnknownWireValueException e) {
            throw new RulebookException(p + ": \"" + s + "\" is not a known value");
        }
    }

    private static String string(@Nullable Object v, String p) {
        if (!(v instanceof String s)) {
            throw new RulebookException(p + ": expected a string");
        }
        return s;
    }

    private static double number(@Nullable Object v, String p) {
        if (!(v instanceof Double d) || !Double.isFinite(d)) {
            throw new RulebookException(p + ": expected a number");
        }
        return d;
    }

    private static int integer(@Nullable Object v, String p) {
        double d = number(v, p);
        if (d != Math.rint(d) || Math.abs(d) > Integer.MAX_VALUE) {
            throw new RulebookException(p + ": expected a whole number");
        }
        return (int) d;
    }
}
