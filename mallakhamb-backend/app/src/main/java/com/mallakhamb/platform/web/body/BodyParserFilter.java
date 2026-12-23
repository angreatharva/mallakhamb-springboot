package com.mallakhamb.platform.web.body;

import com.mallakhamb.platform.json.JsJson;
import com.mallakhamb.platform.json.JsJsonHttpMessageConverter;
import com.mallakhamb.platform.web.CorrelationIdFilter;
import com.mallakhamb.platform.web.ErrorBody;
import com.mallakhamb.platform.web.FilterOrder;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * createApp's {@code express.json(...)} in the filter chain ({@link NodeBodyParser}): the parsed body is the request
 * attribute {@link #BODY} ({@code req.body}, {@code {}} when there is none) and {@link #RAW_BODY} ({@code
 * req.rawBody}). A refusal goes straight to Node's error handler, as {@code next(err)} does: the envelope with
 * {@code correlationId: "unknown"} and no {@code X-Correlation-ID}, because Node's correlation middleware comes after
 * the parser (F37).
 */
public class BodyParserFilter extends OncePerRequestFilter {

    /** Request attribute: {@code req.body}. */
    public static final String BODY = BodyParserFilter.class.getName() + ".body";
    /** Request attribute: {@code req.rawBody} (only when a JSON body was read). */
    public static final String RAW_BODY = BodyParserFilter.class.getName() + ".rawBody";

    private static final Logger log = LoggerFactory.getLogger(BodyParserFilter.class);

    /** {@code req.body}: the parsed body, or {@code {}}. */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> bodyOf(HttpServletRequest request) {
        return request.getAttribute(BODY) instanceof Map<?, ?> m ? (Map<String, Object>) m : new LinkedHashMap<>();
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        NodeBodyParser.Outcome outcome =
                NodeBodyParser.parse(name -> request.getHeader(name.toLowerCase(Locale.ROOT)), request::getInputStream);
        switch (outcome) {
            case NodeBodyParser.Skipped s -> {
                request.setAttribute(BODY, new V8Json.JsObject());
                chain.doFilter(request, response);
            }
            case NodeBodyParser.Parsed p -> {
                request.setAttribute(BODY, p.body());
                request.setAttribute(RAW_BODY, p.rawBody());
                chain.doFilter(new Consumed(request, p.rawBody()), response);
            }
            case NodeBodyParser.Failed f -> {
                request.setAttribute(FilterOrder.ERROR_BEFORE_ROUTING, true);
                // the parser's message quotes the body, and bodies are never logged (security-conventions): status and
                // code only
                String code = f.code() == null ? "INTERNAL_SERVER_ERROR" : f.code();
                log.atWarn()
                        .addKeyValue("status", f.status())
                        .addKeyValue("code", code)
                        .log("request body refused");
                writeError(
                        response,
                        f.status(),
                        ErrorBody.of(code, f.status(), f.message(), Map.of(), CorrelationIdFilter.UNKNOWN));
            }
        }
    }

    /** Node's error handler, for a layer that answers before Spring MVC: the envelope as {@code res.json} writes it. */
    public static void writeError(HttpServletResponse response, int status, ErrorBody body) throws IOException {
        Map<String, @Nullable Object> error = new LinkedHashMap<>();
        error.put("message", body.error().message());
        error.put("code", body.error().code());
        error.put("correlationId", body.error().correlationId());
        if (body.error().details() != null) {
            error.put("details", body.error().details());
        }
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("success", false);
        envelope.put("error", error);
        byte[] bytes = JsJson.stringify(envelope).getBytes(StandardCharsets.UTF_8);
        response.setStatus(status);
        response.setHeader("Content-Type", JsJsonHttpMessageConverter.CONTENT_TYPE);
        response.setContentLength(bytes.length);
        response.getOutputStream().write(bytes);
    }

    /** The body was read here; anyone reading it again gets the bytes Node kept ({@code req.rawBody}). */
    private static final class Consumed extends HttpServletRequestWrapper {
        private final byte[] bytes;

        Consumed(HttpServletRequest request, String raw) {
            super(request);
            this.bytes = raw.getBytes(StandardCharsets.UTF_8);
        }

        @Override
        public ServletInputStream getInputStream() {
            ByteArrayInputStream in = new ByteArrayInputStream(bytes);
            return new ServletInputStream() {
                @Override
                public int read() {
                    return in.read();
                }

                @Override
                public int read(byte[] b, int off, int len) {
                    return in.read(b, off, len);
                }

                @Override
                public boolean isFinished() {
                    return in.available() == 0;
                }

                @Override
                public boolean isReady() {
                    return true;
                }

                @Override
                public void setReadListener(ReadListener listener) {
                    throw new UnsupportedOperationException("the body was already read");
                }
            };
        }
    }
}
