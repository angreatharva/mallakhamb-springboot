package com.mallakhamb.platform.web;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import com.mallakhamb.platform.error.ErrorCode;
import java.util.Map;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * The body of Node's central error handler (middleware/error.middleware.js {@code formatErrorResponse}):
 * {@code { success: false, error: { message, code, correlationId, details? } }}.
 *
 * <p>Development-only fields ({@code error.stack}, {@code name}, {@code type}) are not produced: there is no Node
 * stack to copy (finding F36, decision K45). Production rules are applied always: a status of 500 or more hides the
 * message and drops {@code details}, and every message passes Node's {@code sanitizeErrorMessage}.
 */
@JsonPropertyOrder({"success", "error"})
public record ErrorBody(boolean success, Failure error) {

    /** Node's text for any 5xx in production. */
    static final String INTERNAL_MESSAGE = "An internal server error occurred";

    @JsonPropertyOrder({"message", "code", "correlationId", "details"})
    public record Failure(
            String message,
            Object code,
            String correlationId,

            @JsonInclude(JsonInclude.Include.NON_NULL) @Nullable Object details) {}

    /** Node's {@code formatErrorResponse(err, false, correlationId, statusCode)}. */
    public static ErrorBody of(
            ErrorCode code, int status, String message, Map<String, Object> details, String correlationId) {
        return of(code.wire(), status, message, details, correlationId);
    }

    /**
     * The same for an error whose {@code err.code} is not one of Node's own (zlib's {@code Z_DATA_ERROR} from the body
     * parser, for one, or a MongoDB server error's number); Node writes whatever {@code err.code} holds.
     */
    public static ErrorBody of(Object code, int status, String message, Object details, String correlationId) {
        boolean internal = status >= 500;
        String text = sanitize(internal ? INTERNAL_MESSAGE : message);
        // err.details && Object.keys(err.details).length > 0: a map with keys, or a non-empty string
        boolean empty = details instanceof Map<?, ?> m
                ? m.isEmpty()
                : String.valueOf(details).isEmpty();
        Object shown = internal || empty ? null : details;
        return new ErrorBody(false, new Failure(text, code, correlationId, shown));
    }

    private static final Pattern FILE_PATH = Pattern.compile("/[^\\s]+\\.(js|ts|json)", Pattern.CASE_INSENSITIVE);
    private static final Pattern EMAIL = Pattern.compile("[\\w.-]+@[\\w.-]+\\.\\w+", Pattern.CASE_INSENSITIVE);
    private static final Pattern TOKEN = Pattern.compile("\\b[a-f0-9]{32,}\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern IP = Pattern.compile("\\b\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}\\b");

    /** Node's {@code sanitizeErrorMessage}, in its order (ASCII {@code \w} and {@code \b}, as in JS). */
    static String sanitize(String message) {
        String out = FILE_PATH.matcher(message).replaceAll("[FILE_PATH]");
        out = EMAIL.matcher(out).replaceAll("[EMAIL]");
        out = TOKEN.matcher(out).replaceAll("[TOKEN]");
        return IP.matcher(out).replaceAll("[IP]");
    }
}
