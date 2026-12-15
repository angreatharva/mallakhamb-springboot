package com.mallakhamb.platform.web;

import com.mallakhamb.platform.error.ErrorCode;
import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.springframework.boot.webmvc.error.ErrorController;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The servlet container's error page (a failure outside Spring MVC, in a filter for instance), in Node's envelope
 * instead of Spring Boot's {@code {timestamp, status, error, path}}.
 */
@RestController
public class NodeErrorController implements ErrorController {

    @RequestMapping("${server.error.path:/error}")
    ResponseEntity<ErrorBody> error(HttpServletRequest request) {
        Object status = request.getAttribute(RequestDispatcher.ERROR_STATUS_CODE);
        if (status instanceof Integer s && s == 404) {
            return GlobalExceptionHandler.routeNotFound(request);
        }
        return GlobalExceptionHandler.body(
                ErrorCode.INTERNAL_SERVER_ERROR, 500, ErrorBody.INTERNAL_MESSAGE, Map.of(), request);
    }
}
