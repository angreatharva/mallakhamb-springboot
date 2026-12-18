package com.mallakhamb.platform.web.validation;

import static com.mallakhamb.platform.web.validation.BodyChain.body;

import com.mallakhamb.kernel.vocabulary.AgeGroup;
import com.mallakhamb.kernel.wire.UnknownWireValueException;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/** common.validator.js {@code pagination()} and the admin lists' category filters, run over a query map. */
public final class QueryRules {

    private QueryRules() {}

    /** {@code pagination()}: page an integer from 1, limit from 1 to 100, both made numbers. */
    public static List<BodyChain> pagination() {
        return List.of(
                body("page")
                        .optional()
                        .isInt(1, Double.POSITIVE_INFINITY)
                        .withMessage("Page must be a positive integer")
                        .toInt(),
                body("limit")
                        .optional()
                        .isInt(1, 100)
                        .withMessage("Limit must be between 1 and 100")
                        .toInt());
    }

    /** {@code query('ageGroup').optional().trim().matches(AGE_GROUP_PATTERN).withMessage('Invalid age group')}. */
    public static BodyChain ageGroup() {
        return body("ageGroup")
                .optional()
                .trim()
                .matches(s -> {
                    try {
                        AgeGroup.entry(s);
                        return true;
                    } catch (UnknownWireValueException e) {
                        return false;
                    }
                })
                .withMessage("Invalid age group");
    }

    /**
     * admin.validator.js's score and ranking reads: {@code query('ageGroup').trim().notEmpty().withMessage('Age group
     * is required').matches(CATEGORY_AGE_GROUP_PATTERN).withMessage('Invalid age group')}.
     */
    public static BodyChain categoryAgeGroupRequired() {
        return body("ageGroup")
                .trim()
                .notEmpty()
                .withMessage("Age group is required")
                .matches(QueryRules::isCategoryAgeGroup)
                .withMessage("Invalid age group");
    }

    /** {@code CATEGORY_AGE_GROUP_PATTERN}: a bracket, a custom group or All ages. */
    public static boolean isCategoryAgeGroup(String s) {
        try {
            AgeGroup.category(s);
            return true;
        } catch (UnknownWireValueException e) {
            return false;
        }
    }

    /** {@code query('gender').optional().trim().isIn(GENDERS).withMessage('Gender must be Male or Female')}. */
    public static BodyChain gender() {
        return body("gender")
                .optional()
                .trim()
                .isIn(List.of("Male", "Female"))
                .withMessage("Gender must be Male or Female");
    }

    /** {@code parseInt(value) || fallback} for a sanitized page or limit. */
    public static int intOr(@Nullable Object value, int fallback) {
        if (value instanceof Number n && n.doubleValue() != 0 && !Double.isNaN(n.doubleValue())) {
            return n.intValue();
        }
        if (value instanceof String s) {
            java.util.regex.Matcher m =
                    java.util.regex.Pattern.compile("^\\s*([+-]?\\d+)").matcher(s);
            if (m.find()) {
                int v = Integer.parseInt(m.group(1));
                return v == 0 ? fallback : v;
            }
        }
        return fallback;
    }

    /** Run the chains over a copy of the query; the copy holds the sanitized values, as express 4's req.query does. */
    public static Map<String, Object> validated(Map<String, Object> query, List<BodyChain> chains) {
        Map<String, Object> copy = new java.util.LinkedHashMap<>(query);
        BodyChain.validate(copy, chains.toArray(BodyChain[]::new));
        return copy;
    }
}
