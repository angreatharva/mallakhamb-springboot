package com.mallakhamb.modules.audit.web;

import static com.mallakhamb.platform.web.validation.BodyChain.body;

import com.mallakhamb.platform.access.Capability;
import com.mallakhamb.platform.access.Requires;
import com.mallakhamb.platform.audit.Corrections;
import com.mallakhamb.platform.audit.History;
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
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;

/** superadmin-corrections.routes.js Phase 2: History, and undo from it. */
@ApiController
class HistoryController {

    private final History history;

    HistoryController(History history) {
        this.history = history;
    }

    @GetMapping(ApiRoutes.SA_HISTORY)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> list(HttpServletRequest request) {
        return ApiEnvelope.ok(history.list(NodeQuery.of(request)));
    }

    /** {@code id('logId')}, then undo as {@code actorOf(req)}: the super admin's id and name. */
    @PostMapping(ApiRoutes.SA_UNDO)
    @Requires(Capability.SUPERADMIN)
    Map<String, Object> undo(HttpServletRequest request, @PathVariable String logId) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("logId", logId);
        BodyChain.validate(params, body("logId").matches(CommonRules::isMongoId).withMessage("Invalid logId"));
        Principal p = Objects.requireNonNull(Principal.of(request), "authenticate runs first");
        Object name = p.user().get("name");
        history.undo(
                new Corrections.Actor(
                        JsValues.string(Objects.requireNonNull(p.id())),
                        JsValues.truthy(name) ? JsValues.string(name) : null,
                        null),
                logId,
                BodyParserFilter.bodyOf(request).get("reason"));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("success", true);
        out.put("message", "Change undone.");
        return out;
    }
}
