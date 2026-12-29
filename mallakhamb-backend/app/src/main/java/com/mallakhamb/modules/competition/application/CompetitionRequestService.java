package com.mallakhamb.modules.competition.application;

import com.mallakhamb.engines.rulebook.RulebookRegistry;
import com.mallakhamb.kernel.vocabulary.Apparatus;
import com.mallakhamb.kernel.vocabulary.CompetitionRequestStatus;
import com.mallakhamb.modules.identity.api.AdminAccounts;
import com.mallakhamb.modules.notification.api.Notifications;
import com.mallakhamb.platform.config.AppProperties;
import com.mallakhamb.platform.error.ApiException;
import com.mallakhamb.platform.error.ErrorCode;
import com.mallakhamb.platform.json.JsStrings;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.mongo.MongooseCompat;
import com.mongodb.MongoWriteException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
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
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Service;

/**
 * competition-request.service.js: an organiser asks to run their meet here; the Super Admin approves (which creates
 * the competition, under the request's own {@code _id}, so approving twice is harmless) or rejects.
 */
@Service
public class CompetitionRequestService {

    private static final Logger log = LoggerFactory.getLogger(CompetitionRequestService.class);
    private static final String MODEL = "CompetitionRequest";
    private static final String PENDING = CompetitionRequestStatus.PENDING.wire();
    private static final int MAX_PENDING_PER_EMAIL = 3;

    /** Past this many requests in 24 h the owners are no longer mailed: the Gmail limit is shared with resets. */
    private static final int MAX_ALERTED_PER_DAY = 20;

    /** The only competition fields a visitor may set; everything else sent is dropped. */
    private static final List<String> COMPETITION_FIELDS = List.of(
            "name",
            "level",
            "place",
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
            "description");

    /** JS {@code \s}, which has more white space than Java's. */
    private static final String JS_SPACE = "\\s\\u00a0\\u1680\\u2000-\\u200a\\u2028\\u2029\\u202f\\u205f\\u3000\\ufeff";

    private static final Pattern SPACES = Pattern.compile("[" + JS_SPACE + "]+");
    private static final Pattern EMAIL =
            Pattern.compile("[^" + JS_SPACE + "@<>\"]+@[^" + JS_SPACE + "@<>\"]+\\.[^" + JS_SPACE + "@<>\"]+");

    /** {@code toLocaleDateString('en-IN', { month: 'short' })}. */
    private static final List<String> MONTHS =
            List.of("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sept", "Oct", "Nov", "Dec");

    private static final SecureRandom RANDOM = new SecureRandom();

    private final MongoTemplate mongo;
    private final MongooseCompat compat;
    private final RulebookRegistry rulebooks;
    private final SuperAdminCompetitionService superAdmin;
    private final CompetitionService competitions;
    private final AdminAccounts admins;
    private final Notifications notifications;
    private final Clock clock;
    private final String frontendUrl;
    private final List<String> owners;

    CompetitionRequestService(
            MongoTemplate mongo,
            MongooseCompat compat,
            RulebookRegistry rulebooks,
            SuperAdminCompetitionService superAdmin,
            CompetitionService competitions,
            AdminAccounts admins,
            Notifications notifications,
            Clock clock,
            AppProperties properties) {
        this.mongo = mongo;
        this.compat = compat;
        this.rulebooks = rulebooks;
        this.superAdmin = superAdmin;
        this.competitions = competitions;
        this.admins = admins;
        this.notifications = notifications;
        this.clock = clock;
        this.frontendUrl = properties.server().frontendUrl().replaceAll("/+$", "");
        this.owners = properties.email().competitionRequestEmails();
        if (owners.isEmpty()) {
            log.atWarn()
                    .addKeyValue("hint", "Set COMPETITION_REQUEST_EMAILS=first@example.com,second@example.com")
                    .log("Nobody is emailed about new competition requests");
        }
    }

    private static ApiException invalid(String message) {
        return SuperAdminCompetitionService.invalid(message);
    }

    private static ApiException conflict(String message) {
        return ApiException.of(ErrorCode.CONFLICT, message, Map.of());
    }

    // ---- the organiser ----------------------------------------------------------------------------------------------

    /** One line of typed text. Newlines go too: names end up in an email subject. */
    private static String text(@Nullable Object value, String label, int min, int max) {
        String clean =
                value instanceof String s ? JsStrings.trim(SPACES.matcher(s).replaceAll(" ")) : "";
        if (clean.length() < min) {
            throw invalid(label + (clean.isEmpty() ? " is required" : " is too short"));
        }
        if (clean.length() > max) {
            throw invalid(label + " must be at most " + max + " characters");
        }
        return clean;
    }

    private static String longText(@Nullable Object value, String label, int max) {
        String clean = value instanceof String s ? JsStrings.trim(s) : "";
        if (clean.length() > max) {
            throw invalid(label + " must be at most " + max + " characters");
        }
        return clean;
    }

    private static Map<String, Object> readRequester(@Nullable Object raw) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("name", text(JsValues.get(raw, "name"), "Your name", 1, 100));
        out.put("organisation", text(JsValues.get(raw, "organisation"), "Organisation", 1, 150));
        String email = text(JsValues.get(raw, "email"), "Email", 1, 254).toLowerCase(Locale.ROOT);
        out.put("email", email);
        String phone = text(JsValues.get(raw, "phone"), "Phone number", 1, 30).replaceAll("[^0-9+\\-() ]", "");
        out.put("phone", phone);
        out.put("message", longText(JsValues.get(raw, "message"), "Message", 1000));
        if (!EMAIL.matcher(email).matches()) {
            throw invalid("Enter a valid email address");
        }
        int digits = phone.replaceAll("[^0-9]", "").length();
        if (digits < 10 || digits > 15) {
            throw invalid("Phone number must contain between 10 and 15 digits");
        }
        return out;
    }

    private Map<String, Object> readApparatusFees(@Nullable Object raw) {
        Map<String, Object> fees = new LinkedHashMap<>();
        for (Apparatus a : rulebooks.current().apparatus().all()) {
            Object value = JsValues.get(raw, a.wire());
            if (value == null || "".equals(value)) {
                continue;
            }
            double fee = SuperAdminCompetitionService.number(value);
            if (!Double.isFinite(fee) || fee < 0) {
                throw invalid(a.wire() + " fee must be zero or more");
            }
            fees.put(a.wire(), fee);
        }
        return fees;
    }

    private static Date readDate(@Nullable Object raw, String label) {
        double t = raw instanceof String ? SuperAdminCompetitionService.dateOf(raw) : Double.NaN;
        if (Double.isNaN(t)) {
            throw invalid(label + " is required");
        }
        return new Date((long) t);
    }

    /** readCompetition(raw): the visitor's details, checked exactly as creating the meet would. */
    private Map<String, Object> readCompetition(@Nullable Object raw) {
        Map<String, Object> picked = new LinkedHashMap<>();
        for (String key : COMPETITION_FIELDS) {
            if (raw instanceof Map<?, ?> m && m.containsKey(key)) {
                picked.put(key, m.get(key));
            }
        }
        Date start = readDate(picked.get("startDate"), "Start date");
        Date end = readDate(picked.get("endDate"), "End date");
        if (start.getTime() <= clock.millis()) {
            throw invalid("The start date must be in the future");
        }
        if (!(picked.get("competitionTypes") instanceof List<?> types) || types.isEmpty()) {
            throw invalid("Select at least one competition type");
        }
        if (!(picked.get("ageGroups") instanceof List<?> groups) || groups.isEmpty()) {
            throw invalid("Select at least one age group");
        }
        if (picked.get("playerFee") == null || "".equals(picked.get("playerFee"))) {
            throw invalid("Enter a per-player fee");
        }
        // put() keeps a sent field's place, as JS's spread does: `competition` is stored with these keys in this order
        picked.put("name", text(picked.get("name"), "Competition name", 3, 200));
        picked.put("place", text(picked.get("place"), "Place", 2, 100));
        picked.put("description", longText(picked.get("description"), "Description", 1000));
        picked.put("competitionTypes", new ArrayList<>(new LinkedHashSet<>(types)));
        if (picked.get("apparatusByGender") == null) {
            picked.put("apparatusByGender", new LinkedHashMap<String, Object>());
        }
        picked.put("apparatusFees", readApparatusFees(picked.get("apparatusFees")));
        picked.put("year", start.toInstant().atOffset(ZoneOffset.UTC).getYear());
        picked.put("startDate", start);
        picked.put("endDate", end);
        Map<String, Object> body = superAdmin.buildBody(picked);
        try {
            compat.document("Competition", body); // new Competition(body).validateSync()
        } catch (MongooseCompat.ValidationFailed e) {
            throw invalid(e.errors().values().iterator().next().message());
        } catch (MongooseCompat.WriteError e) {
            throw invalid(String.valueOf(e.getMessage()));
        }
        return body;
    }

    /** submit(raw): the request saved and the owners told. */
    public void submit(Map<String, Object> raw) {
        Map<String, Object> requester = readRequester(raw.get("requester"));
        Map<String, Object> competition = readCompetition(raw.get("competition"));
        assertFree(competition, null);
        Map<String, Object> waiting = new LinkedHashMap<>();
        waiting.put("status", PENDING);
        waiting.put("requester.email", requester.get("email"));
        if (compat.count(mongo.getDb(), MODEL, waiting) >= MAX_PENDING_PER_EMAIL) {
            throw conflict("You already have requests waiting for a decision. We will reply to those first.");
        }
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("requester", requester);
        input.put("competition", competition);
        Document request = compat.insertOne(mongo.getDb(), MODEL, input);
        log.atInfo()
                .addKeyValue("requestId", JsValues.string(request.get("_id")))
                .log("Competition requested");
        try {
            alertOwners(requester, competition);
        } catch (RuntimeException e) {
            log.atError().addKeyValue("error", e.getMessage()).log("Competition request alert failed");
        }
    }

    /** {@code Competition.exists(...)}, deleted ones included. */
    private boolean competitionExists(Map<String, Object> filter) {
        return compat.findOne(mongo.getDb(), "Competition", filter, "_id") != null;
    }

    private boolean created(Object requestId) {
        return competitionExists(Map.of("_id", requestId));
    }

    /** The database refuses a second meet with this name, place and year, deleted ones included. */
    private void assertFree(Map<String, ?> competition, @Nullable Object exceptId) {
        Map<String, Object> q = new LinkedHashMap<>();
        for (String k : List.of("name", "place", "year")) {
            q.put(k, competition.get(k));
        }
        if (exceptId != null) {
            q.put("_id", Map.of("$ne", exceptId));
        }
        if (competitionExists(q)) {
            throw conflict("A competition called \"" + q.get("name") + "\" in " + q.get("place")
                    + " already exists for " + JsValues.string(q.get("year")) + ". Use a different name.");
        }
    }

    // ---- the Super Admin --------------------------------------------------------------------------------------------

    /** list(): everything waiting, then the latest decisions. */
    public List<Document> list() {
        List<Document> out = new ArrayList<>(compat.find(
                mongo.getDb(), MODEL, Map.of("status", PENDING), null, new Document("createdAt", 1), 0, 200));
        out.addAll(compat.find(
                mongo.getDb(),
                MODEL,
                Map.of("status", Map.of("$ne", PENDING)),
                null,
                new Document("decidedAt", -1),
                0,
                100));
        return out;
    }

    private Document pending(String requestId) {
        Document request = compat.findById(mongo.getDb(), MODEL, requestId, null);
        if (request == null) {
            throw SuperAdminCompetitionService.notFound("Competition request");
        }
        if (!PENDING.equals(request.get("status"))) {
            throw conflict("This request was already " + request.get("status"));
        }
        return request;
    }

    /** Moves the request out of {@code pending} once; null when somebody else just did. */
    private @Nullable Document decide(Object id, Object actorId, Map<String, Object> change) {
        Map<String, Object> q = new LinkedHashMap<>();
        q.put("_id", id);
        q.put("status", PENDING);
        Map<String, Object> set = new LinkedHashMap<>(change);
        set.put("decidedBy", actorId);
        set.put("decidedAt", Date.from(clock.instant()));
        return compat.findOneAndUpdate(mongo.getDb(), MODEL, q, Map.of("$set", set));
    }

    /**
     * approve(requestId, { giveRequesterAccess, adminIds }, actorId): the competition created. Every step can be
     * repeated, and the request stays pending until the last one, so a failure part-way is fixed by approving again.
     */
    public @Nullable Document approve(String requestId, boolean giveRequesterAccess, List<?> adminIds, Object actorId) {
        Document request = pending(requestId);
        Object id = Objects.requireNonNull(request.get("_id"));
        Document details = request.get("competition", Document.class);
        Document requester = request.get("requester", Document.class);
        boolean created = created(id);
        if (!created) {
            if (SuperAdminCompetitionService.dateOf(Objects.requireNonNull(details.get("startDate")))
                    <= clock.millis()) {
                throw invalid("The start date has passed. Reject this request and ask for new dates.");
            }
            assertFree(details, id);
        }

        Set<String> chosen = new LinkedHashSet<>();
        for (Object adminId : adminIds) {
            if (!admins.exists(adminId)) {
                throw SuperAdminCompetitionService.notFound("Admin");
            }
            chosen.add(JsValues.string(adminId));
        }
        boolean newAccount = false;
        if (giveRequesterAccess) {
            String email = requester.getString("email");
            Document existing = admins.findByEmail(email);
            if (existing != null && Boolean.FALSE.equals(existing.get("isActive"))) {
                throw conflict(
                        "The Admin account for " + email + " is deactivated. Activate it, or pick another admin.");
            }
            newAccount = existing == null;
            // a new account's password is random: the organiser sets their own by "Forgot password"
            chosen.add(JsValues.string(
                    existing != null
                            ? existing.get("_id")
                            : admins.register(requester.getString("name"), email, randomPassword())));
        }

        if (!created) {
            Map<String, Object> payload = new LinkedHashMap<>(details);
            payload.put("_id", id);
            payload.put("admins", new ArrayList<>(chosen));
            try {
                superAdmin.create(payload, actorId);
            } catch (MongoWriteException e) {
                // a second click got here first; the shared _id means there is still only one meet
                created = e.getError().getCode() == 11000 && created(id);
                if (!created) {
                    throw e;
                }
            }
        }
        if (created) {
            for (String adminId : chosen) {
                competitions.linkAdmin(JsValues.string(id), adminId, true, false);
            }
        }

        Document decided = decide(id, actorId, Map.of("status", CompetitionRequestStatus.APPROVED.wire()));
        if (decided == null) {
            return compat.findById(mongo.getDb(), MODEL, requestId, null);
        }
        tellApproved(requester, details, giveRequesterAccess, newAccount);
        return decided;
    }

    private static String randomPassword() {
        byte[] bytes = new byte[24];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes) + "aA1!";
    }

    /** reject(requestId, reason, actorId): the reason is emailed to the organiser. */
    public Document reject(String requestId, @Nullable Object reason, Object actorId) {
        String why = longText(reason, "Reason", 500);
        if (why.length() < 3) {
            throw invalid("Give a reason. It is emailed to the organiser.");
        }
        Object id = Objects.requireNonNull(pending(requestId).get("_id"));
        if (created(id)) {
            throw conflict("Approval already created this competition but did not finish. Approve it again, then delete"
                    + " the competition if it is not wanted.");
        }
        Map<String, Object> change = new LinkedHashMap<>();
        change.put("status", CompetitionRequestStatus.REJECTED.wire());
        change.put("rejectReason", why);
        Document decided = decide(id, actorId, change);
        if (decided == null) {
            throw conflict("This request was just decided");
        }
        Document requester = decided.get("requester", Document.class);
        mail(
                requester.getString("email"),
                requester.getString("name"),
                "Your competition request was not approved",
                "We could not approve \""
                        + decided.get("competition", Document.class).get("name") + "\".\n\nReason: " + why
                        + "\n\nYou can change the details and send a new request.",
                "/host-competition",
                "Send a new request");
        return decided;
    }

    // ---- mail -------------------------------------------------------------------------------------------------------

    /** In the background; a mail that fails never fails the request or the decision. */
    private void mail(String to, String userName, String title, String message, String path, String actionText) {
        notifications.notice("competition request", to, userName, title, message, frontendUrl + path, actionText);
    }

    /** {@code toLocaleDateString('en-IN', { day: 'numeric', month: 'short', year: 'numeric', timeZone: 'UTC' })}. */
    private static String dateWords(@Nullable Object date) {
        OffsetDateTime d = ((Date) Objects.requireNonNull(date)).toInstant().atOffset(ZoneOffset.UTC);
        return d.getDayOfMonth() + " " + MONTHS.get(d.getMonthValue() - 1) + " " + d.getYear();
    }

    private void alertOwners(Map<String, Object> requester, Map<String, Object> competition) {
        Date dayAgo = Date.from(clock.instant().minus(Duration.ofDays(1)));
        long today = compat.count(mongo.getDb(), MODEL, Map.of("createdAt", Map.of("$gte", dayAgo)));
        if (today > MAX_ALERTED_PER_DAY) {
            log.atWarn().addKeyValue("today", today).log("Competition request saved without an email: too many today");
            return;
        }
        List<String> lines = new ArrayList<>(Arrays.asList(
                "Competition: " + competition.get("name"),
                "Level: " + JsValues.string(competition.get("level")),
                "Place: " + competition.get("place"),
                "Dates: " + dateWords(competition.get("startDate")) + " to " + dateWords(competition.get("endDate")),
                "Fee per player: ₹" + JsValues.string(competition.get("playerFee")),
                "",
                "Organiser: " + requester.get("name") + ", " + requester.get("organisation"),
                "Phone: " + requester.get("phone"),
                "Email: " + requester.get("email") + " (not verified)"));
        if (!"".equals(requester.get("message"))) {
            lines.add("");
            lines.add("Message: " + requester.get("message"));
        }
        for (String to : owners) {
            mail(
                    to,
                    "Super Admin",
                    "New competition request: " + competition.get("name"),
                    String.join("\n", lines),
                    "/superadmin/dashboard/management?section=requests",
                    "Review the request");
        }
    }

    private void tellApproved(Document requester, Document competition, boolean access, boolean newAccount) {
        String email = requester.getString("email");
        String message = "\"" + competition.get("name") + "\" is now on Mallakhamb Competition.";
        if (access) {
            message += "\n\n"
                    + (newAccount
                            ? "You can manage it as an Admin. Set your password first: open the link below and enter "
                                    + email + ". Then sign in at " + frontendUrl + "/admin/login."
                            : "You can manage it with your Admin account: " + frontendUrl + "/admin/login.");
        }
        mail(
                email,
                requester.getString("name"),
                "Your competition is approved",
                message,
                newAccount ? "/forgot-password?role=admin" : access ? "/admin/login" : "/",
                newAccount ? "Set your password" : "Open the website");
    }
}
