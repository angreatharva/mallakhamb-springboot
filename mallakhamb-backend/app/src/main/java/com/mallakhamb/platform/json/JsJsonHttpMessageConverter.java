package com.mallakhamb.platform.json;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpInputMessage;
import org.springframework.http.HttpOutputMessage;
import org.springframework.http.MediaType;
import org.springframework.http.converter.AbstractHttpMessageConverter;
import org.springframework.http.converter.HttpMessageNotReadableException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Writes every JSON response as Node's {@code res.json} does: {@code JSON.stringify} ({@link JsJson}: JS number
 * text, lower-case hex in control-character escapes, lone surrogates escaped, where Jackson writes upper-case hex and refuses lone
 * surrogates) with {@code Content-Type: application/json; charset=utf-8}. Jackson still decides the shape: the value
 * is first turned into maps and lists by the application's {@link JsonMapper}, so {@code @JsonInclude},
 * {@code @JsonPropertyOrder} and the mapper's settings apply.
 *
 * <p>Write only: request bodies are parsed once, by {@code BodyParserFilter}, as Node parses them.
 */
public class JsJsonHttpMessageConverter extends AbstractHttpMessageConverter<Object> {

    /** Express's {@code res.json} type. */
    public static final String CONTENT_TYPE = "application/json; charset=utf-8";

    private final JsonMapper mapper;

    public JsJsonHttpMessageConverter(JsonMapper mapper) {
        super(StandardCharsets.UTF_8, MediaType.APPLICATION_JSON);
        this.mapper = mapper;
    }

    @Override
    protected boolean supports(Class<?> clazz) {
        return !CharSequence.class.isAssignableFrom(clazz)
                && !byte[].class.equals(clazz)
                && !Resource.class.isAssignableFrom(clazz);
    }

    @Override
    public boolean canRead(Class<?> clazz, @org.jspecify.annotations.Nullable MediaType mediaType) {
        return false;
    }

    @Override
    protected Object readInternal(Class<?> clazz, HttpInputMessage input) {
        throw new HttpMessageNotReadableException("write only", input);
    }

    @Override
    protected void writeInternal(Object value, HttpOutputMessage output) throws IOException {
        byte[] bytes =
                JsJson.stringify(mapper.convertValue(value, Object.class)).getBytes(StandardCharsets.UTF_8);
        output.getHeaders().set("Content-Type", CONTENT_TYPE);
        output.getHeaders().setContentLength(bytes.length);
        output.getBody().write(bytes);
    }
}
