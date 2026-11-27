package com.mallakhamb.platform.web.body;

import java.util.Locale;
import org.jspecify.annotations.Nullable;

/**
 * Bytes to text as Node's body parser does it: {@code buf.toString('utf8')} (WHATWG UTF-8: each maximal invalid
 * subsequence becomes one U+FFFD) and {@code iconv-lite} 0.4.24's {@code decode} for the charsets body-parser lets
 * through (those beginning {@code utf-} that iconv knows), which drops a leading BOM.
 */
final class NodeText {

    private static final char BOM = (char) 0xFEFF;
    private static final char REPLACEMENT = (char) 0xFFFD;

    private NodeText() {}

    /** iconv's names for the encodings a charset beginning {@code utf-} can reach. */
    private enum Codec {
        UTF8,
        UTF16LE,
        UTF16BE,
        UTF16,
        UTF7,
        UTF7IMAP
    }

    /** {@code iconv.encodingExists(charset)}, for a charset beginning {@code utf-}. */
    static boolean exists(String charset) {
        return codec(charset) != null;
    }

    private static @Nullable Codec codec(String charset) {
        String canonical = charset.toLowerCase(Locale.ROOT).replaceAll(":\\d{4}$|[^0-9a-z]", "");
        return switch (canonical) {
            case "utf8" -> Codec.UTF8;
            case "utf16le" -> Codec.UTF16LE;
            case "utf16be" -> Codec.UTF16BE;
            case "utf16" -> Codec.UTF16;
            case "utf7" -> Codec.UTF7;
            case "utf7imap" -> Codec.UTF7IMAP;
            default -> null;
        };
    }

    /** {@code iconv.decode(buf, charset)}: BOM stripped. The charset must {@link #exists}. */
    static String decode(byte[] b, String charset) {
        Codec codec = java.util.Objects.requireNonNull(codec(charset));
        String s = switch (codec) {
            case UTF8 -> utf8(b);
            case UTF16LE -> utf16(b, true);
            case UTF16BE -> utf16(b, false);
            case UTF16 -> utf16(b, detectLittleEndian(b));
            case UTF7 -> utf7(b, '+', false);
            case UTF7IMAP -> utf7(b, '&', true);
        };
        return !s.isEmpty() && s.charAt(0) == BOM ? s.substring(1) : s;
    }

    /** {@code buf.toString('utf8')}. */
    static String utf8(byte[] b) {
        StringBuilder out = new StringBuilder(b.length);
        int i = 0;
        while (i < b.length) {
            int c = b[i] & 0xFF;
            if (c < 0x80) {
                out.append((char) c);
                i++;
                continue;
            }
            int need;
            int lower = 0x80;
            int upper = 0xBF;
            int cp;
            if (c >= 0xC2 && c <= 0xDF) {
                need = 1;
                cp = c & 0x1F;
            } else if (c >= 0xE0 && c <= 0xEF) {
                need = 2;
                cp = c & 0x0F;
                if (c == 0xE0) {
                    lower = 0xA0;
                } else if (c == 0xED) {
                    upper = 0x9F;
                }
            } else if (c >= 0xF0 && c <= 0xF4) {
                need = 3;
                cp = c & 0x07;
                if (c == 0xF0) {
                    lower = 0x90;
                } else if (c == 0xF4) {
                    upper = 0x8F;
                }
            } else {
                out.append(REPLACEMENT);
                i++;
                continue;
            }
            int j = i + 1;
            boolean ok = true;
            for (int k = 0; k < need; k++, j++) {
                if (j >= b.length) {
                    ok = false;
                    break;
                }
                int d = b[j] & 0xFF;
                if (d < lower || d > upper) {
                    ok = false;
                    break;
                }
                lower = 0x80;
                upper = 0xBF;
                cp = (cp << 6) | (d & 0x3F);
            }
            if (!ok) {
                out.append(REPLACEMENT);
                i = j; // the maximal subpart is replaced once; the offending byte is looked at again
                continue;
            }
            out.appendCodePoint(cp);
            i = j;
        }
        return out.toString();
    }

    /** Node's {@code ucs2}: a trailing odd byte is dropped, lone surrogates kept. */
    private static String utf16(byte[] b, boolean little) {
        StringBuilder out = new StringBuilder(b.length / 2);
        for (int i = 0; i + 1 < b.length; i += 2) {
            int lo = b[little ? i : i + 1] & 0xFF;
            int hi = b[little ? i + 1 : i] & 0xFF;
            out.append((char) (hi << 8 | lo));
        }
        return out.toString();
    }

    /** iconv's UTF-16 {@code detectEncoding}: a BOM, else which half of the first 64 bytes holds the zeros, else LE. */
    private static boolean detectLittleEndian(byte[] b) {
        if (b.length >= 2) {
            if ((b[0] & 0xFF) == 0xFE && (b[1] & 0xFF) == 0xFF) {
                return false;
            }
            if ((b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xFE) {
                return true;
            }
            int le = 0;
            int be = 0;
            int len = Math.min(b.length - (b.length % 2), 64);
            for (int i = 0; i < len; i += 2) {
                if (b[i] == 0 && b[i + 1] != 0) {
                    be++;
                }
                if (b[i] != 0 && b[i + 1] == 0) {
                    le++;
                }
            }
            if (be > le) {
                return false;
            }
        }
        return true;
    }

    /** iconv's UTF-7 (and UTF-7-IMAP: {@code &} shifts, {@code ,} for {@code /}) decoder, one write then end. */
    private static String utf7(byte[] b, char shift, boolean imap) {
        StringBuilder out = new StringBuilder();
        boolean inBase64 = false;
        int last = 0;
        for (int i = 0; i < b.length; i++) {
            int c = b[i] & 0xFF;
            if (!inBase64) {
                if (c == shift) {
                    ascii(out, b, last, i);
                    last = i + 1;
                    inBase64 = true;
                }
            } else if (!isBase64(c, imap)) {
                if (i == last && c == '-') {
                    out.append(shift);
                } else {
                    out.append(section(b, last, i));
                }
                if (c != '-') {
                    i--;
                }
                last = i + 1;
                inBase64 = false;
            }
        }
        if (!inBase64) {
            ascii(out, b, last, b.length);
        } else {
            out.append(section(b, last, b.length));
        }
        return out.toString();
    }

    /** A base64 run, decoded as iconv does it: {@code iconv.decode(..., 'utf16-be')}, which drops a leading BOM too. */
    private static String section(byte[] b, int from, int to) {
        String s = utf16(base64(b, from, to), false);
        return !s.isEmpty() && s.charAt(0) == BOM ? s.substring(1) : s;
    }

    private static boolean isBase64(int c, boolean imap) {
        return (c >= 'A' && c <= 'Z')
                || (c >= 'a' && c <= 'z')
                || (c >= '0' && c <= '9')
                || c == '+'
                || c == (imap ? ',' : '/');
    }

    private static void ascii(StringBuilder out, byte[] b, int from, int to) {
        for (int i = from; i < to; i++) {
            out.append((char) (b[i] & 0x7F));
        }
    }

    /** Node's lenient {@code Buffer.from(s, 'base64')} over base64 characters only: a partial quad yields what it can. */
    private static byte[] base64(byte[] b, int from, int to) {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        int acc = 0;
        int bits = 0;
        for (int i = from; i < to; i++) {
            int c = b[i] & 0xFF;
            int v;
            if (c >= 'A' && c <= 'Z') {
                v = c - 'A';
            } else if (c >= 'a' && c <= 'z') {
                v = c - 'a' + 26;
            } else if (c >= '0' && c <= '9') {
                v = c - '0' + 52;
            } else if (c == '+') {
                v = 62;
            } else {
                v = 63; // '/' (or ',' in IMAP)
            }
            acc = (acc << 6) | v;
            bits += 6;
            if (bits >= 8) {
                bits -= 8;
                out.write((acc >> bits) & 0xFF);
            }
        }
        return out.toByteArray();
    }
}
