package com.mallakhamb.modules.identity.application;

import com.mallakhamb.modules.identity.infrastructure.PasswordResetLog;
import com.mallakhamb.modules.notification.api.Notifications;
import com.mallakhamb.platform.audit.Corrections;
import com.mallakhamb.platform.config.AppProperties;
import com.mallakhamb.platform.error.ApiException;
import com.mallakhamb.platform.error.ErrorCode;
import com.mallakhamb.platform.json.JsStrings;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.mongo.MongooseCompat;
import com.mallakhamb.platform.mongo.fields.AdminFields;
import com.mallakhamb.platform.mongo.fields.CompetitionFields;
import com.mallakhamb.platform.mongo.fields.JudgeFields;
import com.mallakhamb.platform.mongo.fields.PasswordResetRequestFields;
import com.mallakhamb.platform.mongo.fields.TeamFields;
import com.mallakhamb.platform.text.LocaleCompare;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.Projections;
import com.mongodb.client.model.Sorts;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import org.bson.BsonRegularExpression;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.jspecify.annotations.Nullable;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Service;

/**
 * password-helpdesk.service.js: the Password Help Desk. A Super Admin, or an Admin for the accounts of the meets they
 * run, reads reset codes, makes a new one without email, sets a temporary password or corrects an email address. Who may
 * act on whom is decided here for every call (the admin's meets re-read from the database each time); every code shown,
 * new code, temporary password and email change is written to the Super Admin History.
 */
@Service
public class PasswordHelpdeskService {

    static final int REVEALS_PER_HOUR = 30;
    private static final long HOUR_MS = 60L * 60 * 1000;
    private static final long LIST_WINDOW_MS = 24 * HOUR_MS;
    private static final int LIST_LIMIT = 200;
    public static final List<String> ACCOUNT_TYPES = List.of("player", "coach", "judge", "admin");
    private static final List<String> EMAIL_TYPES = List.of("player", "coach", "judge");
    private static final List<String> SUPERADMIN_ROLES = List.of("superadmin", "super_admin");
    private static final Pattern ADDRESS = Pattern.compile("[^\\s@]+@[^\\s@]+\\.[^\\s@]+");

    /** {@code actorOf(req)}: who is at the desk. */
    public record Actor(String id, @Nullable String name, String type, boolean isSuperAdmin) {
        AccountsAdminService.Actor forAccounts() {
            return new AccountsAdminService.Actor(id, name, type);
        }

        Corrections.Actor forCorrections() {
            return new Corrections.Actor(id, name, type);
        }
    }

    /** The accounts an Admin may act on, by type. */
    private record Scope(Map<String, Set<String>> ids) {}

    private final MongoTemplate mongo;
    private final MongooseCompat compat;
    private final Clock clock;
    private final PasswordResetLog resetLog;
    private final PasswordResetService passwordResets;
    private final Corrections corrections;
    private final AccountsAdminService accounts;
    private final Notifications notifications;
    private final AppProperties.Features features;

    public PasswordHelpdeskService(
            MongoTemplate mongo,
            MongooseCompat compat,
            Clock clock,
            PasswordResetLog resetLog,
            PasswordResetService passwordResets,
            Corrections corrections,
            AccountsAdminService accounts,
            Notifications notifications,
            AppProperties properties) {
        this.mongo = mongo;
        this.compat = compat;
        this.clock = clock;
        this.resetLog = resetLog;
        this.passwordResets = passwordResets;
        this.corrections = corrections;
        this.accounts = accounts;
        this.notifications = notifications;
        this.features = properties.features();
    }

    public boolean enabled() {
        return features.passwordHelpdesk();
    }

    private static ApiException invalid(String message) {
        return ApiException.of(ErrorCode.VALIDATION_ERROR, message, Map.of());
    }

    private static boolean isOwnerRole(@Nullable Object role) {
        return SUPERADMIN_ROLES.contains(
                JsValues.truthy(role) ? JsValues.string(role).toLowerCase() : "");
    }

    private static @Nullable String str(@Nullable Object v) {
        return v == null ? null : String.valueOf(v);
    }

    private static String model(String type) {
        if (!ACCOUNT_TYPES.contains(type)) {
            throw invalid("Account type must be one of " + String.join(", ", ACCOUNT_TYPES));
        }
        return switch (type) {
            case "player" -> "Player";
            case "coach" -> "Coach";
            case "judge" -> "JudgeAccount";
            default -> "Admin";
        };
    }

    // ---- scope
    // ---------------------------------------------------------------------------------------------------------

    /** {@code scopeOf(actor)}: null for the Super Admin (everyone but the owner's account); built fresh per call. */
    private @Nullable Scope scopeOf(Actor actor) {
        if (actor.isSuperAdmin()) {
            return null;
        }
        Map<String, Set<String>> ids = new LinkedHashMap<>();
        for (String t : ACCOUNT_TYPES) {
            ids.put(t, new HashSet<>());
        }
        Scope empty = new Scope(ids);
        Document admin = mongo.getDb()
                .getCollection(AdminFields.COLLECTION)
                .find(Filters.eq("_id", new ObjectId(actor.id())))
                .projection(Projections.include(AdminFields.COMPETITIONS, "role", "isActive"))
                .first();
        if (admin == null || Boolean.FALSE.equals(admin.get("isActive"))) {
            return empty;
        }
        if (isOwnerRole(admin.get("role"))) {
            return null;
        }
        List<?> mine = admin.get(AdminFields.COMPETITIONS) instanceof List<?> l ? l : List.of();
        List<Document> meets = mongo.getDb()
                .getCollection(CompetitionFields.COLLECTION)
                .find(Filters.and(Filters.in("_id", mine), Filters.ne(CompetitionFields.IS_DELETED, true)))
                .projection(Projections.include(
                        CompetitionFields.REGISTERED_TEAMS_TEAM,
                        CompetitionFields.REGISTERED_TEAMS_COACH,
                        CompetitionFields.REGISTERED_TEAMS_PLAYERS_PLAYER))
                .into(new ArrayList<>());
        List<Object> meetIds = new ArrayList<>();
        List<Object> teamIds = new ArrayList<>();
        for (Document meet : meets) {
            meetIds.add(meet.get("_id"));
            for (Object r : meet.get(CompetitionFields.REGISTERED_TEAMS) instanceof List<?> l ? l : List.of()) {
                Document reg = (Document) r;
                if (reg.get("coach") != null) {
                    of(ids, "coach").add(str(reg.get("coach")));
                }
                if (reg.get("team") != null) {
                    teamIds.add(reg.get("team"));
                }
                for (Object p : reg.get("players") instanceof List<?> l ? l : List.of()) {
                    if (((Document) p).get("player") != null) {
                        of(ids, "player").add(str(((Document) p).get("player")));
                    }
                }
            }
        }
        if (!teamIds.isEmpty()) {
            for (Document t : mongo.getDb()
                    .getCollection(TeamFields.COLLECTION)
                    .find(Filters.in("_id", teamIds))
                    .projection(Projections.include("coach", "coCoaches"))
                    .into(new ArrayList<Document>())) {
                if (t.get("coach") != null) {
                    of(ids, "coach").add(str(t.get("coach")));
                }
                for (Object c : t.get("coCoaches") instanceof List<?> l ? l : List.of()) {
                    of(ids, "coach").add(str(c));
                }
            }
        }
        if (!meetIds.isEmpty()) {
            for (Document s : mongo.getDb()
                    .getCollection(JudgeFields.COLLECTION)
                    .find(Filters.and(
                            Filters.in(JudgeFields.COMPETITION, meetIds),
                            Filters.type(JudgeFields.JUDGE_ACCOUNT, org.bson.BsonType.OBJECT_ID)))
                    .projection(Projections.include(JudgeFields.JUDGE_ACCOUNT))
                    .into(new ArrayList<Document>())) {
                of(ids, "judge").add(str(s.get(JudgeFields.JUDGE_ACCOUNT)));
            }
        }
        return empty;
    }

    private static Set<String> of(Map<String, Set<String>> ids, String type) {
        return Objects.requireNonNull(ids.get(type));
    }

    private static Object idOf(Document d, String field) {
        return Objects.requireNonNull(d.get(field));
    }

    /** {@code inScope(scope, type, id, role)}. */
    private static boolean inScope(@Nullable Scope scope, String type, Object id, @Nullable Object role) {
        if (scope == null) {
            return !("admin".equals(type) && isOwnerRole(role));
        }
        Set<String> set = scope.ids().get(type);
        return set != null && set.contains(String.valueOf(id));
    }

    /** {@code _loadInScope(actor, type, id)}: an account the actor may act on, or a refusal. */
    private Document loadInScope(Actor actor, String type, String id) {
        if (!(id.length() == 24 && ObjectId.isValid(id))) {
            throw invalid("Invalid account id");
        }
        String modelName = model(type);
        Document doc = compat.findById(mongo.getDb(), modelName, new ObjectId(id), null);
        if (doc == null) {
            throw ApiException.of(ErrorCode.NOT_FOUND, "Account not found", Map.of());
        }
        if (!inScope(scopeOf(actor), type, idOf(doc, "_id"), doc.get("role"))) {
            throw ApiException.of(
                    ErrorCode.AUTHORIZATION_ERROR,
                    "admin".equals(type) && isOwnerRole(doc.get("role"))
                            ? "The Super Admin account is managed from its own profile"
                            : "This account is not in a competition you run",
                    Map.of());
        }
        return doc;
    }

    // ---- read
    // ------------------------------------------------------------------------------------------------------------

    /** {@code gmailStatus()}: the shared count and flag for the banner. */
    public Map<String, Object> gmailStatus() {
        return notifications.quotaStatus();
    }

    /** {@code updateEmailSettings(actor, { dailyLimit, reserve, reason })}: the Super Admin only; recorded in History. */
    public Map<String, Object> updateEmailSettings(
            Actor actor, @Nullable Object dailyLimit, @Nullable Object reserve, @Nullable Object reason) {
        if (!actor.isSuperAdmin()) {
            throw ApiException.of(
                    ErrorCode.AUTHORIZATION_ERROR, "Only the Super Admin can change the email limit", Map.of());
        }
        String why = Corrections.requireReason(reason);
        double limit = number(dailyLimit);
        double keep = number(reserve);
        if (!isInteger(limit) || limit < 1 || limit > 100000) {
            throw invalid("Daily limit must be a whole number from 1 to 100000");
        }
        if (!isInteger(keep) || keep < 0 || keep >= limit) {
            throw invalid("Reserve must be a whole number from 0 to less than the daily limit");
        }
        var before = notifications.updateEmailSettings((int) limit, (int) keep, actor.id());
        Map<String, Object> was = new LinkedHashMap<>();
        was.put("dailyLimit", before.dailyLimit());
        was.put("reserve", before.reserve());
        Map<String, Object> now = new LinkedHashMap<>();
        now.put("dailyLimit", (int) limit);
        now.put("reserve", (int) keep);
        corrections.record(
                actor.forCorrections(),
                "email",
                "main",
                "EMAIL_SETTINGS_UPDATED",
                "Email daily limit",
                why,
                was,
                now,
                List.of("dailyLimit", "reserve"),
                false,
                null,
                Map.of());
        return gmailStatus();
    }

    /** {@code Number(value)}. */
    private static double number(@Nullable Object v) {
        return v instanceof Number n
                ? n.doubleValue()
                : com.mallakhamb.kernel.number.JsNumber.numberOf(v == null ? "" : JsValues.string(v));
    }

    private static boolean isInteger(double d) {
        return !Double.isNaN(d) && !Double.isInfinite(d) && d == Math.rint(d);
    }

    /**
     * {@code list(actor)}: reset requests of the last 24 h the actor may see, newest first, with the code itself while it
     * is still valid. A code shown is audited (once per admin and code); an admin is shown {@value #REVEALS_PER_HOUR} new
     * codes an hour at most.
     */
    public Map<String, Object> list(Actor actor) {
        Date now = new Date(clock.millis());
        resetLog.sweepExpired(now);
        List<Document> rows = mongo.getDb()
                .getCollection(PasswordResetRequestFields.COLLECTION)
                .find(Filters.gte(PasswordResetRequestFields.REQUESTED_AT, new Date(now.getTime() - LIST_WINDOW_MS)))
                .sort(Sorts.descending(PasswordResetRequestFields.REQUESTED_AT))
                .limit(LIST_LIMIT)
                .into(new ArrayList<>());
        Scope scope = scopeOf(actor);
        List<Document> visible = rows.stream()
                .filter(r -> inScope(
                        scope,
                        r.getString(PasswordResetRequestFields.ACCOUNT_TYPE),
                        idOf(r, PasswordResetRequestFields.ACCOUNT),
                        r.get(PasswordResetRequestFields.ACCOUNT_ROLE)))
                .toList();

        int revealsLeft = REVEALS_PER_HOUR - revealsInLastHour(actor, now);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Document row : visible) {
            String code = resetLog.readCode(row, now);
            boolean seen = row.get(PasswordResetRequestFields.REVEALED_BY) instanceof List<?> l
                    && l.stream().anyMatch(r -> Objects.equals(str(((Document) r).get("admin")), actor.id()));
            String shown = null;
            String hiddenReason = null;
            if (code != null) {
                if (seen) {
                    shown = code;
                } else if (revealsLeft > 0 && recordReveal(actor, row, now)) {
                    revealsLeft -= 1;
                    shown = code;
                } else {
                    hiddenReason = "limit";
                }
            }
            out.add(view(row, now, shown, hiddenReason));
        }
        Map<String, Object> reveal = new LinkedHashMap<>();
        reveal.put("perHour", REVEALS_PER_HOUR);
        reveal.put("left", Math.max(revealsLeft, 0));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("gmail", gmailStatus());
        result.put("revealLimit", reveal);
        result.put("requests", out);
        return result;
    }

    private Map<String, Object> view(Document row, Date now, @Nullable String code, @Nullable String hiddenReason) {
        boolean expired = !row.getDate(PasswordResetRequestFields.EXPIRES_AT).after(now);
        Object closed = row.get(PasswordResetRequestFields.CLOSED_REASON);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("_id", str(row.get("_id")));
        put(out, "kind", row, PasswordResetRequestFields.KIND);
        put(out, "accountType", row, PasswordResetRequestFields.ACCOUNT_TYPE);
        out.put("accountId", str(row.get(PasswordResetRequestFields.ACCOUNT)));
        put(out, "name", row, PasswordResetRequestFields.NAME);
        put(out, "login", row, PasswordResetRequestFields.LOGIN);
        put(out, "sentTo", row, PasswordResetRequestFields.SENT_TO);
        put(out, "requestedAt", row, PasswordResetRequestFields.REQUESTED_AT);
        put(out, "expiresAt", row, PasswordResetRequestFields.EXPIRES_AT);
        put(out, "delivery", row, PasswordResetRequestFields.DELIVERY);
        put(out, "source", row, PasswordResetRequestFields.SOURCE);
        out.put("state", JsValues.truthy(closed) ? closed : expired ? "expired" : "open");
        out.put("code", code);
        out.put("codeHidden", hiddenReason);
        List<Map<String, Object>> who = new ArrayList<>();
        for (Object r : row.get(PasswordResetRequestFields.REVEALED_BY) instanceof List<?> l ? l : List.of()) {
            Document d = (Document) r;
            Map<String, Object> w = new LinkedHashMap<>();
            put(w, "name", d, "name");
            put(w, "at", d, "at");
            who.add(w);
        }
        out.put("revealedBy", who);
        return out;
    }

    /** A JS property read: absent stays absent (JSON leaves it out). */
    private static void put(Map<String, Object> out, String key, Document from, String field) {
        if (from.containsKey(field)) {
            out.put(key, from.get(field));
        }
    }

    private int revealsInLastHour(Actor actor, Date now) {
        Date since = new Date(now.getTime() - HOUR_MS);
        return (int) mongo.getDb()
                .getCollection(PasswordResetRequestFields.COLLECTION)
                .countDocuments(Filters.elemMatch(
                        PasswordResetRequestFields.REVEALED_BY,
                        Filters.and(Filters.eq("admin", new ObjectId(actor.id())), Filters.gte("at", since))));
    }

    /**
     * {@code _recordReveal}: note that this admin was shown this code, once; guarded on the admin not being in
     * {@code revealedBy} yet, so two refreshes at once record one showing. True: the code may be shown.
     */
    private boolean recordReveal(Actor actor, Document row, Date now) {
        Map<String, Object> pushed = new LinkedHashMap<>();
        pushed.put("admin", new ObjectId(actor.id()));
        pushed.put("name", actor.name());
        pushed.put("at", now);
        Map<String, Object> filter = new LinkedHashMap<>();
        filter.put("_id", row.get("_id"));
        filter.put(PasswordResetRequestFields.REVEALED_BY_ADMIN, Map.of("$ne", new ObjectId(actor.id())));
        long modified = compat.updateOne(
                        mongo.getDb(),
                        "PasswordResetRequest",
                        filter,
                        Map.of("$push", Map.of(PasswordResetRequestFields.REVEALED_BY, pushed)),
                        false)
                .getModifiedCount();
        if (modified == 0) {
            return true; // a parallel refresh recorded this showing
        }
        Map<String, Object> extra = new LinkedHashMap<>();
        extra.put("requestId", str(row.get("_id")));
        extra.put("kind", row.get(PasswordResetRequestFields.KIND));
        extra.put("login", row.get(PasswordResetRequestFields.LOGIN));
        extra.put("delivery", row.get(PasswordResetRequestFields.DELIVERY));
        corrections.record(
                actor.forCorrections(),
                row.getString(PasswordResetRequestFields.ACCOUNT_TYPE),
                idOf(row, PasswordResetRequestFields.ACCOUNT),
                "RESET_CODE_SHOWN",
                row.getString(PasswordResetRequestFields.NAME),
                null,
                null,
                extra);
        return true;
    }

    private static BsonRegularExpression rx(String pattern) {
        return new BsonRegularExpression(pattern, "i");
    }

    /** {@code search(actor, { q, type })}: accounts in scope by name, email or Player ID. */
    public List<Map<String, Object>> search(Actor actor, @Nullable Object q, @Nullable Object typeParam) {
        String text = JsStrings.trim(JsValues.truthy(q) ? JsValues.string(q) : "");
        if (text.length() < 2) {
            throw invalid("Type at least two characters");
        }
        Scope scope = scopeOf(actor);
        BsonRegularExpression any = rx(AccountsAdminService.escapeRx(text.substring(0, Math.min(text.length(), 60))));
        List<BsonRegularExpression> parts = new ArrayList<>();
        for (String p : text.split("[\\s\\u00a0\\ufeff\\u1680\\u2000-\\u200a\\u2028\\u2029\\u202f\\u205f\\u3000]+")) {
            if (!p.isEmpty() && parts.size() < 2) {
                parts.add(rx("^" + AccountsAdminService.escapeRx(p)));
            }
        }
        List<Map<String, Object>> nameOr = new ArrayList<>();
        if (parts.size() == 2) {
            Map<String, Object> both = new LinkedHashMap<>();
            both.put("firstName", parts.get(0));
            both.put("lastName", parts.get(1));
            nameOr.add(both);
        }
        nameOr.add(Map.of("firstName", any));
        nameOr.add(Map.of("lastName", any));
        List<String> types = new ArrayList<>();
        for (String t : JsValues.truthy(typeParam) ? List.of(JsValues.string(typeParam)) : ACCOUNT_TYPES) {
            if (scope == null || !t.equals("admin")) {
                types.add(t);
            }
        }
        List<Map<String, Object>> results = new ArrayList<>();
        for (String t : types) {
            String modelName = model(t);
            List<Map<String, Object>> or = new ArrayList<>();
            if (t.equals("admin")) {
                or.add(Map.of("name", any));
                or.add(Map.of("email", any));
            } else {
                or.addAll(nameOr);
                or.add(Map.of("email", any));
                if (t.equals("player")) {
                    or.add(Map.of("loginId", any));
                }
            }
            Map<String, Object> filter = new LinkedHashMap<>();
            filter.put("$or", or);
            if (scope != null) {
                filter.put(
                        "_id",
                        Map.of(
                                "$in",
                                of(scope.ids(), t).stream().map(ObjectId::new).toList()));
            }
            if (t.equals("admin")) {
                filter.put("role", Map.of("$nin", SUPERADMIN_ROLES));
            }
            for (Document r : compat.find(mongo.getDb(), modelName, filter, null, null, 0, 25)) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("_id", str(r.get("_id")));
                row.put("type", t);
                row.put("name", PasswordResetLog.nameOf(r));
                row.put("login", PasswordResetLog.loginOf(r, t));
                row.put("email", JsValues.truthy(r.get("email")) ? r.get("email") : null);
                row.put(
                        "emailType",
                        t.equals("player")
                                ? (JsValues.truthy(r.get("emailType")) ? r.get("emailType") : "self")
                                : null);
                row.put("isActive", !Boolean.FALSE.equals(r.get("isActive")));
                results.add(row);
            }
        }
        results.sort((a, b) -> LocaleCompare.compare(JsValues.string(a.get("name")), JsValues.string(b.get("name"))));
        return results.size() > 60 ? results.subList(0, 60) : results;
    }

    // ---- write
    // -----------------------------------------------------------------------------------------------------------

    /** {@code issueCode(actor, type, id)}: a fresh reset code, shown here and not emailed; the old one stops working. */
    public Map<String, Object> issueCode(Actor actor, String type, String id) {
        Document doc = loadInScope(actor, type, id);
        PasswordResetService.Issued issued =
                passwordResets.issueCode(doc, type, false, new PasswordResetLog.IssuedBy(actor.id(), actor.name()));
        Map<String, Object> extra = new LinkedHashMap<>();
        extra.put("requestId", issued.requestId());
        extra.put("login", PasswordResetLog.loginOf(doc, type));
        corrections.record(
                actor.forCorrections(),
                type,
                idOf(doc, "_id"),
                "RESET_CODE_ISSUED",
                PasswordResetLog.nameOf(doc),
                null,
                null,
                extra);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("code", issued.code());
        out.put("expiresAt", issued.expiresAt());
        out.put("login", PasswordResetLog.loginOf(doc, type));
        out.put("name", PasswordResetLog.nameOf(doc));
        out.put("requestId", issued.requestId());
        return out;
    }

    /** {@code temporaryPassword(actor, type, id, { reason })}: shown once; signs the account out everywhere. */
    public Map<String, Object> temporaryPassword(Actor actor, String type, String id, @Nullable Object reason) {
        Document doc = loadInScope(actor, type, id);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("reason", reason);
        Map<String, Object> result =
                accounts.resetPassword(actor.forAccounts(), type, String.valueOf(doc.get("_id")), body);
        if (JsValues.truthy(doc.get("email"))) {
            notifications.passwordChanged(doc);
        }
        Map<String, Object> out = new LinkedHashMap<>(result);
        out.put("name", PasswordResetLog.nameOf(doc));
        return out;
    }

    /** {@code changeEmail(actor, type, id, { email, emailType, reason })}: signs the account out and tells the old address. */
    public Map<String, Object> changeEmail(
            Actor actor,
            String type,
            String id,
            @Nullable Object email,
            @Nullable Object emailType,
            @Nullable Object reason) {
        if (!EMAIL_TYPES.contains(type)) {
            throw ApiException.of(
                    ErrorCode.BUSINESS_RULE_VIOLATION,
                    "Only a coach, player or judge email can be changed here",
                    Map.of());
        }
        Document doc = loadInScope(actor, type, id);
        Object address = RegistrationService.normalizeEmail(JsValues.truthy(email) ? email : "");
        if (!(address instanceof String a) || !ADDRESS.matcher(a).matches()) {
            throw invalid("Enter a valid email address");
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("email", address);
        payload.put("reason", reason);
        if (type.equals("player")) {
            Object kind = JsValues.truthy(emailType)
                    ? emailType
                    : "guardian".equals(doc.get("emailType")) ? "guardian" : "self";
            if (!"self".equals(kind) && !"guardian".equals(kind)) {
                throw invalid("emailType must be self or guardian");
            }
            if (!Objects.equals(kind, JsValues.truthy(doc.get("emailType")) ? doc.get("emailType") : "self")) {
                payload.put("emailType", kind);
            }
        }
        if (address.equals(doc.get("email")) && !payload.containsKey("emailType")) {
            throw invalid("That is already the email on this account");
        }
        Object old = doc.get("email");
        Map<String, Object> view = accounts.update(actor.forAccounts(), type, String.valueOf(doc.get("_id")), payload);
        accounts.signOut(idOf(doc, "_id"));
        if (old != null && JsValues.truthy(old) && !old.equals(address)) {
            notifications.emailChanged(JsValues.string(old), PasswordResetLog.nameOf(doc), address);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("_id", str(doc.get("_id")));
        out.put("type", type);
        out.put("name", view.get("name"));
        out.put("email", view.get("email"));
        out.put("login", JsValues.truthy(view.get("loginId")) ? view.get("loginId") : view.get("email"));
        out.put("signedOut", true);
        return out;
    }
}
