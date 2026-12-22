package com.mallakhamb.modules.identity.application;

import com.mallakhamb.engines.eligibility.Eligibility;
import com.mallakhamb.engines.js.Js;
import com.mallakhamb.engines.rulebook.RulebookRegistry;
import com.mallakhamb.modules.identity.domain.BcryptJs;
import com.mallakhamb.modules.identity.infrastructure.RefreshTokens;
import com.mallakhamb.platform.audit.Corrections;
import com.mallakhamb.platform.error.ApiException;
import com.mallakhamb.platform.error.ErrorCode;
import com.mallakhamb.platform.json.JsStrings;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.mongo.MongooseCompat;
import com.mallakhamb.platform.random.RandomInts;
import com.mallakhamb.platform.security.auth.SessionRevocations;
import java.text.Collator;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import org.bson.BsonRegularExpression;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Service;

/**
 * The owner corrects any account (accounts-admin.service.js): search, the edit drawer's view, field edits through the
 * document's own {@code set} + {@code save} (validators and hooks as for the person themself), a temporary password,
 * sign-out everywhere, deactivate/reactivate. Every write takes a reason and is a correction. Held to
 * {@code contract/accounts.json} (K78).
 *
 * <p>A player's squad entries carry the age check of the eligibility engine (Stage 3): while it is not ported, a
 * player who has any entry is refused (500) rather than shown without the check; a player with none is answered as
 * Node answers.
 */
@Service
public class AccountsAdminService {

    private static final Logger log = LoggerFactory.getLogger(AccountsAdminService.class);

    static final List<String> TYPES = List.of("player", "coach", "judge", "admin");

    /** EDITABLE: what the owner may change, per type. */
    static final Map<String, List<String>> EDITABLE = Map.of(
            "player",
                    List.of(
                            "firstName",
                            "lastName",
                            "dateOfBirth",
                            "gender",
                            "email",
                            "emailType",
                            "guardian",
                            "phone"),
            "coach", List.of("firstName", "lastName", "email", "phone"),
            "judge", List.of("firstName", "lastName", "email", "phone"),
            "admin", List.of("name", "email"));

    static final Map<String, String> MODEL =
            Map.of("player", "Player", "coach", "Coach", "judge", "JudgeAccount", "admin", "Admin");

    static String modelOf(String type) {
        return Objects.requireNonNull(MODEL.get(type), type);
    }

    static List<String> editable(String type) {
        return Objects.requireNonNull(EDITABLE.get(type), type);
    }

    /** correction.service.js MIN_REASON. */
    static final int MIN_REASON = 5;

    /** The models' own pre-save hash cost (genSalt(12)). */
    static final int HOOK_ROUNDS = 12;

    /** Who acts: {@code actorOf(req)}, the super admin's id and name. */
    public record Actor(
            String id, @Nullable String name, @Nullable String type) {
        public Actor(String id, @Nullable String name) {
            this(id, name, null);
        }
    }

    private final MongoTemplate mongo;
    private final MongooseCompat compat;
    private final Corrections corrections;
    private final SuperAdminService superAdmin;
    private final RegistrationService registrations;
    private final RefreshTokens refreshTokens;
    private final SessionRevocations revocations;
    private final RulebookRegistry rulebooks;
    private final Clock clock;

    public AccountsAdminService(
            MongoTemplate mongo,
            MongooseCompat compat,
            Corrections corrections,
            SuperAdminService superAdmin,
            RegistrationService registrations,
            RefreshTokens refreshTokens,
            SessionRevocations revocations,
            RulebookRegistry rulebooks,
            Clock clock) {
        this.mongo = mongo;
        this.compat = compat;
        this.corrections = corrections;
        // bootstrap.js: a player's, coach's or judge's edit undone from History through update (undoFields)
        for (String type : List.of("player", "coach", "judge")) {
            corrections.registerUndo(type, (actor, id, values, reason) -> {
                Map<String, Object> payload = new LinkedHashMap<>(values);
                payload.put("reason", reason);
                return update(new Actor(JsValues.string(actor.id()), actor.name()), type, id, payload);
            });
        }
        this.superAdmin = superAdmin;
        this.registrations = registrations;
        this.refreshTokens = refreshTokens;
        this.revocations = revocations;
        this.rulebooks = rulebooks;
        this.clock = clock;
    }

    private static ApiException invalid(String message) {
        return ApiException.of(ErrorCode.VALIDATION_ERROR, message, Map.of());
    }

    private static ApiException rule(String message) {
        return ApiException.of(ErrorCode.BUSINESS_RULE_VIOLATION, message, Map.of());
    }

    static String type(@Nullable Object type) {
        if (!(type instanceof String t) || !TYPES.contains(t)) {
            throw invalid("Account type must be one of " + String.join(", ", TYPES));
        }
        return t;
    }

    /** {@code nameOf(doc)}. */
    static String nameOf(@Nullable Map<String, Object> doc) {
        if (doc == null) {
            return "Account";
        }
        if (JsValues.truthy(doc.get("name"))) {
            return JsValues.string(doc.get("name"));
        }
        List<String> parts = new ArrayList<>();
        for (String k : List.of("firstName", "lastName")) {
            if (JsValues.truthy(doc.get(k))) {
                parts.add(JsValues.string(doc.get(k)));
            }
        }
        return parts.isEmpty() ? "Account" : String.join(" ", parts);
    }

    /** {@code temporaryPassword()}: ten readable characters, at least one upper-case letter and one digit. */
    static String temporaryPassword() {
        String letters = "abcdefghjkmnpqrstuvwxyz";
        String upper = "ABCDEFGHJKMNPQRSTUVWXYZ";
        String digits = "23456789";
        String all = letters + upper + digits;
        char[] chars = new char[10];
        chars[0] = upper.charAt(RandomInts.randomInt(upper.length()));
        chars[1] = digits.charAt(RandomInts.randomInt(digits.length()));
        for (int i = 2; i < 10; i++) {
            chars[i] = all.charAt(RandomInts.randomInt(all.length()));
        }
        for (int i = chars.length - 1; i > 0; i--) {
            int j = RandomInts.randomInt(i + 1);
            char t = chars[i];
            chars[i] = chars[j];
            chars[j] = t;
        }
        return new String(chars);
    }

    /** {@code _load(type, id)}: {@code Model.findById(id)} (hydrated, the default projection), or 404. */
    private Document load(String type, String id) {
        if (!(id.length() == 24 && ObjectId.isValid(id))) {
            throw invalid("Invalid account id");
        }
        Document doc = compat.findById(mongo.getDb(), modelOf(type), new ObjectId(id), null);
        if (doc == null) {
            String what =
                    type.equals("judge") ? "Judge account" : Character.toUpperCase(type.charAt(0)) + type.substring(1);
            throw ApiException.of(ErrorCode.NOT_FOUND, what + " not found", Map.of());
        }
        return doc;
    }

    /** {@code view(type, doc)}: what the edit drawer shows; never a password or code. */
    static Map<String, Object> view(String type, Map<String, Object> o) {
        Map<String, Object> base = new LinkedHashMap<>();
        base.put("_id", o.get("_id"));
        base.put("type", type);
        base.put("name", nameOf(o));
        base.put("email", or(o.get("email")));
        base.put("phone", or(o.get("phone")));
        base.put("isActive", !Boolean.FALSE.equals(o.get("isActive")));
        base.put("createdAt", or(o.get("createdAt")));
        if (type.equals("player")) {
            putIfPresent(base, "firstName", o);
            putIfPresent(base, "lastName", o);
            base.put("loginId", or(o.get("loginId")));
            base.put("emailType", JsValues.truthy(o.get("emailType")) ? o.get("emailType") : "self");
            base.put("guardian", or(o.get("guardian")));
            base.put("dateOfBirth", or(o.get("dateOfBirth")));
            base.put("gender", or(o.get("gender")));
        } else if (type.equals("admin")) {
            putIfPresent(base, "role", o);
        } else {
            putIfPresent(base, "firstName", o);
            putIfPresent(base, "lastName", o);
        }
        return base;
    }

    private static @Nullable Object or(@Nullable Object v) {
        return JsValues.truthy(v) ? v : null;
    }

    private static void putIfPresent(Map<String, Object> out, String key, Map<String, Object> from) {
        if (from.containsKey(key)) {
            out.put(key, from.get(key));
        }
    }

    /** {@code escapeRx(s)}. */
    static String escapeRx(String s) {
        return s.replaceAll("[.*+?^${}()|\\[\\]\\\\]", "\\\\$0");
    }

    private static BsonRegularExpression rx(String pattern) {
        return new BsonRegularExpression(pattern, "i");
    }

    private static Map<String, Object> eq(String key, Object value) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put(key, value);
        return m;
    }

    /** {@code search({ q, type })}: by name, email or Player ID; 25 per type, by name, 60 in all. */
    public List<Map<String, Object>> search(@Nullable Object q, @Nullable Object typeParam) {
        String text = JsStrings.trim(JsValues.truthy(q) ? JsValues.string(q) : "");
        if (text.length() < 2) {
            throw invalid("Type at least two characters");
        }
        BsonRegularExpression any = rx(escapeRx(text.length() > 60 ? text.substring(0, 60) : text));
        List<BsonRegularExpression> parts = new ArrayList<>();
        for (String p : text.split("[\\s\\u00a0\\ufeff\\u1680\\u2000-\\u200a\\u2028\\u2029\\u202f\\u205f\\u3000]+")) {
            if (!p.isEmpty() && parts.size() < 2) {
                parts.add(rx("^" + escapeRx(p)));
            }
        }
        List<Map<String, Object>> nameOr = new ArrayList<>();
        if (parts.size() == 2) {
            Map<String, Object> both = eq("firstName", parts.get(0));
            both.put("lastName", parts.get(1));
            nameOr.add(both);
        }
        nameOr.add(eq("firstName", any));
        nameOr.add(eq("lastName", any));
        List<String> types = JsValues.truthy(typeParam) ? List.of(type(typeParam)) : TYPES;
        List<Map<String, Object>> results = new ArrayList<>();
        for (String t : types) {
            List<Map<String, Object>> or = new ArrayList<>();
            if (t.equals("admin")) {
                or.add(eq("name", any));
                or.add(eq("email", any));
            } else {
                or.addAll(nameOr);
                or.add(eq("email", any));
                if (t.equals("player")) {
                    or.add(eq("loginId", any));
                }
            }
            List<Document> rows = compat.find(mongo.getDb(), modelOf(t), Map.of("$or", or), null);
            for (Document r : rows.subList(0, Math.min(25, rows.size()))) {
                results.add(view(t, r));
            }
        }
        Collator collator = Collator.getInstance(Locale.ROOT);
        results.sort((a, b) -> collator.compare(JsValues.string(a.get("name")), JsValues.string(b.get("name"))));
        return results.size() > 60 ? results.subList(0, 60) : results;
    }

    /** {@code get(type, id)}: the view, a player's squad entries with it. */
    public Map<String, Object> get(String type, String id) {
        Document doc = load(type, id);
        Map<String, Object> out = view(type, compat.hydratedSelected(modelOf(type), doc));
        if (type.equals("player")) {
            out.put("entries", entries(doc));
        }
        return out;
    }

    /** accounts-admin.service.js {@code idOf(v)}: {@code v._id} or {@code v} as a string, or null. */
    private static @Nullable String idOf(@Nullable Object v) {
        Object id = v instanceof Map<?, ?> m ? m.get("_id") : null;
        if (JsValues.truthy(id)) {
            return Js.string(id);
        }
        return JsValues.truthy(v) ? Js.string(v) : null;
    }

    /**
     * {@code _entries(player)}: every squad entry of the player, with whether the age rule (the eligibility engine,
     * through the competition's rulebook edition) still allows it, a bracket the meet runs that it would allow, and
     * whether the entry is already scored.
     */
    private List<Map<String, Object>> entries(Map<String, Object> player) {
        Map<String, Object> q = new LinkedHashMap<>();
        q.put("registeredTeams.players.player", player.get("_id"));
        q.put("isDeleted", Map.of("$ne", true));
        List<Map<String, Object>> out = new ArrayList<>();
        String playerId = Js.string(player.get("_id"));
        for (Document meet : compat.find(
                mongo.getDb(),
                "Competition",
                q,
                "name level startDate endDate ageGroups customAgeGroups registeredTeams.team registeredTeams.players")) {
            Object teams = meet.get("registeredTeams");
            for (Object reg : teams instanceof List<?> l ? l : List.of()) {
                Object players = Js.get(reg, "players");
                Object entry = null;
                for (Object p : players instanceof List<?> pl ? pl : List.of()) {
                    if (playerId.equals(idOf(Js.get(p, "player")))) {
                        entry = p;
                        break;
                    }
                }
                if (entry == null) {
                    continue;
                }
                Object gender = Js.get(entry, "gender");
                Object ageGroup = Js.get(entry, "ageGroup");
                Map<String, Object> args = new LinkedHashMap<>();
                args.put("dateOfBirth", player.containsKey("dateOfBirth") ? player.get("dateOfBirth") : Js.UNDEFINED);
                args.put("gender", gender);
                args.put("ageGroup", ageGroup);
                args.put("competition", meet);
                // age-eligibility.util reads cop-rules, the current edition, whatever the meet
                Map<String, Object> check = Eligibility.checkAgeGroup(rulebooks.current(), args, utcYear());
                boolean ok = Boolean.TRUE.equals(check.get("ok"));
                Object suggestion = null;
                if (!ok) {
                    List<Object> offered = new ArrayList<>();
                    Object groups = meet.get("ageGroups");
                    for (Object g : groups instanceof List<?> gl ? gl : List.of()) {
                        if (Js.strictEquals(Js.get(g, "gender"), gender)) {
                            offered.add(Js.get(g, "ageGroup"));
                        }
                    }
                    for (Object g : (List<?>) java.util.Objects.requireNonNull(check.get("eligible"))) {
                        if (Js.includes(offered, g)) {
                            suggestion = g;
                            break;
                        }
                    }
                }
                Map<String, Object> scoredQ = new LinkedHashMap<>();
                scoredQ.put("competition", meet.get("_id"));
                scoredQ.put("playerScores.playerId", player.get("_id"));
                boolean scored = mongo.getDb()
                                .getCollection("scores")
                                .find(new Document(scoredQ))
                                .limit(1)
                                .first()
                        != null;
                Map<String, Object> competition = new LinkedHashMap<>();
                competition.put("_id", meet.get("_id"));
                competition.put("name", meet.get("name"));
                competition.put("level", meet.get("level"));
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("competition", competition);
                row.put("team", idOf(Js.get(reg, "team")));
                row.put("gender", gender);
                row.put("ageGroup", ageGroup);
                row.put("ageOk", ok);
                row.put("age", check.get("age"));
                row.put("suggestion", suggestion);
                row.put("scored", scored);
                out.add(row);
            }
        }
        return out;
    }

    private double utcYear() {
        return java.time.Instant.ofEpochMilli(clock.millis())
                .atZone(java.time.ZoneOffset.UTC)
                .getYear();
    }

    /**
     * {@code _fixAgeGroups(actor, player, entries, reason)}: each entry the new date of birth (or gender) no longer
     * allows, not yet scored, moved to the suggested bracket; each move a correction. The moves, as made.
     */
    private List<Object> fixAgeGroups(
            Actor actor, Map<String, Object> player, List<Map<String, Object>> entries, String reason) {
        List<Object> moved = new ArrayList<>();
        for (Map<String, Object> e : entries) {
            if (Boolean.TRUE.equals(e.get("ageOk"))
                    || !JsValues.truthy(e.get("suggestion"))
                    || Boolean.TRUE.equals(e.get("scored"))) {
                continue;
            }
            Map<?, ?> competition = (Map<?, ?>) java.util.Objects.requireNonNull(e.get("competition"));
            if (!updatePlayerInRegistration(
                    competition.get("_id"), e.get("team"), player.get("_id"), e.get("suggestion"))) {
                continue;
            }
            Map<String, Object> move = new LinkedHashMap<>();
            move.put("competition", competition.get("name"));
            move.put("from", e.get("ageGroup"));
            move.put("to", e.get("suggestion"));
            moved.add(move);
            corrections.record(
                    new Corrections.Actor(actor.id(), actor.name(), actor.type()),
                    "entry",
                    java.util.Objects.requireNonNull(player.get("_id")),
                    "ENTRY_PLAYER_UPDATED",
                    nameOf(player),
                    reason + " (age group after date-of-birth fix: "
                            + Eligibility.ageGroupLabel(e.get("ageGroup"), List.of()) + " → "
                            + Eligibility.ageGroupLabel(e.get("suggestion"), List.of()) + ")",
                    Map.of("ageGroup", java.util.Objects.requireNonNull(e.get("ageGroup"))),
                    Map.of("ageGroup", java.util.Objects.requireNonNull(e.get("suggestion"))),
                    null,
                    false,
                    competition.get("_id"),
                    Map.of());
        }
        return moved;
    }

    /**
     * competition.repository.js {@code updatePlayerInRegistration(competitionId, teamId, playerId, { ageGroup })}:
     * that team's entry for the player, by array filters; Mongoose's timestamps add {@code updatedAt}.
     */
    private boolean updatePlayerInRegistration(
            @Nullable Object competitionId,
            @Nullable Object teamId,
            @Nullable Object playerId,
            @Nullable Object ageGroup) {
        ObjectId team = new ObjectId(Js.string(teamId));
        ObjectId player = new ObjectId(Js.string(playerId));
        Document filter = new Document("_id", competitionId)
                .append("isDeleted", new Document("$ne", true))
                .append("registeredTeams.team", team)
                .append("registeredTeams.players.player", player);
        Document set = new Document("registeredTeams.$[registration].players.$[entry].ageGroup", ageGroup)
                .append("updatedAt", new java.util.Date(clock.millis()));
        com.mongodb.client.model.UpdateOptions options = new com.mongodb.client.model.UpdateOptions()
                .arrayFilters(List.of(new Document("registration.team", team), new Document("entry.player", player)));
        return mongo.getDb()
                        .getCollection("competitions")
                        .updateOne(filter, new Document("$set", set), options)
                        .getMatchedCount()
                > 0;
    }

    /**
     * {@code update(actor, type, id, payload)}: a reason; an admin through {@code updateAdmin}; anyone else through
     * {@code doc.set} + {@code save} (a player's {@code regenerateLoginId} issues a new Player ID).
     */
    public Map<String, Object> update(Actor actor, String type, String id, Map<String, Object> payload) {
        String reason = Corrections.requireReason(payload.get("reason"));
        if (type.equals("admin")) {
            Document before = load("admin", id);
            Map<String, Object> body = new LinkedHashMap<>();
            for (String f : editable("admin")) {
                if (payload.containsKey(f)) {
                    body.put(f, payload.get(f));
                }
            }
            body.put("reason", reason);
            superAdmin.updateAdmin(id, body, actor.id());
            return get("admin", JsValues.string(before.get("_id")));
        }
        Document doc = load(type, id);
        String model = modelOf(type);
        Map<String, Object> before = compat.hydratedSelected(model, doc);
        List<String> fields = new ArrayList<>();
        for (String f : editable(type)) {
            if (payload.containsKey(f)) {
                fields.add(f);
            }
        }
        Map<String, Object> updates = new LinkedHashMap<>();
        for (String field : fields) {
            Object value = payload.get(field);
            if (field.equals("email")) {
                value = JsValues.truthy(value) ? RegistrationService.normalizeEmail(value) : MongooseCompat.UNSET;
            }
            if (field.equals("dateOfBirth")) {
                double t = jsTime(value);
                if (Double.isNaN(t)) {
                    throw invalid("Date of birth is not a valid date");
                }
                value = new Date((long) t);
            }
            if (field.equals("guardian") && value instanceof Map<?, ?> g) {
                Map<String, Object> guardian = new LinkedHashMap<>();
                guardian.put("name", g.get("name"));
                guardian.put(
                        "email",
                        JsValues.truthy(g.get("email")) ? RegistrationService.normalizeEmail(g.get("email")) : null);
                guardian.put("phone", g.get("phone"));
                value = guardian;
            }
            if (value instanceof String s) {
                value = JsStrings.trim(s);
            }
            updates.put(field, value);
        }
        boolean regenerate = JsValues.truthy(payload.get("regenerateLoginId"));
        if (regenerate && !type.equals("player")) {
            throw invalid("Only players have a Player ID");
        }
        if (fields.isEmpty() && !regenerate) {
            throw invalid("Nothing to change");
        }
        if (type.equals("player") && regenerate) {
            updates.put("loginId", MongooseCompat.UNSET);
        }
        Map<String, Object> after;
        try {
            after = compat.setAndSave(mongo.getDb(), model, doc, null, updates, pre -> preValidate(type, pre), set -> {
                if (set.get("password") instanceof String pw) {
                    set.put("password", BcryptJs.hash(pw, HOOK_ROUNDS));
                }
            });
        } catch (MongooseCompat.ValidationFailed e) {
            throw invalid(String.valueOf(e.getMessage()));
        } catch (com.mongodb.MongoWriteException e) {
            if (e.getError().getCode() == 11000) {
                throw ApiException.of(
                        ErrorCode.CONFLICT, "That email or Player ID is already used by another account", Map.of());
            }
            throw e;
        }
        List<String> changed = new ArrayList<>(fields);
        if (regenerate) {
            changed.add("loginId");
        }
        corrections.record(
                new Corrections.Actor(actor.id(), actor.name(), actor.type()),
                type,
                id,
                type.toUpperCase(Locale.ROOT) + "_UPDATED",
                nameOf(after),
                reason,
                before,
                after,
                changed,
                !regenerate,
                null,
                Map.of());
        Map<String, Object> out = view(type, after);
        if (type.equals("player")) {
            List<Map<String, Object>> entries = entries(after);
            out.put("entries", entries);
            if (JsValues.truthy(payload.get("fixAgeGroups"))) {
                List<Object> moved = fixAgeGroups(actor, after, entries, reason);
                out.put("moved", moved);
                if (!moved.isEmpty()) {
                    out.put("entries", entries(after));
                }
            }
        }
        return out;
    }

    /** Player.js {@code pre('validate')}: no email for {@code none}; a Player ID when there is none. */
    private void preValidate(String type, Map<String, Object> doc) {
        if (!type.equals("player")) {
            return;
        }
        if ("none".equals(doc.get("emailType"))) {
            doc.remove("email");
        }
        if (JsValues.truthy(doc.get("loginId")) || !JsValues.truthy(doc.get("dateOfBirth"))) {
            return;
        }
        String loginId = registrations.nextLoginId(doc);
        if (loginId != null) {
            doc.put("loginId", loginId);
        }
    }

    /** {@code new Date(value).getTime()}. */
    private static double jsTime(@Nullable Object value) {
        if (value == null) {
            return 0;
        }
        if (value instanceof Number n) {
            return n.doubleValue();
        }
        if (value instanceof Date d) {
            return d.getTime();
        }
        if (value instanceof String s) {
            try {
                return com.mallakhamb.kernel.time.JsDate.parse(s, java.time.ZoneId.systemDefault());
            } catch (com.mallakhamb.kernel.time.JsDate.UnsupportedDateFormatException e) {
                return Double.NaN;
            }
        }
        return Double.NaN;
    }

    /** {@code _signOut(id)}: every refresh token revoked, the logout recorded. */
    void signOut(Object id) {
        refreshTokens.revokeAllForUser(JsValues.string(id));
        revocations.recordLogout(JsValues.string(id));
    }

    /** {@code resetPassword(actor, type, id, { reason })}: a temporary password shown once; signed out everywhere. */
    public Map<String, Object> resetPassword(Actor actor, String type, String id, Map<String, Object> body) {
        String why = Corrections.requireReason(body.get("reason"));
        Document doc = load(type, id);
        if (type.equals("admin")
                && "superadmin".equals(doc.get("role"))
                && !JsValues.string(doc.get("_id")).equals(actor.id())) {
            throw rule("The Super Admin password is changed from your own profile");
        }
        String password = temporaryPassword();
        Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("password", password);
        changes.put("loginAttempts", 0);
        changes.put("lockUntil", null);
        // a Mongoose ValidationError is not wrapped here (only update's is): the error handler adds its details
        Map<String, Object> after = compat.setAndSave(
                mongo.getDb(), modelOf(type), doc, null, changes, pre -> preValidate(type, pre), set -> {
                    if (set.get("password") instanceof String pw) {
                        set.put("password", BcryptJs.hash(pw, HOOK_ROUNDS));
                    }
                });
        signOut(Objects.requireNonNull(doc.get("_id")));
        corrections.record(
                new Corrections.Actor(actor.id(), actor.name(), actor.type()),
                type,
                id,
                "PASSWORD_RESET_BY_OWNER",
                nameOf(after),
                why,
                null,
                Map.of());
        log.info("Temporary password set by the owner (type={}, accountId={})", type, id);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("temporaryPassword", password);
        Object login = JsValues.truthy(after.get("loginId")) ? after.get("loginId") : after.get("email");
        out.put("login", JsValues.truthy(login) ? login : null);
        return out;
    }

    /** {@code signOutEverywhere(actor, type, id, { reason })}. */
    public Map<String, Object> signOutEverywhere(Actor actor, String type, String id, Map<String, Object> body) {
        String why = Corrections.requireReason(body.get("reason"));
        Document doc = load(type, id);
        signOut(Objects.requireNonNull(doc.get("_id")));
        corrections.record(
                new Corrections.Actor(actor.id(), actor.name(), actor.type()),
                type,
                id,
                "SIGNED_OUT_EVERYWHERE",
                nameOf(doc),
                why,
                null,
                Map.of());
        return Map.of("signedOut", true);
    }

    /** {@code setActive(actor, type, id, { isActive, reason })}: never a coach off, never the owner. */
    public Map<String, Object> setActive(Actor actor, String type, String id, Map<String, Object> body) {
        String why = Corrections.requireReason(body.get("reason"));
        Object v = body.get("isActive");
        boolean active = Boolean.TRUE.equals(v) || "true".equals(v);
        if (type.equals("coach") && !active) {
            throw rule("Coaches cannot be deactivated");
        }
        Document doc = load(type, id);
        if (type.equals("admin") && "superadmin".equals(doc.get("role"))) {
            throw rule("The Super Admin account cannot be deactivated");
        }
        if (!Boolean.FALSE.equals(doc.get("isActive")) == active) {
            throw rule(active ? "Already active" : "Already deactivated");
        }
        Map<String, Object> set = new LinkedHashMap<>();
        set.put("isActive", active);
        compat.updateOne(
                mongo.getDb(),
                modelOf(type),
                Map.of("_id", Objects.requireNonNull(doc.get("_id"))),
                Map.of("$set", set),
                false);
        if (!active) {
            signOut(Objects.requireNonNull(doc.get("_id")));
        }
        corrections.record(
                new Corrections.Actor(actor.id(), actor.name(), actor.type()),
                type,
                id,
                active ? "ACCOUNT_REACTIVATED" : "ACCOUNT_DEACTIVATED",
                nameOf(doc),
                why,
                Map.of("isActive", !active),
                Map.of("isActive", active),
                null,
                false,
                null,
                Map.of());
        return get(type, id);
    }
}
