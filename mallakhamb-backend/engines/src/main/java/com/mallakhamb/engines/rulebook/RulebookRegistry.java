package com.mallakhamb.engines.rulebook;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Every published edition (09 §2.3), loaded from the classpath ({@code rulebooks/<id>.json}), read strictly and
 * checked; one that fails stops the registry from being built, so a bad file never reaches a running server. During
 * the port there is one edition, {@code cop-2022-11}.
 */
public final class RulebookRegistry {

    /** The published editions, oldest first. A new edition is added here and in its own file. */
    public static final List<String> EDITIONS = List.of("cop-2022-11");

    private final Map<String, Rulebook> byId;

    private RulebookRegistry(Map<String, Rulebook> byId) {
        this.byId = Collections.unmodifiableMap(byId);
    }

    /** The editions of {@link #EDITIONS}, from the classpath. */
    public static RulebookRegistry load() {
        Map<String, Rulebook> out = new LinkedHashMap<>();
        for (String id : EDITIONS) {
            String json = resource("rulebooks/" + id + ".json");
            Rulebook r = RulebookValidator.check(RulebookReader.read(json));
            if (!r.edition().id().equals(id)) {
                throw new RulebookException(
                        "rulebooks/" + id + ".json holds edition " + r.edition().id());
            }
            out.put(id, r);
        }
        return new RulebookRegistry(out);
    }

    static String resource(String name) {
        try (InputStream in = RulebookRegistry.class.getClassLoader().getResourceAsStream(name)) {
            if (in == null) {
                throw new RulebookException(name + " is not on the classpath");
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new RulebookException(name + ": " + e.getMessage());
        }
    }

    public Optional<Rulebook> byId(String id) {
        return Optional.ofNullable(byId.get(id));
    }

    /**
     * {@code Competition.editionRef} to its edition: the label it stores ({@code 'COP Nov 2022'}) or an id. No stored
     * data changes.
     */
    public Optional<Rulebook> forEditionRef(String ref) {
        Rulebook byIdHit = byId.get(ref);
        if (byIdHit != null) {
            return Optional.of(byIdHit);
        }
        return byId.values().stream()
                .filter(r -> r.edition().label().equals(ref))
                .findFirst();
    }

    /** The newest edition (the only one during the port). */
    public Rulebook current() {
        return java.util.Objects.requireNonNull(byId.get(EDITIONS.get(EDITIONS.size() - 1)));
    }

    public List<Rulebook> all() {
        return List.copyOf(byId.values());
    }
}
