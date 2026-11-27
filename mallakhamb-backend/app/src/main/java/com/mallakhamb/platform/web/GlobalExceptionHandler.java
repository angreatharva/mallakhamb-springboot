package com.mallakhamb.platform.web;

import com.mallakhamb.platform.error.ApiException;
import com.mallakhamb.platform.error.ErrorCode;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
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
        return body(e.code(), e.status(), e.getMessage(), e.details(), request);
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

    /** Anything else is a programmer error: 500, and Node's production text (never the exception's message). */
    @ExceptionHandler(Exception.class)
    ResponseEntity<ErrorBody> unexpected(Exception e, HttpServletRequest request) {
        log.atError().setCause(e).log("unexpected error");
        return body(ErrorCode.INTERNAL_SERVER_ERROR, 500, ErrorBody.INTERNAL_MESSAGE, Map.of(), request);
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
