package com.mallakhamb.platform.web.body;

import java.io.ByteArrayOutputStream;
import java.util.zip.CRC32;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;
import org.jspecify.annotations.Nullable;

/**
 * A request body sent with {@code Content-Encoding: gzip} or {@code deflate}, decompressed as Node's
 * {@code zlib.createGunzip()} / {@code createInflate()} do (body-parser's {@code contentstream}), failing with
 * zlib's message and Node's error code, and stopping at the body limit (raw-body counts decompressed bytes).
 *
 * <p>The gzip wrapper is read here, as zlib reads it, and the deflate data by {@link Inflater} (zlib, so its
 * messages are zlib's). As in node_zlib.cc, bytes after a gzip member start another member unless they are zeros.
 */
final class Inflate {

    /** A zlib failure: Node's {@code err.code} and {@code err.message}. */
    static final class ZlibError extends Exception {
        private static final long serialVersionUID = 1L;
        final String code;

        ZlibError(String code, String message) {
            super(message, null, false, false);
            this.code = code;
        }
    }

    /** The decompressed body went over the limit. */
    static final class TooLarge extends Exception {
        private static final long serialVersionUID = 1L;

        TooLarge() {
            super("request entity too large", null, false, false);
        }
    }

    private static final String DATA = "Z_DATA_ERROR";

    private Inflate() {}

    private static ZlibError eof() {
        return new ZlibError("Z_BUF_ERROR", "unexpected end of file");
    }

    static byte[] inflate(byte[] in, boolean gzip, int limit) throws ZlibError, TooLarge {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        if (!gzip) {
            run(new Inflater(false), in, 0, out, limit, null);
            return out.toByteArray();
        }
        int p = 0;
        do {
            p = member(in, p, out, limit);
            while (p < in.length && in[p] == 0) {
                p++; // trailing zeros are padding
            }
        } while (p < in.length);
        return out.toByteArray();
    }

    /** One gzip member from {@code p}; returns where it ended. */
    private static int member(byte[] in, int p, ByteArrayOutputStream out, int limit) throws ZlibError, TooLarge {
        int n = in.length - p;
        if ((n >= 1 && (in[p] & 0xFF) != 0x1F) || (n >= 2 && (in[p + 1] & 0xFF) != 0x8B)) {
            throw new ZlibError(DATA, "incorrect header check");
        }
        if (n >= 3 && in[p + 2] != 8) {
            throw new ZlibError(DATA, "unknown compression method");
        }
        if (n >= 4 && (in[p + 3] & 0xE0) != 0) {
            throw new ZlibError(DATA, "unknown header flags set");
        }
        if (n < 10) {
            throw eof();
        }
        int flags = in[p + 3];
        int q = p + 10;
        if ((flags & 4) != 0) { // FEXTRA
            if (q + 2 > in.length) {
                throw eof();
            }
            q += 2 + ((in[q] & 0xFF) | (in[q + 1] & 0xFF) << 8);
        }
        for (int bit : new int[] {8, 16}) { // FNAME, FCOMMENT: zero-terminated
            if ((flags & bit) != 0) {
                while (q < in.length && in[q] != 0) {
                    q++;
                }
                q++;
            }
        }
        if ((flags & 2) != 0) { // FHCRC
            if (q + 2 > in.length) {
                throw eof();
            }
            CRC32 h = new CRC32();
            h.update(in, p, q - p);
            if (((in[q] & 0xFF) | (in[q + 1] & 0xFF) << 8) != (int) (h.getValue() & 0xFFFF)) {
                throw new ZlibError(DATA, "header crc mismatch");
            }
            q += 2;
        }
        if (q > in.length) {
            throw eof();
        }
        CRC32 crc = new CRC32();
        int before = out.size();
        int end = run(new Inflater(true), in, q, out, limit, crc);
        if (end + 8 > in.length) {
            throw eof();
        }
        long stored = le32(in, end);
        if (stored != crc.getValue()) {
            throw new ZlibError(DATA, "incorrect data check");
        }
        if (le32(in, end + 4) != ((out.size() - before) & 0xFFFFFFFFL)) {
            throw new ZlibError(DATA, "incorrect length check");
        }
        return end + 8;
    }

    private static long le32(byte[] b, int i) {
        return (b[i] & 0xFFL) | (b[i + 1] & 0xFFL) << 8 | (b[i + 2] & 0xFFL) << 16 | (b[i + 3] & 0xFFL) << 24;
    }

    /** Inflates from {@code from} to the end of the deflate stream; returns the offset just past it. */
    private static int run(
            Inflater inflater, byte[] in, int from, ByteArrayOutputStream out, int limit, @Nullable CRC32 crc)
            throws ZlibError, TooLarge {
        try {
            inflater.setInput(in, from, in.length - from);
            byte[] buf = new byte[16 * 1024];
            while (!inflater.finished()) {
                int got = inflater.inflate(buf);
                if (got > 0) {
                    if (out.size() + got > limit) {
                        throw new TooLarge();
                    }
                    out.write(buf, 0, got);
                    if (crc != null) {
                        crc.update(buf, 0, got);
                    }
                } else if (inflater.needsDictionary()) {
                    throw new ZlibError("Z_NEED_DICT", "Missing dictionary");
                } else if (inflater.needsInput()) {
                    throw eof();
                }
            }
            return in.length - inflater.getRemaining();
        } catch (DataFormatException e) {
            String message = e.getMessage();
            throw new ZlibError(DATA, message == null ? "invalid data" : message);
        } finally {
            inflater.end();
        }
    }
}
