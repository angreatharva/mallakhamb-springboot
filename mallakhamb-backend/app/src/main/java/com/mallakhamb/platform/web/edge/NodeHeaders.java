package com.mallakhamb.platform.web.edge;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * What Node's security layer puts on responses, generated from the running middleware
 * ({@code web/node-headers.json}, {@code npm run gen:headers}): Helmet's headers per NODE_ENV, CORS's values and
 * order, mime-db's compressible flags. One source: Java holds no copy of these lists.
 */
public record NodeHeaders(
        List<Header> helmetProduction,
        List<Header> helmetDevelopment,
        int nonceBytes,
        Cors cors,
        Map<String, Boolean> compressible) {

    /** A header, its value possibly holding {@code {nonce}}. */
    public record Header(String name, String value) {}

    /** createCorsMiddleware's configured values. */
    public record Cors(
            String credentials,
            String methods,
            String allowedHeaders,
            String maxAge,
            String exposedHeaders,
            int preflightStatus) {}

    public static NodeHeaders load() {
        try (InputStream in = NodeHeaders.class.getResourceAsStream("/web/node-headers.json")) {
            if (in == null) {
                throw new IllegalStateException("web/node-headers.json missing (npm run gen:headers)");
            }
            JsonNode root = JsonMapper.builder().build().readTree(in);
            JsonNode helmet = root.get("helmet");
            JsonNode cors = root.get("cors");
            Map<String, Boolean> compressible = new HashMap<>();
            root.get("compressible")
                    .properties()
                    .forEach(e -> compressible.put(e.getKey(), e.getValue().asBoolean()));
            return new NodeHeaders(
                    headers(helmet.get("production").get("headers")),
                    headers(helmet.get("development").get("headers")),
                    helmet.get("production").get("nonceBytes").asInt(),
                    new Cors(
                            cors.get("credentials").asString(),
                            cors.get("methods").asString(),
                            cors.get("allowedHeaders").asString(),
                            cors.get("maxAge").asString(),
                            cors.get("exposedHeaders").asString(),
                            cors.get("preflightStatus").asInt()),
                    Map.copyOf(compressible));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static List<Header> headers(JsonNode list) {
        List<Header> out = new ArrayList<>();
        list.forEach(h -> out.add(new Header(h.get(0).asString(), h.get(1).asString())));
        return List.copyOf(out);
    }
}
