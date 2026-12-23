package com.mallakhamb.modules.certificates.application;

import com.mallakhamb.kernel.vocabulary.CertificateEmailStatus;
import com.mallakhamb.kernel.vocabulary.CertificateIssueStatus;
import com.mallakhamb.kernel.vocabulary.EmailSendLogKind;
import com.mallakhamb.modules.notification.application.EmailService;
import com.mallakhamb.modules.notification.infrastructure.EmailTemplates;
import com.mallakhamb.platform.audit.Corrections;
import com.mallakhamb.platform.config.AppProperties;
import com.mallakhamb.platform.error.ApiException;
import com.mallakhamb.platform.error.ErrorCode;
import com.mallakhamb.platform.json.JsStrings;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.mongo.MongooseCompat;
import com.mallakhamb.platform.mongo.fields.CertificateEmailFields;
import com.mallakhamb.platform.mongo.fields.CertificateIssueFields;
import com.mallakhamb.platform.text.LocaleCompare;
import com.mongodb.MongoWriteException;
import com.mongodb.client.model.Accumulators;
import com.mongodb.client.model.Aggregates;
import com.mongodb.client.model.Filters;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.bson.Document;
import org.bson.conversions.Bson;
import org.bson.types.ObjectId;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Service;

/**
 * certificate-mail.service.js, the Email coaches desk: the admin decides. The Gmail daily limit is shown first; a send
 * queues the chosen coaches and mails what today's allowance permits (one slot reserved per mail in the shared ledger),
 * Continue sends more, Cancel drops the queue, Retry puts failed and uncertain ones back. Nothing runs on its own but
 * the heartbeat's {@link #tick()}: a send that died mid-flight becomes {@code uncertain}, and a batch sent with
 * "continue automatically" drains after the morning hour (IST). The mail is a link to the public page, not an
 * attachment.
 */
@Service
public class CertificateMail {

    private static final Logger log = LoggerFactory.getLogger(CertificateMail.class);
    private static final String ROW = "CertificateEmail";
    private static final String ISSUE = "CertificateIssue";
    private static final long LEASE_MS = 5 * 60 * 1000L;
    private static final int IST_OFFSET_MIN = 330;
    private static final Pattern INT = Pattern.compile("^\\s*([-+]?\\d+)");
    private static final String KIND = EmailSendLogKind.CERTIFICATES.wire();

    private final MongoTemplate mongo;
    private final MongooseCompat compat;
    private final Clock clock;
    private final AppProperties properties;
    private final EmailService email;
    private final CertificateIssuing issuing;
    private final CertificateMeets meets;
    private final CertificateListing listing;
    private final Corrections corrections;
    private final long gapMs;
    private final Object drains = new Object();
    private final SecureRandom random = new SecureRandom();

    public CertificateMail(
            MongoTemplate mongo,
            MongooseCompat compat,
            Clock clock,
            AppProperties properties,
            EmailService email,
            CertificateIssuing issuing,
            CertificateMeets meets,
            CertificateListing listing,
            Corrections corrections,
            @Value("${mallakhamb.certificates.email-gap-ms:1200}") long gapMs) {
        this.mongo = mongo;
        this.compat = compat;
        this.clock = clock;
        this.properties = properties;
        this.email = email;
        this.issuing = issuing;
        this.meets = meets;
        this.listing = listing;
        this.corrections = corrections;
        this.gapMs = gapMs;
        issuing.onTick(this::tick);
    }

    private static ApiException invalid(String message) {
        return ApiException.of(ErrorCode.VALIDATION_ERROR, message, Map.of());
    }

    private static String text(@Nullable Object v) {
        return JsValues.truthy(v) ? JsValues.string(v) : "";
    }

    private static boolean isId(String s) {
        return s.length() == 24 && s.chars().allMatch(c -> Character.digit(c, 16) >= 0);
    }

    private Date now() {
        return new Date(clock.millis());
    }

    private boolean dry() {
        return "dry-run".equals(issuing.mode());
    }

    // ---- the picture --------------------------------------------------------------------------------------------

    /** {@code quota()}: the shared Gmail picture and what the certificates desk may use now. */
    Map<String, Object> quota() {
        Map<String, Object> q = email.quotaStatus();
        int dailyLimit = q.get("dailyLimit") instanceof Number n && n.intValue() != 0 ? n.intValue() : 500;
        int reserve = q.get("reserve") instanceof Number n ? n.intValue() : 100;
        Object sent = q.get("sentLast24h");
        int allowance = q.get("availableForBulk") instanceof Number n
                ? n.intValue()
                : Math.max(0, dailyLimit - reserve - (sent instanceof Number s ? s.intValue() : 0));
        if (JsValues.truthy(q.get("exhausted")) || JsValues.truthy(q.get("degraded"))) {
            allowance = 0;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("provider", JsValues.truthy(q.get("provider")) ? q.get("provider") : null);
        out.put("dailyLimit", dailyLimit);
        out.put("sentLast24h", sent);
        out.put("reserved", JsValues.truthy(q.get("reserved")) ? q.get("reserved") : 0);
        out.put("reserve", reserve);
        out.put("allowance", allowance);
        out.put("exhausted", JsValues.truthy(q.get("exhausted")));
        out.put("degraded", JsValues.truthy(q.get("degraded")));
        out.put(
                "quotaExhaustedUntil",
                JsValues.truthy(q.get("quotaExhaustedUntil")) ? q.get("quotaExhaustedUntil") : null);
        out.put("byKind", q.get("byKind") != null ? q.get("byKind") : new LinkedHashMap<>());
        out.put("freesUp", q.get("freesUp") != null ? q.get("freesUp") : List.of());
        out.put("mode", issuing.mode());
        return out;
    }

    private static Map<String, Object> dryFilter(boolean dry) {
        Map<String, Object> filter = new LinkedHashMap<>();
        if (!dry) {
            filter.put(CertificateEmailFields.DRY_RUN, Map.of("$ne", true));
        }
        return filter;
    }

    private static boolean has(Document row, CertificateEmailStatus... statuses) {
        for (CertificateEmailStatus s : statuses) {
            if (s.wire().equals(row.get(CertificateEmailFields.STATUS))) {
                return true;
            }
        }
        return false;
    }

    /** {@code status(actor, competitionId)}: one row per coach with at least one issued certificate at this meet. */
    public Map<String, Object> status(CertificateMeets.Actor actor, String competitionId) {
        meets.assertScope(actor, competitionId);
        boolean dry = dry();
        List<Bson> match = new ArrayList<>(List.of(
                Filters.eq(CertificateIssueFields.COMPETITION, new ObjectId(competitionId)),
                Filters.eq(CertificateIssueFields.STATUS, CertificateIssueStatus.ISSUED.wire())));
        if (!dry) {
            match.add(Filters.ne(CertificateIssueFields.DRY_RUN, true));
        }
        List<Document> perCoach = mongo.getDb()
                .getCollection(CertificateIssueFields.COLLECTION)
                .aggregate(List.of(
                        Aggregates.match(Filters.and(match)),
                        Aggregates.group(
                                "$coach",
                                Accumulators.sum("count", 1),
                                Accumulators.first("team", "$team"),
                                Accumulators.first("teamName", "$" + CertificateIssueFields.SNAPSHOT_TEAM_NAME),
                                Accumulators.first("coachName", "$" + CertificateIssueFields.SNAPSHOT_COACH_NAME))))
                .into(new ArrayList<>());
        Map<String, Document> coaches = new HashMap<>();
        for (Document c : compat.find(
                mongo.getDb(),
                "Coach",
                Map.of(
                        "_id",
                        Map.of("$in", perCoach.stream().map(c -> c.get("_id")).toList())),
                "email firstName lastName")) {
            coaches.put(JsValues.string(c.get("_id")), c);
        }
        Map<String, Object> emailFilter = dryFilter(dry);
        emailFilter.put(CertificateEmailFields.COMPETITION, competitionId);
        List<Document> emails = compat.find(mongo.getDb(), ROW, emailFilter, null, new Document("createdAt", 1));
        Map<String, List<Document>> byCoach = new LinkedHashMap<>();
        for (Document e : emails) {
            byCoach.computeIfAbsent(JsValues.string(e.get(CertificateEmailFields.COACH)), k -> new ArrayList<>())
                    .add(e);
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Document c : perCoach) {
            String k = JsValues.string(c.get("_id"));
            Document coach = coaches.get(k);
            List<Document> history = byCoach.getOrDefault(k, List.of());
            List<Document> sent = history.stream()
                    .filter(e -> has(e, CertificateEmailStatus.SENT))
                    .toList();
            Document last = sent.isEmpty() ? null : sent.get(sent.size() - 1);
            Document queued = history.stream()
                    .filter(e -> has(e, CertificateEmailStatus.QUEUED, CertificateEmailStatus.SENDING))
                    .findFirst()
                    .orElse(null);
            Document latest = history.isEmpty() ? null : history.get(history.size() - 1);
            boolean latestBad =
                    latest != null && has(latest, CertificateEmailStatus.FAILED, CertificateEmailStatus.UNCERTAIN);
            int count = c.get("count") instanceof Number n ? n.intValue() : 0;
            int lastIncluded =
                    last != null && last.get(CertificateEmailFields.CERTIFICATES_INCLUDED) instanceof Number n
                            ? n.intValue()
                            : 0;
            String state = "not_emailed";
            if (coach == null || !JsValues.truthy(coach.get("email"))) {
                state = "no_email";
            } else if (queued != null) {
                state = "queued";
            } else if (latest != null && latestBad) {
                state = JsValues.string(latest.get(CertificateEmailFields.STATUS));
            } else if (last != null && count > lastIncluded) {
                state = "new_since";
            } else if (last != null) {
                state = "emailed";
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("coachId", k);
            row.put(
                    "coachName",
                    coach != null
                            ? JsStrings.trim(text(coach.get("firstName")) + " " + text(coach.get("lastName")))
                            : c.get("coachName"));
            row.put("email", coach != null && JsValues.truthy(coach.get("email")) ? coach.get("email") : null);
            row.put("teamId", JsValues.string(c.get("team")));
            row.put("teamName", c.get("teamName"));
            row.put("certificates", count);
            row.put("state", state);
            row.put("lastSentAt", last != null ? last.get(CertificateEmailFields.SENT_AT) : null);
            row.put("lastIncluded", lastIncluded);
            row.put("newSince", last != null ? Math.max(0, count - lastIncluded) : count);
            row.put("queuedAt", queued != null ? queued.get(CertificateEmailFields.QUEUED_AT) : null);
            row.put("carriedOver", queued != null && JsValues.truthy(queued.get(CertificateEmailFields.CARRIED_OVER)));
            row.put(
                    "autoContinue",
                    queued != null && JsValues.truthy(queued.get(CertificateEmailFields.AUTO_CONTINUE)));
            row.put(
                    "lastError",
                    latest != null && latestBad
                            ? JsValues.or(
                                    latest.get(CertificateEmailFields.LAST_ERROR),
                                    latest.get(CertificateEmailFields.STATUS))
                            : null);
            row.put("sentCount", sent.size());
            rows.add(row);
        }
        rows.sort((a, b) ->
                LocaleCompare.compare(JsValues.string(a.get("teamName")), JsValues.string(b.get("teamName"))));
        Map<String, Object> totals = new LinkedHashMap<>();
        for (Map<String, Object> r : rows) {
            totals.merge(JsValues.string(r.get("state")), 1, (x, y) -> (Integer) x + 1);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("quota", quota());
        out.put("coaches", rows);
        out.put("totals", totals);
        out.put(
                "queued",
                rows.stream().filter(r -> "queued".equals(r.get("state"))).count());
        return out;
    }

    // ---- send, continue, cancel, retry --------------------------------------------------------------------------

    /** {@code parseInt(sendNow, 10) || 0}, floored at 0; no value means no limit. */
    private static long limitOf(@Nullable Object sendNow) {
        if (sendNow == null) {
            return Long.MAX_VALUE;
        }
        Matcher m = INT.matcher(JsValues.string(sendNow));
        return Math.max(0, m.find() ? Long.parseLong(m.group(1)) : 0);
    }

    /** {@code send(actor, competitionId, { coachIds, sendNow, autoContinue })}: queue the chosen coaches, then drain. */
    public Map<String, Object> send(
            CertificateMeets.Actor actor,
            String competitionId,
            List<?> coachIds,
            @Nullable Object sendNow,
            boolean autoContinue) {
        meets.assertScope(actor, competitionId);
        if ("off".equals(issuing.mode())) {
            throw CertificateListing.rule("Certificates are switched off on this server (CERTIFICATES_MODE=off)");
        }
        Document settings =
                compat.findOne(mongo.getDb(), "CertificateMeet", Map.of("competition", competitionId), null);
        if (settings == null || !JsValues.truthy(settings.get("enabled"))) {
            throw CertificateListing.rule("Certificates are not switched on for this competition");
        }
        Set<String> unique = new LinkedHashSet<>();
        for (Object o : coachIds) {
            String s = JsValues.string(o);
            if (isId(s)) {
                unique.add(s);
            }
        }
        List<String> ids = new ArrayList<>(unique);
        if (ids.isEmpty()) {
            throw invalid("Pick at least one coach");
        }
        if (ids.size() > 1000) {
            throw invalid("Too many coaches in one go");
        }
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> coaches = (List<Map<String, Object>>)
                java.util.Objects.requireNonNull(status(actor, competitionId).get("coaches"));
        Map<String, Map<String, Object>> byId = new HashMap<>();
        coaches.forEach(c -> byId.put(JsValues.string(c.get("coachId")), c));
        String batch = HexFormat.of().formatHex(randomBytes(6));
        boolean dryRun = dry();
        int queued = 0;
        List<Map<String, Object>> skipped = new ArrayList<>();
        for (String id : ids) {
            Map<String, Object> c = byId.get(id);
            if (c == null) {
                skipped.add(skip(id, "no certificates"));
                continue;
            }
            if (!JsValues.truthy(c.get("email"))) {
                skipped.add(skip(id, "no email address"));
                continue;
            }
            Map<String, Object> input = new LinkedHashMap<>();
            input.put(CertificateEmailFields.COMPETITION, competitionId);
            input.put(CertificateEmailFields.BATCH, batch);
            input.put(CertificateEmailFields.COACH, id);
            input.put(CertificateEmailFields.TEAM, c.get("teamId"));
            input.put(CertificateEmailFields.TEAM_NAME, c.get("teamName"));
            input.put(CertificateEmailFields.COACH_NAME, c.get("coachName"));
            input.put(CertificateEmailFields.EMAIL, c.get("email"));
            input.put(CertificateEmailFields.STATUS, CertificateEmailStatus.QUEUED.wire());
            input.put(CertificateEmailFields.AUTO_CONTINUE, autoContinue);
            input.put(CertificateEmailFields.CREATED_BY, actor.id());
            input.put(CertificateEmailFields.CREATED_BY_NAME, JsValues.truthy(actor.name()) ? actor.name() : null);
            input.put(CertificateEmailFields.DRY_RUN, dryRun);
            try {
                compat.insertOne(mongo.getDb(), ROW, input);
                queued++;
            } catch (MongoWriteException e) {
                if (e.getError().getCode() == 11000) {
                    skipped.add(skip(id, "already queued"));
                    continue;
                }
                throw e;
            }
        }
        Map<String, Object> extra = new LinkedHashMap<>();
        extra.put("batch", batch);
        extra.put("requested", ids.size());
        corrections.record(
                actor.forCorrections(),
                "certificate_settings",
                competitionId,
                "CERTIFICATE_EMAILS_QUEUED",
                queued + " coach email(s) queued",
                autoContinue ? "Continue automatically" : "Manual",
                competitionId,
                extra);
        long limit = limitOf(sendNow);
        Map<String, Object> result = limit > 0 ? drain(competitionId, limit, false) : asked();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("batch", batch);
        out.put("queued", queued);
        out.put("skipped", skipped);
        out.putAll(result);
        out.putAll(left(competitionId));
        return out;
    }

    private byte[] randomBytes(int n) {
        byte[] b = new byte[n];
        random.nextBytes(b);
        return b;
    }

    private static Map<String, Object> skip(String id, String reason) {
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("coachId", id);
        s.put("reason", reason);
        return s;
    }

    private static Map<String, Object> asked() {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("sent", 0);
        r.put("failed", 0);
        r.put("stoppedBy", "asked");
        return r;
    }

    /** {@code continue(actor, competitionId, { sendNow })}. */
    public Map<String, Object> continueSending(
            CertificateMeets.Actor actor, String competitionId, @Nullable Object sendNow) {
        meets.assertScope(actor, competitionId);
        Map<String, Object> out = new LinkedHashMap<>(drain(competitionId, limitOf(sendNow), false));
        out.putAll(left(competitionId));
        return out;
    }

    /** {@code cancelQueued(actor, competitionId, { coachIds })}: every queued row, or only those coaches'. */
    public Map<String, Object> cancelQueued(
            CertificateMeets.Actor actor, String competitionId, @Nullable Object coachIds) {
        meets.assertScope(actor, competitionId);
        Map<String, Object> filter = new LinkedHashMap<>();
        filter.put(CertificateEmailFields.COMPETITION, competitionId);
        filter.put(CertificateEmailFields.STATUS, CertificateEmailStatus.QUEUED.wire());
        if (coachIds instanceof List<?> list && !list.isEmpty()) {
            List<Object> valid = new ArrayList<>();
            for (Object o : list) {
                // mongoose.isValidObjectId: a 24-hex string, or a number (which then fails to cast: a 400)
                if (o instanceof Number || o instanceof String s && isId(s)) {
                    valid.add(o);
                }
            }
            filter.put(CertificateEmailFields.COACH, Map.of("$in", valid));
        }
        long modified = compat.updateMany(
                        mongo.getDb(),
                        ROW,
                        filter,
                        Map.of("$set", Map.of(CertificateEmailFields.STATUS, CertificateEmailStatus.CANCELLED.wire())))
                .getModifiedCount();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("cancelled", modified);
        return out;
    }

    /** {@code retryFailed(actor, competitionId)}: the latest failed or uncertain row per coach goes back in the queue. */
    public Map<String, Object> retryFailed(CertificateMeets.Actor actor, String competitionId) {
        meets.assertScope(actor, competitionId);
        List<Document> rows = compat.find(
                mongo.getDb(),
                ROW,
                Map.of(
                        CertificateEmailFields.COMPETITION,
                        competitionId,
                        CertificateEmailFields.STATUS,
                        Map.of(
                                "$in",
                                List.of(
                                        CertificateEmailStatus.FAILED.wire(),
                                        CertificateEmailStatus.UNCERTAIN.wire()))),
                null);
        int requeued = 0;
        for (Document row : rows) {
            Map<String, Object> newer = new LinkedHashMap<>();
            newer.put(CertificateEmailFields.COMPETITION, competitionId);
            newer.put(CertificateEmailFields.COACH, row.get(CertificateEmailFields.COACH));
            newer.put(CertificateEmailFields.CREATED_AT, Map.of("$gt", row.get(CertificateEmailFields.CREATED_AT)));
            if (compat.count(mongo.getDb(), ROW, newer) > 0) {
                continue;
            }
            Map<String, Object> set = new LinkedHashMap<>();
            set.put(CertificateEmailFields.STATUS, CertificateEmailStatus.QUEUED.wire());
            set.put(CertificateEmailFields.QUEUED_AT, now());
            set.put(CertificateEmailFields.LAST_ERROR, null);
            try {
                compat.updateOne(mongo.getDb(), ROW, Map.of("_id", row.get("_id")), Map.of("$set", set), false);
                requeued++;
            } catch (MongoWriteException e) {
                if (e.getError().getCode() != 11000) {
                    throw e;
                }
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("requeued", requeued);
        return out;
    }

    private Map<String, Object> left(String competitionId) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put(
                "left",
                compat.count(
                        mongo.getDb(),
                        ROW,
                        Map.of(
                                CertificateEmailFields.COMPETITION,
                                competitionId,
                                CertificateEmailFields.STATUS,
                                CertificateEmailStatus.QUEUED.wire())));
        out.put("quota", quota());
        return out;
    }

    // ---- the drain ----------------------------------------------------------------------------------------------

    /** {@code drain(competitionId, limit, { autoOnly })}: one drain at a time in this process. */
    Map<String, Object> drain(@Nullable String competitionId, long limit, boolean autoOnly) {
        synchronized (drains) {
            return drainOne(competitionId, limit, autoOnly);
        }
    }

    private Map<String, Object> drainOne(@Nullable String competitionId, long limit, boolean autoOnly) {
        int sent = 0;
        int failed = 0;
        String stoppedBy = null;
        Map<String, Document[]> cache = new HashMap<>();
        while (sent + failed < limit) {
            Map<String, Object> filter = new LinkedHashMap<>();
            filter.put(CertificateEmailFields.STATUS, CertificateEmailStatus.QUEUED.wire());
            if (competitionId != null) {
                filter.put(CertificateEmailFields.COMPETITION, competitionId);
            }
            if (autoOnly) {
                filter.put(CertificateEmailFields.AUTO_CONTINUE, true);
            }
            Map<String, Object> set = new LinkedHashMap<>();
            set.put(CertificateEmailFields.STATUS, CertificateEmailStatus.SENDING.wire());
            set.put(CertificateEmailFields.LEASE_UNTIL, new Date(clock.millis() + LEASE_MS));
            Document row = compat.findOneAndUpdate(
                    mongo.getDb(),
                    ROW,
                    filter,
                    Map.of("$set", set, "$inc", Map.of(CertificateEmailFields.ATTEMPTS, 1)),
                    null,
                    new Document(CertificateEmailFields.QUEUED_AT, 1));
            if (row == null) {
                stoppedBy = "done";
                break;
            }
            var slot = email.ledger().reserve(1, KIND, row.get(CertificateEmailFields.COMPETITION));
            if (slot.granted() == 0) {
                Map<String, Object> back = new LinkedHashMap<>();
                back.put(CertificateEmailFields.STATUS, CertificateEmailStatus.QUEUED.wire());
                back.put(CertificateEmailFields.LEASE_UNTIL, null);
                compat.updateOne(
                        mongo.getDb(),
                        ROW,
                        Map.of("_id", row.get("_id")),
                        Map.of("$set", back, "$inc", Map.of(CertificateEmailFields.ATTEMPTS, -1)),
                        false);
                stoppedBy = JsValues.truthy(quota().get("exhausted")) ? "gmail-limit" : "daily-limit";
                break;
            }
            String outcome = sendOne(row, cache, slot.ids().get(0));
            if ("sent".equals(outcome)) {
                sent++;
            } else if ("quota".equals(outcome)) {
                stoppedBy = "gmail-limit";
                break;
            } else {
                failed++;
            }
            if (gapMs > 0) {
                try {
                    Thread.sleep(gapMs);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        if (stoppedBy == null) {
            stoppedBy = "asked";
        }
        if (competitionId != null) {
            Map<String, Object> filter = new LinkedHashMap<>();
            filter.put(CertificateEmailFields.COMPETITION, competitionId);
            filter.put(CertificateEmailFields.STATUS, CertificateEmailStatus.QUEUED.wire());
            filter.put(CertificateEmailFields.CARRIED_OVER, false);
            compat.updateMany(
                    mongo.getDb(), ROW, filter, Map.of("$set", Map.of(CertificateEmailFields.CARRIED_OVER, true)));
        }
        if (sent > 0 || failed > 0) {
            log.atInfo()
                    .addKeyValue("competitionId", competitionId == null ? "auto" : competitionId)
                    .addKeyValue("sent", sent)
                    .addKeyValue("failed", failed)
                    .addKeyValue("stoppedBy", stoppedBy)
                    .log("Certificate emails sent");
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("sent", sent);
        out.put("failed", failed);
        out.put("stoppedBy", stoppedBy);
        return out;
    }

    /** {@code _sendOne(row, cache, reservationId)}: "sent", "quota" (put back, the limit is reached) or "failed". */
    private String sendOne(Document row, Map<String, Document[]> cache, String reservationId) {
        Object competition = java.util.Objects.requireNonNull(row.get(CertificateEmailFields.COMPETITION));
        Document[] cached = cache.computeIfAbsent(JsValues.string(competition), k -> new Document[] {
            compat.findOne(mongo.getDb(), "CertificateMeet", Map.of("competition", competition), null),
            compat.findById(mongo.getDb(), "Competition", competition, "name")
        });
        Document s = cached[0];
        Document meet = cached[1];
        boolean dry = dry();
        Map<String, Object> countFilter = dryFilter(dry);
        countFilter.put(CertificateIssueFields.COMPETITION, competition);
        countFilter.put(CertificateIssueFields.COACH, row.get(CertificateEmailFields.COACH));
        countFilter.put(CertificateIssueFields.STATUS, CertificateIssueStatus.ISSUED.wire());
        long count = compat.count(mongo.getDb(), ISSUE, countFilter);
        String link = listing.publicLink(s.get("publicCode"), JsValues.string(row.get(CertificateEmailFields.TEAM)));
        String name =
                meet != null && JsValues.truthy(meet.get("name")) ? JsValues.string(meet.get("name")) : "competition";
        String teamName = text(row.get(CertificateEmailFields.TEAM_NAME));
        EmailTemplates.Email mail = EmailTemplates.notification(
                JsValues.truthy(row.get(CertificateEmailFields.COACH_NAME))
                        ? row.get(CertificateEmailFields.COACH_NAME)
                        : "Coach",
                "Participation certificates: " + name,
                count + " participation certificate" + (count == 1 ? "" : "s") + " for "
                        + (teamName.isEmpty() ? "your team" : teamName) + " " + (count == 1 ? "is" : "are")
                        + " ready to view and download. More appear on the same page as scores are published, so keep"
                        + " the link. You can also scan the QR code at the venue, or open Certificates on your coach"
                        + " dashboard.",
                link,
                "View certificates");
        String rowEmail = JsValues.string(row.get(CertificateEmailFields.EMAIL));
        String to = rowEmail;
        if (dry || JsValues.truthy(row.get(CertificateEmailFields.DRY_RUN))) {
            String dryTo = properties.certificates().dryRunTo();
            to = dryTo == null ? "" : JsStrings.trim(dryTo);
            if (to.isEmpty()) {
                finish(row, CertificateEmailStatus.FAILED, "Dry run: CERTIFICATES_DRYRUN_TO is not set");
                email.ledger().release(List.of(reservationId));
                return "failed";
            }
        }
        EmailTemplates.Email toSend = dry
                ? new EmailTemplates.Email("[DRY RUN for " + rowEmail + "] " + mail.subject(), mail.text(), mail.html())
                : mail;
        try {
            String messageId = email.sendReserved(to, toSend, KIND, competition, reservationId);
            Map<String, Object> set = new LinkedHashMap<>();
            set.put(CertificateEmailFields.STATUS, CertificateEmailStatus.SENT.wire());
            set.put(CertificateEmailFields.SENT_AT, now());
            set.put(CertificateEmailFields.MESSAGE_ID, messageId);
            set.put(CertificateEmailFields.CERTIFICATES_INCLUDED, count);
            set.put(CertificateEmailFields.LEASE_UNTIL, null);
            set.put(CertificateEmailFields.LAST_ERROR, null);
            compat.updateOne(mongo.getDb(), ROW, Map.of("_id", row.get("_id")), Map.of("$set", set), false);
            return "sent";
        } catch (EmailService.QuotaExhaustedException e) {
            Map<String, Object> set = new LinkedHashMap<>();
            set.put(CertificateEmailFields.STATUS, CertificateEmailStatus.QUEUED.wire());
            set.put(CertificateEmailFields.LEASE_UNTIL, null);
            set.put(CertificateEmailFields.CARRIED_OVER, true);
            compat.updateOne(
                    mongo.getDb(),
                    ROW,
                    Map.of("_id", row.get("_id")),
                    Map.of("$set", set, "$inc", Map.of(CertificateEmailFields.ATTEMPTS, -1)),
                    false);
            return "quota";
        } catch (Exception e) {
            String message = e.getMessage() == null ? e.toString() : e.getMessage();
            finish(row, CertificateEmailStatus.FAILED, message.substring(0, Math.min(300, message.length())));
            return "failed";
        }
    }

    private void finish(Document row, CertificateEmailStatus status, String lastError) {
        Map<String, Object> set = new LinkedHashMap<>();
        set.put(CertificateEmailFields.STATUS, status.wire());
        set.put(CertificateEmailFields.LAST_ERROR, lastError);
        set.put(CertificateEmailFields.LEASE_UNTIL, null);
        compat.updateOne(mongo.getDb(), ROW, Map.of("_id", row.get("_id")), Map.of("$set", set), false);
    }

    // ---- the heartbeat ------------------------------------------------------------------------------------------

    /** Whether the clock is at or past {@code hour} o'clock IST (the morning hour auto-continue waits for). */
    static boolean afterMorningHour(Instant now, int hour) {
        var utc = now.atZone(ZoneOffset.UTC);
        int istMinutes = (utc.getHour() * 60 + utc.getMinute() + IST_OFFSET_MIN) % (24 * 60);
        return istMinutes >= hour * 60;
    }

    /** {@code tick(now)}: sends that died become uncertain; "continue automatically" batches drain after the hour. */
    public void tick() {
        Date now = now();
        Map<String, Object> set = new LinkedHashMap<>();
        set.put(CertificateEmailFields.STATUS, CertificateEmailStatus.UNCERTAIN.wire());
        set.put(
                CertificateEmailFields.LAST_ERROR,
                "The server stopped while this email was being sent. It may or may not have arrived.");
        compat.updateMany(
                mongo.getDb(),
                ROW,
                Map.of(
                        CertificateEmailFields.STATUS,
                        CertificateEmailStatus.SENDING.wire(),
                        CertificateEmailFields.LEASE_UNTIL,
                        Map.of("$lt", now)),
                Map.of("$set", set));
        if ("off".equals(issuing.mode())
                || !afterMorningHour(now.toInstant(), properties.certificates().autoContinueHourIst())) {
            return;
        }
        Map<String, Object> any = new LinkedHashMap<>();
        any.put(CertificateEmailFields.STATUS, CertificateEmailStatus.QUEUED.wire());
        any.put(CertificateEmailFields.AUTO_CONTINUE, true);
        if (compat.count(mongo.getDb(), ROW, any) > 0) {
            drain(null, Long.MAX_VALUE, true);
        }
    }
}
