package com.mallakhamb.engines.eligibility;

import com.mallakhamb.engines.js.Js;
import com.mallakhamb.engines.js.JsValidationError;
import com.mallakhamb.engines.rulebook.Rulebook;
import com.mallakhamb.kernel.text.JsString;
import com.mallakhamb.kernel.vocabulary.AgeGroup;
import com.mallakhamb.kernel.vocabulary.Gender;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * Age eligibility (cop-rules.js, custom-age-groups.util.js, age-eligibility.util.js, category.util.js): the COP
 * brackets from the {@link Rulebook}, a competition's own custom groups beside them, and the 31 December rule. Inputs
 * and outputs are JS values ({@link Js}), as the stored documents and the golden vectors carry them; every function
 * is held to its {@code golden/<edition>/eligibility/<op>.jsonl}.
 */
public final class Eligibility {

    /** ALL_AGES: a category's age group when Competition II runs as one final per gender. */
    public static final String ALL_AGES = AgeGroup.ALL_AGES.wire();

    /** CUSTOM_AGE_GROUP_PREFIX and CUSTOM_AGE_GROUP_RE (product rules, not the COP's). */
    static final String CUSTOM_PREFIX = "Custom";

    static final Pattern CUSTOM_KEY = Pattern.compile("Custom[A-Za-z0-9]{1,40}");
    public static final int MAX_CUSTOM_AGE_GROUPS = 20;
    static final int CUSTOM_AGE_GROUP_LABEL_MAX = 40;
    static final int CUSTOM_AGE_MAX = 99;

    private static final double INFINITY = Double.POSITIVE_INFINITY;

    private Eligibility() {}

    // ---- COP brackets ---------------------------------------------------------------------------------------------

    /** {@code AGE_GROUPS_BY_GENDER[gender]}: the list, or null for anything that is not exactly a gender. */
    private static @Nullable List<AgeGroup> bracketsOf(Rulebook r, @Nullable Object gender) {
        if (!(gender instanceof String g)) {
            return null;
        }
        for (Gender x : Gender.values()) {
            if (x.wire().equals(g)) {
                return r.ageGroups().byGender().get(x);
            }
        }
        return null;
    }

    /** {@code AGE_GROUP_RANGES[group]}, as {min, max} with max Infinity for an open bracket; null if not a bracket. */
    private static double @Nullable [] copRange(Rulebook r, @Nullable Object group) {
        if (!(group instanceof String g)) {
            return null;
        }
        for (Map.Entry<AgeGroup, Rulebook.AgeRange> e : r.ageGroups().ranges().entrySet()) {
            if (e.getKey().wire().equals(g)) {
                Rulebook.AgeRange range = e.getValue();
                return new double[] {range.min(), range.max() == null ? INFINITY : range.max()};
            }
        }
        return null;
    }

    /** {@code ageCutoffYear(competition)}: the UTC year of its start date, or null. */
    public static @Nullable Object ageCutoffYear(@Nullable Object competition) {
        Object start = Js.get(competition, "startDate");
        if (!Js.truthy(start)) {
            return null;
        }
        Js.JsDateValue d = Js.newDate(start);
        return d.isValid() ? (Object) Js.utcFullYear(d) : null;
    }

    /** {@code ageOnCutoff(dateOfBirth, cutoffYear)}: the age on 31 December of that year, or null. */
    public static @Nullable Object ageOnCutoff(@Nullable Object dateOfBirth, @Nullable Object cutoffYear) {
        Js.JsDateValue dob = Js.truthy(dateOfBirth) ? Js.newDate(dateOfBirth) : null;
        if (dob == null || !dob.isValid() || !Js.isInteger(cutoffYear)) {
            return null;
        }
        return Js.num(cutoffYear) - Js.utcFullYear(dob);
    }

    /** {@code lowestAgeGroup(age, gender)}: the youngest bracket of the gender that admits the age, or null. */
    public static @Nullable Object lowestAgeGroup(Rulebook r, @Nullable Object age, @Nullable Object gender) {
        List<AgeGroup> list = bracketsOf(r, gender);
        if (list == null || !Js.isFiniteNumber(age) || Js.num(age) < 0) {
            return null;
        }
        double a = Js.num(age);
        for (AgeGroup g : list) {
            double[] range = copRange(r, g.wire());
            if (range != null && a >= range[0] && a <= range[1]) {
                return g.wire();
            }
        }
        return null;
    }

    // ---- custom groups --------------------------------------------------------------------------------------------

    /** {@code isCustomAgeGroup(value)}. */
    public static boolean isCustomAgeGroup(@Nullable Object value) {
        return value instanceof String s && CUSTOM_KEY.matcher(s).matches();
    }

    /** {@code customAgeGroupsOf(source)}: the competition's (or the list's) definitions that carry a custom key. */
    public static List<Object> customAgeGroupsOf(@Nullable Object source) {
        Object list = source instanceof List<?> ? source : Js.get(source, "customAgeGroups");
        List<Object> out = new ArrayList<>();
        if (list instanceof List<?> l) {
            for (Object d : l) {
                if (Js.truthy(d) && isCustomAgeGroup(Js.get(d, "key"))) {
                    out.add(d);
                }
            }
        }
        return out;
    }

    private static @Nullable Object findCustom(@Nullable Object group, @Nullable Object custom) {
        for (Object d : customAgeGroupsOf(custom)) {
            if (Js.strictEquals(Js.get(d, "key"), group)) {
                return d;
            }
        }
        return null;
    }

    /** {@code ageOrNull(value)}: null for null, undefined and '', else Number(value). */
    private static @Nullable Double ageOrNull(@Nullable Object value) {
        if (Js.isNullish(value) || "".equals(value)) {
            return null;
        }
        return Js.toNumber(value);
    }

    /** {@code ageGroupRange(group, custom)} as {min, max}; null for an unknown group. */
    static double @Nullable [] range(Rulebook r, @Nullable Object group, @Nullable Object custom) {
        double[] cop = copRange(r, group);
        if (cop != null) {
            return cop;
        }
        Object def = findCustom(group, custom);
        if (def == null) {
            return null;
        }
        Double min = ageOrNull(Js.get(def, "minAge"));
        Double max = ageOrNull(Js.get(def, "maxAge"));
        return new double[] {
            min != null && Double.isFinite(min) ? min : 0, max != null && Double.isFinite(max) ? max : INFINITY
        };
    }

    /** {@code ageGroupRange(group, custom)}: {@code {min, max}} (max Infinity when open), or null. */
    public static @Nullable Object ageGroupRange(Rulebook r, @Nullable Object group, @Nullable Object custom) {
        double[] range = range(r, group, Js.isUndefined(custom) ? List.of() : custom);
        if (range == null) {
            return null;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("min", range[0]);
        out.put("max", range[1]);
        return out;
    }

    /** {@code ageGroupSortKey(group, custom)}. */
    static double sortKey(Rulebook r, @Nullable Object group, @Nullable Object custom) {
        double[] range = range(r, group, custom);
        if (range == null) {
            return 100000;
        }
        double base = Double.isFinite(range[1]) ? range[1] : 1000 + range[0];
        return base * 2 + (copRange(r, group) != null ? 0 : 1);
    }

    /** {@code sortAgeGroups(groups, custom)}: youngest first, a new list (a stable sort). */
    public static List<Object> sortAgeGroups(Rulebook r, @Nullable Object groups, @Nullable Object custom) {
        Object c = Js.isUndefined(custom) ? List.of() : custom;
        List<Object> out = new ArrayList<>(Js.truthy(groups) && groups instanceof List<?> l ? l : List.of());
        out.sort((a, b) -> Double.compare(sortKey(r, a, c), sortKey(r, b, c)));
        return out;
    }

    private static final Pattern LETTER_DIGIT = Pattern.compile("([a-zA-Z])(\\d)");
    private static final Pattern DIGIT_LETTER = Pattern.compile("(\\d)([a-zA-Z])");
    private static final Pattern COP_LABEL = Pattern.compile("^(Under|Above)(\\d+)$");

    /** {@code ageGroupLabel(group, custom)}: 'Under12' is 'Under 12'; a custom key its name (or a readable key). */
    public static String ageGroupLabel(@Nullable Object group, @Nullable Object custom) {
        if (ALL_AGES.equals(group)) {
            return "All ages";
        }
        Object def = findCustom(group, Js.isUndefined(custom) ? List.of() : custom);
        Object label = def == null ? Js.UNDEFINED : Js.get(def, "label");
        if (Js.truthy(label)) {
            return Js.string(label);
        }
        String text = Js.string(Js.truthy(group) ? group : "");
        if (isCustomAgeGroup(text)) {
            String rest = text.substring(CUSTOM_PREFIX.length());
            rest = LETTER_DIGIT.matcher(rest).replaceAll("$1 $2");
            return DIGIT_LETTER.matcher(rest).replaceAll("$1 $2");
        }
        return COP_LABEL.matcher(text).replaceFirst("$1 $2");
    }

    private static final Pattern NOT_LATIN_ALNUM = Pattern.compile("[^A-Za-z0-9]");

    /** {@code customAgeGroupKey(label, taken)}: 'Under 11' is 'CustomUnder11'; a taken one gets x2, x3, ... */
    public static String customAgeGroupKey(@Nullable Object label, @Nullable Object taken) {
        Set<String> used = new HashSet<>();
        if (taken instanceof List<?> l) {
            for (Object t : l) {
                if (t instanceof String s) {
                    used.add(s);
                }
            }
        }
        String letters = NOT_LATIN_ALNUM
                .matcher(Js.string(Js.truthy(label) ? label : ""))
                .replaceAll("");
        String stem = letters.isEmpty() ? "Group" : letters;
        stem = CUSTOM_PREFIX + (stem.length() > 30 ? stem.substring(0, 30) : stem);
        if (!used.contains(stem)) {
            return stem;
        }
        for (int n = 2; ; n++) {
            String key = stem + "x" + n;
            if (!used.contains(key)) {
                return key;
            }
        }
    }

    /**
     * {@code eligibleAgeGroups(age, gender, offered, custom)}: the COP brackets from the player's lowest up (they may
     * play up, never down) and each custom group whose range admits them, youngest first; narrowed to
     * {@code offered} when it is a list.
     */
    public static List<Object> eligibleAgeGroups(
            Rulebook r,
            @Nullable Object age,
            @Nullable Object gender,
            @Nullable Object offered,
            @Nullable Object custom) {
        Object c = Js.isUndefined(custom) ? List.of() : custom;
        List<AgeGroup> list = bracketsOf(r, gender);
        if (list == null || !Js.isFiniteNumber(age) || Js.num(age) < 0) {
            return new ArrayList<>();
        }
        double a = Js.num(age);
        Object lowest = lowestAgeGroup(r, age, gender);
        List<Object> cop = new ArrayList<>();
        if (lowest != null) {
            boolean from = false;
            for (AgeGroup g : list) {
                from |= g.wire().equals(lowest);
                if (from) {
                    cop.add(g.wire());
                }
            }
        }
        List<Object> own = new ArrayList<>();
        for (Object def : customAgeGroupsOf(c)) {
            double[] range = range(r, Js.get(def, "key"), c);
            if (range != null && a >= range[0] && a <= range[1]) {
                own.add(Js.get(def, "key"));
            }
        }
        List<Object> all = cop;
        if (!own.isEmpty()) {
            List<Object> both = new ArrayList<>(cop);
            both.addAll(own);
            all = sortAgeGroups(r, both, c);
        }
        if (offered instanceof List<?> o) {
            List<Object> narrowed = new ArrayList<>();
            for (Object g : all) {
                if (Js.includes(o, g)) {
                    narrowed.add(g);
                }
            }
            return narrowed;
        }
        return all;
    }

    // ---- a competition's custom groups -----------------------------------------------------------------------------

    /** {@code readAge(value, what, label)}: null when blank; a whole number 0-99, or a ValidationError. */
    private static @Nullable Double readAge(@Nullable Object value, String what, String label) {
        if (Js.isNullish(value) || "".equals(value)) {
            return null;
        }
        double n = Js.toNumber(value);
        if (!Double.isFinite(n) || n != Math.rint(n) || n < 0 || n > CUSTOM_AGE_MAX) {
            throw new JsValidationError(label + ": " + what + " must be a whole number from 0 to " + CUSTOM_AGE_MAX);
        }
        return n;
    }

    /** JS {@code s.replace(/\s+/g, ' ')}. */
    private static String collapseSpaces(String s) {
        StringBuilder out = new StringBuilder();
        boolean inSpace = false;
        for (int k = 0; k < s.length(); k++) {
            char ch = s.charAt(k);
            if (JsString.isWhitespace(ch)) {
                if (!inSpace) {
                    out.append(' ');
                }
                inSpace = true;
            } else {
                out.append(ch);
                inSpace = false;
            }
        }
        return out.toString();
    }

    /**
     * {@code normalizeCustomAgeGroups(list)}: each definition cleaned (a name of 1-40 characters, no {@code <}/{@code >},
     * unique without case; ages whole 0-99, min not above max; a key kept if valid, else made from the name), or a
     * ValidationError saying what is wrong.
     */
    public static List<Object> normalizeCustomAgeGroups(@Nullable Object list) {
        if (Js.isNullish(list)) {
            return new ArrayList<>();
        }
        if (!(list instanceof List<?> l)) {
            throw new JsValidationError("Custom age groups must be a list");
        }
        if (l.size() > MAX_CUSTOM_AGE_GROUPS) {
            throw new JsValidationError("At most " + MAX_CUSTOM_AGE_GROUPS + " custom age groups per competition");
        }
        List<Map<String, Object>> out = new ArrayList<>();
        Set<String> labels = new HashSet<>();
        for (Object raw : l) {
            Object rawLabel = Js.get(raw, "label");
            String label = JsString.trim(collapseSpaces(Js.string(Js.isNullish(rawLabel) ? "" : rawLabel)));
            if (label.isEmpty()) {
                throw new JsValidationError("Every custom age group needs a name");
            }
            if (label.length() > CUSTOM_AGE_GROUP_LABEL_MAX) {
                throw new JsValidationError("\"" + label.substring(0, 20) + "…\" is too long — at most "
                        + CUSTOM_AGE_GROUP_LABEL_MAX + " characters");
            }
            if (label.indexOf('<') >= 0 || label.indexOf('>') >= 0) {
                throw new JsValidationError(label + ": < and > are not allowed in a name");
            }
            String lower = label.toLowerCase(Locale.ROOT);
            if (labels.contains(lower)) {
                throw new JsValidationError("Two custom age groups are both called \"" + label + "\"");
            }
            labels.add(lower);
            Double minAge = readAge(Js.get(raw, "minAge"), "the minimum age", label);
            Double maxAge = readAge(Js.get(raw, "maxAge"), "the maximum age", label);
            if (minAge != null && maxAge != null && minAge > maxAge) {
                throw new JsValidationError(label + ": the minimum age (" + Js.string(minAge)
                        + ") is above the maximum (" + Js.string(maxAge) + ")");
            }
            Object rawKey = Js.get(raw, "key");
            String key = Js.truthy(rawKey) ? Js.string(rawKey) : null;
            if (key != null && !isCustomAgeGroup(key)) {
                throw new JsValidationError(label + ": invalid key");
            }
            Map<String, Object> def = new LinkedHashMap<>();
            def.put("key", key);
            def.put("label", label);
            def.put("minAge", minAge);
            def.put("maxAge", maxAge);
            out.add(def);
        }
        List<Object> taken = new ArrayList<>();
        for (Map<String, Object> def : out) {
            Object key = def.get("key");
            if (key == null) {
                continue;
            }
            if (taken.contains(key)) {
                throw new JsValidationError(def.get("label") + ": duplicate key");
            }
            taken.add(key);
        }
        for (Map<String, Object> def : out) {
            if (def.get("key") != null) {
                continue;
            }
            String key = customAgeGroupKey(def.get("label"), taken);
            def.put("key", key);
            taken.add(key);
        }
        return new ArrayList<>(out);
    }

    // ---- a player's entry ------------------------------------------------------------------------------------------

    /**
     * {@code checkAgeGroup({ dateOfBirth, gender, ageGroup, competition, cutoffYear })}: may this player enter this age
     * group? {@code {ok, age, cutoffYear, lowest, eligible, problem}}. Without a cutoff year, the competition's start
     * year, else the current UTC year ({@code thisYear}, from the caller's clock).
     */
    public static Map<String, Object> checkAgeGroup(Rulebook r, @Nullable Object args, double thisYear) {
        Object dateOfBirth = Js.get(args, "dateOfBirth");
        Object gender = Js.get(args, "gender");
        Object ageGroup = Js.get(args, "ageGroup");
        Object competition = Js.get(args, "competition");
        if (Js.isUndefined(competition)) {
            competition = null;
        }
        Object cutoffYear = Js.get(args, "cutoffYear");
        if (Js.isUndefined(cutoffYear)) {
            cutoffYear = null;
        }
        Object year = cutoffYear;
        if (Js.isNullish(year)) {
            year = ageCutoffYear(competition);
        }
        if (Js.isNullish(year)) {
            year = thisYear;
        }
        Object age = ageOnCutoff(dateOfBirth, year);
        Map<String, Object> out = new LinkedHashMap<>();
        if (age == null || !Js.truthy(ageGroup) || !Js.truthy(gender)) {
            out.put("ok", true);
            out.put("age", age);
            out.put("cutoffYear", year);
            out.put("lowest", null);
            out.put("eligible", new ArrayList<>());
            out.put("problem", null);
            return out;
        }
        List<Object> custom = customAgeGroupsOf(competition);
        Object lowest = lowestAgeGroup(r, age, gender);
        List<Object> eligible = eligibleAgeGroups(r, age, gender, Js.UNDEFINED, custom);
        boolean ok = Js.includes(eligible, ageGroup);
        String problem = null;
        if (!ok) {
            double[] range = range(r, ageGroup, custom);
            String label = ageGroupLabel(ageGroup, customAgeGroupsOf(competition));
            if (range == null) {
                problem = label + " is not an age group of this competition";
            } else if (isCustomAgeGroup(ageGroup) && Js.num(age) < range[0]) {
                problem = "too young for " + label;
            } else {
                problem = "too old for " + label;
            }
        }
        out.put("ok", ok);
        out.put("age", age);
        out.put("cutoffYear", year);
        out.put("lowest", lowest);
        out.put("eligible", eligible);
        out.put("problem", problem);
        return out;
    }

    // ---- categories ------------------------------------------------------------------------------------------------

    /** {@code runsAllAges(competition)}: Competition II as one All ages final per gender. */
    public static boolean runsAllAges(@Nullable Object competition) {
        Object types = Js.get(competition, "competitionTypes");
        List<?> list = Js.truthy(types) && types instanceof List<?> l ? l : List.of();
        return Js.includes(list, "competition_2")
                && !Js.truthy(Js.get(competition, "legacyFinals"))
                && !Boolean.TRUE.equals(Js.get(competition, "perAgeGroupFinals"));
    }

    /** {@code categoryAgeGroups(competition, gender)}: the meet's own for the gender, plus All ages when it runs one. */
    public static List<Object> categoryAgeGroups(@Nullable Object competition, @Nullable Object gender) {
        Object groups = Js.get(competition, "ageGroups");
        List<Object> own = new ArrayList<>();
        for (Object g : Js.truthy(groups) && groups instanceof List<?> l ? l : List.of()) {
            if (!Js.truthy(gender) || Js.strictEquals(Js.get(g, "gender"), gender)) {
                own.add(Js.get(g, "ageGroup"));
            }
        }
        if (runsAllAges(competition)) {
            own.add(ALL_AGES);
        }
        return own;
    }

    /** cop-rules.js {@code toCompetitionTypeSlug}: a display form or a slug; anything else competition_1. */
    static String toCompetitionTypeSlug(@Nullable Object type) {
        if (type instanceof String s) {
            switch (s) {
                case "Competition I", "competition_1" -> {
                    return "competition_1";
                }
                case "Competition II", "competition_2" -> {
                    return "competition_2";
                }
                case "Competition III", "competition_3" -> {
                    return "competition_3";
                }
                default -> {
                    return "competition_1";
                }
            }
        }
        return "competition_1";
    }

    /** apparatus.util.js {@code toList(value)}: trimmed, non-blank strings. */
    static List<String> toList(@Nullable Object value) {
        List<String> out = new ArrayList<>();
        if (value instanceof String s) {
            String t = JsString.trim(s);
            if (!t.isEmpty()) {
                out.add(t);
            }
        } else if (value instanceof List<?> l) {
            for (Object e : l) {
                if (e instanceof String s && !JsString.trim(s).isEmpty()) {
                    out.add(JsString.trim(s));
                }
            }
        }
        return out;
    }

    /** apparatus.util.js {@code apparatusList(value, competitionType)}. */
    public static List<String> apparatusList(@Nullable Object value, @Nullable String competitionType) {
        if (value instanceof String || value instanceof List<?>) {
            return toList(value);
        }
        if (value instanceof Map<?, ?> m) {
            if (competitionType != null && !competitionType.isEmpty()) {
                return toList(Js.get(m, competitionType));
            }
            List<String> out = new ArrayList<>();
            m.values().forEach(v -> out.addAll(toList(v)));
            return out;
        }
        return new ArrayList<>();
    }

    /** {@code entryInCompetition(entry, competitionType, apparatus)}: is this squad entry in that competition? */
    public static boolean entryInCompetition(
            @Nullable Object entry, @Nullable Object competitionType, @Nullable Object apparatus) {
        if (!Js.truthy(competitionType)) {
            return true;
        }
        String slug = toCompetitionTypeSlug(competitionType);
        if (slug.equals("competition_1")) {
            return true;
        }
        List<String> list = apparatusList(Js.get(entry, "apparatus"), slug);
        return Js.truthy(apparatus) ? Js.includes(list, apparatus) : !list.isEmpty();
    }
}
