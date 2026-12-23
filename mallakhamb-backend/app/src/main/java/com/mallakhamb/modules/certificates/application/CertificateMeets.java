package com.mallakhamb.modules.certificates.application;

import com.mallakhamb.kernel.vocabulary.CertificateIssueStatus;
import com.mallakhamb.kernel.vocabulary.CertificateTemplateStatus;
import com.mallakhamb.modules.certificates.infrastructure.CertificatePoster;
import com.mallakhamb.modules.certificates.infrastructure.CertificateQr;
import com.mallakhamb.platform.access.CompetitionScope;
import com.mallakhamb.platform.audit.Corrections;
import com.mallakhamb.platform.error.ApiException;
import com.mallakhamb.platform.error.ErrorCode;
import com.mallakhamb.platform.json.JsStrings;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.mongo.MongooseCompat;
import com.mallakhamb.platform.mongo.fields.CertificateEmailFields;
import com.mallakhamb.platform.mongo.fields.CertificateIssueFields;
import com.mallakhamb.platform.mongo.fields.CertificateMeetFields;
import com.mongodb.MongoWriteException;
import com.mongodb.client.model.Filters;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Service;

/**
 * certificate.service.js, the meet's side: who may manage which meet, its settings (on or off, template, public code,
 * paused), issue now, the board, revoke and correct a certificate, reset the dry-run ones, the QR and the poster.
 * Scope is decided here on every call, not by the route.
 */
@Service
public class CertificateMeets {

    private static final Logger log = LoggerFactory.getLogger(CertificateMeets.class);
    private static final String MEET = "CertificateMeet";
    private static final String ISSUE = "CertificateIssue";
    private static final Pattern CODE = Pattern.compile("^[a-z0-9-]{3,24}$");
    private static final Pattern WORDS = Pattern.compile("[^A-Za-z0-9]+");
    private static final Pattern STOP = Pattern.compile("^(the|of|and|for|at|in)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern WHITESPACE =
            Pattern.compile("[\\s\\u00a0\\u1680\\u2000-\\u200a\\u2028\\u2029\\u202f\\u205f\\u3000\\ufeff]+");

    /** {@code actorOf(req)}: who is acting, and whether they are the Super Admin. */
    public record Actor(String id, @Nullable String name, boolean isSuperAdmin, List<String> competitions) {
        Corrections.Actor forCorrections() {
            return new Corrections.Actor(id, name, isSuperAdmin ? "superadmin" : "admin");
        }
    }

    private final MongoTemplate mongo;
    private final MongooseCompat compat;
    private final Clock clock;
    private final Corrections corrections;
    private final CertificateIssuing issuing;
    private final CertificateListing listing;
    private final CertificateQr qr;
    private final CertificatePoster poster;

    public CertificateMeets(
            MongoTemplate mongo,
            MongooseCompat compat,
            Clock clock,
            Corrections corrections,
            CertificateIssuing issuing,
            CertificateListing listing,
            CertificateQr qr,
            CertificatePoster poster) {
        this.mongo = mongo;
        this.compat = compat;
        this.clock = clock;
        this.corrections = corrections;
        this.issuing = issuing;
        this.listing = listing;
        this.qr = qr;
        this.poster = poster;
    }

    private static ApiException invalid(String message) {
        return ApiException.of(ErrorCode.VALIDATION_ERROR, message, Map.of());
    }

    private static ApiException forbidden(String message) {
        return ApiException.of(ErrorCode.AUTHORIZATION_ERROR, message, Map.of());
    }

    private static boolean isId(@Nullable Object id) {
        String s = JsValues.truthy(id) ? JsValues.string(id) : "";
        return s.length() == 24 && s.chars().allMatch(c -> Character.digit(c, 16) >= 0);
    }

    /** {@code assertScope(actor, competitionId)}. */
    void assertScope(Actor actor, Object competitionId) {
        if (!isId(competitionId)) {
            throw CertificateListing.notFound("Competition", competitionId);
        }
        boolean sees = actor.isSuperAdmin()
                || CompetitionScope.mayActOnCompetition(
                        Map.of("role", "admin", "competitions", actor.competitions()), "admin", competitionId);
        if (!sees) {
            throw forbidden("You can only manage certificates for the competitions you run");
        }
    }

    // ---- settings -----------------------------------------------------------------------------------------------

    /** {@code suggestCode(name, year)}: 'Late Bhausaheb Ranade Divisional…' 2026 is 'lbrd26'. */
    static String suggestCode(@Nullable Object name, @Nullable Object year, int currentYear) {
        StringBuilder initials = new StringBuilder();
        for (String w : WORDS.split(JsValues.truthy(name) ? JsValues.string(name) : "", -1)) {
            if (w.isEmpty() || STOP.matcher(w).matches()) {
                continue;
            }
            if (!w.chars().allMatch(Character::isDigit)) {
                initials.append(w.charAt(0));
            }
        }
        String lead = initials.toString().toLowerCase(Locale.ROOT);
        lead = lead.substring(0, Math.min(8, lead.length()));
        String y = JsValues.truthy(year) ? JsValues.string(year) : String.valueOf(currentYear);
        String yy = y.substring(Math.max(0, y.length() - 2));
        String code = ((lead.isEmpty() ? "meet" : lead) + yy).replaceAll("[^a-z0-9-]", "");
        return code.substring(0, Math.min(20, code.length()));
    }

    private boolean codeTaken(String code) {
        return mongo.getDb()
                        .getCollection(CertificateMeetFields.COLLECTION)
                        .countDocuments(
                                Filters.eq(CertificateMeetFields.PUBLIC_CODE, code),
                                new com.mongodb.client.model.CountOptions().limit(1))
                > 0;
    }

    private String uniqueCode(String base) {
        String code = base;
        for (int i = 2; i < 200; i++) {
            if (!codeTaken(code)) {
                return code;
            }
            String next = base + "-" + i;
            code = next.substring(0, Math.min(24, next.length()));
        }
        String fallback = base + "-" + Long.toString(clock.millis(), 36);
        return fallback.substring(0, Math.min(24, fallback.length()));
    }

    /** {@code ensureSettings(competitionId)}: the meet's settings, creating a default (off) row on first look. */
    Map<String, Object> ensureSettings(Object competitionId) {
        Document existing = mongo.getDb()
                .getCollection(CertificateMeetFields.COLLECTION)
                .find(Filters.eq(CertificateMeetFields.COMPETITION, new ObjectId(JsValues.string(competitionId))))
                .first();
        if (existing != null) {
            return existing;
        }
        Document meet = listing.meet(competitionId);
        Object year = meet.get("year");
        if (!JsValues.truthy(year)) {
            year = meet.get("startDate") instanceof Date d
                    ? java.time.ZonedDateTime.ofInstant(d.toInstant(), java.time.ZoneOffset.UTC)
                            .getYear()
                    : null;
        }
        String code = uniqueCode(suggestCode(
                meet.get("name"), year, java.time.ZonedDateTime.now(clock).getYear()));
        Map<String, Object> input = new LinkedHashMap<>();
        input.put(CertificateMeetFields.COMPETITION, competitionId);
        input.put(CertificateMeetFields.PUBLIC_CODE, code);
        try {
            Document saved = compat.insertOne(mongo.getDb(), MEET, input);
            return compat.toObject(MEET, saved);
        } catch (MongoWriteException e) {
            if (e.getError().getCode() == 11000) {
                return Objects.requireNonNull(mongo.getDb()
                        .getCollection(CertificateMeetFields.COLLECTION)
                        .find(Filters.eq(
                                CertificateMeetFields.COMPETITION, new ObjectId(JsValues.string(competitionId))))
                        .first());
            }
            throw e;
        }
    }

    /** {@code _coverageWarnings(meet, template)}: apparatus the meet runs per gender that the template has no option for. */
    List<String> coverageWarnings(Document meet, @Nullable Document template) {
        List<String> warnings = new ArrayList<>();
        if (template == null) {
            return warnings;
        }
        List<?> fields = template.get("fields") instanceof List<?> l ? l : List.of();
        Map<?, ?> apparatusField = null;
        boolean gender = false;
        for (Object f : fields) {
            if (f instanceof Map<?, ?> m) {
                if (apparatusField == null && "entry.apparatus".equals(m.get("bind"))) {
                    apparatusField = m;
                }
                gender |= "entry.gender".equals(m.get("bind"));
            }
        }
        if (!gender) {
            warnings.add("The template has no Men's / Women's field, so gender is not marked.");
        }
        if (apparatusField == null) {
            warnings.add("The template has no apparatus field, so apparatus are not marked.");
            return warnings;
        }
        Set<Object> onTemplate = new LinkedHashSet<>();
        if (apparatusField.get("options") instanceof List<?> options) {
            for (Object o : options) {
                onTemplate.add(JsValues.get(o, "value"));
            }
        }
        // Stored per competition type, then gender ({competition_1: {Male: [...]}}); older meets have the gender level
        // only.
        Object stored = meet.get("apparatusByGender");
        Map<?, ?> raw = stored instanceof Map<?, ?> m ? m : Map.of();
        Map<?, ?> byGender = raw.get("competition_1") instanceof Map<?, ?> c && JsValues.truthy(c)
                ? c
                : JsValues.truthy(raw.get("Male")) || JsValues.truthy(raw.get("Female")) ? raw : Map.of();
        for (String g : List.of("Male", "Female")) {
            List<?> given = byGender.get(g) instanceof List<?> l ? l : List.of();
            List<String> missing = CertificateIssuing.sortApparatus(given).stream()
                    .filter(a -> !onTemplate.contains(a))
                    .toList();
            if (!missing.isEmpty()) {
                warnings.add((g.equals("Male") ? "Boys" : "Girls")
                        + " compete on "
                        + String.join(
                                ", ",
                                missing.stream()
                                        .map(a -> a.replace(" Mallakhamb", ""))
                                        .toList())
                        + ", which the template does not list. "
                        + ("leave".equals(apparatusField.get("whenNoMatch"))
                                ? "For a player entered only for those, the apparatus line is left as printed."
                                : "For a player entered only for those, every listed apparatus is struck through."));
            }
        }
        return warnings;
    }

    /** {@code getSettings(actor, competitionId)}. */
    public Map<String, Object> getSettings(Actor actor, String competitionId) {
        assertScope(actor, competitionId);
        Map<String, Object> settings = ensureSettings(competitionId);
        Document meet = listing.meet(competitionId);
        Document template = JsValues.truthy(settings.get(CertificateMeetFields.TEMPLATE))
                ? compat.findById(
                        mongo.getDb(),
                        "CertificateTemplate",
                        Objects.requireNonNull(settings.get(CertificateMeetFields.TEMPLATE)),
                        null)
                : null;
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("settings", settings);
        if (template == null) {
            out.put("template", null);
        } else {
            Map<String, Object> t = new LinkedHashMap<>();
            t.put("_id", template.get("_id"));
            t.put("name", template.get("name"));
            t.put("status", template.get("status"));
            t.put("version", template.get("version"));
            out.put("template", t);
        }
        out.put("warnings", coverageWarnings(meet, template));
        out.put("counts", issuing.counts(competitionId));
        out.put("mode", issuing.mode());
        out.put("publicUrl", listing.publicLink(settings.get(CertificateMeetFields.PUBLIC_CODE)));
        return out;
    }

    /** What the settings PUT carries: a field not sent is absent from the map. */
    public Map<String, Object> saveSettings(Actor actor, String competitionId, Map<String, Object> changes) {
        if (!actor.isSuperAdmin()) {
            throw forbidden("Only the Super Admin changes certificate settings");
        }
        assertScope(actor, competitionId);
        Map<String, Object> current = ensureSettings(competitionId);
        Map<String, Object> set = new LinkedHashMap<>();
        set.put(CertificateMeetFields.UPDATED_BY, actor.id());
        if (changes.containsKey("templateId")) {
            Object templateId = changes.get("templateId");
            if (templateId == null || "".equals(templateId)) {
                set.put(CertificateMeetFields.TEMPLATE, null);
            } else {
                if (!isId(templateId)) {
                    throw invalid("Pick a template");
                }
                Document t = compat.findById(mongo.getDb(), "CertificateTemplate", templateId, null);
                if (t == null) {
                    throw CertificateListing.notFound("Certificate template", templateId);
                }
                if (!CertificateTemplateStatus.VERIFIED.wire().equals(t.get("status"))) {
                    throw CertificateListing.rule(
                            "Only a verified template can be used. Open it in Certificates \u2192 Templates and verify the samples first.");
                }
                boolean issued = mongo.getDb()
                                .getCollection(CertificateIssueFields.COLLECTION)
                                .countDocuments(Filters.and(
                                        Filters.eq(CertificateIssueFields.COMPETITION, new ObjectId(competitionId)),
                                        Filters.ne(CertificateIssueFields.TEMPLATE, t.get("_id"))))
                        > 0;
                if (issued
                        && !JsValues.string(
                                        JsValues.truthy(current.get(CertificateMeetFields.TEMPLATE))
                                                ? current.get(CertificateMeetFields.TEMPLATE)
                                                : "")
                                .equals(JsValues.string(t.get("_id")))) {
                    log.info("Certificate template switched after issuing");
                }
                set.put(CertificateMeetFields.TEMPLATE, t.get("_id"));
            }
        }
        if (changes.containsKey("publicCode") && changes.get("publicCode") != null) {
            Object given = changes.get("publicCode");
            String code = JsStrings.trim(JsValues.truthy(given) ? JsValues.string(given) : "")
                    .toLowerCase(Locale.ROOT);
            if (!CODE.matcher(code).matches()) {
                throw invalid("The public code is 3\u201324 letters, digits or dashes");
            }
            if (mongo.getDb()
                            .getCollection(CertificateMeetFields.COLLECTION)
                            .countDocuments(Filters.and(
                                    Filters.eq(CertificateMeetFields.PUBLIC_CODE, code),
                                    Filters.ne(CertificateMeetFields.COMPETITION, new ObjectId(competitionId))))
                    > 0) {
                throw invalid("Another competition already uses that public code");
            }
            set.put(CertificateMeetFields.PUBLIC_CODE, code);
        }
        if (changes.containsKey("paused")) {
            set.put(CertificateMeetFields.PAUSED, JsValues.truthy(changes.get("paused")));
        }
        if (changes.containsKey("enabled")) {
            boolean enabled = JsValues.truthy(changes.get("enabled"));
            set.put(CertificateMeetFields.ENABLED, enabled);
            Object templateAfter = set.containsKey(CertificateMeetFields.TEMPLATE)
                    ? set.get(CertificateMeetFields.TEMPLATE)
                    : current.get(CertificateMeetFields.TEMPLATE);
            if (enabled && !JsValues.truthy(templateAfter)) {
                throw CertificateListing.rule("Pick a verified template before switching certificates on");
            }
            if (enabled && !JsValues.truthy(current.get(CertificateMeetFields.ENABLED))) {
                set.put(CertificateMeetFields.ENABLED_AT, Date.from(clock.instant()));
            }
        }
        Document saved = compat.findOneAndUpdate(
                mongo.getDb(), MEET, Map.of(CertificateMeetFields.COMPETITION, competitionId), Map.of("$set", set));
        corrections.record(
                actor.forCorrections(),
                "certificate_settings",
                competitionId,
                "CERTIFICATE_SETTINGS_CHANGED",
                (String) Objects.requireNonNull(saved).get(CertificateMeetFields.PUBLIC_CODE),
                "Certificate settings",
                snapshotOf(current),
                snapshotOf(saved),
                null,
                false,
                competitionId,
                Map.of());
        if (JsValues.truthy(saved.get(CertificateMeetFields.ENABLED))
                && !JsValues.truthy(saved.get(CertificateMeetFields.PAUSED))) {
            issuing.nudge(competitionId, 0);
        }
        return getSettings(actor, competitionId);
    }

    private static Map<String, Object> snapshotOf(Map<String, Object> s) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("enabled", s.get(CertificateMeetFields.ENABLED));
        m.put(
                "template",
                JsValues.truthy(s.get(CertificateMeetFields.TEMPLATE))
                        ? JsValues.string(s.get(CertificateMeetFields.TEMPLATE))
                        : null);
        m.put("publicCode", s.get(CertificateMeetFields.PUBLIC_CODE));
        m.put("paused", s.get(CertificateMeetFields.PAUSED));
        return m;
    }

    /** {@code publicLink(code)}. */
    public String publicLink(@Nullable Object code) {
        return listing.publicLink(code);
    }

    // ---- the board and the actions -----------------------------------------------------------------------------

    /** {@code board(actor, competitionId, q)}. */
    public Map<String, Object> board(Actor actor, String competitionId, CertificateListing.Query q) {
        assertScope(actor, competitionId);
        Map<String, Object> out = new LinkedHashMap<>(listing.boardList(competitionId, q));
        out.put("counts", issuing.counts(competitionId));
        return out;
    }

    /** {@code adminIssue(actor, issueId)}. */
    public Document adminIssue(Actor actor, String issueId) {
        if (!isId(issueId)) {
            throw CertificateListing.notFound("Certificate", issueId);
        }
        Document issue = mongo.getDb()
                .getCollection(CertificateIssueFields.COLLECTION)
                .find(Filters.eq("_id", new ObjectId(issueId)))
                .first();
        if (issue == null) {
            throw CertificateListing.notFound("Certificate", issueId);
        }
        assertScope(actor, JsValues.string(issue.get(CertificateIssueFields.COMPETITION)));
        return issue;
    }

    /** {@code adminZipItems(actor, competitionId, q)}. */
    public CertificateListing.ZipSet adminZipItems(Actor actor, String competitionId, CertificateListing.Query q) {
        assertScope(actor, competitionId);
        return listing.adminZipItems(competitionId, q);
    }

    /** The admin's one-certificate PDF: not counted as a download. */
    public CertificateListing.Pdf pdf(Actor actor, String issueId) {
        return listing.pdfFor(adminIssue(actor, issueId), false);
    }

    /** The ZIP of a set. */
    public byte[] zip(CertificateListing.ZipSet set) {
        return listing.zip(set);
    }

    /** {@code issueNow(actor, competitionId)}. */
    public Map<String, Object> issueNow(Actor actor, String competitionId) {
        assertScope(actor, competitionId);
        return issuing.reconcile(competitionId, true).toMap();
    }

    /** {@code revoke(actor, issueId, { reason, restore })}. */
    public Map<String, Object> revoke(Actor actor, String issueId, @Nullable Object reason, boolean restore) {
        if (!actor.isSuperAdmin()) {
            throw forbidden("Only the Super Admin revokes certificates");
        }
        Document issue = adminIssue(actor, issueId);
        String why = JsStrings.trim(JsValues.truthy(reason) ? JsValues.string(reason) : "");
        if (!restore && why.isEmpty()) {
            throw invalid("Give a reason");
        }
        Map<String, Object> set = new LinkedHashMap<>();
        if (restore) {
            set.put(CertificateIssueFields.STATUS, CertificateIssueStatus.ISSUED.wire());
            set.put(CertificateIssueFields.REVOKED_AT, null);
            set.put(CertificateIssueFields.REVOKED_BY, null);
            set.put(CertificateIssueFields.REVOKED_REASON, null);
        } else {
            set.put(CertificateIssueFields.STATUS, CertificateIssueStatus.REVOKED.wire());
            set.put(CertificateIssueFields.REVOKED_AT, Date.from(clock.instant()));
            set.put(CertificateIssueFields.REVOKED_BY, actor.id());
            set.put(CertificateIssueFields.REVOKED_REASON, why.substring(0, Math.min(200, why.length())));
        }
        compat.updateOne(mongo.getDb(), ISSUE, Map.of("_id", issue.get("_id")), Map.of("$set", set), false);
        Document snap = issue.get("snapshot", Document.class);
        corrections.record(
                actor.forCorrections(),
                "certificate",
                Objects.requireNonNull(issue.get("_id")),
                restore ? "CERTIFICATE_RESTORED" : "CERTIFICATE_REVOKED",
                snap.get("fullName") + " (" + issue.get("number") + ")",
                why.isEmpty() ? "Restored" : why,
                issue.get(CertificateIssueFields.COMPETITION),
                Map.of());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", JsValues.string(issue.get("_id")));
        out.put("status", set.get(CertificateIssueFields.STATUS));
        return out;
    }

    /** {@code correct(actor, issueId, changes)}: a typo in the snapshot; the same link then serves the corrected PDF. */
    public Document correct(Actor actor, String issueId, Map<String, Object> changes) {
        if (!actor.isSuperAdmin()) {
            throw forbidden("Only the Super Admin corrects certificates");
        }
        Document issue = adminIssue(actor, issueId);
        String why =
                JsStrings.trim(JsValues.truthy(changes.get("reason")) ? JsValues.string(changes.get("reason")) : "");
        if (why.isEmpty()) {
            throw invalid("Give a reason");
        }
        Document snapshot = issue.get("snapshot", Document.class);
        Map<String, Object> set = new LinkedHashMap<>();
        Map<String, Object> before = new LinkedHashMap<>();
        Map<String, Object> after = new LinkedHashMap<>();
        for (String k : List.of("fullName", "teamName")) {
            if (changes.containsKey(k)) {
                Object given = changes.get(k);
                String v = JsStrings.trim(WHITESPACE
                        .matcher(JsValues.truthy(given) ? JsValues.string(given) : "")
                        .replaceAll(" "));
                if (v.isEmpty()) {
                    throw invalid((k.equals("fullName") ? "Name" : "Team") + " cannot be empty");
                }
                set.put("snapshot." + k, v.substring(0, Math.min(120, v.length())));
                before.put(k, snapshot.get(k));
                after.put(k, v);
            }
        }
        if (changes.containsKey("gender")) {
            Object g = changes.get("gender");
            if (!"Male".equals(g) && !"Female".equals(g)) {
                throw invalid("Gender is Male or Female");
            }
            set.put("snapshot.gender", g);
            before.put("gender", snapshot.get("gender"));
            after.put("gender", g);
        }
        if (changes.containsKey("apparatus")) {
            List<String> list =
                    CertificateIssuing.sortApparatus(changes.get("apparatus") instanceof List<?> l ? l : List.of());
            if (list.isEmpty()) {
                throw invalid("Pick at least one apparatus");
            }
            set.put("snapshot.apparatus", list);
            before.put("apparatus", String.join(", ", snapshotList(snapshot)));
            after.put("apparatus", String.join(", ", list));
        }
        if (set.isEmpty()) {
            throw invalid("Nothing to change");
        }
        set.put(CertificateIssueFields.CORRECTED_AT, Date.from(clock.instant()));
        compat.updateOne(mongo.getDb(), ISSUE, Map.of("_id", issue.get("_id")), Map.of("$set", set), false);
        corrections.record(
                actor.forCorrections(),
                "certificate",
                Objects.requireNonNull(issue.get("_id")),
                "CERTIFICATE_CORRECTED",
                snapshot.get("fullName") + " (" + issue.get("number") + ")",
                why,
                before,
                after,
                null,
                false,
                issue.get(CertificateIssueFields.COMPETITION),
                Map.of());
        return Objects.requireNonNull(mongo.getDb()
                .getCollection(CertificateIssueFields.COLLECTION)
                .find(Filters.eq("_id", issue.get("_id")))
                .first());
    }

    private static List<String> snapshotList(Document snapshot) {
        List<String> out = new ArrayList<>();
        if (snapshot.get("apparatus") instanceof List<?> l) {
            l.forEach(a -> out.add(JsValues.string(a)));
        }
        return out;
    }

    /** {@code resetDryRun(actor, competitionId)}: remove dry-run certificates (before the real meet). */
    public Map<String, Object> resetDryRun(Actor actor, String competitionId) {
        if (!actor.isSuperAdmin()) {
            throw forbidden("Only the Super Admin resets dry-run certificates");
        }
        assertScope(actor, competitionId);
        ObjectId id = new ObjectId(competitionId);
        long issues = mongo.getDb()
                .getCollection(CertificateIssueFields.COLLECTION)
                .deleteMany(Filters.and(
                        Filters.eq(CertificateIssueFields.COMPETITION, id),
                        Filters.eq(CertificateIssueFields.DRY_RUN, true)))
                .getDeletedCount();
        long emails = mongo.getDb()
                .getCollection(CertificateEmailFields.COLLECTION)
                .deleteMany(Filters.and(
                        Filters.eq(CertificateEmailFields.COMPETITION, id),
                        Filters.eq(CertificateEmailFields.DRY_RUN, true)))
                .getDeletedCount();
        corrections.record(
                actor.forCorrections(),
                "certificate_settings",
                competitionId,
                "CERTIFICATE_DRYRUN_RESET",
                "Dry-run certificates removed",
                issues + " certificates, " + emails + " emails",
                competitionId,
                Map.of());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("certificates", issues);
        out.put("emails", emails);
        return out;
    }

    // ---- QR and poster ------------------------------------------------------------------------------------------

    /** The QR image and the code. */
    public record Qr(byte[] png, String code) {}

    /** {@code qrPng(actor, competitionId)}. */
    public Qr qrPng(Actor actor, String competitionId) {
        assertScope(actor, competitionId);
        Map<String, Object> s = ensureSettings(competitionId);
        String url = listing.publicLink(s.get(CertificateMeetFields.PUBLIC_CODE));
        return new Qr(qr.png(url, 2, 1024), JsValues.string(s.get(CertificateMeetFields.PUBLIC_CODE)));
    }

    /** The poster PDF and the code. */
    public record Poster(byte[] bytes, String code) {}

    /** {@code posterPdf(actor, competitionId)}. */
    public Poster posterPdf(Actor actor, String competitionId) {
        assertScope(actor, competitionId);
        Map<String, Object> s = ensureSettings(competitionId);
        Document meet = listing.meet(competitionId);
        String url = listing.publicLink(s.get(CertificateMeetFields.PUBLIC_CODE));
        byte[] bytes = poster.poster(
                JsValues.truthy(meet.get("name")) ? JsValues.string(meet.get("name")) : "",
                url,
                qr.image(url, 1, 1200));
        return new Poster(bytes, JsValues.string(s.get(CertificateMeetFields.PUBLIC_CODE)));
    }
}
