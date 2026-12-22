package com.mallakhamb.modules.notification.application;

import com.mallakhamb.kernel.vocabulary.EmailSendLogAccount;
import com.mallakhamb.kernel.vocabulary.EmailSendLogKind;
import com.mallakhamb.kernel.vocabulary.EmailSendLogOutcome;
import com.mallakhamb.platform.mongo.MongooseCompat;
import com.mallakhamb.platform.mongo.fields.EmailSendLogFields;
import com.mallakhamb.platform.mongo.fields.EmailSettingsFields;
import com.mongodb.client.model.Accumulators;
import com.mongodb.client.model.Aggregates;
import com.mongodb.client.model.Filters;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.bson.Document;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Component;

/**
 * email-ledger.js: the durable side of {@link EmailService}, the shared rolling 24 h count ({@code emailsendlogs}), the
 * shared "daily limit reached" flag and the limit and reserve ({@code emailsettings}, document {@code main}). A database
 * problem never stops an email: every call here answers "don't know" (defaults, null) instead of throwing. The
 * certificates desk's {@code reserve}/{@code release} come with that module.
 */
@Component
public class EmailLedger {

    private static final Logger log = LoggerFactory.getLogger(EmailLedger.class);

    static final long DAY_MS = 24L * 60 * 60 * 1000;
    /** SETTINGS_CACHE_MS. */
    static final long SETTINGS_CACHE_MS = 30_000;

    static final int DEFAULT_DAILY_LIMIT = 500;
    static final int DEFAULT_RESERVE = 100;

    /** {@code settings()}'s value: {@code updatedAt} and {@code fromDb} are not read by anything that leaves here. */
    public record Settings(
            int dailyLimit, int reserve, @Nullable Date quotaExhaustedUntil) {}

    private record Cached(long at, Settings value) {}

    private final MongoTemplate mongo;
    private final MongooseCompat compat;
    private final Clock clock;
    private volatile @Nullable Cached cached;

    public EmailLedger(MongoTemplate mongo, MongooseCompat compat, Clock clock) {
        this.mongo = mongo;
        this.compat = compat;
        this.clock = clock;
    }

    private static final String ACCOUNT = EmailSendLogAccount.MAIN.wire();

    // ---- rows
    // ---------------------------------------------------------------------------------------------------------

    /** {@code record({ kind, outcome, competition })}: one attempt; a failure to write it is logged, never thrown. */
    public void record(@Nullable String kind, EmailSendLogOutcome outcome, @Nullable Object competition) {
        try {
            String known = Arrays.stream(EmailSendLogKind.values())
                    .map(EmailSendLogKind::wire)
                    .filter(w -> w.equals(kind))
                    .findFirst()
                    .orElse(EmailSendLogKind.OTHER.wire());
            Map<String, Object> row = new LinkedHashMap<>();
            row.put(EmailSendLogFields.AT, new Date(clock.millis()));
            row.put(EmailSendLogFields.KIND, known);
            row.put(EmailSendLogFields.ACCOUNT, ACCOUNT);
            row.put(EmailSendLogFields.COMPETITION, competition);
            row.put(EmailSendLogFields.OUTCOME, outcome.wire());
            compat.insertOne(mongo.getDb(), "EmailSendLog", row);
        } catch (RuntimeException e) {
            log.atWarn()
                    .addKeyValue("error", e.getMessage())
                    .log("Email send could not be logged (the email itself is unaffected)");
        }
    }

    // ---- settings and the shared flag
    // -----------------------------------------------------------------------------------

    /** {@code settings({ fresh })}: cached for ~30 s; the defaults when the database cannot answer. */
    public synchronized Settings settings(boolean fresh) {
        long now = clock.millis();
        Cached c = cached;
        if (!fresh && c != null && now - c.at() < SETTINGS_CACHE_MS) {
            return c.value();
        }
        Settings value = c != null ? c.value() : new Settings(DEFAULT_DAILY_LIMIT, DEFAULT_RESERVE, null);
        try {
            Document doc = mongo.getDb()
                    .getCollection(EmailSettingsFields.COLLECTION)
                    .find(Filters.eq(EmailSettingsFields.ID, ACCOUNT))
                    .first();
            value = new Settings(
                    doc != null && doc.get(EmailSettingsFields.DAILY_LIMIT) instanceof Number n
                            ? n.intValue()
                            : DEFAULT_DAILY_LIMIT,
                    doc != null && doc.get(EmailSettingsFields.RESERVE) instanceof Number n
                            ? n.intValue()
                            : DEFAULT_RESERVE,
                    doc != null ? doc.getDate(EmailSettingsFields.QUOTA_EXHAUSTED_UNTIL) : null);
        } catch (RuntimeException e) {
            log.atWarn()
                    .addKeyValue("error", e.getMessage())
                    .log("Email settings could not be read; using the last known values");
        }
        cached = new Cached(now, value);
        return value;
    }

    /** {@code markQuotaExhausted(until)}: only ever moves the shared flag later; the cache is updated at once. */
    public synchronized void markQuotaExhausted(Date until) {
        Settings now = cached != null ? cached.value() : new Settings(DEFAULT_DAILY_LIMIT, DEFAULT_RESERVE, null);
        Date current = now.quotaExhaustedUntil();
        cached = new Cached(
                clock.millis(),
                new Settings(
                        now.dailyLimit(), now.reserve(), current != null && current.after(until) ? current : until));
        try {
            compat.updateOne(
                    mongo.getDb(),
                    "EmailSettings",
                    Map.of(EmailSettingsFields.ID, ACCOUNT),
                    Map.of("$max", Map.of(EmailSettingsFields.QUOTA_EXHAUSTED_UNTIL, until)),
                    true);
        } catch (RuntimeException e) {
            log.atWarn()
                    .addKeyValue("error", e.getMessage())
                    .log("Gmail limit flag could not be saved; this process still honours it");
        }
    }

    /** {@code updateSettings({ dailyLimit, reserve }, actorId)}: the values before. */
    public synchronized Settings updateSettings(int dailyLimit, int reserve, @Nullable Object actorId) {
        Settings before = settings(true);
        compat.updateOne(
                mongo.getDb(),
                "EmailSettings",
                Map.of(EmailSettingsFields.ID, ACCOUNT),
                Map.of("$set", orderedSet(dailyLimit, reserve, actorId == null ? null : String.valueOf(actorId))),
                true);
        settings(true);
        return before;
    }

    private Map<String, Object> orderedSet(int dailyLimit, int reserve, @Nullable String actor) {
        Map<String, Object> set = new LinkedHashMap<>();
        set.put(EmailSettingsFields.DAILY_LIMIT, dailyLimit);
        set.put(EmailSettingsFields.RESERVE, reserve);
        set.put(EmailSettingsFields.UPDATED_AT, new Date(clock.millis()));
        set.put(EmailSettingsFields.UPDATED_BY, actor);
        return set;
    }

    // ---- counting
    // ----------------------------------------------------------------------------------------------------

    /** {@code status(now)}: the rolling-24 h picture for the banner; {@code sentLast24h} null and {@code degraded} true when it cannot count. */
    public Map<String, Object> status(Date now) {
        Settings settings = settings(false);
        Date until = settings.quotaExhaustedUntil() != null
                        && settings.quotaExhaustedUntil().after(now)
                ? settings.quotaExhaustedUntil()
                : null;
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("account", ACCOUNT);
        out.put("dailyLimit", settings.dailyLimit());
        out.put("reserve", settings.reserve());
        out.put("exhausted", until != null);
        out.put(
                "quotaExhaustedUntil",
                until == null ? null : com.mallakhamb.platform.json.JsJson.isoString(until.getTime()));
        out.put("sentLast24h", null);
        out.put("reserved", 0);
        out.put("available", null);
        out.put("availableForBulk", null);
        out.put("byKind", new LinkedHashMap<String, Object>());
        out.put("freesUp", List.of());
        try {
            Date since = new Date(now.getTime() - DAY_MS);
            var counted = Filters.and(
                    Filters.eq(EmailSendLogFields.ACCOUNT, ACCOUNT),
                    Filters.in(
                            EmailSendLogFields.OUTCOME,
                            EmailSendLogOutcome.SENT.wire(),
                            EmailSendLogOutcome.RESERVED.wire()),
                    Filters.gt(EmailSendLogFields.AT, since));
            var rows = mongo.getDb()
                    .getCollection(EmailSendLogFields.COLLECTION)
                    .aggregate(List.of(
                            Aggregates.match(counted),
                            Aggregates.group(
                                    new Document("kind", "$" + EmailSendLogFields.KIND)
                                            .append("outcome", "$" + EmailSendLogFields.OUTCOME),
                                    Accumulators.sum("n", 1))))
                    .into(new ArrayList<Document>());
            int sent = 0;
            int reserved = 0;
            Map<String, Object> byKind = new LinkedHashMap<>();
            for (Document r : rows) {
                Document id = r.get("_id", Document.class);
                int n = r.get("n", Number.class).intValue();
                if (EmailSendLogOutcome.SENT.wire().equals(id.getString("outcome"))) {
                    sent += n;
                    byKind.merge(id.getString("kind"), n, (a, b) -> (Integer) a + (Integer) b);
                } else {
                    reserved += n;
                }
            }
            int used = sent + reserved;
            List<Map<String, Object>> frees = new ArrayList<>();
            var hours = mongo.getDb()
                    .getCollection(EmailSendLogFields.COLLECTION)
                    .aggregate(List.of(
                            Aggregates.match(counted),
                            Aggregates.group(
                                    new Document(
                                            "$dateTrunc",
                                            new Document("date", "$" + EmailSendLogFields.AT).append("unit", "hour")),
                                    Accumulators.sum("n", 1),
                                    Accumulators.min("first", "$" + EmailSendLogFields.AT)),
                            Aggregates.sort(new Document("_id", 1)),
                            Aggregates.limit(6)))
                    .into(new ArrayList<Document>());
            for (Document h : hours) {
                Map<String, Object> f = new LinkedHashMap<>();
                f.put(
                        "at",
                        com.mallakhamb.platform.json.JsJson.isoString(
                                h.getDate("first").getTime() + DAY_MS));
                f.put("count", h.get("n", Number.class).intValue());
                frees.add(f);
            }
            out.put("sentLast24h", sent);
            out.put("reserved", reserved);
            out.put("available", Math.max(settings.dailyLimit() - used, 0));
            out.put("availableForBulk", Math.max(settings.dailyLimit() - settings.reserve() - used, 0));
            out.put("byKind", byKind);
            out.put("freesUp", frees);
        } catch (RuntimeException e) {
            log.atWarn().addKeyValue("error", e.getMessage()).log("Email count could not be read");
            out.put("degraded", true);
        }
        return out;
    }
}
