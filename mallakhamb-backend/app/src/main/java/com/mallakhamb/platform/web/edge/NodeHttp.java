package com.mallakhamb.platform.web.edge;

import jakarta.servlet.http.HttpServletResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * Small Node libraries the edge layers lean on, ported as they are: {@code vary} 1.1.2, {@code negotiator} 0.6.4
 * (encodings and media types), {@code encodeurl} 2.0 and {@code escape-html}.
 */
final class NodeHttp {

    private static final char REPLACEMENT = (char) 0xFFFD;

    private NodeHttp() {}

    // ---- vary ---------------------------------------------------------------------------------------------------

    /** {@code vary(res, field)}: appends the field to Vary unless it is there (any case) or Vary is {@code *}. */
    static void vary(HttpServletResponse res, String field) {
        String header = res.getHeader("Vary");
        String value = varyAppend(header == null ? "" : header, field);
        if (!value.isEmpty()) {
            res.setHeader("Vary", value);
        }
    }

    static String varyAppend(String header, String field) {
        List<String> fields = parseList(field);
        if (header.equals("*")) {
            return header;
        }
        List<String> vals = parseList(header.toLowerCase(Locale.ROOT));
        if (fields.contains("*") || vals.contains("*")) {
            return "*";
        }
        String val = header;
        for (String f : fields) {
            String fld = f.toLowerCase(Locale.ROOT);
            if (!vals.contains(fld)) {
                vals.add(fld);
                val = val.isEmpty() ? f : val + ", " + f;
            }
        }
        return val;
    }

    /** vary's {@code parse}: split on commas, spaces trimmed. */
    private static List<String> parseList(String header) {
        List<String> list = new ArrayList<>();
        int start = 0;
        int end = 0;
        for (int i = 0; i < header.length(); i++) {
            switch (header.charAt(i)) {
                case ' ' -> {
                    if (start == end) {
                        start = end = i + 1;
                    }
                }
                case ',' -> {
                    list.add(header.substring(start, end));
                    start = end = i + 1;
                }
                default -> end = i + 1;
            }
        }
        list.add(header.substring(start, end));
        return list;
    }

    // ---- negotiator: encodings --------------------------------------------------------------------------------

    private record Spec(String value, double q, int i, int o, int s) {}

    private static final Pattern SIMPLE_ENCODING = Pattern.compile("^\\s*([^\\s;]+)\\s*(?:;(.*))?$");

    /** {@code new Negotiator(req).encoding(provided, preferred)}: the first, or null. */
    static @Nullable String encoding(@Nullable String acceptEncoding, List<String> provided, List<String> preferred) {
        List<Spec> accepts = new ArrayList<>();
        boolean hasIdentity = false;
        double minQuality = 1;
        String[] parts = (acceptEncoding == null ? "" : acceptEncoding).split(",", -1);
        for (int i = 0; i < parts.length; i++) {
            Matcher m = SIMPLE_ENCODING.matcher(parts[i].strip());
            if (!m.matches()) {
                continue;
            }
            double q = 1;
            if (m.group(2) != null) {
                for (String p : m.group(2).split(";", -1)) {
                    String[] kv = p.strip().split("=", -1);
                    if (kv[0].equals("q")) {
                        q = parseFloat(kv.length > 1 ? kv[1] : "");
                        break;
                    }
                }
            }
            Spec spec = new Spec(m.group(1), q, i, 0, 0);
            accepts.add(spec);
            hasIdentity = hasIdentity || specifyEncoding("identity", spec, 0) != null;
            minQuality = Math.min(minQuality, q == 0 || Double.isNaN(q) ? 1 : q);
        }
        if (!hasIdentity) {
            accepts.add(new Spec("identity", minQuality, parts.length, 0, 0));
        }
        List<Spec> priorities = new ArrayList<>();
        for (int index = 0; index < provided.size(); index++) {
            Spec best = new Spec(provided.get(index), 0, 0, -1, 0);
            for (Spec a : accepts) {
                Spec spec = specifyEncoding(provided.get(index), a, index);
                if (spec != null && compareDesc(best, spec) < 0) {
                    best = spec;
                }
            }
            priorities.add(best);
        }
        Comparator<Spec> comparator = (a, b) -> {
            if (a.q != b.q) {
                return Double.compare(b.q, a.q);
            }
            int ap = preferred.indexOf(a.value);
            int bp = preferred.indexOf(b.value);
            if (ap == -1 && bp == -1) {
                return b.s != a.s ? b.s - a.s : a.o != b.o ? a.o - b.o : a.i - b.i;
            }
            if (ap != -1 && bp != -1) {
                return ap - bp;
            }
            return ap == -1 ? 1 : -1;
        };
        return priorities.stream()
                .filter(p -> p.q > 0)
                .sorted(comparator)
                .map(Spec::value)
                .findFirst()
                .orElse(null);
    }

    /** {@code priority.s - spec.s || priority.q - spec.q || priority.o - spec.o}. */
    private static double compareDesc(Spec priority, Spec spec) {
        if (priority.s != spec.s) {
            return priority.s - spec.s;
        }
        if (priority.q != spec.q) {
            return priority.q - spec.q;
        }
        return priority.o - spec.o;
    }

    private static @Nullable Spec specifyEncoding(String encoding, Spec spec, int index) {
        int s = 0;
        if (spec.value.toLowerCase(Locale.ROOT).equals(encoding.toLowerCase(Locale.ROOT))) {
            s |= 1;
        } else if (!spec.value.equals("*")) {
            return null;
        }
        return new Spec(encoding, spec.q, index, spec.i, s);
    }

    /** JS {@code parseFloat}: the longest numeric prefix, else NaN. */
    static double parseFloat(String s) {
        Matcher m = Pattern.compile("^\\s*([+-]?(?:Infinity|\\d+\\.?\\d*(?:[eE][+-]?\\d+)?|\\.\\d+(?:[eE][+-]?\\d+)?))")
                .matcher(s);
        if (!m.find()) {
            return Double.NaN;
        }
        String n = m.group(1);
        return n.endsWith("Infinity")
                ? (n.startsWith("-") ? Double.NEGATIVE_INFINITY : Double.POSITIVE_INFINITY)
                : Double.parseDouble(n);
    }

    // ---- negotiator: media types (req.accepts) ------------------------------------------------------------------

    private record Media(String type, String subtype, java.util.Map<String, String> params, double q, int i) {}

    private static final Pattern SIMPLE_MEDIA = Pattern.compile("^\\s*([^\\s/;]+)/([^;\\s]+)\\s*(?:;(.*))?$");

    private static @Nullable Media parseMedia(String str, int i) {
        Matcher m = SIMPLE_MEDIA.matcher(str);
        if (!m.matches()) {
            return null;
        }
        java.util.Map<String, String> params = new java.util.HashMap<>();
        double q = 1;
        if (m.group(3) != null) {
            for (String kvp : splitQuoted(m.group(3), ';')) {
                int eq = kvp.indexOf('=');
                // splitKeyValuePair: neither side trimmed ("q =0.5" is not a quality)
                String key = (eq == -1 ? kvp : kvp.substring(0, eq)).toLowerCase(Locale.ROOT);
                String val = eq == -1 ? null : kvp.substring(eq + 1);
                String value = val != null && val.length() >= 2 && val.startsWith("\"") && val.endsWith("\"")
                        ? val.substring(1, val.length() - 1)
                        : val;
                if (key.equals("q")) {
                    q = parseFloat(value == null ? "" : value);
                    break;
                }
                params.put(key, value == null ? "" : value);
            }
        }
        return new Media(m.group(1), m.group(2), params, q, i);
    }

    /** negotiator's {@code splitMediaTypes} / {@code splitParameters}: split, rejoining pieces inside quotes. */
    private static List<String> splitQuoted(String s, char sep) {
        String[] raw = s.split(Pattern.quote(String.valueOf(sep)), -1);
        List<String> out = new ArrayList<>();
        out.add(raw[0]);
        for (int i = 1; i < raw.length; i++) {
            String last = out.getLast();
            if (last.chars().filter(c -> c == '"').count() % 2 == 0) {
                out.add(raw[i]);
            } else {
                out.set(out.size() - 1, last + sep + raw[i]);
            }
        }
        List<String> trimmed = new ArrayList<>();
        for (String p : out) {
            trimmed.add(p.strip());
        }
        return trimmed;
    }

    /**
     * {@code req.accepts(types)} for MIME types given in order: the first acceptable, or null; with no Accept
     * header, the first.
     */
    static @Nullable String accepts(@Nullable String accept, List<String> provided) {
        if (accept == null) {
            return provided.getFirst();
        }
        List<Media> accepts = new ArrayList<>();
        List<String> parts = splitQuoted(accept, ',');
        for (int i = 0; i < parts.size(); i++) {
            Media m = parseMedia(parts.get(i).strip(), i);
            if (m != null) {
                accepts.add(m);
            }
        }
        record Priority(int index, int o, double q, int s) {}
        List<Priority> priorities = new ArrayList<>();
        for (int index = 0; index < provided.size(); index++) {
            Media p = java.util.Objects.requireNonNull(parseMedia(provided.get(index), 0));
            Priority best = new Priority(index, -1, 0, 0);
            for (Media spec : accepts) {
                int s = 0;
                if (spec.type.equalsIgnoreCase(p.type)) {
                    s |= 4;
                } else if (!spec.type.equals("*")) {
                    continue;
                }
                if (spec.subtype.equalsIgnoreCase(p.subtype)) {
                    s |= 2;
                } else if (!spec.subtype.equals("*")) {
                    continue;
                }
                if (!spec.params.isEmpty()) {
                    boolean all = spec.params.entrySet().stream()
                            .allMatch(e -> e.getValue().equals("*")
                                    || e.getValue().equalsIgnoreCase(p.params.getOrDefault(e.getKey(), "")));
                    if (!all) {
                        continue;
                    }
                    s |= 1;
                }
                Priority candidate = new Priority(index, spec.i, spec.q, s);
                double cmp = best.s != candidate.s
                        ? best.s - candidate.s
                        : best.q != candidate.q ? best.q - candidate.q : best.o - candidate.o;
                if (cmp < 0) {
                    best = candidate;
                }
            }
            priorities.add(best);
        }
        return priorities.stream()
                .filter(p -> p.q > 0)
                .sorted((a, b) -> a.q != b.q
                        ? Double.compare(b.q, a.q)
                        : a.s != b.s ? b.s - a.s : a.o != b.o ? a.o - b.o : a.index - b.index)
                .map(p -> provided.get(p.index))
                .findFirst()
                .orElse(null);
    }

    // ---- encodeurl, escape-html ---------------------------------------------------------------------------------

    private static final Pattern ENCODE_CHARS = Pattern.compile(
            "(?:[^\\x21\\x23-\\x3B\\x3D\\x3F-\\x5F\\x61-\\x7A\\x7C\\x7E]|%(?:[^0-9A-Fa-f]|[0-9A-Fa-f][^0-9A-Fa-f]|$))+");

    /** {@code encodeUrl(url)}: unpaired surrogates become U+FFFD, then each run of unsafe characters is encodeURI'd. */
    static String encodeUrl(String url) {
        StringBuilder fixed = new StringBuilder(url.length());
        for (int i = 0; i < url.length(); i++) {
            char c = url.charAt(i);
            if (Character.isHighSurrogate(c) && i + 1 < url.length() && Character.isLowSurrogate(url.charAt(i + 1))) {
                fixed.append(c).append(url.charAt(++i));
            } else if (Character.isSurrogate(c)) {
                fixed.append(REPLACEMENT);
            } else {
                fixed.append(c);
            }
        }
        Matcher m = ENCODE_CHARS.matcher(fixed);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            m.appendReplacement(out, Matcher.quoteReplacement(encodeUri(m.group())));
        }
        m.appendTail(out);
        return out.toString();
    }

    /** {@code encodeURI}: everything but its reserved and unreserved set, as UTF-8 percent-escapes (upper case). */
    private static String encodeUri(String s) {
        String keep = "-_.!~*'();/?:@&=+$,#";
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            i += Character.charCount(cp);
            if (cp < 0x80 && (Character.isLetterOrDigit(cp) || keep.indexOf(cp) >= 0)) {
                out.append((char) cp);
            } else {
                for (byte b : new String(Character.toChars(cp)).getBytes(StandardCharsets.UTF_8)) {
                    out.append('%').append(String.format("%02X", b & 0xFF));
                }
            }
        }
        return out.toString();
    }

    /** {@code escapeHtml}. */
    static String escapeHtml(String s) {
        StringBuilder out = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> out.append("&quot;");
                case '&' -> out.append("&amp;");
                case '\'' -> out.append("&#39;");
                case '<' -> out.append("&lt;");
                case '>' -> out.append("&gt;");
                default -> out.append(c);
            }
        }
        return out.toString();
    }
}
