package com.mallakhamb.modules.identity.application;

import com.mallakhamb.modules.identity.domain.BcryptJs;
import com.mallakhamb.modules.identity.infrastructure.UserAccounts;
import com.mallakhamb.modules.notification.api.Notifications;
import com.mallakhamb.platform.error.MessageKey;
import com.mallakhamb.platform.json.JsStrings;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.mongo.MongooseCompat;
import com.mallakhamb.platform.security.auth.TokenService;
import com.mallakhamb.platform.web.validation.Sanitize;
import com.mongodb.client.MongoDatabase;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import org.bson.Document;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Service;

/**
 * Self-registration and the super admin's admin registration: {@code authenticationService.register}
 * (authentication.service.js:255-330) for coaches and admins, {@code judgeAccountService.register}
 * (judge-account.service.js:69-106) for judges. The document is built and validated as Mongoose builds it
 * (MongooseCompat), the password hashed as the model's save hook hashes it, then saved. Held to
 * {@code contract/register.json} (K69). Player registration is I6a-2.
 */
@Service
public class RegistrationService {

    private static final Logger log = LoggerFactory.getLogger(RegistrationService.class);

    /** The models' save hooks: {@code bcrypt.genSalt(12)}. */
    static final int SAVE_HOOK_ROUNDS = 12;

    private static final Pattern NOT_PHONE = Pattern.compile("[^\\d+\\-() ]");

    private final MongoTemplate mongo;
    private final MongooseCompat compat;
    private final TokenService tokens;
    private final java.time.Clock clock;

    private final Notifications notifications;

    public RegistrationService(
            MongoTemplate mongo,
            MongooseCompat compat,
            TokenService tokens,
            java.time.Clock clock,
            Notifications notifications) {
        this.notifications = notifications;
        this.mongo = mongo;
        this.compat = compat;
        this.tokens = tokens;
        this.clock = clock;
    }

    /** {@code authenticationService.register(userData, userType)} for 'coach' and 'admin': {@code { user, token }}. */
    public Map<String, Object> register(Map<String, Object> userData, String userType) {
        Map<String, Object> sanitized = sanitizeUserData(userData);
        if (userType.equals("player")) {
            preparePlayerRegistration(sanitized);
        }
        if (userType.equals("admin")) {
            sanitized.put("role", "admin"); // the one Super Admin is created on the server only
        }
        Object email = JsValues.or(sanitized.get("email"), normalizeEmail(userData.get("email")));
        // only an address that signs in is unique: a guardian's is shared by siblings, and 'none' has none
        boolean emailSignsIn = !userType.equals("player") || "self".equals(sanitized.get("emailType"));
        if (emailSignsIn && isEmailTaken(email, userType)) {
            log.warn("Registration failed: email already registered (userType={})", userType);
            throw new com.mallakhamb.platform.error.ConflictException(MessageKey.EMAIL_ALREADY_REGISTERED);
        }
        Map<String, Object> data = new LinkedHashMap<>(sanitized);
        if (JsValues.truthy(email)) {
            data.put("email", email);
        }
        String model = UserAccounts.modelFor(userType);
        Document saved = userType.equals("player") ? createPlayer(data) : create(model, data, Map.of());
        String token = tokens.generate(String.valueOf(saved.get("_id")), userType, null, null, null);
        if (userType.equals("player") && saved.get("loginId") != null && saved.get("email") != null) {
            notifications.playerLoginIds(saved.get("email"), List.of(saved), true);
        }
        log.info("Registration successful (userId={}, userType={})", saved.get("_id"), userType);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("user", LoginService.stripSensitiveFields(compat.toObject(model, saved)));
        result.put("token", token);
        return result;
    }

    /** {@code judgeAccountService.register(payload)}: a judge account, on no panel yet. */
    public Map<String, Object> registerJudge(Map<String, Object> payload) {
        Map<String, Object> sanitized = sanitizeUserData(payload);
        Object email = JsValues.or(sanitized.get("email"), normalizeEmail(payload.get("email")));
        if (!JsValues.truthy(email)) {
            throw new com.mallakhamb.platform.error.ValidationException(MessageKey.EMAIL_IS_REQUIRED);
        }
        if (isTaken("JudgeAccount", JsValues.string(email))) {
            log.warn("Judge registration failed: email already registered");
            throw new com.mallakhamb.platform.error.ConflictException(MessageKey.EMAIL_ALREADY_REGISTERED);
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("firstName", sanitized.get("firstName"));
        data.put("lastName", JsValues.or(sanitized.get("lastName"), ""));
        data.put("email", email);
        data.put("phone", JsValues.or(sanitized.get("phone"), null));
        data.put("password", payload.get("password"));
        data.put("stateUnit", JsValues.or(sanitized.get("stateUnit"), null));
        data.put("registrationNumber", JsValues.or(sanitized.get("registrationNumber"), null));
        data.put("certificationLevel", JsValues.or(payload.get("certificationLevel"), null));
        data.put("isActive", true);
        Document saved = create("JudgeAccount", data, Map.of());
        String token = tokens.generate(String.valueOf(saved.get("_id")), "judge", null, null, null);
        log.info("Judge account registered (judgeAccountId={})", saved.get("_id"));
        Map<String, Object> user = LoginService.stripSensitiveFields(compat.toObject("JudgeAccount", saved));
        user.put("name", JudgeLoginService.fullName(saved));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("user", user);
        result.put("token", token);
        return result;
    }

    /**
     * {@code repository.create(data)}: {@code Model.create} builds and validates the document (a ValidationError
     * answers 400), the save hook hashes the password, then it is inserted.
     */
    private Document create(String model, Map<String, Object> data, Map<String, Object> setByHooks) {
        return create(mongo.getDb(), model, data, setByHooks);
    }

    private Document create(MongoDatabase db, String model, Map<String, Object> data, Map<String, Object> setByHooks) {
        Document doc = compat.document(model, data, setByHooks);
        if (doc.get("password") instanceof String password) {
            doc.put("password", BcryptJs.hash(password, SAVE_HOOK_ROUNDS));
        }
        return compat.insertDocument(db, model, doc);
    }

    /** Attempts at a fresh Player ID when a concurrent registration took ours (player.repository.js). */
    private static final int LOGIN_ID_RETRIES = 5;

    /**
     * {@code playerRepository.create(data)}: the Player model's pre-validate hook (a guardian-less 'none' player has
     * no email; a Player ID from the name and birthday, the next free one of its siblings), then {@code create},
     * retried when a concurrent registration took the same Player ID.
     */
    public Document createPlayer(Map<String, Object> input) {
        Map<String, Object> data = withoutUnusedEmail(input);
        for (int attempt = 1; ; attempt++) {
            try {
                return create("Player", data, loginIdHook(data));
            } catch (com.mongodb.MongoWriteException e) {
                boolean collision = e.getError().getCode() == 11000
                        && Pattern.compile("loginId|player_login_id_unique")
                                .matcher(String.valueOf(e.getMessage()))
                                .find();
                if (!collision || attempt >= LOGIN_ID_RETRIES) {
                    throw e;
                }
                log.warn("Player ID taken concurrently, retrying (attempt={})", attempt);
            }
        }
    }

    /** The same in a transaction, not retried: the collision has already aborted it. */
    public Document createPlayer(MongoDatabase db, Map<String, Object> input) {
        Map<String, Object> data = withoutUnusedEmail(input);
        return create(db, "Player", data, loginIdHook(data));
    }

    /** {@code new Player(input).validate()}: the pre-validate hook and the model's rules; nothing is stored. */
    public void validatePlayer(Map<String, Object> input) {
        Map<String, Object> data = withoutUnusedEmail(input);
        compat.document("Player", data, loginIdHook(data));
    }

    private static Map<String, Object> withoutUnusedEmail(Map<String, Object> input) {
        Map<String, Object> data = new LinkedHashMap<>(input);
        if ("none".equals(data.get("emailType"))) {
            data.remove("email"); // this.email = undefined
        }
        return data;
    }

    private Map<String, Object> loginIdHook(Map<String, Object> data) {
        String loginId = nextLoginId(data);
        return loginId == null ? Map.of() : Map.of("loginId", loginId);
    }

    /** The hook's {@code baseLoginId} and {@code nextFreeLoginId} against the Player IDs already stored. */
    @Nullable String nextLoginId(Map<String, Object> data) {
        Object dob = data.get("dateOfBirth");
        if (dob instanceof String s) {
            // the hook runs on the cast document: a date string is already a Date there
            double t;
            try {
                t = com.mallakhamb.kernel.time.JsDate.parse(s, java.time.ZoneId.systemDefault());
            } catch (RuntimeException e) {
                t = Double.NaN;
            }
            dob = Double.isNaN(t) ? null : new java.util.Date((long) t);
        }
        if (!(dob instanceof java.util.Date born)) {
            return null;
        }
        String first = data.get("firstName") instanceof String f ? JsStrings.trim(f) : "";
        String last = data.get("lastName") instanceof String l ? JsStrings.trim(l) : "";
        String base = com.mallakhamb.kernel.value.PlayerLoginId.base(first, last, born.toInstant())
                .orElse(null);
        if (base == null) {
            return null;
        }
        List<String> taken = new java.util.ArrayList<>();
        Pattern siblings = Pattern.compile("^" + Pattern.quote(base) + "(\\.\\d+)?$");
        for (Document d : mongo.getDb()
                .getCollection(compat.model("Player").collection())
                .find(com.mongodb.client.model.Filters.regex("loginId", siblings))
                .projection(new Document("loginId", 1))) {
            if (d.get("loginId") instanceof String id) {
                taken.add(id);
            }
        }
        return com.mallakhamb.kernel.value.PlayerLoginId.nextFree(base, taken);
    }

    /**
     * {@code preparePlayerRegistration(data)}: the Player ID and consent time are the server's; the email type decides
     * what is kept; consent becomes {@code consentAt}.
     */
    void preparePlayerRegistration(Map<String, Object> data) {
        data.remove("loginId");
        data.remove("consentAt");
        Object type = JsValues.or(data.get("emailType"), "self");
        data.put("emailType", type);
        if ("none".equals(type)) {
            data.remove("email");
        }
        if ("self".equals(type)) {
            data.remove("guardian");
        }
        Object consent = data.get("guardianConsent");
        if (Boolean.TRUE.equals(consent) || "true".equals(consent)) {
            data.put("consentAt", new java.util.Date(clock.millis()));
        }
        data.remove("guardianConsent");
    }

    /** {@code authenticationService.isEmailTaken}: any failure (an email that is not a string) is "not taken". */
    private boolean isEmailTaken(@Nullable Object email, String userType) {
        try {
            if (!(email instanceof String e)) {
                return false; // email.toLowerCase is not a function: caught, false
            }
            return isTaken(UserAccounts.modelFor(userType), e);
        } catch (RuntimeException ex) {
            log.error("Email taken check error (userType={}): {}", userType, ex.getMessage());
            return false;
        }
    }

    /** player.repository.js {@code isEmailTaken(email)}: another player's own address (a guardian's may be shared). */
    public boolean playerEmailTaken(String email) {
        return isTaken("Player", email);
    }

    /** {@code repository.isEmailTaken(email)}: {@code Model.exists({ email: email.toLowerCase() })}. */
    private boolean isTaken(String model, String email) {
        Map<String, Object> filter = new LinkedHashMap<>();
        filter.put("email", email.toLowerCase(Locale.ROOT));
        if (model.equals("Player")) {
            filter.put("$or", UserAccounts.OWN_EMAIL_CLAUSE); // only a player's own address
        }
        return compat.findOne(mongo.getDb(), model, compat.notDeleted(model, filter), null) != null;
    }

    /** sanitization.util.js {@code sanitizeUserData(data)}: a copy, the known fields cleaned. */
    static Map<String, Object> sanitizeUserData(Map<String, Object> data) {
        Map<String, Object> out = new LinkedHashMap<>(data);
        if (out.containsKey("email")) {
            out.put("email", normalizeEmail(out.get("email")));
        }
        for (String k : List.of("firstName", "lastName", "name")) {
            if (out.containsKey(k)) {
                out.put(k, Sanitize.name(out.get(k)));
            }
        }
        if (out.get("phone") instanceof String phone) {
            out.put("phone", NOT_PHONE.matcher(JsStrings.trim(phone)).replaceAll(""));
        }
        if (out.containsKey("address")) {
            out.put("address", Sanitize.text(out.get("address")));
        }
        for (String k : List.of("city", "state")) {
            if (out.containsKey(k)) {
                out.put(k, Sanitize.name(out.get(k)));
            }
        }
        return out;
    }

    /** {@code normalizeEmail}: a string trimmed and lower-cased; anything else as it is. */
    static @Nullable Object normalizeEmail(@Nullable Object email) {
        return email instanceof String s ? JsStrings.trim(s).toLowerCase(Locale.ROOT) : email;
    }
}
