package com.mallakhamb.modules.certificates.application;

import com.mallakhamb.engines.eligibility.Eligibility;
import com.mallakhamb.engines.rulebook.RulebookRegistry;
import com.mallakhamb.kernel.vocabulary.CertificateIssueStatus;
import com.mallakhamb.modules.certificates.domain.CertificateBindings;
import com.mallakhamb.modules.certificates.domain.CertificateField;
import com.mallakhamb.modules.certificates.infrastructure.CertificateRenderer;
import com.mallakhamb.platform.config.AppProperties;
import com.mallakhamb.platform.error.ApiException;
import com.mallakhamb.platform.error.ErrorCode;
import com.mallakhamb.platform.json.JsStrings;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.metrics.Metrics;
import com.mallakhamb.platform.mongo.MongooseCompat;
import com.mallakhamb.platform.mongo.fields.CertificateIssueFields;
import com.mallakhamb.platform.mongo.fields.CertificateMeetFields;
import com.mallakhamb.platform.mongo.fields.CompetitionFields;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.Projections;
import com.mongodb.client.model.Sorts;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.jspecify.annotations.Nullable;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Service;

/**
 * certificate.service.js, delivery: the filtered list of a meet's certificates, the public page's reads, the coach's,
 * the one-certificate PDF and the ZIP. PDFs are never stored: each is rendered from the meet's CURRENT template and the
 * issue's snapshot.
 */
@Service
public class CertificateListing {

    public static final int ZIP_MAX = 200;
    private static final int PAGE_SIZE = 100;
    private static final String ISSUE = "CertificateIssue";
    private static final Pattern REGEX_SPECIAL = Pattern.compile("[.*+?^${}()|\\[\\]\\\\]");
    private static final Pattern PAGE = Pattern.compile("^[\\s\\u00a0\\ufeff]*([+-]?\\d+)");
    private static final Pattern UNSAFE_NAME = Pattern.compile("[\\\\/:*?\"<>|\\u0000-\\u001f]+");
    private static final Pattern UNSAFE_ZIP = Pattern.compile("[\\\\/:*?\"<>|]+");
    private static final Pattern WHITESPACE =
            Pattern.compile("[\\s\\u00a0\\u1680\\u2000-\\u200a\\u2028\\u2029\\u202f\\u205f\\u3000\\ufeff]+");
    private static final List<String> APPARATUS_ORDER =
            List.of(CertificateBindings.POLE, CertificateBindings.ROPE, CertificateBindings.HANGING);

    /** {@code filtersOf(req)}: the query's filters; a falsy one is none. */
    public record Query(
            @Nullable Object team,
            @Nullable Object gender,
            @Nullable Object ageGroup,
            @Nullable Object apparatus,
            @Nullable Object q,
            @Nullable Object page) {
        public static Query of(Map<String, Object> query) {
            return new Query(
                    query.get("team"),
                    query.get("gender"),
                    query.get("ageGroup"),
                    query.get("apparatus"),
                    query.get("q"),
                    query.get("page"));
        }
    }

    /** The options the services add to the filters. */
    private record Scope(
            boolean includeRevoked,
            boolean includeDryRun,
            @Nullable Object coach) {}

    /** What a ZIP holds. */
    public record ZipSet(List<Document> issues, String competitionId) {}

    private final MongoTemplate mongo;
    private final MongooseCompat compat;
    private final Clock clock;
    private final CertificateTemplates templates;
    private final CertificateRenderer renderer;
    private final RulebookRegistry rulebooks;
    private final AppProperties properties;
    private final Metrics metrics;

    public CertificateListing(
            MongoTemplate mongo,
            MongooseCompat compat,
            Clock clock,
            CertificateTemplates templates,
            CertificateRenderer renderer,
            RulebookRegistry rulebooks,
            AppProperties properties,
            Metrics metrics) {
        this.metrics = metrics;
        this.mongo = mongo;
        this.compat = compat;
        this.clock = clock;
        this.templates = templates;
        this.renderer = renderer;
        this.rulebooks = rulebooks;
        this.properties = properties;
    }

    static ApiException notFound(String what, @Nullable Object id) {
        return ApiException.of(
                ErrorCode.NOT_FOUND,
                JsValues.truthy(id) ? what + " with id '" + JsValues.string(id) + "' not found" : what + " not found",
                Map.of());
    }

    static ApiException rule(String message) {
        return ApiException.of(ErrorCode.BUSINESS_RULE_VIOLATION, message, Map.of());
    }

    private static ObjectId oid(@Nullable Object id) {
        return new ObjectId(JsValues.string(id));
    }

    private static boolean isId(@Nullable Object id) {
        String s = JsValues.truthy(id) ? JsValues.string(id) : "";
        return s.length() == 24 && s.chars().allMatch(c -> Character.digit(c, 16) >= 0);
    }

    private static void put(Map<String, Object> out, String key, Document from, String field) {
        if (from.containsKey(field)) {
            out.put(key, from.get(field));
        }
    }

    /** {@code publicBaseUrl()}: the front end's address without trailing slashes. */
    private String publicBaseUrl() {
        String url = properties.server().frontendUrl();
        if (url == null || url.isEmpty()) {
            url = properties.server().clientUrl();
        }
        return (url == null ? "" : url).replaceAll("/+$", "");
    }

    /** {@code publicLink(code, params)}: where the public Certificates page is, for a meet. */
    public String publicLink(@Nullable Object code) {
        return publicBaseUrl() + "/certificates?c="
                + java.net.URLEncoder.encode(JsValues.string(code), java.nio.charset.StandardCharsets.UTF_8);
    }

    /** {@code publicLink(code, { team })}: the same page, opened on one team. */
    public String publicLink(@Nullable Object code, String team) {
        return publicLink(code) + "&team=" + java.net.URLEncoder.encode(team, java.nio.charset.StandardCharsets.UTF_8);
    }

    // ---- the competition ----------------------------------------------------------------------------------------

    /** {@code _meet(competitionId)}: the meet's own fields; a meet that is gone is a 404. */
    public Document meet(Object competitionId) {
        Document meet = compat.findById(
                mongo.getDb(),
                "Competition",
                competitionId,
                "name place year startDate endDate status level competitionTypes apparatusByGender apparatusConfig"
                        + " ageGroups customAgeGroups");
        if (meet == null) {
            throw notFound("Competition", competitionId);
        }
        return meet;
    }

    private @Nullable Document meetForRender(Object competitionId) {
        return compat.findById(mongo.getDb(), "Competition", competitionId, "name place startDate endDate");
    }

    // ---- listing ------------------------------------------------------------------------------------------------

    private static String escape(String s) {
        return REGEX_SPECIAL.matcher(s).replaceAll(m -> Matcher.quoteReplacement("\\" + m.group()));
    }

    private static @Nullable String canonicalApparatus(@Nullable Object a) {
        return CertificateIssuing.canonicalApparatus(a);
    }

    /** The match of the filters over the base. */
    private Document match(Document base, Query q) {
        Document match = new Document(base);
        if (JsValues.truthy(q.team()) && isId(q.team())) {
            match.put(CertificateIssueFields.TEAM, oid(q.team()));
        }
        if (JsValues.truthy(q.gender())) {
            match.put(CertificateIssueFields.SNAPSHOT_GENDER, JsValues.string(q.gender()));
        }
        if (JsValues.truthy(q.ageGroup())) {
            match.put(CertificateIssueFields.SNAPSHOT_AGE_GROUP, JsValues.string(q.ageGroup()));
        }
        if (JsValues.truthy(q.apparatus())) {
            String a = canonicalApparatus(q.apparatus());
            if (a != null) {
                match.put(CertificateIssueFields.SNAPSHOT_APPARATUS, a);
            }
        }
        if (JsValues.truthy(q.q())) {
            String text = JsStrings.trim(JsValues.string(q.q()));
            match.put(
                    CertificateIssueFields.SNAPSHOT_FULL_NAME,
                    new Document("$regex", escape(text.substring(0, Math.min(60, text.length()))))
                            .append("$options", "i"));
        }
        return match;
    }

    private Document base(String competitionId, Scope scope) {
        Document base = new Document(CertificateIssueFields.COMPETITION, new ObjectId(competitionId));
        if (!scope.includeRevoked()) {
            base.put(CertificateIssueFields.STATUS, CertificateIssueStatus.ISSUED.wire());
        }
        if (!scope.includeDryRun()) {
            base.put(CertificateIssueFields.DRY_RUN, new Document("$ne", true));
        }
        if (JsValues.truthy(scope.coach())) {
            base.put(CertificateIssueFields.COACH, oid(scope.coach()));
        }
        return base;
    }

    private Map<String, Object> list(String competitionId, Query q, Scope scope) {
        var issues = mongo.getDb().getCollection(CertificateIssueFields.COLLECTION);
        Document facetBase = base(competitionId, scope);
        Document match = match(facetBase, q);
        int page = 1;
        if (JsValues.truthy(q.page())) {
            Matcher m = PAGE.matcher(JsValues.string(q.page()));
            if (m.find()) {
                try {
                    page = Math.max(1, Integer.parseInt(m.group(1).replace("+", "")));
                } catch (NumberFormatException e) {
                    page = Integer.MAX_VALUE; // a number JS reads, too big to skip to
                }
            }
        }
        List<Document> items = issues.find(match)
                .sort(Sorts.ascending(
                        CertificateIssueFields.SNAPSHOT_TEAM_NAME, CertificateIssueFields.SNAPSHOT_FULL_NAME))
                .skip((int) Math.min((page - 1L) * PAGE_SIZE, Integer.MAX_VALUE))
                .limit(PAGE_SIZE)
                .projection(Projections.include(
                        "number",
                        "status",
                        "snapshot",
                        "team",
                        "coach",
                        "issuedAt",
                        "downloads",
                        "revokedReason",
                        "dryRun"))
                .into(new ArrayList<>());
        long total = issues.countDocuments(match);
        List<Document> teams = issues.aggregate(List.of(
                        new Document("$match", facetBase),
                        new Document(
                                "$group",
                                new Document("_id", "$team")
                                        .append("name", new Document("$first", "$snapshot.teamName"))
                                        .append("n", new Document("$sum", 1))),
                        new Document("$sort", new Document("name", 1))))
                .into(new ArrayList<>());
        List<String> genders = issues.distinct(CertificateIssueFields.SNAPSHOT_GENDER, facetBase, String.class)
                .into(new ArrayList<>());
        List<String> ages = issues.distinct(CertificateIssueFields.SNAPSHOT_AGE_GROUP, facetBase, String.class)
                .into(new ArrayList<>());
        List<String> apparatus = issues.distinct(CertificateIssueFields.SNAPSHOT_APPARATUS, facetBase, String.class)
                .into(new ArrayList<>());
        Map<String, Object> ageLabels = new LinkedHashMap<>();
        for (Document r : issues.aggregate(List.of(
                new Document("$match", facetBase),
                new Document(
                        "$group",
                        new Document("_id", "$snapshot.ageGroup")
                                .append("label", new Document("$first", "$snapshot.ageGroupLabel")))))) {
            ageLabels.put(
                    JsValues.string(r.get("_id")), JsValues.truthy(r.get("label")) ? r.get("label") : r.get("_id"));
        }

        List<Object> rows = new ArrayList<>();
        for (Document it : items) {
            Document snap = it.get("snapshot", Document.class);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", JsValues.string(it.get("_id")));
            put(row, "number", it, "number");
            put(row, "status", it, "status");
            row.put("dryRun", JsValues.truthy(it.get("dryRun")));
            put(row, "name", snap, "fullName");
            put(row, "team", snap, "teamName");
            row.put("teamId", JsValues.string(it.get("team")));
            put(row, "gender", snap, "gender");
            put(row, "ageGroup", snap, "ageGroup");
            row.put("ageGroupLabel", JsValues.or(snap.get("ageGroupLabel"), snap.get("ageGroup")));
            put(row, "apparatus", snap, "apparatus");
            put(row, "issuedAt", it, "issuedAt");
            put(row, "downloads", it, "downloads");
            row.put("revokedReason", JsValues.truthy(it.get("revokedReason")) ? it.get("revokedReason") : null);
            rows.add(row);
        }
        List<Object> teamFacet = new ArrayList<>();
        for (Document t : teams) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", JsValues.string(t.get("_id")));
            put(m, "name", t, "name");
            m.put("count", t.get("n"));
            teamFacet.add(m);
        }
        List<Object> ageFacet = new ArrayList<>();
        for (Object g : Eligibility.sortAgeGroups(
                rulebooks.current(),
                ages.stream().filter(a -> JsValues.truthy(a)).toList(),
                List.of())) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("value", g);
            m.put("label", JsValues.truthy(ageLabels.get(JsValues.string(g))) ? ageLabels.get(JsValues.string(g)) : g);
            ageFacet.add(m);
        }
        List<Object> apparatusFacet = new ArrayList<>();
        for (String a : APPARATUS_ORDER) {
            if (apparatus.contains(a)) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("value", a);
                m.put("label", a.replace(" Mallakhamb", ""));
                apparatusFacet.add(m);
            }
        }
        Map<String, Object> filters = new LinkedHashMap<>();
        filters.put("teams", teamFacet);
        filters.put(
                "genders",
                List.of("Male", "Female").stream().filter(genders::contains).toList());
        filters.put("ageGroups", ageFacet);
        filters.put("apparatus", apparatusFacet);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("items", rows);
        out.put("total", total);
        out.put("page", page);
        out.put("pageSize", PAGE_SIZE);
        out.put("filters", filters);
        return out;
    }

    // ---- public -------------------------------------------------------------------------------------------------

    /** {@code publicMeets()}: the meets whose certificates are on, newest first. */
    public List<Object> publicMeets() {
        var certificateMeets = mongo.getDb().getCollection(CertificateMeetFields.COLLECTION);
        List<Document> settings = certificateMeets
                .find(Filters.and(
                        Filters.eq(CertificateMeetFields.ENABLED, true),
                        Filters.eq(CertificateMeetFields.PAUSED, false)))
                .into(new ArrayList<>());
        if (settings.isEmpty()) {
            return List.of();
        }
        List<Object> ids = new ArrayList<>();
        settings.forEach(s -> ids.add(s.get(CertificateMeetFields.COMPETITION)));
        Set<String> withIssues = new HashSet<>();
        for (Document r : mongo.getDb()
                .getCollection(CertificateIssueFields.COLLECTION)
                .aggregate(List.of(
                        new Document(
                                "$match",
                                new Document("competition", new Document("$in", ids))
                                        .append("status", CertificateIssueStatus.ISSUED.wire())
                                        .append("dryRun", new Document("$ne", true))),
                        new Document("$group", new Document("_id", "$competition"))))) {
            withIssues.add(JsValues.string(r.get("_id")));
        }
        Map<String, Document> byId = new LinkedHashMap<>();
        mongo.getDb()
                .getCollection(CompetitionFields.COLLECTION)
                .find(Filters.in("_id", ids))
                .projection(Projections.include("name", "place", "startDate", "endDate", "level"))
                .forEach(m -> byId.put(JsValues.string(m.get("_id")), m));
        List<Map<String, Object>> out = new ArrayList<>();
        for (Document s : settings) {
            Document m = byId.get(JsValues.string(s.get(CertificateMeetFields.COMPETITION)));
            if (m == null) {
                continue;
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("code", s.get(CertificateMeetFields.PUBLIC_CODE));
            row.put("competitionId", JsValues.string(m.get("_id")));
            put(row, "name", m, "name");
            put(row, "place", m, "place");
            put(row, "startDate", m, "startDate");
            put(row, "endDate", m, "endDate");
            put(row, "level", m, "level");
            row.put("hasCertificates", withIssues.contains(JsValues.string(m.get("_id"))));
            out.add(row);
        }
        sortByStartDesc(out, byId);
        return new ArrayList<>(out);
    }

    /** {@code .sort((a, b) => new Date(b.startDate) - new Date(a.startDate))}: a missing date compares equal. */
    private static void sortByStartDesc(List<Map<String, Object>> rows, Map<String, Document> byId) {
        rows.sort((a, b) -> {
            double x = dateMs(b, byId);
            double y = dateMs(a, byId);
            double d = x - y;
            return Double.isNaN(d) ? 0 : Double.compare(d, 0);
        });
    }

    private static double dateMs(Map<String, Object> row, Map<String, Document> byId) {
        Document m = byId.get(JsValues.string(row.get("competitionId")));
        return dateOf(m, "startDate");
    }

    private static double dateOf(@Nullable Document m, String field) {
        if (m == null || !m.containsKey(field)) {
            return Double.NaN;
        }
        Object v = m.get(field);
        return v instanceof Date d ? d.getTime() : v == null ? 0 : Double.NaN;
    }

    private Document publicSettings(@Nullable Object code) {
        String c = JsStrings.trim((JsValues.truthy(code) ? JsValues.string(code) : "").toLowerCase(Locale.ROOT));
        Document s = mongo.getDb()
                .getCollection(CertificateMeetFields.COLLECTION)
                .find(Filters.and(
                        Filters.eq(CertificateMeetFields.PUBLIC_CODE, c),
                        Filters.eq(CertificateMeetFields.ENABLED, true),
                        Filters.eq(CertificateMeetFields.PAUSED, false)))
                .first();
        if (s == null) {
            throw notFound("Certificates", code);
        }
        return s;
    }

    /** {@code publicList(code, q)}. */
    public Map<String, Object> publicList(@Nullable Object code, Query q) {
        Document s = publicSettings(code);
        String competitionId = JsValues.string(s.get(CertificateMeetFields.COMPETITION));
        Document meet = meet(competitionId);
        Map<String, Object> list = list(competitionId, q, new Scope(false, false, null));
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("code", s.get(CertificateMeetFields.PUBLIC_CODE));
        put(m, "name", meet, "name");
        put(m, "place", meet, "place");
        put(m, "startDate", meet, "startDate");
        put(m, "endDate", meet, "endDate");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("meet", m);
        out.putAll(list);
        return out;
    }

    /** {@code publicIssue(issueId)}: an issue the public may download. */
    public Document publicIssue(String issueId) {
        if (!isId(issueId)) {
            throw notFound("Certificate", issueId);
        }
        Document issue = mongo.getDb()
                .getCollection(CertificateIssueFields.COLLECTION)
                .find(Filters.and(
                        Filters.eq("_id", new ObjectId(issueId)),
                        Filters.eq(CertificateIssueFields.STATUS, CertificateIssueStatus.ISSUED.wire()),
                        Filters.ne(CertificateIssueFields.DRY_RUN, true)))
                .first();
        if (issue == null) {
            throw notFound("Certificate", issueId);
        }
        Document s = mongo.getDb()
                .getCollection(CertificateMeetFields.COLLECTION)
                .find(Filters.and(
                        Filters.eq(CertificateMeetFields.COMPETITION, issue.get(CertificateIssueFields.COMPETITION)),
                        Filters.eq(CertificateMeetFields.ENABLED, true),
                        Filters.eq(CertificateMeetFields.PAUSED, false)))
                .first();
        if (s == null) {
            throw notFound("Certificate", issueId);
        }
        return issue;
    }

    /** {@code publicZipItems(code, q)}. */
    public ZipSet publicZipItems(@Nullable Object code, Query q) {
        Document s = publicSettings(code);
        return zipItems(JsValues.string(s.get(CertificateMeetFields.COMPETITION)), q, new Scope(false, false, null));
    }

    // ---- coach --------------------------------------------------------------------------------------------------

    /** {@code coachMeets(coachId)}. */
    public List<Object> coachMeets(Object coachId) {
        List<ObjectId> ids = mongo.getDb()
                .getCollection(CertificateIssueFields.COLLECTION)
                .distinct(
                        CertificateIssueFields.COMPETITION,
                        Filters.and(
                                Filters.eq(CertificateIssueFields.COACH, oid(coachId)),
                                Filters.eq(CertificateIssueFields.STATUS, CertificateIssueStatus.ISSUED.wire()),
                                Filters.ne(CertificateIssueFields.DRY_RUN, true)),
                        ObjectId.class)
                .into(new ArrayList<>());
        if (ids.isEmpty()) {
            return List.of();
        }
        Map<String, Document> meets = new LinkedHashMap<>();
        mongo.getDb()
                .getCollection(CompetitionFields.COLLECTION)
                .find(Filters.in("_id", ids))
                .projection(Projections.include("name", "place", "startDate", "endDate"))
                .forEach(m -> meets.put(JsValues.string(m.get("_id")), m));
        Map<String, Object> codes = new LinkedHashMap<>();
        mongo.getDb()
                .getCollection(CertificateMeetFields.COLLECTION)
                .find(Filters.in(CertificateMeetFields.COMPETITION, ids))
                .projection(Projections.include(CertificateMeetFields.COMPETITION, CertificateMeetFields.PUBLIC_CODE))
                .forEach(s -> codes.put(
                        JsValues.string(s.get(CertificateMeetFields.COMPETITION)),
                        s.get(CertificateMeetFields.PUBLIC_CODE)));
        List<Document> sorted = new ArrayList<>(meets.values());
        sorted.sort((a, b) -> {
            double d = dateOf(b, "startDate") - dateOf(a, "startDate");
            return Double.isNaN(d) ? 0 : Double.compare(d, 0);
        });
        List<Object> out = new ArrayList<>();
        for (Document m : sorted) {
            Map<String, Object> row = new LinkedHashMap<>();
            String id = JsValues.string(m.get("_id"));
            row.put("competitionId", id);
            put(row, "name", m, "name");
            put(row, "place", m, "place");
            put(row, "startDate", m, "startDate");
            put(row, "endDate", m, "endDate");
            row.put("code", JsValues.truthy(codes.get(id)) ? codes.get(id) : null);
            out.add(row);
        }
        return out;
    }

    /** {@code coachList(coachId, competitionId, q)}. */
    public Map<String, Object> coachList(Object coachId, @Nullable Object competitionId, Query q) {
        if (!isId(competitionId)) {
            throw notFound("Competition", competitionId);
        }
        String id = JsValues.string(competitionId);
        Map<String, Object> list = list(id, q, new Scope(false, false, coachId));
        Document s = mongo.getDb()
                .getCollection(CertificateMeetFields.COLLECTION)
                .find(Filters.eq(CertificateMeetFields.COMPETITION, new ObjectId(id)))
                .first();
        Map<String, Object> out = new LinkedHashMap<>(list);
        out.put("publicUrl", s == null ? null : publicLink(s.get(CertificateMeetFields.PUBLIC_CODE)));
        return out;
    }

    /** {@code coachIssue(coachId, issueId)}. */
    public Document coachIssue(Object coachId, String issueId) {
        if (!isId(issueId)) {
            throw notFound("Certificate", issueId);
        }
        Document issue = mongo.getDb()
                .getCollection(CertificateIssueFields.COLLECTION)
                .find(Filters.and(
                        Filters.eq("_id", new ObjectId(issueId)),
                        Filters.eq(CertificateIssueFields.COACH, oid(coachId)),
                        Filters.eq(CertificateIssueFields.STATUS, CertificateIssueStatus.ISSUED.wire()),
                        Filters.ne(CertificateIssueFields.DRY_RUN, true)))
                .first();
        if (issue == null) {
            throw notFound("Certificate", issueId);
        }
        return issue;
    }

    /** {@code coachZipItems(coachId, competitionId, q)}. */
    public ZipSet coachZipItems(Object coachId, @Nullable Object competitionId, Query q) {
        return zipItems(JsValues.string(competitionId), q, new Scope(false, false, coachId));
    }

    // ---- admin --------------------------------------------------------------------------------------------------

    /** {@code board}'s list: everything, revoked and dry-run too. */
    public Map<String, Object> boardList(String competitionId, Query q) {
        return list(competitionId, q, new Scope(true, true, null));
    }

    /** {@code adminZipItems}: not the revoked ones, the dry-run ones too. */
    public ZipSet adminZipItems(String competitionId, Query q) {
        return zipItems(competitionId, q, new Scope(false, true, null));
    }

    // ---- rendering ----------------------------------------------------------------------------------------------

    /** {@code _templateIdFor(competitionId, fallback)}: the meet's CURRENT template, else the one it was issued with. */
    private @Nullable Object templateIdFor(Object competitionId, @Nullable Object fallback) {
        Document s = mongo.getDb()
                .getCollection(CertificateMeetFields.COLLECTION)
                .find(Filters.eq(CertificateMeetFields.COMPETITION, oid(competitionId)))
                .projection(Projections.include(CertificateMeetFields.TEMPLATE))
                .first();
        return s != null && JsValues.truthy(s.get(CertificateMeetFields.TEMPLATE))
                ? s.get(CertificateMeetFields.TEMPLATE)
                : fallback;
    }

    private CertificateRenderer.Template template(Object id) {
        CertificateTemplates.WithPdf t = templates.withPdf(JsValues.string(id));
        List<CertificateField> fields = new ArrayList<>();
        if (t.template().get("fields") instanceof List<?> l) {
            for (Object f : l) {
                if (f instanceof Map<?, ?> m) {
                    fields.add(CertificateField.of(m));
                }
            }
        }
        return new CertificateRenderer.Template(t.pdf(), fields);
    }

    private static Map<String, Object> meetMap(@Nullable Document meet) {
        return meet == null ? new LinkedHashMap<>() : new LinkedHashMap<>(meet);
    }

    private static CertificateRenderer.Item item(Document issue) {
        return new CertificateRenderer.Item(issue.get("snapshot", Document.class), issue);
    }

    /** A rendered certificate. */
    public record Pdf(byte[] bytes, String fileName) {}

    /** {@code pdfFor(issue, { count })}: one certificate. Counts the download. */
    public Pdf pdfFor(Document issue, boolean count) {
        Object competition = Objects.requireNonNull(issue.get(CertificateIssueFields.COMPETITION));
        Object templateId =
                Objects.requireNonNull(templateIdFor(competition, issue.get(CertificateIssueFields.TEMPLATE)));
        CertificateRenderer.Template template = template(templateId);
        Document meet = meetForRender(competition);
        byte[] bytes = renderer.renderEach(template, List.of(item(issue)), meetMap(meet))
                .get(0)
                .bytes();
        if (count) {
            countDownloads(List.of(issue.get("_id")));
            metrics.certificateDownloaded(false);
        }
        return new Pdf(bytes, fileNameFor(issue));
    }

    private void countDownloads(List<Object> ids) {
        compat.updateMany(
                mongo.getDb(),
                ISSUE,
                Map.of("_id", Map.of("$in", ids)),
                Map.of(
                        "$inc",
                        Map.of(CertificateIssueFields.DOWNLOADS, 1),
                        "$set",
                        Map.of(CertificateIssueFields.LAST_DOWNLOADED_AT, Date.from(clock.instant()))));
    }

    private ZipSet zipItems(String competitionId, Query q, Scope scope) {
        Document match = match(base(competitionId, scope), q);
        var issues = mongo.getDb().getCollection(CertificateIssueFields.COLLECTION);
        long total = issues.countDocuments(match);
        if (total == 0) {
            throw notFound("Certificates", "filter");
        }
        if (total > ZIP_MAX) {
            throw rule(total + " certificates match. Narrow the filter (for example by team) to " + ZIP_MAX
                    + " or fewer for one ZIP.");
        }
        List<Document> found = issues.find(match)
                .sort(Sorts.ascending(
                        CertificateIssueFields.SNAPSHOT_TEAM_NAME, CertificateIssueFields.SNAPSHOT_FULL_NAME))
                .into(new ArrayList<>());
        return new ZipSet(found, competitionId);
    }

    /** {@code streamZip(set, res, name)}'s body: the ZIP of every certificate, each from the meet's current template. */
    public byte[] zip(ZipSet set) {
        Object meetTemplate = templateIdFor(set.competitionId(), null);
        Map<String, List<Document>> byTemplate = new LinkedHashMap<>();
        for (Document i : set.issues()) {
            Object t = JsValues.truthy(meetTemplate) ? meetTemplate : i.get(CertificateIssueFields.TEMPLATE);
            byTemplate
                    .computeIfAbsent(JsValues.string(t), k -> new ArrayList<>())
                    .add(i);
        }
        Map<String, Object> meet = meetMap(meetForRender(set.competitionId()));
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            Set<String> used = new HashSet<>();
            try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
                zip.setLevel(Deflater.BEST_SPEED);
                for (Map.Entry<String, List<Document>> g : byTemplate.entrySet()) {
                    CertificateRenderer.Template template = template(g.getKey());
                    List<Document> issues = g.getValue();
                    List<CertificateRenderer.Rendered> outs = renderer.renderEach(
                            template,
                            issues.stream().map(CertificateListing::item).toList(),
                            meet);
                    for (int n = 0; n < outs.size(); n++) {
                        String name = fileNameFor(issues.get(n));
                        if (used.contains(name)) {
                            name = name.replaceFirst(
                                    "\\.pdf$", " (" + issues.get(n).get("number") + ").pdf");
                        }
                        used.add(name);
                        zip.putNextEntry(new ZipEntry(name));
                        zip.write(outs.get(n).bytes());
                        zip.closeEntry();
                    }
                }
            }
            countDownloads(
                    new ArrayList<>(set.issues().stream().map(i -> i.get("_id")).toList()));
            metrics.certificateDownloaded(true);
            return bytes.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    // ---- names --------------------------------------------------------------------------------------------------

    private static String safeName(@Nullable Object s) {
        String t = JsStrings.trim(WHITESPACE
                .matcher(UNSAFE_NAME
                        .matcher(JsValues.truthy(s) ? JsValues.string(s) : "")
                        .replaceAll(" "))
                .replaceAll(" "));
        t = t.substring(0, Math.min(80, t.length()));
        return t.isEmpty() ? "Certificate" : t;
    }

    /** {@code fileNameFor(issue)}. */
    public static String fileNameFor(Document issue) {
        Document snap = issue.get("snapshot", Document.class);
        return "Certificate - " + safeName(snap == null ? null : snap.get("fullName")) + ".pdf";
    }

    /** routes {@code zipName(base)}. */
    public static String zipName(@Nullable String base) {
        String t = JsStrings.trim(UNSAFE_ZIP
                .matcher(JsValues.truthy(base) ? base : "Certificates")
                .replaceAll(" "));
        return t.substring(0, Math.min(80, t.length())) + ".zip";
    }
}
