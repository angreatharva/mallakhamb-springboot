package com.mallakhamb.realtime.socketio;

import com.mallakhamb.platform.json.JsJson;
import com.socketio4j.socketio.protocol.JacksonJsonSupport;
import io.netty.buffer.ByteBufOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

/**
 * The library reads with its Jackson 2 mapper and writes plain values (maps, lists, strings, numbers) with
 * {@link JsJson}: the frames are {@code JSON.stringify}'s, so a number reads {@code 9} not {@code 9.0} and a key with
 * a null value is kept (03 §3.1 S9). Anything else (the library's own packets) goes to Jackson.
 */
final class NodeJsonSupport extends JacksonJsonSupport {

    @Override
    public void writeValue(ByteBufOutputStream out, Object value) throws IOException {
        if (value instanceof Map<?, ?>
                || value instanceof List<?>
                || value instanceof String
                || value instanceof Number
                || value instanceof Boolean) {
            out.write(JsJson.stringify(value).getBytes(StandardCharsets.UTF_8));
            return;
        }
        super.writeValue(out, value);
    }
}
