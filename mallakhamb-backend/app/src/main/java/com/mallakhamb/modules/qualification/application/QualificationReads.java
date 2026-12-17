package com.mallakhamb.modules.qualification.application;

import com.mallakhamb.engines.eligibility.Eligibility;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.mongo.MongooseCompat;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.bson.Document;
import org.jspecify.annotations.Nullable;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Service;

/** qualification.service.js's reads: {@code list}, {@code forPlayer}, {@code forCoach}, and {@code finalLabel}. */
@Service
public class QualificationReads {

    private final MongoTemplate mongo;
    private final MongooseCompat compat;

    public QualificationReads(MongoTemplate mongo, MongooseCompat compat) {
        this.mongo = mongo;
        this.compat = compat;
    }

    static @Nullable String idOf(@Nullable Object value) {
        Object id = value instanceof Map<?, ?> m && m.get("_id") != null ? m.get("_id") : value;
        return id == null ? null : JsValues.string(id);
    }

    static boolean sameId(@Nullable Object a, @Nullable Object b) {
        return JsValues.truthy(a) && JsValues.truthy(b) && Objects.equals(idOf(a), idOf(b));
    }

    /** {@code (doc.list || [])}: a stored array, else empty. */
    static List<?> listOf(Map<?, ?> doc, String key) {
        return doc.get(key) instanceof List<?> l ? l : List.of();
    }

    /** {@code finalLabel(doc, competition)}: "Competition III (Apparatus) — Boys Under 14 · Pole". */
    public static String finalLabel(Map<?, ?> doc, @Nullable Object competition) {
        String type = "competition_2".equals(doc.get("competitionType"))
                ? "Competition II (All Round)"
                : "Competition III (Apparatus)";
        String gender = "Male".equals(doc.get("gender")) ? "Boys" : "Girls";
        Object custom = competition instanceof Map<?, ?> ? Eligibility.customAgeGroupsOf(competition) : List.of();
        Object apparatus = doc.get("apparatus");
        return type + " — " + gender + " " + Eligibility.ageGroupLabel(doc.get("ageGroup"), custom)
                + (JsValues.truthy(apparatus)
                        ? " · " + JsValues.string(apparatus).replace(" Mallakhamb", "")
                        : "");
    }

    /** {@code _blockers(doc)}: why a final cannot be finalized now. */
    static List<Object> blockers(Map<?, ?> doc) {
        if (JsValues.truthy(doc.get("frozenAt"))) {
            return List.of("This final has already started.");
        }
        if (JsValues.truthy(doc.get("finalizedAt"))) {
            return List.of("Already finalized.");
        }
        List<Object> out = new ArrayList<>();
        Object status = doc.get("status");
        List<?> waitingFor = listOf(doc, "waitingFor");
        if ("waiting".equals(status)) {
            out.addAll(
                    waitingFor.isEmpty() ? List.of("Competition I is not finished for this final yet.") : waitingFor);
        }
        if ("waiting_draw".equals(status)) {
            out.addAll(waitingFor.isEmpty() ? List.of("A tie for the last place needs a lucky draw.") : waitingFor);
        }
        if (JsValues.truthy(doc.get("staleSince"))) {
            out.add(
                    JsValues.truthy(doc.get("staleNote"))
                            ? doc.get("staleNote")
                            : "Competition I changed since this list was computed.");
        }
        if (listOf(doc, "qualifiers").isEmpty() && "set".equals(status)) {
            out.add("Nobody qualified for this final.");
        }
        return out;
    }

    /** {@code out[key] = src[key]}, leaving the key out when the stored one is missing (JS undefined). */
    private static void copy(Map<String, Object> out, String key, Map<?, ?> src, String from) {
        if (src.containsKey(from)) {
            out.put(key, src.get(from));
        }
    }

    /** {@code list(competitionId)}: every final of the meet, for the admin and the Super Admin. */
    public List<Map<String, Object>> list(Object competitionId) {
        List<Document> docs = compat.find(
                mongo.getDb(),
                "Qualification",
                compat.notDeleted("Qualification", new Document("competition", competitionId)),
                null,
                new Document("competitionType", 1)
                        .append("gender", -1)
                        .append("ageGroup", 1)
                        .append("apparatus", 1),
                0,
                0);
        Set<String> ids = new LinkedHashSet<>();
        for (Document d : docs) {
            for (String key : List.of("qualifiers", "tied", "skipped")) {
                for (Object q : listOf(d, key)) {
                    String id = idOf(JsValues.get(q, "team"));
                    if (JsValues.truthy(id)) {
                        ids.add(id);
                    }
                }
            }
        }
        Map<String, Document> teams = new HashMap<>();
        if (!ids.isEmpty()) {
            Document filter = new Document("_id", new Document("$in", new ArrayList<>(ids)));
            for (Document t : compat.find(mongo.getDb(), "Team", compat.notDeleted("Team", filter), "name coach")) {
                teams.put(JsValues.string(t.get("_id")), t);
            }
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (Document d : docs) {
            Map<String, Object> f = new LinkedHashMap<>();
            f.put("_id", d.get("_id"));
            f.put("label", finalLabel(d, null));
            copy(f, "competitionType", d, "competitionType");
            copy(f, "gender", d, "gender");
            copy(f, "ageGroup", d, "ageGroup");
            copy(f, "apparatus", d, "apparatus");
            f.put(
                    "status",
                    JsValues.truthy(d.get("frozenAt"))
                            ? "started"
                            : JsValues.truthy(d.get("finalizedAt")) ? "finalized" : d.get("status"));
            f.put("finalizedAt", JsValues.truthy(d.get("finalizedAt")) ? d.get("finalizedAt") : null);
            f.put("blockers", blockers(d));
            for (String key : List.of("qualifiers", "tied", "skipped")) {
                List<Object> people = new ArrayList<>();
                for (Object q : listOf(d, key)) {
                    people.add(person((Map<?, ?>) q, teams));
                }
                f.put(key, people);
            }
            List<Object> withdrawn = new ArrayList<>();
            for (Object o : listOf(d, "withdrawn")) {
                Map<?, ?> w = (Map<?, ?>) o;
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("player", idOf(w.get("player")));
                copy(row, "reason", w, "reason");
                copy(row, "at", w, "at");
                withdrawn.add(row);
            }
            f.put("withdrawn", withdrawn);
            f.put("slices", listOf(d, "slices"));
            f.put("waitingFor", listOf(d, "waitingFor"));
            for (String key : List.of("computedAt", "frozenAt", "staleSince", "staleNote")) {
                copy(f, key, d, key);
            }
            out.add(f);
        }
        return out;
    }

    private static Map<String, Object> person(Map<?, ?> q, Map<String, Document> teams) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("player", idOf(q.get("player")));
        copy(p, "playerName", q, "playerName");
        Object team = q.get("team");
        if (JsValues.truthy(team)) {
            Map<String, Object> t = new LinkedHashMap<>();
            t.put("_id", idOf(team));
            Document doc = teams.get(idOf(team));
            Object name = doc == null ? null : doc.get("name");
            t.put("name", JsValues.truthy(name) ? name : "Unknown team");
            p.put("team", t);
        } else {
            p.put("team", null);
        }
        copy(p, "rank", q, "rank");
        copy(p, "score", q, "score");
        copy(p, "ageGroup", q, "sourceAgeGroup");
        p.put("replacement", JsValues.truthy(q.get("replacement")));
        copy(p, "reason", q, "reason");
        return p;
    }

    /** {@code forPlayer(playerId)}: the finalized finals this player is in, for the player dashboard. */
    public List<Map<String, Object>> forPlayer(Object playerId) {
        Document filter = new Document("qualifiers.player", playerId).append("finalizedAt", new Document("$ne", null));
        List<Document> docs =
                compat.find(mongo.getDb(), "Qualification", compat.notDeleted("Qualification", filter), null);
        compat.populate(mongo.getDb(), "Qualification", docs, "competition", "name startDate level customAgeGroups");
        List<Map<String, Object>> out = new ArrayList<>();
        for (Document d : docs) {
            Object competition = d.get("competition");
            Map<String, Object> f = new LinkedHashMap<>();
            if (competition instanceof Map<?, ?> c) {
                Map<String, Object> meet = new LinkedHashMap<>();
                meet.put("_id", c.get("_id"));
                copy(meet, "name", c, "name");
                f.put("competition", meet);
            } else {
                f.put("competition", null);
            }
            f.put("label", finalLabel(d, competition));
            copy(f, "competitionType", d, "competitionType");
            copy(f, "apparatus", d, "apparatus");
            out.add(f);
        }
        return out;
    }

    /** {@code forCoach(coachId, competitionId)}: the coach's own qualifiers in the meet's finalized finals. */
    public List<Map<String, Object>> forCoach(Object coachId, Object competitionId) {
        Document competition = compat.findById(mongo.getDb(), "Competition", competitionId, "registeredTeams");
        Object mine = null;
        for (Object rt : competition == null ? List.of() : listOf(competition, "registeredTeams")) {
            if (sameId(JsValues.get(rt, "coach"), coachId)) {
                mine = rt;
                break;
            }
        }
        if (mine == null) {
            return List.of();
        }
        Object team = JsValues.get(mine, "team");
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> f : list(competitionId)) {
            if (!JsValues.truthy(f.get("finalizedAt"))) {
                continue;
            }
            List<Object> own = new ArrayList<>();
            for (Object q : (List<?>) Objects.requireNonNull(f.get("qualifiers"))) {
                if (sameId(JsValues.get(JsValues.get(q, "team"), "_id"), team)) {
                    own.add(q);
                }
            }
            if (own.isEmpty()) {
                continue;
            }
            f.put("qualifiers", own);
            f.put("skipped", List.of());
            f.put("tied", List.of());
            out.add(f);
        }
        return out;
    }
}
