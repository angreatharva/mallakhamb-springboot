package com.mallakhamb.engines.runningorder;

import com.mallakhamb.engines.js.Js;
import com.mallakhamb.engines.js.JsSort;
import com.mallakhamb.engines.js.JsTypeError;
import com.mallakhamb.engines.js.JsValidationError;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;

/**
 * The running order's pure parts (performance-order.service.js {@code sortByStoredPosition}, {@code buildIdentity};
 * cop-rules.js {@code toCompetitionTypeSlug}, {@code toCompetitionTypeDisplay}). Names order by JS
 * {@code localeCompare}, which is ICU collation: the caller passes it ({@code :app}'s {@code platform.text}, F17), so
 * the engines stay free of the ICU library. Inputs and outputs are JS values ({@link Js}); held to
 * {@code golden/<edition>/runningOrder/*.jsonl}.
 */
public final class RunningOrder {

    private RunningOrder() {}

    /** Display form to slug and back (COMPETITION_TYPE_SLUG_TO_DISPLAY). */
    private static final Map<String, String> SLUG_TO_DISPLAY = Map.of(
            "competition_1", "Competition I", "competition_2", "Competition II", "competition_3", "Competition III");

    /** {@code toCompetitionTypeSlug(type)}: a display form or a slug; anything else competition_1. */
    public static String toCompetitionTypeSlug(@Nullable Object type) {
        if (type instanceof String s) {
            for (Map.Entry<String, String> e : SLUG_TO_DISPLAY.entrySet()) {
                if (e.getValue().equals(s) || e.getKey().equals(s)) {
                    return e.getKey();
                }
            }
        }
        return "competition_1";
    }

    /** {@code toCompetitionTypeDisplay(type)}: a slug's display form, anything else as it was given. */
    public static @Nullable Object toCompetitionTypeDisplay(@Nullable Object type) {
        if (type instanceof String s && SLUG_TO_DISPLAY.containsKey(s)) {
            return SLUG_TO_DISPLAY.get(s);
        }
        return type;
    }

    /**
     * {@code buildIdentity(competitionId, filters)}: a category's identity ({@code competition}, gender, age group,
     * the type as a slug), or a ValidationError when anything is missing.
     */
    public static Map<String, Object> buildIdentity(@Nullable Object competitionId, @Nullable Object filters) {
        Object f = Js.isUndefined(filters) ? Map.of() : filters;
        if (f == null) {
            throw new JsTypeError("Cannot destructure property 'gender' of 'filters' as it is null.");
        }
        Object gender = Js.get(f, "gender");
        Object ageGroup = Js.get(f, "ageGroup");
        Object competitionType = Js.get(f, "competitionType");
        if (!Js.truthy(competitionId)) {
            throw new JsValidationError("Competition is required");
        }
        if (!Js.truthy(gender) || !Js.truthy(ageGroup) || !Js.truthy(competitionType)) {
            throw new JsValidationError("gender, ageGroup and competitionType are all required");
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("competition", competitionId);
        out.put("gender", gender);
        out.put("ageGroup", ageGroup);
        out.put("competitionType", toCompetitionTypeSlug(competitionType));
        return out;
    }

    /**
     * {@code sortByStoredPosition(rows, fallback)}: rows with a numeric stored position first, by it; the rest after,
     * by {@code String(fallback(row))} in {@code localeCompare} order.
     */
    public static List<Object> sortByStoredPosition(
            @Nullable Object rows,
            Function<@Nullable Object, @Nullable Object> fallback,
            JsSort.Comparator<String> localeCompare) {
        if (!(rows instanceof List<?> list)) {
            throw new JsTypeError("rows.filter is not a function");
        }
        List<Object> ordered = new ArrayList<>();
        List<Object> unordered = new ArrayList<>();
        for (Object r : list) {
            if (Js.isNullish(r)) {
                throw JsTypeError.readOf(r, "position");
            }
            (Js.isNumber(Js.get(r, "position")) ? ordered : unordered).add(r);
        }
        JsSort.sort(ordered, (a, b) -> Js.num(Js.get(a, "position")) - Js.num(Js.get(b, "position")));
        JsSort.sort(
                unordered, (a, b) -> localeCompare.compare(Js.string(fallback.apply(a)), Js.string(fallback.apply(b))));
        List<Object> out = new ArrayList<>(ordered);
        out.addAll(unordered);
        return out;
    }
}
