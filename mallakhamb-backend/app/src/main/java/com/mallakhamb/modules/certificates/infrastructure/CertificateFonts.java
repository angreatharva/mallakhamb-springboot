package com.mallakhamb.modules.certificates.infrastructure;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

/**
 * The fonts a certificate field may use (certificate-renderer.js {@code FONT_FILES}, {@code FONT_LABELS}): Poppins and
 * Noto Sans, Latin subset, as TrueType under {@code certificates/fonts/} (converted from Node's WOFF files by
 * tools/node/gen/fonts.js; SIL Open Font License beside them). Never read from outside the war.
 */
@Component
public class CertificateFonts {

    public static final String DEFAULT = "poppins-600";

    /** key to the label the editor shows, in Node's order. */
    private static final Map<String, String> LABELS = new LinkedHashMap<>();

    static {
        LABELS.put("poppins-400", "Poppins Regular");
        LABELS.put("poppins-500", "Poppins Medium");
        LABELS.put("poppins-600", "Poppins SemiBold");
        LABELS.put("poppins-700", "Poppins Bold");
        LABELS.put("noto-400", "Noto Sans Regular");
        LABELS.put("noto-700", "Noto Sans Bold");
    }

    private final Map<String, byte[]> cache = new ConcurrentHashMap<>();

    /** {@code FONT_LABELS}. */
    public Map<String, String> labels() {
        return LABELS;
    }

    public boolean known(String key) {
        return LABELS.containsKey(key);
    }

    /** The font for a key; an unknown one is the default (Node's {@code FONT_FILES[key] ? key : DEFAULT_FONT}). */
    public String keyOrDefault(String key) {
        return LABELS.containsKey(key) ? key : DEFAULT;
    }

    /** The TrueType file of a key (or of the default font). */
    public byte[] bytes(String key) {
        return cache.computeIfAbsent(keyOrDefault(key), k -> {
            try (InputStream in = CertificateFonts.class.getResourceAsStream("/certificates/fonts/" + k + ".ttf")) {
                if (in == null) {
                    throw new IllegalStateException("font " + k + " is not in the war");
                }
                return in.readAllBytes();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        });
    }
}
