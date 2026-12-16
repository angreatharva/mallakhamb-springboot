package com.mallakhamb.modules.walkin.application;

import com.mallakhamb.engines.fees.Fees;
import com.mallakhamb.modules.registration.application.EntriesAdmin;
import com.mallakhamb.platform.access.CompetitionLock;
import com.mallakhamb.platform.access.CompetitionScope;
import com.mallakhamb.platform.audit.Corrections;
import com.mallakhamb.platform.error.ApiException;
import com.mallakhamb.platform.error.ErrorCode;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.mongo.MongooseCompat;
import com.mallakhamb.platform.security.auth.Principal;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.bson.Document;
import org.jspecify.annotations.Nullable;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Service;

/**
 * walk-in.service.js, a coach's entry and the forms at a meet: {@code teamStatus}, {@code unlockTeam} (through
 * team-reopen.service.js, {@link EntriesAdmin#reopenTeam}), {@code listDrafts} and {@code cancelDraft}, with the
 * service's own access checks ({@code _meetFor}, {@code _draftFor}): the meet a draft belongs to, not the token's.
 */
@Service
public class WalkInForms {

    static final String MODEL = "WalkInRegistration";

    private final MongoTemplate mongo;
    private final MongooseCompat compat;
    private final EntriesAdmin entries;
    private final WalkInDesk desk;
    private final Clock clock;

    public WalkInForms(MongoTemplate mongo, MongooseCompat compat, EntriesAdmin entries, WalkInDesk desk, Clock clock) {
        this.mongo = mongo;
        this.compat = compat;
        this.entries = entries;
        this.desk = desk;
        this.clock = clock;
    }

    private static ApiException error(ErrorCode code, String message) {
        return ApiException.of(code, message, Map.of());
    }

    /** {@code idOf(value)}: a populated document's {@code _id}, else the value, as a string; null when absent. */
    static @Nullable String idOf(@Nullable Object value) {
        Object id = value instanceof Map<?, ?> m && m.get("_id") != null ? m.get("_id") : value;
        return id == null ? null : JsValues.string(id);
    }

    static boolean sameId(@Nullable Object a, @Nullable Object b) {
        return JsValues.truthy(a) && JsValues.truthy(b) && Objects.equals(idOf(a), idOf(b));
    }

    static boolean isCoach(Principal actor) {
        return "coach".equals(actor.userType());
    }

    /** {@code _meetFor(actor, competitionId, { write })}: in this admin's scope, there, and not frozen for a write. */
    Document meetFor(Principal actor, Object competitionId, boolean write) {
        if (!isCoach(actor) && !CompetitionScope.mayActOnCompetition(actor.user(), actor.userType(), competitionId)) {
            throw error(ErrorCode.AUTHORIZATION_ERROR, "You are not assigned to this competition.");
        }
        Map<String, Object> q = new LinkedHashMap<>();
        q.put("_id", competitionId);
        Document competition = compat.findOne(mongo.getDb(), "Competition", compat.notDeleted("Competition", q), null);
        if (competition == null) {
            throw error(ErrorCode.NOT_FOUND, "Competition not found");
        }
        if (write && !CompetitionScope.isSuperAdmin(actor.user(), actor.userType())) {
            Instant locksAt = CompetitionLock.lockInstant(competition.get("endDate"));
            if (locksAt != null && clock.instant().isAfter(locksAt)) {
                throw error(
                        ErrorCode.BUSINESS_RULE_VIOLATION, "This competition has ended and can no longer be changed.");
            }
        }
        return competition;
    }

    /** {@code _draftFor(actor, draftId, { write })}: the draft and its meet; a paid or cancelled one is not written. */
    Document draftFor(Principal actor, Object draftId, boolean write) {
        Document draft = compat.findById(mongo.getDb(), MODEL, draftId, null);
        if (draft == null || (isCoach(actor) && !sameId(draft.get("coach"), actor.id()))) {
            throw error(ErrorCode.NOT_FOUND, "Walk-in registration not found");
        }
        meetFor(actor, Objects.requireNonNull(draft.get("competition")), write);
        Object status = draft.get("status");
        if (write && ("paid".equals(status) || "cancelled".equals(status))) {
            throw error(ErrorCode.BUSINESS_RULE_VIOLATION, "This registration is already " + status + ".");
        }
        return draft;
    }

    /** The meet's entry for this coach, or null. */
    static @Nullable Map<?, ?> registrationOf(Map<String, ?> competition, @Nullable Object coachId) {
        if (competition.get("registeredTeams") instanceof List<?> regs) {
            for (Object r : regs) {
                if (r instanceof Map<?, ?> m && sameId(m.get("coach"), coachId)) {
                    return m;
                }
            }
        }
        return null;
    }

    /** {@code _refuseIfSquadSubmitted(actor, draft, competition)}: a submitted squad takes no more walk-ins. */
    static void refuseIfSquadSubmitted(Principal actor, Map<String, ?> draft, Map<String, ?> competition) {
        Map<?, ?> registration = registrationOf(competition, draft.get("coach"));
        if (registration != null && JsValues.truthy(registration.get("isSubmitted"))) {
            throw ApiException.of(
                    ErrorCode.CONFLICT,
                    isCoach(actor)
                            ? "Your squad for this competition is already submitted. Contact the competition office to"
                                    + " add players to it."
                            : "This coach's team is already submitted for this competition.",
                    Map.of());
        }
    }

    static List<?> list(@Nullable Object value) {
        return value instanceof List<?> l ? l : List.of();
    }

    /**
     * {@code _squad(registration, skip)}: the squad by name, each marked paid or not, leaving out the players in
     * {@code skip}.
     */
    List<Map<String, Object>> squad(@Nullable Map<?, ?> registration, Set<String> skip) {
        List<Map<?, ?>> squad = new ArrayList<>();
        List<Object> ids = new ArrayList<>();
        for (Object e : list(registration == null ? null : registration.get("players"))) {
            if (e instanceof Map<?, ?> m && JsValues.truthy(m.get("player")) && !skip.contains(idOf(m.get("player")))) {
                squad.add(m);
                ids.add(m.get("player"));
            }
        }
        if (squad.isEmpty()) {
            return List.of();
        }
        Set<String> paid =
                Fees.paidPlayerIds(Objects.requireNonNull(registration).get("paidEntries"));
        Map<String, Document> byId = new LinkedHashMap<>();
        for (Document p :
                compat.find(mongo.getDb(), "Player", Map.of("_id", Map.of("$in", ids)), "firstName lastName loginId")) {
            byId.put(JsValues.string(p.get("_id")), p);
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<?, ?> e : squad) {
            String id = idOf(e.get("player"));
            Document p = byId.get(id);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("_id", id);
            row.put("name", p == null ? "Player" : fullName(p).replaceAll("(?i)&#x27;", "'"));
            row.put("loginId", p == null ? null : JsValues.or(p.get("loginId"), null));
            if (e.containsKey("gender")) {
                row.put("gender", e.get("gender"));
            }
            if (e.containsKey("ageGroup")) {
                row.put("ageGroup", e.get("ageGroup"));
            }
            row.put("paid", paid.contains(id));
            out.add(row);
        }
        return out;
    }

    /** {@code [firstName, lastName].filter(Boolean).join(' ')}. */
    static String fullName(Map<?, ?> person) {
        List<String> parts = new ArrayList<>();
        for (String key : List.of("firstName", "lastName")) {
            if (JsValues.truthy(person.get(key))) {
                parts.add(JsValues.string(person.get(key)));
            }
        }
        return String.join(" ", parts);
    }

    // ---- the coach's entry at a meet
    // ---------------------------------------------------------------------------------

    /** {@code teamStatus(actor, { competitionId, coachId })}: not entered, open, reopened or submitted, with the squad. */
    public Map<String, Object> teamStatus(Principal actor, Object competitionId, Object coachId) {
        Document competition = meetFor(actor, competitionId, false);
        Map<?, ?> reg = registrationOf(competition, coachId);
        Map<String, Object> window = Fees.resolveFeeWindow(competition, null, clock.millis());
        Map<String, Object> fee = new LinkedHashMap<>();
        fee.put("canPay", window.get("canPay"));
        fee.put("isLate", JsValues.truthy(window.get("isLate")));
        fee.put("lateFeePerPlayer", JsValues.or(window.get("lateFeePerPlayer"), 0));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("feeWindow", fee);
        if (reg == null) {
            out.put("registered", false);
            out.put("isSubmitted", false);
            out.put("reopened", false);
            out.put("players", 0);
            out.put("paidPlayers", 0);
            out.put("squad", List.of());
            return out;
        }
        boolean submitted = JsValues.truthy(reg.get("isSubmitted"));
        int paidPlayers = list(reg.get("paidEntries")).size();
        out.put("registered", true);
        out.put("isSubmitted", submitted);
        out.put("reopened", !submitted && paidPlayers > 0);
        out.put("paymentStatus", JsValues.or(reg.get("paymentStatus"), null));
        out.put("paymentAmount", reg.get("paymentAmount"));
        out.put("players", list(reg.get("players")).size());
        out.put("paidPlayers", paidPlayers);
        out.put("squad", squad(reg, new HashSet<>()));
        return out;
    }

    /**
     * {@code unlockTeam(actor, { competitionId, coachId, reason })}: a submitted team reopened while the meet takes
     * entries, everyone paid for kept as paid; the coach's submitted forms are finished.
     */
    public Map<String, Object> unlockTeam(
            Principal actor, Object competitionId, Object coachId, @Nullable Object reason) {
        if (isCoach(actor)) {
            throw error(ErrorCode.AUTHORIZATION_ERROR, "Only the competition office can unlock a team.");
        }
        String why = Corrections.requireReason(reason);
        Document competition = meetFor(actor, competitionId, true);
        if (!Boolean.TRUE.equals(
                Fees.resolveFeeWindow(competition, null, clock.millis()).get("canPay"))) {
            throw error(
                    ErrorCode.BUSINESS_RULE_VIOLATION,
                    "This competition is not taking entries right now, so the team cannot be unlocked to add players.");
        }
        Map<?, ?> reg = registrationOf(competition, coachId);
        if (reg == null) {
            throw error(ErrorCode.NOT_FOUND, "This coach's team entry not found");
        }
        if (!JsValues.truthy(reg.get("isSubmitted"))) {
            throw ApiException.of(ErrorCode.CONFLICT, "This team is already open.", Map.of("reason", "NOT_SUBMITTED"));
        }
        boolean superAdmin = CompetitionScope.isSuperAdmin(actor.user(), actor.userType());
        Object name = actor.user().get("name");
        Map<String, Object> result = entries.reopenTeam(
                new Corrections.Actor(
                        Objects.requireNonNull(actor.id()),
                        name == null ? null : JsValues.string(name),
                        superAdmin ? "superadmin" : "admin"),
                competition,
                coachId,
                why,
                "walk-in-desk");
        Map<String, Object> filter = new LinkedHashMap<>();
        filter.put("competition", competitionId);
        filter.put("coach", coachId);
        filter.put("status", "submitted");
        finish(filter);
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("coach", JsValues.string(coachId));
        details.put("team", JsValues.string(idOf(reg.get("team"))));
        details.put("paidPlayers", result.get("paidPlayers"));
        details.put("reason", why);
        desk.audit(actor, "WALK_IN_TEAM_UNLOCKED", "competition", competitionId, details);
        Map<String, Object> out = new LinkedHashMap<>(result);
        out.put("status", teamStatus(actor, competitionId, coachId));
        return out;
    }

    /** {@code updateMany(filter, { $set: { status: 'paid', paidAt: new Date() } })}: forms whose money is in. */
    private void finish(Map<String, Object> filter) {
        Map<String, Object> set = new LinkedHashMap<>();
        set.put("status", "paid");
        set.put("paidAt", new Date(clock.millis()));
        compat.updateMany(mongo.getDb(), MODEL, filter, Map.of("$set", set));
    }

    // ---- the forms
    // ---------------------------------------------------------------------------------------------------

    /** {@code listDrafts(actor, competitionId)}: every unfinished form at the meet, newest first. */
    public List<Map<String, Object>> listDrafts(Principal actor, Object competitionId) {
        Document competition = meetFor(actor, competitionId, false);
        List<Object> paidCoaches = new ArrayList<>();
        for (Object r : list(competition.get("registeredTeams"))) {
            if (r instanceof Map<?, ?> m && JsValues.truthy(m.get("isSubmitted"))) {
                paidCoaches.add(m.get("coach"));
            }
        }
        Map<String, Object> paid = new LinkedHashMap<>();
        paid.put("competition", competitionId);
        paid.put("status", "submitted");
        paid.put("coach", Map.of("$in", paidCoaches));
        finish(paid);
        Map<String, Object> q = new LinkedHashMap<>();
        q.put("competition", competitionId);
        q.put("status", Map.of("$in", List.of("draft", "submitted")));
        if (isCoach(actor)) {
            q.put("coach", actor.id());
        }
        List<Document> drafts = compat.find(mongo.getDb(), MODEL, q, null, new Document("updatedAt", -1), 0, 0);
        compat.populate(mongo.getDb(), MODEL, drafts, "coach", "firstName lastName email");
        compat.populate(mongo.getDb(), MODEL, drafts, "team", "name");
        List<Map<String, Object>> out = new ArrayList<>();
        for (Document d : drafts) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("_id", d.get("_id"));
            m.put("status", d.get("status"));
            if (d.get("coach") instanceof Map<?, ?> c) {
                Map<String, Object> coach = new LinkedHashMap<>();
                coach.put("_id", c.get("_id"));
                coach.put("name", fullName(c));
                if (c.containsKey("email")) {
                    coach.put("email", c.get("email"));
                }
                m.put("coach", coach);
            } else {
                m.put("coach", null);
            }
            if (d.get("team") instanceof Map<?, ?> t) {
                Map<String, Object> team = new LinkedHashMap<>();
                team.put("_id", t.get("_id"));
                if (t.containsKey("name")) {
                    team.put("name", t.get("name"));
                }
                m.put("team", team);
            } else {
                m.put("team", null);
            }
            m.put("rows", list(d.get("rows")).size());
            m.put("updatedAt", d.get("updatedAt"));
            out.add(m);
        }
        return out;
    }

    /** {@code cancelDraft(actor, draftId)}: discarded, unless a player was already registered from it. */
    public Map<String, Object> cancelDraft(Principal actor, String draftId) {
        Document draft = draftFor(actor, draftId, true);
        for (Object row : list(draft.get("rows"))) {
            if (row instanceof Map<?, ?> r && JsValues.truthy(r.get("player"))) {
                throw error(
                        ErrorCode.BUSINESS_RULE_VIOLATION,
                        "Players from this form are already registered; it cannot be cancelled. Finish it, or remove"
                                + " the players from the coach's entry.");
            }
        }
        compat.findOneAndUpdate(
                mongo.getDb(), MODEL, Map.of("_id", draftId), Map.of("$set", Map.of("status", "cancelled")));
        desk.audit(
                actor,
                "WALK_IN_DRAFT_CANCELLED",
                "competition",
                Objects.requireNonNull(draft.get("competition")),
                Map.of("draft", draftId));
        return Map.of("cancelled", true);
    }
}
