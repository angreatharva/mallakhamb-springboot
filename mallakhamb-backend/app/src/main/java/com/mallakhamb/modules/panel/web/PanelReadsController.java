package com.mallakhamb.modules.panel.web;

import com.mallakhamb.modules.panel.application.PanelReads;
import com.mallakhamb.platform.access.Capability;
import com.mallakhamb.platform.access.CompetitionScope;
import com.mallakhamb.platform.access.Requires;
import com.mallakhamb.platform.web.ApiController;
import com.mallakhamb.platform.web.ApiEnvelope;
import com.mallakhamb.platform.web.ApiRoutes;
import com.mallakhamb.platform.web.query.NodeQuery;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;

/**
 * admin.controller.js {@code getJudges}, {@code getAllJudgesSummary}, {@code searchJudgeAccounts}, as the admin, Super
 * Admin, judge and public routers mount them. The meet is {@code competitionIdFromRequest}.
 */
@ApiController
class PanelReadsController {

    private final PanelReads panel;

    PanelReadsController(PanelReads panel) {
        this.panel = panel;
    }

    private ApiEnvelope<?> judges(HttpServletRequest request) {
        return ApiEnvelope.ok(panel.judges(CompetitionScope.fromRequest(request), NodeQuery.of(request)), null);
    }

    private ApiEnvelope<?> summary(HttpServletRequest request) {
        return ApiEnvelope.ok(panel.summary(CompetitionScope.fromRequest(request)), null);
    }

    private ApiEnvelope<?> accounts(HttpServletRequest request) {
        Map<String, Object> q = NodeQuery.of(request);
        return ApiEnvelope.ok(panel.searchAccounts(q.get("q")), null);
    }

    @GetMapping(ApiRoutes.ADMIN_GET_JUDGES)
    @Requires(Capability.ADMIN_OR_SCORER)
    ApiEnvelope<?> adminJudges(HttpServletRequest request) {
        return judges(request);
    }

    @GetMapping(ApiRoutes.ADMIN_JUDGES_SUMMARY)
    @Requires(Capability.ADMIN_OR_SCORER)
    ApiEnvelope<?> adminSummary(HttpServletRequest request) {
        return summary(request);
    }

    @GetMapping(ApiRoutes.ADMIN_SEARCH_JUDGE_ACCOUNTS)
    @Requires(Capability.ADMIN)
    ApiEnvelope<?> adminAccounts(HttpServletRequest request) {
        return accounts(request);
    }

    @GetMapping(ApiRoutes.JUDGE_PANEL)
    @Requires(Capability.JUDGE)
    ApiEnvelope<?> judgePanel(HttpServletRequest request) {
        return judges(request);
    }

    @GetMapping(ApiRoutes.JUDGE_PANEL_SUMMARY)
    @Requires(Capability.JUDGE)
    ApiEnvelope<?> judgeSummary(HttpServletRequest request) {
        return summary(request);
    }

    @GetMapping(ApiRoutes.PUBLIC_JUDGES)
    @Requires(Capability.JUDGE_OR_ADMIN)
    ApiEnvelope<?> publicJudges(HttpServletRequest request) {
        return judges(request);
    }

    @GetMapping(ApiRoutes.SUPER_ADMIN_GET_JUDGES)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> superJudges(HttpServletRequest request) {
        return judges(request);
    }

    @GetMapping(ApiRoutes.SUPER_ADMIN_JUDGES_SUMMARY)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> superSummary(HttpServletRequest request) {
        return summary(request);
    }

    @GetMapping(ApiRoutes.SUPER_ADMIN_SEARCH_JUDGE_ACCOUNTS)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> superAccounts(HttpServletRequest request) {
        return accounts(request);
    }
}
