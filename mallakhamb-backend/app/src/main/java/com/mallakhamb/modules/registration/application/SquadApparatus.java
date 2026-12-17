package com.mallakhamb.modules.registration.application;

import com.mallakhamb.engines.rulebook.Rulebook;
import com.mallakhamb.kernel.vocabulary.Apparatus;
import com.mallakhamb.kernel.vocabulary.CompetitionType;
import com.mallakhamb.kernel.vocabulary.Gender;
import com.mallakhamb.platform.json.JsStrings;
import com.mallakhamb.platform.json.JsValues;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/** apparatus.util.js {@code toCanonicalApparatus} and competition-apparatus.util.js's per-gender offer. */
public final class SquadApparatus {

    private SquadApparatus() {}

    /** {@code toCompetitionTypeSlug}: a slug or display name to its slug, anything else {@code competition_1}. */
    static String slug(@Nullable Object type) {
        for (CompetitionType t : CompetitionType.values()) {
            if (t.display().equals(type) || t.wire().equals(type)) {
                return t.wire();
            }
        }
        return CompetitionType.COMPETITION_1.wire();
    }

    private static boolean isTypeKey(String key) {
        for (CompetitionType t : CompetitionType.values()) {
            if (t.display().equals(key) || t.wire().equals(key)) {
                return true;
            }
        }
        return false;
    }

    /** {@code toList}: the non-blank names, trimmed. */
    private static List<String> toList(@Nullable Object value) {
        List<String> out = new ArrayList<>();
        if (value instanceof String s) {
            if (!JsStrings.trim(s).isEmpty()) {
                out.add(JsStrings.trim(s));
            }
        } else if (value instanceof List<?> l) {
            for (Object e : l) {
                if (e instanceof String s && !JsStrings.trim(s).isEmpty()) {
                    out.add(JsStrings.trim(s));
                }
            }
        }
        return out;
    }

    /** {@code toCanonicalApparatus(value, competitionTypes)}: one map of competition type to names. */
    public static Map<String, List<String>> canonical(@Nullable Object value, @Nullable Object competitionTypes) {
        Map<String, List<String>> out = new LinkedHashMap<>();
        if (value instanceof Map<?, ?> m) {
            for (Map.Entry<?, ?> e : m.entrySet()) {
                String key = String.valueOf(e.getKey());
                if (!isTypeKey(key)) {
                    continue;
                }
                List<String> list = toList(e.getValue());
                if (!list.isEmpty()) {
                    out.put(slug(key), list);
                }
            }
            return out;
        }
        List<String> list = toList(value);
        if (list.isEmpty()) {
            return out;
        }
        List<?> types = competitionTypes instanceof List<?> l && !l.isEmpty()
                ? l
                : List.of(CompetitionType.values()).stream()
                        .map(CompetitionType::wire)
                        .toList();
        for (Object t : types) {
            out.put(slug(t), new ArrayList<>(list));
        }
        return out;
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

    /** {@code hasGenderApparatus(competition)}: the meet declares apparatus per gender. */
    static boolean hasGenderApparatus(Map<String, ?> competition) {
        return competition.get("apparatusByGender") instanceof Map<?, ?> m && !m.isEmpty();
    }

    /** {@code offeredApparatus(competition, type, gender)}: the per-gender list, else the type's list barred names out. */
    public static List<String> offered(Rulebook r, Map<String, ?> competition, String type, String gender) {
        Object perType = JsValues.get(competition.get("apparatusByGender"), type);
        Object configured = JsValues.truthy(perType) ? JsValues.get(perType, gender) : null;
        if (configured instanceof List<?>) {
            return tidy(r, configured);
        }
        Gender g = Gender.fromWire(gender);
        Set<Apparatus> barred = new HashSet<>();
        r.apparatus().blockedForGenders().forEach((a, genders) -> {
            if (genders.contains(g)) {
                barred.add(a);
            }
        });
        Set<String> barredNames = new HashSet<>();
        barred.forEach(a -> barredNames.add(a.wire()));
        return tidy(r, JsValues.get(competition.get("apparatusConfig"), type)).stream()
                .filter(n -> !barredNames.contains(n))
                .toList();
    }
}
