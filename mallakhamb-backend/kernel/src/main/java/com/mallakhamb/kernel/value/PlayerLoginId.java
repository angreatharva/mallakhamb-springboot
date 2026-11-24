package com.mallakhamb.kernel.value;

import com.mallakhamb.kernel.text.JsString;
import java.text.Normalizer;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.Collection;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Player login ids (utils/data/player-login-id.util): {@code first.last.ddmmyy}, each name reduced to a-z (HTML
 * entities undone, accents stripped by NFD, at most 20 letters), {@code player} when the first name has none, and
 * {@code .2}, {@code .3}, ... on a clash.
 */
public final class PlayerLoginId {

    /** Node's LOGIN_ID_PATTERN. */
    public static final Pattern PATTERN = Pattern.compile("[a-z0-9]+(\\.[a-z0-9]+){1,3}");

    private static final int MAX_PART = 20;
    private static final Map<String, String> HTML_ENTITIES =
            Map.of("&amp;", "&", "&lt;", "<", "&gt;", ">", "&quot;", "\"", "&#x27;", "'", "&#x2F;", "/", "&#39;", "'");
    private static final Pattern ENTITY = Pattern.compile("&(?:amp|lt|gt|quot|#x27|#x2F|#39);");

    private PlayerLoginId() {}

    /** Node's baseLoginId; empty when there is no date of birth. */
    public static Optional<String> base(String firstName, String lastName, Instant dateOfBirth) {
        if (dateOfBirth == null) {
            return Optional.empty();
        }
        ZonedDateTime d = dateOfBirth.atZone(ZoneOffset.UTC);
        String born =
                String.format("%02d%02d%02d", d.getDayOfMonth(), d.getMonthValue(), Math.floorMod(d.getYear(), 100));
        String first = namePart(firstName);
        String last = namePart(lastName);
        return Optional.of((first.isEmpty() ? "player" : first) + (last.isEmpty() ? "" : "." + last) + "." + born);
    }

    /** Node's nextFreeLoginId. */
    public static String nextFree(String base, Collection<String> taken) {
        Set<String> used = new HashSet<>(taken);
        if (!used.contains(base)) {
            return base;
        }
        for (int n = 2; ; n++) {
            String candidate = base + "." + n;
            if (!used.contains(candidate)) {
                return candidate;
            }
        }
    }

    /** Node's normalizeLoginId: JS trim and lower case; {@code null} gives {@code ""}. */
    public static String normalize(String raw) {
        return raw == null ? "" : JsString.trim(raw).toLowerCase(Locale.ROOT);
    }

    /** Node's {@code LOGIN_ID_PATTERN.test(raw)}. */
    public static boolean isValid(String raw) {
        return raw != null && PATTERN.matcher(raw).matches();
    }

    /** Node's namePart. */
    static String namePart(String name) {
        String unescaped = unescapeHtml(name == null ? "" : name);
        String letters = Normalizer.normalize(unescaped, Normalizer.Form.NFD)
                .toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z]", "");
        return letters.length() > MAX_PART ? letters.substring(0, MAX_PART) : letters;
    }

    private static String unescapeHtml(String value) {
        Matcher m = ENTITY.matcher(value);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            m.appendReplacement(out, Matcher.quoteReplacement(HTML_ENTITIES.get(m.group())));
        }
        return m.appendTail(out).toString();
    }
}
