package com.mallakhamb.engines.panel;

import com.mallakhamb.engines.js.Js;
import com.mallakhamb.engines.js.JsError;
import com.mallakhamb.engines.js.JsTypeError;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * Panels (seated-panel.util.js {@code seatedPanelSize}; scripts/lib/panel-plan.js, the seat plan both stacks read):
 * the evaluation seats a panel size uses, the Time Keeper seat, a category's panel size, Competition II's All ages
 * panels, and the relief panel a meet's finals borrow. Inputs and outputs are JS values ({@link Js}); held to
 * {@code golden/<edition>/panel/*.jsonl}.
 */
public final class Panels {

    /** EVALUATION_SEATS (the kernel's JudgeSeat wire values). */
    static final List<String> EVALUATION_SEATS = List.of("Senior Judge", "Judge 1", "Judge 2", "Judge 3", "Judge 4");

    private Panels() {}

    /** {@code seatedPanelSize(seats, apparatus)}: the distinct evaluation seats on the panel, 3 to 5, else null. */
    public static @Nullable Object seatedPanelSize(@Nullable Object seats, @Nullable Object apparatus) {
        Object app = Js.isUndefined(apparatus) ? null : apparatus;
        Set<Object> roles = new LinkedHashSet<>();
        for (Object seat : seats instanceof List<?> l ? l : List.of()) {
            if (!Js.truthy(seat)) {
                continue;
            }
            Object type = Js.get(seat, "judgeType");
            if (!(type instanceof String t) || !EVALUATION_SEATS.contains(t)) {
                continue;
            }
            Object seatApparatus = Js.get(seat, "apparatus");
            if (Js.truthy(app) && Js.truthy(seatApparatus) && !Js.strictEquals(seatApparatus, app)) {
                continue;
            }
            roles.add(t);
        }
        int count = roles.size();
        return count >= 3 && count <= 5 ? (Object) (double) count : null;
    }

    /** {@code array.slice(start, end)}'s end: undefined is the length; anything else ToIntegerOrInfinity, clamped. */
    private static int sliceEnd(@Nullable Object end, int length) {
        if (Js.isUndefined(end)) {
            return length;
        }
        double n = Js.toNumber(end);
        double i = Double.isNaN(n) ? 0 : (n < 0 ? Math.ceil(n) : Math.floor(n));
        if (i < 0) {
            return (int) Math.max(length + i, 0);
        }
        return (int) Math.min(i, length);
    }

    /** {@code seatsFor(size)}: the first {@code size} evaluation seats, then the Scorer and the Time Keeper. */
    public static List<Object> seatsFor(@Nullable Object size) {
        List<Object> out = new ArrayList<>(EVALUATION_SEATS.subList(0, sliceEnd(size, EVALUATION_SEATS.size())));
        out.add("Scorer");
        out.add("Time Keeper");
        return out;
    }

    /** {@code evaluatorSeats(size)}: the evaluation seats after the Senior Judge, up to {@code size}. */
    public static List<Object> evaluatorSeats(@Nullable Object size) {
        int end = sliceEnd(size, EVALUATION_SEATS.size());
        return end <= 1 ? new ArrayList<>() : new ArrayList<>(EVALUATION_SEATS.subList(1, end));
    }

    /** {@code withTimeKeeper(seats)}: the seats, the Time Keeper's being the Scorer when none is named. */
    public static Map<String, Object> withTimeKeeper(@Nullable Object seats) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (seats instanceof Map<?, ?> m) {
            m.forEach((k, v) -> out.put(String.valueOf(k), v));
        }
        Object keeper = Js.get(seats, "Time Keeper");
        out.put("Time Keeper", Js.truthy(keeper) ? keeper : Js.get(seats, "Scorer"));
        return out;
    }

    /** {@code sizeFor(planOrMeet, gender, ageGroup)}: that category's panel size, or null. */
    public static @Nullable Object sizeFor(
            @Nullable Object planOrMeet, @Nullable Object gender, @Nullable Object ageGroup) {
        Object panels = Js.get(planOrMeet, "panels");
        if (!(panels instanceof List<?> l)) {
            throw new JsTypeError("planOrMeet.panels.find is not a function");
        }
        for (Object p : l) {
            if (Js.strictEquals(Js.get(p, "gender"), gender) && Js.strictEquals(Js.get(p, "ageGroup"), ageGroup)) {
                Object size = Js.get(p, "size");
                return Js.isNullish(size) ? null : size;
            }
        }
        return null;
    }

    /**
     * {@code panelsForType(meetPlan, competitionType)}: the meet's panels; for Competition II one All ages panel per
     * gender, sized like its Under 14 panel (else its first).
     */
    public static @Nullable Object panelsForType(@Nullable Object meetPlan, @Nullable Object competitionType) {
        Object panels = Js.get(meetPlan, "panels");
        if (!"competition_2".equals(competitionType)) {
            return panels;
        }
        List<?> list = panels instanceof List<?> l ? l : List.of();
        LinkedHashSet<Object> genders = new LinkedHashSet<>();
        list.forEach(p -> genders.add(Js.get(p, "gender")));
        List<Object> out = new ArrayList<>();
        for (Object gender : genders) {
            List<Object> own = new ArrayList<>();
            for (Object p : list) {
                if (Js.strictEquals(Js.get(p, "gender"), gender)) {
                    own.add(p);
                }
            }
            Object like = own.stream()
                    .filter(p -> "Under14".equals(Js.get(p, "ageGroup")))
                    .findFirst()
                    .orElse(own.get(0));
            Map<String, Object> panel = new LinkedHashMap<>();
            panel.put("gender", gender);
            panel.put("ageGroup", "AllAges");
            panel.put("size", Js.get(like, "size"));
            out.add(panel);
        }
        return out;
    }

    private static List<?> meets(@Nullable Object plan) {
        Object meets = Js.get(plan, "meets");
        return meets instanceof List<?> l ? l : List.of();
    }

    /** {@code planForPlace(plan, place)}: the meet planned at that place, or an Error naming the planned ones. */
    public static Object planForPlace(@Nullable Object plan, @Nullable Object place) {
        for (Object m : meets(plan)) {
            if (Js.strictEquals(Js.get(m, "place"), place)) {
                return java.util.Objects.requireNonNull(m);
            }
        }
        List<String> places = new ArrayList<>();
        for (Object m : meets(plan)) {
            Object p = Js.get(m, "place");
            places.add(Js.isNullish(p) ? "" : Js.string(p));
        }
        throw new JsError("No panel plan for \"" + Js.string(place) + "\". Planned: " + String.join(", ", places)
                + ".\nRedraw after adding a meet: node scripts/planPanels.js --force");
    }

    /**
     * {@code finalsPanelSeats(plan, place)}: a meet in an even position keeps its own panel for Competition II; one in
     * an odd position borrows the next meet's panel that shares nobody with it ({@code relief}).
     */
    public static Map<String, Object> finalsPanelSeats(@Nullable Object plan, @Nullable Object place) {
        List<?> meets = meets(plan);
        int index = -1;
        for (int k = 0; k < meets.size(); k++) {
            if (Js.strictEquals(Js.get(meets.get(k), "place"), place)) {
                index = k;
                break;
            }
        }
        Object meet = planForPlace(plan, place);
        Map<String, Object> out = new LinkedHashMap<>();
        if (index % 2 == 0) {
            out.put("seats", Js.get(meet, "seats"));
            out.put("relief", false);
            out.put("from", null);
            return out;
        }
        Set<Object> own = new LinkedHashSet<>(values(Js.get(meet, "seats")));
        for (int step = 1; step < meets.size(); step++) {
            Object other = meets.get((index + step) % meets.size());
            if (values(Js.get(other, "seats")).stream().noneMatch(own::contains)) {
                out.put("seats", Js.get(other, "seats"));
                out.put("relief", true);
                out.put("from", Js.get(other, "place"));
                return out;
            }
        }
        throw new JsError(Js.string(place)
                + ": no other meet's panel shares nobody with it, so there is no relief panel for Competition II");
    }

    private static List<Object> values(@Nullable Object seats) {
        return seats instanceof Map<?, ?> m ? new ArrayList<>(m.values()) : new ArrayList<>();
    }
}
