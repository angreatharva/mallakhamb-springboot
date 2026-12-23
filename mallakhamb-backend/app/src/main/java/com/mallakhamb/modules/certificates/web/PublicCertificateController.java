package com.mallakhamb.modules.certificates.web;

import static com.mallakhamb.platform.web.validation.BodyChain.body;

import com.mallakhamb.modules.certificates.application.CertificateListing;
import com.mallakhamb.platform.access.limits.NodeIp;
import com.mallakhamb.platform.access.limits.NodeRateLimiter;
import com.mallakhamb.platform.config.AppProperties;
import com.mallakhamb.platform.web.ApiController;
import com.mallakhamb.platform.web.ApiEnvelope;
import com.mallakhamb.platform.web.ApiRoutes;
import com.mallakhamb.platform.web.query.NodeQuery;
import com.mallakhamb.platform.web.validation.BodyChain;
import com.mallakhamb.platform.web.validation.CommonRules;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;

/**
 * certificates.routes.js {@code createPublicCertificateRoutes}: the public Certificates page's API, no sign-in. Every
 * answer is {@code X-Robots-Tag: noindex}; each route has its own limiter per address (120, 120, 6 and 60 a minute),
 * which a test environment skips.
 */
@ApiController
class PublicCertificateController {

    private final CertificateListing listing;
    private final @Nullable NodeRateLimiter meetsLimit;
    private final @Nullable NodeRateLimiter listLimit;
    private final @Nullable NodeRateLimiter zipLimit;
    private final @Nullable NodeRateLimiter pdfLimit;

    PublicCertificateController(CertificateListing listing, AppProperties properties, Clock clock) {
        this.listing = listing;
        boolean skipped = "test".equals(properties.server().nodeEnv());
        this.meetsLimit = skipped ? null : limiter("certs-meets", 120, clock);
        this.listLimit = skipped ? null : limiter("certs-list", 120, clock);
        this.zipLimit = skipped ? null : limiter("certs-zip", 6, clock);
        this.pdfLimit = skipped ? null : limiter("certs-pdf", 60, clock);
    }

    private static NodeRateLimiter limiter(String name, int max, Clock clock) {
        return new NodeRateLimiter(
                name,
                60 * 1000L,
                max,
                NodeRateLimiter.Request::ip,
                false,
                "Too many requests. Please wait a minute and try again.",
                "RATE_LIMIT_EXCEEDED",
                clock);
    }

    /** {@code noindex}, then the limiter, then the handler. */
    private ResponseEntity<?> run(
            HttpServletRequest request,
            HttpServletResponse response,
            @Nullable NodeRateLimiter limiter,
            Supplier<ResponseEntity<?>> handler) {
        response.setHeader("X-Robots-Tag", "noindex");
        if (limiter != null) {
            NodeRateLimiter.Hit hit = limiter.hit(new NodeRateLimiter.Request() {
                @Override
                public String ip() {
                    return NodeIp.of(request);
                }

                @Override
                public @Nullable Object body() {
                    return null;
                }

                @Override
                public @Nullable String userId() {
                    return null;
                }

                @Override
                public String routePath() {
                    return request.getRequestURI();
                }
            });
            if (hit != null) {
                hit.headers().forEach(response::setHeader);
                if (hit.refused()) {
                    return ResponseEntity.status(429).body(limiter.refusalBody());
                }
            }
        }
        return handler.get();
    }

    private static List<BodyChain> withCode() {
        List<BodyChain> chains = new ArrayList<>();
        chains.add(body("c").isString().isLength(3, 24));
        chains.addAll(CertificateMeetController.filters());
        return chains;
    }

    @GetMapping(ApiRoutes.PUBLIC_CERTIFICATE_MEETS)
    ResponseEntity<?> meets(HttpServletRequest request, HttpServletResponse response) {
        return run(request, response, meetsLimit, () -> {
            response.setHeader("Cache-Control", "public, max-age=60");
            return ResponseEntity.ok(ApiEnvelope.ok(listing.publicMeets()));
        });
    }

    @GetMapping(ApiRoutes.PUBLIC_CERTIFICATE_LIST)
    ResponseEntity<?> list(HttpServletRequest request, HttpServletResponse response) {
        return run(request, response, listLimit, () -> {
            Map<String, Object> q = NodeQuery.of(request);
            BodyChain.validate(q, withCode().toArray(BodyChain[]::new));
            response.setHeader("Cache-Control", "public, max-age=30");
            return ResponseEntity.ok(ApiEnvelope.ok(listing.publicList(q.get("c"), CertificateListing.Query.of(q))));
        });
    }

    @GetMapping(ApiRoutes.PUBLIC_CERTIFICATE_ZIP)
    ResponseEntity<?> zip(HttpServletRequest request, HttpServletResponse response) {
        return run(request, response, zipLimit, () -> {
            Map<String, Object> q = NodeQuery.of(request);
            BodyChain.validate(q, withCode().toArray(BodyChain[]::new));
            CertificateListing.ZipSet set = listing.publicZipItems(q.get("c"), CertificateListing.Query.of(q));
            return PdfResponses.zip(listing.zip(set), CertificateListing.zipName("Certificates - " + q.get("c")));
        });
    }

    @GetMapping(ApiRoutes.PUBLIC_CERTIFICATE_PDF)
    ResponseEntity<?> pdf(HttpServletRequest request, HttpServletResponse response, @PathVariable String issueId) {
        return run(request, response, pdfLimit, () -> {
            Map<String, Object> q = new LinkedHashMap<>(NodeQuery.of(request));
            q.put("issueId", issueId);
            BodyChain.validate(
                    q,
                    body("issueId").matches(CommonRules::isMongoId),
                    body("dl").optional().isIn(List.of("0", "1")));
            CertificateListing.Pdf out = listing.pdfFor(listing.publicIssue(issueId), true);
            return PdfResponses.pdf(out.bytes(), out.fileName(), !"1".equals(q.get("dl")));
        });
    }
}
