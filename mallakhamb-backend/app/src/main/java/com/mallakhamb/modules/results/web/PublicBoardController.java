package com.mallakhamb.modules.results.web;

import static com.mallakhamb.platform.web.validation.BodyChain.body;

import com.mallakhamb.modules.results.application.PublicBoard;
import com.mallakhamb.platform.access.Capability;
import com.mallakhamb.platform.access.Requires;
import com.mallakhamb.platform.json.JsJson;
import com.mallakhamb.platform.web.ApiController;
import com.mallakhamb.platform.web.ApiEnvelope;
import com.mallakhamb.platform.web.ApiRoutes;
import com.mallakhamb.platform.web.query.NodeQuery;
import com.mallakhamb.platform.web.validation.BodyChain;
import com.mallakhamb.platform.web.validation.CommonRules;
import com.mallakhamb.platform.web.validation.QueryRules;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.web.bind.annotation.GetMapping;

/** public.controller.js {@code getPublicCompetitions}, {@code getCopRules}, {@code getPublicTeams} and {@code getPublicTeamChampionship}. */
@ApiController
class PublicBoardController {

    private final PublicBoard board;

    PublicBoardController(PublicBoard board) {
        this.board = board;
    }

    @GetMapping(ApiRoutes.PUBLIC_COMPETITIONS)
    @Requires(Capability.PUBLIC)
    ApiEnvelope<?> competitions() {
        return ApiEnvelope.ok(board.competitions());
    }

    /** Static reference data: cached for an hour, with a weak ETag of the payload (a match answers 304). */
    @GetMapping(ApiRoutes.PUBLIC_COP_RULES)
    @Requires(Capability.PUBLIC)
    Object copRules(HttpServletResponse response) throws NoSuchAlgorithmException {
        Map<String, Object> data = board.copRules();
        byte[] sha1 =
                MessageDigest.getInstance("SHA-1").digest(JsJson.stringify(data).getBytes(StandardCharsets.UTF_8));
        String etag = "W/\"cop-" + HexFormat.of().formatHex(sha1).substring(0, 16) + "\"";
        // a matching If-None-Match gets its 304 from ExpressSendFilter, as Express's own freshness check would. Set on
        // the response, not a ResponseEntity: Spring writes an entity's ETag after its other headers (K149).
        response.setHeader("ETag", etag);
        response.setHeader("Cache-Control", "public, max-age=3600");
        return ApiEnvelope.ok(data);
    }

    /** public.validator.js {@code getPublicTeams()}: an optional meet id. */
    @GetMapping(ApiRoutes.PUBLIC_TEAMS)
    @Requires(Capability.PUBLIC)
    ApiEnvelope<?> teams(HttpServletRequest request) {
        Map<String, Object> q = QueryRules.validated(
                NodeQuery.of(request),
                List.of(body("competitionId")
                        .optional(BodyChain.Optional.FALSY)
                        .trim()
                        .custom(v -> {
                            if (!CommonRules.isObjectId(v)) {
                                throw new BodyChain.JsError("Invalid competitionId format");
                            }
                            return true;
                        })));
        return ApiEnvelope.ok(board.teams(q.get("competitionId")));
    }

    /** public.validator.js {@code getPublicTeamChampionship()}: the meet, the gender and the age group. */
    @GetMapping(ApiRoutes.PUBLIC_TEAM_CHAMPIONSHIP)
    @Requires(Capability.PUBLIC)
    ApiEnvelope<?> teamChampionship(HttpServletRequest request) {
        Map<String, Object> q = QueryRules.validated(
                NodeQuery.of(request),
                List.of(
                        CommonRules.objectId("competitionId"),
                        body("gender")
                                .isIn(List.of("Male", "Female"))
                                .withMessage("gender must be one of: Male, Female"),
                        body("ageGroup")
                                .matches(QueryRules::isCategoryAgeGroup)
                                .withMessage("A valid ageGroup is required")));
        return ApiEnvelope.ok(board.teamChampionship(
                Objects.requireNonNull(q.get("competitionId")), q.get("gender"), q.get("ageGroup")));
    }

    /** public.validator.js {@code getPublicOverallTeamChampionship()}: the meet and the gender. */
    @GetMapping(ApiRoutes.PUBLIC_OVERALL_TEAM_CHAMPIONSHIP)
    @Requires(Capability.PUBLIC)
    ApiEnvelope<?> overallTeamChampionship(HttpServletRequest request) {
        Map<String, Object> q = QueryRules.validated(
                NodeQuery.of(request),
                List.of(
                        CommonRules.objectId("competitionId"),
                        body("gender")
                                .isIn(List.of("Male", "Female"))
                                .withMessage("gender must be one of: Male, Female")));
        return ApiEnvelope.ok(
                board.overallTeamChampionship(Objects.requireNonNull(q.get("competitionId")), q.get("gender")));
    }
}
