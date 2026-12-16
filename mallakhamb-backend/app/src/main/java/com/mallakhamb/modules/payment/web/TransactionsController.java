package com.mallakhamb.modules.payment.web;

import static com.mallakhamb.platform.web.validation.BodyChain.body;

import com.mallakhamb.modules.payment.application.TransactionReads;
import com.mallakhamb.platform.access.Capability;
import com.mallakhamb.platform.access.CompetitionScope;
import com.mallakhamb.platform.access.Requires;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.web.ApiController;
import com.mallakhamb.platform.web.ApiEnvelope;
import com.mallakhamb.platform.web.ApiRoutes;
import com.mallakhamb.platform.web.query.NodeQuery;
import com.mallakhamb.platform.web.validation.BodyChain;
import com.mallakhamb.platform.web.validation.CommonRules;
import com.mallakhamb.platform.web.validation.QueryRules;
import jakarta.servlet.http.HttpServletRequest;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;

/** admin.routes.js's transaction routes and super-admin.routes.js {@code GET /transactions}. */
@ApiController
class TransactionsController {

    private final TransactionReads reads;

    TransactionsController(TransactionReads reads) {
        this.reads = reads;
    }

    @GetMapping(ApiRoutes.ADMIN_PAYMENT_SUMMARY)
    @Requires(Capability.ADMIN)
    ApiEnvelope<?> summary(HttpServletRequest request) {
        return ApiEnvelope.ok(reads.summary(Objects.requireNonNull(CompetitionScope.competitionId(request))));
    }

    /** admin.validator.js {@code getTransactions()}, then admin.controller.js {@code getTransactions}. */
    @GetMapping(ApiRoutes.ADMIN_TRANSACTIONS)
    @Requires(Capability.ADMIN)
    ApiEnvelope<?> list(HttpServletRequest request) {
        List<BodyChain> chains = new ArrayList<>(QueryRules.pagination());
        chains.add(body("status")
                .optional()
                .trim()
                .isIn(List.of("pending", "completed", "failed"))
                .withMessage("Status must be pending, completed, or failed"));
        chains.add(body("startDate")
                .optional()
                .trim()
                .isISO8601()
                .withMessage("Start date must be a valid ISO8601 date")
                .toDate());
        chains.add(body("endDate")
                .optional()
                .trim()
                .isISO8601()
                .withMessage("End date must be a valid ISO8601 date")
                .toDate()
                .customWithBody((value, q) -> {
                    if (JsValues.truthy(q.get("startDate")) && time(value) < time(q.get("startDate"))) {
                        throw new BodyChain.JsError("End date must be after start date");
                    }
                    return true;
                }));
        chains.add(body("teamId").optional().custom(idFormat("Invalid team ID format")));
        chains.add(body("coachId").optional().custom(idFormat("Invalid coach ID format")));
        Map<String, Object> q = QueryRules.validated(NodeQuery.of(request), chains);
        return ApiEnvelope.ok(reads.adminList(
                Objects.requireNonNull(CompetitionScope.competitionId(request)),
                q.get("status"),
                q.get("startDate"),
                q.get("endDate"),
                q.get("teamId"),
                q.get("coachId"),
                QueryRules.intOr(q.get("page"), 1),
                QueryRules.intOr(q.get("limit"), 10)));
    }

    @GetMapping(ApiRoutes.ADMIN_TRANSACTION_DETAILS)
    @Requires(Capability.ADMIN)
    ApiEnvelope<?> details(@PathVariable String transactionId) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("transactionId", transactionId);
        BodyChain.validate(params, CommonRules.objectId("transactionId"));
        return ApiEnvelope.ok(reads.details(params.get("transactionId")));
    }

    @GetMapping(ApiRoutes.SUPER_ADMIN_TRANSACTIONS)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> all(HttpServletRequest request) {
        return ApiEnvelope.ok(reads.superAdminList(NodeQuery.of(request).get("competitionId")));
    }

    /** mongoose.Types.ObjectId.isValid, as the other admin lists check it. */
    private static BodyChain.Custom idFormat(String message) {
        return value -> {
            if (!CommonRules.isObjectId(value)) {
                throw new BodyChain.JsError(message);
            }
            return true;
        };
    }

    /** {@code new Date(v)} as a number: NaN for anything that is not a date, so a comparison with it is false. */
    private static double time(@Nullable Object v) {
        return v instanceof Date d ? d.getTime() : Double.NaN;
    }
}
