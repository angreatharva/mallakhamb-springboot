package com.mallakhamb.platform.web;

import com.mallakhamb.platform.error.ApiException;
import com.mallakhamb.platform.error.ErrorCode;
import com.mongodb.MongoBulkWriteException;
import com.mongodb.MongoServerException;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/**
 * The only place an exception becomes a response (engineering standards: error-handling), as Node's
 * {@code errorHandler} and {@code notFoundHandler} do it (middleware/error.middleware.js).
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(ApiException.class)
    ResponseEntity<ErrorBody> api(ApiException e, HttpServletRequest request) {
        if (e.status() >= 500) {
            log.atError().setCause(e).addKeyValue("code", e.code().wire()).log("request failed");
        } else {
            log.atWarn().addKeyValue("code", e.code().wire()).log(e.getMessage());
        }
        return ResponseEntity.status(e.status())
                .body(ErrorBody.of(
                        e.code().wire(), e.status(), e.getMessage(), e.wireDetails(), CorrelationIdFilter.of(request)));
    }

    /**
     * A Mongoose ValidationError: 400 VALIDATION_ERROR with its own message and each path's message as
     * {@code details} (errorHandler). Logged by code only: the message can quote the value, a password included.
     */
    @ExceptionHandler(com.mallakhamb.platform.mongo.MongooseCompat.ValidationFailed.class)
    ResponseEntity<ErrorBody> mongooseValidation(
            com.mallakhamb.platform.mongo.MongooseCompat.ValidationFailed e, HttpServletRequest request) {
        java.util.Map<String, Object> details = new java.util.LinkedHashMap<>();
        e.errors().forEach((path, error) -> details.put(path, error.message()));
        log.atWarn().addKeyValue("code", ErrorCode.VALIDATION_ERROR.wire()).log("schema validation failed");
        return body(
                ErrorCode.VALIDATION_ERROR,
                ErrorCode.VALIDATION_ERROR.status(),
                String.valueOf(e.getMessage()),
                details,
                request);
    }

    /**
     * No route: Node's {@code notFoundHandler}. Express answers an unknown method on a known path the same way (it
     * has no 405).
     */
    @ExceptionHandler({
        NoHandlerFoundException.class,
        NoResourceFoundException.class,
        HttpRequestMethodNotSupportedException.class
    })
    ResponseEntity<ErrorBody> notFound(HttpServletRequest request) {
        return routeNotFound(request);
    }

    /**
     * A unique index refused a write and nothing caught it: Node's {@code err.code === 11000} branch, 409
     * {@code DUPLICATE_ENTRY "<first key field> already exists"}. Node takes the field from the server's
     * {@code keyValue}; the Java driver keeps only the server message, whose {@code dup key: { ... }} lists the same
     * fields in the same (index) order.
     */
    public static Optional<String> duplicateKeyMessage(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            String serverMessage = null;
            if (t instanceof MongoServerException m && m.getCode() == DUPLICATE_KEY) {
                serverMessage = m.getMessage();
            } else if (t instanceof MongoBulkWriteException b) {
                serverMessage = b.getWriteErrors().stream()
                        .filter(w -> w.getCode() == DUPLICATE_KEY)
                        .map(w -> w.getMessage())
                        .findFirst()
                        .orElse(null);
            }
            if (serverMessage != null) {
                Matcher field = DUP_KEY_FIELD.matcher(serverMessage);
                return Optional.of(field.find() ? field.group(1) + " already exists" : "Duplicate entry");
            }
        }
        return Optional.empty();
    }

    private static final int DUPLICATE_KEY = 11000;
    private static final Pattern DUP_KEY_FIELD = Pattern.compile("dup key: \\{ ([^:\\s]+):");

    /** A route's raw body over its limit: body-parser's 413, which has no code (so {@code INTERNAL_SERVER_ERROR}). */
    @ExceptionHandler(com.mallakhamb.platform.web.body.RawBody.TooLarge.class)
    ResponseEntity<ErrorBody> tooLarge(
            com.mallakhamb.platform.web.body.RawBody.TooLarge e, HttpServletRequest request) {
        log.atWarn().addKeyValue("status", 413).log("request body refused");
        return body(ErrorCode.INTERNAL_SERVER_ERROR, 413, String.valueOf(e.getMessage()), Map.of(), request);
    }

    /** error.middleware.js's CastError branch: 400 INVALID_INPUT {@code Invalid <path>: <value>}. */
    @ExceptionHandler(com.mallakhamb.platform.mongo.MongooseCompat.CastFailed.class)
    ResponseEntity<ErrorBody> castFailed(
            com.mallakhamb.platform.mongo.MongooseCompat.CastFailed e, HttpServletRequest request) {
        log.atWarn().addKeyValue("code", ErrorCode.INVALID_INPUT.wire()).log("cast failed"); // the value is user input
        String message = "Invalid " + e.path() + ": " + com.mallakhamb.platform.json.JsValues.string(e.value());
        return body(ErrorCode.INVALID_INPUT, 400, message, Map.of(), request);
    }

    /** Anything else is a programmer error: 500, and Node's production text (never the exception's message). */
    @ExceptionHandler(Exception.class)
    ResponseEntity<ErrorBody> unexpected(Exception e, HttpServletRequest request) {
        Optional<String> duplicate = duplicateKeyMessage(e);
        if (duplicate.isPresent()) {
            log.atWarn()
                    .addKeyValue("code", ErrorCode.DUPLICATE_ENTRY.wire())
                    .addKeyValue("reason", duplicate.get())
                    .log("duplicate key"); // the server message holds the duplicated value: user data
            return body(ErrorCode.DUPLICATE_ENTRY, 409, duplicate.get(), Map.of(), request);
        }
        log.atError().setCause(e).log("unexpected error");
        // err.code || 'INTERNAL_SERVER_ERROR': a MongoDB server error carries its number
        Object code = e instanceof MongoServerException m && m.getCode() > 0
                ? m.getCode()
                : ErrorCode.INTERNAL_SERVER_ERROR.wire();
        return ResponseEntity.status(500)
                .body(ErrorBody.of(code, 500, ErrorBody.INTERNAL_MESSAGE, Map.of(), CorrelationIdFilter.of(request)));
    }

    static ResponseEntity<ErrorBody> routeNotFound(HttpServletRequest request) {
        String message = "Route not found: " + request.getMethod() + " " + CorrelationIdFilter.originalUrl(request);
        return body(ErrorCode.ROUTE_NOT_FOUND, 404, message, Map.of(), request);
    }

    static ResponseEntity<ErrorBody> body(
            ErrorCode code, int status, String message, Map<String, Object> details, HttpServletRequest request) {
        return ResponseEntity.status(status)
                .body(ErrorBody.of(code, status, message, details, CorrelationIdFilter.of(request)));
    }
}
