package com.mallakhamb.modules.certificates.web;

import java.nio.charset.StandardCharsets;
import org.springframework.http.ResponseEntity;

/**
 * certificates.routes.js {@code sendPdf} and certificate.service.js {@code contentDisposition}: a PDF as an inline view
 * or a download, never cached, never indexed. Part 3b's issue PDFs and poster answer through the same.
 */
public final class PdfResponses {

    private PdfResponses() {}

    /** RFC 6266 filename with an ASCII fallback: {@code contentDisposition(type, name)}. */
    public static String contentDisposition(String type, String name) {
        StringBuilder ascii = new StringBuilder();
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            ascii.append(c == '"' ? '\'' : c >= 0x20 && c <= 0x7e ? c : '_');
        }
        return type + "; filename=\"" + ascii + "\"; filename*=UTF-8''" + encodeUriComponent(name);
    }

    /** {@code sendPdf(res, { bytes, fileName }, inline)}. */
    public static ResponseEntity<byte[]> pdf(byte[] bytes, String fileName, boolean inline) {
        return ResponseEntity.ok()
                .header("Content-Type", "application/pdf")
                .header("Content-Disposition", contentDisposition(inline ? "inline" : "attachment", fileName))
                .header("Cache-Control", "private, no-store")
                .header("X-Robots-Tag", "noindex")
                .body(bytes);
    }

    /** {@code streamZip}'s headers: a ZIP to download, never cached (it sets no X-Robots-Tag of its own). */
    public static ResponseEntity<byte[]> zip(byte[] bytes, String fileName) {
        return ResponseEntity.ok()
                .header("Content-Type", "application/zip")
                .header("Content-Disposition", contentDisposition("attachment", fileName))
                .header("Cache-Control", "private, no-store")
                .body(bytes);
    }

    // shortcut: a copy of NodeCookies.encodeUriComponent (package-private in platform.security); make that public and
    // delete this one when the lead next touches platform
    /** {@code encodeURIComponent}. */
    public static String encodeUriComponent(String s) {
        StringBuilder out = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            i += Character.charCount(cp);
            if ((cp >= 'A' && cp <= 'Z')
                    || (cp >= 'a' && cp <= 'z')
                    || (cp >= '0' && cp <= '9')
                    || "-_.!~*'()".indexOf(cp) >= 0) {
                out.append((char) cp);
            } else {
                if (cp >= 0xD800 && cp <= 0xDFFF) {
                    throw new IllegalArgumentException("URI malformed"); // encodeURIComponent throws URIError
                }
                for (byte b : new String(Character.toChars(cp)).getBytes(StandardCharsets.UTF_8)) {
                    out.append('%').append(String.format("%02X", b & 0xFF));
                }
            }
        }
        return out.toString();
    }
}
