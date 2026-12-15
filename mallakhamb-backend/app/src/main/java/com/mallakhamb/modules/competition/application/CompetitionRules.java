package com.mallakhamb.modules.competition.application;

import com.mallakhamb.engines.eligibility.Eligibility;
import com.mallakhamb.engines.js.JsValidationError;
import com.mallakhamb.engines.rulebook.Rulebook;
import com.mallakhamb.kernel.vocabulary.AgeGroup;
import com.mallakhamb.kernel.vocabulary.Apparatus;
import com.mallakhamb.kernel.vocabulary.CompetitionType;
import com.mallakhamb.kernel.vocabulary.Gender;
import com.mallakhamb.platform.error.ApiException;
import com.mallakhamb.platform.error.ErrorCode;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.web.validation.Sanitize;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * What competition.service.js runs on a body before it writes: sanitizeCompetitionData, stripSuperAdminFeeFields,
 * applyApparatusByGender (utils/data/competition-apparatus.util.js) and applyAgeGroups
 * (utils/data/custom-age-groups.util.js). Each takes the body as {@code req.body} holds it and returns the new one.
 */
final class CompetitionRules {

    private CompetitionRules() {}

    /** SUPERADMIN_ONLY_FEE_FIELDS: the Super Admin's own route sets these. */
    static final List<String> SUPERADMIN_ONLY_FEE_FIELDS =
            List.of("registrationOpenDate", "feeDueDate", "lateFee", "customAgeGroups");

    private static ApiException invalid(String message, Map<String, ?> details) {
        return ApiException.of(ErrorCode.VALIDATION_ERROR, message, details);
    }

    /** sanitizeCompetitionData: a copy with {@code name}/{@code place} by sanitizeName, the texts by sanitizeText. */
    static Map<String, Object> sanitize(Map<String, Object> data) {
        Map<String, Object> out = new LinkedHashMap<>(data);
        for (String k : List.of("name", "place")) {
            if (out.containsKey(k)) {
                out.put(k, Sanitize.name(out.get(k)));
            }
        }
        for (String k : List.of("description", "venue")) {
            if (out.containsKey(k)) {
                out.put(k, Sanitize.text(out.get(k)));
            }
        }
        return out;
    }

    /** stripSuperAdminFeeFields. */
    static Map<String, Object> stripFeeFields(Map<String, Object> data) {
        Map<String, Object> out = new LinkedHashMap<>(data);
        SUPERADMIN_ONLY_FEE_FIELDS.forEach(out::remove);
        return out;
    }

    // ---- apparatus by gender
    // -----------------------------------------------------------------------------------------

    private static ApiException apparatusError(String message) {
        return ApiException.withDetailText(ErrorCode.VALIDATION_ERROR, message, "apparatusByGender");
    }

    /** {@code tidy(list)}: the known apparatus in the list, in the COP's order, once each. */
    private static List<String> tidy(Rulebook r, @Nullable Object list) {
        Set<Object> set = list instanceof List<?> l ? new HashSet<>(l) : Set.of();
        List<String> out = new ArrayList<>();
        for (Apparatus a : r.apparatus().all()) {
            if (set.contains(a.wire())) {
                out.add(a.wire());
            }
        }
        return out;
    }

    private static boolean allowedFor(Rulebook r, String apparatus, Gender gender) {
        for (Apparatus a : r.apparatus().all()) {
            if (a.wire().equals(apparatus)) {
                return !r.apparatus()
                        .blockedForGenders()
                        .getOrDefault(a, Set.of())
                        .contains(gender);
            }
        }
        return true;
    }

    /** applyApparatusByGender(body, fallbackTypes): {@code apparatusByGender} checked, {@code apparatusConfig} from it. */
    static Map<String, Object> applyApparatusByGender(
            Rulebook r, Map<String, Object> body, @Nullable Object fallbackTypes) {
        if (!body.containsKey("apparatusByGender")) {
            return body;
        }
        Object value = body.get("apparatusByGender");
        if (!(value instanceof Map<?, ?> byType)) {
            throw apparatusError("apparatusByGender must be an object keyed by competition type");
        }
        Object given = body.get("competitionTypes") instanceof List<?> l ? l : fallbackTypes;
        Set<String> slugs = new LinkedHashSet<>();
        Arrays.stream(CompetitionType.values()).forEach(t -> slugs.add(t.wire()));
        List<String> types = new ArrayList<>();
        if (given instanceof List<?> l) {
            for (Object t : l) {
                if (t instanceof String s && slugs.contains(s)) {
                    types.add(s);
                }
            }
        }
        for (Object key : byType.keySet()) {
            if (!slugs.contains(String.valueOf(key))) {
                throw apparatusError("Invalid competition type in apparatusByGender: " + key);
            }
        }
        Map<String, Object> apparatusByGender = new LinkedHashMap<>();
        Map<String, Object> apparatusConfig = new LinkedHashMap<>();
        for (String type : types) {
            Object raw = byType.get(type);
            Object entry = JsValues.truthy(raw) ? raw : new LinkedHashMap<>();
            if (!(entry instanceof Map<?, ?> perType)) {
                throw apparatusError("apparatusByGender." + type + " must be { Male: [...], Female: [...] }");
            }
            String label = CompetitionType.fromWire(type).display();
            Map<String, Object> perGender = new LinkedHashMap<>();
            List<String> both = new ArrayList<>();
            for (Gender gender : Gender.values()) {
                Object list = perType.get(gender.wire());
                list = list == null ? List.of() : list; // entry[gender] ?? []
                if (!(list instanceof List<?> names)) {
                    throw apparatusError("apparatusByGender." + type + "." + gender.wire() + " must be a list");
                }
                for (Object name : names) {
                    if (r.apparatus().all().stream().noneMatch(a -> a.wire().equals(name))) {
                        throw apparatusError("Invalid apparatus \"" + JsValues.string(name) + "\" for " + label + " "
                                + gender.wire());
                    }
                }
                for (Object name : names) {
                    if (!allowedFor(r, (String) name, gender)) {
                        throw apparatusError(name + " is not part of the "
                                + gender.wire().toLowerCase(Locale.ROOT) + " events (COP §11)");
                    }
                }
                List<String> tidied = tidy(r, names);
                perGender.put(gender.wire(), tidied);
                both.addAll(tidied);
            }
            List<String> union = tidy(r, both);
            if (union.isEmpty()) {
                throw apparatusError("Select at least one apparatus for " + label);
            }
            apparatusByGender.put(type, perGender);
            apparatusConfig.put(type, union);
        }
        Map<String, Object> out = new LinkedHashMap<>(body);
        out.put("apparatusByGender", apparatusByGender);
        out.put("apparatusConfig", apparatusConfig);
        return out;
    }

    // ---- age groups
    // --------------------------------------------------------------------------------------------------

    private static ApiException customError(String message) {
        return invalid(message, Map.of("field", "customAgeGroups"));
    }

    private static ApiException groupsError(String message) {
        return invalid(message, Map.of("field", "ageGroups"));
    }

    @SuppressWarnings("unchecked")
    private static List<Object> listOf(@Nullable Object v) {
        return v instanceof List<?> l ? (List<Object>) l : List.of();
    }

    /**
     * applyAgeGroups(body, existing): a sent {@code customAgeGroups} normalised (a removed group still entered is
     * refused); {@code ageGroups} (sent, else stored) checked against the COP brackets and the meet's own groups,
     * duplicates dropped; a custom group named like a COP bracket of its gender refused.
     */
    static Map<String, Object> applyAgeGroups(
            Rulebook r, Map<String, Object> input, @Nullable Map<String, Object> existing) {
        boolean sentCustom = input.containsKey("customAgeGroups");
        boolean sentGroups = input.containsKey("ageGroups");
        if (!sentCustom && !sentGroups) {
            return input;
        }
        Map<String, Object> body = new LinkedHashMap<>(input);
        Map<String, Object> stored = existing == null ? Map.of() : existing;
        List<Object> before = new ArrayList<>();
        for (Object d : listOf(stored.get("customAgeGroups"))) {
            if (Eligibility.isCustomAgeGroup(JsValues.get(d, "key"))) {
                before.add(d);
            }
        }
        List<Object> custom = before;
        if (sentCustom) {
            try {
                custom = Eligibility.normalizeCustomAgeGroups(body.get("customAgeGroups"));
            } catch (JsValidationError e) {
                throw customError(String.valueOf(e.getMessage()));
            }
            Set<Object> kept = new HashSet<>();
            custom.forEach(d -> kept.add(JsValues.get(d, "key")));
            List<Object> removed = before.stream()
                    .filter(d -> !kept.contains(JsValues.get(d, "key")))
                    .toList();
            if (!removed.isEmpty()) {
                Map<Object, Integer> inUse = new LinkedHashMap<>();
                for (Object rt : listOf(stored.get("registeredTeams"))) {
                    for (Object p : listOf(JsValues.get(rt, "players"))) {
                        Object group = JsValues.get(p, "ageGroup");
                        if (removed.stream().anyMatch(d -> java.util.Objects.equals(JsValues.get(d, "key"), group))) {
                            inUse.merge(group, 1, Integer::sum);
                        }
                    }
                }
                if (!inUse.isEmpty()) {
                    Map.Entry<Object, Integer> first =
                            inUse.entrySet().iterator().next();
                    Object def = removed.stream()
                            .filter(d -> java.util.Objects.equals(JsValues.get(d, "key"), first.getKey()))
                            .findFirst()
                            .orElseThrow();
                    int count = first.getValue();
                    Map<String, Object> details = new LinkedHashMap<>();
                    details.put("field", "customAgeGroups");
                    details.put("reason", "CUSTOM_AGE_GROUP_IN_USE");
                    throw invalid(
                            JsValues.string(JsValues.get(def, "label")) + " still has " + count + " player"
                                    + (count == 1 ? "" : "s")
                                    + " entered — move them to another age group before removing it",
                            details);
                }
            }
            body.put("customAgeGroups", custom);
        }
        Set<Object> keys = new HashSet<>();
        custom.forEach(d -> keys.add(JsValues.get(d, "key")));
        Object source = sentGroups ? body.get("ageGroups") : stored.getOrDefault("ageGroups", List.of());
        if (source != null && !(source instanceof List<?>)) {
            throw groupsError("Age groups must be an array");
        }
        Set<String> genders = new LinkedHashSet<>();
        Arrays.stream(Gender.values()).forEach(g -> genders.add(g.wire()));
        Set<String> seen = new HashSet<>();
        List<Object> groups = new ArrayList<>();
        for (Object row : listOf(source)) {
            Object gender = JsValues.get(row, "gender");
            Object ageGroup = JsValues.get(row, "ageGroup");
            if (!(gender instanceof String g) || !genders.contains(g)) {
                throw groupsError("Invalid gender in age groups");
            }
            if (Eligibility.isCustomAgeGroup(ageGroup)) {
                if (!keys.contains(ageGroup)) {
                    boolean justRemoved = sentCustom
                            && before.stream()
                                    .anyMatch(d -> java.util.Objects.equals(JsValues.get(d, "key"), ageGroup));
                    if (sentGroups && !justRemoved) {
                        throw groupsError("Age group " + ageGroup + " is not defined for this competition");
                    }
                    continue;
                }
            } else if (r.ageGroups().order().stream().noneMatch(a -> a.wire().equals(ageGroup))) {
                throw groupsError("Invalid age group in age groups");
            }
            if (!seen.add(g + ":" + ageGroup)) {
                continue;
            }
            Map<String, Object> group = new LinkedHashMap<>();
            group.put("gender", g);
            group.put("ageGroup", ageGroup);
            groups.add(group);
        }
        body.put("ageGroups", groups);
        Map<Object, String> names = new HashMap<>();
        custom.forEach(d -> names.put(
                JsValues.get(d, "key"),
                JsValues.string(JsValues.get(d, "label")).toLowerCase(Locale.ROOT)));
        for (Object group : groups) {
            String label = names.get(JsValues.get(group, "ageGroup"));
            if (label == null) {
                continue;
            }
            Gender gender = Gender.fromWire(JsValues.string(JsValues.get(group, "gender")));
            for (AgeGroup k : r.ageGroups().byGender().getOrDefault(gender, List.of())) {
                if (Eligibility.ageGroupLabel(k.wire(), null)
                        .toLowerCase(Locale.ROOT)
                        .equals(label)) {
                    throw customError("\"" + label + "\" is already a COP age group for "
                            + (gender == Gender.MALE ? "Boys" : "Girls") + " — tick it in the grid instead");
                }
            }
        }
        return body;
    }
}
