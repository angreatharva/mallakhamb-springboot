package com.mallakhamb.modules.competition.application;

import com.mallakhamb.engines.rulebook.Rulebook;
import com.mallakhamb.engines.rulebook.RulebookRegistry;
import com.mallakhamb.kernel.number.JsNumber;
import com.mallakhamb.kernel.time.JsDate;
import com.mallakhamb.kernel.vocabulary.CompetitionStatus;
import com.mallakhamb.platform.cache.NodeCache;
import com.mallakhamb.platform.error.ApiException;
import com.mallakhamb.platform.error.ErrorCode;
import com.mallakhamb.platform.json.JsJson;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.mongo.MongooseCompat;
import java.time.Clock;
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
 * competition.service.js (CompetitionService) and competition.repository.js: the reads. Lists are cached for five
 * minutes under {@code competitions:*} and one competition under {@code competition:<id>}, as Node caches them.
 */
@Service
public class CompetitionService {

    private static final String MODEL = "Competition";
    private static final int TTL = 300;

    private final MongoTemplate mongo;
    private final MongooseCompat compat;
    private final NodeCache cache;
    private final Clock clock;
    private final RulebookRegistry rulebooks;

    private final com.mallakhamb.realtime.api.RealtimePublisher publisher;

    public CompetitionService(
            MongoTemplate mongo,
            MongooseCompat compat,
            NodeCache cache,
            Clock clock,
            RulebookRegistry rulebooks,
            com.mallakhamb.realtime.api.RealtimePublisher publisher) {
        this.mongo = mongo;
        this.compat = compat;
        this.cache = cache;
        this.clock = clock;
        this.rulebooks = rulebooks;
        this.publisher = publisher;
    }

    private Date nowDate() {
        return new Date(clock.millis());
    }

    /** {@code cacheService.delete('competition:<id>')}, then {@code deletePattern('competitions:*')}. */
    private void forget(@Nullable String id) {
        if (id != null) {
            cache.delete("competition:" + id);
        }
        cache.deletePattern("competitions:*");
    }

    /** {@code new Date(value).getTime()}: a Date's time, null's 0, a string parsed, anything else NaN. */
    private static double time(@Nullable Object value) {
        return switch (value) {
            case null -> 0;
            case Date d -> d.getTime();
            case Number n -> n.doubleValue();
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

    private static ApiException invalid(String message) {
        return ApiException.of(ErrorCode.VALIDATION_ERROR, message, Map.of());
    }

    private static ApiException rule(String message, String field, @Nullable Object value) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put(field, value);
        return ApiException.of(ErrorCode.BUSINESS_RULE_VIOLATION, message, details);
    }

    /** validateDates(startDate, endDate). */
    private static void validateDates(@Nullable Object startDate, @Nullable Object endDate) {
        double start = time(startDate);
        double end = time(endDate);
        if (Double.isNaN(start)) {
            throw invalid("Invalid start date");
        }
        if (Double.isNaN(end)) {
            throw invalid("Invalid end date");
        }
        if (end < start) {
            throw invalid("End date cannot be before start date");
        }
    }

    /** determineStatus(startDate, endDate) on the clock. */
    private CompetitionStatus statusFor(@Nullable Object startDate, @Nullable Object endDate) {
        double now = clock.millis();
        if (now < time(startDate)) {
            return CompetitionStatus.UPCOMING;
        }
        return now <= time(endDate) ? CompetitionStatus.ONGOING : CompetitionStatus.COMPLETED;
    }

    /** The competition by id, not deleted, else 404 (an id that does not cast answers Mongoose's 400 first). */
    private Document live(String id) {
        Map<String, Object> byId = new LinkedHashMap<>();
        byId.put("_id", id);
        Document competition = compat.findOne(mongo.getDb(), MODEL, compat.notDeleted(MODEL, byId), null);
        if (competition == null || JsValues.truthy(competition.get("isDeleted"))) {
            throw notFound(id);
        }
        return competition;
    }

    /** BaseRepository.updateById(id, updates): {@code $set} on the live document, validators run, the new document. */
    private @Nullable Document updateById(String id, Map<String, Object> updates) {
        Map<String, Object> byId = new LinkedHashMap<>();
        byId.put("_id", id);
        return compat.findOneAndUpdate(mongo.getDb(), MODEL, compat.notDeleted(MODEL, byId), Map.of("$set", updates));
    }

    /**
     * createCompetition(data, createdBy): sanitized, the fee fields dropped, apparatus and age groups applied; refused
     * when a live meet has the same name, year and place; the status from the dates; the creator its first admin.
     */
    public Map<String, Object> create(Map<String, Object> body, Object createdBy) {
        Rulebook r = rulebooks.current();
        Map<String, Object> data = CompetitionRules.applyAgeGroups(
                r,
                CompetitionRules.applyApparatusByGender(
                        r, CompetitionRules.stripFeeFields(CompetitionRules.sanitize(body)), List.of()),
                null);
        validateDates(data.get("startDate"), data.get("endDate"));
        Map<String, Object> same = new LinkedHashMap<>();
        same.put("name", data.get("name"));
        same.put("year", data.get("year"));
        same.put("place", data.get("place"));
        same.put("isDeleted", false);
        if (compat.findOne(mongo.getDb(), MODEL, compat.notDeleted(MODEL, same), null) != null) {
            throw ApiException.of(
                    ErrorCode.CONFLICT, "Competition with same name, year, and place already exists", Map.of());
        }
        Map<String, Object> input = new LinkedHashMap<>(data);
        input.put(
                "status", statusFor(data.get("startDate"), data.get("endDate")).wire());
        input.put("createdBy", createdBy);
        input.put("admins", List.of(createdBy));
        input.put("registeredTeams", List.of());
        input.put("isDeleted", false);
        Document doc = compat.insertDocument(mongo.getDb(), MODEL, compat.document(MODEL, input));
        forget(null);
        Map<String, Object> created = new LinkedHashMap<>();
        created.put("competitionId", doc.get("_id"));
        for (String k : List.of("name", "status", "startDate", "endDate")) {
            if (doc.containsKey(k)) {
                created.put(k, doc.get(k));
            }
        }
        created.put("timestamp", nowDate());
        publisher.toAll("competition_created", created);
        return compat.toObject(MODEL, doc);
    }

    /**
     * updateCompetition(id, updates): create's rules on the stored meet (its types for the apparatus, its own age
     * groups); {@code _id}, the creator, the entries and the deletion flag are never written.
     */
    public @Nullable Document update(String id, Map<String, Object> updates) {
        Document competition = live(id);
        Rulebook r = rulebooks.current();
        Map<String, Object> data = CompetitionRules.applyAgeGroups(
                r,
                CompetitionRules.applyApparatusByGender(
                        r,
                        CompetitionRules.stripFeeFields(CompetitionRules.sanitize(updates)),
                        competition.get("competitionTypes")),
                competition);
        if (JsValues.truthy(data.get("startDate")) || JsValues.truthy(data.get("endDate"))) {
            validateDates(
                    JsValues.truthy(data.get("startDate")) ? data.get("startDate") : competition.get("startDate"),
                    JsValues.truthy(data.get("endDate")) ? data.get("endDate") : competition.get("endDate"));
        }
        Map<String, Object> allowed = new LinkedHashMap<>(data);
        List.of("_id", "createdBy", "registeredTeams", "isDeleted").forEach(allowed::remove);
        Document updated = updateById(id, allowed);
        forget(id);
        Map<String, Object> notice = new LinkedHashMap<>();
        notice.put("competitionId", id);
        notice.put("updates", allowed);
        notice.put("timestamp", nowDate());
        publisher.toRoom("competition_" + id, "competition_updated", notice);
        return updated;
    }

    /**
     * assignAdmin / removeAdmin, both sides of the link: the meet's {@code admins} and the admin's {@code competitions}
     * (strings, deduplicated, cast back by Mongoose); the meet returned with its admins' cards. {@code competitionRoute}
     * is competitionService's (the ids in the 404s, the caches cleared); otherwise superAdminService's.
     */
    public @Nullable Document linkAdmin(String id, @Nullable Object adminId, boolean add, boolean competitionRoute) {
        Map<String, Object> byId = new LinkedHashMap<>();
        byId.put("_id", id);
        Document competition = compat.findOne(mongo.getDb(), MODEL, compat.notDeleted(MODEL, byId), null);
        if (competition == null || JsValues.truthy(competition.get("isDeleted"))) {
            throw competitionRoute
                    ? notFound(id)
                    : ApiException.of(ErrorCode.NOT_FOUND, "Competition not found", Map.of());
        }
        String adminKey = JsValues.string(adminId);
        Document admin = null;
        if (add) {
            admin = adminId == null ? null : compat.findById(mongo.getDb(), "Admin", adminId, null);
            if (admin == null) {
                throw ApiException.of(
                        ErrorCode.NOT_FOUND,
                        competitionRoute ? "Admin with id '" + adminKey + "' not found" : "Admin not found",
                        Map.of());
            }
        }
        updateById(id, Map.of("admins", relinked(competition.get("admins"), adminKey, add)));
        if (!add) {
            admin = adminId == null ? null : compat.findById(mongo.getDb(), "Admin", adminId, null);
        }
        if (admin != null) {
            List<String> meets = relinked(admin.get("competitions"), id, add);
            Map<String, Object> adminById = new LinkedHashMap<>();
            adminById.put("_id", adminId);
            compat.findOneAndUpdate(mongo.getDb(), "Admin", adminById, Map.of("$set", Map.of("competitions", meets)));
        }
        if (competitionRoute) {
            forget(id);
        }
        Document out = compat.findOne(mongo.getDb(), MODEL, compat.notDeleted(MODEL, byId), null);
        if (out != null) {
            compat.populate(mongo.getDb(), MODEL, new ArrayList<>(List.of(out)), "admins", "name email role isActive");
        }
        return out;
    }

    /**
     * {@code Array.from(new Set([...list.map(String), key]))} to add; {@code list.map(String).filter(v => v !== key)}
     * to remove (which keeps any other duplicates).
     */
    private static List<String> relinked(@Nullable Object list, String key, boolean add) {
        List<String> out = new ArrayList<>();
        for (Object v : list instanceof List<?> l ? l : List.of()) {
            out.add(JsValues.string(v));
        }
        if (add) {
            out.add(key);
            return new ArrayList<>(new java.util.LinkedHashSet<>(out));
        }
        out.removeIf(key::equals);
        return out;
    }

    /** deleteCompetition(id): a soft delete, refused once the meet has started. */
    public void delete(String id) {
        Document competition = live(id);
        Object status = competition.get("status");
        if (CompetitionStatus.ONGOING.wire().equals(status)
                || CompetitionStatus.COMPLETED.wire().equals(status)) {
            throw rule("Cannot delete competition that has started or completed", "status", status);
        }
        if (updateById(id, Map.of("isDeleted", true)) == null) {
            throw notFound(id);
        }
        // adminRepository.removeCompetitionFromAll writes nothing in Node: BaseRepository.updateMany wraps the $pull in
        // a $set, which Mongoose drops (F46); kept as Node behaves
        forget(id);
    }

    /** updateCompetitionStatus(id, status): ongoing not before the start, completed only after the end. */
    public @Nullable Document setStatus(String id, Object status) {
        Document competition = live(id);
        double now = clock.millis();
        if (CompetitionStatus.ONGOING.wire().equals(status) && now < time(competition.get("startDate"))) {
            throw rule("Cannot set status to ongoing before start date", "startDate", competition.get("startDate"));
        }
        if (CompetitionStatus.COMPLETED.wire().equals(status) && now <= time(competition.get("endDate"))) {
            throw rule("Cannot set status to completed before end date", "endDate", competition.get("endDate"));
        }
        Map<String, Object> set = new LinkedHashMap<>();
        set.put("status", status);
        Document updated = updateById(id, set);
        forget(id);
        Map<String, Object> notice = new LinkedHashMap<>();
        notice.put("competitionId", id);
        notice.put("oldStatus", competition.get("status"));
        notice.put("newStatus", status);
        notice.put("timestamp", nowDate());
        publisher.toRoom("competition_" + id, "competition_status_updated", notice);
        return updated;
    }

    /** {@code new NotFoundError('Competition', id)}. */
    static ApiException notFound(Object id) {
        return ApiException.of(
                ErrorCode.NOT_FOUND, "Competition with id '" + JsValues.string(id) + "' not found", Map.of());
    }

    /** A JS number as a Mongo count: NaN (and 0) mean "not applied". */
    private static int count(double n) {
        return Double.isNaN(n) ? 0 : (int) n;
    }

    /**
     * getCompetitions(filters, { page, limit, sort }): {@code { competitions, total, page, pages }}. {@code page} and
     * {@code limit} are JS numbers (NaN included: no skip, no limit, and null in the answer); {@code sort} is one field.
     */
    public Map<String, Object> list(
            @Nullable Object status,
            @Nullable Object level,
            double year,
            @Nullable Object search,
            double page,
            double limit,
            Document sort) {
        Map<String, Object> criteria = new LinkedHashMap<>();
        criteria.put("isDeleted", false);
        if (JsValues.truthy(status)) {
            criteria.put("status", status);
        }
        if (JsValues.truthy(level)) {
            criteria.put("level", level);
        }
        if (!Double.isNaN(year) && year != 0) {
            criteria.put("year", year);
        }
        if (JsValues.truthy(search)) {
            String s = JsValues.string(search);
            // String(search).slice(0, 100), every regex character escaped: a literal match
            String term = s.substring(0, Math.min(100, s.length())).replaceAll("[.*+?^${}()|\\[\\]\\\\]", "\\\\$0");
            criteria.put(
                    "$or",
                    List.of(
                            new Document("name", new Document("$regex", term).append("$options", "i")),
                            new Document("place", new Document("$regex", term).append("$options", "i"))));
        }
        Map<String, Object> keyed = new LinkedHashMap<>();
        keyed.put("criteria", criteria);
        keyed.put("page", page);
        keyed.put("limit", limit);
        keyed.put("sort", sort);
        String key = "competitions:list:" + JsJson.stringify(keyed);
        Object cached = cache.get(key);
        if (cached != null) {
            @SuppressWarnings("unchecked")
            Map<String, Object> hit = (Map<String, Object>) cached;
            return hit;
        }
        Map<String, Object> query = compat.notDeleted(MODEL, criteria);
        List<Document> competitions =
                compat.find(mongo.getDb(), MODEL, query, null, sort, count((page - 1) * limit), count(limit));
        compat.populate(mongo.getDb(), MODEL, competitions, "admins", "name email");
        long total = compat.count(mongo.getDb(), MODEL, query);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("competitions", competitions);
        result.put("total", total);
        result.put("page", page);
        result.put("pages", Math.ceil(total / limit));
        cache.set(key, result, TTL);
        return result;
    }

    /** getUpcomingCompetitions({ limit }): starting after now, soonest first. */
    public List<Document> upcoming(double limit) {
        String key = "competitions:upcoming:" + JsNumber.toString(limit);
        Object cached = cache.get(key);
        if (cached != null) {
            @SuppressWarnings("unchecked")
            List<Document> hit = (List<Document>) cached;
            return hit;
        }
        Map<String, Object> criteria = new LinkedHashMap<>();
        criteria.put("startDate", Map.of("$gt", new Date(clock.millis())));
        criteria.put("isDeleted", false);
        List<Document> competitions = compat.find(
                mongo.getDb(),
                MODEL,
                compat.notDeleted(MODEL, criteria),
                null,
                new Document("startDate", 1),
                0,
                count(limit));
        compat.populate(mongo.getDb(), MODEL, competitions, "admins", "name email");
        cache.set(key, competitions, TTL);
        return competitions;
    }

    /** getCompetitionsByStatus(status, { page, limit }): the repository reads the limit only. */
    public List<Document> byStatus(String status, double limit) {
        Map<String, Object> criteria = new LinkedHashMap<>();
        criteria.put("status", status);
        criteria.put("isDeleted", false);
        return compat.find(mongo.getDb(), MODEL, compat.notDeleted(MODEL, criteria), null, null, 0, count(limit));
    }

    /** getCompetitionById(id, { includeRegisteredTeams }): the entries only when asked for. */
    public Document get(String id, boolean includeRegisteredTeams) {
        String key = "competition:" + id + (includeRegisteredTeams ? ":full" : "");
        if (cache.get(key) instanceof Document hit) {
            return hit;
        }
        Map<String, Object> byId = new LinkedHashMap<>();
        byId.put("_id", id);
        Document competition = compat.findOne(
                mongo.getDb(),
                MODEL,
                compat.notDeleted(MODEL, byId),
                includeRegisteredTeams ? null : "-registeredTeams");
        if (competition == null || JsValues.truthy(competition.get("isDeleted"))) {
            throw notFound(id);
        }
        List<Document> one = new ArrayList<>(List.of(competition));
        compat.populate(mongo.getDb(), MODEL, one, "admins", "name email");
        if (includeRegisteredTeams) {
            compat.populate(mongo.getDb(), MODEL, one, "registeredTeams.team", "name");
            compat.populate(mongo.getDb(), MODEL, one, "registeredTeams.coach", "name email");
        }
        cache.set(key, competition, TTL);
        return competition;
    }
}
