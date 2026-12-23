package com.mallakhamb.modules.certificates.web;

import static com.mallakhamb.platform.web.validation.BodyChain.body;

import com.mallakhamb.kernel.vocabulary.Role;
import com.mallakhamb.modules.certificates.application.CertificateTemplates;
import com.mallakhamb.platform.access.Capability;
import com.mallakhamb.platform.access.Requires;
import com.mallakhamb.platform.json.JsJson;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.security.auth.Principal;
import com.mallakhamb.platform.web.ApiController;
import com.mallakhamb.platform.web.ApiEnvelope;
import com.mallakhamb.platform.web.ApiRoutes;
import com.mallakhamb.platform.web.body.BodyParserFilter;
import com.mallakhamb.platform.web.body.RawBody;
import com.mallakhamb.platform.web.query.NodeQuery;
import com.mallakhamb.platform.web.validation.BodyChain;
import com.mallakhamb.platform.web.validation.CommonRules;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;

/**
 * certificates.routes.js, the template library ({@code mountCertificateAdminRoutes} with {@code templates: true}, which
 * only the Super Admin router does): catalogue, list, upload, get, PDF, save, rename, preview, verify, duplicate and
 * archive. The meet and issue routes of the same file are part 3b.
 */
@ApiController
class CertificateTemplateController {

    /** {@code express.raw({ type, limit: MAX_BYTES + 1024 })} on the upload route. */
    private static final int UPLOAD_LIMIT = CertificateTemplates.MAX_BYTES + 1024;

    private static final String[] UPLOAD_TYPES = {
        "application/pdf", "image/png", "image/jpeg", "application/octet-stream"
    };
    private static final List<String> BOOLEANS = List.of("true", "false", "1", "0");

    private final CertificateTemplates templates;

    CertificateTemplateController(CertificateTemplates templates) {
        this.templates = templates;
    }

    /** {@code actorOf(req)}: this router is the Super Admin's. */
    private static CertificateTemplates.Actor actor(HttpServletRequest request) {
        Principal p = Objects.requireNonNull(Principal.of(request), "authenticate runs first");
        Object name = p.user().get("name");
        return new CertificateTemplates.Actor(
                JsValues.string(Objects.requireNonNull(p.id())),
                JsValues.truthy(name) ? JsValues.string(name) : null,
                Role.SUPERADMIN.wire());
    }

    /** {@code param('templateId').isMongoId()}. */
    private static BodyChain templateId() {
        return body("templateId").matches(CommonRules::isMongoId);
    }

    private static Map<String, Object> params(String templateId) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("templateId", templateId);
        return m;
    }

    private static Map<String, Object> idOnly(String templateId) {
        Map<String, Object> m = params(templateId);
        BodyChain.validate(m, templateId());
        return m;
    }

    @GetMapping(ApiRoutes.SA_CERT_CATALOGUE)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> catalogue() {
        return ApiEnvelope.ok(templates.catalogue());
    }

    @GetMapping(ApiRoutes.SA_CERT_TEMPLATES)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> list() {
        return ApiEnvelope.ok(templates.list());
    }

    @PostMapping(ApiRoutes.SA_CERT_UPLOAD)
    @Requires(Capability.SUPERADMIN)
    ResponseEntity<?> upload(HttpServletRequest request) throws IOException {
        byte[] file = RawBody.read(request, UPLOAD_LIMIT, UPLOAD_TYPES);
        Map<String, Object> q = new LinkedHashMap<>(NodeQuery.of(request));
        BodyChain.validate(
                q,
                body("name").optional().isString().isLength(0, 120),
                body("fileName").optional().isString().isLength(0, 200));
        Map<String, Object> data = templates.upload(
                actor(request),
                file,
                q.get("name") instanceof String s ? s : null,
                q.get("fileName") instanceof String s ? s : null);
        return ResponseEntity.status(201).body(ApiEnvelope.ok(data, "Template uploaded"));
    }

    @GetMapping(ApiRoutes.SA_CERT_TEMPLATE)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> get(@PathVariable String templateId) {
        idOnly(templateId);
        return ApiEnvelope.ok(templates.get(templateId));
    }

    @GetMapping(ApiRoutes.SA_CERT_TEMPLATE_PDF)
    @Requires(Capability.SUPERADMIN)
    ResponseEntity<byte[]> pdf(@PathVariable String templateId) {
        idOnly(templateId);
        CertificateTemplates.WithPdf t = templates.withPdf(templateId);
        return PdfResponses.pdf(t.pdf(), t.template().getString("name") + ".pdf", true);
    }

    @PutMapping(ApiRoutes.SA_CERT_SAVE_TEMPLATE)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> save(HttpServletRequest request, @PathVariable String templateId) {
        Map<String, Object> b = new LinkedHashMap<>(BodyParserFilter.bodyOf(request));
        b.put("templateId", templateId);
        BodyChain.validate(
                b,
                templateId(),
                body("name").optional().isString().isLength(0, 120),
                body("fields").optional().isArray(0, 30));
        return ApiEnvelope.ok(templates.update(templateId, b.get("name"), b.get("fields")), "Template saved");
    }

    @PostMapping(ApiRoutes.SA_CERT_RENAME_TEMPLATE)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> rename(HttpServletRequest request, @PathVariable String templateId) {
        Map<String, Object> b = new LinkedHashMap<>(BodyParserFilter.bodyOf(request));
        b.put("templateId", templateId);
        BodyChain.validate(b, templateId(), body("name").isString().isLength(1, 120));
        return ApiEnvelope.ok(templates.rename(templateId, b.get("name")));
    }

    @PostMapping(ApiRoutes.SA_CERT_PREVIEW)
    @Requires(Capability.SUPERADMIN)
    ResponseEntity<byte[]> preview(HttpServletRequest request, @PathVariable String templateId) {
        Map<String, Object> b = new LinkedHashMap<>(BodyParserFilter.bodyOf(request));
        b.put("templateId", templateId);
        BodyChain.validate(
                b,
                templateId(),
                body("fields").optional().isArray(0, 30),
                body("outline").optional().matches(BOOLEANS::contains),
                body("longestName").optional().isString().isLength(0, 120));
        Object longest = b.get("longestName");
        CertificateTemplates.Preview out = templates.preview(
                templateId,
                b.get("fields"),
                JsValues.truthy(b.get("outline")),
                JsValues.truthy(longest) ? JsValues.string(longest) : null);
        return ResponseEntity.ok()
                .header("X-Certificate-Warnings", PdfResponses.encodeUriComponent(JsJson.stringify(out.warnings())))
                .header("Content-Type", "application/pdf")
                .header("Content-Disposition", PdfResponses.contentDisposition("inline", "Sample certificates.pdf"))
                .header("Cache-Control", "private, no-store")
                .header("X-Robots-Tag", "noindex")
                .body(out.bytes());
    }

    @PostMapping(ApiRoutes.SA_CERT_VERIFY)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> verify(HttpServletRequest request, @PathVariable String templateId) {
        idOnly(templateId);
        return ApiEnvelope.ok(templates.verify(actor(request), templateId), "Template verified");
    }

    @PostMapping(ApiRoutes.SA_CERT_DUPLICATE)
    @Requires(Capability.SUPERADMIN)
    ResponseEntity<?> duplicate(HttpServletRequest request, @PathVariable String templateId) {
        idOnly(templateId);
        return ResponseEntity.status(201)
                .body(ApiEnvelope.ok(templates.duplicate(actor(request), templateId), "Copy made"));
    }

    @DeleteMapping(ApiRoutes.SA_CERT_ARCHIVE_TEMPLATE)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> archive(@PathVariable String templateId) {
        idOnly(templateId);
        return ApiEnvelope.ok(templates.archive(templateId), "Template archived");
    }
}
