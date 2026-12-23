package com.mallakhamb.modules.registration.web;

import static com.mallakhamb.platform.web.validation.BodyChain.body;

import com.mallakhamb.kernel.vocabulary.AgeGroup;
import com.mallakhamb.kernel.vocabulary.Apparatus;
import com.mallakhamb.kernel.vocabulary.Gender;
import com.mallakhamb.kernel.wire.UnknownWireValueException;
import com.mallakhamb.modules.identity.api.PlayerRules;
import com.mallakhamb.modules.identity.api.TeamCoach;
import com.mallakhamb.modules.registration.application.CoachSignUp;
import com.mallakhamb.modules.registration.application.EntryService;
import com.mallakhamb.platform.access.Capability;
import com.mallakhamb.platform.access.CompetitionScope;
import com.mallakhamb.platform.access.Requires;
import com.mallakhamb.platform.config.AppProperties;
import com.mallakhamb.platform.security.auth.Principal;
import com.mallakhamb.platform.web.ApiController;
import com.mallakhamb.platform.web.ApiEnvelope;
import com.mallakhamb.platform.web.ApiRoutes;
import com.mallakhamb.platform.web.body.BodyParserFilter;
import com.mallakhamb.platform.web.query.NodeQuery;
import com.mallakhamb.platform.web.validation.BodyChain;
import com.mallakhamb.platform.web.validation.CommonRules;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;

/** coach.routes.js, the coach's squad (coach.controller.js over coach.service.js). */
@ApiController
class SquadController {

    private static final List<String> GENDERS =
            Arrays.stream(Gender.values()).map(Gender::wire).toList();
    private static final List<String> APPARATUS =
            Arrays.stream(Apparatus.values()).map(Apparatus::wire).toList();

    private final EntryService entries;
    private final CoachSignUp signUp;
    private final AppProperties properties;
    private final Clock clock;

    SquadController(EntryService entries, CoachSignUp signUp, AppProperties properties, Clock clock) {
        this.entries = entries;
        this.signUp = signUp;
        this.properties = properties;
        this.clock = clock;
    }

    private static Object coach(HttpServletRequest request) {
        return TeamCoach.of(request, Objects.requireNonNull(Principal.of(request), "authenticate runs first"));
    }

    private static Object competitionId(HttpServletRequest request) {
        return Objects.requireNonNull(CompetitionScope.competitionId(request), "validateCompetitionContext runs first");
    }

    private static boolean ageGroup(String s) {
        try {
            AgeGroup.entry(s);
            return true;
        } catch (UnknownWireValueException e) {
            return false;
        }
    }

    /** addPlayerValidation's apparatus: a name, a list of names or a map of type to names, every name real. */
    private static boolean apparatus(@Nullable Object value) {
        List<Object> names;
        if (value instanceof String s) {
            names = List.of(s);
        } else if (value instanceof List<?> l) {
            names = new ArrayList<>(l);
        } else if (value instanceof Map<?, ?> m) {
            names = new ArrayList<>();
            for (Object v : m.values()) { // Object.values(value).flat()
                if (v instanceof List<?> l) {
                    names.addAll(l);
                } else {
                    names.add(v);
                }
            }
        } else {
            throw new BodyChain.JsError(
                    "Apparatus must be a name, a list of names, or a map of competition type to names");
        }
        if (!names.stream().allMatch(APPARATUS::contains)) {
            throw new BodyChain.JsError("Each apparatus must be one of: " + String.join(", ", APPARATUS));
        }
        return true;
    }

    private static Map<String, Object> said(String message) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("success", true);
        out.put("message", message);
        return out;
    }

    @PostMapping(ApiRoutes.COACH_ADD_PLAYER)
    @Requires(Capability.COACH)
    Map<String, Object> addPlayer(HttpServletRequest request) {
        Map<String, Object> b = BodyParserFilter.bodyOf(request);
        BodyChain.validate(
                b,
                body("playerId").matches(CommonRules::isMongoId).withMessage("Valid player ID is required"),
                body("ageGroup").matches(SquadController::ageGroup).withMessage("Valid age group is required"),
                body("gender").isIn(GENDERS).withMessage("Gender must be either Male or Female"),
                body("apparatus").optional().custom(SquadController::apparatus));
        entries.coachAddPlayer(coach(request), competitionId(request), b);
        return said("Player added to team successfully.");
    }

    @DeleteMapping(ApiRoutes.COACH_REMOVE_PLAYER)
    @Requires(Capability.COACH)
    Map<String, Object> removePlayer(HttpServletRequest request, @PathVariable String playerId) {
        entries.coachRemovePlayer(coach(request), competitionId(request), playerId);
        return said("Player removed from team successfully.");
    }

    @GetMapping(ApiRoutes.COACH_SEARCH_PLAYERS)
    @Requires(Capability.COACH)
    ApiEnvelope<?> search(HttpServletRequest request) {
        return ApiEnvelope.ok(entries.coachSearchPlayers(
                coach(request),
                CompetitionScope.competitionId(request),
                NodeQuery.of(request).get("query")));
    }

    @PostMapping(ApiRoutes.COACH_REGISTER_TEAM)
    @Requires(Capability.COACH)
    ApiEnvelope<?> register(HttpServletRequest request, @PathVariable String teamId) {
        return ApiEnvelope.ok(
                entries.coachRegisterTeam(
                        teamId, BodyParserFilter.bodyOf(request).get("competitionId"), coach(request), false),
                "Team registered for competition successfully.");
    }

    @GetMapping(ApiRoutes.COACH_DASHBOARD)
    @Requires(Capability.COACH)
    ApiEnvelope<?> dashboard(HttpServletRequest request) {
        return ApiEnvelope.ok(entries.coachDashboard(
                coach(request),
                competitionId(request),
                properties.payments().discount().enabled()));
    }

    /** coach.routes.js POST /players: createPlayer's shared chains and confirmDuplicate; 201. */
    @PostMapping(ApiRoutes.COACH_REGISTER_PLAYER)
    @Requires(Capability.COACH)
    ResponseEntity<ApiEnvelope<?>> registerPlayer(HttpServletRequest request) {
        Map<String, Object> b = BodyParserFilter.bodyOf(request);
        BodyChain.validate(
                b,
                PlayerRules.firstName(),
                PlayerRules.lastName(),
                PlayerRules.guardianConsent(clock),
                PlayerRules.dateOfBirth(clock),
                PlayerRules.gender(),
                body("confirmDuplicate")
                        .optional()
                        // isBoolean() then toBoolean(): 'true' 'false' '1' '0'; all but '0', 'false' and '' are true
                        .custom(v -> {
                            if (!List.of("true", "false", "1", "0").contains(BodyChain.stringify(v))) {
                                throw new BodyChain.JsError("confirmDuplicate must be true or false");
                            }
                            return true;
                        })
                        .customSanitizer((v, all) -> !List.of("0", "false", "").contains(BodyChain.stringify(v))));
        // the meet the coach works in: the token's, else the header's
        Principal p = Objects.requireNonNull(Principal.of(request), "authenticate runs first");
        Object meet = p.user() == null ? null : p.user().get("currentCompetition");
        if (meet == null || !com.mallakhamb.platform.json.JsValues.truthy(meet)) {
            meet = request.getHeader("x-competition-id");
        }
        Map<String, Object> data = signUp.register(coach(request), b, meet);
        Map<?, ?> player = (Map<?, ?>) Objects.requireNonNull(data.get("player"));
        return ResponseEntity.status(201)
                .body(ApiEnvelope.ok(
                        data,
                        com.mallakhamb.platform.json.JsValues.string(player.get("firstName"))
                                + " is registered. Player ID: "
                                + com.mallakhamb.platform.json.JsValues.string(player.get("loginId"))));
    }
}
