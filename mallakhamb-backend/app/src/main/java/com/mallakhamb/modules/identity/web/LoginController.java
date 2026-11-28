package com.mallakhamb.modules.identity.web;

import com.mallakhamb.modules.identity.application.JudgeLoginService;
import com.mallakhamb.modules.identity.application.LoginService;
import com.mallakhamb.platform.access.Capability;
import com.mallakhamb.platform.access.Requires;
import com.mallakhamb.platform.error.MessageKey;
import com.mallakhamb.platform.error.MessageTexts;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.web.ApiController;
import com.mallakhamb.platform.web.ApiRoutes;
import com.mallakhamb.platform.web.body.BodyParserFilter;
import com.mallakhamb.platform.web.validation.BodyChain;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Map;
import org.springframework.web.bind.annotation.PostMapping;

/**
 * The password logins (I3a, and the judge login I3b). Hand-written until the controller generator exists (milestone 2b, K64): each takes
 * Node's {@code req.body} as the body parser left it, because the routes' express-validator chains read and rewrite
 * it, which a bound request record cannot copy. The route chain's limiters run before (AccessInterceptor).
 */
@ApiController
class LoginController {

    private final LoginService logins;
    private final JudgeLoginService judgeLogins;

    LoginController(LoginService logins, JudgeLoginService judgeLogins) {
        this.logins = logins;
        this.judgeLogins = judgeLogins;
    }

    /** {@code req.body}: the parsed object, or no fields when the body is not an object. */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> body(HttpServletRequest request) {
        Object body = request.getAttribute(BodyParserFilter.BODY);
        return body instanceof Map<?, ?> m ? (Map<String, Object>) m : new java.util.LinkedHashMap<>();
    }

    /** admin.controller.js:81-88. */
    @PostMapping(ApiRoutes.LOGIN_ADMIN)
    @Requires(Capability.PUBLIC)
    Map<String, Object> loginAdmin(HttpServletRequest request, HttpServletResponse response) {
        Map<String, Object> body = body(request);
        LoginService.LoginResult result = logins.login(body.get("email"), body.get("password"), "admin");
        return logins.sendLoginResponse(response, LoginService.data(result), "admin", null);
    }

    /** super-admin.controller.js:25-36. */
    @PostMapping(ApiRoutes.LOGIN_SUPER_ADMIN)
    @Requires(Capability.PUBLIC)
    Map<String, Object> loginSuperAdmin(HttpServletRequest request, HttpServletResponse response) {
        Map<String, Object> body = body(request);
        LoginService.LoginResult result = logins.loginSuperAdmin(body.get("email"), body.get("password"));
        return logins.sendLoginResponse(response, LoginService.data(result), "superadmin", null);
    }

    /** coach.routes.js:157, coach.controller.js:37-44. */
    @PostMapping(ApiRoutes.LOGIN_COACH)
    @Requires(Capability.PUBLIC)
    Map<String, Object> loginCoach(HttpServletRequest request, HttpServletResponse response) {
        Map<String, Object> body = body(request);
        BodyChain.validate(body, LoginValidators.coach());
        LoginService.LoginResult result = logins.login(body.get("email"), body.get("password"), "coach");
        return logins.sendLoginResponse(response, LoginService.data(result), "coach", null);
    }

    /** player.routes.js, player.controller.js:35-43: email or Player ID, in {@code identifier}. */
    @PostMapping(ApiRoutes.LOGIN_PLAYER)
    @Requires(Capability.PUBLIC)
    Map<String, Object> loginPlayer(HttpServletRequest request, HttpServletResponse response) {
        Map<String, Object> body = body(request);
        BodyChain.validate(body, LoginValidators.player());
        LoginService.LoginResult result = logins.login(body.get("identifier"), body.get("password"), "player");
        return logins.sendLoginResponse(response, LoginService.data(result), "player", null);
    }

    /** judge.routes.js login, judge.controller.js:33-41: the email, else the username. */
    @PostMapping(ApiRoutes.LOGIN_JUDGE)
    @Requires(Capability.PUBLIC)
    Map<String, Object> loginJudge(HttpServletRequest request, HttpServletResponse response) {
        Map<String, Object> body = body(request);
        BodyChain.validate(body, LoginValidators.judge());
        Object email = JsValues.or(body.get("email"), body.get("username"));
        Map<String, Object> data = judgeLogins.login(email, body.get("password"));
        return logins.sendLoginResponse(response, data, "judge", MessageTexts.format(MessageKey.LOGIN_SUCCESSFUL));
    }
}
