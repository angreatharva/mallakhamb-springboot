package com.mallakhamb.modules.payment.application;

import com.mallakhamb.engines.fees.Fees;
import com.mallakhamb.engines.js.Js;
import com.mallakhamb.engines.rulebook.RulebookRegistry;
import com.mallakhamb.engines.team.TeamChampionship;
import com.mallakhamb.modules.identity.api.PlayerAccounts;
import com.mallakhamb.modules.notification.api.Notifications;
import com.mallakhamb.modules.registration.application.EntryService;
import com.mallakhamb.platform.config.AppProperties;
import com.mallakhamb.platform.error.ApiException;
import com.mallakhamb.platform.error.ErrorCode;
import com.mallakhamb.platform.json.JsStrings;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.mongo.MongooseCompat;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import org.bson.Document;
import org.jspecify.annotations.Nullable;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Service;

/**
 * super-admin.service.js {@code addPlayer}, {@code createPlayerPaymentOrder} and {@code verifyPaymentAndAddPlayer}: the
 * Super Admin adds an athlete to an entry, free or through a Razorpay checkout priced per athlete.
 *
 * <p>Node runs the three writes of an add (the player, the meet's entries, the transaction) in one MongoDB
 * transaction. Here they run in order: the one write that can refuse on its input, the player, runs first.
 */
@Service
public class PlayerAdditions {

    private static final List<String> EMAIL_TYPES = List.of("self", "guardian", "none");

    private final MongoTemplate mongo;
    private final MongooseCompat compat;
    private final PlayerAccounts accounts;
    private final EntryService entries;
    private final Notifications notifications;
    private final RazorpayGateway gateway;
    private final TeamPayments payments;
    private final RulebookRegistry rulebooks;
    private final AppProperties properties;
    private final Clock clock;

    PlayerAdditions(
            MongoTemplate mongo,
            MongooseCompat compat,
            PlayerAccounts accounts,
            EntryService entries,
            Notifications notifications,
            RazorpayGateway gateway,
            TeamPayments payments,
            RulebookRegistry rulebooks,
            AppProperties properties,
            Clock clock) {
        this.mongo = mongo;
        this.compat = compat;
        this.accounts = accounts;
        this.entries = entries;
        this.notifications = notifications;
        this.gateway = gateway;
        this.payments = payments;
        this.rulebooks = rulebooks;
        this.properties = properties;
        this.clock = clock;
    }

    // ---- adding
    // ------------------------------------------------------------------------------------------------------

    /** {@code addPlayer(body, superAdminId)}: the checks, the player, the entry with its paid place, the transaction. */
    public Map<String, Object> add(Map<String, Object> body, Object superAdminId) {
        Object competitionId = body.get("competitionId");
        Object teamId = body.get("teamId");
        Object gender = body.get("gender");
        Object ageGroup = body.get("ageGroup");
        Object firstName = body.get("firstName");
        Object lastName = body.get("lastName");
        Document competition = meet(competitionId);
        if (competition == null) {
            throw invalid("Competition not found");
        }
        Document registered = registeredTeam(competition, teamId);
        if (registered == null) {
            throw invalid("Team does not belong to the specified competition");
        }
        Object canonicalTeamId = canonicalTeamId(registered, teamId);
        Document team = team(canonicalTeamId);
        if (team != null) {
            compat.populate(mongo.getDb(), "Team", team, "coach");
        }
        Object coach = team == null ? null : team.get("coach");
        String coachName = coach instanceof Map<?, ?> c && !fullName(c).isEmpty() ? fullName(c) : "Unknown Coach";
        boolean offered = false;
        for (Object g : list(competition.get("ageGroups"))) {
            offered |= strictEquals(JsValues.get(g, "gender"), gender)
                    && strictEquals(JsValues.get(g, "ageGroup"), ageGroup);
        }
        if (!offered) {
            throw invalid("Age group " + Js.string(ageGroup) + " for " + Js.string(gender)
                    + " is not available in this competition");
        }
        String teamName = team != null && JsValues.truthy(team.get("name")) ? Js.string(team.get("name")) : "this team";
        assertRoom(competition, registered, gender, ageGroup, teamName);
        Map<String, Object> who = new LinkedHashMap<>();
        who.put("firstName", firstName);
        who.put("lastName", lastName);
        who.put("dateOfBirth", body.get("dateOfBirth"));
        entries.assertAgeGroup(who, gender, ageGroup, competition);
        Object kind = JsValues.truthy(body.get("emailType")) ? body.get("emailType") : "self";
        if (!EMAIL_TYPES.contains(kind)) {
            throw invalid("emailType must be one of: " + String.join(", ", EMAIL_TYPES));
        }
        Object email = body.get("email");
        String address = "none".equals(kind)
                ? null
                : JsStrings.trim(JsValues.truthy(email) ? Js.string(email) : "").toLowerCase(Locale.ROOT);
        if (!"none".equals(kind) && (address == null || address.isEmpty())) {
            throw invalid("Email is required");
        }
        Object guardian = body.get("guardian");
        if (!"self".equals(kind)
                && !(JsValues.truthy(JsValues.get(guardian, "name"))
                        && JsValues.truthy(JsValues.get(guardian, "phone")))) {
            throw invalid("Parent/guardian name and phone are required for a player without their own email");
        }
        if ("self".equals(kind) && accounts.isEmailTaken(Objects.requireNonNull(address))) {
            throw invalid("Player with this email already exists");
        }
        Date now = new Date(clock.millis());
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("firstName", firstName);
        data.put("lastName", lastName);
        data.put("emailType", kind);
        if (address != null && !address.isEmpty()) {
            data.put("email", address);
        }
        if (!"self".equals(kind)) {
            Map<String, Object> g = new LinkedHashMap<>();
            g.put("name", JsValues.get(guardian, "name"));
            Object relation = JsValues.get(guardian, "relation");
            g.put("relation", JsValues.truthy(relation) ? relation : null);
            g.put("phone", JsValues.get(guardian, "phone"));
            data.put("guardian", g);
        }
        data.put("dateOfBirth", body.get("dateOfBirth"));
        data.put("gender", gender);
        data.put("ageGroup", ageGroup);
        data.put("team", canonicalTeamId);
        if (JsValues.truthy(competition.get("level"))) {
            Map<String, Object> hold = new LinkedHashMap<>();
            hold.put("level", competition.get("level"));
            hold.put("team", canonicalTeamId);
            hold.put("setAt", now);
            hold.put("setBy", JsValues.truthy(superAdminId) ? superAdminId : null);
            hold.put("setByType", "superadmin");
            hold.put("via", "superadmin-add-player");
            data.put("levelTeams", List.of(hold));
        }
        data.put("password", body.get("password"));
        Document player = accounts.create(data);

        List<Object> squad = new ArrayList<>(list(registered.get("players")));
        boolean exists = squad.stream()
                .anyMatch(p -> String.valueOf(player.get("_id")).equals(String.valueOf(JsValues.get(p, "player"))));
        if (!exists) {
            Map<String, Object> apparatus = new LinkedHashMap<>();
            if (body.get("apparatus") instanceof Map<?, ?> m) {
                m.forEach((k, v) -> apparatus.put(String.valueOf(k), v));
            }
            if (!JsValues.truthy(competition.get("legacyFinals"))) {
                apparatus.remove("competition_2");
                apparatus.remove("competition_3");
            }
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("player", player.get("_id"));
            entry.put("ageGroup", ageGroup);
            entry.put("gender", gender);
            entry.put("apparatus", apparatus);
            squad.add(entry);
            registered.put("players", squad);
            List<Object> paid = new ArrayList<>(list(registered.get("paidEntries")));
            Map<String, Object> place = new LinkedHashMap<>();
            place.put("player", player.get("_id"));
            place.put("amount", 0);
            place.put("paidAt", now);
            paid.add(place);
            registered.put("paidEntries", paid);
            // competitionRepository.updateById(id, { registeredTeams }): Node writes the whole array back, recast
            compat.findOneAndUpdate(
                    mongo.getDb(),
                    "Competition",
                    Map.of("_id", competition.get("_id")),
                    Map.of("$set", Map.of("registeredTeams", competition.get("registeredTeams"))));
        }

        Map<String, Object> tx = new LinkedHashMap<>();
        tx.put("source", "superadmin");
        tx.put("type", "player_add");
        tx.put("amount", 0);
        tx.put("competition", competitionId);
        tx.put("team", canonicalTeamId);
        if (coach instanceof Map<?, ?> c && c.get("_id") != null) {
            tx.put("coach", c.get("_id"));
        }
        tx.put("player", player.get("_id"));
        tx.put("paymentStatus", "completed");
        tx.put(
                "description",
                "Player " + Js.string(firstName) + " " + Js.string(lastName) + " added by super admin to "
                        + Js.string(ageGroup) + " " + Js.string(gender));
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("coachName", coachName);
        metadata.put("addedBy", "Super Admin");
        metadata.put("teamName", team != null && JsValues.truthy(team.get("name")) ? team.get("name") : "Unknown Team");
        tx.put("metadata", metadata);
        compat.insertOne(mongo.getDb(), "Transaction", tx);

        if (address != null && !address.isEmpty()) {
            notifications.playerLoginIds(address, List.of(player), true);
        } else if (coach instanceof Map<?, ?> c && c.get("_id") != null) {
            Document coachDoc = compat.findById(mongo.getDb(), "Coach", c.get("_id"), null);
            if (coachDoc != null) {
                notifications.coachPlayerId(coachDoc, player, false, team == null ? "" : Js.string(team.get("name")));
            }
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", player.get("_id"));
        out.put("firstName", player.get("firstName"));
        out.put("lastName", player.get("lastName"));
        if (player.containsKey("email")) {
            out.put("email", player.get("email"));
        }
        out.put("loginId", player.get("loginId"));
        out.put("team", canonicalTeamId);
        out.put("ageGroup", ageGroup);
        out.put("gender", gender);
        return out;
    }

    // ---- the paid way
    // ------------------------------------------------------------------------------------------------

    /** {@code createPlayerPaymentOrder(superAdminId, playerData)}: the same checks before money moves, then the order. */
    public Map<String, Object> createOrder(Object superAdminId, Map<String, Object> body) {
        Object competitionId = body.get("competitionId");
        Object teamId = body.get("teamId");
        Document competition = meet(competitionId);
        if (competition == null) {
            throw notFound("Competition not found");
        }
        Document registered = registeredTeam(competition, teamId);
        if (registered == null) {
            throw notFound("Team not registered for this competition");
        }
        Document team = team(canonicalTeamId(registered, teamId));
        if (team == null) {
            throw notFound("Team not found");
        }
        assertRoom(competition, registered, body.get("gender"), body.get("ageGroup"), Js.string(team.get("name")));
        entries.assertAgeGroup(body, body.get("gender"), body.get("ageGroup"), competition);
        Js.JsDateValue quotedAt = new Js.JsDateValue(clock.millis());
        Map<String, Object> window = Fees.resolveFeeWindow(competition, quotedAt, clock.millis());
        double amount = Fees.calculatePlayerAdditionAmount(body, competition, quotedAt, clock.millis());
        String teamIdText = JsValues.string(team.get("_id"));
        Map<String, Object> notes = new LinkedHashMap<>();
        notes.put("superAdminId", JsValues.string(superAdminId));
        notes.put("competitionId", JsValues.string(competitionId));
        notes.put("teamId", teamIdText);
        notes.put("teamName", team.get("name"));
        notes.put("playerName", Js.string(body.get("firstName")) + " " + Js.string(body.get("lastName")));
        notes.put("type", "player_addition");
        notes.put("feePhase", window.get("phase"));
        notes.put("lateFeePerPlayer", TeamPayments.bson(window.get("lateFeePerPlayer")));
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("currency", "INR"); // the SDK sends currency first
        data.put("amount", TeamPayments.bson(amount * 100));
        data.put("receipt", payments.receipt(teamIdText));
        data.put("notes", notes);
        Map<String, Object> order;
        try {
            order = gateway.createOrder(data);
        } catch (RazorpayGateway.Refused e) {
            if (JsValues.truthy(e.description())) {
                throw invalid(JsValues.string(e.description()));
            }
            throw e;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        Map<String, Object> o = new LinkedHashMap<>();
        o.put("id", order.get("id"));
        o.put("amount", amount);
        o.put("currency", "INR");
        out.put("order", o);
        out.put("razorpayKeyId", properties.razorpay().keyId());
        Map<String, Object> t = new LinkedHashMap<>();
        t.put("_id", team.get("_id"));
        t.put("name", team.get("name"));
        out.put("team", t);
        Map<String, Object> who = new LinkedHashMap<>();
        who.put("firstName", body.get("firstName"));
        who.put("lastName", body.get("lastName"));
        out.put("playerData", who);
        Map<String, Object> fee = new LinkedHashMap<>();
        fee.put("phase", window.get("phase"));
        fee.put("isLate", window.get("isLate"));
        fee.put("lateFeePerPlayer", window.get("lateFeePerPlayer"));
        fee.put("dueBy", TeamPayments.date(window.get("dueBy")));
        fee.put("closesAt", TeamPayments.date(window.get("closesAt")));
        out.put("fee", fee);
        return out;
    }

    /**
     * {@code verifyPaymentAndAddPlayer(superAdminId, playerData, payment)}: the checkout's answer checked with Razorpay
     * (signature, status, order, the order's meet, not used before, the amount at the moment paid), then the athlete
     * added and the add's transaction completed with the payment.
     */
    public Map<String, Object> verify(Object superAdminId, @Nullable Object playerData, @Nullable Object payment) {
        Object orderId = JsValues.get(payment, "razorpay_order_id");
        Object paymentId = JsValues.get(payment, "razorpay_payment_id");
        Object signature = JsValues.get(payment, "razorpay_signature");
        if (!JsValues.truthy(orderId) || !JsValues.truthy(paymentId) || !JsValues.truthy(signature)) {
            throw invalid("Missing required payment details");
        }
        String order = JsValues.string(orderId);
        String paid = JsValues.string(paymentId);
        if (!gateway.signatureValid(order, paid, JsValues.string(signature))) {
            throw invalid("Payment verification failed: Invalid signature");
        }
        Map<String, Object> details = gateway.fetchPayment(paid);
        if (!List.of("captured", "authorized").contains(details.get("status"))) {
            throw invalid("Payment " + Js.string(details.get("status")) + ". Please try again or contact support.");
        }
        if (!strictEquals(details.get("order_id"), orderId)) {
            throw invalid("Payment verification failed: Order mismatch");
        }
        if (!(playerData instanceof Map<?, ?> rawData)) {
            // playerData.competitionId on undefined: Node's TypeError, a 500
            throw new IllegalStateException("Cannot read properties of undefined (reading 'competitionId')");
        }
        Map<String, Object> input = new LinkedHashMap<>();
        rawData.forEach((k, v) -> input.put(String.valueOf(k), v));
        Object notes = gateway.fetchOrder(order).get("notes");
        Object noted = notes instanceof Map<?, ?> m ? m.get("competitionId") : null;
        Object wanted = input.get("competitionId");
        if (!(noted == null ? "" : JsValues.string(noted)).equals(wanted == null ? "" : JsValues.string(wanted))) {
            throw invalid("Payment verification failed: this payment was made for a different registration");
        }
        if (compat.findOne(
                                mongo.getDb(),
                                "Competition",
                                compat.notDeleted("Competition", Map.of("registeredTeams.paymentId", paid)),
                                null)
                        != null
                || compat.findOne(
                                mongo.getDb(),
                                "Transaction",
                                compat.notDeleted("Transaction", Map.of("metadata.razorpay_payment_id", paid)),
                                null)
                        != null) {
            throw invalid("Payment verification failed: this payment has already been used");
        }
        Document competition = meet(wanted);
        if (competition == null) {
            throw notFound("Competition not found");
        }
        double createdAt = Js.num(details.get("created_at"));
        Js.JsDateValue paidAt = new Js.JsDateValue(Double.isFinite(createdAt) ? createdAt * 1000 : clock.millis());
        Map<String, Object> window = Fees.resolveFeeWindow(competition, paidAt, clock.millis());
        double expected = Fees.calculatePlayerAdditionAmount(input, competition, paidAt, clock.millis()) * 100;
        if (!(details.get("amount") instanceof Number n) || n.doubleValue() != expected) {
            throw invalid("Payment verification failed: Amount mismatch");
        }
        Map<String, Object> player = add(input, superAdminId);

        Map<String, Object> which = new LinkedHashMap<>();
        which.put("player", player.get("id"));
        which.put("competition", wanted);
        which.put("team", input.get("teamId"));
        Document tx = compat.findOne(mongo.getDb(), "Transaction", which, null);
        if (tx != null) {
            Map<String, Object> metadata = new LinkedHashMap<>();
            if (tx.get("metadata") instanceof Map<?, ?> existing) {
                existing.forEach((k, v) -> metadata.put(String.valueOf(k), v));
            }
            metadata.put("razorpay_order_id", orderId);
            metadata.put("razorpay_payment_id", paymentId);
            metadata.put("razorpay_signature", signature);
            metadata.put("razorpay_status", details.get("status"));
            putDefined(metadata, "payment_method", details.get("method"));
            metadata.put("feePhase", window.get("phase"));
            metadata.put("lateFeePerPlayer", TeamPayments.bson(window.get("lateFeePerPlayer")));
            metadata.put("verifiedAt", new Date(clock.millis()));
            metadata.put("verified", true);
            Map<String, Object> set = new LinkedHashMap<>();
            set.put("amount", TeamPayments.bson(Js.num(details.get("amount")) / 100));
            set.put("paymentStatus", "completed");
            set.put("metadata", metadata);
            compat.findOneAndUpdate(mongo.getDb(), "Transaction", Map.of("_id", tx.get("_id")), Map.of("$set", set));
        }
        Map<String, Object> out = new LinkedHashMap<>(player);
        out.put("verified", true);
        out.put("payment", payment);
        return out;
    }

    // ---- shared
    // ------------------------------------------------------------------------------------------------------

    /** competitionRepository.findById(id): the live meet, or null (no id: none). */
    private @Nullable Document meet(@Nullable Object id) {
        if (!JsValues.truthy(id)) {
            return null;
        }
        return compat.findOne(mongo.getDb(), "Competition", compat.notDeleted("Competition", Map.of("_id", id)), null);
    }

    /** teamRepository.findById(id). */
    private @Nullable Document team(@Nullable Object id) {
        if (!JsValues.truthy(id)) {
            return null;
        }
        return compat.findOne(mongo.getDb(), "Team", compat.notDeleted("Team", Map.of("_id", id)), null);
    }

    /** {@code _findRegisteredTeam(competition, teamId)}: by the team's id or the registration's own. */
    private static @Nullable Document registeredTeam(Document competition, @Nullable Object teamId) {
        if (!JsValues.truthy(teamId)) {
            return null;
        }
        for (Object rt : list(competition.get("registeredTeams"))) {
            if (rt instanceof Document d
                    && (strictEquals(idText(d.get("team")), teamId) || strictEquals(idText(d.get("_id")), teamId))) {
                return d;
            }
        }
        return null;
    }

    /** {@code _canonicalTeamId(registeredTeam, requestedTeamId)}. */
    private static @Nullable Object canonicalTeamId(Document registered, @Nullable Object teamId) {
        return JsValues.truthy(registered.get("team")) ? JsValues.string(registered.get("team")) : teamId;
    }

    private void assertRoom(
            Document competition,
            Document registered,
            @Nullable Object gender,
            @Nullable Object ageGroup,
            String team) {
        if (!TeamChampionship.hasRoomInSquad(
                rulebooks.current(),
                competition.get("maxTeamSize"),
                registered.get("players"),
                gender,
                ageGroup,
                null)) {
            throw invalid("This competition allows at most " + Js.string(competition.get("maxTeamSize"))
                    + " players per age group, and " + team + "'s " + Js.string(gender) + " " + Js.string(ageGroup)
                    + " is full");
        }
    }

    private static @Nullable String idText(@Nullable Object id) {
        return id == null ? null : JsValues.string(id);
    }

    private static boolean strictEquals(@Nullable Object a, @Nullable Object b) {
        return a instanceof Number x && b instanceof Number y
                ? x.doubleValue() == y.doubleValue()
                : Objects.equals(a, b);
    }

    private static String fullName(Map<?, ?> doc) {
        List<String> parts = new ArrayList<>();
        for (String k : List.of("firstName", "lastName")) {
            if (JsValues.truthy(doc.get(k))) {
                parts.add(JsValues.string(doc.get(k)));
            }
        }
        return String.join(" ", parts).strip();
    }

    private static void putDefined(Map<String, Object> to, String key, @Nullable Object value) {
        if (value != null) {
            to.put(key, value);
        }
    }

    private static List<?> list(@Nullable Object v) {
        return v instanceof List<?> l ? l : List.of();
    }

    private static ApiException invalid(String message) {
        return ApiException.of(ErrorCode.VALIDATION_ERROR, message, Map.of());
    }

    /** NotFoundError(resource): Node adds " not found" to whatever it is given. */
    private static ApiException notFound(String resource) {
        return ApiException.of(ErrorCode.NOT_FOUND, resource + " not found", Map.of());
    }
}
