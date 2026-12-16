package com.mallakhamb.modules.walkin.application;

import com.mallakhamb.engines.js.Js;
import com.mallakhamb.engines.rulebook.Rulebook;
import com.mallakhamb.engines.rulebook.RulebookRegistry;
import com.mallakhamb.platform.error.ApiException;
import com.mallakhamb.platform.error.ErrorCode;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.mongo.MongooseCompat;
import com.mallakhamb.platform.security.auth.Principal;
import java.time.Clock;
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

/** walk-in.service.js's step 4: {@code scanPage}, one photographed form page read into the draft. */
@Service
public class WalkInScans {

    private static final int MAX_ROWS = 120;
    private static final String QR_PREFIX = "MKWI";

    private final MongoTemplate mongo;
    private final MongooseCompat compat;
    private final WalkInForms forms;
    private final WalkInDesk desk;
    private final WalkInView view;
    private final OcrClient ocr;
    private final RulebookRegistry rulebooks;
    private final Clock clock;

    WalkInScans(
            MongoTemplate mongo,
            MongooseCompat compat,
            WalkInForms forms,
            WalkInDesk desk,
            WalkInView view,
            OcrClient ocr,
            RulebookRegistry rulebooks,
            Clock clock) {
        this.mongo = mongo;
        this.compat = compat;
        this.forms = forms;
        this.desk = desk;
        this.view = view;
        this.ocr = ocr;
        this.rulebooks = rulebooks;
        this.clock = clock;
    }

    /** {@code parseQrPayload(text)}: {@code current} false for an older form; null when it is not a form QR. */
    static @Nullable Map<String, Object> parseQr(@Nullable Object text) {
        String[] parts = (JsValues.truthy(text) ? JsValues.string(text) : "").split("\\|", -1);
        if (parts[0].isEmpty() || !parts[0].startsWith(QR_PREFIX)) {
            return null;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        if (!parts[0].equals(FormLayout.FORM_VERSION)) {
            out.put("current", false);
            return out;
        }
        if (parts.length != 3) {
            return null;
        }
        double page = Js.toNumber(parts[1]);
        double pages = Js.toNumber(parts[2]);
        if (!isInteger(page) || !isInteger(pages) || page < 1 || page > pages) {
            return null;
        }
        out.put("current", true);
        out.put("page", page);
        return out;
    }

    private static boolean isInteger(double d) {
        return !Double.isInfinite(d) && d == Math.rint(d);
    }

    /** {@code dateFromParts(day, month, year)}: "YYYY-MM-DD" when the three make a real day, else "". */
    static String dateFromParts(@Nullable Object day, @Nullable Object month, @Nullable Object year) {
        String d = digits(day);
        String m = digits(month);
        String y = digits(year);
        if (d.isEmpty() || m.isEmpty() || y.length() != 4) {
            return "";
        }
        String iso = y + "-" + pad(m) + "-" + pad(d);
        return WalkInView.parseDate(iso) != null ? iso : "";
    }

    private static String digits(@Nullable Object v) {
        return (JsValues.truthy(v) ? JsValues.string(v) : "").replaceAll("\\D", "");
    }

    private static String pad(String s) {
        return s.length() >= 2 ? s : "0" + s;
    }

    /** {@code conf(f)}: a field's confidence to three places, or undefined (null) when it has none. */
    private static @Nullable Double conf(@Nullable Object field) {
        return JsValues.get(field, "confidence") instanceof Number n
                ? Math.round(n.doubleValue() * 1000) / 1000.0
                : null;
    }

    private static @Nullable Object text(@Nullable Object fields, String key) {
        return JsValues.get(JsValues.get(fields, key), "text");
    }

    private static String rowKey(@Nullable Object row) {
        return JsValues.string(JsValues.get(row, "writtenAgeGroup")) + ":"
                + JsValues.string(JsValues.get(row, "gender")) + ":"
                + JsValues.string(JsValues.get(row, "rowNo"));
    }

    /** {@code a === b} for the JSON and BSON values a row number can be. */
    private static boolean strictEquals(@Nullable Object a, @Nullable Object b) {
        if (a instanceof Number x && b instanceof Number y) {
            return x.doubleValue() == y.doubleValue();
        }
        return Objects.equals(a, b);
    }

    /**
     * {@code scanPage(actor, draftId, image, { pageHint })}: rows from an earlier scan of the same page are replaced
     * (a re-take), unless their player already exists. {@code crops} are row images keyed by draft row id, for the
     * review screen only; never stored.
     */
    public Map<String, Object> scanPage(
            Principal actor, Object draftId, byte @Nullable [] image, @Nullable Object pageHint) {
        Document draft = forms.draftFor(actor, draftId, true);
        if (!"draft".equals(draft.get("status"))) {
            throw ApiException.of(ErrorCode.BUSINESS_RULE_VIOLATION, "This form is already submitted.", Map.of());
        }
        Document competition = forms.meetFor(actor, Objects.requireNonNull(draft.get("competition")), false);
        WalkInForms.refuseIfSquadSubmitted(actor, draft, competition);
        if (image == null || image.length == 0) {
            throw ApiException.of(ErrorCode.VALIDATION_ERROR, "Attach a photo of the form page", Map.of());
        }
        Rulebook r = rulebooks.current();
        List<?> pages = WalkInForms.list(FormLayout.build(r).get("pages"));
        Object reading = ocr.readPage(image, pages, pageHint);

        Map<String, Object> qr = parseQr(JsValues.get(JsValues.get(reading, "qr"), "text"));
        if (qr != null && Boolean.FALSE.equals(qr.get("current"))) {
            throw ApiException.of(
                    ErrorCode.BUSINESS_RULE_VIOLATION,
                    "This is an older version of the walk-in form. Print the current form (Print blank form) and copy"
                            + " the players onto it, or type them in.",
                    Map.of());
        }
        Object pageNo = JsValues.or(
                Js.toNumber(JsValues.get(reading, "page")),
                qr == null ? null : qr.get("page"),
                Js.toNumber(pageHint),
                null);
        Map<?, ?> page = null;
        for (Object p : pages) {
            if (p instanceof Map<?, ?> m && strictEquals(m.get("page"), pageNo)) {
                page = m;
                break;
            }
        }
        if (page == null || pageNo == null) {
            throw ApiException.of(
                    ErrorCode.BUSINESS_RULE_VIOLATION,
                    "Could not tell which page this is. Choose the page number and photograph it again.",
                    Map.of());
        }
        pageNo = page.get("page"); // the same number, as an int: JS writes a whole number to BSON as int32
        Map<Object, Map<?, ?>> sections = new LinkedHashMap<>();
        for (Object s : WalkInForms.list(page.get("sections"))) {
            sections.put(Objects.requireNonNull(JsValues.get(s, "key")), (Map<?, ?>) s);
        }

        List<Object> read = new ArrayList<>();
        for (Object row : WalkInForms.list(JsValues.get(reading, "rows"))) {
            Object section = JsValues.get(row, "section");
            if (read.size() < MAX_ROWS
                    && section != null
                    && sections.containsKey(section)
                    && !JsValues.truthy(JsValues.get(row, "empty"))) {
                read.add(row);
            }
        }

        List<Object> kept = new ArrayList<>();
        Set<String> keptKeys = new HashSet<>();
        for (Object row : WalkInForms.list(draft.get("rows"))) {
            boolean samePage = strictEquals(JsValues.get(row, "page"), pageNo);
            if (!samePage || JsValues.truthy(JsValues.get(row, "player"))) {
                kept.add(row);
                if (samePage) {
                    keptKeys.add(rowKey(row));
                }
            }
        }
        List<String> apparatusNames = new ArrayList<>();
        r.apparatus().all().forEach(a -> apparatusNames.add(a.wire()));
        List<Map<String, Object>> fresh = new ArrayList<>();
        List<@Nullable Object> freshCrops = new ArrayList<>();
        for (Object row : read) {
            Map<?, ?> section = Objects.requireNonNull(sections.get(JsValues.get(row, "section")));
            Object f = JsValues.or(JsValues.get(row, "fields"), Map.of());
            Object day = text(f, "dobDay");
            Object month = text(f, "dobMonth");
            Object year = text(f, "dobYear");
            String dob = dateFromParts(day, month, year);
            String raw = String.join(
                    "/",
                    JsValues.truthy(day) ? JsValues.string(day) : "",
                    JsValues.truthy(month) ? JsValues.string(month) : "",
                    JsValues.truthy(year) ? JsValues.string(year) : "");
            List<Object> apparatus = new ArrayList<>();
            for (Object tick : WalkInForms.list(JsValues.get(row, "ticks"))) {
                Object name = JsValues.get(tick, "apparatus");
                if (JsValues.truthy(JsValues.get(tick, "checked")) && apparatusNames.contains(name)) {
                    apparatus.add(name);
                }
            }
            Map<String, Object> confidence = new LinkedHashMap<>();
            Double first = conf(JsValues.get(f, "firstName"));
            Double last = conf(JsValues.get(f, "lastName"));
            if (first != null) {
                confidence.put("firstName", first);
            }
            if (last != null) {
                confidence.put("lastName", last);
            }
            double dobConf = 1;
            for (String k : List.of("dobDay", "dobMonth", "dobYear")) {
                Double c = conf(JsValues.get(f, k));
                dobConf = Math.min(dobConf, c == null ? 1 : c);
            }
            confidence.put("dateOfBirth", dobConf);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("source", "ocr");
            out.put("page", pageNo);
            out.put("rowNo", JsValues.get(row, "rowNo"));
            out.put("firstName", WalkInView.tidyName(text(f, "firstName")));
            out.put("lastName", WalkInView.tidyName(text(f, "lastName")));
            out.put("dateOfBirth", dob);
            out.put("dobRaw", dob.isEmpty() ? raw : "");
            out.put("gender", section.get("gender"));
            out.put("writtenAgeGroup", section.get("ageGroup"));
            out.put("ageGroup", section.get("ageGroup"));
            out.put("apparatus", apparatus);
            out.put("confidence", confidence);
            if (!keptKeys.contains(rowKey(out))) {
                fresh.add(out);
                Object crop = JsValues.get(row, "crop");
                freshCrops.add(JsValues.truthy(crop) ? crop : null);
            }
        }

        List<Object> rows = new ArrayList<>(kept);
        rows.addAll(fresh);
        List<Object> scans = new ArrayList<>();
        for (Object s : WalkInForms.list(draft.get("scans"))) {
            if (!strictEquals(JsValues.get(s, "page"), pageNo)) {
                scans.add(s);
            }
        }
        Map<String, Object> scan = new LinkedHashMap<>();
        scan.put("page", pageNo);
        scan.put("pages", page.get("pages"));
        scan.put("at", new Date(clock.millis()));
        double seconds = Js.toNumber(JsValues.get(reading, "seconds"));
        if (JsValues.truthy(seconds)) {
            scan.put("seconds", seconds);
        }
        scans.add(scan);
        Map<String, Object> set = new LinkedHashMap<>();
        set.put("rows", rows);
        set.put("scans", scans);
        Document saved = Objects.requireNonNull(compat.findOneAndUpdate(
                mongo.getDb(), WalkInForms.MODEL, Map.of("_id", draft.get("_id")), Map.of("$set", set)));

        // each new row paired with its crop by position on the page
        Map<String, Object> crops = new LinkedHashMap<>();
        for (Object row : WalkInForms.list(saved.get("rows"))) {
            if (!strictEquals(JsValues.get(row, "page"), pageNo)) {
                continue;
            }
            for (int i = 0; i < fresh.size(); i++) {
                Map<String, Object> f = fresh.get(i);
                if (strictEquals(f.get("rowNo"), JsValues.get(row, "rowNo"))
                        && Objects.equals(f.get("writtenAgeGroup"), JsValues.get(row, "writtenAgeGroup"))
                        && Objects.equals(f.get("gender"), JsValues.get(row, "gender"))) {
                    Object crop = freshCrops.get(i);
                    if (crop != null) {
                        crops.put(JsValues.string(JsValues.get(row, "_id")), crop);
                    }
                    break;
                }
            }
        }

        Map<String, Object> details = new LinkedHashMap<>();
        details.put("draft", JsValues.string(draftId));
        details.put("page", pageNo);
        details.put("rows", fresh.size());
        desk.audit(
                actor,
                "WALK_IN_PAGE_SCANNED",
                "competition",
                Objects.requireNonNull(draft.get("competition")),
                details);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("draft", view.view(actor, draftId));
        result.put("page", pageNo);
        result.put("qrRead", qr != null);
        result.put("crops", crops);
        return result;
    }
}
