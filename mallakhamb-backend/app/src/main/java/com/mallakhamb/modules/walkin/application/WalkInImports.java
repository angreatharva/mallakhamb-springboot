package com.mallakhamb.modules.walkin.application;

import com.mallakhamb.engines.eligibility.Eligibility;
import com.mallakhamb.engines.rulebook.Rulebook;
import com.mallakhamb.engines.rulebook.RulebookRegistry;
import com.mallakhamb.platform.error.ApiException;
import com.mallakhamb.platform.error.ErrorCode;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.mongo.MongooseCompat;
import com.mallakhamb.platform.security.auth.Principal;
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

/** walk-in.service.js's Excel steps: {@code excelTemplate}, {@code parseExcel}, {@code importExcel}. */
@Service
public class WalkInImports {

    private static final int MAX_ROWS = 120;

    private final MongoTemplate mongo;
    private final MongooseCompat compat;
    private final WalkInForms forms;
    private final WalkInDesk desk;
    private final WalkInView view;
    private final WalkInExcel excel;
    private final RulebookRegistry rulebooks;
    private final java.time.Clock clock;

    WalkInImports(
            MongoTemplate mongo,
            MongooseCompat compat,
            WalkInForms forms,
            WalkInDesk desk,
            WalkInView view,
            WalkInExcel excel,
            RulebookRegistry rulebooks,
            java.time.Clock clock) {
        this.mongo = mongo;
        this.compat = compat;
        this.forms = forms;
        this.desk = desk;
        this.view = view;
        this.excel = excel;
        this.rulebooks = rulebooks;
        this.clock = clock;
    }

    public byte[] excelTemplate() {
        return excel.template();
    }

    /** {@code parseExcel(actor, buffer)}: the file read, nothing saved, and the coach if the email is known. */
    public Map<String, Object> parseExcel(byte @Nullable [] buffer) {
        Map<String, Object> parsed = new LinkedHashMap<>(excel.parse(buffer));
        Object email = ((Map<?, ?>) Objects.requireNonNull(parsed.get("coach"))).get("email");
        parsed.put("existingCoach", JsValues.truthy(email) ? desk.findCoach(email) : null);
        return parsed;
    }

    private static String key(Object row) {
        Object dob = JsValues.get(row, "dateOfBirth");
        Object raw = JsValues.get(row, "dobRaw");
        Object date = JsValues.truthy(dob) ? dob : JsValues.truthy(raw) ? raw : "";
        return WalkInView.tidyName(JsValues.get(row, "firstName")) + "|"
                + WalkInView.tidyName(JsValues.get(row, "lastName")) + "|" + JsValues.string(date);
    }

    private static ApiException invalid(String message) {
        return ApiException.of(ErrorCode.VALIDATION_ERROR, message, Map.of());
    }

    /**
     * {@code importExcel(actor, draftId, buffer, { fileName })}: a filled sheet's players added to this coach's form,
     * for the same review as a scanned page. A sheet with several teams adds only this coach's rows. A row already on
     * the form (same name and date of birth), and a player already entered for this team, is skipped: uploading the
     * same file twice adds nobody twice.
     */
    public Map<String, Object> importExcel(
            Principal actor, Object draftId, byte @Nullable [] buffer, @Nullable String fileName) {
        Document draft = forms.draftFor(actor, draftId, true);
        if (!"draft".equals(draft.get("status"))) {
            throw ApiException.of(ErrorCode.BUSINESS_RULE_VIOLATION, "This form is already submitted.", Map.of());
        }
        Document competition = forms.meetFor(actor, Objects.requireNonNull(draft.get("competition")), false);
        WalkInForms.refuseIfSquadSubmitted(actor, draft, competition);
        WalkInExcel.Parsed parsed = excel.parseTeams(buffer);
        WalkInExcel.SheetTeam team =
                parsed.teams().isEmpty() ? null : parsed.teams().get(0);
        int otherTeams = 0;
        if (team != null && !"MKXL1".equals(parsed.format())) {
            Document coach =
                    compat.findById(mongo.getDb(), "Coach", Objects.requireNonNull(draft.get("coach")), "email");
            String email =
                    coach == null ? "" : JsValues.string(coach.get("email")).toLowerCase(java.util.Locale.ROOT);
            team = parsed.teams().stream()
                    .filter(t -> t.key().equals(email))
                    .findFirst()
                    .orElse(null);
            otherTeams = parsed.teams().size() - (team != null ? 1 : 0);
            if (team == null) {
                throw invalid("This sheet has no rows for " + email
                        + ". To register the teams in it, use \"Import teams from Excel\".");
            }
        }
        if (team == null) {
            Map<String, Object> none = new LinkedHashMap<>();
            none.put("excelRow", null);
            none.put("field", null);
            none.put("message", "The sheet has no players");
            Map<String, Object> empty = new LinkedHashMap<>();
            empty.put("draft", view.view(actor, draftId));
            empty.put("added", 0);
            empty.put("skipped", 0);
            empty.put("errors", List.of(none));
            return empty;
        }
        Map<Integer, Mapped> mapped = mappedRows(team.rows(), competition, draft.get("coach"));
        List<Map<String, Object>> rows = new ArrayList<>();
        for (WalkInExcel.SheetRow r : team.rows()) {
            if (!mapped.containsKey(r.excelRow())) {
                rows.add(draftRowFromSheet(r, competition, Map.of(), Set.of()));
            }
        }
        int[] counts = appendExcelRows(actor, draft, rows, fileName);
        List<Object> errors = new ArrayList<>();
        for (WalkInExcel.SheetRow r : team.rows()) {
            for (WalkInExcel.SheetIssue i : r.issues()) {
                Map<String, Object> e = new LinkedHashMap<>();
                e.put("excelRow", r.excelRow());
                e.put("field", i.field());
                e.put("message", i.message());
                errors.add(e);
            }
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("draft", view.view(actor, draftId));
        result.put("added", counts[0]);
        result.put("skipped", counts[1] + mapped.size());
        result.put("errors", errors);
        result.put("otherTeams", otherTeams);
        return result;
    }

    /**
     * {@code _appendExcelRows(actor, draft, rows, { fileName })}: sheet rows put on a form, skipping any already on it
     * (same name and date of birth).
     *
     * @return {@code [added, skipped]}
     */
    int[] appendExcelRows(Principal actor, Document draft, List<Map<String, Object>> rows, @Nullable String fileName) {
        List<Object> current = new ArrayList<>(WalkInForms.list(draft.get("rows")));
        Set<String> have = new HashSet<>();
        current.forEach(row -> have.add(key(row)));
        List<Object> fresh = new ArrayList<>();
        int skipped = 0;
        for (Map<String, Object> row : rows) {
            if (!have.add(key(row))) {
                skipped++;
                continue;
            }
            fresh.add(row);
        }
        if (current.size() + fresh.size() > MAX_ROWS) {
            throw invalid("A form holds at most " + MAX_ROWS + " players; this file would make "
                    + (current.size() + fresh.size()) + ".");
        }
        String name =
                (fileName == null || fileName.isEmpty() ? "players.xlsx" : fileName).replaceAll("[^\\w .()-]", "");
        name = name.substring(0, Math.min(120, name.length()));
        List<Object> all = new ArrayList<>(current);
        all.addAll(fresh);
        List<Object> imports = new ArrayList<>(WalkInForms.list(draft.get("imports")));
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("kind", "excel");
        entry.put("fileName", name);
        entry.put("rows", fresh.size());
        entry.put("at", new Date(clock.millis()));
        imports.add(entry);
        Map<String, Object> set = new LinkedHashMap<>();
        set.put("rows", all);
        set.put("imports", imports);
        compat.findOneAndUpdate(mongo.getDb(), WalkInForms.MODEL, Map.of("_id", draft.get("_id")), Map.of("$set", set));
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("draft", JsValues.string(draft.get("_id")));
        details.put("rows", fresh.size());
        details.put("skipped", skipped);
        details.put("fileName", name);
        desk.audit(
                actor,
                "WALK_IN_EXCEL_IMPORTED",
                "competition",
                Objects.requireNonNull(draft.get("competition")),
                details);
        return new int[] {fresh.size(), skipped};
    }

    /** {@code _sheetAgeGroup} result: the group (null: none fits), the one written on the sheet, and why not. */
    record SheetGroup(
            @Nullable Object ageGroup,
            @Nullable Object written,
            @Nullable String error) {}

    private static String norm(@Nullable Object v) {
        return (JsValues.truthy(v) ? JsValues.string(v) : "")
                .toLowerCase(java.util.Locale.ROOT)
                .replaceAll("[^a-z0-9]", "");
    }

    /**
     * {@code _sheetAgeGroup(row, competition)}: a COP or custom group by its name, or, left empty, the youngest group
     * this meet runs that the player may enter.
     */
    SheetGroup sheetAgeGroup(String ageGroupText, @Nullable String gender, String dateOfBirth, Document competition) {
        Rulebook r = rulebooks.current();
        String text = com.mallakhamb.platform.json.JsStrings.trim(ageGroupText);
        Object custom = Eligibility.customAgeGroupsOf(competition);
        if (text.isEmpty()) {
            Date dob = WalkInView.parseDate(dateOfBirth);
            if (gender == null || dob == null) {
                return new SheetGroup(null, null, null);
            }
            Object age = Eligibility.ageOnCutoff(dob, Eligibility.ageCutoffYear(competition));
            List<Object> eligible =
                    Eligibility.eligibleAgeGroups(r, age, gender, view.offeredGroups(competition, gender), custom);
            return new SheetGroup(eligible.isEmpty() ? null : eligible.get(0), null, null);
        }
        String cop = WalkInExcel.ageGroupFromLabel(r, text);
        if (WalkInExcel.NOT_A_GROUP.equals(cop)) {
            cop = null;
        }
        List<Object> offered = gender != null ? view.offeredGroups(competition, gender) : List.of();
        if (cop != null && (gender == null || offered.contains(cop))) {
            return new SheetGroup(cop, cop, null);
        }
        // A custom group may carry a COP label ("Under 16") for the gender the COP group isn't run for.
        List<Object> labelled = new ArrayList<>();
        for (Object d : (List<?>) custom) {
            if (norm(JsValues.get(d, "key")).equals(norm(text))
                    || norm(JsValues.get(d, "label")).equals(norm(text))) {
                labelled.add(d);
            }
        }
        Object def = null;
        for (Object d : labelled) {
            if (offered.contains(JsValues.get(d, "key"))) {
                def = d;
                break;
            }
        }
        if (def == null && !labelled.isEmpty()) {
            def = labelled.get(0);
        }
        if (def != null) {
            return new SheetGroup(JsValues.get(def, "key"), JsValues.get(def, "key"), null);
        }
        if (cop != null) {
            return new SheetGroup(cop, cop, null);
        }
        return new SheetGroup(null, null, "\"" + text + "\" is not an age group at this competition");
    }

    /**
     * {@code _draftRowFromSheet(row, competition, choices)}: a sheet row as a form row, the admin's answers applied
     * ({@code matchChoices}: Excel row to a player id or "new"; {@code swapped}: the rows read the other way round).
     */
    Map<String, Object> draftRowFromSheet(
            WalkInExcel.SheetRow row, Document competition, Map<Integer, String> matchChoices, Set<Integer> swapped) {
        String dateOfBirth =
                row.swapped() != null && swapped.contains(row.excelRow()) ? row.swapped() : row.dateOfBirth();
        SheetGroup group = sheetAgeGroup(row.ageGroupText(), row.gender(), dateOfBirth, competition);
        String pick = matchChoices.get(row.excelRow());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("source", "excel");
        out.put("excelRow", row.excelRow());
        out.put("firstName", WalkInView.tidyName(row.firstName()));
        out.put("lastName", WalkInView.tidyName(row.lastName()));
        out.put("dateOfBirth", dateOfBirth);
        out.put("dobRaw", row.dobRaw());
        out.put("gender", row.gender());
        out.put("writtenAgeGroup", group.written());
        out.put("ageGroup", group.ageGroup());
        out.put("apparatus", row.apparatus());
        out.put("matchChoice", pick == null ? null : pick.equals("new") ? "new" : "existing");
        out.put("matchPlayer", pick != null && !pick.equals("new") ? pick : null);
        return out;
    }

    /** A sheet row whose athlete is already in the squad: the player and the squad entry. */
    record Mapped(Document player, @Nullable Map<?, ?> entry) {}

    /**
     * {@code _mappedRows(rows, competition, coachId)}: the sheet rows whose player is already entered in this meet
     * for this coach's team (same name and date of birth as someone in the squad), by Excel row.
     */
    Map<Integer, Mapped> mappedRows(List<WalkInExcel.SheetRow> rows, Document competition, @Nullable Object coachId) {
        Map<Integer, Mapped> found = new LinkedHashMap<>();
        Map<?, ?> registration = coachId == null ? null : WalkInForms.registrationOf(competition, coachId);
        List<Map<?, ?>> entries = new ArrayList<>();
        for (Object e : WalkInForms.list(registration == null ? null : registration.get("players"))) {
            if (JsValues.truthy(JsValues.get(e, "player"))) {
                entries.add((Map<?, ?>) e);
            }
        }
        if (entries.isEmpty()) {
            return found;
        }
        List<Object> ids = new ArrayList<>();
        entries.forEach(e -> ids.add(WalkInForms.idOf(e.get("player"))));
        List<Document> people = compat.find(
                mongo.getDb(),
                "Player",
                Map.of("_id", Map.of("$in", ids)),
                "firstName lastName dateOfBirth loginId gender");
        for (WalkInExcel.SheetRow row : rows) {
            if (row.firstName().isEmpty()
                    || row.lastName().isEmpty()
                    || row.dateOfBirth().isEmpty()) {
                continue;
            }
            Map<String, Object> probe = new LinkedHashMap<>();
            probe.put("firstName", row.firstName());
            probe.put("lastName", row.lastName());
            probe.put("dateOfBirth", row.dateOfBirth());
            for (Document p : people) {
                if ("exact".equals(PlayerMatch.matchKind(probe, p))) {
                    Map<?, ?> entry = null;
                    for (Map<?, ?> e : entries) {
                        if (WalkInForms.sameId(e.get("player"), p.get("_id"))) {
                            entry = e;
                            break;
                        }
                    }
                    found.put(row.excelRow(), new Mapped(p, entry));
                    break;
                }
            }
        }
        return found;
    }
}
