package com.mallakhamb.engines.fees;

import com.mallakhamb.engines.js.Js;
import com.mallakhamb.engines.js.JsSort;
import com.mallakhamb.engines.js.JsTypeError;
import com.mallakhamb.engines.js.JsValidationError;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * Entry fees (payment.config.js): the fee window of a competition (opens, due, closes; the late fee), a player's fee
 * (the base fee and each apparatus's add-on), a team's payment, the paid entries after a payment, and the discount
 * code. These are product rules, not the COP's: no rulebook. "Now" comes from the caller's clock ({@code nowMillis}),
 * as Node's default {@code new Date()} does. Inputs and outputs are JS values ({@link Js}); held to
 * {@code golden/<edition>/fees/*.jsonl}.
 */
public final class Fees {

    /** DISCOUNT_PERCENT. */
    static final double DISCOUNT_PERCENT = 100;

    private Fees() {}

    // ---- dates ---------------------------------------------------------------------------------------------------

    /** day-boundary.util.js {@code toDate(value)}: a valid date, or null (blank or unreadable). */
    static Js.@Nullable JsDateValue toDate(@Nullable Object value) {
        if (Js.isNullish(value) || "".equals(value)) {
            return null;
        }
        Js.JsDateValue d = value instanceof Js.JsDateValue v ? v : Js.newDate(value);
        return d.isValid() ? d : null;
    }

    private static Js.JsDateValue utcTime(Js.JsDateValue d, int h, int m, int s, int ms) {
        ZonedDateTime z = Instant.ofEpochMilli((long) d.time()).atZone(ZoneOffset.UTC);
        return new Js.JsDateValue(z.withHour(h)
                .withMinute(m)
                .withSecond(s)
                .withNano(ms * 1_000_000)
                .toInstant()
                .toEpochMilli());
    }

    /** {@code endOfUtcDay(date)}. */
    static Js.JsDateValue endOfUtcDay(Js.JsDateValue d) {
        return utcTime(d, 23, 59, 59, 999);
    }

    /** {@code startOfUtcDay(date)}. */
    static Js.JsDateValue startOfUtcDay(Js.JsDateValue d) {
        return utcTime(d, 0, 0, 0, 0);
    }

    // ---- the window ----------------------------------------------------------------------------------------------

    /**
     * {@code resolveFeeWindow(competition, at)}: {@code {opensAt, dueBy, closesAt, phase, isLate, canPay,
     * lateFeePerPlayer}}. Not open before the opening day; closed after the end date; late (with the late fee) after
     * the due date; otherwise regular.
     */
    public static Map<String, Object> resolveFeeWindow(
            @Nullable Object competition, @Nullable Object at, double nowMillis) {
        Js.JsDateValue given = toDate(Js.isUndefined(at) ? new Js.JsDateValue(nowMillis) : at);
        double now = given != null ? given.time() : nowMillis;
        Js.JsDateValue openDate = toDate(Js.get(competition, "registrationOpenDate"));
        Js.JsDateValue dueDate = toDate(Js.get(competition, "feeDueDate"));
        Js.JsDateValue endDate = toDate(Js.get(competition, "endDate"));
        Js.JsDateValue opensAt = openDate == null ? null : startOfUtcDay(openDate);
        Js.JsDateValue dueBy = dueDate == null ? null : endOfUtcDay(dueDate);
        Js.JsDateValue closesAt = endDate == null ? null : endOfUtcDay(endDate);
        double rawLateFee = Js.toNumber(Js.get(competition, "lateFee"));
        double lateFee = Double.isFinite(rawLateFee) && rawLateFee > 0 ? rawLateFee : 0;
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("opensAt", opensAt);
        out.put("dueBy", dueBy);
        out.put("closesAt", closesAt);
        if (opensAt != null && now < opensAt.time()) {
            phase(out, "not_open", false, false, 0);
        } else if (closesAt != null && now > closesAt.time()) {
            phase(out, "closed", false, false, 0);
        } else if (dueBy != null && now > dueBy.time()) {
            phase(out, "late", true, true, lateFee);
        } else {
            phase(out, "regular", false, true, 0);
        }
        return out;
    }

    private static void phase(Map<String, Object> out, String phase, boolean late, boolean canPay, double lateFee) {
        out.put("phase", phase);
        out.put("isLate", late);
        out.put("canPay", canPay);
        out.put("lateFeePerPlayer", lateFee);
    }

    public static double lateFeePerPlayer(@Nullable Object competition, @Nullable Object at, double nowMillis) {
        return Js.num(resolveFeeWindow(competition, at, nowMillis).get("lateFeePerPlayer"));
    }

    /** {@code assertPaymentWindowOpen(competition, at)}: the window when payment is open, else a ValidationError. */
    public static Map<String, Object> assertPaymentWindowOpen(
            @Nullable Object competition, @Nullable Object at, double nowMillis) {
        Map<String, Object> window = resolveFeeWindow(competition, at, nowMillis);
        if (Boolean.TRUE.equals(window.get("canPay"))) {
            return window;
        }
        if ("not_open".equals(window.get("phase"))) {
            throw new JsValidationError("Registration for this competition opens on " + day(window.get("opensAt"))
                    + ". Payment is not accepted yet.");
        }
        throw new JsValidationError("Registration for this competition closed at the end of "
                + day(window.get("closesAt")) + ". Payment is no longer accepted.");
    }

    private static String day(@Nullable Object date) {
        return com.mallakhamb.kernel.time.JsDate.toJson(
                        (long) ((Js.JsDateValue) java.util.Objects.requireNonNull(date)).time())
                .substring(0, 10);
    }

    // ---- a player's fee ------------------------------------------------------------------------------------------

    /** {@code requireCompetitionPlayerFeePerPlayer(fee)}: a number 0 or more, or a ValidationError. */
    static double perPlayerFee(@Nullable Object fee) {
        String message = "This competition does not have a valid per-player fee. Set it when creating or editing the"
                + " competition.";
        if (Js.isNullish(fee) || "".equals(fee)) {
            throw new JsValidationError(message);
        }
        double n = Js.toNumber(fee);
        if (!Double.isFinite(n) || n < 0) {
            throw new JsValidationError(message);
        }
        return n;
    }

    /** apparatus.util.js {@code apparatusList(value)} without a competition type. */
    static List<String> apparatusList(@Nullable Object value) {
        if (value instanceof String || value instanceof List<?>) {
            return toList(value);
        }
        if (value instanceof Map<?, ?> m) {
            List<String> out = new ArrayList<>();
            m.values().forEach(v -> out.addAll(toList(v)));
            return out;
        }
        return new ArrayList<>();
    }

    private static List<String> toList(@Nullable Object value) {
        List<String> out = new ArrayList<>();
        if (value instanceof String s) {
            String t = com.mallakhamb.kernel.text.JsString.trim(s);
            if (!t.isEmpty()) {
                out.add(t);
            }
        } else if (value instanceof List<?> l) {
            for (Object e : l) {
                if (e instanceof String s
                        && !com.mallakhamb.kernel.text.JsString.trim(s).isEmpty()) {
                    out.add(com.mallakhamb.kernel.text.JsString.trim(s));
                }
            }
        }
        return out;
    }

    /** {@code calculatePlayerFee(player, competition)}: the base fee plus each chosen apparatus's add-on, once each. */
    public static double calculatePlayerFee(@Nullable Object player, @Nullable Object competition) {
        if (Js.isNullish(competition)) {
            throw JsTypeError.readOf(competition, "playerFee");
        }
        double total = perPlayerFee(Js.get(competition, "playerFee"));
        List<String> chosen = apparatusList(Js.get(player, "apparatus"));
        if (chosen.isEmpty()) {
            return total;
        }
        Object fees = Js.get(competition, "apparatusFees");
        for (String app : new LinkedHashSet<>(chosen)) {
            Object fee = Js.truthy(fees) ? Js.get(fees, app) : Js.UNDEFINED;
            if (!Js.isNullish(fee)) {
                double addon = Js.toNumber(fee);
                if (!Double.isNaN(addon)) {
                    total += addon;
                }
            }
        }
        return total;
    }

    /** {@code calculatePlayerAdditionAmount(player, competition, at)}: the fee plus the late fee now. */
    public static double calculatePlayerAdditionAmount(
            @Nullable Object player, @Nullable Object competition, @Nullable Object at, double nowMillis) {
        return calculatePlayerFee(player, competition) + lateFeePerPlayer(competition, at, nowMillis);
    }

    // ---- a team's payment ----------------------------------------------------------------------------------------

    /** {@code entryPlayerId(entry)}: the entry's player id as a string (a populated player's {@code _id}), or null. */
    static @Nullable String entryPlayerId(@Nullable Object entry) {
        Object p = Js.get(entry, "player");
        Object id = Js.truthy(p) && p instanceof Map<?, ?> && !Js.isUndefined(Js.get(p, "_id")) ? Js.get(p, "_id") : p;
        return Js.isNullish(id) ? null : Js.string(id);
    }

    public static Set<String> paidPlayerIds(@Nullable Object paidEntries) {
        Set<String> out = new LinkedHashSet<>();
        for (Object e : Js.truthy(paidEntries) && paidEntries instanceof List<?> l ? l : List.of()) {
            String id = entryPlayerId(e);
            if (id != null && !id.isEmpty()) {
                out.add(id);
            }
        }
        return out;
    }

    /**
     * {@code ageGenderBreakdown(registeredTeams)}: entries per age group and gender with how many are paid (a team
     * completed before {@code paidEntries} existed counts all its players paid), sorted by {@code localeCompare}.
     */
    public static List<Object> ageGenderBreakdown(
            @Nullable Object registeredTeams, JsSort.Comparator<String> localeCompare) {
        Map<String, Map<String, Object>> rows = new LinkedHashMap<>();
        for (Object team : list(registeredTeams)) {
            Set<String> paid = paidPlayerIds(Js.get(team, "paidEntries"));
            boolean legacyPaid = "completed".equals(Js.get(team, "paymentStatus")) && paid.isEmpty();
            for (Object entry : list(Js.get(team, "players"))) {
                String key = Js.string(Js.get(entry, "ageGroup")) + "|" + Js.string(Js.get(entry, "gender"));
                Map<String, Object> row = rows.get(key);
                if (row == null) {
                    row = new LinkedHashMap<>();
                    for (String k : List.of("ageGroup", "gender")) {
                        Object v = Js.get(entry, k);
                        if (!Js.isUndefined(v)) { // JSON.stringify drops undefined
                            row.put(k, v);
                        }
                    }
                    row.put("total", 0.0);
                    row.put("paid", 0.0);
                    rows.put(key, row);
                }
                row.put("total", Js.toNumber(row.get("total")) + 1);
                if (legacyPaid || paid.contains(entryPlayerId(entry))) {
                    row.put("paid", Js.toNumber(row.get("paid")) + 1);
                }
            }
        }
        List<Object> out = new ArrayList<>(rows.values());
        JsSort.sort(out, (a, b) -> {
            double c = localeCompare.compare(Js.string(Js.get(a, "ageGroup")), Js.string(Js.get(b, "ageGroup")));
            return c != 0 ? c : localeCompare.compare(Js.string(Js.get(a, "gender")), Js.string(Js.get(b, "gender")));
        });
        return out;
    }

    /**
     * {@code vacatedPaidEntries(players, paidEntries)}: paid places left by players removed after the team paid, the
     * {@code paidEntries} whose player is no longer in the squad (owner 2026-12-09).
     */
    public static List<Object> vacatedPaidEntries(@Nullable Object players, @Nullable Object paidEntries) {
        Set<String> inSquad = new LinkedHashSet<>();
        for (Object entry : list(players)) {
            String id = entryPlayerId(entry);
            if (id != null && !id.isEmpty()) {
                inSquad.add(id);
            }
        }
        List<Object> out = new ArrayList<>();
        for (Object e : list(paidEntries)) {
            String id = entryPlayerId(e);
            if (id != null && !id.isEmpty() && !inSquad.contains(id)) {
                out.add(e);
            }
        }
        return out;
    }

    /**
     * {@code unpaidPlayers(players, paidEntries)}: the entries that still owe their fee. A paid player is never charged
     * again, and each vacated paid place covers the next new player for free (owner 2026-12-09).
     */
    public static List<Object> unpaidPlayers(@Nullable Object players, @Nullable Object paidEntries) {
        Set<String> paid = paidPlayerIds(paidEntries);
        List<Object> notPaid = new ArrayList<>();
        for (Object entry : list(players)) {
            if (!paid.contains(entryPlayerId(entry))) {
                notPaid.add(entry);
            }
        }
        int free = vacatedPaidEntries(players, paidEntries).size();
        return free >= notPaid.size() ? new ArrayList<>() : new ArrayList<>(notPaid.subList(free, notPaid.size()));
    }

    private static List<?> list(@Nullable Object value) {
        return Js.truthy(value) && value instanceof List<?> l ? l : List.of();
    }

    /** {@code calculateTeamPaymentAmount(players, competition, at, paidEntries)}: what the unpaid entries owe now. */
    public static double calculateTeamPaymentAmount(
            @Nullable Object players,
            @Nullable Object competition,
            @Nullable Object at,
            @Nullable Object paidEntries,
            double nowMillis) {
        List<Object> owing = unpaidPlayers(players, Js.isUndefined(paidEntries) ? List.of() : paidEntries);
        if (owing.isEmpty()) {
            return 0;
        }
        double lateFee = lateFeePerPlayer(competition, at, nowMillis);
        double total = 0;
        for (Object player : owing) {
            total += calculatePlayerFee(player, competition) + lateFee;
        }
        return total;
    }

    /** {@code e.player?._id ?? e.player}. */
    private static @Nullable Object playerRef(@Nullable Object e) {
        Object p = Js.get(e, "player");
        Object id = Js.get(p, "_id");
        return Js.isNullish(id) ? p : id;
    }

    /** {@code copy(e)}: {@code {player: e.player?._id ?? e.player, amount, paidAt}}. */
    private static Map<String, Object> copyPaid(@Nullable Object e) {
        if (Js.isNullish(e)) {
            throw JsTypeError.readOf(e, "player");
        }
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("player", playerRef(e));
        row.put("amount", Js.get(e, "amount"));
        row.put("paidAt", Js.get(e, "paidAt"));
        return row;
    }

    /**
     * {@code paidEntriesAfterPayment(players, paidEntries, competition, at)}: the paid players still in the squad; each
     * new player takes over a vacated paid place (its amount and date) while any are left, the rest get their fee now
     * (0 when it cannot be priced) and {@code at}; vacated places nobody took stay as the record.
     */
    public static List<Object> paidEntriesAfterPayment(
            @Nullable Object players,
            @Nullable Object paidEntries,
            @Nullable Object competition,
            @Nullable Object at,
            double nowMillis) {
        Object when = Js.isUndefined(at) ? new Js.JsDateValue(nowMillis) : at;
        List<Object> vacated = vacatedPaidEntries(players, paidEntries);
        List<Object> kept = new ArrayList<>();
        for (Object e : list(paidEntries)) {
            boolean isVacated = false;
            for (Object v : vacated) {
                isVacated |= v == e; // Array.prototype.includes: the same entry object
            }
            if (!isVacated) {
                kept.add(copyPaid(e));
            }
        }
        Set<String> paid = paidPlayerIds(paidEntries);
        int i = 0;
        for (Object entry : list(players)) {
            String id = entryPlayerId(entry);
            if (id == null || id.isEmpty() || paid.contains(id)) {
                continue;
            }
            Object place = i < vacated.size() ? vacated.get(i) : null;
            i++;
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("player", playerRef(entry));
            if (place != null) {
                row.put("amount", Js.get(place, "amount"));
                row.put("paidAt", Js.get(place, "paidAt"));
            } else {
                double fee;
                try {
                    fee = calculatePlayerFee(entry, competition) + lateFeePerPlayer(competition, when, nowMillis);
                } catch (RuntimeException ex) {
                    fee = 0;
                }
                row.put("amount", fee);
                row.put("paidAt", when);
            }
            kept.add(row);
        }
        for (int v = i; v < vacated.size(); v++) {
            kept.add(copyPaid(vacated.get(v)));
        }
        return kept;
    }

    // ---- the discount code ---------------------------------------------------------------------------------------

    /** {@code isDiscountCodeValid(submitted, config)}: enabled exactly, both non-empty, equal by SHA-256 digest. */
    public static boolean isDiscountCodeValid(@Nullable Object submitted, @Nullable Object config) {
        if (!Js.truthy(config) || !Boolean.TRUE.equals(Js.get(config, "enabled"))) {
            return false;
        }
        Object c = Js.get(config, "code");
        String expected = Js.string(Js.isNullish(c) ? "" : c);
        String given = Js.string(Js.isNullish(submitted) ? "" : submitted);
        if (expected.isEmpty() || given.isEmpty()) {
            return false;
        }
        return MessageDigest.isEqual(sha256(given), sha256(expected));
    }

    private static byte[] sha256(String s) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** {@code applyDiscountCode(amount, code, config)}: {@code {applied, percent, originalAmount, discountAmount, payableAmount}}. */
    public static Map<String, Object> applyDiscountCode(
            @Nullable Object amount, @Nullable Object submittedCode, @Nullable Object config) {
        double n = Js.toNumber(amount);
        double original = Double.isFinite(n) ? n : 0;
        Map<String, Object> out = new LinkedHashMap<>();
        if (!isDiscountCodeValid(submittedCode, config)) {
            out.put("applied", false);
            out.put("percent", 0.0);
            out.put("originalAmount", original);
            out.put("discountAmount", 0.0);
            out.put("payableAmount", original);
            return out;
        }
        double discount = (original * DISCOUNT_PERCENT) / 100;
        out.put("applied", true);
        out.put("percent", DISCOUNT_PERCENT);
        out.put("originalAmount", original);
        out.put("discountAmount", discount);
        out.put("payableAmount", original - discount);
        return out;
    }
}
