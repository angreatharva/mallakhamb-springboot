package com.mallakhamb.platform.web.body;

import jakarta.servlet.http.HttpServletRequest;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Locale;
import org.jspecify.annotations.Nullable;

/**
 * A route's own {@code express.raw({ type, limit })} (a workbook, a photo): the body as bytes, read after the route's
 * auth and limiter as in Node. A request with no body, or whose type is none of {@code types}, gives null: Node's
 * {@code req.body} stays {@code {}}. A body over {@code limit} is a {@link TooLarge}, Node's 413.
 */
public final class RawBody {

    private RawBody() {}

    /** body-parser's {@code PayloadTooLargeError}: 413, no code, "request entity too large". */
    public static final class TooLarge extends RuntimeException {
        private static final long serialVersionUID = 1L;

        TooLarge() {
            super("request entity too large", null, false, false);
        }
    }

    /** type-is: {@code a/b} or {@code a/*} against the request's media type, parameters ignored. */
    static boolean typeMatches(@Nullable String contentType, String... types) {
        if (contentType == null) {
            return false;
        }
        String media = contentType.split(";", 2)[0].trim().toLowerCase(Locale.ROOT);
        for (String t : types) {
            if (t.equals(media) || (t.endsWith("/*") && media.startsWith(t.substring(0, t.length() - 1)))) {
                return true;
            }
        }
        return false;
    }

    // shortcut: a gzip or deflate Content-Encoding is read as it is (body-parser would inflate it); the desk's
    // browsers send workbooks and photos unencoded, add Inflate here if that changes
    public static byte @Nullable [] read(HttpServletRequest request, int limit, String... types) throws IOException {
        // type-is hasBody: a Transfer-Encoding, or any Content-Length
        boolean hasBody = request.getHeader("Transfer-Encoding") != null || request.getHeader("Content-Length") != null;
        if (!hasBody || !typeMatches(request.getContentType(), types)) {
            return null;
        }
        if (request.getContentLengthLong() > limit) {
            throw new TooLarge();
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (InputStream in = request.getInputStream()) {
            byte[] buf = new byte[8192];
            for (int n; (n = in.read(buf)) != -1; ) {
                if (out.size() + n > limit) {
                    throw new TooLarge();
                }
                out.write(buf, 0, n);
            }
        }
        return out.toByteArray();
    }
}
