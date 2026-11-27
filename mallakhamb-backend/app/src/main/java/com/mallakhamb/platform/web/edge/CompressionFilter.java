package com.mallakhamb.platform.web.edge;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.GZIPOutputStream;
import org.jspecify.annotations.Nullable;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ContentCachingResponseWrapper;

/**
 * createApp's {@code compression()} (compression 1.8.2, defaults), decided when the headers go out, as Node's
 * {@code onHeaders} does: a compressible type (mime-db, else {@code text/*} or a {@code +json/+text/+xml} suffix) not
 * marked {@code no-transform} gets {@code Vary: Accept-Encoding}; from 1 KB up, not already encoded and not HEAD, it is
 * compressed with the encoding negotiated from {@code Accept-Encoding}.
 *
 * <p>Node also offers brotli ({@code br}, preferred) because its zlib has it; the JDK has no brotli encoder, so Java
 * negotiates over gzip, deflate and identity only: a browser that accepts br gets gzip from Java (drift, K53).
 */
public class CompressionFilter extends OncePerRequestFilter {

    private static final int THRESHOLD = 1024;
    private static final List<String> SUPPORTED = List.of("gzip", "deflate", "identity");
    private static final List<String> PREFERRED = List.of("gzip");
    private static final Pattern NO_TRANSFORM =
            Pattern.compile("(?:^|,)\\s*?no-transform\\s*?(?:,|$)", Pattern.CASE_INSENSITIVE);
    private static final Pattern EXTRACT_TYPE = Pattern.compile("^\\s*([^;\\s]*)(?:;|\\s|$)");
    private static final Pattern COMPRESSIBLE_TYPE =
            Pattern.compile("^text/|\\+(?:json|text|xml)$", Pattern.CASE_INSENSITIVE);

    private final Map<String, Boolean> compressible;

    public CompressionFilter(NodeHeaders node) {
        this.compressible = node.compressible();
    }

    @Override
    protected boolean shouldNotFilterErrorDispatch() {
        return false;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        ContentCachingResponseWrapper wrapper = new ContentCachingResponseWrapper(response);
        try {
            chain.doFilter(request, wrapper);
        } finally {
            finish(request, wrapper);
        }
    }

    private void finish(HttpServletRequest request, ContentCachingResponseWrapper wrapper) throws IOException {
        if (request.isAsyncStarted() || !compressible(wrapper.getContentType()) || noTransform(wrapper)) {
            wrapper.copyBodyToResponse();
            return;
        }
        NodeHttp.vary(wrapper, "Accept-Encoding");
        byte[] body = wrapper.getContentAsByteArray();
        String encoded = wrapper.getHeader("Content-Encoding");
        String method = request.getHeader("Accept-Encoding") == null
                ? "identity"
                : NodeHttp.encoding(request.getHeader("Accept-Encoding"), SUPPORTED, PREFERRED);
        if (body.length < THRESHOLD
                || (encoded != null && !encoded.isEmpty() && !"identity".equals(encoded))
                || "HEAD".equals(request.getMethod())
                || method == null
                || "identity".equals(method)) {
            wrapper.copyBodyToResponse();
            return;
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (OutputStream z = "gzip".equals(method) ? new GZIPOutputStream(out) : new DeflaterOutputStream(out)) {
            z.write(body);
        }
        HttpServletResponse raw = (HttpServletResponse) wrapper.getResponse();
        wrapper.resetBuffer();
        raw.setHeader("Content-Encoding", method);
        raw.setHeader("Content-Length", null);
        byte[] compressed = out.toByteArray();
        raw.getOutputStream().write(compressed);
    }

    private static boolean noTransform(HttpServletResponse response) {
        String cacheControl = response.getHeader("Cache-Control");
        return cacheControl != null && NO_TRANSFORM.matcher(cacheControl).find();
    }

    /** compression's {@code shouldCompress}: {@code compressible(type)}. */
    boolean compressible(@Nullable String type) {
        if (type == null || type.isEmpty()) {
            return false;
        }
        Matcher m = EXTRACT_TYPE.matcher(type);
        String mime = m.find() ? m.group(1).toLowerCase(Locale.ROOT) : "";
        Boolean known = compressible.get(mime);
        if (known != null) {
            return known;
        }
        return COMPRESSIBLE_TYPE.matcher(mime).find();
    }
}
