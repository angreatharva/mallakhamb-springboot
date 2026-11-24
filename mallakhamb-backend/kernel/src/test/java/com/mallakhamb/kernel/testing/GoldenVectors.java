package com.mallakhamb.kernel.testing;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Reads golden vectors ({@code golden/<edition>/<engine>/<op>.jsonl}) and decodes the codec's markers
 * (tools/node/golden/codec.js): {@code {"$n": "-0" | "NaN" | "Infinity" | "-Infinity"}}, {@code {"$u": 1}}.
 */
public final class GoldenVectors {

    public static final String EDITION = "cop-2022-11";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private GoldenVectors() {}

    /** One vector: the operation, its arguments, and either its output or what it threw. */
    public record Case(int line, JsonNode args, JsonNode out, JsonNode throwsError) {

        public JsonNode arg(int i) {
            return args.get(i);
        }

        @Override
        public String toString() {
            return "line " + line + ": " + args;
        }
    }

    public static List<Case> read(String engine, String op) {
        Path file = Path.of(System.getProperty("golden.dir", "../golden"), EDITION, engine, op + ".jsonl");
        try {
            List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
            return java.util.stream.IntStream.range(0, lines.size())
                    .filter(i -> !lines.get(i).isBlank())
                    .mapToObj(i -> {
                        JsonNode node = JSON.readTree(lines.get(i));
                        return new Case(i + 1, node.get("args"), node.get("out"), node.get("throws"));
                    })
                    .toList();
        } catch (IOException e) {
            throw new IllegalStateException(
                    "golden vectors missing: " + file + " (npm run golden:gen in tools/node)", e);
        }
    }

    /** A number as the codec wrote it: a JSON number, or a {@code $n} marker for -0, NaN and the infinities. */
    public static double number(JsonNode node) {
        if (node.isObject() && node.has("$n")) {
            return switch (node.get("$n").asString()) {
                case "-0" -> -0.0;
                case "NaN" -> Double.NaN;
                case "Infinity" -> Double.POSITIVE_INFINITY;
                case "-Infinity" -> Double.NEGATIVE_INFINITY;
                default -> throw new IllegalArgumentException("unknown $n marker " + node);
            };
        }
        if (!node.isNumber()) {
            throw new IllegalArgumentException("not a number: " + node);
        }
        return node.doubleValue();
    }

    /** True if the codec marked this as {@code undefined}. */
    public static boolean isUndefined(JsonNode node) {
        return node == null || (node.isObject() && node.has("$u"));
    }
}
