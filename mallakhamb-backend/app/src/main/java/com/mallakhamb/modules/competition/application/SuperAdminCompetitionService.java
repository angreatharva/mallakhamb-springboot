package com.mallakhamb.modules.competition.application;

import com.mallakhamb.engines.rulebook.Rulebook;
import com.mallakhamb.engines.rulebook.RulebookRegistry;
import com.mallakhamb.kernel.number.JsNumber;
import com.mallakhamb.kernel.time.JsDate;
import com.mallakhamb.platform.audit.Corrections;
import com.mallakhamb.platform.error.ApiException;
import com.mallakhamb.platform.error.ErrorCode;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.mongo.MongooseCompat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.bson.Document;
import org.jspecify.annotations.Nullable;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Service;

/**
 * super-admin.service.js, the competitions: create and update with the fee window (normalizeFeeWindow), the team
 * size and the fee, but no request validator; the list, one meet, delete (competitionService's) and restore, each
 * change a correction in the audit log.
 */
@Service
public class SuperAdminCompetitionService {

    private static final String MODEL = "Competition";
    private static final String ADMIN_CARD = "name email role isActive";

    /** TEAM_SIZES: the squad sizes the team championship counts (4 counts 3, 6 counts 5). */
    private static final List<Double> TEAM_SIZES = List.of(4.0, 6.0);

    private static final String TEAM_SIZE_MESSAGE = "Max team size must be 4 or 6 players per age group";
    private static final String FEE_MESSAGE = "A valid per-player fee (INR) is required for each competition";

    /** updateCompetition's audited fields. */
    private static final List<String> FIELDS = List.of(
            "name",
            "level",
            "place",
            "year",
            "startDate",
            "endDate",
            "registrationOpenDate",
            "feeDueDate",
            "playerFee",
            "lateFee",
            "apparatusFees",
            "maxTeamSize",
            "competitionTypes",
            "apparatusByGender",
            "ageGroups",
            "customAgeGroups",
            "description",
            "status");

    private final MongoTemplate mongo;
    private final MongooseCompat compat;
    private final RulebookRegistry rulebooks;
    private final Corrections corrections;
    private final CompetitionService competitions;

    public SuperAdminCompetitionService(
            MongoTemplate mongo,
            MongooseCompat compat,
            RulebookRegistry rulebooks,
            Corrections corrections,
            CompetitionService competitions) {
        this.mongo = mongo;
        this.compat = compat;
        this.rulebooks = rulebooks;
        this.corrections = corrections;
        this.competitions = competitions;
    }

    static ApiException invalid(String message) {
        return ApiException.of(ErrorCode.VALIDATION_ERROR, message, Map.of());
    }

    static ApiException notFound(String what) {
        return ApiException.of(ErrorCode.NOT_FOUND, what + " not found", Map.of());
    }

    /** JS {@code Number(value)}. */
    static double number(@Nullable Object value) {
        return switch (value) {
            case null -> 0;
            case Number n -> n.doubleValue();
            case Boolean b -> b ? 1 : 0;
            case String s -> JsNumber.numberOf(s);
            case Object o when o == UNDEFINED -> Double.NaN;
            case List<?> l when l.isEmpty() -> 0;
            case List<?> l when l.size() == 1 -> number(JsValues.string(l.getFirst()));
            default -> Double.NaN;
        };
    }

    /** {@code new Date(raw)}, the time or NaN. */
    static double dateOf(Object raw) {
        return switch (raw) {
            case Date d -> d.getTime();
            case Number n -> n.doubleValue();
            case Boolean b -> b ? 1 : 0;
            case String s -> {
                try {
                    yield JsDate.parse(s, java.time.ZoneId.systemDefault());
                } catch (JsDate.UnsupportedDateFormatException e) {
                    yield Double.NaN;
                }
            }
            default -> Double.NaN;
        };
    }

    /** readWindowDate(payload, field): absent; present and empty (null); present, a Date; else a ValidationError. */
    private record WindowDate(boolean present, @Nullable Date value) {}

    private static WindowDate readWindowDate(Map<String, Object> payload, String field) {
        if (!payload.containsKey(field)) {
            return new WindowDate(false, null);
        }
        Object raw = payload.get(field);
        if (raw == null || "".equals(raw)) {
            return new WindowDate(true, null);
        }
        double t = dateOf(raw);
        if (Double.isNaN(t)) {
            throw invalid(field + " must be a valid date");
        }
        return new WindowDate(true, new Date((long) t));
    }

    /** {@code effective(incoming, stored)}: the incoming value, else the stored one when it reads as a date. */
    private static @Nullable Date effective(WindowDate incoming, @Nullable Object stored) {
        if (incoming.present()) {
            return incoming.value();
        }
        if (stored == null) {
            return null;
        }
        double t = dateOf(stored);
        return Double.isNaN(t) ? null : new Date((long) t);
    }

    /**
     * normalizeFeeWindow(payload, existing): the window's dates read ('' clears one), the late fee a number ('' is 0),
     * then opening before the deadline, both before the start, the deadline before the end, and no late fee without a
     * deadline.
     */
    static Map<String, Object> normalizeFeeWindow(Map<String, Object> payload, @Nullable Map<String, Object> existing) {
        Map<String, Object> body = new LinkedHashMap<>(payload);
        WindowDate openDate = readWindowDate(payload, "registrationOpenDate");
        WindowDate dueDate = readWindowDate(payload, "feeDueDate");
        WindowDate endDate = readWindowDate(payload, "endDate");
        WindowDate startDate = readWindowDate(payload, "startDate");
        if (openDate.present()) {
            body.put("registrationOpenDate", openDate.value());
        }
        if (dueDate.present()) {
            body.put("feeDueDate", dueDate.value());
        }
        if (payload.containsKey("lateFee")) {
            Object raw = payload.get("lateFee");
            if (raw == null || "".equals(raw)) {
                body.put("lateFee", 0);
            } else {
                double lateFee = number(raw);
                if (!Double.isFinite(lateFee) || lateFee < 0) {
                    throw invalid("Late fee must be a number of rupees, zero or more");
                }
                body.put("lateFee", lateFee);
            }
        }
        Map<String, Object> stored = existing == null ? Map.of() : existing;
        Date start = effective(startDate, stored.get("startDate"));
        Date open = effective(openDate, stored.get("registrationOpenDate"));
        Date due = effective(dueDate, stored.get("feeDueDate"));
        Date end = effective(endDate, stored.get("endDate"));
        if (open != null && due != null && open.after(due)) {
            throw invalid("The last date to pay fees cannot be before the competition opening date");
        }
        if (open != null && start != null && !open.before(start)) {
            throw invalid("The competition opening date must be before the competition start date");
        }
        if (due != null && start != null && !due.before(start)) {
            throw invalid("The last date to pay fees must be before the competition start date");
        }
        if (due != null && end != null && !due.before(end)) {
            throw invalid("The last date to pay fees must be before the competition end date");
        }
        double effectiveLateFee =
                body.containsKey("lateFee") ? number(body.get("lateFee")) : number(stored.get("lateFee"));
        if (Double.isNaN(effectiveLateFee)) {
            effectiveLateFee = 0; // Number(existing?.lateFee) || 0
        }
        if (effectiveLateFee > 0 && due == null) {
            throw invalid("Set a last date to pay fees before setting a late fee amount");
        }
        return body;
    }

    /** {@code payload[key]}, an absent key as JS's undefined (which {@code Number()} reads as NaN). */
    private static @Nullable Object field(Map<String, Object> payload, String key) {
        return payload.containsKey(key) ? payload.get(key) : UNDEFINED;
    }

    private static final Object UNDEFINED = new Object();

    private static double fee(@Nullable Object raw) {
        double playerFee = raw instanceof Number n ? n.doubleValue() : number(raw);
        if (!Double.isFinite(playerFee) || playerFee < 0) {
            throw invalid(FEE_MESSAGE);
        }
        return playerFee;
    }

    private static boolean validTeamSize(@Nullable Object value) {
        return TEAM_SIZES.contains(number(value));
    }

    private static Corrections.Actor actor(Object actorId) {
        return new Corrections.Actor(JsValues.string(actorId), null, null);
    }

    private Map<String, Object> byId(Object id) {
        Map<String, Object> q = new LinkedHashMap<>();
        q.put("_id", id);
        return compat.notDeleted(MODEL, q);
    }

    /**
     * buildCompetitionBody(payload): the fee and the window checked, apparatus and age groups applied, the team size
     * required.
     */
    Map<String, Object> buildBody(Map<String, Object> payload) {
        double playerFee = fee(field(payload, "playerFee"));
        Rulebook r = rulebooks.current();
        Map<String, Object> window = normalizeFeeWindow(payload, null);
        window.put("playerFee", playerFee);
        Map<String, Object> body =
                CompetitionRules.applyAgeGroups(r, CompetitionRules.applyApparatusByGender(r, window, List.of()), null);
        if (!validTeamSize(field(payload, "maxTeamSize"))) {
            throw invalid(TEAM_SIZE_MESSAGE);
        }
        body.put("maxTeamSize", number(payload.get("maxTeamSize")));
        return body;
    }

    /**
     * createCompetition(payload, adminId): the body built; the meet's admins (the payload's, else the creator) each get
     * it in their own list.
     */
    public Map<String, Object> create(Map<String, Object> payload, Object adminId) {
        Map<String, Object> body = buildBody(payload);
        Object given = body.get("admins");
        List<?> assigned = given instanceof List<?> l && !l.isEmpty() ? l : List.of(adminId);
        Map<String, Object> input = new LinkedHashMap<>(body);
        input.put("createdBy", adminId);
        input.put("admins", assigned);
        Document doc = compat.insertDocument(mongo.getDb(), MODEL, compat.document(MODEL, input));
        String competitionId = JsValues.string(doc.get("_id"));
        for (Object assignedId : assigned) {
            Document admin = compat.findById(mongo.getDb(), "Admin", assignedId, null);
            if (admin != null) {
                java.util.LinkedHashSet<String> meets = new java.util.LinkedHashSet<>();
                for (Object c : admin.get("competitions") instanceof List<?> l ? l : List.of()) {
                    meets.add(JsValues.string(c));
                }
                meets.add(competitionId);
                Map<String, Object> q = new LinkedHashMap<>();
                q.put("_id", assignedId);
                compat.findOneAndUpdate(
                        mongo.getDb(), "Admin", q, Map.of("$set", Map.of("competitions", new ArrayList<>(meets))));
            }
        }
        return compat.toObject(MODEL, doc);
    }

    /** getAllCompetitions(): live meets, newest first, with their admins' cards. */
    public List<Document> list() {
        Map<String, Object> live = new LinkedHashMap<>();
        live.put("isDeleted", false);
        List<Document> found = compat.find(
                mongo.getDb(), MODEL, compat.notDeleted(MODEL, live), null, new Document("createdAt", -1), 0, 0);
        compat.populate(mongo.getDb(), MODEL, found, "admins", ADMIN_CARD);
        return found;
    }

    /** getCompetitionById(id): the live meet with its admins' cards, or null. */
    public @Nullable Document get(String id) {
        Document found = compat.findOne(mongo.getDb(), MODEL, byId(id), null);
        if (found != null) {
            compat.populate(mongo.getDb(), MODEL, new ArrayList<>(List.of(found)), "admins", ADMIN_CARD);
        }
        return found;
    }

    /**
     * updateCompetition(id, payload, actorId): the window checked against the stored meet, apparatus by its types,
     * age groups by its own; the size and the fee when sent; everything else in the body written as it is (Mongoose
     * drops what the schema lacks). A correction with the field changes.
     */
    public @Nullable Document update(String id, Map<String, Object> payload, Object actorId) {
        Document existing = compat.findOne(mongo.getDb(), MODEL, byId(id), null);
        if (existing == null) {
            throw notFound("Competition");
        }
        Rulebook r = rulebooks.current();
        Map<String, Object> body = CompetitionRules.applyAgeGroups(
                r,
                CompetitionRules.applyApparatusByGender(
                        r, normalizeFeeWindow(payload, existing), existing.get("competitionTypes")),
                existing);
        if (payload.containsKey("maxTeamSize")) {
            if (!validTeamSize(field(payload, "maxTeamSize"))) {
                throw invalid(TEAM_SIZE_MESSAGE);
            }
            body.put("maxTeamSize", number(payload.get("maxTeamSize")));
        }
        if (payload.containsKey("playerFee")) {
            body.put("playerFee", fee(field(payload, "playerFee")));
        }
        Document updated = compat.findOneAndUpdate(mongo.getDb(), MODEL, byId(id), Map.of("$set", body));
        Object label =
                updated != null && JsValues.truthy(updated.get("name")) ? updated.get("name") : existing.get("name");
        corrections.record(
                actor(actorId),
                "competition",
                id,
                "COMPETITION_UPDATED",
                label == null ? null : JsValues.string(label),
                payload.get("reason"),
                existing,
                updated,
                FIELDS,
                false,
                id,
                Map.of());
        return updated;
    }

    /** deleteCompetition(id, actorId): competitionService's delete, then the correction. */
    public void delete(String id, Object actorId) {
        Document before = compat.findOne(mongo.getDb(), MODEL, byId(id), null);
        competitions.delete(id);
        corrections.record(
                actor(actorId),
                "competition",
                id,
                "COMPETITION_DELETED",
                before == null ? null : JsValues.string(before.get("name")),
                null,
                id,
                Map.of());
    }

    /** restoreCompetition(id, actorId, reason): a deleted meet live again, with a reason. */
    public @Nullable Document restore(String id, Object actorId, @Nullable Object reason) {
        String why = Corrections.requireReason(reason);
        Map<String, Object> deleted = new LinkedHashMap<>();
        deleted.put("_id", id);
        deleted.put("isDeleted", true);
        Document doc = compat.findOne(mongo.getDb(), MODEL, deleted, null);
        if (doc == null) {
            throw notFound("Deleted competition");
        }
        Map<String, Object> q = new LinkedHashMap<>();
        q.put("_id", id);
        compat.updateOne(mongo.getDb(), MODEL, q, Map.of("$set", Map.of("isDeleted", false)), false);
        corrections.record(
                actor(actorId),
                "competition",
                id,
                "COMPETITION_RESTORED",
                JsValues.string(doc.get("name")),
                why,
                id,
                Map.of());
        return compat.findOne(mongo.getDb(), MODEL, byId(id), null);
    }

    /** getDeletedCompetitions(): the restore list, last changed first. */
    public List<Document> deleted() {
        Map<String, Object> q = new LinkedHashMap<>();
        q.put("isDeleted", true);
        return compat.find(
                mongo.getDb(),
                MODEL,
                q,
                "name year place level startDate endDate updatedAt",
                new Document("updatedAt", -1),
                0,
                0);
    }
}
