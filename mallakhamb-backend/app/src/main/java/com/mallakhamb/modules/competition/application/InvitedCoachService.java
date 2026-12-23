package com.mallakhamb.modules.competition.application;

import com.mallakhamb.modules.registration.api.CoachInvites;
import com.mallakhamb.platform.error.ApiException;
import com.mallakhamb.platform.error.ErrorCode;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.mongo.MongooseCompat;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.bson.Document;
import org.jspecify.annotations.Nullable;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Service;

/** admin.service.js getInvitedCoaches and setInvitedCoaches: the invite list of an invite-only meet (2026-12-14). */
@Service
public class InvitedCoachService {

    private static final String MODEL = "Competition";

    private final MongoTemplate mongo;
    private final MongooseCompat compat;

    public InvitedCoachService(MongoTemplate mongo, MongooseCompat compat) {
        this.mongo = mongo;
        this.compat = compat;
    }

    private static ApiException notFound() {
        return ApiException.of(ErrorCode.NOT_FOUND, "Competition not found", Map.of());
    }

    /** competitionRepository.findById(id): the live meet, else NotFoundError('Competition') (no id: none). */
    private Document competition(@Nullable Object competitionId) {
        if (competitionId == null) {
            throw notFound();
        }
        Map<String, Object> q = new LinkedHashMap<>();
        q.put("_id", competitionId);
        Document found = compat.findOne(mongo.getDb(), MODEL, compat.notDeleted(MODEL, q), null);
        if (found == null) {
            throw notFound();
        }
        return found;
    }

    /** {@code String(x)} for an id that may be absent ("undefined") or null. */
    private static String str(Document doc, String key) {
        Object v = doc.get(key);
        return v == null ? (doc.containsKey(key) ? "null" : "undefined") : v.toString();
    }

    public Map<String, Object> get(@Nullable Object competitionId) {
        Document competition = competition(competitionId);
        List<Document> coaches = compat.find(
                mongo.getDb(),
                "Coach",
                compat.notDeleted("Coach", Map.of("isActive", Map.of("$ne", false))),
                "firstName lastName email",
                new Document("firstName", 1).append("lastName", 1));
        Map<String, Object> ids = new LinkedHashMap<>();
        ids.put("$in", coaches.stream().map(c -> c.get("_id")).toList());
        List<Document> teams =
                compat.find(mongo.getDb(), "Team", compat.notDeleted("Team", Map.of("coach", ids)), "name coach");
        Map<String, List<Object>> teamNames = new LinkedHashMap<>();
        for (Document t : teams) {
            teamNames.computeIfAbsent(str(t, "coach"), k -> new ArrayList<>()).add(t.get("name"));
        }
        List<Object> invited = new ArrayList<>();
        if (competition.get("invitedCoaches") instanceof List<?> l) {
            l.forEach(i -> invited.add(String.valueOf(i)));
        }
        Set<String> entered = new LinkedHashSet<>();
        if (competition.get("registeredTeams") instanceof List<?> l) {
            for (Object rt : l) {
                Document d = (Document) rt;
                Object coach = d.get("coach");
                // rt.coach?._id || rt.coach
                Object inner = coach instanceof Map<?, ?> m ? m.get("_id") : null;
                entered.add(JsValues.truthy(inner) ? String.valueOf(inner) : str(d, "coach"));
            }
        }
        List<Object> list = new ArrayList<>();
        for (Document c : coaches) {
            Map<String, Object> row = new LinkedHashMap<>();
            String id = String.valueOf(c.get("_id"));
            row.put("_id", id);
            String name = ((JsValues.truthy(c.get("firstName")) ? JsValues.string(c.get("firstName")) : "")
                            + " "
                            + (JsValues.truthy(c.get("lastName")) ? JsValues.string(c.get("lastName")) : ""))
                    .strip();
            row.put("name", name.isEmpty() ? c.get("email") : name);
            row.put("email", c.get("email"));
            row.put("teams", teamNames.getOrDefault(id, List.of()));
            list.add(row);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("level", competition.get("level"));
        out.put("inviteOnly", CoachInvites.isInviteOnly(competition));
        out.put("invited", invited);
        out.put("entered", new ArrayList<>(entered));
        out.put("coaches", list);
        return out;
    }

    public Map<String, Object> set(@Nullable Object competitionId, @Nullable Object coachIds) {
        competition(competitionId);
        Set<String> unique = new LinkedHashSet<>();
        if (coachIds instanceof List<?> l) {
            l.forEach(i -> unique.add(JsValues.string(i)));
        }
        List<Object> invited = new ArrayList<>();
        if (!unique.isEmpty()) {
            Map<String, Object> in = new LinkedHashMap<>();
            in.put("$in", new ArrayList<>(unique));
            for (Document c :
                    compat.find(mongo.getDb(), "Coach", compat.notDeleted("Coach", Map.of("_id", in)), "_id")) {
                invited.add(c.get("_id"));
            }
        }
        Map<String, Object> byId = new LinkedHashMap<>();
        byId.put("_id", competitionId);
        compat.findOneAndUpdate(
                mongo.getDb(),
                MODEL,
                compat.notDeleted(MODEL, byId),
                Map.of("$set", Map.of("invitedCoaches", invited)));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("invited", invited.stream().map(Object::toString).toList());
        return out;
    }
}
