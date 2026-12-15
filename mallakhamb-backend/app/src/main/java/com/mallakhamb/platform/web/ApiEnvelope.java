package com.mallakhamb.platform.web;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import org.jspecify.annotations.Nullable;

/**
 * Node's success body: {@code { success: true, data }}, or {@code { success: true, data, message }} when the handler
 * adds a message (in that order, as Node's controllers write it). {@code data} is always present, {@code null}
 * included; {@code message} only when there is one.
 */
@JsonPropertyOrder({"success", "data", "message"})
public record ApiEnvelope<T>(
        boolean success,
        @Nullable T data,
        @JsonInclude(JsonInclude.Include.NON_NULL) @Nullable String message) {

    public static <T> ApiEnvelope<T> ok(@Nullable T data) {
        return new ApiEnvelope<>(true, data, null);
    }

    public static <T> ApiEnvelope<T> ok(@Nullable T data, @Nullable String message) {
        return new ApiEnvelope<>(true, data, message);
    }
}
