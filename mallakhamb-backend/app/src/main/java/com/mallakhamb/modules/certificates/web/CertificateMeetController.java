package com.mallakhamb.modules.certificates.web;

import static com.mallakhamb.platform.web.validation.BodyChain.body;

import com.mallakhamb.modules.certificates.application.CertificateListing;
import com.mallakhamb.modules.certificates.application.CertificateMail;
import com.mallakhamb.modules.certificates.application.CertificateMeets;
import com.mallakhamb.platform.access.Capability;
import com.mallakhamb.platform.access.CompetitionScope;
import com.mallakhamb.platform.access.Requires;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.security.auth.Principal;
import com.mallakhamb.platform.web.ApiController;
import com.mallakhamb.platform.web.ApiEnvelope;
import com.mallakhamb.platform.web.ApiRoutes;
import com.mallakhamb.platform.web.body.BodyParserFilter;
import com.mallakhamb.platform.web.query.NodeQuery;
import com.mallakhamb.platform.web.validation.BodyChain;
import com.mallakhamb.platform.web.validation.CommonRules;
import jakarta.servlet.http.HttpServletRequest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;

/**
 * certificates.routes.js {@code mountCertificateAdminRoutes}, the meet and issue routes, mounted for the admin (behind
 * auth and requireAdmin) and for the Super Admin: settings, issue now, the board, the ZIP, the QR and the poster, reset
 * the dry-run certificates, one certificate's PDF, revoke and correct, and the Email coaches desk (its status, send,
 * continue, cancel and retry). Scope is the service's call.
 */
@ApiController
class CertificateMeetController {

    private static final List<String> BOOLEANS = List.of("true", "false", "1", "0");
    private static final Pattern TEMPLATE_ID = Pattern.compile("^[a-f0-9]{24}$", Pattern.CASE_INSENSITIVE);

    private final CertificateMeets meets;
    private final CertificateMail mail;

    CertificateMeetController(CertificateMeets meets, CertificateMail mail) {
        this.meets = meets;
        this.mail = mail;
    }

    /** {@code actorOf(req)}. */
    static CertificateMeets.Actor actor(HttpServletRequest request) {
        Principal p = Objects.requireNonNull(Principal.of(request), "authenticate runs first");
        boolean owner = CompetitionScope.isSuperAdmin(p.user(), p.userType());
        Object name = p.user().get("name");
        List<String> competitions = new ArrayList<>();
        if (p.user().get("competitions") instanceof List<?> l) {
            l.forEach(c -> competitions.add(JsValues.string(c)));
        }
        return new CertificateMeets.Actor(
                JsValues.string(Objects.requireNonNull(p.id())),
                JsValues.truthy(name) ? JsValues.string(name) : null,
                owner,
                competitions);
    }

    // ---- validators ---------------------------------------------------------------------------------------------

    private static BodyChain competitionId() {
        return body("competitionId").matches(CommonRules::isMongoId);
    }

    private static BodyChain issueId() {
        return body("issueId").matches(CommonRules::isMongoId);
    }

    /** {@code FILTERS}. */
    static List<BodyChain> filters() {
        return List.of(
                body("team").optional(BodyChain.Optional.FALSY).matches(CommonRules::isMongoId),
                body("gender").optional(BodyChain.Optional.FALSY).isIn(List.of("Male", "Female")),
                body("ageGroup").optional(BodyChain.Optional.FALSY).isString().isLength(0, 40),
                body("apparatus").optional(BodyChain.Optional.FALSY).isString().isLength(0, 40),
                body("q").optional(BodyChain.Optional.FALSY).isString().isLength(0, 60),
                body("page").optional(BodyChain.Optional.FALSY).isInt(1, 1000));
    }

    private static BodyChain dl() {
        return body("dl").optional().isIn(List.of("0", "1"));
    }

    private static Map<String, Object> queryWith(HttpServletRequest request, String key, String value) {
        Map<String, Object> q = new LinkedHashMap<>(NodeQuery.of(request));
        q.put(key, value);
        return q;
    }

    private static void validate(Map<String, Object> source, BodyChain... chains) {
        BodyChain.validate(source, chains);
    }

    private static void validate(Map<String, Object> source, BodyChain first, List<BodyChain> rest) {
        List<BodyChain> all = new ArrayList<>();
        all.add(first);
        all.addAll(rest);
        BodyChain.validate(source, all.toArray(BodyChain[]::new));
    }

    // ---- the operations -----------------------------------------------------------------------------------------

    private ApiEnvelope<?> getSettings(HttpServletRequest request, String competitionId) {
        validate(queryWith(request, "competitionId", competitionId), competitionId());
        return ApiEnvelope.ok(meets.getSettings(actor(request), competitionId));
    }

    private ApiEnvelope<?> saveSettings(HttpServletRequest request, String competitionId) {
        Map<String, Object> b = new LinkedHashMap<>(BodyParserFilter.bodyOf(request));
        b.put("competitionId", competitionId);
        validate(
                b,
                competitionId(),
                body("enabled").optional().matches(BOOLEANS::contains),
                body("paused").optional().matches(BOOLEANS::contains),
                body("templateId")
                        .optional(BodyChain.Optional.NULLABLE)
                        .custom(x -> "".equals(x)
                                || x == null
                                || TEMPLATE_ID.matcher(JsValues.string(x)).matches()),
                body("publicCode").optional().isString().isLength(3, 24));
        Map<String, Object> changes = new LinkedHashMap<>();
        for (String k : List.of("enabled", "paused", "templateId", "publicCode")) {
            if (b.containsKey(k)) {
                changes.put(k, b.get(k));
            }
        }
        return ApiEnvelope.ok(meets.saveSettings(actor(request), competitionId, changes), "Certificate settings saved");
    }

    private ApiEnvelope<?> issueNow(HttpServletRequest request, String competitionId) {
        validate(queryWith(request, "competitionId", competitionId), competitionId());
        return ApiEnvelope.ok(meets.issueNow(actor(request), competitionId));
    }

    private ApiEnvelope<?> board(HttpServletRequest request, String competitionId) {
        Map<String, Object> q = queryWith(request, "competitionId", competitionId);
        validate(q, competitionId(), filters());
        return ApiEnvelope.ok(meets.board(actor(request), competitionId, CertificateListing.Query.of(q)));
    }

    private ResponseEntity<byte[]> zip(HttpServletRequest request, String competitionId) {
        Map<String, Object> q = queryWith(request, "competitionId", competitionId);
        validate(q, competitionId(), filters());
        CertificateListing.ZipSet set =
                meets.adminZipItems(actor(request), competitionId, CertificateListing.Query.of(q));
        return PdfResponses.zip(meets.zip(set), CertificateListing.zipName("Certificates"));
    }

    private ResponseEntity<byte[]> qr(HttpServletRequest request, String competitionId) {
        validate(queryWith(request, "competitionId", competitionId), competitionId());
        CertificateMeets.Qr out = meets.qrPng(actor(request), competitionId);
        return ResponseEntity.ok()
                .header("Content-Type", "image/png")
                .header(
                        "Content-Disposition",
                        PdfResponses.contentDisposition("attachment", "Certificates QR - " + out.code() + ".png"))
                .body(out.png());
    }

    private ResponseEntity<byte[]> poster(HttpServletRequest request, String competitionId) {
        validate(queryWith(request, "competitionId", competitionId), competitionId());
        CertificateMeets.Poster out = meets.posterPdf(actor(request), competitionId);
        return PdfResponses.pdf(out.bytes(), "Certificates poster - " + out.code() + ".pdf", true);
    }

    private ApiEnvelope<?> resetDryRun(HttpServletRequest request, String competitionId) {
        validate(queryWith(request, "competitionId", competitionId), competitionId());
        return ApiEnvelope.ok(meets.resetDryRun(actor(request), competitionId));
    }

    private ResponseEntity<byte[]> issuePdf(HttpServletRequest request, String issueId) {
        Map<String, Object> q = queryWith(request, "issueId", issueId);
        validate(q, issueId(), dl());
        CertificateMeets.Actor actor = actor(request);
        var pdf = meets.pdf(actor, issueId);
        return PdfResponses.pdf(pdf.bytes(), pdf.fileName(), !"1".equals(q.get("dl")));
    }

    private ApiEnvelope<?> revoke(HttpServletRequest request, String issueId) {
        Map<String, Object> b = new LinkedHashMap<>(BodyParserFilter.bodyOf(request));
        b.put("issueId", issueId);
        validate(
                b,
                issueId(),
                body("reason").optional().isString().isLength(0, 200),
                body("restore").optional().matches(BOOLEANS::contains));
        return ApiEnvelope.ok(
                meets.revoke(actor(request), issueId, b.get("reason"), JsValues.truthy(b.get("restore"))));
    }

    private ApiEnvelope<?> correct(HttpServletRequest request, String issueId) {
        Map<String, Object> b = new LinkedHashMap<>(BodyParserFilter.bodyOf(request));
        b.put("issueId", issueId);
        validate(
                b,
                issueId(),
                body("fullName").optional().isString().isLength(1, 120),
                body("teamName").optional().isString().isLength(1, 120),
                body("gender").optional().isIn(List.of("Male", "Female")),
                body("apparatus").optional().isArray(1, 3),
                body("reason").isString().isLength(1, 200));
        return ApiEnvelope.ok(meets.correct(actor(request), issueId, b), "Certificate corrected");
    }

    // ---- the admin's mount --------------------------------------------------------------------------------------

    @GetMapping(ApiRoutes.ADMIN_CERT_SETTINGS)
    @Requires(Capability.ADMIN)
    ApiEnvelope<?> adminSettings(HttpServletRequest r, @PathVariable String competitionId) {
        return getSettings(r, competitionId);
    }

    @PutMapping(ApiRoutes.ADMIN_CERT_SAVE_SETTINGS)
    @Requires(Capability.ADMIN)
    ApiEnvelope<?> adminSave(HttpServletRequest r, @PathVariable String competitionId) {
        return saveSettings(r, competitionId);
    }

    @PostMapping(ApiRoutes.ADMIN_CERT_ISSUE_NOW)
    @Requires(Capability.ADMIN)
    ApiEnvelope<?> adminIssueNow(HttpServletRequest r, @PathVariable String competitionId) {
        return issueNow(r, competitionId);
    }

    @GetMapping(ApiRoutes.ADMIN_CERT_BOARD)
    @Requires(Capability.ADMIN)
    ApiEnvelope<?> adminBoard(HttpServletRequest r, @PathVariable String competitionId) {
        return board(r, competitionId);
    }

    @GetMapping(ApiRoutes.ADMIN_CERT_ZIP)
    @Requires(Capability.ADMIN)
    ResponseEntity<byte[]> adminZip(HttpServletRequest r, @PathVariable String competitionId) {
        return zip(r, competitionId);
    }

    @GetMapping(ApiRoutes.ADMIN_CERT_QR)
    @Requires(Capability.ADMIN)
    ResponseEntity<byte[]> adminQr(HttpServletRequest r, @PathVariable String competitionId) {
        return qr(r, competitionId);
    }

    @GetMapping(ApiRoutes.ADMIN_CERT_POSTER)
    @Requires(Capability.ADMIN)
    ResponseEntity<byte[]> adminPoster(HttpServletRequest r, @PathVariable String competitionId) {
        return poster(r, competitionId);
    }

    @PostMapping(ApiRoutes.ADMIN_CERT_RESET_DRY_RUN)
    @Requires(Capability.ADMIN)
    ApiEnvelope<?> adminResetDryRun(HttpServletRequest r, @PathVariable String competitionId) {
        return resetDryRun(r, competitionId);
    }

    @GetMapping(ApiRoutes.ADMIN_CERT_ISSUE_PDF)
    @Requires(Capability.ADMIN)
    ResponseEntity<byte[]> adminIssuePdf(HttpServletRequest r, @PathVariable String issueId) {
        return issuePdf(r, issueId);
    }

    @PostMapping(ApiRoutes.ADMIN_CERT_REVOKE)
    @Requires(Capability.ADMIN)
    ApiEnvelope<?> adminRevoke(HttpServletRequest r, @PathVariable String issueId) {
        return revoke(r, issueId);
    }

    @PutMapping(ApiRoutes.ADMIN_CERT_CORRECT)
    @Requires(Capability.ADMIN)
    ApiEnvelope<?> adminCorrect(HttpServletRequest r, @PathVariable String issueId) {
        return correct(r, issueId);
    }

    // ---- the Super Admin's mount --------------------------------------------------------------------------------

    @GetMapping(ApiRoutes.SA_CERT_SETTINGS)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> saSettings(HttpServletRequest r, @PathVariable String competitionId) {
        return getSettings(r, competitionId);
    }

    @PutMapping(ApiRoutes.SA_CERT_SAVE_SETTINGS)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> saSave(HttpServletRequest r, @PathVariable String competitionId) {
        return saveSettings(r, competitionId);
    }

    @PostMapping(ApiRoutes.SA_CERT_ISSUE_NOW)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> saIssueNow(HttpServletRequest r, @PathVariable String competitionId) {
        return issueNow(r, competitionId);
    }

    @GetMapping(ApiRoutes.SA_CERT_BOARD)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> saBoard(HttpServletRequest r, @PathVariable String competitionId) {
        return board(r, competitionId);
    }

    @GetMapping(ApiRoutes.SA_CERT_ZIP)
    @Requires(Capability.SUPERADMIN)
    ResponseEntity<byte[]> saZip(HttpServletRequest r, @PathVariable String competitionId) {
        return zip(r, competitionId);
    }

    @GetMapping(ApiRoutes.SA_CERT_QR)
    @Requires(Capability.SUPERADMIN)
    ResponseEntity<byte[]> saQr(HttpServletRequest r, @PathVariable String competitionId) {
        return qr(r, competitionId);
    }

    @GetMapping(ApiRoutes.SA_CERT_POSTER)
    @Requires(Capability.SUPERADMIN)
    ResponseEntity<byte[]> saPoster(HttpServletRequest r, @PathVariable String competitionId) {
        return poster(r, competitionId);
    }

    @PostMapping(ApiRoutes.SA_CERT_RESET_DRY_RUN)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> saResetDryRun(HttpServletRequest r, @PathVariable String competitionId) {
        return resetDryRun(r, competitionId);
    }

    @GetMapping(ApiRoutes.SA_CERT_ISSUE_PDF)
    @Requires(Capability.SUPERADMIN)
    ResponseEntity<byte[]> saIssuePdf(HttpServletRequest r, @PathVariable String issueId) {
        return issuePdf(r, issueId);
    }

    @PostMapping(ApiRoutes.SA_CERT_REVOKE)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> saRevoke(HttpServletRequest r, @PathVariable String issueId) {
        return revoke(r, issueId);
    }

    @PutMapping(ApiRoutes.SA_CERT_CORRECT)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> saCorrect(HttpServletRequest r, @PathVariable String issueId) {
        return correct(r, issueId);
    }

    // ---- the Email coaches desk ---------------------------------------------------------------------------------

    private Map<String, Object> withMeet(HttpServletRequest request, String competitionId) {
        Map<String, Object> b = new LinkedHashMap<>(BodyParserFilter.bodyOf(request));
        b.put("competitionId", competitionId);
        return b;
    }

    private ApiEnvelope<?> emailStatus(HttpServletRequest request, String competitionId) {
        validate(queryWith(request, "competitionId", competitionId), competitionId());
        return ApiEnvelope.ok(mail.status(actor(request), competitionId));
    }

    private ApiEnvelope<?> emailSend(HttpServletRequest request, String competitionId) {
        Map<String, Object> b = withMeet(request, competitionId);
        validate(
                b,
                competitionId(),
                body("coachIds").isArray(1, 1000),
                body("coachIds.*").matches(CommonRules::isMongoId),
                body("sendNow").optional(BodyChain.Optional.NULLABLE).isInt(0, 5000),
                body("autoContinue").optional().matches(BOOLEANS::contains));
        return ApiEnvelope.ok(mail.send(
                actor(request),
                competitionId,
                (List<?>) Objects.requireNonNull(b.get("coachIds")),
                b.get("sendNow"),
                JsValues.truthy(b.get("autoContinue"))));
    }

    private ApiEnvelope<?> emailContinue(HttpServletRequest request, String competitionId) {
        Map<String, Object> b = withMeet(request, competitionId);
        validate(
                b,
                competitionId(),
                body("sendNow").optional(BodyChain.Optional.NULLABLE).isInt(0, 5000));
        return ApiEnvelope.ok(mail.continueSending(actor(request), competitionId, b.get("sendNow")));
    }

    private ApiEnvelope<?> emailCancel(HttpServletRequest request, String competitionId) {
        Map<String, Object> b = withMeet(request, competitionId);
        validate(b, competitionId(), body("coachIds").optional().isArray(0, 1000));
        return ApiEnvelope.ok(mail.cancelQueued(actor(request), competitionId, b.get("coachIds")));
    }

    private ApiEnvelope<?> emailRetry(HttpServletRequest request, String competitionId) {
        validate(queryWith(request, "competitionId", competitionId), competitionId());
        return ApiEnvelope.ok(mail.retryFailed(actor(request), competitionId));
    }

    @GetMapping(ApiRoutes.ADMIN_CERT_EMAIL_STATUS)
    @Requires(Capability.ADMIN)
    ApiEnvelope<?> adminEmailStatus(HttpServletRequest r, @PathVariable String competitionId) {
        return emailStatus(r, competitionId);
    }

    @PostMapping(ApiRoutes.ADMIN_CERT_EMAIL_SEND)
    @Requires(Capability.ADMIN)
    ApiEnvelope<?> adminEmailSend(HttpServletRequest r, @PathVariable String competitionId) {
        return emailSend(r, competitionId);
    }

    @PostMapping(ApiRoutes.ADMIN_CERT_EMAIL_CONTINUE)
    @Requires(Capability.ADMIN)
    ApiEnvelope<?> adminEmailContinue(HttpServletRequest r, @PathVariable String competitionId) {
        return emailContinue(r, competitionId);
    }

    @PostMapping(ApiRoutes.ADMIN_CERT_EMAIL_CANCEL)
    @Requires(Capability.ADMIN)
    ApiEnvelope<?> adminEmailCancel(HttpServletRequest r, @PathVariable String competitionId) {
        return emailCancel(r, competitionId);
    }

    @PostMapping(ApiRoutes.ADMIN_CERT_EMAIL_RETRY)
    @Requires(Capability.ADMIN)
    ApiEnvelope<?> adminEmailRetry(HttpServletRequest r, @PathVariable String competitionId) {
        return emailRetry(r, competitionId);
    }

    @GetMapping(ApiRoutes.SA_CERT_EMAIL_STATUS)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> saEmailStatus(HttpServletRequest r, @PathVariable String competitionId) {
        return emailStatus(r, competitionId);
    }

    @PostMapping(ApiRoutes.SA_CERT_EMAIL_SEND)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> saEmailSend(HttpServletRequest r, @PathVariable String competitionId) {
        return emailSend(r, competitionId);
    }

    @PostMapping(ApiRoutes.SA_CERT_EMAIL_CONTINUE)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> saEmailContinue(HttpServletRequest r, @PathVariable String competitionId) {
        return emailContinue(r, competitionId);
    }

    @PostMapping(ApiRoutes.SA_CERT_EMAIL_CANCEL)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> saEmailCancel(HttpServletRequest r, @PathVariable String competitionId) {
        return emailCancel(r, competitionId);
    }

    @PostMapping(ApiRoutes.SA_CERT_EMAIL_RETRY)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> saEmailRetry(HttpServletRequest r, @PathVariable String competitionId) {
        return emailRetry(r, competitionId);
    }
}
