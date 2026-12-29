package com.mallakhamb.modules.competition.application;

import com.mallakhamb.platform.config.AppProperties;
import com.mallakhamb.platform.error.ApiException;
import com.mallakhamb.platform.error.ErrorCode;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.web.body.V8Json;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * place-lookup.service.js: which town a device is in, from Google Geocoding. No key means the lookup is off, not
 * broken. Coordinates are personal data: never stored or logged, and neither is the request URL (it carries the key).
 */
@Component
public class PlaceLookup {

    private static final Logger log = LoggerFactory.getLogger(PlaceLookup.class);
    private static final Duration TIMEOUT = Duration.ofMillis(6000);

    private final String key;
    private final String host;

    PlaceLookup(
            AppProperties properties, @Value("${mallakhamb.geocoding.host:https://maps.googleapis.com}") String host) {
        this.key = properties.geocoding().apiKey();
        this.host = host;
    }

    private static ApiException unavailable() {
        return ApiException.of(
                ErrorCode.PLACE_LOOKUP_UNAVAILABLE, "Location lookup is not available right now.", Map.of());
    }

    private static String encode(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    /** {@code lookup(latitude, longitude)}: the town, and every name a meet's Place may match (town, then district). */
    public Map<String, @Nullable Object> lookup(@Nullable Object latitude, @Nullable Object longitude) {
        if (key.isEmpty()) {
            throw unavailable();
        }
        String url = host + "/maps/api/geocode/json?latlng="
                + encode(JsValues.string(latitude) + "," + JsValues.string(longitude))
                // in India a city or town is `locality` and a district is level 3
                + "&result_type=" + encode("locality|administrative_area_level_3") + "&language=en&key=" + encode(key);
        Object body;
        try (HttpClient http = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.ALWAYS)
                .build()) {
            body = V8Json.parse(http.send(
                            HttpRequest.newBuilder(URI.create(url))
                                    .timeout(TIMEOUT)
                                    .build(),
                            HttpResponse.BodyHandlers.ofString())
                    .body());
        } catch (IOException | InterruptedException | V8Json.SyntaxError e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            // the name only: a message could carry the URL
            log.atWarn().addKeyValue("error", e.getClass().getSimpleName()).log("Place lookup failed");
            throw unavailable();
        }
        Object status = JsValues.get(body, "status");
        if (!"OK".equals(status) && !"ZERO_RESULTS".equals(status)) {
            // REQUEST_DENIED, OVER_QUERY_LIMIT: the owner has to fix the key or quota
            log.atError().addKeyValue("status", status).log("Place lookup refused by Google");
            throw unavailable();
        }
        Set<Object> names = new LinkedHashSet<>();
        for (String type : List.of("locality", "administrative_area_level_3")) {
            Object name = named(body, type);
            if (JsValues.truthy(name)) {
                names.add(name);
            }
        }
        Map<String, @Nullable Object> out = new LinkedHashMap<>();
        out.put("town", names.isEmpty() ? null : names.iterator().next());
        out.put("names", List.copyOf(names));
        return out;
    }

    /** The {@code long_name} of the first address component of that type, over every result. */
    private static @Nullable Object named(@Nullable Object body, String type) {
        for (Object result : JsValues.get(body, "results") instanceof List<?> l ? l : List.of()) {
            for (Object part : JsValues.get(result, "address_components") instanceof List<?> l ? l : List.of()) {
                if (JsValues.get(part, "types") instanceof List<?> types && types.contains(type)) {
                    return JsValues.get(part, "long_name");
                }
            }
        }
        return null;
    }
}
