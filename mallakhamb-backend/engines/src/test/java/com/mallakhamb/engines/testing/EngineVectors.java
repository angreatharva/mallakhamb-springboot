package com.mallakhamb.engines.testing;

import static org.assertj.core.api.Assertions.assertThat;

import com.mallakhamb.engines.js.Js;
import com.mallakhamb.engines.js.JsValidationError;
import com.mallakhamb.kernel.number.JsNumber;
import com.mallakhamb.kernel.time.JsDate;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Golden vectors for the engines ({@code golden/<edition>/<engine>/<op>.jsonl}, tools/node/golden/codec.js): the
 * arguments decoded into JS values ({@link Js}), the operation run, and its result compared with Node's as JSON text
 * (numbers rendered as JS renders them, so equal text is an equal JS value). A thrown error must have Node's type and
 * message.
 */
public final class EngineVectors {

    public static final String EDITION = "cop-2022-11";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private EngineVectors() {}

    /** One vector: its line, decoded arguments, and Node's result or error. */
    public record Case(
            int line,
            String raw,
            List<@Nullable Object> args,
            @Nullable Object out,
            @Nullable String throwsType,
            @Nullable String throwsMessage) {
        public @Nullable Object arg(int i) {
            return i < args.size() ? args.get(i) : Js.UNDEFINED;
        }
    }

    public static List<Case> read(String engine, String op) {
        Path file = Path.of(System.getProperty("golden.dir", "../golden"), EDITION, engine, op + ".jsonl");
        try {
            List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
            List<Case> out = new ArrayList<>();
            for (int i = 0; i < lines.size(); i++) {
                if (lines.get(i).isBlank()) {
                    continue;
                }
                JsonNode node = JSON.readTree(lines.get(i));
                List<@Nullable Object> args = new ArrayList<>();
                node.get("args").forEach(a -> args.add(decode(a)));
                JsonNode t = node.get("throws");
                out.add(new Case(
                        i + 1,
                        lines.get(i),
                        args,
                        node.has("out") ? decode(node.get("out")) : Js.UNDEFINED,
                        t == null ? null : t.get("type").asString(),
                        t == null ? null : t.get("message").asString()));
            }
            return out;
        } catch (IOException e) {
            throw new IllegalStateException(
                    "golden vectors missing: " + file + " (npm run golden:gen in tools/node)", e);
        }
    }

    /** A codec value as a JS value. */
    public static @Nullable Object decode(@Nullable JsonNode n) {
        if (n == null || n.isNull()) {
            return null;
        }
        if (n.isObject()) {
            if (n.size() == 1 && n.has("$n")) {
                return switch (n.get("$n").asString()) {
                    case "-0" -> -0.0;
                    case "NaN" -> Double.NaN;
                    case "Infinity" -> Double.POSITIVE_INFINITY;
                    case "-Infinity" -> Double.NEGATIVE_INFINITY;
                    default -> throw new IllegalArgumentException(n.toString());
                };
            }
            if (n.size() == 1 && n.has("$u")) {
                return Js.UNDEFINED;
            }
            if (n.size() == 1 && n.has("$d")) {
                JsonNode d = n.get("$d");
                return new Js.JsDateValue(d.isNull() ? Double.NaN : JsDate.parse(d.asString(), Js.LOCAL_ZONE));
            }
            if (n.size() == 1 && n.has("$set")) {
                List<@Nullable Object> values = new ArrayList<>();
                n.get("$set").forEach(e -> values.add(decode(e)));
                return new Js.JsSetValue(values);
            }
            Map<String, @Nullable Object> m = new LinkedHashMap<>();
            n.properties().forEach(e -> m.put(e.getKey(), decode(e.getValue())));
            return m;
        }
        if (n.isArray()) {
            List<@Nullable Object> l = new ArrayList<>();
            n.forEach(e -> l.add(decode(e)));
            return l;
        }
        if (n.isNumber()) {
            return n.doubleValue();
        }
        if (n.isBoolean()) {
            return n.booleanValue();
        }
        return n.asString();
    }

    /** A JS value as the codec (and JSON.stringify) writes it. */
    public static String encode(@Nullable Object v) {
        StringBuilder out = new StringBuilder();
        encode(v, out);
        return out.toString();
    }

    private static void encode(@Nullable Object v, StringBuilder out) {
        if (v == null) {
            out.append("null");
        } else if (v == Js.UNDEFINED) {
            out.append("{\"$u\":1}");
        } else if (v instanceof Boolean b) {
            out.append(b);
        } else if (v instanceof Number num) {
            double d = num.doubleValue();
            if (d == 0 && 1 / d < 0) {
                out.append("{\"$n\":\"-0\"}");
            } else if (!Double.isFinite(d)) {
                out.append("{\"$n\":\"").append(JsNumber.toString(d)).append("\"}");
            } else {
                out.append(JsNumber.toJson(d));
            }
        } else if (v instanceof String s) {
            out.append(JSON.writeValueAsString(s));
        } else if (v instanceof Js.JsSetValue set) {
            out.append("{\"$set\":");
            encode(set.values(), out);
            out.append('}');
        } else if (v instanceof Js.JsDateValue d) {
            out.append("{\"$d\":")
                    .append(d.isValid() ? "\"" + JsDate.toJson((long) d.time()) + "\"" : "null")
                    .append('}');
        } else if (v instanceof List<?> l) {
            out.append('[');
            for (int i = 0; i < l.size(); i++) {
                if (i > 0) {
                    out.append(',');
                }
                encode(l.get(i), out);
            }
            out.append(']');
        } else if (v instanceof Map<?, ?> m) {
            out.append('{');
            boolean first = true;
            for (Map.Entry<?, ?> e : m.entrySet()) {
                if (e.getValue() == Js.UNDEFINED) {
                    continue; // JSON.stringify (and the codec) leave an undefined property out
                }
                if (!first) {
                    out.append(',');
                }
                first = false;
                out.append(JSON.writeValueAsString(String.valueOf(e.getKey()))).append(':');
                encode(e.getValue(), out);
            }
            out.append('}');
        } else {
            throw new IllegalArgumentException("not a JS value: " + v.getClass());
        }
    }

    /**
     * Runs {@code op} on every vector of {@code engine/opName}; the first 5 differences are reported with their line.
     * Returns the number of vectors checked.
     */
    public static int check(String engine, String opName, Function<Case, @Nullable Object> op) {
        Path file = Path.of(System.getProperty("golden.dir", "../golden"), EDITION, engine, opName + ".jsonl");
        List<String> failures = new ArrayList<>();
        int[] count = {0, 0}; // cases, line number
        try (java.io.BufferedReader in = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            String line;
            while ((line = in.readLine()) != null) {
                count[1]++;
                if (line.isBlank()) {
                    continue;
                }
                count[0]++;
                Case c = parse(count[1], line);
                String want;
                String got;
                if (c.throwsType() != null) {
                    want = c.throwsType() + ": " + c.throwsMessage();
                    try {
                        got = "returned " + encode(op.apply(c));
                    } catch (JsValidationError e) {
                        got = "ValidationError: " + e.getMessage();
                    } catch (com.mallakhamb.engines.js.JsTypeError e) {
                        got = "TypeError: " + e.getMessage();
                    } catch (com.mallakhamb.engines.js.JsError e) {
                        got = "Error: " + e.getMessage();
                    } catch (RuntimeException e) {
                        got = e.getClass().getSimpleName() + ": " + e.getMessage();
                    }
                } else {
                    want = encode(c.out());
                    try {
                        got = encode(op.apply(c));
                    } catch (RuntimeException e) {
                        got = "threw " + e;
                    }
                }
                if (!want.equals(got)) {
                    failures.add(
                            failures.size() < 5
                                    ? "line " + c.line() + " " + c.raw() + "\n    want " + want + "\n    got  " + got
                                    : "...");
                }
            }
        } catch (IOException e) {
            throw new IllegalStateException(
                    "golden vectors missing: " + file + " (npm run golden:gen in tools/node)", e);
        }
        assertThat(failures)
                .as(engine + "/" + opName + ": " + failures.size() + " of " + count[0] + " differ\n"
                        + String.join("\n", failures.subList(0, Math.min(6, failures.size()))))
                .isEmpty();
        return count[0];
    }

    private static Case parse(int lineNo, String line) {
        JsonNode node = JSON.readTree(line);
        List<@Nullable Object> args = new ArrayList<>();
        node.get("args").forEach(a -> args.add(decode(a)));
        JsonNode t = node.get("throws");
        return new Case(
                lineNo,
                line,
                args,
                node.has("out") ? decode(node.get("out")) : Js.UNDEFINED,
                t == null ? null : t.get("type").asString(),
                t == null ? null : t.get("message").asString());
    }
}
