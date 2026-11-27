package com.mallakhamb.platform.config;

import com.mallakhamb.kernel.number.JsNumber;
import com.mallakhamb.kernel.text.JsString;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * Environment variables read with exactly Node's rules (Server/src/config/config-manager.js getString,
 * getNumber, getBoolean, getArray, getRequired), so a deployment's settings mean the same on both stacks. Spring's
 * relaxed binding is not used for these: it parses numbers and booleans differently.
 */
public final class NodeEnv {

    private final Map<String, String> env;

    public NodeEnv(Map<String, String> env) {
        this.env = Map.copyOf(Objects.requireNonNull(env, "env"));
    }

    /** The process environment. */
    public static NodeEnv system() {
        return new NodeEnv(System.getenv());
    }

    private @Nullable String raw(String key) {
        String value = env.get(key);
        return value == null || value.isEmpty() ? null : value;
    }

    /** {@code this.env}: NODE_ENV, or {@code development} when unset or empty. */
    public String nodeEnv() {
        String value = raw("NODE_ENV");
        return value == null ? "development" : value;
    }

    /** Unset or empty: the default. */
    public String getString(String key, String defaultValue) {
        String value = raw(key);
        return value == null ? defaultValue : value;
    }

    /** {@code parseInt(value, 10)}, so {@code "12abc"} is 12; not a number: the default. */
    public int getNumber(String key, int defaultValue) {
        String value = raw(key);
        if (value == null) {
            return defaultValue;
        }
        double parsed = JsNumber.parseInt10(value);
        if (Double.isNaN(parsed)) {
            return defaultValue;
        }
        if (parsed < Integer.MIN_VALUE || parsed > Integer.MAX_VALUE) {
            throw new IllegalStateException(key + " is out of range: " + value);
        }
        return (int) parsed;
    }

    /** True only for {@code true} (any case) or {@code 1}; any other set value is false. */
    public boolean getBoolean(String key, boolean defaultValue) {
        String value = raw(key);
        return value == null ? defaultValue : value.toLowerCase(Locale.ROOT).equals("true") || value.equals("1");
    }

    /** Comma-separated, each item JS-trimmed, empty items dropped. */
    public List<String> getArray(String key, List<String> defaultValue) {
        String value = raw(key);
        if (value == null) {
            return defaultValue;
        }
        return Arrays.stream(value.split(",", -1))
                .map(JsString::trim)
                .filter(item -> !item.isEmpty())
                .toList();
    }

    /** Unset or empty: refuse to start, with Node's message. */
    public String getRequired(String key) {
        String value = raw(key);
        if (value == null) {
            throw new IllegalStateException("Required environment variable " + key + " is not set");
        }
        return value;
    }
}
