package com.mallakhamb.modules.competition.web;

import static com.mallakhamb.platform.web.validation.BodyChain.body;

import com.mallakhamb.engines.eligibility.Eligibility;
import com.mallakhamb.kernel.time.JsDate;
import com.mallakhamb.kernel.vocabulary.AgeGroup;
import com.mallakhamb.kernel.vocabulary.Apparatus;
import com.mallakhamb.kernel.vocabulary.CompetitionLevel;
import com.mallakhamb.kernel.vocabulary.CompetitionStatus;
import com.mallakhamb.kernel.vocabulary.CompetitionType;
import com.mallakhamb.kernel.vocabulary.Gender;
import com.mallakhamb.kernel.wire.WireEnum;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.web.validation.BodyChain;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/** validators/competition.validator.js: createCompetition, updateCompetition, updateCompetitionStatus. */
final class CompetitionValidators {

    private CompetitionValidators() {}

    private static List<String> wires(WireEnum[] values) {
        return Arrays.stream(values).map(WireEnum::wire).toList();
    }

    static final List<String> LEVELS = wires(CompetitionLevel.values());
    static final List<String> STATUSES = wires(CompetitionStatus.values());
    private static final List<String> TYPES = wires(CompetitionType.values());
    private static final List<String> APPARATUS = wires(Apparatus.values());
    private static final List<String> GENDERS = wires(Gender.values());
    private static final String STATUS_MESSAGE = "Status must be upcoming, ongoing, or completed";

    /** {@code new Date(value)} as a number, for the date comparisons (NaN when it does not read). */
    private static double time(@Nullable Object value) {
        if (value == null) {
            return 0;
        }
        if (value instanceof Date d) {
            return d.getTime();
        }
        try {
            return JsDate.parse(JsValues.string(value), java.time.ZoneId.systemDefault());
        } catch (JsDate.UnsupportedDateFormatException e) {
            return Double.NaN;
        }
    }

    /** {@code Object.entries(value)}: a map's entries; a string's or an array's by index; nothing otherwise. */
    private static List<Map.Entry<String, @Nullable Object>> entries(@Nullable Object value) {
        List<Map.Entry<String, @Nullable Object>> out = new ArrayList<>();
        if (value instanceof Map<?, ?> m) {
            m.forEach((k, v) -> out.add(new java.util.AbstractMap.SimpleEntry<>(String.valueOf(k), v)));
        } else if (value instanceof List<?> l) {
            for (int i = 0; i < l.size(); i++) {
                out.add(new java.util.AbstractMap.SimpleEntry<>(String.valueOf(i), l.get(i)));
            }
        } else if (value instanceof String s) {
            for (int i = 0; i < s.length(); i++) {
                out.add(new java.util.AbstractMap.SimpleEntry<>(String.valueOf(i), String.valueOf(s.charAt(i))));
            }
        }
        return out;
    }

    /** competitionTypes' custom: every one a known type ({@code value.every} on a non-array throws as JS does). */
    private static boolean knownTypes(@Nullable Object value) {
        if (value == null || value == BodyChain.UNDEFINED) {
            throw new BodyChain.JsError(
                    "Cannot read properties of " + (value == null ? "null" : "undefined") + " (reading 'every')");
        }
        if (!(value instanceof List<?> l)) {
            throw new BodyChain.JsError("value.every is not a function");
        }
        if (!l.stream().allMatch(TYPES::contains)) {
            throw new BodyChain.JsError("Invalid competition type");
        }
        return true;
    }

    /** apparatusConfig's custom: each key a type, each value a non-empty list of known apparatus. */
    private static boolean apparatusConfig(@Nullable Object value) {
        if (!JsValues.truthy(value)) {
            return true;
        }
        for (Map.Entry<String, @Nullable Object> e : entries(value)) {
            String type = e.getKey();
            Object apps = e.getValue();
            if (!TYPES.contains(type)) {
                throw new BodyChain.JsError("Invalid competition type key in apparatusConfig: " + type);
            }
            if (!(apps instanceof List<?> l)) {
                throw new BodyChain.JsError("Apparatus list for " + type + " must be an array");
            }
            if (l.isEmpty()) {
                throw new BodyChain.JsError("At least one apparatus must be selected for " + type);
            }
            if (!l.stream().allMatch(APPARATUS::contains)) {
                throw new BodyChain.JsError("Invalid apparatus in " + type);
            }
        }
        return true;
    }

    /** {@code isAgeGroup(value)}: a COP bracket or a custom key. */
    private static boolean isAgeGroup(@Nullable Object value) {
        return AgeGroup.COP_BRACKETS.stream().anyMatch(a -> a.wire().equals(value))
                || Eligibility.isCustomAgeGroup(value);
    }

    /** {@code group.<key>} as JS reads it: a TypeError on null or undefined. */
    private static @Nullable Object read(@Nullable Object group, String key) {
        if (group == null) {
            throw new BodyChain.JsError("Cannot read properties of null (reading '" + key + "')");
        }
        return JsValues.get(group, key);
    }

    /** ageGroups' custom: each row a known gender and a COP or custom age group. */
    private static boolean ageGroups(@Nullable Object value) {
        if (value instanceof List<?> l && !l.isEmpty()) {
            for (Object group : l) {
                Object gender = read(group, "gender");
                if (!JsValues.truthy(gender) || !GENDERS.contains(gender)) {
                    throw new BodyChain.JsError("Invalid gender in age groups");
                }
                Object ageGroup = read(group, "ageGroup");
                if (!JsValues.truthy(ageGroup) || !isAgeGroup(ageGroup)) {
                    throw new BodyChain.JsError("Invalid age group in age groups");
                }
            }
        }
        return true;
    }

    /** customAgeGroups' custom: shape only (a name; a key, when given, a custom key). */
    private static boolean customAgeGroups(@Nullable Object value) {
        if (!(value instanceof List<?> l)) {
            if (JsValues.truthy(value)) {
                throw new BodyChain.JsError("value is not iterable");
            }
            return true;
        }
        for (Object group : l) {
            if (!(group instanceof Map<?, ?> g) || !(g.get("label") instanceof String)) {
                throw new BodyChain.JsError("Every custom age group needs a name");
            }
            Object key = g.containsKey("key") ? g.get("key") : null;
            if (key != null && !"".equals(key) && !Eligibility.isCustomAgeGroup(key)) {
                throw new BodyChain.JsError("Invalid custom age group key");
            }
        }
        return true;
    }

    /** The checks create and update share, after name, level and types (each as the validator file orders them). */
    private static List<BodyChain> shapes() {
        return List.of(
                body("apparatusConfig")
                        .optional()
                        .isObject()
                        .withMessage("Apparatus config must be an object")
                        .custom(CompetitionValidators::apparatusConfig),
                body("maxTeamSize")
                        .optional(BodyChain.Optional.NULLABLE)
                        .isIn(List.of("4", "6"))
                        .withMessage("Max team size must be 4 or 6 players per age group"),
                body("apparatusByGender")
                        .optional()
                        .isObject()
                        .withMessage("apparatusByGender must be an object keyed by competition type"));
    }

    private static List<BodyChain> tail() {
        return List.of(
                body("description")
                        .optional()
                        .trim()
                        .isLength(0, 1000)
                        .withMessage("Description must not exceed 1000 characters")
                        .escape(),
                body("status").optional().trim().isIn(STATUSES).withMessage(STATUS_MESSAGE),
                body("ageGroups")
                        .optional()
                        .isArray(0, null)
                        .withMessage("Age groups must be an array")
                        .custom(CompetitionValidators::ageGroups),
                body("customAgeGroups")
                        .optional()
                        .isArray(0, Eligibility.MAX_CUSTOM_AGE_GROUPS)
                        .withMessage("Custom age groups must be a list of at most " + Eligibility.MAX_CUSTOM_AGE_GROUPS)
                        .custom(CompetitionValidators::customAgeGroups));
    }

    /** createCompetition(). */
    static BodyChain[] create() {
        List<BodyChain> chains = new ArrayList<>();
        chains.add(body("name")
                .trim()
                .notEmpty()
                .withMessage("Competition name is required")
                .isLength(3, 200)
                .withMessage("Competition name must be between 3 and 200 characters")
                .escape());
        // common.validator.js enumValue('level', COMPETITION_LEVELS)
        chains.add(body("level")
                .trim()
                .notEmpty()
                .withMessage("level is required")
                .isIn(LEVELS)
                .withMessage("level must be one of: " + String.join(", ", LEVELS)));
        chains.add(body("competitionTypes")
                .notEmpty()
                .withMessage("Competition types are required")
                .isArray(1, null)
                .withMessage("At least one competition type is required")
                .custom(CompetitionValidators::knownTypes));
        chains.addAll(shapes());
        chains.add(body("place")
                .trim()
                .notEmpty()
                .withMessage("Competition place is required")
                .isLength(2, 100)
                .withMessage("Place must be between 2 and 100 characters")
                .escape());
        chains.add(body("year")
                .notEmpty()
                .withMessage("Year is required")
                .isInt(2000, 2100)
                .withMessage("Year must be between 2000 and 2100")
                .toInt());
        // common.validator.js dateRange('startDate', 'endDate')
        for (String f : List.of("startDate", "endDate")) {
            BodyChain chain = body(f).trim()
                    .notEmpty()
                    .withMessage(f + " is required")
                    .isISO8601()
                    .withMessage(f + " must be a valid date")
                    .toDate();
            if (f.equals("endDate")) {
                chain.customWithBody((value, b) -> {
                    if (time(value) < time(b.get("startDate"))) {
                        throw new BodyChain.JsError("endDate must be after startDate");
                    }
                    return true;
                });
            }
            chains.add(chain);
        }
        chains.addAll(tail());
        return chains.toArray(BodyChain[]::new);
    }

    /** updateCompetition(): every field optional. */
    static BodyChain[] update() {
        List<BodyChain> chains = new ArrayList<>();
        chains.add(body("name")
                .optional()
                .trim()
                .isLength(3, 200)
                .withMessage("Competition name must be between 3 and 200 characters")
                .escape());
        chains.add(body("level")
                .optional()
                .trim()
                .isIn(LEVELS)
                .withMessage("Level must be " + String.join(", ", LEVELS.subList(0, LEVELS.size() - 1)) + ", or "
                        + LEVELS.getLast()));
        chains.add(body("competitionTypes")
                .optional()
                .isArray(1, null)
                .withMessage("At least one competition type is required")
                .custom(CompetitionValidators::knownTypes));
        chains.addAll(shapes());
        chains.add(body("place")
                .optional()
                .trim()
                .isLength(2, 100)
                .withMessage("Place must be between 2 and 100 characters")
                .escape());
        chains.add(body("year")
                .optional()
                .isInt(2000, 2100)
                .withMessage("Year must be between 2000 and 2100")
                .toInt());
        chains.add(body("startDate")
                .optional()
                .trim()
                .isISO8601()
                .withMessage("Start date must be a valid date")
                .toDate());
        chains.add(body("endDate")
                .optional()
                .trim()
                .isISO8601()
                .withMessage("End date must be a valid date")
                .toDate()
                .customWithBody((value, b) -> {
                    if (JsValues.truthy(b.get("startDate")) && time(value) < time(b.get("startDate"))) {
                        throw new BodyChain.JsError("End date must be after start date");
                    }
                    return true;
                }));
        chains.addAll(tail());
        return chains.toArray(BodyChain[]::new);
    }

    /** updateCompetitionStatus()'s body half (the id is checked with it). */
    static BodyChain status() {
        return body("status")
                .trim()
                .notEmpty()
                .withMessage("Status is required")
                .isIn(STATUSES)
                .withMessage(STATUS_MESSAGE);
    }
}
