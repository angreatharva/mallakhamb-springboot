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
import com.mallakhamb.platform.json.JsJson;
import com.mallakhamb.platform.json.JsStrings;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.mongo.MongooseCompat;
import com.mallakhamb.platform.security.DataEncryption;
import com.mallakhamb.platform.web.body.V8Json;
import com.mongodb.ClientSessionOptions;
import com.mongodb.client.ClientSession;
import com.mongodb.client.MongoDatabase;
import com.mongodb.client.model.UpdateOptions;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import org.bson.Document;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.mongodb.MongoDatabaseFactory;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Service;

/**
 * super-admin.service.js {@code addPlayer}, {@code createPlayerPaymentOrder} and {@code verifyPaymentAndAddPlayer}: the
 * Super Admin adds an athlete to an entry, free or through a Razorpay checkout priced per athlete, which the webhook
 * finishes when the browser never comes back.
 */
@Service
public class PlayerAdditions {

    private static final Logger log = LoggerFactory.getLogger(PlayerAdditions.class);
    private static final List<String> EMAIL_TYPES = List.of("self", "guardian", "none");

    private final MongoTemplate mongo;
    private final MongooseCompat compat;
    private final PlayerAccounts accounts;
    private final EntryService entries;
    private final Notifications notifications;
    private final RazorpayGateway gateway;
    private final TeamPayments payments;
    private final DataEncryption encryption;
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
            DataEncryption encryption,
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
        this.encryption = encryption;
        this.rulebooks = rulebooks;
        this.properties = properties;
        this.clock = clock;
    }

    // ---- adding
    // ------------------------------------------------------------------------------------------------------

    /** What {@link #prepare} settled: the meet, the team with its coach populated, the player to store, their address. */
    private record Prepared(
            Document competition,
            Document team,
            Map<String, Object> player,
            @Nullable String address) {}

    /** The verified payment an add is for: the amount in rupees and what its transaction keeps. */
    private record Payment(Object amount, Map<String, Object> metadata) {}

    /**
     * {@code _prepareNewPlayer(form, superAdminId)}: every rule a new player must pass, and the document to store. Used
     * before the payment and again when adding.
     */
    private Prepared prepare(Map<String, Object> body, @Nullable Object superAdminId) {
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
            throw invalid(NOT_IN_MEET);
        }
        Object canonicalTeamId = canonicalTeamId(registered, teamId);
        Document team = team(canonicalTeamId);
        if (team == null) {
            throw notFound("Team not found");
        }
        compat.populate(mongo.getDb(), "Team", team, "coach");
        boolean offered = false;
        for (Object g : list(competition.get("ageGroups"))) {
            offered |= strictEquals(JsValues.get(g, "gender"), gender)
                    && strictEquals(JsValues.get(g, "ageGroup"), ageGroup);
        }
        if (!offered) {
            throw invalid("Age group " + shown(body, "ageGroup") + " for " + shown(body, "gender")
                    + " is not available in this competition");
        }
        assertRoom(competition, registered, gender, ageGroup, Js.string(team.get("name")));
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
        return new Prepared(competition, team, data, address);
    }

    /** {@code addPlayer(body, superAdminId)}: a player added free of charge. */
    public Map<String, Object> add(Map<String, Object> body, @Nullable Object superAdminId) {
        return add(body, superAdminId, new Payment(0, Map.of()));
    }

    /**
     * {@code addPlayer(form, superAdminId, payment)}: the player, the squad place with its paid entry, and the
     * transaction, in one database transaction. With a payment, the unique {@code razorpay_payment_id} then lets the
     * browser and the webhook race and still add the player exactly once.
     */
    private Map<String, Object> add(Map<String, Object> body, @Nullable Object superAdminId, Payment payment) {
        Prepared p = prepare(body, superAdminId);
        Object gender = body.get("gender");
        Object ageGroup = body.get("ageGroup");
        Document team = p.team();
        Object coach = team.get("coach");
        String address = p.address();
        Map<String, Object> apparatus = new LinkedHashMap<>();
        if (body.get("apparatus") instanceof Map<?, ?> m) {
            m.forEach((k, v) -> apparatus.put(String.valueOf(k), v));
        }
        if (!JsValues.truthy(p.competition().get("legacyFinals"))) {
            // Competition II and III come from the qualification engine, never from this form
            apparatus.remove("competition_2");
            apparatus.remove("competition_3");
        }
        Document player = inTransaction(db -> {
            Document created = accounts.create(db, p.player());
            Date now = new Date(clock.millis());
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("player", created.get("_id"));
            entry.put("ageGroup", ageGroup);
            entry.put("gender", gender);
            entry.put("apparatus", apparatus);
            // Settled by the Super Admin's own payment: if the team is reopened later, not charged again
            Map<String, Object> place = new LinkedHashMap<>();
            place.put("player", created.get("_id"));
            place.put("amount", 0);
            place.put("paidAt", now);
            if (!enter(db, p.competition(), team, entry, place)) {
                throw invalid(NOT_IN_MEET);
            }
            Map<String, Object> metadata = new LinkedHashMap<>();
            String coachName = coach instanceof Map<?, ?> c ? fullName(c) : "";
            metadata.put("coachName", coachName.isEmpty() ? "Unknown Coach" : coachName);
            metadata.put("addedBy", "Super Admin");
            metadata.put("teamName", team.get("name"));
            metadata.putAll(payment.metadata());
            Map<String, Object> tx = new LinkedHashMap<>();
            tx.put("source", "superadmin");
            tx.put("type", "player_add");
            tx.put("amount", payment.amount());
            tx.put("competition", body.get("competitionId"));
            tx.put("team", team.get("_id"));
            if (coach instanceof Map<?, ?> c && c.get("_id") != null) {
                tx.put("coach", c.get("_id"));
            }
            tx.put("player", created.get("_id"));
            tx.put("paymentStatus", "completed");
            tx.put(
                    "description",
                    "Player " + Js.string(body.get("firstName")) + " " + Js.string(body.get("lastName"))
                            + " added by super admin to " + Js.string(ageGroup) + " " + Js.string(gender));
            tx.put("metadata", metadata);
            compat.insertOne(db, "Transaction", tx);
            return created;
        });

        if (address != null && !address.isEmpty()) {
            notifications.playerLoginIds(address, List.of(player), true);
        } else if (coach instanceof Map<?, ?> c && c.get("_id") != null) {
            Document coachDoc = compat.findById(mongo.getDb(), "Coach", c.get("_id"), null);
            if (coachDoc != null) {
                notifications.coachPlayerId(coachDoc, player, false, Js.string(team.get("name")));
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
        out.put("team", team.get("_id"));
        out.put("ageGroup", ageGroup);
        out.put("gender", gender);
        return out;
    }

    private static final String NOT_IN_MEET = "Team does not belong to the specified competition";

    /** {@code addPlayerToRegistration(...)}: the squad place and its paid entry pushed in one write, found by team. */
    private boolean enter(
            MongoDatabase db,
            Document competition,
            Document team,
            Map<String, Object> entry,
            Map<String, Object> paid) {
        Document push = new Document(
                        "registeredTeams.$[registration].players",
                        compat.castPushedEntry("Competition", "registeredTeams.players", entry))
                .append(
                        "registeredTeams.$[registration].paidEntries",
                        compat.castPushedEntry("Competition", "registeredTeams.paidEntries", paid));
        return db.getCollection("competitions")
                        .updateOne(
                                new Document("_id", competition.get("_id"))
                                        .append("isDeleted", new Document("$ne", true))
                                        .append("registeredTeams.team", team.get("_id")),
                                new Document("$push", push)
                                        .append("$set", new Document("updatedAt", new Date(clock.millis()))),
                                new UpdateOptions()
                                        .arrayFilters(List.of(new Document("registration.team", team.get("_id")))))
                        .getMatchedCount()
                > 0;
    }

    /** {@code mongoose.connection.transaction(work)}: the driver retries a transient conflict; a replica set is needed. */
    private <T> T inTransaction(Function<MongoDatabase, T> work) {
        MongoDatabaseFactory factory = mongo.getMongoDatabaseFactory();
        try (ClientSession session =
                factory.getSession(ClientSessionOptions.builder().build())) {
            MongoDatabase db = factory.withSession(session).getMongoDatabase();
            return session.withTransaction(() -> work.apply(db));
        }
    }

    // ---- the paid way
    // ------------------------------------------------------------------------------------------------

    /** {@code createPlayerPaymentOrder(superAdminId, playerData)}: everything an add would refuse is
     * refused before money moves; then the order, and the whole form saved with it (encrypted) for the webhook. */
    public Map<String, Object> createOrder(Object superAdminId, Map<String, Object> body) {
        Object competitionId = body.get("competitionId");
        Prepared p = prepare(body, superAdminId);
        accounts.validate(p.player());
        Document competition = p.competition();
        Document team = p.team();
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
        // Before the Super Admin can pay: this is how the webhook adds the player if the browser never comes back
        Map<String, Object> saved = new LinkedHashMap<>();
        saved.put("orderId", order.get("id"));
        saved.put("superAdmin", superAdminId);
        saved.put("competition", competitionId);
        saved.put("team", team.get("_id"));
        saved.put("details", encryption.encrypt(JsJson.stringify(body)));
        compat.insertOne(mongo.getDb(), ORDERS, saved);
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
        // The webhook may add the player first, or while this is running. The payment id is unique, so then this fails
        // and the player is already there.
        Map<String, Object> player;
        try {
            payments.assertPaymentNotUsed(paid);
            details = gateway.ensureCaptured(details);
            Document saved = compat.findOne(mongo.getDb(), ORDERS, Map.of("orderId", order), null);
            Map<String, Object> form = saved == null ? null : details(saved);
            player = addPaid(
                    form == null ? input : form, superAdminId, details, Map.of("razorpay_signature", signature));
        } catch (RuntimeException e) {
            Document recorded = payments.recordedPayment(paid);
            Document added = recorded == null || recorded.get("player") == null
                    ? null
                    : compat.findOne(
                            mongo.getDb(),
                            "Player",
                            compat.notDeleted("Player", Map.of("_id", recorded.get("player"))),
                            null);
            if (added == null) {
                throw e;
            }
            player = new LinkedHashMap<>();
            player.put("id", added.get("_id"));
            for (String k : List.of("firstName", "lastName", "email", "loginId", "team", "ageGroup", "gender")) {
                if (added.containsKey(k)) {
                    player.put(k, added.get(k));
                }
            }
        }
        Map<String, Object> out = new LinkedHashMap<>(player);
        out.put("verified", true);
        out.put("payment", payment);
        return out;
    }

    private static final String ORDERS = "PlayerPaymentOrder";

    /** {@code _orderDetails(order)}: the saved form, or null when it cannot be read (the key was changed). */
    @SuppressWarnings("unchecked")
    private @Nullable Map<String, Object> details(Document order) {
        String form = encryption.decrypt(order.get("details"));
        return form == null ? null : (Map<String, Object>) V8Json.parse(form);
    }

    /**
     * {@code _addPaidPlayer(form, superAdminId, payment, metadata)}: the amount checked against the price at the moment
     * Razorpay took the payment, the player added with it, and the saved form deleted.
     */
    private Map<String, Object> addPaid(
            Map<String, Object> form, @Nullable Object superAdminId, Map<?, ?> payment, Map<String, Object> more) {
        Document competition = meet(form.get("competitionId"));
        if (competition == null) {
            throw notFound("Competition not found");
        }
        Js.JsDateValue paidAt = payments.paidAt(payment);
        Map<String, Object> window = Fees.resolveFeeWindow(competition, paidAt, clock.millis());
        double expected = Fees.calculatePlayerAdditionAmount(form, competition, paidAt, clock.millis()) * 100;
        if (!(payment.get("amount") instanceof Number n) || n.doubleValue() != expected) {
            throw invalid(TeamPayments.AMOUNT_MISMATCH);
        }
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("razorpay_order_id", payment.get("order_id"));
        metadata.put("razorpay_payment_id", payment.get("id"));
        putDefined(metadata, "razorpay_status", payment.get("status"));
        putDefined(metadata, "payment_method", payment.get("method"));
        metadata.put("feePhase", window.get("phase"));
        metadata.put("lateFeePerPlayer", TeamPayments.bson(window.get("lateFeePerPlayer")));
        metadata.put("verifiedAt", new Date(clock.millis()));
        metadata.put("verified", true);
        metadata.putAll(more);
        Map<String, Object> player =
                add(form, superAdminId, new Payment(TeamPayments.bson(n.doubleValue() / 100), metadata));
        compat.deleteOne(mongo.getDb(), ORDERS, Map.of("orderId", payment.get("order_id")));
        return player;
    }

    /**
     * {@code completePlayerPayment(payment)}, the webhook's half: the player a captured payment is for added, unless the
     * browser already did. Money that cannot be used is recorded for review. False when this is no player order of ours.
     */
    boolean completePayment(Map<?, ?> payment) {
        Document order = compat.findOne(mongo.getDb(), ORDERS, Map.of("orderId", payment.get("order_id")), null);
        if (order == null) {
            return false;
        }
        if (payments.recordedPayment(payment.get("id")) != null) {
            return true;
        }
        try {
            Map<String, Object> form = details(order);
            if (form == null) {
                throw invalid("the player's details can no longer be read");
            }
            addPaid(form, order.get("superAdmin"), payment, Map.of());
        } catch (RuntimeException e) {
            if (payments.recordedPayment(payment.get("id")) != null) {
                return true; // the browser was first
            }
            // A rule refused it. Anything else (the database) is thrown, so Razorpay retries.
            if (!(e instanceof ApiException || e instanceof MongooseCompat.ValidationFailed)) {
                throw e;
            }
            log.error("Player payment needs review (orderId={}): {}", order.get("orderId"), e.getMessage());
            Map<String, Object> metadata = new LinkedHashMap<>();
            metadata.put("razorpay_order_id", payment.get("order_id"));
            putDefined(metadata, "razorpay_payment_id", payment.get("id"));
            metadata.put("reconciledAt", new Date(clock.millis()));
            metadata.put("needsReview", true);
            Map<String, Object> tx = new LinkedHashMap<>();
            tx.put("source", "superadmin");
            tx.put("type", "other");
            tx.put("competition", order.get("competition"));
            tx.put("team", order.get("team"));
            tx.put("amount", TeamPayments.bson(Js.num(payment.get("amount")) / 100));
            tx.put("paymentStatus", "completed");
            tx.put("description", "Needs review: money received but the player was not added — " + e.getMessage());
            tx.put("metadata", metadata);
            payments.recordPayment(tx);
        }
        return true;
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

    /** A form field in a message: one that was not sent reads "undefined". */
    private static String shown(Map<String, Object> form, String key) {
        return Js.string(form.containsKey(key) ? form.get(key) : Js.UNDEFINED);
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
