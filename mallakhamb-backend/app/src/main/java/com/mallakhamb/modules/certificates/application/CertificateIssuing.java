package com.mallakhamb.modules.certificates.application;

import com.mallakhamb.engines.eligibility.Eligibility;
import com.mallakhamb.kernel.vocabulary.CertificateIssueStatus;
import com.mallakhamb.modules.certificates.domain.CertificateBindings;
import com.mallakhamb.modules.scoring.application.ScoreReads;
import com.mallakhamb.platform.config.AppProperties;
import com.mallakhamb.platform.json.JsStrings;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.metrics.Metrics;
import com.mallakhamb.platform.mongo.MongooseCompat;
import com.mallakhamb.platform.mongo.fields.CertificateIssueFields;
import com.mallakhamb.platform.mongo.fields.CertificateMeetFields;
import com.mallakhamb.platform.mongo.fields.CoachFields;
import com.mallakhamb.platform.mongo.fields.CompetitionFields;
import com.mallakhamb.platform.mongo.fields.PlayerFields;
import com.mallakhamb.platform.mongo.fields.TeamFields;
import com.mongodb.MongoWriteException;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.FindOneAndUpdateOptions;
import com.mongodb.client.model.Projections;
import com.mongodb.client.model.ReturnDocument;
import com.mongodb.client.model.Updates;
import jakarta.annotation.PreDestroy;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Service;

/**
 * certificate.service.js, issuing: a player gets ONE certificate per meet as soon as any of their scores is public (the
 * results board's rule, {@link ScoreReads#published}) and not marked absent. {@code reconcile} reads what is public and
 * issues what is missing, idempotent; scoring {@code nudge}s it after a score write (debounced) and a heartbeat re-runs
 * it for meets that are on. The unique {competition, player} index makes it once-only if two reconcilers race. The
 * timers run on an executor the tests replace.
 */
@Service
public class CertificateIssuing {

    private static final Logger log = LoggerFactory.getLogger(CertificateIssuing.class);

    public static final long NUDGE_DEBOUNCE_MS = 20 * 1000L;
    public static final long HEARTBEAT_MS = 5 * 60 * 1000L;
    public static final long HEARTBEAT_FIRST_MS = 30 * 1000L;
    private static final int AFTER_END_DAYS = 3;
    private static final String CERTIFICATE = "CertificateIssue";
    private static final Pattern WHITESPACE =
            Pattern.compile("[\\s\\u00a0\\u1680\\u2000-\\u200a\\u2028\\u2029\\u202f\\u205f\\u3000\\ufeff]+");
    private static final List<String> APPARATUS_ORDER =
            List.of(CertificateBindings.POLE, CertificateBindings.ROPE, CertificateBindings.HANGING);

    /** {@code { issued, skipped, reason? }}. */
    public record Result(int issued, int skipped, @Nullable String reason) {
        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("issued", issued);
            m.put("skipped", skipped);
            if (reason != null) {
                m.put("reason", reason);
            }
            return m;
        }
    }

    private final MongoTemplate mongo;
    private final MongooseCompat compat;
    private final Clock clock;
    private final AppProperties properties;
    private final ScheduledExecutorService timer;
    private final long nudgeMs;
    private final long heartbeatMs;
    private final long heartbeatFirstMs;
    private final Metrics metrics;
    private final Map<String, ScheduledFuture<?>> timers = new ConcurrentHashMap<>();
    private final Map<String, CompletableFuture<Result>> running = new ConcurrentHashMap<>();
    private volatile boolean stopped;
    private volatile @Nullable ScheduledFuture<?> heartbeat;

    /** What the Email coaches desk (part 3c) adds to each heartbeat: {@code mail.tick()}. */
    private volatile @Nullable Runnable mailTick;

    @Autowired
    public CertificateIssuing(
            MongoTemplate mongo,
            MongooseCompat compat,
            Clock clock,
            AppProperties properties,
            Metrics metrics,
            @Value("${mallakhamb.certificates.nudge-ms:" + NUDGE_DEBOUNCE_MS + "}") long nudgeMs,
            @Value("${mallakhamb.certificates.heartbeat-ms:" + HEARTBEAT_MS + "}") long heartbeatMs,
            @Value("${mallakhamb.certificates.heartbeat-first-ms:" + HEARTBEAT_FIRST_MS + "}") long heartbeatFirstMs,
            @Value("${mallakhamb.certificates.heartbeat:false}") boolean heartbeatOn) {
        this(
                mongo,
                compat,
                clock,
                properties,
                metrics,
                Executors.newSingleThreadScheduledExecutor(r -> {
                    Thread t = new Thread(r, "certificate-timer");
                    t.setDaemon(true);
                    return t;
                }),
                nudgeMs,
                heartbeatMs,
                heartbeatFirstMs,
                heartbeatOn);
    }

    /** For tests: the executor and the delays are given. */
    public CertificateIssuing(
            MongoTemplate mongo,
            MongooseCompat compat,
            Clock clock,
            AppProperties properties,
            Metrics metrics,
            ScheduledExecutorService timer,
            long nudgeMs,
            long heartbeatMs,
            long heartbeatFirstMs,
            boolean heartbeatOn) {
        this.mongo = mongo;
        this.compat = compat;
        this.clock = clock;
        this.properties = properties;
        this.timer = timer;
        this.metrics = metrics;
        this.nudgeMs = nudgeMs;
        this.heartbeatMs = heartbeatMs;
        this.heartbeatFirstMs = heartbeatFirstMs;
        if (heartbeatOn) {
            start();
        }
    }

    /** {@code mode()}: live | dry-run | off; anything else is live. */
    public String mode() {
        String m = properties.certificates().mode();
        String lower = (m == null || m.isEmpty() ? "live" : m).toLowerCase(Locale.ROOT);
        return List.of("live", "dry-run", "off").contains(lower) ? lower : "live";
    }

    // ---- the timers ---------------------------------------------------------------------------------------------

    /** {@code nudge(competitionId)}: reconcile after the debounce; a nudge already waiting absorbs this one. */
    public void nudge(@Nullable Object competitionId) {
        nudge(competitionId, nudgeMs);
    }

    /** {@code nudge(competitionId, delay)}. Never throws. */
    public void nudge(@Nullable Object competitionId, long delayMs) {
        if (!JsValues.truthy(competitionId) || stopped) {
            return;
        }
        String key = JsValues.string(competitionId);
        timers.computeIfAbsent(
                key,
                k -> timer.schedule(
                        () -> {
                            timers.remove(k);
                            try {
                                reconcile(k, false);
                            } catch (RuntimeException e) {
                                log.error("Certificate reconcile failed");
                            }
                        },
                        delayMs,
                        TimeUnit.MILLISECONDS));
    }

    /** {@code start()}: the heartbeat, a first look after 30 s and then every 5 minutes. */
    public final void start() {
        stopped = false;
        scheduleHeartbeat(heartbeatFirstMs);
    }

    private void scheduleHeartbeat(long delay) {
        if (stopped) {
            return;
        }
        heartbeat = timer.schedule(
                () -> {
                    if (stopped) {
                        return;
                    }
                    try {
                        tick();
                    } catch (RuntimeException e) {
                        log.error("Certificate heartbeat failed");
                    } finally {
                        scheduleHeartbeat(heartbeatMs);
                    }
                },
                delay,
                TimeUnit.MILLISECONDS);
    }

    /** {@code stop()}. */
    @PreDestroy
    public void stop() {
        stopped = true;
        ScheduledFuture<?> h = heartbeat;
        if (h != null) {
            h.cancel(false);
        }
        timers.values().forEach(t -> t.cancel(false));
        timers.clear();
        timer.shutdownNow();
    }

    /** Part 3c's {@code mail.tick()}, once the desk is ported. */
    public void onTick(Runnable mailTick) {
        this.mailTick = mailTick;
    }

    /** {@code tick()}: reconcile each meet that is on and still running (or ended within three days). */
    public void tick() {
        if (!"off".equals(mode())) {
            List<Document> meets = new ArrayList<>();
            mongo.getDb()
                    .getCollection(CertificateMeetFields.COLLECTION)
                    .find(Filters.and(
                            Filters.eq(CertificateMeetFields.ENABLED, true),
                            Filters.eq(CertificateMeetFields.PAUSED, false)))
                    .projection(Projections.include(CertificateMeetFields.COMPETITION))
                    .into(meets);
            if (!meets.isEmpty()) {
                Date since = Date.from(clock.instant().minusSeconds(AFTER_END_DAYS * 24L * 60 * 60));
                List<Object> ids = new ArrayList<>();
                meets.forEach(m -> ids.add(m.get(CertificateMeetFields.COMPETITION)));
                List<Document> live = new ArrayList<>();
                mongo.getDb()
                        .getCollection(CompetitionFields.COLLECTION)
                        .find(Filters.and(
                                Filters.in("_id", ids),
                                Filters.or(Filters.eq("status", "ongoing"), Filters.gte("endDate", since))))
                        .projection(Projections.include("_id"))
                        .into(live);
                for (Document m : live) {
                    try {
                        reconcile(JsValues.string(m.get("_id")), false);
                    } catch (RuntimeException e) {
                        log.error("Certificate reconcile failed");
                    }
                }
            }
        }
        Runnable mail = mailTick;
        if (mail != null) {
            mail.run();
        }
    }

    // ---- issuing ------------------------------------------------------------------------------------------------

    /** {@code reconcile(competitionId, { force })}: a run already going for the meet is joined, not repeated. */
    public Result reconcile(String competitionId, boolean force) {
        CompletableFuture<Result> mine = new CompletableFuture<>();
        CompletableFuture<Result> other = running.putIfAbsent(competitionId, mine);
        if (other != null) {
            try {
                return other.join();
            } catch (CompletionException e) {
                throw e.getCause() instanceof RuntimeException r ? r : e;
            }
        }
        try {
            Result r = doReconcile(competitionId, force);
            mine.complete(r);
            return r;
        } catch (RuntimeException e) {
            mine.completeExceptionally(e);
            throw e;
        } finally {
            running.remove(competitionId, mine);
        }
    }

    private Result doReconcile(String competitionId, boolean force) {
        String mode = mode();
        if ("off".equals(mode) && !force) {
            return new Result(0, 0, "mode-off");
        }
        var certificateMeets = mongo.getDb().getCollection(CertificateMeetFields.COLLECTION);
        Document settings = certificateMeets
                .find(Filters.eq(CertificateMeetFields.COMPETITION, new ObjectId(competitionId)))
                .first();
        if (settings == null
                || !JsValues.truthy(settings.get(CertificateMeetFields.ENABLED))
                || !JsValues.truthy(settings.get(CertificateMeetFields.TEMPLATE))) {
            return new Result(0, 0, "disabled");
        }
        if (JsValues.truthy(settings.get(CertificateMeetFields.PAUSED)) && !force) {
            return new Result(0, 0, "paused");
        }

        Map<String, Object> gate = new LinkedHashMap<>();
        gate.put("competition", competitionId);
        gate.put(
                "$or",
                List.of(
                        new Document("isLocked", true),
                        new Document("lockedApparatus.0", new Document("$exists", true)),
                        new Document("playerScores.scorerLocked", true)));
        List<Document> docs =
                compat.find(mongo.getDb(), "Score", gate, "playerScores isLocked lockedApparatus competitionType");
        Set<String> performed = new LinkedHashSet<>();
        for (Document doc : docs) {
            for (Object row : ScoreReads.published(doc)) {
                if (row instanceof Map<?, ?> m) {
                    if (JsValues.truthy(m.get("isAbsent"))) {
                        continue;
                    }
                    if (JsValues.truthy(m.get("playerId"))) {
                        performed.add(JsValues.string(m.get("playerId")));
                    }
                }
            }
        }
        if (performed.isEmpty()) {
            reconciled(settings);
            return new Result(0, 0, null);
        }

        Set<String> have = new HashSet<>();
        mongo.getDb()
                .getCollection(CertificateIssueFields.COLLECTION)
                .find(Filters.eq(CertificateIssueFields.COMPETITION, new ObjectId(competitionId)))
                .projection(Projections.include(CertificateIssueFields.PLAYER))
                .forEach(r -> have.add(JsValues.string(r.get(CertificateIssueFields.PLAYER))));
        List<String> todo = performed.stream().filter(id -> !have.contains(id)).toList();
        if (todo.isEmpty()) {
            reconciled(settings);
            return new Result(0, 0, null);
        }

        Document meet = compat.findById(mongo.getDb(), "Competition", competitionId, "registeredTeams customAgeGroups");
        Map<String, Entry> entries = new LinkedHashMap<>();
        if (meet != null && meet.get("registeredTeams") instanceof List<?> rts) {
            for (Object rt : rts) {
                if (rt instanceof Map<?, ?> t && t.get("players") instanceof List<?> ps) {
                    for (Object p : ps) {
                        if (p instanceof Map<?, ?> pm && JsValues.truthy(pm.get("player"))) {
                            entries.put(
                                    JsValues.string(pm.get("player")), new Entry(t.get("team"), t.get("coach"), pm));
                        }
                    }
                }
            }
        }
        Map<String, Document> players = lookup(PlayerFields.COLLECTION, todo, "firstName", "lastName");
        List<String> teamIds = new ArrayList<>();
        List<String> coachIds = new ArrayList<>();
        for (String id : todo) {
            Entry e = entries.get(id);
            if (e != null && JsValues.truthy(e.team())) {
                teamIds.add(JsValues.string(e.team()));
            }
            if (e != null && JsValues.truthy(e.coach())) {
                coachIds.add(JsValues.string(e.coach()));
            }
        }
        Map<String, Document> teams = lookup(TeamFields.COLLECTION, teamIds, "name", "coach");
        Map<String, Document> coaches = lookup(CoachFields.COLLECTION, coachIds, "firstName", "lastName", "name");

        int issued = 0;
        int skipped = 0;
        for (String playerId : todo) {
            Entry e = entries.get(playerId);
            Document player = players.get(playerId);
            if (e == null || player == null) {
                skipped++;
                continue;
            }
            Map<?, ?> entry = e.entry();
            Object apparatus = entry.get("apparatus");
            List<String> list = apparatus instanceof Map<?, ?> types && JsValues.truthy(types.get("competition_1"))
                    ? Eligibility.apparatusList(apparatus, "competition_1")
                    : Eligibility.apparatusList(apparatus, null);
            Document team = teams.get(JsValues.string(e.team()));
            Document coach = coaches.get(JsValues.string(e.coach()));
            String fullName = CertificateBindings.titleCase(JsStrings.trim(WHITESPACE
                    .matcher(text(player.get("firstName")) + " " + text(player.get("lastName")))
                    .replaceAll(" ")));
            Document numbered = certificateMeets.findOneAndUpdate(
                    Filters.eq("_id", settings.get("_id")),
                    Updates.combine(
                            Updates.inc(CertificateMeetFields.NEXT_NUMBER, 1),
                            Updates.set(CertificateMeetFields.UPDATED_AT, Date.from(clock.instant()))),
                    new FindOneAndUpdateOptions().returnDocument(ReturnDocument.BEFORE));
            String number = JsValues.string(settings.get(CertificateMeetFields.PUBLIC_CODE))
                            .toUpperCase(Locale.ROOT)
                    + "-"
                    + String.format(
                                    "%4s",
                                    JsValues.string(
                                            Objects.requireNonNull(numbered).get(CertificateMeetFields.NEXT_NUMBER)))
                            .replace(' ', '0');

            Map<String, Object> snapshot = new LinkedHashMap<>();
            snapshot.put("fullName", fullName);
            snapshot.put("firstName", CertificateBindings.titleCase(text(player.get("firstName"))));
            snapshot.put("lastName", CertificateBindings.titleCase(text(player.get("lastName"))));
            snapshot.put("teamName", team == null ? "" : text(team.get("name")));
            snapshot.put(
                    "coachName",
                    coach == null
                            ? ""
                            : CertificateBindings.titleCase(
                                    JsStrings.trim(JsValues.or(coach.get("firstName"), coach.get("name"), "") + " "
                                            + text(coach.get("lastName")))));
            snapshot.put("gender", text(entry.get("gender")));
            snapshot.put("ageGroup", text(entry.get("ageGroup")));
            snapshot.put(
                    "ageGroupLabel",
                    JsValues.truthy(entry.get("ageGroup"))
                            ? Eligibility.ageGroupLabel(entry.get("ageGroup"), customAgeGroups(meet))
                            : "");
            snapshot.put("apparatus", sortApparatus(list));

            Map<String, Object> input = new LinkedHashMap<>();
            input.put(CertificateIssueFields.COMPETITION, competitionId);
            input.put(CertificateIssueFields.PLAYER, playerId);
            input.put(CertificateIssueFields.TEAM, e.team());
            input.put(CertificateIssueFields.COACH, e.coach());
            input.put(CertificateIssueFields.TEMPLATE, settings.get(CertificateMeetFields.TEMPLATE));
            input.put(CertificateIssueFields.NUMBER, number);
            input.put(CertificateIssueFields.DRY_RUN, "dry-run".equals(mode()));
            input.put("snapshot", snapshot);
            try {
                compat.insertOne(mongo.getDb(), CERTIFICATE, input);
                issued++;
            } catch (MongoWriteException dup) {
                if (dup.getError().getCode() == 11000) {
                    skipped++;
                    continue;
                }
                throw dup;
            }
        }
        reconciled(settings);
        if (issued > 0) {
            log.info("Participation certificates issued");
            metrics.certificatesIssued(issued);
        }
        return new Result(issued, skipped, null);
    }

    private record Entry(@Nullable Object team, @Nullable Object coach, Map<?, ?> entry) {}

    private static String text(@Nullable Object v) {
        return JsValues.truthy(v) ? JsValues.string(v) : "";
    }

    private static Object customAgeGroups(@Nullable Document meet) {
        Object c = meet == null ? null : meet.get("customAgeGroups");
        return JsValues.truthy(c) ? Objects.requireNonNull(c) : List.of();
    }

    private void reconciled(Document settings) {
        compat.updateOne(
                mongo.getDb(),
                "CertificateMeet",
                Map.of("_id", settings.get("_id")),
                Map.of("$set", Map.of(CertificateMeetFields.RECONCILED_AT, Date.from(clock.instant()))),
                false);
    }

    private Map<String, Document> lookup(String collection, List<String> ids, String... fields) {
        Map<String, Document> out = new LinkedHashMap<>();
        if (ids.isEmpty()) {
            return out;
        }
        List<ObjectId> oids = ids.stream().distinct().map(ObjectId::new).toList();
        mongo.getDb()
                .getCollection(collection)
                .find(Filters.in("_id", oids))
                .projection(Projections.include(fields))
                .forEach(d -> out.put(JsValues.string(d.get("_id")), d));
        return out;
    }

    // ---- apparatus ----------------------------------------------------------------------------------------------

    /** {@code canonicalApparatus(name)}: 'Pole Mallakhamb' / 'pole' / 'Pole' is 'Pole Mallakhamb'; else null. */
    public static @Nullable String canonicalApparatus(@Nullable Object name) {
        String t = text(name).toLowerCase(Locale.ROOT);
        if (t.contains("pole")) {
            return CertificateBindings.POLE;
        }
        if (t.contains("rope")) {
            return CertificateBindings.ROPE;
        }
        if (t.contains("hanging")) {
            return CertificateBindings.HANGING;
        }
        return null;
    }

    /** {@code sortApparatus(list)}: canonical, each once, Pole, Rope, Hanging. */
    public static List<String> sortApparatus(List<?> list) {
        Set<String> once = new LinkedHashSet<>();
        for (Object a : list) {
            String c = canonicalApparatus(a);
            if (c != null) {
                once.add(c);
            }
        }
        List<String> out = new ArrayList<>(once);
        out.sort((a, b) -> Integer.compare(APPARATUS_ORDER.indexOf(a), APPARATUS_ORDER.indexOf(b)));
        return out;
    }

    // ---- counts -------------------------------------------------------------------------------------------------

    /** {@code counts(competitionId)}: issued, revoked, dry-run and downloads. */
    public Map<String, Object> counts(String competitionId) {
        int issued = 0;
        int revoked = 0;
        int dryRun = 0;
        double downloads = 0;
        var rows = mongo.getDb()
                .getCollection(CertificateIssueFields.COLLECTION)
                .aggregate(List.of(
                        new Document("$match", new Document("competition", new ObjectId(competitionId))),
                        new Document(
                                "$group",
                                new Document("_id", new Document("status", "$status").append("dryRun", "$dryRun"))
                                        .append("n", new Document("$sum", 1))
                                        .append("downloads", new Document("$sum", "$downloads")))));
        for (Document r : rows) {
            Document id = r.get("_id", Document.class);
            int n = ((Number) Objects.requireNonNull(r.get("n"))).intValue();
            if (JsValues.truthy(id.get("dryRun"))) {
                dryRun += n;
            }
            if (CertificateIssueStatus.REVOKED.wire().equals(id.get("status"))) {
                revoked += n;
            } else {
                issued += n;
            }
            downloads += r.get("downloads") instanceof Number d ? d.doubleValue() : 0;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("issued", issued);
        out.put("revoked", revoked);
        out.put("dryRun", dryRun);
        out.put("downloads", downloads == Math.rint(downloads) ? (Object) (long) downloads : (Object) downloads);
        return out;
    }
}
