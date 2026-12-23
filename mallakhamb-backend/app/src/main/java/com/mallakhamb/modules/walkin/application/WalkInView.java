package com.mallakhamb.modules.walkin.application;

import com.mallakhamb.engines.eligibility.Eligibility;
import com.mallakhamb.engines.fees.Fees;
import com.mallakhamb.engines.js.Js;
import com.mallakhamb.engines.rulebook.Rulebook;
import com.mallakhamb.engines.rulebook.RulebookRegistry;
import com.mallakhamb.engines.team.TeamChampionship;
import com.mallakhamb.kernel.vocabulary.AgeGroup;
import com.mallakhamb.kernel.vocabulary.Gender;
import com.mallakhamb.modules.notification.api.Notifications;
import com.mallakhamb.modules.payment.application.TeamPayments;
import com.mallakhamb.modules.registration.application.CoachSignUp;
import com.mallakhamb.modules.registration.application.EntryService;
import com.mallakhamb.modules.registration.application.PlayerTeams;
import com.mallakhamb.modules.registration.application.SquadApparatus;
import com.mallakhamb.platform.access.CompetitionScope;
import com.mallakhamb.platform.error.ApiException;
import com.mallakhamb.platform.error.ErrorCode;
import com.mallakhamb.platform.json.JsStrings;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.mongo.MongooseCompat;
import com.mallakhamb.platform.security.auth.Principal;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.bson.BsonRegularExpression;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.jspecify.annotations.Nullable;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Service;

/**
 * walk-in.service.js, a form as the desk shows it: {@code openDraft}, {@code view} and the one place every row rule
 * lives, {@code _check} (age on the cut-off, eligible groups, apparatus, squad room, duplicates on the form, and the
 * players on record the row may be: {@code _matchesFor}, {@code _resolveMatch}), with {@code _feeBreakdown}.
 */
@Service
public class WalkInView {

    private static final Pattern NAME_PATTERN = Pattern.compile("^[A-Z][A-Z' -]*[A-Z]$");
    private static final Pattern DATE_PATTERN = Pattern.compile("^(\\d{4})-(\\d{2})-(\\d{2})$");
    private static final Pattern TITLE = Pattern.compile("(^|[ '-])([a-z])");
    private static final int CONSENT_AGE = 18;
    private static final int MAX_ROWS = 120;
    private static final long SUBMIT_LOCK_MS = 2 * 60 * 1000;
    private static final int SECTIONS_PER_PAGE = 3;
    private static final String MATCH_FIELDS = "firstName lastName dateOfBirth loginId gender team levelTeams";

    private final MongoTemplate mongo;
    private final MongooseCompat compat;
    private final WalkInForms forms;
    private final WalkInDesk desk;
    private final EntryService entries;
    private final CoachSignUp signUp;
    private final PlayerTeams playerTeams;
    private final RulebookRegistry rulebooks;
    private final TeamPayments payments;
    private final Notifications notifications;
    private final Clock clock;

    public WalkInView(
            MongoTemplate mongo,
            MongooseCompat compat,
            WalkInForms forms,
            WalkInDesk desk,
            EntryService entries,
            CoachSignUp signUp,
            PlayerTeams playerTeams,
            RulebookRegistry rulebooks,
            TeamPayments payments,
            Notifications notifications,
            Clock clock) {
        this.mongo = mongo;
        this.compat = compat;
        this.forms = forms;
        this.desk = desk;
        this.entries = entries;
        this.signUp = signUp;
        this.playerTeams = playerTeams;
        this.rulebooks = rulebooks;
        this.payments = payments;
        this.notifications = notifications;
        this.clock = clock;
    }

    // ---- names and dates

    /** {@code tidyName(value)}: upper case, single spaces, trimmed. */
    static String tidyName(@Nullable Object value) {
        String s = JsValues.truthy(value) ? JsValues.string(value) : "";
        return JsStrings.trim(s.toUpperCase(java.util.Locale.ROOT).replaceAll(WalkInDesk.JS_SPACE, " "));
    }

    /**
     * {@code _mailPlayerIds(draftId, competition)}: one email to the coach with every Player ID on an imported form;
     * best-effort, never throws.
     */
    private void mailPlayerIds(Object draftId, Map<String, Object> competition) {
        try {
            Document draft = compat.findById(mongo.getDb(), WalkInForms.MODEL, draftId, null);
            List<Notifications.ListedPlayer> players = new ArrayList<>();
            for (Object r : draft == null ? List.of() : WalkInForms.list(draft.get("rows"))) {
                if (JsValues.truthy(JsValues.get(r, "loginId"))) {
                    players.add(new Notifications.ListedPlayer(
                            titleCase(JsValues.get(r, "firstName")) + " " + titleCase(JsValues.get(r, "lastName")),
                            JsValues.string(JsValues.get(r, "loginId"))));
                }
            }
            if (draft == null || players.isEmpty()) {
                return;
            }
            Document coach = compat.findById(
                    mongo.getDb(), "Coach", Objects.requireNonNull(WalkInForms.idOf(draft.get("coach"))), null);
            Document team = draft.get("team") == null
                    ? null
                    : compat.findById(mongo.getDb(), "Team", Objects.requireNonNull(draft.get("team")), "name");
            if (coach != null) {
                notifications.coachPlayerIds(
                        coach,
                        players,
                        team != null && JsValues.truthy(team.get("name")) ? JsValues.string(team.get("name")) : "",
                        JsValues.string(competition.get("name")));
            }
        } catch (RuntimeException e) {
            // best-effort, as in Node: the form is submitted whether or not this mail goes
        }
    }

    /** {@code titleCase(value)}: "D'SOUZA" is "D'Souza". */
    static String titleCase(@Nullable Object value) {
        Matcher m = TITLE.matcher(tidyName(value).toLowerCase(java.util.Locale.ROOT));
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            m.appendReplacement(
                    out, Matcher.quoteReplacement(m.group(1) + m.group(2).toUpperCase(java.util.Locale.ROOT)));
        }
        m.appendTail(out);
        return out.toString();
    }

    /** {@code escapeName(value)}: stored names have their apostrophes HTML-escaped. */
    static String escapeName(String value) {
        return value.replace("'", "&#x27;");
    }

    /** {@code parseDate(value)}: "YYYY-MM-DD" as UTC midnight, or null when not a real calendar day. */
    static @Nullable Date parseDate(@Nullable Object value) {
        Matcher m = DATE_PATTERN.matcher(JsValues.truthy(value) ? JsValues.string(value) : "");
        // Date.UTC reads a year below 100 as 19xx, so Node's round trip fails
        if (!m.matches() || Integer.parseInt(m.group(1)) < 100) {
            return null;
        }
        try {
            return Date.from(java.time.LocalDate.of(
                            Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)), Integer.parseInt(m.group(3)))
                    .atStartOfDay(java.time.ZoneOffset.UTC)
                    .toInstant());
        } catch (java.time.DateTimeException e) {
            return null;
        }
    }

    private static String literal(String s) {
        return s.replaceAll("[.*+?^${}()|\\[\\]\\\\]", "\\\\$0");
    }

    // ---- the meet's offer ------------------------------------------------------------------------------------------

    /** {@code AGE_GROUPS_BY_GENDER[gender]}, or null for anything that is not a gender. */
    private static @Nullable List<String> brackets(Rulebook r, @Nullable Object gender) {
        for (Gender g : Gender.values()) {
            if (g.wire().equals(gender)) {
                List<String> out = new ArrayList<>();
                for (AgeGroup a :
                        Objects.requireNonNull(r.ageGroups().byGender().get(g))) {
                    out.add(a.wire());
                }
                return out;
            }
        }
        return null;
    }

    /** One meet's offer, worked out once per check. */
    private record Offer(
            Rulebook r, Document competition, List<String> types, List<String> configured, List<Object> custom) {

        List<Object> groups(String gender) {
            List<Object> all = new ArrayList<>();
            for (String g : Objects.requireNonNull(brackets(r, gender))) {
                if (configured.isEmpty() || configured.contains(gender + ":" + g)) {
                    all.add(g);
                }
            }
            for (Object d : custom) {
                Object key = JsValues.get(d, "key");
                if (configured.contains(gender + ":" + JsValues.string(key))) {
                    all.add(key);
                }
            }
            return Eligibility.sortAgeGroups(r, all, custom);
        }

        List<String> apparatus(String gender) {
            Set<String> out = new LinkedHashSet<>();
            for (String t : types) {
                out.addAll(SquadApparatus.offered(r, competition, t, gender));
            }
            return new ArrayList<>(out);
        }
    }

    private Offer offer(Document competition) {
        List<String> types = new ArrayList<>();
        if (competition.get("competitionTypes") instanceof List<?> l && !l.isEmpty()) {
            l.forEach(t -> types.add(JsValues.string(t)));
        } else {
            types.add("competition_1");
        }
        List<String> configured = new ArrayList<>();
        for (Object g : WalkInForms.list(competition.get("ageGroups"))) {
            configured.add(
                    JsValues.string(JsValues.get(g, "gender")) + ":" + JsValues.string(JsValues.get(g, "ageGroup")));
        }
        return new Offer(
                rulebooks.current(), competition, types, configured, Eligibility.customAgeGroupsOf(competition));
    }

    /** {@code _offeredGroups(competition, gender)}: the age groups the meet runs for a gender, youngest first. */
    List<Object> offeredGroups(Document competition, String gender) {
        return offer(competition).groups(gender);
    }

    /** {@code buildFormLayout().pages}: each printed page's number and its sections, boys first, youngest first. */
    private List<Map<String, Object>> formPages(Rulebook r) {
        List<String> keys = new ArrayList<>();
        for (String gender : List.of("Male", "Female")) {
            for (String g : Objects.requireNonNull(brackets(r, gender))) {
                keys.add(gender + ":" + g);
            }
        }
        List<Map<String, Object>> pages = new ArrayList<>();
        for (int i = 0; i < keys.size(); i += SECTIONS_PER_PAGE) {
            Map<String, Object> page = new LinkedHashMap<>();
            page.put("page", pages.size() + 1);
            page.put("sections", keys.subList(i, Math.min(i + SECTIONS_PER_PAGE, keys.size())));
            pages.add(page);
        }
        return pages;
    }

    // ---- the check

    record Checked(
            @Nullable Object cutoffYear,
            List<Map<String, Object>> sections,
            List<Map<String, Object>> rows,
            int blocking,
            boolean needsConsent) {}

    private static Map<String, Object> issue(String field, String level, String message) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("field", field);
        m.put("level", level);
        m.put("message", message);
        return m;
    }

    /** {@code _check(draft, competition, { coach })}: every row with its age, eligible groups and issues. */
    Checked check(Document draft, Document competition, boolean coach) {
        Offer o = offer(competition);
        Rulebook r = o.r();
        Object cutoffYear = Eligibility.ageCutoffYear(competition);
        List<Map<String, Object>> sections = new ArrayList<>();
        for (String gender : List.of("Male", "Female")) {
            Map<String, Object> s = new LinkedHashMap<>();
            s.put("gender", gender);
            s.put("ageGroups", o.groups(gender));
            s.put("apparatus", o.apparatus(gender));
            sections.add(s);
        }
        Map<?, ?> registration = WalkInForms.registrationOf(competition, draft.get("coach"));
        List<?> squadEntries = WalkInForms.list(registration == null ? null : registration.get("players"));
        Integer cap = TeamChampionship.isValidTeamSize(r, competition.get("maxTeamSize"))
                ? (int) Js.toNumber(competition.get("maxTeamSize"))
                : null;
        // a team the import has not created yet has nobody on it
        List<Document> teamPlayers = JsValues.truthy(draft.get("team"))
                ? compat.find(mongo.getDb(), "Player", rosterFilter(WalkInForms.idOf(draft.get("team"))), MATCH_FIELDS)
                : List.of();
        Map<String, Integer> duplicateKeys = new HashMap<>();
        Set<String> linkedIds = new HashSet<>();
        Map<String, Integer> squadCount = new HashMap<>();
        for (Object e : squadEntries) {
            squadCount.merge(
                    JsValues.string(JsValues.get(e, "gender")) + ":" + JsValues.string(JsValues.get(e, "ageGroup")),
                    1,
                    Integer::sum);
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        int blocking = 0;
        String level = PlayerTeams.levelLabel(competition.get("level"));
        Date now = new Date(clock.millis());

        for (Object item : WalkInForms.list(draft.get("rows"))) {
            Map<?, ?> row = (Map<?, ?>) item;
            List<Map<String, Object>> issues = new ArrayList<>();
            List<Map<String, Object>> matches = new ArrayList<>();
            Link link = new Link("none", null, false);
            String firstName = tidyName(row.get("firstName"));
            String lastName = tidyName(row.get("lastName"));
            Date dob = parseDate(row.get("dateOfBirth"));
            Object age = dob == null ? null : Eligibility.ageOnCutoff(dob, cutoffYear);
            String gender = brackets(r, row.get("gender")) != null ? (String) row.get("gender") : null;
            Object lowest = gender != null && age != null ? Eligibility.lowestAgeGroup(r, age, gender) : null;
            List<Object> eligible = gender != null && age != null
                    ? Eligibility.eligibleAgeGroups(r, age, gender, o.groups(gender), o.custom())
                    : List.of();
            Object ageGroup = row.get("ageGroup");

            if (!JsValues.truthy(row.get("player"))) {
                for (String[] f : new String[][] {{"firstName", firstName}, {"lastName", lastName}}) {
                    String value = f[1];
                    if (value.isEmpty()) {
                        issues.add(issue(f[0], "error", "Required"));
                    } else if (value.length() < 2 || value.length() > 50) {
                        issues.add(issue(f[0], "error", "Must be 2 to 50 letters"));
                    } else if (!NAME_PATTERN.matcher(value).matches()) {
                        issues.add(issue(
                                f[0], "error", "English letters A–Z only (space, hyphen and apostrophe allowed)"));
                    }
                }
                if (!JsValues.truthy(row.get("dateOfBirth"))) {
                    issues.add(issue(
                            "dateOfBirth",
                            "error",
                            JsValues.truthy(row.get("dobRaw"))
                                    ? "Could not read \"" + JsValues.string(row.get("dobRaw")) + "\" as a date"
                                    : "Required"));
                } else if (dob == null) {
                    issues.add(issue("dateOfBirth", "error", "Not a real date"));
                } else if (dob.after(now)) {
                    issues.add(issue("dateOfBirth", "error", "Date of birth is in the future"));
                } else if (age != null && Js.num(age) < 3) {
                    issues.add(
                            issue("dateOfBirth", "error", "Player would be " + Js.string(age) + " — check the year"));
                }
                if (gender == null) {
                    issues.add(issue("gender", "error", "Required"));
                }

                if (gender != null && age != null && Js.num(age) >= 0) {
                    List<Object> offered = o.groups(gender);
                    if (lowest == null) {
                        issues.add(issue("ageGroup", "error", "No age group fits this player"));
                    } else if (eligible.isEmpty()) {
                        issues.add(
                                issue("ageGroup", "error", "This competition runs no age group this player may enter"));
                    } else if (!JsValues.truthy(ageGroup)) {
                        issues.add(issue("ageGroup", "error", "Choose an age group"));
                    } else if (!offered.contains(ageGroup)) {
                        issues.add(issue("ageGroup", "error", "This competition does not run that age group"));
                    } else if (!eligible.contains(ageGroup)) {
                        Object def = null;
                        for (Object d : o.custom()) {
                            if (Objects.equals(JsValues.get(d, "key"), ageGroup)) {
                                def = d;
                                break;
                            }
                        }
                        Object min = def == null ? null : JsValues.get(def, "minAge");
                        String why = min instanceof Number n
                                        && Double.isFinite(n.doubleValue())
                                        && Js.num(age) < n.doubleValue()
                                ? "Too young"
                                : "Too old";
                        issues.add(issue(
                                "ageGroup",
                                "error",
                                why + " for " + Eligibility.ageGroupLabel(ageGroup, o.custom()) + " — choose "
                                        + Eligibility.ageGroupLabel(eligible.get(0), o.custom())
                                        + (eligible.size() > 1 ? " or another group they fit" : "")));
                    } else if (!Objects.equals(ageGroup, lowest) && !Eligibility.isCustomAgeGroup(ageGroup)) {
                        issues.add(issue(
                                "ageGroup",
                                "info",
                                "Playing up — their own group is " + Eligibility.ageGroupLabel(lowest, List.of())
                                        + "."));
                    }
                }

                List<String> offeredApp = gender != null ? o.apparatus(gender) : List.of();
                List<?> chosen = WalkInForms.list(row.get("apparatus"));
                if (!offeredApp.isEmpty() && chosen.isEmpty()) {
                    issues.add(issue("apparatus", "error", "Tick at least one apparatus"));
                }
                List<String> notOffered = new ArrayList<>();
                for (Object a : chosen) {
                    if (!offeredApp.contains(a)) {
                        notOffered.add(JsValues.string(a));
                    }
                }
                if (gender != null && !notOffered.isEmpty()) {
                    issues.add(issue(
                            "apparatus",
                            "error",
                            "Not offered for " + ("Male".equals(gender) ? "boys" : "girls") + ": "
                                    + String.join(", ", notOffered)));
                }

                if (gender != null && JsValues.truthy(ageGroup) && cap != null) {
                    int count = squadCount.merge(gender + ":" + JsValues.string(ageGroup), 1, Integer::sum);
                    if (count > cap) {
                        issues.add(issue("ageGroup", "error", "Squad full: at most " + cap + " per age group"));
                    }
                }

                if (!firstName.isEmpty() && !lastName.isEmpty() && dob != null) {
                    String key = firstName + "|" + lastName + "|" + JsValues.string(row.get("dateOfBirth"));
                    if (duplicateKeys.containsKey(key)) {
                        issues.add(issue(
                                "firstName",
                                "error",
                                "Same player as row " + duplicateKeys.get(key) + " on this form"));
                    } else {
                        duplicateKeys.put(key, rows.size() + 1);
                    }
                }

                if (!firstName.isEmpty() && !lastName.isEmpty()) {
                    matches = matchesFor(row, draft, competition, teamPlayers);
                }
                if (coach) {
                    matches.removeIf(m -> !Boolean.TRUE.equals(m.get("sameTeam")) && !"exact".equals(m.get("kind")));
                }
                link = resolveMatch(row, matches);
                Map<String, Object> heldExact = null;
                for (Map<String, Object> m : matches) {
                    if ("exact".equals(m.get("kind")) && Boolean.TRUE.equals(m.get("heldElsewhere"))) {
                        heldExact = m;
                        break;
                    }
                }
                if (coach && heldExact != null && !"linked".equals(link.state())) {
                    issues.add(issue(
                            "match",
                            "error",
                            heldExact.get("name") + " (" + JsValues.string(heldExact.get("loginId"))
                                    + ") is registered with "
                                    + heldName(heldExact) + " for " + level
                                    + ". If this is a different child, ask the competition admin to register them."));
                }
                if ("linked".equals(link.state())) {
                    Map<String, Object> m = Objects.requireNonNull(link.match());
                    String id = JsValues.string(m.get("_id"));
                    String who = m.get("name") + " (" + JsValues.string(m.get("loginId")) + ")";
                    Object enteredFor = m.get("enteredFor");
                    if (Boolean.TRUE.equals(m.get("heldElsewhere"))) {
                        issues.add(issue(
                                "match",
                                "error",
                                who + " is registered with " + heldName(m) + " for " + level
                                        + ". A player's team is final for each level — choose “a different child” only"
                                        + " if this is someone else."));
                    } else if ("this-team".equals(enteredFor)) {
                        issues.add(
                                issue("match", "error", who + " is already entered in this competition for this team"));
                    } else if (enteredFor != null) {
                        issues.add(issue(
                                "match", "error", who + " is already entered in this competition for " + enteredFor));
                    } else if (linkedIds.contains(id)) {
                        issues.add(issue(
                                "match",
                                "error",
                                JsValues.string(m.get("loginId")) + " is already used by another row on this form"));
                    } else if (JsValues.truthy(m.get("gender")) && gender != null && !gender.equals(m.get("gender"))) {
                        issues.add(issue(
                                "match",
                                "error",
                                JsValues.string(m.get("loginId")) + " is registered as "
                                        + ("Male".equals(m.get("gender")) ? "a boy" : "a girl")
                                        + " — check the gender or choose \"a different child\""));
                    } else {
                        issues.add(issue(
                                "match",
                                "info",
                                "Will use the existing Player ID " + JsValues.string(m.get("loginId"))
                                        + (link.auto() ? " (same name and date of birth)" : "")));
                        if (m.get("heldAt") == null
                                && JsValues.truthy(m.get("team"))
                                && !Boolean.TRUE.equals(m.get("sameTeam"))) {
                            issues.add(issue(
                                    "match",
                                    "warning",
                                    m.get("name") + " becomes this team's for " + level + "; they stay with "
                                            + m.get("team") + " at the levels where they are registered with them"));
                        }
                    }
                    linkedIds.add(id);
                } else if ("choose".equals(link.state())) {
                    boolean anyExact = matches.stream().anyMatch(m -> "exact".equals(m.get("kind")));
                    issues.add(
                            issue(
                                    "match",
                                    "error",
                                    anyExact
                                            ? "This child already has a Player ID. Choose the existing player, or “a different child”."
                                            : "This may be a child who already has a Player ID (the photo may be misread). Choose one."));
                } else if ("new".equals(link.state())
                        && matches.stream().anyMatch(m -> "exact".equals(m.get("kind")))) {
                    Map<String, Object> taken = null;
                    for (Map<String, Object> m : matches) {
                        if ("exact".equals(m.get("kind")) && Boolean.TRUE.equals(m.get("heldElsewhere"))) {
                            taken = m;
                            break;
                        }
                    }
                    issues.add(
                            issue(
                                    "match",
                                    "warning",
                                    taken != null
                                            ? "Registered as a different child from " + taken.get("name") + " ("
                                                    + heldName(taken) + ", " + level + ") — a new Player ID"
                                            : "Registered as a different child from the existing player with this name and date of birth"));
                }
            }

            for (Map<String, Object> i : issues) {
                if ("error".equals(i.get("level"))) {
                    blocking++;
                }
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("_id", row.get("_id"));
            if (row.containsKey("source")) {
                out.put("source", row.get("source"));
            }
            out.put("excelRow", row.get("excelRow"));
            out.put("page", row.get("page"));
            out.put("rowNo", row.get("rowNo"));
            out.put("firstName", firstName);
            out.put("lastName", lastName);
            out.put("dateOfBirth", JsValues.or(row.get("dateOfBirth"), ""));
            out.put("dobRaw", JsValues.or(row.get("dobRaw"), ""));
            out.put("gender", gender);
            out.put("writtenAgeGroup", JsValues.or(row.get("writtenAgeGroup"), null));
            out.put("ageGroup", JsValues.or(ageGroup, null));
            out.put("apparatus", JsValues.or(row.get("apparatus"), List.of()));
            out.put("confidence", JsValues.or(row.get("confidence"), Map.of()));
            boolean confirmDuplicate = JsValues.truthy(row.get("confirmDuplicate"));
            out.put("confirmDuplicate", confirmDuplicate);
            out.put("matchChoice", JsValues.or(row.get("matchChoice"), confirmDuplicate ? "new" : null));
            out.put("matchPlayer", JsValues.or(row.get("matchPlayer"), null));
            List<Map<String, Object>> shown = new ArrayList<>();
            for (Map<String, Object> m : matches) {
                Map<String, Object> s = new LinkedHashMap<>(m);
                Object enteredFor = s.remove("enteredFor");
                s.put("enteredHere", JsValues.truthy(enteredFor));
                shown.add(s);
            }
            out.put("matches", shown);
            if ("linked".equals(link.state())) {
                Map<String, Object> m = Objects.requireNonNull(link.match());
                Map<String, Object> lp = new LinkedHashMap<>();
                lp.put("_id", m.get("_id"));
                if (m.containsKey("loginId")) {
                    lp.put("loginId", m.get("loginId"));
                }
                lp.put("name", m.get("name"));
                lp.put("auto", link.auto());
                out.put("linkedPlayer", lp);
            } else {
                out.put("linkedPlayer", null);
            }
            out.put("age", age);
            out.put("lowestAgeGroup", lowest);
            out.put("eligibleAgeGroups", eligible);
            out.put("player", JsValues.or(row.get("player"), null));
            out.put("loginId", JsValues.or(row.get("loginId"), null));
            out.put("entered", JsValues.truthy(row.get("entered")));
            out.put("issues", issues);
            rows.add(out);
        }

        double consentMs = CONSENT_AGE * 365.25 * 24 * 3600 * 1000;
        boolean needsConsent = false;
        for (Map<String, Object> row : rows) {
            Date dob = parseDate(row.get("dateOfBirth"));
            if (!JsValues.truthy(row.get("player"))
                    && row.get("linkedPlayer") == null
                    && dob != null
                    && (clock.millis() - dob.getTime()) < consentMs) {
                needsConsent = true;
                break;
            }
        }
        if (needsConsent && !JsValues.truthy(draft.get("guardianConsent"))) {
            blocking++;
        }
        return new Checked(cutoffYear, sections, rows, blocking, needsConsent);
    }

    private static String heldName(Map<String, Object> m) {
        return JsValues.string(JsValues.get(m.get("heldAt"), "name"));
    }

    /** player-team.util.js {@code rosterFilter(teamId)}, a missing team included. */
    private static Map<String, Object> rosterFilter(@Nullable String teamId) {
        Object id = teamId != null && ObjectId.isValid(teamId) ? new ObjectId(teamId) : teamId;
        Document byTeam = new Document("team", id);
        Document byLevel = new Document("levelTeams.team", id);
        return new Document("$or", List.of(byTeam, byLevel));
    }

    private static @Nullable Object oid(@Nullable String id) {
        return id != null && ObjectId.isValid(id) ? new ObjectId(id) : id;
    }

    /**
     * {@code _matchesFor(row, draft, competition, teamPlayers)}: the coach's team and anyone with the same name or
     * date of birth, each classified by {@link PlayerMatch}, exact first and this team's first, at most five.
     */
    private List<Map<String, Object>> matchesFor(
            Map<?, ?> row, Document draft, Document competition, List<Document> teamPlayers) {
        Map<String, Document> found = new LinkedHashMap<>();
        for (Document p : teamPlayers) {
            found.putIfAbsent(JsValues.string(p.get("_id")), p);
        }
        Map<String, Object> byName = new LinkedHashMap<>();
        byName.put(
                "firstName",
                new BsonRegularExpression("^" + literal(escapeName(titleCase(row.get("firstName")))) + "$", "i"));
        byName.put(
                "lastName",
                new BsonRegularExpression("^" + literal(escapeName(titleCase(row.get("lastName")))) + "$", "i"));
        List<Map<String, Object>> or = new ArrayList<>();
        or.add(byName);
        Date dob = parseDate(row.get("dateOfBirth"));
        if (dob != null) {
            Document range = new Document("$gte", dob).append("$lt", new Date(dob.getTime() + 24L * 3600 * 1000));
            or.add(Map.of("dateOfBirth", range));
        }
        for (Document p : compat.find(mongo.getDb(), "Player", Map.of("$or", or), MATCH_FIELDS, null, 0, 25)) {
            found.putIfAbsent(JsValues.string(p.get("_id")), p);
        }

        Object level = competition.get("level");
        boolean hasLevel = JsValues.truthy(level);
        Set<String> teamIds = new LinkedHashSet<>();
        for (Document p : found.values()) {
            String own = WalkInForms.idOf(p.get("team"));
            String atLevel = hasLevel ? PlayerTeams.teamAtLevel(p, level) : null;
            for (String id : new String[] {own, atLevel}) {
                if (JsValues.truthy(id)) {
                    teamIds.add(id);
                }
            }
        }
        Map<String, Object> teamName = new HashMap<>();
        if (!teamIds.isEmpty()) {
            List<Object> ids = new ArrayList<>();
            teamIds.forEach(id -> ids.add(oid(id)));
            for (Document t : compat.find(mongo.getDb(), "Team", Map.of("_id", Map.of("$in", ids)), "name")) {
                teamName.put(JsValues.string(t.get("_id")), t.get("name"));
            }
        }
        Map<String, String> enteredBy = new HashMap<>();
        for (Object rt : WalkInForms.list(competition.get("registeredTeams"))) {
            for (Object e : WalkInForms.list(JsValues.get(rt, "players"))) {
                Object player = JsValues.get(e, "player");
                if (JsValues.truthy(player)) {
                    Object name = teamName.get(WalkInForms.idOf(JsValues.get(rt, "team")));
                    enteredBy.put(
                            JsValues.string(player),
                            WalkInForms.sameId(JsValues.get(rt, "coach"), draft.get("coach"))
                                    ? "this-team"
                                    : JsValues.truthy(name) ? JsValues.string(name) : "another team");
                }
            }
        }

        String draftTeam = WalkInForms.idOf(draft.get("team"));
        List<Map<String, Object>> out = new ArrayList<>();
        for (Document p : found.values()) {
            String kind = PlayerMatch.matchKind(row, p);
            if (kind == null) {
                continue;
            }
            String atLevel = hasLevel ? PlayerTeams.teamAtLevel(p, level) : null;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("_id", p.get("_id"));
            if (p.containsKey("loginId")) {
                m.put("loginId", p.get("loginId"));
            }
            m.put("name", WalkInForms.fullName(p).replaceAll("(?i)&#x27;", "'"));
            m.put("dateOfBirth", p.get("dateOfBirth") instanceof Date d ? PlayerMatch.isoDay(d) : null);
            m.put("gender", JsValues.or(p.get("gender"), null));
            Object own = teamName.get(WalkInForms.idOf(p.get("team")));
            m.put("team", JsValues.truthy(p.get("team")) ? (JsValues.truthy(own) ? own : "another team") : null);
            m.put("sameTeam", isOnTeam(p, draftTeam));
            if (JsValues.truthy(atLevel)) {
                Map<String, Object> held = new LinkedHashMap<>();
                held.put("_id", atLevel);
                Object name = teamName.get(atLevel);
                held.put("name", JsValues.truthy(name) ? name : "another team");
                m.put("heldAt", held);
            } else {
                m.put("heldAt", null);
            }
            m.put("heldElsewhere", JsValues.truthy(atLevel) && !Objects.equals(atLevel, draftTeam));
            m.put("kind", kind);
            m.put("enteredFor", enteredBy.get(JsValues.string(p.get("_id"))));
            out.add(m);
        }
        // a stable sort: exact before close, then this team's first
        out.sort((a, b) -> {
            int rank = Integer.compare("exact".equals(a.get("kind")) ? 0 : 1, "exact".equals(b.get("kind")) ? 0 : 1);
            return rank != 0
                    ? rank
                    : Integer.compare(
                            Boolean.TRUE.equals(b.get("sameTeam")) ? 1 : 0,
                            Boolean.TRUE.equals(a.get("sameTeam")) ? 1 : 0);
        });
        return out.size() > 5 ? new ArrayList<>(out.subList(0, 5)) : out;
    }

    /** player-team.util.js {@code isOnTeam(player, teamId)}: this team at any level, or the old team. */
    private static boolean isOnTeam(Map<?, ?> player, @Nullable String teamId) {
        if (!JsValues.truthy(teamId)) {
            return false;
        }
        if (Objects.equals(WalkInForms.idOf(player.get("team")), teamId)) {
            return true;
        }
        for (Object e : WalkInForms.list(player.get("levelTeams"))) {
            if (Objects.equals(WalkInForms.idOf(JsValues.get(e, "team")), teamId)) {
                return true;
            }
        }
        return false;
    }

    record Link(String state, @Nullable Map<String, Object> match, boolean auto) {}

    /**
     * {@code _resolveMatch(row, matches)}: the admin's answer when there is one; one exact match on this team or on no
     * team links itself; anything else that matched must be chosen.
     */
    private static Link resolveMatch(Map<?, ?> row, List<Map<String, Object>> matches) {
        Object choice =
                JsValues.or(row.get("matchChoice"), JsValues.truthy(row.get("confirmDuplicate")) ? "new" : null);
        if ("new".equals(choice)) {
            return new Link("new", null, false);
        }
        if ("existing".equals(choice)) {
            for (Map<String, Object> m : matches) {
                if (WalkInForms.sameId(m.get("_id"), row.get("matchPlayer"))) {
                    return new Link("linked", m, false);
                }
            }
            return new Link(matches.isEmpty() ? "none" : "choose", null, false);
        }
        if (matches.isEmpty()) {
            return new Link("none", null, false);
        }
        List<Map<String, Object>> exact =
                matches.stream().filter(m -> "exact".equals(m.get("kind"))).toList();
        if (matches.size() == 1
                && exact.size() == 1
                && !Boolean.TRUE.equals(exact.get(0).get("heldElsewhere"))
                && (Boolean.TRUE.equals(exact.get(0).get("sameTeam"))
                        || !JsValues.truthy(exact.get(0).get("team")))) {
            return new Link("linked", exact.get(0), true);
        }
        return new Link("choose", null, false);
    }

    // ---- money

    /** {@code _feeBreakdown(registration, competition)}: what the coach owes now, the late fee on each new player. */
    private Map<String, Object> feeBreakdown(Map<?, ?> registration, Document competition) {
        List<Object> owing = Fees.unpaidPlayers(
                JsValues.or(registration.get("players"), List.of()),
                JsValues.or(registration.get("paidEntries"), List.of()));
        double late;
        try {
            late = Fees.lateFeePerPlayer(competition, null, clock.millis());
            late = Double.isNaN(late) ? 0 : late; // `|| 0`
        } catch (RuntimeException e) {
            late = 0;
        }
        double entryFees = 0;
        for (Object e : owing) {
            try {
                entryFees += Fees.calculatePlayerFee(e, competition);
            } catch (RuntimeException ex) {
                // a player the fee rules cannot price adds nothing, as in Node
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("newPlayers", owing.size());
        out.put("paidPlayers", WalkInForms.list(registration.get("paidEntries")).size());
        out.put("entryFees", entryFees);
        out.put("lateFeePerPlayer", late);
        out.put("lateFeeTotal", late * owing.size());
        out.put("total", entryFees + late * owing.size());
        return out;
    }

    // ---- the form

    /** {@code view(actor, draftId)}: the form as the desk shows it, every row checked. */
    public Map<String, Object> view(Principal actor, Object draftId) {
        Document draft = compat.findById(mongo.getDb(), WalkInForms.MODEL, draftId, null);
        if (draft == null) {
            throw ApiException.of(ErrorCode.NOT_FOUND, "Walk-in registration not found", Map.of());
        }
        compat.populate(mongo.getDb(), WalkInForms.MODEL, List.of(draft), "coach", "firstName lastName email phone");
        compat.populate(mongo.getDb(), WalkInForms.MODEL, List.of(draft), "team", "name");
        if (WalkInForms.isCoach(actor) && !WalkInForms.sameId(draft.get("coach"), actor.id())) {
            throw ApiException.of(ErrorCode.NOT_FOUND, "Walk-in registration not found", Map.of());
        }
        Document competition = forms.meetFor(actor, Objects.requireNonNull(draft.get("competition")), false);
        Checked checked = check(draft, competition, WalkInForms.isCoach(actor));
        Map<?, ?> registration = WalkInForms.registrationOf(competition, draft.get("coach"));
        Object status = draft.get("status");
        if ("submitted".equals(status) && registration != null && JsValues.truthy(registration.get("isSubmitted"))) {
            Map<String, Object> set = new LinkedHashMap<>();
            set.put("status", "paid");
            set.put("paidAt", new Date(clock.millis()));
            compat.findOneAndUpdate(
                    mongo.getDb(), WalkInForms.MODEL, Map.of("_id", draft.get("_id")), Map.of("$set", set));
            status = "paid";
        }
        Map<String, Object> window = Fees.resolveFeeWindow(competition, null, clock.millis());

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("_id", draft.get("_id"));
        out.put("status", status);
        if (draft.containsKey("guardianConsent")) {
            out.put("guardianConsent", draft.get("guardianConsent"));
        }
        if (draft.get("coach") instanceof Map<?, ?> c) {
            Map<String, Object> coach = new LinkedHashMap<>();
            coach.put("_id", c.get("_id"));
            coach.put("name", WalkInForms.fullName(c));
            if (c.containsKey("email")) {
                coach.put("email", c.get("email"));
            }
            coach.put("phone", JsValues.or(c.get("phone"), null));
            out.put("coach", coach);
        } else {
            out.put("coach", null);
        }
        if (draft.get("team") instanceof Map<?, ?> t) {
            Map<String, Object> team = new LinkedHashMap<>();
            team.put("_id", t.get("_id"));
            if (t.containsKey("name")) {
                team.put("name", t.get("name"));
            }
            out.put("team", team);
        } else {
            out.put("team", null);
        }
        Map<String, Object> meet = new LinkedHashMap<>();
        meet.put("_id", competition.get("_id"));
        for (String key : List.of("name", "place", "startDate", "endDate")) {
            if (competition.containsKey(key)) {
                meet.put(key, competition.get(key));
            }
        }
        meet.put("ageCutoffYear", checked.cutoffYear());
        meet.put("maxTeamSize", JsValues.or(competition.get("maxTeamSize"), null));
        if (competition.containsKey("playerFee")) {
            meet.put("playerFee", competition.get("playerFee"));
        }
        meet.put("feePhase", window.get("phase"));
        meet.put("lateFeePerPlayer", window.get("lateFeePerPlayer"));
        meet.put("sections", checked.sections());
        meet.put("customAgeGroups", Eligibility.customAgeGroupsOf(competition));
        meet.put("formPages", formPages(rulebooks.current()));
        out.put("competition", meet);
        out.put("scans", JsValues.or(draft.get("scans"), List.of()));
        out.put("rows", checked.rows());
        out.put("blocking", checked.blocking());
        if (registration != null) {
            boolean submitted = JsValues.truthy(registration.get("isSubmitted"));
            int paidPlayers = WalkInForms.list(registration.get("paidEntries")).size();
            Map<String, Object> reg = new LinkedHashMap<>();
            reg.put("players", WalkInForms.list(registration.get("players")).size());
            reg.put("isSubmitted", submitted);
            if (registration.containsKey("paymentStatus")) {
                reg.put("paymentStatus", registration.get("paymentStatus"));
            }
            reg.put("paymentAmount", registration.get("paymentAmount"));
            reg.put("paymentId", JsValues.or(registration.get("paymentId"), null));
            reg.put(
                    "amountDue",
                    submitted
                            ? (Object) 0
                            : Fees.calculateTeamPaymentAmount(
                                    JsValues.or(registration.get("players"), List.of()),
                                    competition,
                                    null,
                                    JsValues.or(registration.get("paidEntries"), List.of()),
                                    clock.millis()));
            reg.put("paidPlayers", paidPlayers);
            reg.put("reopened", !submitted && paidPlayers > 0);
            reg.put("fees", submitted ? null : feeBreakdown(registration, competition));
            out.put("registration", reg);
            Set<String> skip = new HashSet<>();
            for (Object row : WalkInForms.list(draft.get("rows"))) {
                String id = WalkInForms.idOf(JsValues.get(row, "player"));
                if (JsValues.truthy(id)) {
                    skip.add(id);
                }
            }
            out.put("squad", forms.squad(registration, skip));
        } else {
            out.put("registration", null);
            out.put("squad", List.of());
        }
        out.put("imports", JsValues.or(draft.get("imports"), List.of()));
        out.put("submittedAt", JsValues.or(draft.get("submittedAt"), null));
        out.put("paidAt", JsValues.or(draft.get("paidAt"), null));
        return out;
    }

    // ---- the coach's paper form

    /**
     * {@code coachPaperForm(actor, competitionId)}: the coach's unfinished form at the meet (the newest draft or
     * submitted one, as its view), and whether their squad is already submitted (then the page offers no scanning).
     */
    public Map<String, Object> coachPaperForm(Principal actor, Object competitionId) {
        Document competition = forms.meetFor(actor, competitionId, false);
        Map<String, Object> filter = new LinkedHashMap<>();
        filter.put("competition", competitionId);
        filter.put("coach", actor.id());
        filter.put("status", Map.of("$in", List.of("draft", "submitted")));
        List<Document> open =
                compat.find(mongo.getDb(), WalkInForms.MODEL, filter, null, new Document("updatedAt", -1), 0, 1);
        Map<?, ?> registration = WalkInForms.registrationOf(competition, actor.id());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put(
                "draft",
                open.isEmpty()
                        ? null
                        : view(actor, Objects.requireNonNull(open.get(0).get("_id"))));
        out.put("squadSubmitted", registration != null && JsValues.truthy(registration.get("isSubmitted")));
        return out;
    }

    // ---- payment (the coach's own checkout, taken by the admin)

    private record Payable(String coachId, String competitionId) {}

    /** {@code _payable(actor, draftId)}: a submitted form, never the coach's own (they pay from the dashboard). */
    private Payable payable(Principal actor, Object draftId) {
        if (WalkInForms.isCoach(actor)) {
            throw ApiException.of(ErrorCode.BUSINESS_RULE_VIOLATION, "Pay from your dashboard (Pay Fees).", Map.of());
        }
        Document draft = forms.draftFor(actor, draftId, true);
        if (!"submitted".equals(draft.get("status"))) {
            throw ApiException.of(
                    ErrorCode.BUSINESS_RULE_VIOLATION, "Submit the form before taking payment.", Map.of());
        }
        return new Payable(
                Objects.requireNonNull(WalkInForms.idOf(draft.get("coach"))),
                Objects.requireNonNull(WalkInForms.idOf(draft.get("competition"))));
    }

    /** {@code createPaymentOrder(actor, draftId)}: the coach's Razorpay order, noting the Admin who takes it. */
    public Map<String, Object> createPaymentOrder(Principal actor, Object draftId) {
        Payable p = payable(actor, draftId);
        return payments.createOrder(p.coachId(), p.competitionId(), JsValues.string(actor.id()));
    }

    /** {@code verifyPayment(actor, draftId, payload)}: the checkout's answer verified, the team submitted. */
    public Map<String, Object> verifyPayment(Principal actor, Object draftId, Map<String, Object> payload) {
        Payable p = payable(actor, draftId);
        Map<String, Object> out = payments.verify(p.coachId(), p.competitionId(), payload, JsValues.string(actor.id()));
        return paid(actor, draftId, "razorpay", out);
    }

    /** {@code resubmitPaid(actor, draftId)}: a reopened team with nobody new to pay for, or any team at a free meet, submitted at no charge. */
    public Map<String, Object> resubmitPaid(Principal actor, Object draftId) {
        Payable p = payable(actor, draftId);
        Map<String, Object> out = payments.resubmit(p.coachId(), p.competitionId());
        return paid(actor, draftId, Boolean.TRUE.equals(out.get("freeEntry")) ? "free" : "already-paid", out);
    }

    /** {@code quoteDiscount(actor, draftId, code)}. */
    public Map<String, Object> quoteDiscount(Principal actor, Object draftId, @Nullable Object code) {
        Payable p = payable(actor, draftId);
        return payments.quote(p.coachId(), p.competitionId(), code);
    }

    /** {@code redeemDiscount(actor, draftId, code)}. */
    public Map<String, Object> redeemDiscount(Principal actor, Object draftId, @Nullable Object code) {
        Payable p = payable(actor, draftId);
        Map<String, Object> out = payments.redeem(p.coachId(), p.competitionId(), code, JsValues.string(actor.id()));
        return paid(actor, draftId, "discount", out);
    }

    /** {@code _markPaid(actor, draftId, method)}, then {@code { ...result, draft: view }}. */
    private Map<String, Object> paid(Principal actor, Object draftId, String method, Map<String, Object> result) {
        Map<String, Object> set = new LinkedHashMap<>();
        set.put("status", "paid");
        set.put("paidAt", new Date(clock.millis()));
        compat.findOneAndUpdate(mongo.getDb(), WalkInForms.MODEL, Map.of("_id", draftId), Map.of("$set", set));
        Document draft = Objects.requireNonNull(compat.findById(mongo.getDb(), WalkInForms.MODEL, draftId, null));
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("draft", JsValues.string(draftId));
        details.put("method", method);
        desk.audit(actor, "WALK_IN_PAID", "competition", Objects.requireNonNull(draft.get("competition")), details);
        Map<String, Object> out = new LinkedHashMap<>(result);
        out.put("draft", view(actor, draftId));
        return out;
    }

    /** {@code slip(actor, draftId)}: the printable summary of a form, built from its view. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> slip(Principal actor, Object draftId) {
        Map<String, Object> view = view(actor, draftId);
        Map<String, Object> meet = (Map<String, Object>) Objects.requireNonNull(view.get("competition"));
        Map<String, Object> competition = new LinkedHashMap<>();
        copy(meet, competition, "name", "place", "startDate");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("competition", competition);
        out.put("coach", view.get("coach"));
        out.put("team", view.get("team"));
        out.put("status", view.get("status"));
        if (view.get("registration") instanceof Map<?, ?> reg) {
            Map<String, Object> payment = new LinkedHashMap<>();
            if (reg.containsKey("paymentStatus")) {
                payment.put("status", reg.get("paymentStatus"));
            }
            payment.put("amount", reg.get("paymentAmount"));
            payment.put("paymentId", reg.get("paymentId"));
            out.put("payment", payment);
        } else {
            out.put("payment", null);
        }
        out.put("paidAt", view.get("paidAt"));
        List<Map<String, Object>> players = new ArrayList<>();
        for (Object row : WalkInForms.list(view.get("rows"))) {
            if (!JsValues.truthy(JsValues.get(row, "player"))) {
                continue;
            }
            Map<String, Object> p = new LinkedHashMap<>();
            p.put("name", titleCase(JsValues.get(row, "firstName")) + " " + titleCase(JsValues.get(row, "lastName")));
            copy((Map<?, ?>) row, p, "loginId", "gender", "ageGroup", "apparatus", "dateOfBirth");
            players.add(p);
        }
        out.put("players", players);
        return out;
    }

    /** Copies the keys {@code from} has; JSON drops a JS {@code undefined}, so a missing key stays missing. */
    private static void copy(Map<?, ?> from, Map<String, Object> to, String... keys) {
        for (String key : keys) {
            if (from.containsKey(key)) {
                to.put(key, from.get(key));
            }
        }
    }

    /**
     * {@code saveRows(actor, draftId, { rows, guardianConsent })}: the form's rows as the desk sends them. A row
     * already registered keeps what it was (and is put back when dropped); a known row keeps its scan and Excel facts.
     */
    public Map<String, Object> saveRows(
            Principal actor, Object draftId, Object rows, @Nullable Object guardianConsent) {
        Document draft = forms.draftFor(actor, draftId, true);
        if (!"draft".equals(draft.get("status"))) {
            throw ApiException.of(ErrorCode.BUSINESS_RULE_VIOLATION, "This form is already submitted.", Map.of());
        }
        Document competition = forms.meetFor(actor, Objects.requireNonNull(draft.get("competition")), false);
        WalkInForms.refuseIfSquadSubmitted(actor, draft, competition);
        if (!(rows instanceof List<?> sent) || sent.size() > MAX_ROWS) {
            throw ApiException.of(ErrorCode.VALIDATION_ERROR, "Send between 0 and " + MAX_ROWS + " rows", Map.of());
        }
        Rulebook r = rulebooks.current();
        List<String> apparatusNames = new ArrayList<>();
        r.apparatus().all().forEach(a -> apparatusNames.add(a.wire()));
        List<?> current = WalkInForms.list(draft.get("rows"));
        Map<String, Object> locked = new LinkedHashMap<>();
        for (Object row : current) {
            if (JsValues.truthy(JsValues.get(row, "player"))) {
                locked.put(JsValues.string(JsValues.get(row, "_id")), row);
            }
        }
        List<Object> next = new ArrayList<>();
        for (Object item : sent) {
            Object rawId = JsValues.get(item, "_id");
            String id = JsValues.truthy(rawId) ? JsValues.string(rawId) : null;
            if (id != null && locked.containsKey(id)) {
                next.add(locked.get(id));
                continue;
            }
            Map<?, ?> known = null;
            for (Object row : current) {
                if (id != null && id.equals(JsValues.string(JsValues.get(row, "_id")))) {
                    known = (Map<?, ?>) row;
                    break;
                }
            }
            Map<String, Object> out = new LinkedHashMap<>();
            if (known != null) {
                out.put("_id", known.get("_id"));
            }
            Object source = known == null ? null : known.get("source");
            out.put("source", JsValues.truthy(source) ? source : "manual");
            if (known != null && JsValues.truthy(known.get("excelRow"))) {
                out.put("excelRow", known.get("excelRow"));
            }
            out.put("page", known == null ? null : known.get("page"));
            out.put("rowNo", known == null ? null : known.get("rowNo"));
            if (known != null && known.get("confidence") != null) {
                out.put("confidence", known.get("confidence"));
            }
            Object ageGroup = JsValues.get(item, "ageGroup");
            Object written = known == null ? null : known.get("writtenAgeGroup");
            out.put(
                    "writtenAgeGroup",
                    "excel".equals(source)
                            ? written
                            : written != null ? written : JsValues.truthy(ageGroup) ? ageGroup : null);
            out.put("firstName", tidyName(JsValues.get(item, "firstName")));
            out.put("lastName", tidyName(JsValues.get(item, "lastName")));
            Object dob = JsValues.get(item, "dateOfBirth");
            out.put("dateOfBirth", JsStrings.trim(JsValues.truthy(dob) ? JsValues.string(dob) : ""));
            Object dobRaw = known == null ? null : known.get("dobRaw");
            out.put("dobRaw", JsValues.truthy(dobRaw) ? dobRaw : "");
            Object gender = JsValues.get(item, "gender");
            out.put("gender", brackets(r, gender) != null ? gender : null);
            out.put("ageGroup", JsValues.truthy(ageGroup) ? ageGroup : null);
            List<Object> apparatus = new ArrayList<>();
            if (JsValues.get(item, "apparatus") instanceof List<?> l) {
                for (Object a : l) {
                    if (apparatusNames.contains(a)) {
                        apparatus.add(a);
                    }
                }
            }
            out.put("apparatus", apparatus);
            out.put("confirmDuplicate", Boolean.TRUE.equals(JsValues.get(item, "confirmDuplicate")));
            Object choice = JsValues.get(item, "matchChoice");
            out.put("matchChoice", "existing".equals(choice) || "new".equals(choice) ? choice : null);
            Object matchPlayer = JsValues.get(item, "matchPlayer");
            out.put("matchPlayer", "existing".equals(choice) && JsValues.truthy(matchPlayer) ? matchPlayer : null);
            next.add(out);
        }
        // a registered row the client dropped is put back: it cannot be un-registered from here
        for (Map.Entry<String, Object> e : locked.entrySet()) {
            boolean kept = false;
            for (Object row : next) {
                if (e.getKey().equals(JsValues.string(JsValues.get(row, "_id")))) {
                    kept = true;
                    break;
                }
            }
            if (!kept) {
                next.add(e.getValue());
            }
        }
        Map<String, Object> set = new LinkedHashMap<>();
        set.put("rows", next);
        if (guardianConsent instanceof Boolean b) {
            set.put("guardianConsent", b);
        }
        compat.findOneAndUpdate(mongo.getDb(), WalkInForms.MODEL, Map.of("_id", draft.get("_id")), Map.of("$set", set));
        return view(actor, draftId);
    }

    /** {@code _teamActor(actor)}: the desk's actor as the player-team rule records it. */
    private static PlayerTeams.Actor teamActor(Principal actor) {
        if (WalkInForms.isCoach(actor)) {
            return new PlayerTeams.Actor(actor.id(), "coach");
        }
        return new PlayerTeams.Actor(
                actor.id(), CompetitionScope.isSuperAdmin(actor.user(), actor.userType()) ? "superadmin" : "admin");
    }

    /** The repository's {@code updateRow(id, rowId, fields)}: one row's progress, the others untouched. */
    private void updateRow(Object draftId, Object rowId, Map<String, Object> fields) {
        Map<String, Object> set = new LinkedHashMap<>();
        fields.forEach((k, v) -> set.put("rows.$." + k, v));
        Map<String, Object> q = new LinkedHashMap<>();
        q.put("_id", draftId);
        q.put("rows._id", rowId);
        compat.updateOne(mongo.getDb(), WalkInForms.MODEL, q, Map.of("$set", set), false);
    }

    /**
     * {@code submit(actor, draftId)}: every row registered (or linked to the child's existing Player ID) and entered,
     * one at a time with its progress written, under the form's submit lock. Safe to call again after a failure.
     */
    public Map<String, Object> submit(Principal actor, Object draftId) {
        Document draft = forms.draftFor(actor, draftId, true);
        Document competition = forms.meetFor(actor, Objects.requireNonNull(draft.get("competition")), false);
        if ("submitted".equals(draft.get("status"))) {
            return view(actor, draftId);
        }
        if (WalkInForms.list(draft.get("rows")).isEmpty()) {
            throw ApiException.of(ErrorCode.VALIDATION_ERROR, "There are no players on this form", Map.of());
        }
        Checked checked = check(draft, competition, WalkInForms.isCoach(actor));
        if (checked.needsConsent() && !JsValues.truthy(draft.get("guardianConsent"))) {
            throw ApiException.of(
                    ErrorCode.BUSINESS_RULE_VIOLATION,
                    "Confirm that a parent or guardian agreed for every player under 18",
                    Map.of("reason", "GUARDIAN_CONSENT"));
        }
        if (checked.blocking() > 0) {
            List<String> bad = new ArrayList<>();
            for (Map<String, Object> row : checked.rows()) {
                if (WalkInForms.list(row.get("issues")).stream()
                        .anyMatch(i -> "error".equals(JsValues.get(i, "level")))) {
                    bad.add(JsValues.string(row.get("_id")));
                }
            }
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("reason", "ROWS_INVALID");
            details.put("rows", bad);
            throw ApiException.of(ErrorCode.BUSINESS_RULE_VIOLATION, "Fix the rows marked in red first", details);
        }
        Map<?, ?> registration = WalkInForms.registrationOf(competition, draft.get("coach"));
        if (registration != null && JsValues.truthy(registration.get("isSubmitted"))) {
            throw ApiException.of(
                    ErrorCode.CONFLICT, "This coach's team is already submitted for this competition.", Map.of());
        }
        Object id = Objects.requireNonNull(draft.get("_id"));
        Date now = new Date(clock.millis());
        Map<String, Object> free = new LinkedHashMap<>();
        free.put("_id", id);
        free.put(
                "$or",
                List.of(
                        new Document("submitLockedAt", null),
                        new Document("submitLockedAt", new Document("$lt", new Date(now.getTime() - SUBMIT_LOCK_MS)))));
        Document locked = compat.findOneAndUpdate(
                mongo.getDb(), WalkInForms.MODEL, free, Map.of("$set", new Document("submitLockedAt", now)));
        if (locked == null) {
            throw ApiException.of(
                    ErrorCode.CONFLICT,
                    "This form is being submitted from another screen. Wait a moment and refresh.",
                    Map.of());
        }
        String coachId = Objects.requireNonNull(WalkInForms.idOf(draft.get("coach")));
        Object teamId = Objects.requireNonNull(draft.get("team"));
        Object level = competition.get("level");
        PlayerTeams.Actor who = teamActor(actor);
        // An imported sheet mails the coach ONE list of Player IDs, not one mail per player (owner Q4).
        boolean fromExcel =
                WalkInForms.list(locked.get("rows")).stream().anyMatch(r -> "excel".equals(JsValues.get(r, "source")));
        Map<String, Map<String, Object>> checkedRow = new HashMap<>();
        for (Map<String, Object> row : checked.rows()) {
            checkedRow.put(JsValues.string(row.get("_id")), row);
        }
        try {
            List<?> rows = WalkInForms.list(locked.get("rows"));
            for (Object item : rows) {
                Map<?, ?> row = (Map<?, ?>) item;
                Object rowId = Objects.requireNonNull(row.get("_id"));
                Object playerId = row.get("player");
                Object loginId = row.get("loginId");
                if (!JsValues.truthy(playerId)) {
                    Map<String, Object> mine = checkedRow.get(JsValues.string(rowId));
                    Object reuse = mine == null ? null : mine.get("linkedPlayer");
                    if (reuse != null) {
                        Document existing = compat.findById(
                                mongo.getDb(), "Player", Objects.requireNonNull(JsValues.get(reuse, "_id")), null);
                        if (existing == null) {
                            throw ApiException.of(ErrorCode.NOT_FOUND, "Player not found", Map.of());
                        }
                        Object existingId = Objects.requireNonNull(existing.get("_id"));
                        playerTeams.ensureForEntry(existingId, teamId, level, who, "walk-in-desk", true);
                        playerId = existingId;
                        loginId = existing.get("loginId");
                        Map<String, Object> names = new LinkedHashMap<>();
                        names.put(
                                "firstName",
                                tidyName(JsValues.string(existing.get("firstName"))
                                        .replaceAll("(?i)&#x27;", "'")));
                        names.put(
                                "lastName",
                                tidyName(JsValues.string(existing.get("lastName"))
                                        .replaceAll("(?i)&#x27;", "'")));
                        updateRow(id, rowId, names);
                        Map<String, Object> details = new LinkedHashMap<>();
                        details.put("loginId", loginId);
                        details.put("draft", JsValues.string(draftId));
                        details.put("level", level);
                        details.put("team", JsValues.string(WalkInForms.idOf(teamId)));
                        desk.audit(actor, "WALK_IN_PLAYER_LINKED", "player", existingId, details);
                    } else {
                        Map<String, Object> input = new LinkedHashMap<>();
                        input.put("firstName", escapeName(titleCase(row.get("firstName"))));
                        input.put("lastName", escapeName(titleCase(row.get("lastName"))));
                        input.put("dateOfBirth", parseDate(row.get("dateOfBirth")));
                        input.put("gender", row.get("gender"));
                        input.put("guardianConsent", draft.get("guardianConsent"));
                        input.put("confirmDuplicate", true);
                        Map<String, Object> made =
                                signUp.register(coachId, input, null, level, who, "walk-in-desk", !fromExcel);
                        Map<?, ?> player = (Map<?, ?>) Objects.requireNonNull(made.get("player"));
                        playerId = player.get("_id");
                        loginId = player.get("loginId");
                        Map<String, Object> namesake = null;
                        for (Object m : WalkInForms.list(mine == null ? null : mine.get("matches"))) {
                            if ("exact".equals(JsValues.get(m, "kind"))) {
                                @SuppressWarnings("unchecked")
                                Map<String, Object> found = (Map<String, Object>) m;
                                namesake = found;
                                break;
                            }
                        }
                        if (namesake != null) {
                            Object heldAt = JsValues.get(namesake.get("heldAt"), "name");
                            Map<String, Object> details = new LinkedHashMap<>();
                            details.put("loginId", loginId);
                            details.put("draft", JsValues.string(draftId));
                            details.put("namesake", namesake.get("loginId"));
                            details.put(
                                    "namesakeTeam",
                                    JsValues.truthy(heldAt)
                                            ? heldAt
                                            : JsValues.truthy(namesake.get("team")) ? namesake.get("team") : null);
                            desk.audit(
                                    actor,
                                    "WALK_IN_DIFFERENT_CHILD",
                                    "player",
                                    Objects.requireNonNull(playerId),
                                    details);
                        }
                    }
                    Map<String, Object> progress = new LinkedHashMap<>();
                    progress.put("player", playerId);
                    progress.put("loginId", loginId);
                    updateRow(id, rowId, progress);
                }
                if (!JsValues.truthy(row.get("entered"))) {
                    Map<String, Object> payload = new LinkedHashMap<>();
                    payload.put("playerId", JsValues.string(playerId));
                    payload.put("ageGroup", row.get("ageGroup"));
                    payload.put("gender", row.get("gender"));
                    payload.put("apparatus", row.get("apparatus"));
                    entries.coachAddPlayer(
                            coachId, Objects.requireNonNull(draft.get("competition")), payload, who, "walk-in-desk");
                    updateRow(id, rowId, Map.of("entered", true));
                }
            }
            Map<String, Object> done = new LinkedHashMap<>();
            done.put("status", "submitted");
            done.put("submittedAt", new Date(clock.millis()));
            compat.findOneAndUpdate(mongo.getDb(), WalkInForms.MODEL, Map.of("_id", id), Map.of("$set", done));
            if (fromExcel) {
                mailPlayerIds(id, competition);
            }
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("draft", JsValues.string(draftId));
            details.put("coach", coachId);
            details.put("players", rows.size());
            desk.audit(actor, "WALK_IN_SUBMITTED", "competition", draft.get("competition"), details);
        } finally {
            compat.updateOne(
                    mongo.getDb(),
                    WalkInForms.MODEL,
                    Map.of("_id", id),
                    Map.of("$set", new Document("submitLockedAt", null)),
                    false);
        }
        return view(actor, draftId);
    }

    /**
     * {@code openDraft(actor, { competitionId, coachId })}: the coach's team entered (if it is not) and a form opened,
     * or the coach's unfinished one resumed.
     */
    public Map<String, Object> openDraft(Principal actor, Object competitionId, Object coachId) {
        Object coachRef = WalkInForms.isCoach(actor) ? Objects.requireNonNull(actor.id()) : coachId;
        Document competition = forms.meetFor(actor, competitionId, true);
        if (!WalkInForms.isCoach(actor)
                && !Boolean.TRUE.equals(
                        Fees.resolveFeeWindow(competition, null, clock.millis()).get("canPay"))) {
            throw ApiException.of(
                    ErrorCode.BUSINESS_RULE_VIOLATION, "This competition is not taking entries right now.", Map.of());
        }
        desk.coach(coachRef, null);
        Document team = desk.teamOf(coachRef);
        if (team == null) {
            throw ApiException.of(ErrorCode.VALIDATION_ERROR, "Create the coach's team first", Map.of());
        }
        Map<?, ?> registration = WalkInForms.registrationOf(competition, coachRef);
        if (registration != null && JsValues.truthy(registration.get("isSubmitted"))) {
            throw WalkInForms.isCoach(actor)
                    ? ApiException.of(
                            ErrorCode.CONFLICT,
                            "Your squad for this competition is already submitted. Register Player still creates Player"
                                    + " IDs; contact the competition office to add them to the squad.",
                            Map.of())
                    : ApiException.of(
                            ErrorCode.CONFLICT,
                            "This coach's team is already submitted for this competition. Unlock it to add players.",
                            Map.of("reason", "TEAM_SUBMITTED"));
        }
        Object teamId = Objects.requireNonNull(team.get("_id"));
        if (registration == null) {
            entries.coachRegisterTeam(teamId, competitionId, coachRef, !WalkInForms.isCoach(actor));
        }
        Map<String, Object> q = new LinkedHashMap<>();
        q.put("competition", competitionId);
        q.put("coach", coachRef);
        q.put("status", Map.of("$in", List.of("draft", "submitted")));
        List<Document> open =
                compat.find(mongo.getDb(), WalkInForms.MODEL, q, null, new Document("updatedAt", -1), 0, 1);
        if (!open.isEmpty()) {
            return view(actor, Objects.requireNonNull(open.get(0).get("_id")));
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("competition", competitionId);
        data.put("coach", coachRef);
        data.put("team", teamId);
        data.put("createdBy", Objects.requireNonNull(actor.id()));
        Document draft = compat.insertOne(mongo.getDb(), WalkInForms.MODEL, data);
        Object id = Objects.requireNonNull(draft.get("_id"));
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("coach", JsValues.string(coachRef));
        details.put("draft", JsValues.string(id));
        desk.audit(actor, "WALK_IN_DRAFT_OPENED", "competition", competitionId, details);
        return view(actor, id);
    }
}
