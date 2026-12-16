package com.mallakhamb.modules.scoring.application;

import com.mallakhamb.engines.js.Js;
import com.mallakhamb.engines.runningorder.RunningOrder;
import com.mallakhamb.platform.json.JsValues;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/** judge-assignment.util.js: which of a judge's seats covers a category. */
public final class PanelSeats {

    private PanelSeats() {}

    /** {@code idStr(value)}: an id, or a populated document's {@code _id}, as a string. */
    private static String idStr(@Nullable Object v) {
        Object id = v instanceof Map<?, ?> m && m.get("_id") != null ? m.get("_id") : v;
        return id == null ? "" : JsValues.string(id);
    }

    /**
     * {@code resolveAssignment(assignments, { competition, gender, ageGroup, competitionType, apparatus })}: the seats
     * covering every category value given (a seat with no apparatus, or no types, covers them all), the
     * apparatus-scoped one first, then the lowest {@code judgeNo}.
     */
    public static @Nullable Map<String, Object> resolve(
            List<Map<String, Object>> assignments,
            @Nullable Object competition,
            @Nullable Object gender,
            @Nullable Object ageGroup,
            @Nullable Object competitionType,
            @Nullable Object apparatus) {
        List<Map<String, Object>> matches = new ArrayList<>();
        for (Map<String, Object> a : assignments) {
            if ((JsValues.truthy(competition) && !idStr(a.get("competition")).equals(idStr(competition)))
                    || (JsValues.truthy(gender) && !Objects.equals(a.get("gender"), gender))
                    || (JsValues.truthy(ageGroup) && !Objects.equals(a.get("ageGroup"), ageGroup))) {
                continue;
            }
            if (JsValues.truthy(competitionType)) {
                String wanted = RunningOrder.toCompetitionTypeSlug(competitionType);
                List<?> types = a.get("competitionTypes") instanceof List<?> l ? l : List.of();
                if (!types.isEmpty()
                        && types.stream()
                                .map(RunningOrder::toCompetitionTypeSlug)
                                .noneMatch(wanted::equals)) {
                    continue;
                }
            }
            if (JsValues.truthy(apparatus)
                    && JsValues.truthy(a.get("apparatus"))
                    && !Objects.equals(a.get("apparatus"), apparatus)) {
                continue;
            }
            matches.add(a);
        }
        return matches.stream()
                .min(Comparator.comparingInt((Map<String, Object> x) -> JsValues.truthy(x.get("apparatus")) ? 0 : 1)
                        .thenComparingDouble(
                                x -> JsValues.truthy(x.get("judgeNo")) ? Js.toNumber(x.get("judgeNo")) : 99))
                .orElse(null);
    }
}
