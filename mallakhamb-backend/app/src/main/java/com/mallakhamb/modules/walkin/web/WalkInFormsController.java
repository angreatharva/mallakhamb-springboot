package com.mallakhamb.modules.walkin.web;

import static com.mallakhamb.platform.web.validation.BodyChain.body;

import com.mallakhamb.modules.walkin.application.FormPdf;
import com.mallakhamb.modules.walkin.application.WalkInBulk;
import com.mallakhamb.modules.walkin.application.WalkInForms;
import com.mallakhamb.modules.walkin.application.WalkInImports;
import com.mallakhamb.modules.walkin.application.WalkInScans;
import com.mallakhamb.modules.walkin.application.WalkInView;
import com.mallakhamb.platform.access.Capability;
import com.mallakhamb.platform.access.Requires;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.security.auth.Principal;
import com.mallakhamb.platform.web.ApiController;
import com.mallakhamb.platform.web.ApiEnvelope;
import com.mallakhamb.platform.web.ApiRoutes;
import com.mallakhamb.platform.web.body.BodyParserFilter;
import com.mallakhamb.platform.web.body.RawBody;
import com.mallakhamb.platform.web.body.V8Json;
import com.mallakhamb.platform.web.query.NodeQuery;
import com.mallakhamb.platform.web.validation.BodyChain;
import com.mallakhamb.platform.web.validation.CommonRules;
import com.mallakhamb.platform.web.validation.QueryRules;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;

/**
 * walk-in.routes.js / walk-in.controller.js at /api/desk: a coach's team status and unlocking it, the forms at a meet
 * and discarding one, with walk-in.validator.js's checks.
 */
@ApiController
class WalkInFormsController {

    private final WalkInForms forms;
    private final WalkInView view;
    private final FormPdf pdf;
    private final WalkInImports imports;
    private final WalkInBulk bulk;

    private final WalkInScans scans;

    WalkInFormsController(
            WalkInForms forms,
            WalkInView view,
            FormPdf pdf,
            WalkInImports imports,
            WalkInBulk bulk,
            WalkInScans scans) {
        this.forms = forms;
        this.view = view;
        this.pdf = pdf;
        this.imports = imports;
        this.bulk = bulk;
        this.scans = scans;
    }

    /** walk-in.routes.js's {@code IMAGE_LIMIT}: one page photo, 8 MB. */
    private static final int IMAGE_LIMIT = 8 * 1024 * 1024;

    /**
     * {@code scan}: express.raw's photo (read before the checks, as the route does), walk-in.validator.js
     * {@code scan()}, then the page read. Crops are photos of a child's handwriting: never cached anywhere.
     */
    static ApiEnvelope<?> scan(
            WalkInScans scans,
            Principal actor,
            HttpServletRequest request,
            HttpServletResponse response,
            String draftId)
            throws IOException {
        byte[] image = RawBody.read(request, IMAGE_LIMIT, "image/jpeg", "image/png", "image/webp");
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("draftId", draftId);
        Object page = NodeQuery.of(request).get("page");
        if (page != null) {
            params.put("page", page);
        }
        BodyChain.validate(
                params,
                CommonRules.objectId("draftId"),
                body("page")
                        .optional()
                        .isInt(1, 50)
                        .withMessage("page must be a page number")
                        .toInt());
        response.setHeader("Cache-Control", "no-store");
        return ApiEnvelope.ok(scans.scanPage(actor, draftId, image, params.get("page")), null);
    }

    @PostMapping(ApiRoutes.DESK_SCAN_PAGE)
    @Requires(Capability.ADMIN)
    ApiEnvelope<?> scanPage(HttpServletRequest request, HttpServletResponse response, @PathVariable String draftId)
            throws IOException {
        return scan(scans, actor(request), request, response, draftId);
    }

    private static final String XLSX = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
    /** walk-in.routes.js's {@code excelBody}: the filled template, 2 MB (the service refuses over 1 MB itself). */
    private static final int EXCEL_LIMIT = 2 * 1024 * 1024;

    private static byte @Nullable [] excelBody(HttpServletRequest request) throws IOException {
        return RawBody.read(
                request, EXCEL_LIMIT, XLSX, "application/octet-stream", "text/csv", "application/vnd.ms-excel");
    }

    @GetMapping(ApiRoutes.DESK_EXCEL_TEMPLATE)
    @Requires(Capability.ADMIN)
    ResponseEntity<byte[]> excelTemplate() {
        return ResponseEntity.ok()
                .header("Content-Type", XLSX)
                .header("Content-Disposition", "attachment; filename=\"mallakhamb-walk-in-template.xlsx\"")
                .body(imports.excelTemplate());
    }

    @PostMapping(ApiRoutes.DESK_PARSE_EXCEL)
    @Requires(Capability.ADMIN)
    ApiEnvelope<?> parseExcel(HttpServletRequest request, HttpServletResponse response) throws IOException {
        byte[] body = excelBody(request);
        response.setHeader("Cache-Control", "no-store");
        return ApiEnvelope.ok(imports.parseExcel(body), null);
    }

    @PostMapping(ApiRoutes.DESK_IMPORT_EXCEL)
    @Requires(Capability.ADMIN)
    ApiEnvelope<?> importExcel(HttpServletRequest request, HttpServletResponse response, @PathVariable String draftId)
            throws IOException {
        byte[] body = excelBody(request);
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("draftId", draftId);
        BodyChain.validate(params, CommonRules.objectId("draftId"));
        response.setHeader("Cache-Control", "no-store");
        Object fileName = NodeQuery.of(request).get("fileName");
        return ApiEnvelope.ok(
                imports.importExcel(actor(request), draftId, body, fileName instanceof String f ? f : null), null);
    }

    /** walk-in.validator.js {@code excelTeams()}: the sheet is the raw body; the meet and the answers ride in the query. */
    private static Map<String, Object> excelTeamsQuery(HttpServletRequest request) {
        return QueryRules.validated(
                NodeQuery.of(request),
                List.of(
                        CommonRules.objectId("competitionId"),
                        body("choices")
                                .optional()
                                .isString()
                                .isLength(0, 6000)
                                .custom(WalkInFormsController::isJson)
                                .withMessage("choices must be JSON"),
                        body("expect")
                                .optional()
                                .matches(s -> s.matches("^(0[xh])?[0-9a-fA-F]+$"))
                                .isLength(0, 64),
                        body("team").optional().isString().isLength(0, 254),
                        body("fileName").optional().isString().isLength(0, 200)));
    }

    /** validator.js {@code isJSON}: it parses, to an object or an array. */
    private static boolean isJson(@Nullable Object value) {
        try {
            Object parsed = V8Json.parse(value == null ? "" : value.toString());
            return parsed instanceof Map<?, ?> || parsed instanceof List<?>;
        } catch (RuntimeException e) {
            return false;
        }
    }

    @PostMapping(ApiRoutes.DESK_EXCEL_PREVIEW)
    @Requires(Capability.ADMIN)
    ApiEnvelope<?> previewExcel(HttpServletRequest request, HttpServletResponse response) throws IOException {
        byte[] file = excelBody(request);
        Map<String, Object> q = excelTeamsQuery(request);
        response.setHeader("Cache-Control", "no-store");
        return ApiEnvelope.ok(
                bulk.previewExcel(
                        actor(request), Objects.requireNonNull(q.get("competitionId")), file, q.get("choices")),
                null);
    }

    @PostMapping(ApiRoutes.DESK_EXCEL_START)
    @Requires(Capability.ADMIN)
    ApiEnvelope<?> startExcel(HttpServletRequest request, HttpServletResponse response) throws IOException {
        byte[] file = excelBody(request);
        Map<String, Object> q = excelTeamsQuery(request);
        response.setHeader("Cache-Control", "no-store");
        return ApiEnvelope.ok(
                bulk.startExcel(
                        actor(request),
                        Objects.requireNonNull(q.get("competitionId")),
                        file,
                        q.get("choices"),
                        q.get("expect"),
                        q.get("team"),
                        q.get("fileName")),
                null);
    }

    @PostMapping(ApiRoutes.DESK_EXCEL_REPORT)
    @Requires(Capability.ADMIN)
    ResponseEntity<byte[]> excelReport(HttpServletRequest request) throws IOException {
        byte[] file = excelBody(request);
        Map<String, Object> q = excelTeamsQuery(request);
        byte[] report = bulk.excelReport(
                actor(request), Objects.requireNonNull(q.get("competitionId")), file, q.get("choices"));
        return ResponseEntity.ok()
                .header("Cache-Control", "no-store")
                .header("Content-Type", XLSX)
                .header("Content-Disposition", "attachment; filename=\"mallakhamb-import-report.xlsx\"")
                .body(report);
    }

    /** {@code formPdf}: the printable form, as a download. */
    static ResponseEntity<byte[]> pdf(FormPdf pdf) {
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_PDF)
                .header("Content-Disposition", "attachment; filename=\"mallakhamb-walk-in-form.pdf\"")
                .body(pdf.render());
    }

    @GetMapping(ApiRoutes.DESK_FORM_PDF)
    @Requires(Capability.ADMIN)
    ResponseEntity<byte[]> formPdf() {
        return pdf(pdf);
    }

    private static Principal actor(HttpServletRequest request) {
        return Objects.requireNonNull(Principal.of(request), "authenticate runs first");
    }

    @GetMapping(ApiRoutes.DESK_TEAM_STATUS)
    @Requires(Capability.ADMIN)
    ApiEnvelope<?> teamStatus(HttpServletRequest request) {
        Map<String, Object> q = new LinkedHashMap<>(NodeQuery.of(request));
        BodyChain.validate(q, CommonRules.objectId("competitionId"), CommonRules.objectId("coachId"));
        return ApiEnvelope.ok(
                forms.teamStatus(
                        actor(request),
                        Objects.requireNonNull(q.get("competitionId")),
                        Objects.requireNonNull(q.get("coachId"))),
                null);
    }

    @PostMapping(ApiRoutes.DESK_UNLOCK_TEAM)
    @Requires(Capability.ADMIN)
    ApiEnvelope<?> unlockTeam(HttpServletRequest request) {
        Map<String, Object> b = BodyParserFilter.bodyOf(request);
        BodyChain.validate(
                b,
                CommonRules.objectId("competitionId"),
                CommonRules.objectId("coachId"),
                body("reason").trim().isLength(5, 300).withMessage("Give a reason (5 to 300 characters)"));
        return ApiEnvelope.ok(
                forms.unlockTeam(
                        actor(request),
                        Objects.requireNonNull(b.get("competitionId")),
                        Objects.requireNonNull(b.get("coachId")),
                        b.get("reason")),
                "Team unlocked");
    }

    @GetMapping(ApiRoutes.DESK_LIST_DRAFTS)
    @Requires(Capability.ADMIN)
    ApiEnvelope<?> listDrafts(HttpServletRequest request) {
        Map<String, Object> q = new LinkedHashMap<>(NodeQuery.of(request));
        BodyChain.validate(q, CommonRules.objectId("competitionId"));
        return ApiEnvelope.ok(forms.listDrafts(actor(request), Objects.requireNonNull(q.get("competitionId"))), null);
    }

    @DeleteMapping(ApiRoutes.DESK_CANCEL_DRAFT)
    @Requires(Capability.ADMIN)
    ApiEnvelope<?> cancelDraft(HttpServletRequest request, @PathVariable String draftId) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("draftId", draftId);
        BodyChain.validate(params, CommonRules.objectId("draftId"));
        return ApiEnvelope.ok(forms.cancelDraft(actor(request), draftId), "Form discarded");
    }

    @PostMapping(ApiRoutes.DESK_OPEN_DRAFT)
    @Requires(Capability.ADMIN)
    ResponseEntity<?> openDraft(HttpServletRequest request) {
        Map<String, Object> b = BodyParserFilter.bodyOf(request);
        BodyChain.validate(b, CommonRules.objectId("competitionId"), CommonRules.objectId("coachId"));
        return ResponseEntity.status(201)
                .body(ApiEnvelope.ok(
                        view.openDraft(
                                actor(request),
                                Objects.requireNonNull(b.get("competitionId")),
                                Objects.requireNonNull(b.get("coachId"))),
                        null));
    }

    @GetMapping(ApiRoutes.DESK_GET_DRAFT)
    @Requires(Capability.ADMIN)
    ApiEnvelope<?> getDraft(HttpServletRequest request, @PathVariable String draftId) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("draftId", draftId);
        BodyChain.validate(params, CommonRules.objectId("draftId"));
        return ApiEnvelope.ok(view.view(actor(request), draftId), null);
    }

    @PostMapping(ApiRoutes.DESK_PAYMENT_ORDER)
    @Requires(Capability.ADMIN)
    ApiEnvelope<?> createPaymentOrder(HttpServletRequest request, @PathVariable String draftId) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("draftId", draftId);
        BodyChain.validate(params, CommonRules.objectId("draftId"));
        return ApiEnvelope.ok(view.createPaymentOrder(actor(request), draftId), null);
    }

    @PostMapping(ApiRoutes.DESK_PAYMENT_VERIFY)
    @Requires(Capability.ADMIN)
    ApiEnvelope<?> verifyPayment(HttpServletRequest request, @PathVariable String draftId) {
        Map<String, Object> body = BodyParserFilter.bodyOf(request);
        Map<String, Object> params = new LinkedHashMap<>(body);
        params.put("draftId", draftId);
        String missing = "Missing required payment details";
        BodyChain.validate(
                params,
                CommonRules.objectId("draftId"),
                body("razorpay_order_id").trim().notEmpty().withMessage(missing),
                body("razorpay_payment_id").trim().notEmpty().withMessage(missing),
                body("razorpay_signature").trim().notEmpty().withMessage(missing));
        if (!body.containsKey("draftId")) {
            params.remove("draftId"); // the payload is req.body, sanitized
        }
        return ApiEnvelope.ok(view.verifyPayment(actor(request), draftId, params), "Payment received");
    }

    @PostMapping(ApiRoutes.DESK_RESUBMIT_PAID)
    @Requires(Capability.ADMIN)
    ApiEnvelope<?> resubmitPaid(HttpServletRequest request, @PathVariable String draftId) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("draftId", draftId);
        BodyChain.validate(params, CommonRules.objectId("draftId"));
        return ApiEnvelope.ok(view.resubmitPaid(actor(request), draftId), "Entry submitted — nothing new to pay");
    }

    @PostMapping(ApiRoutes.DESK_DISCOUNT_QUOTE)
    @Requires(Capability.ADMIN)
    ApiEnvelope<?> quoteDiscount(HttpServletRequest request, @PathVariable String draftId) {
        Map<String, Object> params = discount(request, draftId);
        return ApiEnvelope.ok(view.quoteDiscount(actor(request), draftId, params.get("discountCode")), null);
    }

    @PostMapping(ApiRoutes.DESK_DISCOUNT_REDEEM)
    @Requires(Capability.ADMIN)
    ApiEnvelope<?> redeemDiscount(HttpServletRequest request, @PathVariable String draftId) {
        Map<String, Object> params = discount(request, draftId);
        return ApiEnvelope.ok(
                view.redeemDiscount(actor(request), draftId, params.get("discountCode")), "Entry submitted");
    }

    /** walk-in.validator.js {@code discount()}. */
    private static Map<String, Object> discount(HttpServletRequest request, String draftId) {
        Map<String, Object> params = new LinkedHashMap<>(BodyParserFilter.bodyOf(request));
        params.put("draftId", draftId);
        BodyChain.validate(
                params,
                CommonRules.objectId("draftId"),
                body("discountCode")
                        .trim()
                        .notEmpty()
                        .withMessage("Enter a discount code")
                        .isLength(0, 128));
        return params;
    }

    @GetMapping(ApiRoutes.DESK_SLIP)
    @Requires(Capability.ADMIN)
    ApiEnvelope<?> slip(HttpServletRequest request, HttpServletResponse response, @PathVariable String draftId) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("draftId", draftId);
        BodyChain.validate(params, CommonRules.objectId("draftId"));
        response.setHeader("Cache-Control", "no-store");
        return ApiEnvelope.ok(view.slip(actor(request), draftId), null);
    }

    /** validator.js {@code isBoolean} (strict): true, false, 1 or 0. */
    private static boolean isBoolean(String v) {
        return List.of("true", "false", "1", "0").contains(v);
    }

    /** validator.js {@code toBoolean} (loose): anything but '0', 'false' and ''. */
    private static Object toBoolean(@Nullable Object v, Map<String, Object> body) {
        String s = v == null ? "" : JsValues.string(v);
        return !(s.equals("0") || s.equals("false") || s.isEmpty());
    }

    @PutMapping(ApiRoutes.DESK_SAVE_ROWS)
    @Requires(Capability.ADMIN)
    ApiEnvelope<?> saveRows(HttpServletRequest request, @PathVariable String draftId) {
        return saveRows(view, actor(request), request, draftId);
    }

    /** walk-in.validator.js {@code saveRows()}, then {@code saveRows}: the desk's route and the coach's paper form. */
    static ApiEnvelope<?> saveRows(WalkInView view, Principal actor, HttpServletRequest request, String draftId) {
        Map<String, Object> b = BodyParserFilter.bodyOf(request);
        Map<String, Object> params = new LinkedHashMap<>(b);
        params.put("draftId", draftId);
        BodyChain.Optional nul = BodyChain.Optional.NULLABLE;
        BodyChain.validate(
                params,
                CommonRules.objectId("draftId"),
                body("rows").isArray(0, 120).withMessage("rows must be a list of at most 120 players"),
                body("rows.*._id").optional(nul).matches(CommonRules::isMongoId),
                body("rows.*.firstName").optional().isString().isLength(0, 60),
                body("rows.*.lastName").optional().isString().isLength(0, 60),
                body("rows.*.dateOfBirth").optional().isString().isLength(0, 10),
                body("rows.*.gender").optional(nul).isString(),
                body("rows.*.ageGroup").optional(nul).isString(),
                body("rows.*.apparatus").optional().isArray(0, 3),
                body("rows.*.confirmDuplicate")
                        .optional()
                        .matches(WalkInFormsController::isBoolean)
                        .customSanitizer(WalkInFormsController::toBoolean),
                body("rows.*.matchChoice").optional(nul).isIn(List.of("existing", "new")),
                body("rows.*.matchPlayer").optional(nul).matches(CommonRules::isMongoId),
                body("guardianConsent")
                        .optional()
                        .matches(WalkInFormsController::isBoolean)
                        .customSanitizer(WalkInFormsController::toBoolean));
        return ApiEnvelope.ok(
                view.saveRows(
                        actor, draftId, Objects.requireNonNull(params.get("rows")), params.get("guardianConsent")),
                null);
    }

    @PostMapping(ApiRoutes.DESK_SUBMIT)
    @Requires(Capability.ADMIN)
    ApiEnvelope<?> submit(HttpServletRequest request, @PathVariable String draftId) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("draftId", draftId);
        BodyChain.validate(params, CommonRules.objectId("draftId"));
        return ApiEnvelope.ok(view.submit(actor(request), draftId), "Players registered and entered");
    }
}
