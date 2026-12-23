package com.mallakhamb.modules.certificates.web;

import static com.mallakhamb.platform.web.validation.BodyChain.body;

import com.mallakhamb.modules.certificates.application.CertificateListing;
import com.mallakhamb.modules.identity.api.TeamCoach;
import com.mallakhamb.platform.access.Capability;
import com.mallakhamb.platform.access.Requires;
import com.mallakhamb.platform.security.auth.Principal;
import com.mallakhamb.platform.web.ApiController;
import com.mallakhamb.platform.web.ApiEnvelope;
import com.mallakhamb.platform.web.ApiRoutes;
import com.mallakhamb.platform.web.query.NodeQuery;
import com.mallakhamb.platform.web.validation.BodyChain;
import com.mallakhamb.platform.web.validation.CommonRules;
import jakarta.servlet.http.HttpServletRequest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;

/**
 * certificates.routes.js {@code mountCoachCertificateRoutes}: the coach dashboard's Certificates tab, behind auth and
 * requireCoach. A co-coach acts as the team's main coach ({@code teamCoachOf}); the certificates are those of that
 * coach's own teams.
 */
@ApiController
class CoachCertificateController {

    private final CertificateListing listing;

    CoachCertificateController(CertificateListing listing) {
        this.listing = listing;
    }

    private static Object coach(HttpServletRequest request) {
        return TeamCoach.of(request, Objects.requireNonNull(Principal.of(request), "authenticate runs first"));
    }

    private static Map<String, Object> checked(HttpServletRequest request) {
        Map<String, Object> q = new LinkedHashMap<>(NodeQuery.of(request));
        List<BodyChain> chains = new ArrayList<>();
        chains.add(body("competition").matches(CommonRules::isMongoId));
        chains.addAll(CertificateMeetController.filters());
        BodyChain.validate(q, chains.toArray(BodyChain[]::new));
        return q;
    }

    @GetMapping(ApiRoutes.COACH_CERTIFICATE_MEETS)
    @Requires(Capability.COACH)
    ApiEnvelope<?> meets(HttpServletRequest request) {
        return ApiEnvelope.ok(listing.coachMeets(coach(request)));
    }

    @GetMapping(ApiRoutes.COACH_CERTIFICATES)
    @Requires(Capability.COACH)
    ApiEnvelope<?> list(HttpServletRequest request) {
        Map<String, Object> q = checked(request);
        return ApiEnvelope.ok(listing.coachList(coach(request), q.get("competition"), CertificateListing.Query.of(q)));
    }

    @GetMapping(ApiRoutes.COACH_CERTIFICATE_ZIP)
    @Requires(Capability.COACH)
    ResponseEntity<byte[]> zip(HttpServletRequest request) {
        Map<String, Object> q = checked(request);
        CertificateListing.ZipSet set =
                listing.coachZipItems(coach(request), q.get("competition"), CertificateListing.Query.of(q));
        return PdfResponses.zip(listing.zip(set), CertificateListing.zipName("Certificates"));
    }

    @GetMapping(ApiRoutes.COACH_CERTIFICATE_PDF)
    @Requires(Capability.COACH)
    ResponseEntity<byte[]> pdf(HttpServletRequest request, @PathVariable String issueId) {
        Map<String, Object> q = new LinkedHashMap<>(NodeQuery.of(request));
        q.put("issueId", issueId);
        BodyChain.validate(
                q,
                body("issueId").matches(CommonRules::isMongoId),
                body("dl").optional().isIn(List.of("0", "1")));
        CertificateListing.Pdf out = listing.pdfFor(listing.coachIssue(coach(request), issueId), true);
        return PdfResponses.pdf(out.bytes(), out.fileName(), !"1".equals(q.get("dl")));
    }
}
