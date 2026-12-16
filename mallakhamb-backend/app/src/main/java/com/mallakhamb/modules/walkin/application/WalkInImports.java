package com.mallakhamb.modules.walkin.application;

import com.mallakhamb.engines.eligibility.Eligibility;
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

    /**
     * {@code importExcel(actor, draftId, buffer, { fileName })}: a filled template's players added to the form, for
     * the same review as a scanned page. A row already on the form (same name and date of birth) is skipped.
     */
    public Map<String, Object> importExcel(
            Principal actor, Object draftId, byte @Nullable [] buffer, @Nullable String fileName) {
        Document draft = forms.draftFor(actor, draftId, true);
        if (!"draft".equals(draft.get("status"))) {
            throw ApiException.of(ErrorCode.BUSINESS_RULE_VIOLATION, "This form is already submitted.", Map.of());
        }
        Document competition = forms.meetFor(actor, Objects.requireNonNull(draft.get("competition")), false);
        Map<?, ?> registration = WalkInForms.registrationOf(competition, draft.get("coach"));
        if (registration != null && JsValues.truthy(registration.get("isSubmitted"))) {
            throw ApiException.of(
                    ErrorCode.CONFLICT,
                    WalkInForms.isCoach(actor)
                            ? "Your squad for this competition is already submitted. Contact the competition office to"
                                    + " add players to it."
                            : "This coach's team is already submitted for this competition.",
                    Map.of());
        }
        Map<String, Object> parsed = excel.parse(buffer);
        List<?> current = WalkInForms.list(draft.get("rows"));
        Set<String> have = new HashSet<>();
        current.forEach(row -> have.add(key(row)));
        Object cutoffYear = Eligibility.ageCutoffYear(competition);
        List<Object> fresh = new ArrayList<>();
        int skipped = 0;
        for (Object item : WalkInForms.list(parsed.get("rows"))) {
            Map<?, ?> row = (Map<?, ?>) item;
            if (!have.add(key(row))) {
                skipped++;
                continue;
            }
            Object ageGroup = row.get("ageGroup");
            // no age group written: the youngest one the player may enter
            if (!JsValues.truthy(ageGroup)
                    && JsValues.truthy(row.get("gender"))
                    && JsValues.truthy(row.get("dateOfBirth"))) {
                Date dob = WalkInView.parseDate(row.get("dateOfBirth"));
                if (dob != null) {
                    Object lowest = Eligibility.lowestAgeGroup(
                            rulebooks.current(), Eligibility.ageOnCutoff(dob, cutoffYear), row.get("gender"));
                    ageGroup = JsValues.truthy(lowest) ? lowest : null;
                }
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("source", "excel");
            out.put("excelRow", row.get("excelRow"));
            out.put("firstName", row.get("firstName"));
            out.put("lastName", row.get("lastName"));
            out.put("dateOfBirth", row.get("dateOfBirth"));
            out.put("dobRaw", row.get("dobRaw"));
            out.put("gender", row.get("gender"));
            out.put("writtenAgeGroup", row.get("ageGroup"));
            out.put("ageGroup", ageGroup);
            out.put("apparatus", row.get("apparatus"));
            fresh.add(out);
        }
        if (current.size() + fresh.size() > MAX_ROWS) {
            throw ApiException.of(
                    ErrorCode.VALIDATION_ERROR,
                    "A form holds at most " + MAX_ROWS + " players; this file would make "
                            + (current.size() + fresh.size()) + ".",
                    Map.of());
        }
        String name =
                (fileName == null || fileName.isEmpty() ? "players.xlsx" : fileName).replaceAll("[^\\w .()-]", "");
        name = name.substring(0, Math.min(120, name.length()));
        List<Object> rows = new ArrayList<>(current);
        rows.addAll(fresh);
        List<Object> imports = new ArrayList<>(WalkInForms.list(draft.get("imports")));
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("kind", "excel");
        entry.put("fileName", name);
        entry.put("rows", fresh.size());
        entry.put("at", new Date(clock.millis()));
        imports.add(entry);
        Map<String, Object> set = new LinkedHashMap<>();
        set.put("rows", rows);
        set.put("imports", imports);
        compat.findOneAndUpdate(mongo.getDb(), WalkInForms.MODEL, Map.of("_id", draft.get("_id")), Map.of("$set", set));
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("draft", JsValues.string(draftId));
        details.put("rows", fresh.size());
        details.put("skipped", skipped);
        details.put("fileName", name);
        desk.audit(
                actor,
                "WALK_IN_EXCEL_IMPORTED",
                "competition",
                Objects.requireNonNull(draft.get("competition")),
                details);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("draft", view.view(actor, draftId));
        result.put("added", fresh.size());
        result.put("skipped", skipped);
        result.put("errors", parsed.get("errors"));
        return result;
    }
}
