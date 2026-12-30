package com.mallakhamb.modules.competition.web;

import static com.mallakhamb.platform.web.validation.BodyChain.body;

import com.mallakhamb.engines.js.Js;
import com.mallakhamb.modules.competition.application.PlaceLookup;
import com.mallakhamb.platform.access.Capability;
import com.mallakhamb.platform.access.Requires;
import com.mallakhamb.platform.web.ApiController;
import com.mallakhamb.platform.web.ApiEnvelope;
import com.mallakhamb.platform.web.ApiRoutes;
import com.mallakhamb.platform.web.body.BodyParserFilter;
import com.mallakhamb.platform.web.validation.BodyChain;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.springframework.web.bind.annotation.PostMapping;

/** auth.routes.js nearby-place: the town a device is in. A POST so the position stays out of URLs and access logs. */
@ApiController
class NearbyPlaceController {

    private final PlaceLookup places;

    NearbyPlaceController(PlaceLookup places) {
        this.places = places;
    }

    @PostMapping(ApiRoutes.NEARBY_PLACE)
    @Requires(Capability.AUTHENTICATED)
    ApiEnvelope<?> nearbyPlace(HttpServletRequest request) {
        Map<String, Object> b = BodyParserFilter.bodyOf(request);
        BodyChain.validate(
                b,
                body("latitude")
                        .isFloat(-90, 90)
                        .withMessage("latitude must be between -90 and 90")
                        .toFloat(),
                body("longitude")
                        .isFloat(-180, 180)
                        .withMessage("longitude must be between -180 and 180")
                        .toFloat());
        return ApiEnvelope.ok(places.lookup(Js.toNumber(b.get("latitude")), Js.toNumber(b.get("longitude"))));
    }
}
