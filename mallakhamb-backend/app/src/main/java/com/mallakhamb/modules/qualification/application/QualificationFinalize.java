package com.mallakhamb.modules.qualification.application;

import com.mallakhamb.engines.eligibility.Eligibility;
import com.mallakhamb.modules.notification.api.Notifications;
import com.mallakhamb.platform.error.ApiException;
import com.mallakhamb.platform.error.ErrorCode;
import com.mallakhamb.platform.error.MessageKey;
import com.mallakhamb.platform.error.NotFoundException;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.mongo.MongooseCompat;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Service;

/**
 * qualification.service.js's admin actions: {@code _final}, {@code finalize}, {@code finalizeAll}, {@code withdraw},
 * {@code reinstate}, {@code recordAllRoundDraw}, {@code reopen} and
 * {@code _tellCoaches} (with otp.service.js {@code notifyCoachOfQualifiers}'s coach lookup).
 */
@Service
public class QualificationFinalize {

    private static final Logger log = LoggerFactory.getLogger(QualificationFinalize.class);
    private static final String MODEL = "Qualification";

    private final MongoTemplate mongo;
    private final MongooseCompat compat;
    private final QualificationRecompute recompute;
    private final QualificationReads reads;
    private final Notifications notifications;
    private final Clock clock;

    public QualificationFinalize(
            MongoTemplate mongo,
            MongooseCompat compat,
            QualificationRecompute recompute,
            QualificationReads reads,
            Notifications notifications,
            Clock clock) {
        this.mongo = mongo;
        this.compat = compat;
        this.recompute = recompute;
        this.reads = reads;
        this.notifications = notifications;
        this.clock = clock;
    }

    private static @Nullable String idOf(@Nullable Object value) {
        return QualificationReads.idOf(value);
    }

    private @Nullable Document findOne(String model, Object id, @Nullable String select) {
        return compat.findOne(mongo.getDb(), model, compat.notDeleted(model, Map.of("_id", id)), select);
    }

    /** {@code recomputeScope(doc)}: its own age group, or every one of the gender for an old All ages final. */
    private static @Nullable Object scope(Map<?, ?> doc) {
        return Eligibility.ALL_AGES.equals(doc.get("ageGroup")) ? null : doc.get("ageGroup");
    }

    /** {@code _final(id, competitionId)}: another meet's final is "not found" to an admin working in this one. */
    private Document fin(Object qualificationId, @Nullable Object competitionId) {
        Document doc = findOne(MODEL, qualificationId, null);
        if (doc == null
                || (JsValues.truthy(competitionId)
                        && !QualificationReads.sameId(doc.get("competition"), competitionId))) {
            throw new NotFoundException(MessageKey.NOT_FOUND_6350C6, "Final");
        }
        return doc;
    }

    /** {@code updateById(id, { finalizedAt: new Date(), finalizedBy })}: the document after the update. */
    private Document markFinalized(Document doc, @Nullable Object actorId) {
        Map<String, Object> set = new LinkedHashMap<>();
        set.put("finalizedAt", Date.from(clock.instant()));
        set.put("finalizedBy", actorId);
        return Objects.requireNonNull(compat.findOneAndUpdate(
                mongo.getDb(), MODEL, compat.notDeleted(MODEL, Map.of("_id", doc.get("_id"))), Map.of("$set", set)));
    }

    /** {@code finalize(actor, id, { competitionId })}: recompute first, then check, mark, enter and email. */
    public Document finalize(@Nullable Object actorId, Object qualificationId, @Nullable Object competitionId) {
        Document before = fin(qualificationId, competitionId);
        recompute.onCompetitionOneChange(before.get("competition"), before.get("gender"), scope(before));
        Document doc = fin(qualificationId, competitionId);
        List<Object> blockers = QualificationReads.blockers(doc);
        if (!blockers.isEmpty()) {
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("reason", "NOT_READY");
            details.put("blockers", blockers);
            List<String> words = blockers.stream().map(JsValues::string).toList();
            throw ApiException.of(
                    ErrorCode.BUSINESS_RULE_VIOLATION,
                    QualificationReads.finalLabel(doc, doc.get("competition")) + " cannot be finalized yet: "
                            + String.join(" · ", words),
                    details);
        }
        Document saved = markFinalized(doc, actorId);
        recompute.syncEntries(doc.get("competition"), doc.get("gender"));
        tellCoaches(saved, null);
        return saved;
    }

    /** {@code finalizeAll(actor, competitionId)}: every ready final; the others with what they wait for. */
    public Map<String, Object> finalizeAll(@Nullable Object actorId, Object competitionId) {
        recompute.recomputeAll(competitionId);
        List<Document> docs =
                compat.find(mongo.getDb(), MODEL, compat.notDeleted(MODEL, Map.of("competition", competitionId)), null);
        List<Object> finalized = new ArrayList<>();
        List<Object> notReady = new ArrayList<>();
        for (Document doc : docs) {
            if (JsValues.truthy(doc.get("finalizedAt")) || JsValues.truthy(doc.get("frozenAt"))) {
                continue;
            }
            List<Object> blockers = QualificationReads.blockers(doc);
            String label = QualificationReads.finalLabel(doc, doc.get("competition"));
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("_id", doc.get("_id"));
            row.put("label", label);
            if (!blockers.isEmpty()) {
                row.put("blockers", blockers);
                notReady.add(row);
                continue;
            }
            Document saved = markFinalized(doc, actorId);
            row.put("qualifiers", QualificationReads.listOf(doc, "qualifiers").size());
            finalized.add(row);
            tellCoaches(saved, null);
        }
        Set<@Nullable Object> genders = new LinkedHashSet<>();
        docs.forEach(d -> genders.add(d.get("gender")));
        for (Object gender : genders) {
            recompute.syncEntries(competitionId, gender);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("finalized", finalized);
        out.put("notReady", notReady);
        out.put("finals", reads.list(competitionId));
        return out;
    }

    private Document byId(Object id) {
        return Objects.requireNonNull(findOne(MODEL, id, null));
    }

    /** {@code qualifications.updateById(id, update)}: a plain object is a {@code $set}; the document after. */
    private @Nullable Document update(@Nullable Object id, Map<String, ?> update) {
        return compat.findOneAndUpdate(mongo.getDb(), MODEL, compat.notDeleted(MODEL, Map.of("_id", id)), update);
    }

    private static Map<String, Object> set(@Nullable Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) Objects.requireNonNull(kv[i]), kv[i + 1]);
        }
        return Map.of("$set", m);
    }

    private static ApiException rule(String message) {
        return ApiException.of(ErrorCode.BUSINESS_RULE_VIOLATION, message, Map.of());
    }

    private static ApiException invalid(String message) {
        return ApiException.of(ErrorCode.VALIDATION_ERROR, message, Map.of());
    }

    /** {@code withdraw(actor, id, { playerId, reason = '', competitionId })}: the next in rank fills the place. */
    public Document withdraw(
            @Nullable Object actorId,
            Object qualificationId,
            Object playerId,
            Object reason,
            @Nullable Object competitionId) {
        Document doc = fin(qualificationId, competitionId);
        if (JsValues.truthy(doc.get("frozenAt"))) {
            throw rule("This final has started; a withdrawal can no longer be replaced.");
        }
        if (QualificationReads.listOf(doc, "qualifiers").stream()
                .noneMatch(q -> QualificationReads.sameId(JsValues.get(q, "player"), playerId))) {
            throw invalid("That player is not a qualifier of this final");
        }
        String why = JsValues.string(reason);
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("player", playerId);
        entry.put("by", JsValues.truthy(actorId) ? actorId : null);
        entry.put("reason", why.length() > 300 ? why.substring(0, 300) : why);
        update(doc.get("_id"), Map.of("$push", Map.of("withdrawn", entry)));
        recomputeKeepingFinalized(doc);
        return byId(Objects.requireNonNull(doc.get("_id")));
    }

    /**
     * {@code _recomputeKeepingFinalized(doc)}: a finalized final stays finalized with the next in rank in the freed
     * place (that coach emailed); a new tie at the cut sends it back to "not finalized".
     */
    private void recomputeKeepingFinalized(Document doc) {
        Object id = Objects.requireNonNull(doc.get("_id"));
        boolean finalized = JsValues.truthy(doc.get("finalizedAt"));
        if (finalized) {
            update(id, set("finalizedAt", null, "staleSince", null, "staleNote", ""));
        }
        recompute.onCompetitionOneChange(doc.get("competition"), doc.get("gender"), scope(doc));
        if (!finalized) {
            return;
        }
        // Node reads fresh.status on a final the recompute may have deleted: a TypeError (500) either way
        Document fresh = Objects.requireNonNull(findOne(MODEL, id, null));
        if (!"set".equals(fresh.get("status"))) {
            return;
        }
        Document saved = Objects.requireNonNull(
                update(id, set("finalizedAt", doc.get("finalizedAt"), "finalizedBy", doc.get("finalizedBy"))));
        recompute.syncEntries(doc.get("competition"), doc.get("gender"));
        tellCoaches(saved, doc);
    }

    /** {@code reinstate(actor, id, { playerId, competitionId })}: undo a withdrawal while the final has not started. */
    public Document reinstate(Object qualificationId, Object playerId, @Nullable Object competitionId) {
        Document doc = fin(qualificationId, competitionId);
        if (JsValues.truthy(doc.get("frozenAt"))) {
            throw rule("This final has started.");
        }
        Object player = playerId instanceof String s && ObjectId.isValid(s) ? new ObjectId(s) : playerId;
        update(doc.get("_id"), Map.of("$pull", Map.of("withdrawn", Map.of("player", player))));
        recomputeKeepingFinalized(doc);
        return byId(Objects.requireNonNull(doc.get("_id")));
    }

    /** {@code recordAllRoundDraw(actor, id, { ageGroup, order, competitionId })}: Competition II's drawn tie order. */
    public Document recordAllRoundDraw(
            @Nullable Object actorId,
            Object qualificationId,
            @Nullable Object ageGroup,
            @Nullable Object order,
            @Nullable Object competitionId) {
        Document doc = fin(qualificationId, competitionId);
        if (JsValues.truthy(doc.get("finalizedAt")) || JsValues.truthy(doc.get("frozenAt"))) {
            throw rule("This final is already finalized.");
        }
        if (!"competition_2".equals(doc.get("competitionType"))) {
            throw invalid("Competition III ties are drawn on the Competition I standing (Scores tab)");
        }
        if (!(order instanceof List<?> drawn) || drawn.size() < 2) {
            throw invalid("Give the drawn order of the tied players");
        }
        Set<@Nullable String> tiedHere = new java.util.HashSet<>();
        for (Object t : QualificationReads.listOf(doc, "tied")) {
            if (Objects.equals(JsValues.get(t, "sourceAgeGroup"), ageGroup)) {
                tiedHere.add(idOf(JsValues.get(t, "player")));
            }
        }
        if (!drawn.stream().allMatch(id -> tiedHere.contains(JsValues.string(id))) || drawn.size() != tiedHere.size()) {
            throw invalid("The draw must name exactly the tied players");
        }
        List<Object> drawOrders = new ArrayList<>();
        for (Object d : QualificationReads.listOf(doc, "drawOrders")) {
            if (!Objects.equals(JsValues.get(d, "ageGroup"), ageGroup)) {
                drawOrders.add(d);
            }
        }
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("ageGroup", ageGroup);
        entry.put("order", drawn);
        entry.put("by", JsValues.truthy(actorId) ? actorId : null);
        entry.put("at", Date.from(clock.instant()));
        drawOrders.add(entry);
        update(doc.get("_id"), set("drawOrders", drawOrders));
        recompute.onCompetitionOneChange(doc.get("competition"), doc.get("gender"), scope(doc));
        return byId(Objects.requireNonNull(doc.get("_id")));
    }

    /** {@code reopen(actor, id, { competitionId })}: Super Admin only, before the final's first score. */
    public Document reopen(Object qualificationId, @Nullable Object competitionId) {
        Document doc = fin(qualificationId, competitionId);
        if (!JsValues.truthy(doc.get("finalizedAt"))) {
            throw rule("This final is not finalized.");
        }
        if (JsValues.truthy(doc.get("frozenAt"))
                || recompute.started(
                        doc.get("competition"),
                        String.valueOf(doc.get("competitionType")),
                        doc.get("gender"),
                        doc.get("ageGroup"),
                        doc.get("apparatus"))) {
            throw rule("This final has started and can no longer be reopened.");
        }
        update(doc.get("_id"), set("finalizedAt", null, "finalizedBy", null, "staleSince", null, "staleNote", ""));
        recompute.onCompetitionOneChange(doc.get("competition"), doc.get("gender"), scope(doc));
        return byId(Objects.requireNonNull(doc.get("_id")));
    }

    private record Coached(String teamName, List<Map<String, Object>> players) {}

    /** {@code _tellCoaches(saved, existing)}: one email per coach whose players newly qualified. */
    void tellCoaches(Document saved, @Nullable Document existing) {
        if (!JsValues.truthy(saved.get("finalizedAt"))) {
            return;
        }
        Set<@Nullable String> before = new java.util.HashSet<>();
        if (existing != null) {
            QualificationReads.listOf(existing, "qualifiers").forEach(q -> before.add(idOf(JsValues.get(q, "player"))));
        }
        List<Map<?, ?>> added = new ArrayList<>();
        for (Object q : QualificationReads.listOf(saved, "qualifiers")) {
            if (!before.contains(idOf(JsValues.get(q, "player")))) {
                added.add((Map<?, ?>) q);
            }
        }
        if (added.isEmpty()) {
            return;
        }
        Set<String> ids = new LinkedHashSet<>();
        for (Map<?, ?> q : added) {
            String id = idOf(q.get("team"));
            if (JsValues.truthy(id)) {
                ids.add(id);
            }
        }
        Map<String, Document> teams = new LinkedHashMap<>();
        if (!ids.isEmpty()) {
            Document filter = new Document("_id", new Document("$in", new ArrayList<>(ids)));
            for (Document t : compat.find(mongo.getDb(), "Team", compat.notDeleted("Team", filter), "name coach")) {
                teams.put(JsValues.string(t.get("_id")), t);
            }
        }
        Map<String, Coached> byCoach = new LinkedHashMap<>();
        for (Map<?, ?> q : added) {
            Document team = teams.get(String.valueOf(idOf(q.get("team"))));
            if (team == null || !JsValues.truthy(team.get("coach"))) {
                continue;
            }
            Coached c = byCoach.computeIfAbsent(
                    String.valueOf(idOf(team.get("coach"))),
                    k -> new Coached(JsValues.string(team.get("name")), new ArrayList<>()));
            Map<String, Object> p = new LinkedHashMap<>();
            p.put("name", q.get("playerName"));
            p.put("replacement", JsValues.truthy(q.get("replacement")));
            c.players().add(p);
        }
        Document competition =
                findOne("Competition", Objects.requireNonNull(saved.get("competition")), "name customAgeGroups");
        Object name = competition == null ? null : competition.get("name");
        String competitionName = JsValues.truthy(name) ? JsValues.string(name) : "the competition";
        String label = QualificationReads.finalLabel(saved, competition);
        byCoach.forEach((coachId, info) -> {
            try {
                Document coach = findOne("Coach", coachId, null);
                if (coach != null) {
                    notifications.coachQualifiers(coach, competitionName, label, info.teamName(), info.players());
                }
            } catch (RuntimeException e) {
                log.atError().addKeyValue("error", e.getMessage()).log("Could not send the qualifiers email");
            }
        });
    }
}
