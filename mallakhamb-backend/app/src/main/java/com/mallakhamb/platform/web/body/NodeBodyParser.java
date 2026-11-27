package com.mallakhamb.platform.web.body;

import com.mallakhamb.kernel.number.JsNumber;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Locale;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;

/**
 * createApp's {@code express.json({ limit: '1mb', verify })} (body-parser 1.20.9, raw-body 2.5.3), step for step
 * and in its order: is there a body, is it JSON, is the charset one it decodes, is the encoding one it inflates,
 * is it within the limit, then decode and {@code JSON.parse} with body-parser's strict-mode rewrite. The
 * {@code verify} hook keeps {@code req.rawBody} ({@code buf.toString('utf8')} of the inflated bytes), which the
 * payment webhook's signature check reads.
 */
public final class NodeBodyParser {

    /** {@code bytes.parse('1mb')}. */
    public static final int LIMIT = 1024 * 1024;

    private static final int COMPRESSED_LIMIT = 2 * LIMIT + 64 * 1024;

    /** What the parser did with a request. */
    public sealed interface Outcome permits Skipped, Parsed, Failed {}

    /** No body, or not JSON: {@code req.body} is {@code {}} and the stream is left for whoever reads it next. */
    public record Skipped() implements Outcome {}

    /** {@code req.body} and {@code req.rawBody}. */
    public record Parsed(@Nullable Object body, String rawBody) implements Outcome {}

    /** What Node's error handler gets: status, {@code err.code} (or none), {@code err.message}. */
    public record Failed(int status, @Nullable String code, String message) implements Outcome {}

    private NodeBodyParser() {}

    /**
     * Runs the parser over one request.
     *
     * @param headers a request header by lower-case name (first value), or null
     */
    public static Outcome parse(Function<String, @Nullable String> headers, InputStreamSource body) throws IOException {
        String contentLength = headers.apply("content-length");
        if (headers.apply("transfer-encoding") == null
                && (contentLength == null || Double.isNaN(JsNumber.numberOf(contentLength)))) {
            return new Skipped();
        }
        String contentType = headers.apply("content-type");
        if (!MediaTypes.isJson(contentType)) {
            return new Skipped();
        }
        String charset = MediaTypes.charset(contentType);
        if (charset == null || charset.isEmpty()) {
            charset = "utf-8";
        }
        if (!charset.startsWith("utf-") || !NodeText.exists(charset)) {
            return unsupportedCharset(charset);
        }
        String header = headers.apply("content-encoding");
        String encoding = header == null || header.isEmpty() ? "identity" : header.toLowerCase(Locale.ROOT);
        if (!encoding.equals("identity") && !encoding.equals("gzip") && !encoding.equals("deflate")) {
            return new Failed(415, null, "unsupported content encoding \"" + encoding + "\"");
        }

        byte[] bytes;
        if (encoding.equals("identity")) {
            if (contentLength != null) {
                double length = JsNumber.parseInt10(contentLength);
                if (!Double.isNaN(length) && length > LIMIT) {
                    return tooLarge();
                }
            }
            bytes = readAtMost(body.open(), LIMIT);
            if (bytes == null) {
                return tooLarge();
            }
        } else {
            // Node inflates as it reads and stops at the limit; Java reads first, so it caps what it holds. Deflate
            // cannot shrink 2 MB + 64 KB of input below 1 MB of output, so past that Node's answer is the 413 too
            // (bar a body padded with megabytes of zeros after the stream, which Node would accept: K51).
            byte[] compressed = readAtMost(body.open(), COMPRESSED_LIMIT);
            if (compressed == null) {
                return tooLarge();
            }
            try {
                bytes = Inflate.inflate(compressed, encoding.equals("gzip"), LIMIT);
            } catch (Inflate.TooLarge e) {
                return tooLarge();
            } catch (Inflate.ZlibError e) {
                return new Failed(400, e.code, java.util.Objects.requireNonNull(e.getMessage()));
            }
        }

        String raw = NodeText.utf8(bytes);
        String text = NodeText.decode(bytes, charset);
        try {
            return new Parsed(jsonParse(text), raw);
        } catch (V8Json.SyntaxError e) {
            return new Failed(400, null, java.util.Objects.requireNonNull(e.getMessage()));
        }
    }

    /** Where the bytes come from, opened only when the body is read. */
    @FunctionalInterface
    public interface InputStreamSource {
        InputStream open() throws IOException;
    }

    private static Failed unsupportedCharset(String charset) {
        return new Failed(415, null, "unsupported charset \"" + charset.toUpperCase(Locale.ROOT) + "\"");
    }

    private static Failed tooLarge() {
        return new Failed(413, null, "request entity too large");
    }

    /** The whole stream, or null when it holds more than {@code limit} bytes. */
    private static byte @Nullable [] readAtMost(InputStream in, int limit) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[16 * 1024];
        int n;
        while ((n = in.read(buf)) != -1) {
            if ((long) out.size() + n > limit) {
                return null;
            }
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    /** body-parser's {@code parse(body)}: empty is {@code {}}; strict mode allows only an object or an array. */
    static @Nullable Object jsonParse(String body) {
        if (body.isEmpty()) {
            return new V8Json.JsObject();
        }
        int first = 0;
        while (first < body.length() && isSpace(body.charAt(first))) {
            first++;
        }
        if (first == body.length() || (body.charAt(first) != '{' && body.charAt(first) != '[')) {
            throw strictSyntaxError(body, first == body.length() ? -1 : first);
        }
        return V8Json.parse(body);
    }

    private static boolean isSpace(char c) {
        return c == ' ' || c == '\t' || c == '\n' || c == '\r';
    }

    /**
     * {@code createStrictSyntaxError}: the text from the first non-space character on becomes {@code #}s, is parsed
     * for V8's message, and each run of {@code #} in it is put back as that many characters of the body from there.
     */
    private static V8Json.SyntaxError strictSyntaxError(String body, int index) {
        String partial = index == -1 ? "" : body.substring(0, index) + "#".repeat(body.length() - index);
        try {
            V8Json.parse(partial);
            throw new IllegalStateException("strict violation");
        } catch (V8Json.SyntaxError e) {
            String message = java.util.Objects.requireNonNull(e.getMessage());
            StringBuilder out = new StringBuilder();
            int i = 0;
            while (i < message.length()) {
                if (message.charAt(i) == '#') {
                    int j = i;
                    while (j < message.length() && message.charAt(j) == '#') {
                        j++;
                    }
                    int from = Math.max(index, 0);
                    out.append(body, Math.min(from, body.length()), Math.min(from + (j - i), body.length()));
                    i = j;
                } else {
                    out.append(message.charAt(i++));
                }
            }
            return new V8Json.SyntaxError(out.toString());
        }
    }
}
