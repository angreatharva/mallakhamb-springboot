package com.mallakhamb.modules.identity.web;

import static com.mallakhamb.platform.web.validation.BodyChain.body;

import com.mallakhamb.modules.identity.application.CoachTeamService;
import com.mallakhamb.modules.identity.infrastructure.SessionExtensions;
import com.mallakhamb.platform.access.Capability;
import com.mallakhamb.platform.access.Requires;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.security.auth.Principal;
import com.mallakhamb.platform.web.ApiController;
import com.mallakhamb.platform.web.ApiRoutes;
import com.mallakhamb.platform.web.body.BodyParserFilter;
import com.mallakhamb.platform.web.validation.BodyChain;
import com.mallakhamb.platform.web.validation.CommonRules;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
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
 * The coach's team settings (I6f): coach.routes.js's player default password (coach-player.controller.js; a password
 * in the clear, so never cached) and co-coaches (the inline handlers). Both act for the team's main coach: a co-coach
 * reads the main coach's settings, and may not remove anyone.
 */
@ApiController
class CoachTeamController {

    /** validator.js {@code isMongoId}: {@code isHexadecimal} (an optional 0x/0h prefix) and 24 characters. */
    private static final Pattern MONGO_ID = Pattern.compile("(?i)(0x|0h)?[0-9a-f]+");

    private final CoachTeamService service;

    CoachTeamController(CoachTeamService service) {
        this.service = service;
    }

    private static Principal principal(HttpServletRequest request) {
        return Objects.requireNonNull(Principal.of(request), "authenticate runs first");
    }

    private static Object teamCoach(HttpServletRequest request) {
        Principal p = principal(request);
        return SessionExtensions.teamCoachOf(request, p.userType(), Objects.requireNonNull(p.id()));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> reqBody(HttpServletRequest request) {
        Object b = request.getAttribute(BodyParserFilter.BODY);
        return b instanceof Map<?, ?> m ? (Map<String, Object>) m : new LinkedHashMap<>();
    }

    private static Map<String, Object> ok(Object data, @org.jspecify.annotations.Nullable String message) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("success", true);
        out.put("data", data);
        if (message != null) {
            out.put("message", message);
        }
        return out;
    }

    /** coach-player.controller.js getDefaultPassword. */
    @GetMapping(ApiRoutes.COACH_GET_PLAYER_DEFAULT_PASSWORD)
    @Requires(Capability.COACH)
    Map<String, Object> getDefaultPassword(HttpServletRequest request, HttpServletResponse response) {
        Map<String, Object> data = service.getDefaultPassword(teamCoach(request));
        response.setHeader("Cache-Control", "no-store");
        return ok(data, null);
    }

    /** coach.routes.js: passwordRule('password'), currentPassword required; coach-player.controller.js. */
    @PutMapping(ApiRoutes.COACH_SET_PLAYER_DEFAULT_PASSWORD)
    @Requires(Capability.COACH)
    Map<String, Object> setDefaultPassword(HttpServletRequest request, HttpServletResponse response) {
        Map<String, Object> body = reqBody(request);
        BodyChain.validate(
                body,
                CommonRules.password("password"),
                body("currentPassword").notEmpty().withMessage("Enter your current password"));
        Map<String, Object> data =
                service.setDefaultPassword(teamCoach(request), body.get("password"), body.get("currentPassword"));
        response.setHeader("Cache-Control", "no-store");
        return ok(data, "Default player password saved. Players you register from now on start with it.");
    }

    /** coach.routes.js GET /co-coaches. */
    @GetMapping(ApiRoutes.COACH_LIST_CO_COACHES)
    @Requires(Capability.COACH)
    Map<String, Object> listCoCoaches(HttpServletRequest request) {
        Principal p = principal(request);
        return ok(
                service.coCoachesFor(
                        Objects.requireNonNull(p.id()), request.getAttribute(SessionExtensions.CO_COACH_OF)),
                null);
    }

    /** coach.routes.js POST /co-coaches/:coachId/remove: {@code param('coachId').isMongoId()}, main coach only. */
    @PostMapping(ApiRoutes.COACH_REMOVE_CO_COACH)
    @Requires(Capability.COACH)
    ResponseEntity<Map<String, Object>> removeCoCoach(HttpServletRequest request, @PathVariable String coachId) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("coachId", coachId);
        BodyChain.validate(
                params,
                body("coachId")
                        .matches(s -> s.length() == 24 && MONGO_ID.matcher(s).matches()));
        if (request.getAttribute(SessionExtensions.CO_COACH_OF) != null) {
            Map<String, Object> error = new LinkedHashMap<>();
            error.put("message", "Only the team’s main coach can remove a co-coach");
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("success", false);
            out.put("error", error);
            return ResponseEntity.status(403).body(out);
        }
        Principal p = principal(request);
        List<String> name = new ArrayList<>();
        for (String k : List.of("firstName", "lastName")) {
            if (JsValues.truthy(p.user().get(k))) {
                name.add(JsValues.string(p.user().get(k)));
            }
        }
        Object reason = reqBody(request).get("reason");
        return ResponseEntity.ok(ok(
                service.removeOwnCoCoach(
                        JsValues.string(Objects.requireNonNull(p.id())), String.join(" ", name), coachId, reason),
                null));
    }
}
