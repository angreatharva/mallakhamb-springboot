package com.mallakhamb.modules.registration.web;

import static com.mallakhamb.platform.web.validation.BodyChain.body;

import com.mallakhamb.kernel.vocabulary.AgeGroup;
import com.mallakhamb.kernel.vocabulary.Gender;
import com.mallakhamb.kernel.wire.UnknownWireValueException;
import com.mallakhamb.modules.identity.api.TeamCoach;
import com.mallakhamb.modules.registration.application.EntryService;
import com.mallakhamb.platform.access.Capability;
import com.mallakhamb.platform.access.Requires;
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
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;

/** competition.routes.js, the entries (competition.controller.js over registration.service.js). */
@ApiController
class EntryController {

    private static final List<String> GENDERS =
            Arrays.stream(Gender.values()).map(Gender::wire).toList();

    private final EntryService registrations;

    EntryController(EntryService registrations) {
        this.registrations = registrations;
    }

    private static Principal principal(HttpServletRequest request) {
        return Objects.requireNonNull(Principal.of(request), "authenticate runs first");
    }

    private static Object coach(HttpServletRequest request) {
        return TeamCoach.of(request, principal(request));
    }

    /** {@code mongoose.Types.ObjectId.isValid(value)}, as a custom check with its message. */
    private static BodyChain id(String field, @Nullable String required, String invalid) {
        BodyChain chain = body(field).trim();
        if (required != null) {
            chain.notEmpty().withMessage(required);
        }
        return chain.custom(v -> {
            if (!CommonRules.isObjectId(v)) {
                throw new BodyChain.JsError(invalid);
            }
            return true;
        });
    }

    /** {@code AGE_GROUP_PATTERN}: a COP bracket or a custom key. */
    private static boolean entryAgeGroup(String s) {
        try {
            AgeGroup.entry(s);
            return true;
        } catch (UnknownWireValueException e) {
            return false;
        }
    }

    private static void validate(
            Map<String, Object> params, Map<String, Object> body, List<BodyChain> onParams, List<BodyChain> onBody) {
        List<BodyChain.FieldError> errors = new ArrayList<>();
        onParams.forEach(c -> c.run(params, errors));
        onBody.forEach(c -> c.run(body, errors));
        BodyChain.handleValidationErrors(errors);
    }

    /** registerTeam(): the meet id, a team id, a coach id only checked (the coach is the caller). */
    @PostMapping(ApiRoutes.COMPETITION_REGISTER_TEAM)
    @Requires(Capability.COACH)
    ApiEnvelope<?> register(HttpServletRequest request, @PathVariable String competitionId) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("competitionId", competitionId);
        Map<String, Object> b = BodyParserFilter.bodyOf(request);
        validate(
                params,
                b,
                List.of(CommonRules.objectId("competitionId")),
                List.of(
                        id("teamId", "Team ID is required", "Invalid team ID format"),
                        id("coachId", null, "Invalid coach ID format").optional()));
        return ApiEnvelope.ok(
                registrations.registerTeam(
                        params.get("competitionId"), Objects.requireNonNull(b.get("teamId")), coach(request)),
                "Team registered successfully");
    }

    @DeleteMapping(ApiRoutes.COMPETITION_UNREGISTER_TEAM)
    @Requires(Capability.COACH)
    Map<String, Object> unregister(
            HttpServletRequest request, @PathVariable String competitionId, @PathVariable String teamId) {
        registrations.unregisterTeam(competitionId, teamId, coach(request));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("success", true);
        out.put("message", "Team unregistered successfully");
        return out;
    }

    private EntryService.Actor actor(HttpServletRequest request, String fallbackType) {
        Principal p = principal(request);
        String type = p.userType() == null || p.userType().isEmpty() ? fallbackType : p.userType();
        return new EntryService.Actor(coach(request), type, p.user());
    }

    /** addPlayerToTeam(): both ids, a player id, an age group and a gender. */
    @PostMapping(ApiRoutes.COMPETITION_ADD_PLAYER)
    @Requires(Capability.COACH)
    ApiEnvelope<?> addPlayer(
            HttpServletRequest request, @PathVariable String competitionId, @PathVariable String teamId) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("competitionId", competitionId);
        params.put("teamId", teamId);
        Map<String, Object> b = BodyParserFilter.bodyOf(request);
        validate(
                params,
                b,
                List.of(
                        id("competitionId", "Competition ID is required", "Invalid competition ID format"),
                        id("teamId", "Team ID is required", "Invalid team ID format")),
                List.of(
                        id("playerId", "Player ID is required", "Invalid player ID format"),
                        body("ageGroup")
                                .trim()
                                .notEmpty()
                                .withMessage("Age group is required")
                                .matches(EntryController::entryAgeGroup)
                                .withMessage("Invalid age group"),
                        body("gender")
                                .trim()
                                .notEmpty()
                                .withMessage("Gender is required")
                                .isIn(GENDERS)
                                .withMessage("Invalid gender")));
        return ApiEnvelope.ok(
                registrations.addPlayer(
                        params.get("competitionId"),
                        params.get("teamId"),
                        Objects.requireNonNull(b.get("playerId")),
                        Objects.requireNonNull(b.get("ageGroup")),
                        Objects.requireNonNull(b.get("gender")),
                        actor(request, "coach")),
                "Player added to team successfully");
    }

    @DeleteMapping(ApiRoutes.COMPETITION_REMOVE_PLAYER)
    @Requires(Capability.COACH)
    Map<String, Object> removePlayer(
            HttpServletRequest request,
            @PathVariable String competitionId,
            @PathVariable String teamId,
            @PathVariable String playerId) {
        registrations.removePlayer(competitionId, teamId, playerId, actor(request, "coach"));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("success", true);
        out.put("message", "Player removed from team successfully");
        return out;
    }

    @GetMapping(ApiRoutes.COMPETITION_TEAM_REGISTRATION)
    @Requires(Capability.AUTHENTICATED)
    ApiEnvelope<?> teamRegistration(
            HttpServletRequest request, @PathVariable String competitionId, @PathVariable String teamId) {
        Principal p = principal(request);
        return ApiEnvelope.ok(registrations.teamRegistration(
                competitionId, teamId, new EntryService.Actor(coach(request), p.userType(), p.user())));
    }

    @GetMapping(ApiRoutes.COMPETITION_REGISTRATIONS)
    @Requires(Capability.ADMIN)
    ApiEnvelope<?> list(HttpServletRequest request, @PathVariable String competitionId) {
        Map<String, Object> q = NodeQuery.of(request);
        return ApiEnvelope.ok(registrations.registrations(competitionId, q.get("page"), q.get("limit")));
    }
}
