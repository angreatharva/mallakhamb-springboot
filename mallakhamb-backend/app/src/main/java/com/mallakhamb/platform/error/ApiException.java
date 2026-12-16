package com.mallakhamb.platform.error;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * An expected failure with a wire code: Node's {@code BaseError} (errors/base.error.js). The HTTP status comes from
 * the {@link ErrorCode}; the message is Node's text, from {@link MessageTexts}. {@code details}, when present, is sent
 * as {@code error.details} (insertion order kept). Only {@code GlobalExceptionHandler} turns one into a response.
 *
 * <p>Throw a subclass ({@link ValidationException}, {@link NotFoundException}, ...) so the kind of failure is
 * readable at the throw site.
 */
public class ApiException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final ErrorCode code;
    private final transient Map<String, Object> details;

    public ApiException(ErrorCode code, MessageKey key, Object... args) {
        this(code, MessageTexts.format(key, args), Map.of());
    }

    /**
     * A message that is not a catalogue text: one the platform builds from the request (Node's {@code Route not
     * found: GET /x}), or a value Node passes through as it is.
     */
    protected ApiException(ErrorCode code, String message, Map<String, ?> details) {
        super(message, null, false, false);
        this.code = code;
        this.details = Collections.unmodifiableMap(new LinkedHashMap<>(details));
    }

    /**
     * An error whose text is not a catalogue entry: built by Node at the throw site or by its error handler (a
     * Mongoose ValidationError's {@code err.message}).
     */
    public static ApiException of(ErrorCode code, String message, Map<String, ?> details) {
        return new ApiException(code, message, details);
    }

    public ErrorCode code() {
        return code;
    }

    public int status() {
        return code.status();
    }

    /**
     * An error whose {@code details} is a string, as Node sends it ({@code new ValidationError(message, 'field')}: a
     * non-empty string has keys, so Node writes {@code "details": "field"}).
     */
    public static ApiException withDetailText(ErrorCode code, String message, String detail) {
        return new DetailText(code, message, detail);
    }

    /**
     * An error whose {@code details} has keys but writes as {@code {}}: Node's {@code { reason: undefined }}, which
     * passes the handler's keys check and JSON.stringify then drops.
     */
    public static ApiException withUndefinedDetails(ErrorCode code, String message) {
        return new DetailText(code, message, tools.jackson.databind.node.JsonNodeFactory.instance.objectNode());
    }

    /** What Node writes as {@code error.details}: the map, or the string {@link #withDetailText} gave. */
    public Object wireDetails() {
        return details;
    }

    private static final class DetailText extends ApiException {
        private static final long serialVersionUID = 1L;
        private final transient Object detail;

        DetailText(ErrorCode code, String message, Object detail) {
            super(code, message, Map.of());
            this.detail = detail;
        }

        @Override
        public Object wireDetails() {
            return detail;
        }
    }

    /** Node's {@code err.details}; empty when it has none (Node then sends no {@code details}). */
    public Map<String, Object> details() {
        return details;
    }

    /** A copy of this error with {@code details} added (Node's {@code new ValidationError(message, details)}). */
    public ApiException withDetails(Map<String, ?> more) {
        Map<String, Object> merged = new LinkedHashMap<>(details);
        merged.putAll(more);
        return new ApiException(code, getMessage(), merged);
    }

    @Override
    public String getMessage() {
        String message = super.getMessage();
        return message == null ? "" : message;
    }

    /** Never null: an {@code ApiException} always carries Node's text. */
    @Override
    public @Nullable String getLocalizedMessage() {
        return getMessage();
    }
}
