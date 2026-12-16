package com.mallakhamb.modules.payment.web;

import com.mallakhamb.modules.payment.application.PlayerAdditions;
import com.mallakhamb.platform.access.Capability;
import com.mallakhamb.platform.access.Requires;
import com.mallakhamb.platform.security.auth.Principal;
import com.mallakhamb.platform.web.ApiController;
import com.mallakhamb.platform.web.ApiEnvelope;
import com.mallakhamb.platform.web.ApiRoutes;
import com.mallakhamb.platform.web.body.BodyParserFilter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Map;
import java.util.Objects;
import org.springframework.web.bind.annotation.PostMapping;

/** super-admin.controller.js {@code addPlayer}, {@code createPlayerPaymentOrder}, {@code verifyPlayerPaymentAndAdd}. */
@ApiController
class SuperAdminPlayersController {

    private final PlayerAdditions additions;

    SuperAdminPlayersController(PlayerAdditions additions) {
        this.additions = additions;
    }

    @PostMapping(ApiRoutes.SUPER_ADMIN_ADD_PLAYER)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> add(HttpServletRequest request, HttpServletResponse response) {
        Map<String, Object> player = additions.add(BodyParserFilter.bodyOf(request), userId(request));
        response.setStatus(201);
        return ApiEnvelope.ok(player);
    }

    @PostMapping(ApiRoutes.SUPER_ADMIN_CREATE_PLAYER_PAYMENT)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> createOrder(HttpServletRequest request) {
        return ApiEnvelope.ok(additions.createOrder(userId(request), BodyParserFilter.bodyOf(request)));
    }

    @PostMapping(ApiRoutes.SUPER_ADMIN_VERIFY_PLAYER_PAYMENT)
    @Requires(Capability.SUPERADMIN)
    ApiEnvelope<?> verify(HttpServletRequest request, HttpServletResponse response) {
        Map<String, Object> b = BodyParserFilter.bodyOf(request);
        Map<String, Object> player = additions.verify(userId(request), b.get("playerData"), b.get("payment"));
        response.setStatus(201);
        return ApiEnvelope.ok(player, "Player added successfully with payment verification.");
    }

    private static Object userId(HttpServletRequest request) {
        return Objects.requireNonNull(
                Objects.requireNonNull(Principal.of(request)).id());
    }
}
