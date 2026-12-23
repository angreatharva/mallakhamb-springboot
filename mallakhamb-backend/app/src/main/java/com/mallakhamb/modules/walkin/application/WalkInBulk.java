package com.mallakhamb.modules.walkin.application;

import com.mallakhamb.engines.eligibility.Eligibility;
import com.mallakhamb.engines.fees.Fees;
import com.mallakhamb.engines.js.Js;
import com.mallakhamb.modules.identity.application.CoachTeamService;
import com.mallakhamb.modules.registration.api.CoachInvites;
import com.mallakhamb.platform.error.ApiException;
import com.mallakhamb.platform.error.ErrorCode;
import com.mallakhamb.platform.json.JsJson;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.mongo.MongooseCompat;
import com.mallakhamb.platform.security.DataEncryption;
import com.mallakhamb.platform.security.auth.Principal;
import com.mallakhamb.platform.web.body.V8Json;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import org.bson.BsonRegularExpression;
import org.bson.Document;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Service;

/**
 * walk-in.service.js, teams from one Excel sheet (docs/walk-in-excel-bulk-import/PLAN.md): {@code previewExcel} (what
 * an import would do; writes nothing), {@code startExcel} (a coach, a team, a meet entry and a form per team, one team
 * failing never stopping the others) and {@code excelReport}.
 */
@Service
public class WalkInBulk {

    private static final Logger log = LoggerFactory.getLogger(WalkInBulk.class);

    /** The password rule every account screen uses (validators/common.validator#password). */
    private static final Pattern STRONG_PASSWORD = Pattern.compile("^(?=.*[a-z])(?=.*[A-Z])(?=.*\\d).{8,}$");

    private static final String PASSWORD_RULE =
            "It needs 8 or more characters, with an upper-case letter, a lower-case letter and a number.";
    /** Sheet rows an import puts on a team's form ('check' waits there for the admin's choice). */
    private static final Set<String> IMPORTABLE = Set.of("new", "registered", "other-level", "check");

    private static final Pattern ID = Pattern.compile("^[a-f0-9]{24}$", Pattern.CASE_INSENSITIVE);
    private static final Pattern SPACE = Pattern.compile(WalkInDesk.JS_SPACE);

    private final MongoTemplate mongo;
    private final MongooseCompat compat;
    private final WalkInForms forms;
    private final WalkInDesk desk;
    private final WalkInView view;
    private final WalkInImports imports;
    private final WalkInExcel excel;
    private final CoachTeamService coachTeams;
    private final DataEncryption encryption;
    private final Clock clock;

    public WalkInBulk(
            MongoTemplate mongo,
            MongooseCompat compat,
            WalkInForms forms,
            WalkInDesk desk,
            WalkInView view,
            WalkInImports imports,
            WalkInExcel excel,
            CoachTeamService coachTeams,
            DataEncryption encryption,
            Clock clock) {
        this.mongo = mongo;
        this.compat = compat;
        this.forms = forms;
        this.desk = desk;
        this.view = view;
        this.imports = imports;
        this.excel = excel;
        this.coachTeams = coachTeams;
        this.encryption = encryption;
        this.clock = clock;
    }

    private static ApiException invalid(String message) {
        return ApiException.of(ErrorCode.VALIDATION_ERROR, message, Map.of());
    }

    // ---- the admin's answers

    /** The admin's answers: {@code c} email to coach id or "new"; {@code m} Excel row to player id or "new"; {@code d}. */
    record Answers(Map<String, String> coaches, Map<Integer, String> players, Set<Integer> swapped) {}

    private static boolean isId(@Nullable Object v) {
        return v instanceof String s && ID.matcher(s).matches();
    }

    /** {@code _choices(raw)}: reduced to what the admin may say. */
    static Answers choices(@Nullable Object raw) {
        Object value = raw;
        if (raw instanceof String s) {
            try {
                value = V8Json.parse(s);
            } catch (RuntimeException e) {
                throw invalid("The import answers could not be read");
            }
        }
        Map<String, String> coaches = new LinkedHashMap<>();
        Map<Integer, String> players = new LinkedHashMap<>();
        Set<Integer> swapped = new LinkedHashSet<>();
        Object c = JsValues.get(value, "c");
        if (c instanceof Map<?, ?> m) {
            m.forEach((k, v) -> {
                if ("new".equals(v) || isId(v)) {
                    coaches.put(String.valueOf(k).toLowerCase(Locale.ROOT), (String) v);
                }
            });
        }
        Object p = JsValues.get(value, "m");
        if (p instanceof Map<?, ?> m) {
            m.forEach((k, v) -> {
                if (String.valueOf(k).matches("^\\d+$") && ("new".equals(v) || isId(v))) {
                    players.put((int) Double.parseDouble(String.valueOf(k)), (String) v);
                }
            });
        }
        if (JsValues.get(value, "d") instanceof List<?> l) {
            for (Object d : l) {
                double n = Js.toNumber(d);
                if (Double.isFinite(n) && n == Math.rint(n)) {
                    swapped.add((int) n);
                }
            }
        }
        return new Answers(coaches, players, swapped);
    }

    // ---- small helpers

    private static String digits(@Nullable Object v) {
        return (JsValues.truthy(v) ? JsValues.string(v) : "").replaceAll("[^0-9]", "");
    }

    private static boolean phoneOk(@Nullable Object v) {
        int n = digits(v).length();
        return n >= 10 && n <= 15;
    }

    /** {@code display(v)}: a stored name with its apostrophe and ampersand entities read. */
    private static String display(@Nullable Object v) {
        return (JsValues.truthy(v) ? JsValues.string(v) : "")
                .replaceAll("(?i)&#x27;", "'")
                .replace("&amp;", "&");
    }

    private static String squash(String s) {
        return SPACE.matcher(s).replaceAll("");
    }

    /** {@code short(a)}: "Pole Mallakhamb" is "Pole". */
    private static String shortName(Object a) {
        return JsValues.string(a).replaceAll(" Mallakhamb$", "");
    }

    private static String literal(String s) {
        return s.replaceAll("[.*+?^${}()|\\[\\]\\\\]", "\\\\$0");
    }

    /** validator.js {@code escape}. */
    private static String escapeHtml(String s) {
        StringBuilder out = new StringBuilder();
        for (char c : s.toCharArray()) {
            switch (c) {
                case '&' -> out.append("&amp;");
                case '"' -> out.append("&quot;");
                case '\'' -> out.append("&#x27;");
                case '<' -> out.append("&lt;");
                case '>' -> out.append("&gt;");
                case '/' -> out.append("&#x2F;");
                case '\\' -> out.append("&#x5C;");
                case '`' -> out.append("&#96;");
                default -> out.append(c);
            }
        }
        return out.toString();
    }

    private static String digest(@Nullable Object value) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256")
                    .digest(JsJson.stringify(value).getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (byte b : hash) {
                hex.append(String.format("%02x", b));
            }
            return hex.substring(0, 32);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private @Nullable Document findCoach(String email) {
        return compat.findOne(
                mongo.getDb(),
                "Coach",
                compat.notDeleted("Coach", Map.of("email", email.toLowerCase(Locale.ROOT))),
                "+playerDefaultPassword");
    }

    private @Nullable Document coachById(Object id) {
        return compat.findById(mongo.getDb(), "Coach", id, "+playerDefaultPassword");
    }

    /** Coaches who may be this sheet's coach under another email: same name, or same phone. */
    private List<Map<String, Object>> coachLookalikes(WalkInExcel.SheetCoach coach) {
        List<Map<String, Object>> or = new ArrayList<>();
        if (!coach.firstName().isEmpty() && !coach.lastName().isEmpty()) {
            Map<String, Object> byName = new LinkedHashMap<>();
            byName.put("firstName", new BsonRegularExpression("^" + literal(coach.firstName()) + "$", "i"));
            byName.put("lastName", new BsonRegularExpression("^" + literal(coach.lastName()) + "$", "i"));
            or.add(byName);
        }
        String d = digits(coach.phone());
        d = d.substring(Math.max(0, d.length() - 10));
        if (d.length() == 10) {
            or.add(Map.of("phone", new BsonRegularExpression(String.join("\\D*", d.split("")) + "$")));
        }
        if (or.isEmpty()) {
            return List.of();
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (Document c :
                compat.find(mongo.getDb(), "Coach", Map.of("$or", or), "+playerDefaultPassword", null, 0, 5)) {
            out.add(desk.coachCard(c, desk.teamOf(Objects.requireNonNull(c.get("_id")))));
        }
        return out;
    }

    // ---- the preview

    /** What {@code _previewSheet} gives back. */
    private record Sheet(Document competition, WalkInExcel.Parsed parsed, Map<String, Object> preview) {}

    /** {@code previewExcel(actor, competitionId, buffer, choices)}: what an import would do; never a password. */
    public Map<String, Object> previewExcel(
            Principal actor, Object competitionId, byte @Nullable [] buffer, @Nullable Object choices) {
        return previewSheet(actor, competitionId, buffer, choices(choices)).preview();
    }

    private Sheet previewSheet(Principal actor, Object competitionId, byte @Nullable [] buffer, Answers answers) {
        if (WalkInForms.isCoach(actor)) {
            throw ApiException.of(
                    ErrorCode.AUTHORIZATION_ERROR, "Only the competition office can import teams.", Map.of());
        }
        Document competition = forms.meetFor(actor, competitionId, true);
        if (!Boolean.TRUE.equals(
                Fees.resolveFeeWindow(competition, null, clock.millis()).get("canPay"))) {
            throw ApiException.of(
                    ErrorCode.BUSINESS_RULE_VIOLATION, "This competition is not taking entries right now.", Map.of());
        }
        WalkInExcel.Parsed parsed = excel.parseTeams(buffer);
        if (parsed.teams().isEmpty()) {
            throw invalid("The sheet has no players");
        }

        Map<String, Map<String, Object>> seen = new HashMap<>();
        List<Map<String, Object>> teams = new ArrayList<>();
        for (WalkInExcel.SheetTeam t : parsed.teams()) {
            teams.add(previewTeam(t, competition, answers, seen));
        }
        Map<String, Object> totals = new LinkedHashMap<>();
        totals.put("teams", teams.size());
        for (String k : List.of(
                "rows",
                "mapped",
                "registered",
                "other-level",
                "new",
                "check",
                "critical",
                "expectedFee",
                "importable")) {
            double sum = 0;
            for (Map<String, Object> t : teams) {
                sum += Js.num(JsValues.get(t.get("totals"), k));
            }
            totals.put(k, k.equals("expectedFee") ? (Object) sum : (Object) (int) sum);
        }
        List<Object> prints = new ArrayList<>();
        for (Map<String, Object> t : teams) {
            Map<?, ?> coach = (Map<?, ?>) t.get("coach");
            List<Object> rows = new ArrayList<>();
            for (Object o : (List<?>) Objects.requireNonNull(t.get("rows"))) {
                Object loginId = JsValues.get(JsValues.get(o, "player"), "loginId");
                rows.add(Arrays.asList(
                        JsValues.get(o, "excelRow"),
                        JsValues.get(o, "status"),
                        JsValues.truthy(loginId) ? loginId : null,
                        JsValues.get(o, "ageGroup")));
            }
            Object coachId = Objects.requireNonNull(coach).get("_id");
            String print = digest(Arrays.asList(
                    t.get("key"),
                    coach.get("state"),
                    JsValues.truthy(coachId) ? coachId : null,
                    t.get("critical"),
                    rows));
            t.put("fingerprint", print);
            prints.add(print);
        }
        Map<String, Object> competitionInfo = new LinkedHashMap<>();
        competitionInfo.put("_id", competition.get("_id"));
        competitionInfo.put("name", competition.get("name"));
        competitionInfo.put("level", competition.get("level"));
        competitionInfo.put("inviteOnly", CoachInvites.isInviteOnly(competition));
        Map<String, Object> file = new LinkedHashMap<>();
        file.put("format", parsed.format());
        file.put("rows", parsed.rowCount());
        file.put("teams", teams.size());
        Map<String, Object> preview = new LinkedHashMap<>();
        preview.put("competition", competitionInfo);
        preview.put("customAgeGroups", Eligibility.customAgeGroupsOf(competition));
        preview.put("file", file);
        preview.put("teams", teams);
        preview.put("totals", totals);
        preview.put("fingerprint", digest(prints));
        return new Sheet(competition, parsed, preview);
    }

    private static Map<String, Object> issue(String field, String message) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("field", field);
        m.put("level", "error");
        m.put("message", message);
        return m;
    }

    @SuppressWarnings("unchecked")
    private static List<Object> list(Map<String, Object> m, String key) {
        return (List<Object>) Objects.requireNonNull(m.get(key));
    }

    /** One team of the sheet: coach, team, meet entry and every row's status. */
    @SuppressWarnings("unchecked")
    private Map<String, Object> previewTeam(
            WalkInExcel.SheetTeam t, Document competition, Answers answers, Map<String, Map<String, Object>> seen) {
        List<String> problems = new ArrayList<>(t.problems());
        List<String> notes = new ArrayList<>(t.notes());
        WalkInExcel.SheetCoach sheetCoach = t.coach();
        Object custom = Eligibility.customAgeGroupsOf(competition);

        // ---- coach
        Document coach = !sheetCoach.email().isEmpty() && problems.stream().noneMatch(p -> p.contains("Coach Email"))
                ? findCoach(sheetCoach.email())
                : null;
        String state = null;
        List<Map<String, Object>> candidates = List.of();
        if (coach == null && !sheetCoach.email().isEmpty()) {
            candidates = coachLookalikes(sheetCoach);
            String choice = answers.coaches().get(t.key());
            if (choice != null && !choice.equals("new")) {
                if (candidates.stream().anyMatch(c -> WalkInForms.sameId(c.get("_id"), choice))) {
                    coach = coachById(choice);
                }
            }
            if (coach == null && !candidates.isEmpty() && !"new".equals(choice)) {
                state = "choose";
            }
        }
        if (state == null) {
            state = coach != null ? "existing" : "new";
        }
        Map<String, Object> passwords = new LinkedHashMap<>();
        passwords.put("coach", "none");
        passwords.put("player", "none");
        if (coach != null) {
            List<String> parts = new ArrayList<>();
            for (String k : List.of("firstName", "lastName")) {
                if (JsValues.truthy(coach.get(k))) {
                    parts.add(JsValues.string(coach.get(k)));
                }
            }
            String coachName = String.join(" ", parts);
            if (Boolean.FALSE.equals(coach.get("isActive"))) {
                problems.add("This coach account is deactivated. The Super Admin activates it in Coaches first.");
            }
            if (!sheetCoach.password().isEmpty()) {
                passwords.put("coach", "ignored");
            }
            Map<String, Object> current = coachTeams.getDefaultPassword(Objects.requireNonNull(coach.get("_id")));
            if (Boolean.TRUE.equals(current.get("readable"))) {
                passwords.put("player", sheetCoach.playerPassword().isEmpty() ? "none" : "ignored");
            } else if (sheetCoach.playerPassword().isEmpty()) {
                passwords.put("player", "missing");
                problems.add("This coach has no Player Password yet: add it to the sheet.");
            } else if (!STRONG_PASSWORD.matcher(sheetCoach.playerPassword()).matches()) {
                passwords.put("player", "weak");
                problems.add("Player Password is too weak. " + PASSWORD_RULE);
            } else {
                passwords.put("player", "fill");
                notes.add("The coach had no Player Password: the sheet's is used.");
            }
            if ("ignored".equals(passwords.get("coach")) || "ignored".equals(passwords.get("player"))) {
                notes.add("An existing coach's passwords are never changed by a sheet: the sheet's are ignored.");
            }
            if (!JsValues.truthy(coach.get("phone"))) {
                if (phoneOk(sheetCoach.phone())) {
                    notes.add("The coach had no phone: the sheet's is used.");
                } else {
                    problems.add("Coach Phone is needed (10 to 15 digits): it is the contact for the players.");
                }
            } else if (!sheetCoach.phone().isEmpty()
                    && !last10(digits(sheetCoach.phone())).equals(last10(digits(coach.get("phone"))))) {
                notes.add("Coach Phone on the sheet differs from the account (" + JsValues.string(coach.get("phone"))
                        + "); the account's is kept.");
            }
            if (!JsValues.string(coach.get("email")).equals(sheetCoach.email())) {
                notes.add("Using " + coachName + " (" + JsValues.string(coach.get("email")) + "), as chosen.");
            } else if (!sheetCoach.name().isEmpty()
                    && !squash(WalkInView.tidyName(sheetCoach.name())).equals(squash(WalkInView.tidyName(coachName)))) {
                notes.add("The sheet says " + sheetCoach.name() + "; the account is " + display(coachName) + ".");
            }
        } else if ("new".equals(state)) {
            if (sheetCoach.firstName().isEmpty() || sheetCoach.lastName().isEmpty()) {
                problems.add("Coach Name needs a first name and a surname.");
            }
            if (!phoneOk(sheetCoach.phone())) {
                problems.add("Coach Phone must have 10 to 15 digits.");
            }
            for (String[] f : new String[][] {
                {"password", "Coach Password", "coach"}, {"playerPassword", "Player Password", "player"}
            }) {
                String value = f[0].equals("password") ? sheetCoach.password() : sheetCoach.playerPassword();
                if (value.isEmpty()) {
                    passwords.put(f[2], "missing");
                    problems.add(f[1] + " is needed for a new coach.");
                } else if (!STRONG_PASSWORD.matcher(value).matches()) {
                    passwords.put(f[2], "weak");
                    problems.add(f[1] + " is too weak. " + PASSWORD_RULE);
                } else {
                    passwords.put(f[2], "ok");
                }
            }
        }

        // ---- team
        Document team = coach != null ? desk.teamOf(Objects.requireNonNull(coach.get("_id"))) : null;
        Map<String, Object> teamInfo = new LinkedHashMap<>();
        if (team != null) {
            teamInfo.put("state", "existing");
            teamInfo.put("_id", team.get("_id"));
            teamInfo.put("name", display(team.get("name")));
        } else {
            teamInfo.put("state", "new");
            teamInfo.put("name", t.teamName());
        }
        teamInfo.put("sheetName", t.teamName());
        if (team != null
                && !t.teamName().isEmpty()
                && !squash(WalkInView.tidyName(display(team.get("name"))))
                        .equals(squash(WalkInView.tidyName(t.teamName())))) {
            teamInfo.put(
                    "note",
                    "The sheet says " + t.teamName() + "; this coach's team is " + display(team.get("name"))
                            + ". Players go to " + display(team.get("name")) + ".");
        }

        // ---- meet entry
        Object coachId = coach == null ? null : coach.get("_id");
        Map<?, ?> registration = coach != null ? WalkInForms.registrationOf(competition, coachId) : null;

        // ---- rows
        Map<Integer, WalkInImports.Mapped> mapped =
                coach != null ? imports.mappedRows(t.rows(), competition, coachId) : Map.of();
        List<Map<String, Object>> out = new ArrayList<>();
        List<Object[]> pending = new ArrayList<>();
        for (WalkInExcel.SheetRow r : t.rows()) {
            String dateOfBirth =
                    r.swapped() != null && answers.swapped().contains(r.excelRow()) ? r.swapped() : r.dateOfBirth();
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("excelRow", r.excelRow());
            row.put("number", r.number());
            row.put("firstName", WalkInView.tidyName(r.firstName()));
            row.put("lastName", WalkInView.tidyName(r.lastName()));
            row.put("dateOfBirth", dateOfBirth);
            row.put("dobRaw", r.dobRaw());
            if (r.swapped() != null) {
                Map<String, Object> dc = new LinkedHashMap<>();
                dc.put("swapped", r.swapped());
                dc.put("applied", !dateOfBirth.equals(r.dateOfBirth()));
                row.put("dateCheck", dc);
            } else {
                row.put("dateCheck", null);
            }
            row.put("gender", r.gender());
            row.put("ageGroup", null);
            row.put("apparatus", r.apparatus());
            row.put("status", null);
            List<Object> issues = new ArrayList<>();
            List<Object> rowNotes = new ArrayList<>();
            row.put("issues", issues);
            row.put("notes", rowNotes);
            row.put("matches", new ArrayList<>());
            out.add(row);
            if (r.swapped() != null && dateOfBirth.equals(r.dateOfBirth())) {
                rowNotes.add("Excel stored this as a date: check day and month are the right way round.");
            }

            String key = !((String) row.get("firstName")).isEmpty()
                            && !((String) row.get("lastName")).isEmpty()
                            && !dateOfBirth.isEmpty()
                    ? WalkInView.tidyName(row.get("firstName")) + "|" + WalkInView.tidyName(row.get("lastName")) + "|"
                            + dateOfBirth
                    : null;
            Map<String, Object> twin = key != null ? seen.get(key) : null;
            if (key != null && twin == null) {
                Map<String, Object> first = new LinkedHashMap<>();
                first.put("teamKey", t.key());
                first.put("teamName", t.teamName());
                first.put("excelRow", r.excelRow());
                seen.put(key, first);
            }
            String twinMessage = twin == null
                    ? null
                    : t.key().equals(twin.get("teamKey"))
                            ? "Same player as row " + twin.get("excelRow")
                            : "Also listed for " + twin.get("teamName") + " in row " + twin.get("excelRow")
                                    + ": one child, one team per competition";

            WalkInImports.Mapped hit = mapped.get(r.excelRow());
            if (hit != null) {
                row.put("status", "mapped");
                Map<String, Object> player = new LinkedHashMap<>();
                player.put("_id", hit.player().get("_id"));
                player.put("loginId", hit.player().get("loginId"));
                player.put(
                        "name",
                        display(orJoin(
                                hit.player().get("firstName"), hit.player().get("lastName"))));
                row.put("player", player);
                Object entered = hit.entry() == null ? null : hit.entry().get("ageGroup");
                row.put("ageGroup", JsValues.truthy(entered) ? entered : null);
                if (twinMessage != null) {
                    issues.add(issue("row", twinMessage));
                }
                Object playerGender = hit.player().get("gender");
                if (r.gender() != null
                        && JsValues.truthy(playerGender)
                        && !r.gender().equals(playerGender)) {
                    issues.add(issue(
                            "gender",
                            JsValues.string(player.get("loginId")) + " is registered as "
                                    + ("Male".equals(playerGender) ? "a boy" : "a girl") + ": check the gender"));
                }
                TreeSet<String> enteredApparatus = new TreeSet<>(Eligibility.apparatusList(
                        hit.entry() == null ? null : hit.entry().get("apparatus"), null));
                TreeSet<String> sheet = new TreeSet<>(r.apparatus());
                WalkInImports.SheetGroup group =
                        imports.sheetAgeGroup(r.ageGroupText(), r.gender(), dateOfBirth, competition);
                List<String> differs = new ArrayList<>();
                if (!sheet.isEmpty() && !String.join(",", sheet).equals(String.join(",", enteredApparatus))) {
                    differs.add("apparatus "
                            + String.join(
                                    ", ",
                                    sheet.stream().map(WalkInBulk::shortName).toList())
                            + " (entered: "
                            + (enteredApparatus.isEmpty()
                                    ? "none"
                                    : String.join(
                                            ", ",
                                            enteredApparatus.stream()
                                                    .map(WalkInBulk::shortName)
                                                    .toList()))
                            + ")");
                }
                if (JsValues.truthy(group.written()) && !Objects.equals(group.written(), row.get("ageGroup"))) {
                    differs.add("age group " + Eligibility.ageGroupLabel(group.written(), custom) + " (entered: "
                            + Eligibility.ageGroupLabel(row.get("ageGroup"), custom) + ")");
                }
                if (!differs.isEmpty()) {
                    rowNotes.add("Sheet says " + String.join(" and ", differs) + ": kept as entered.");
                }
                row.put("apparatus", new ArrayList<>(enteredApparatus));
                if (!issues.isEmpty()) {
                    row.put("status", "critical");
                }
                continue;
            }
            if (!r.issues().isEmpty()) {
                r.issues().forEach(i -> issues.add(issue(i.field(), i.message())));
                row.put("status", "critical");
                continue;
            }
            if (twinMessage != null) {
                issues.add(issue("row", twinMessage));
                row.put("status", "critical");
                continue;
            }
            WalkInExcel.SheetRow settled = new WalkInExcel.SheetRow(
                    r.excelRow(),
                    r.number(),
                    r.firstName(),
                    r.lastName(),
                    dateOfBirth,
                    r.dobRaw(),
                    null,
                    r.gender(),
                    r.ageGroupText(),
                    r.apparatus(),
                    r.issues());
            Map<String, Object> draftRow = new LinkedHashMap<>();
            draftRow.put("_id", r.excelRow());
            draftRow.putAll(imports.draftRowFromSheet(settled, competition, answers.players(), answers.swapped()));
            WalkInImports.SheetGroup group =
                    imports.sheetAgeGroup(r.ageGroupText(), r.gender(), dateOfBirth, competition);
            if (group.error() != null) {
                issues.add(issue("ageGroup", group.error()));
                row.put("status", "critical");
                continue;
            }
            pending.add(new Object[] {row, draftRow});
        }

        if (!pending.isEmpty()) {
            Document pseudo = new Document();
            pseudo.put("coach", coachId);
            pseudo.put("team", team == null ? null : team.get("_id"));
            List<Object> draftRows = new ArrayList<>();
            pending.forEach(p -> draftRows.add(p[1]));
            pseudo.put("rows", draftRows);
            pseudo.put("guardianConsent", true);
            WalkInView.Checked checked = view.check(pseudo, competition, false);
            Map<Integer, Map<String, Object>> byRow = new HashMap<>();
            for (Map<String, Object> c : checked.rows()) {
                byRow.put((int) Js.toNumber(c.get("_id")), c);
            }
            for (Object[] p : pending) {
                Map<String, Object> row = (Map<String, Object>) p[0];
                Map<String, Object> c = Objects.requireNonNull(byRow.get((Integer) row.get("excelRow")));
                row.put("ageGroup", c.get("ageGroup"));
                row.put("age", c.get("age"));
                row.put("issues", c.get("issues"));
                List<Object> matches = new ArrayList<>();
                List<Object> checkedMatches = list(c, "matches");
                for (Object o : checkedMatches) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("_id", JsValues.get(o, "_id"));
                    m.put("loginId", JsValues.get(o, "loginId"));
                    m.put("name", JsValues.get(o, "name"));
                    m.put("dateOfBirth", JsValues.get(o, "dateOfBirth"));
                    m.put("team", JsValues.get(o, "team"));
                    Object heldName = JsValues.get(JsValues.get(o, "heldAt"), "name");
                    m.put("heldAt", JsValues.truthy(heldName) ? heldName : null);
                    m.put("kind", JsValues.get(o, "kind"));
                    matches.add(m);
                }
                row.put("matches", matches);
                List<Object> errors = new ArrayList<>();
                for (Object i : list(c, "issues")) {
                    if ("error".equals(JsValues.get(i, "level"))) {
                        errors.add(i);
                    }
                }
                Object linked = c.get("linkedPlayer");
                boolean nonMatch = errors.stream().anyMatch(i -> !"match".equals(JsValues.get(i, "field")));
                if (nonMatch) {
                    row.put("status", "critical");
                } else if (!errors.isEmpty()) {
                    row.put("status", linked == null && !checkedMatches.isEmpty() ? "check" : "critical");
                } else if (linked != null) {
                    Object found = null;
                    for (Object m : checkedMatches) {
                        if (WalkInForms.sameId(JsValues.get(m, "_id"), JsValues.get(linked, "_id"))) {
                            found = m;
                            break;
                        }
                    }
                    row.put(
                            "status",
                            found != null
                                            && JsValues.truthy(JsValues.get(found, "team"))
                                            && !JsValues.truthy(JsValues.get(found, "sameTeam"))
                                            && !JsValues.truthy(JsValues.get(found, "heldAt"))
                                    ? "other-level"
                                    : "registered");
                    Map<String, Object> player = new LinkedHashMap<>();
                    player.put("_id", JsValues.get(linked, "_id"));
                    player.put("loginId", JsValues.get(linked, "loginId"));
                    player.put("name", JsValues.get(linked, "name"));
                    row.put("player", player);
                } else {
                    row.put("status", "new");
                }
                // "A different child" stays possible over a match (audited at submit).
                row.put("canChooseNew", !checkedMatches.isEmpty() && !JsValues.truthy(c.get("matchChoice")));
                row.put("matchChoice", c.get("matchChoice"));
            }
        }

        String critical = problems.isEmpty() ? null : String.join(" ", problems);
        Map<String, Object> totals = new LinkedHashMap<>();
        totals.put("rows", out.size());
        for (String k : List.of("mapped", "registered", "other-level", "new", "check", "critical")) {
            totals.put(k, 0);
        }
        totals.put("expectedFee", 0.0);
        totals.put("importable", 0);
        double late;
        try {
            late = Fees.lateFeePerPlayer(competition, null, clock.millis());
            late = Double.isNaN(late) ? 0 : late;
        } catch (RuntimeException e) {
            late = 0;
        }
        int importable = 0;
        double expected = 0;
        for (Map<String, Object> r : out) {
            String status = Objects.requireNonNull((String) r.get("status"));
            totals.merge(status, 1, (a, b) -> (Integer) a + 1);
            if (critical != null || !IMPORTABLE.contains(status)) {
                continue;
            }
            importable++;
            if (status.equals("check")) {
                continue;
            }
            try {
                Map<String, Object> player = new LinkedHashMap<>();
                player.put("apparatus", r.get("apparatus"));
                expected += Fees.calculatePlayerFee(player, competition) + late;
            } catch (RuntimeException e) {
                // no fee configured
            }
        }
        totals.put("expectedFee", expected);
        totals.put("importable", critical != null ? 0 : importable);
        boolean submitted = registration != null && Boolean.TRUE.equals(registration.get("isSubmitted"));

        Map<String, Object> coachOut = new LinkedHashMap<>();
        coachOut.put("state", state);
        coachOut.put("_id", coach == null ? null : coach.get("_id"));
        coachOut.put(
                "name",
                coach != null
                        ? display(orJoinFiltered(coach.get("firstName"), coach.get("lastName")))
                        : sheetCoach.name());
        coachOut.put("email", coach != null ? coach.get("email") : sheetCoach.email());
        Object phone = coach != null && JsValues.truthy(coach.get("phone")) ? coach.get("phone") : null;
        coachOut.put("phone", phone != null ? phone : sheetCoach.phone().isEmpty() ? null : sheetCoach.phone());
        coachOut.put("passwords", passwords);
        coachOut.put("candidates", "choose".equals(state) ? candidates : List.of());
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("state", registration != null ? (submitted ? "submitted" : "open") : "none");
        entry.put("needsUnlock", submitted && Js.num(totals.get("importable")) > 0);
        entry.put(
                "paidPlayers",
                registration == null
                        ? 0
                        : WalkInForms.list(registration.get("paidEntries")).size());
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("key", t.key());
        result.put("teamName", teamInfo.get("name"));
        result.put("critical", critical);
        result.put("problems", problems);
        result.put("notes", notes);
        result.put("coach", coachOut);
        result.put("team", teamInfo);
        result.put("entry", entry);
        result.put("rows", out);
        result.put("totals", totals);
        return result;
    }

    private static String last10(String digits) {
        return digits.substring(Math.max(0, digits.length() - 10));
    }

    /** {@code [a, b].join(' ')}: a missing part is empty. */
    private static String orJoin(@Nullable Object a, @Nullable Object b) {
        return (a == null ? "" : JsValues.string(a)) + " " + (b == null ? "" : JsValues.string(b));
    }

    /** {@code [a, b].filter(Boolean).join(' ')}. */
    private static String orJoinFiltered(@Nullable Object a, @Nullable Object b) {
        List<String> parts = new ArrayList<>();
        for (Object o : new Object[] {a, b}) {
            if (JsValues.truthy(o)) {
                parts.add(JsValues.string(o));
            }
        }
        return String.join(" ", parts);
    }

    // ---- the import

    /**
     * {@code startExcel(actor, competitionId, buffer, { choices, expect, team, fileName })}: for each team, a coach, a
     * team, the meet entry and a form with the rows still to do. {@code expect} is the preview's fingerprint: if
     * anything changed since the admin looked, nothing is done and the fresh preview comes back (409). {@code team}
     * re-runs one team only (after its unlock).
     */
    public Map<String, Object> startExcel(
            Principal actor,
            Object competitionId,
            byte @Nullable [] buffer,
            @Nullable Object choices,
            @Nullable Object expect,
            @Nullable Object onlyTeam,
            @Nullable Object fileName) {
        Answers answers = choices(choices);
        Sheet sheet = previewSheet(actor, competitionId, buffer, answers);
        Map<String, Object> preview = sheet.preview();
        List<Map<String, Object>> teams = new ArrayList<>();
        for (Object o : list(preview, "teams")) {
            @SuppressWarnings("unchecked")
            Map<String, Object> m = (Map<String, Object>) o;
            teams.add(m);
        }
        Map<String, Object> wanted = null;
        if (JsValues.truthy(onlyTeam)) {
            String key = JsValues.string(onlyTeam).toLowerCase(Locale.ROOT);
            wanted = teams.stream()
                    .filter(t -> key.equals(t.get("key")))
                    .findFirst()
                    .orElse(null);
            if (wanted == null) {
                throw ApiException.of(ErrorCode.NOT_FOUND, "That team in the sheet not found", Map.of());
            }
        }
        Object seenPrint = wanted != null ? wanted.get("fingerprint") : preview.get("fingerprint");
        if (JsValues.truthy(expect) && !JsValues.string(expect).equals(seenPrint)) {
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("reason", "PREVIEW_CHANGED");
            details.put("preview", preview);
            throw ApiException.of(
                    ErrorCode.CONFLICT,
                    "Something changed since the preview. Check the new preview and confirm again.",
                    details);
        }
        Map<String, WalkInExcel.SheetTeam> raw = new LinkedHashMap<>();
        sheet.parsed().teams().forEach(t -> raw.put(t.key(), t));
        String name = JsValues.truthy(fileName) ? JsValues.string(fileName) : "";
        List<Map<String, Object>> results = new ArrayList<>();
        for (Map<String, Object> t : wanted != null ? List.of(wanted) : teams) {
            try {
                results.add(startTeam(
                        actor,
                        sheet.competition(),
                        t,
                        Objects.requireNonNull(raw.get((String) t.get("key"))),
                        answers,
                        name));
            } catch (RuntimeException e) {
                // One team failing never stops the others (owner, Q-B).
                log.atWarn()
                        .addKeyValue("team", t.get("teamName"))
                        .addKeyValue("error", e.getMessage())
                        .log("Excel import: a team failed");
                Map<String, Object> failed = new LinkedHashMap<>();
                failed.put("key", t.get("key"));
                failed.put("teamName", t.get("teamName"));
                failed.put("state", "failed");
                failed.put("reason", e.getMessage());
                results.add(failed);
            }
        }
        List<Object> summary = new ArrayList<>();
        for (Map<String, Object> r : results) {
            Map<String, Object> s = new LinkedHashMap<>();
            s.put("team", r.get("teamName"));
            s.put("state", r.get("state"));
            s.put("added", JsValues.truthy(r.get("added")) ? r.get("added") : 0);
            summary.add(s);
        }
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("fileName", name.substring(0, Math.min(120, name.length())));
        details.put("teams", summary);
        desk.audit(actor, "WALK_IN_EXCEL_TEAMS_IMPORTED", "competition", competitionId, details);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("teams", results);
        return out;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> startTeam(
            Principal actor,
            Document competition,
            Map<String, Object> t,
            WalkInExcel.SheetTeam rawTeam,
            Answers answers,
            String fileName) {
        Map<String, Object> base = new LinkedHashMap<>();
        base.put("key", t.get("key"));
        base.put("teamName", t.get("teamName"));
        Map<String, Object> coachInfo = (Map<String, Object>) Objects.requireNonNull(t.get("coach"));
        base.put("coachName", coachInfo.get("name"));
        base.put("totals", t.get("totals"));
        Map<String, Object> totals = (Map<String, Object>) Objects.requireNonNull(t.get("totals"));
        if (JsValues.truthy(t.get("critical"))) {
            return result(base, "not-imported", "reason", t.get("critical"));
        }
        if ("choose".equals(coachInfo.get("state"))) {
            return result(base, "not-imported", "reason", "Choose whether this is an existing coach or a new one.");
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Object o : list(t, "rows")) {
            if (IMPORTABLE.contains((String) JsValues.get(o, "status"))) {
                rows.add((Map<String, Object>) o);
            }
        }
        if (rows.isEmpty()) {
            boolean any = Js.num(totals.get("mapped")) > 0;
            return result(
                    base,
                    any ? "all-mapped" : "nothing",
                    "reason",
                    any
                            ? "Every player is already entered: nothing new to add."
                            : "No player in this team can be imported.");
        }

        // Coach: reuse (filling only what is missing), or create from the sheet.
        WalkInExcel.SheetCoach sheetCoach = rawTeam.coach();
        Object coachId = coachInfo.get("_id");
        if (!JsValues.truthy(coachId)) {
            try {
                Map<String, Object> body = new LinkedHashMap<>();
                body.put("firstName", escapeHtml(sheetCoach.firstName()));
                body.put("lastName", escapeHtml(sheetCoach.lastName()));
                body.put("email", sheetCoach.email());
                body.put("phone", sheetCoach.phone());
                body.put("password", sheetCoach.password());
                body.put("playerDefaultPassword", sheetCoach.playerPassword());
                coachId = desk.createCoach(actor, body).get("_id");
            } catch (RuntimeException e) {
                // Another desk registered the same email a moment ago: use that account.
                Document again = compat.findOne(
                        mongo.getDb(),
                        "Coach",
                        compat.notDeleted(
                                "Coach", Map.of("email", sheetCoach.email().toLowerCase(Locale.ROOT))),
                        null);
                if (again == null) {
                    throw e;
                }
                coachId = again.get("_id");
            }
        } else {
            Document doc = Objects.requireNonNull(
                    compat.findById(mongo.getDb(), "Coach", Objects.requireNonNull(coachId), null));
            Map<String, Object> updates = new LinkedHashMap<>();
            if (!JsValues.truthy(doc.get("phone")) && !sheetCoach.phone().isEmpty()) {
                updates.put("phone", sheetCoach.phone());
            }
            Map<String, Object> passwords = (Map<String, Object>) Objects.requireNonNull(coachInfo.get("passwords"));
            if ("fill".equals(passwords.get("player"))) {
                updates.put("playerDefaultPassword", encryption.encrypt(sheetCoach.playerPassword()));
                updates.put("playerDefaultPasswordSetAt", new Date(clock.millis()));
            }
            if (!updates.isEmpty()) {
                compat.findOneAndUpdate(
                        mongo.getDb(),
                        "Coach",
                        compat.notDeleted("Coach", Map.of("_id", coachId)),
                        Map.of("$set", updates));
                Map<String, Object> details = new LinkedHashMap<>();
                details.put(
                        "fields",
                        updates.keySet().stream()
                                .filter(k -> !k.equals("playerDefaultPasswordSetAt"))
                                .toList());
                details.put("via", "excel");
                desk.audit(actor, "WALK_IN_COACH_COMPLETED", "coach", Objects.requireNonNull(coachId), details);
            }
        }

        Map<String, Object> teamBody = new LinkedHashMap<>();
        teamBody.put("name", escapeHtml(rawTeam.teamName()));
        Map<String, Object> team = desk.ensureTeam(actor, JsValues.string(coachId), teamBody);
        Object finalCoachId = Objects.requireNonNull(coachId);
        java.util.function.Supplier<Map<String, Object>> coachCard = () -> {
            Document c = Objects.requireNonNull(coachById(finalCoachId));
            Document teamDoc = new Document();
            teamDoc.put("_id", team.get("_id"));
            teamDoc.put("name", team.get("name"));
            return desk.coachCard(c, teamDoc);
        };

        Map<String, Object> viewed;
        try {
            viewed = view.openDraft(actor, Objects.requireNonNull(competition.get("_id")), finalCoachId);
        } catch (ApiException e) {
            if (e.wireDetails() instanceof Map<?, ?> d && "TEAM_SUBMITTED".equals(d.get("reason"))) {
                Map<String, Object> out = result(
                        base,
                        "unlock-needed",
                        "reason",
                        "This team is already submitted for this competition. Unlock it to add the new players.");
                return withCoach(out, coachCard.get());
            }
            throw e;
        }
        if (!"draft".equals(viewed.get("status"))) {
            Map<String, Object> out = new LinkedHashMap<>(base);
            out.put("state", "awaiting-payment");
            out.put("draftId", viewed.get("_id"));
            out.put("coach", coachCard.get());
            out.put(
                    "reason",
                    "This team's form is submitted and waiting for payment. Take the payment, then import the sheet"
                            + " again.");
            return out;
        }
        Map<Integer, WalkInExcel.SheetRow> byRow = new HashMap<>();
        rawTeam.rows().forEach(r -> byRow.put(r.excelRow(), r));
        List<Map<String, Object>> draftRows = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            draftRows.add(imports.draftRowFromSheet(
                    Objects.requireNonNull(byRow.get((Integer) r.get("excelRow"))),
                    competition,
                    answers.players(),
                    answers.swapped()));
        }
        Document draft = Objects.requireNonNull(
                compat.findById(mongo.getDb(), WalkInForms.MODEL, Objects.requireNonNull(viewed.get("_id")), null));
        int[] counts = imports.appendExcelRows(actor, draft, draftRows, fileName);
        Map<String, Object> out = new LinkedHashMap<>(base);
        out.put("state", "ready");
        out.put("draftId", viewed.get("_id"));
        out.put("coach", coachCard.get());
        out.put("added", counts[0]);
        out.put("skipped", counts[1]);
        return out;
    }

    private static Map<String, Object> result(
            Map<String, Object> base, String state, String key, @Nullable Object value) {
        Map<String, Object> out = new LinkedHashMap<>(base);
        out.put("state", state);
        out.put(key, value);
        return out;
    }

    /** {@code { ...base, state, coach, reason }}: the coach before the reason. */
    private static Map<String, Object> withCoach(Map<String, Object> out, Map<String, Object> coach) {
        Map<String, Object> ordered = new LinkedHashMap<>();
        for (var e : out.entrySet()) {
            if (e.getKey().equals("reason")) {
                ordered.put("coach", coach);
            }
            ordered.put(e.getKey(), e.getValue());
        }
        return ordered;
    }

    /** {@code excelReport(actor, competitionId, buffer, choices)}: every row and what happened to it; no password. */
    public byte[] excelReport(
            Principal actor, Object competitionId, byte @Nullable [] buffer, @Nullable Object choices) {
        return excel.report(previewExcel(actor, competitionId, buffer, choices));
    }
}
