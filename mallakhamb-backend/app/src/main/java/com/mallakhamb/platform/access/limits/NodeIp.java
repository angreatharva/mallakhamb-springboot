package com.mallakhamb.platform.access.limits;

import jakarta.servlet.http.HttpServletRequest;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.util.Collections;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * {@code req.ip} as Express derives it with createApp's {@code trust proxy 1} (proxy-addr): the last entry of
 * {@code X-Forwarded-For} (the one the trusted proxy, Caddy, appended), else the socket's address; and
 * express-rate-limit's {@code ipKeyGenerator}: an IPv6 client counts by its /56 network, an IPv4-mapped one as IPv4.
 */
public final class NodeIp {

    private NodeIp() {}

    public static String of(HttpServletRequest request) {
        List<String> values = Collections.list(request.getHeaders("X-Forwarded-For"));
        return of(request.getRemoteAddr(), values.isEmpty() ? null : String.join(", ", values));
    }

    /** proxy-addr with one trusted hop: the last non-empty X-Forwarded-For entry, else the socket address. */
    static String of(String remoteAddr, @Nullable String forwardedFor) {
        if (forwardedFor != null) {
            String[] parts = forwardedFor.split(",", -1);
            for (int i = parts.length - 1; i >= 0; i--) {
                String p = parts[i].strip();
                if (!p.isEmpty()) {
                    return p;
                }
            }
        }
        return remoteAddr;
    }

    /**
     * {@code ipKeyGenerator(ip)}: which bucket an address counts in (Node writes the key differently; only who shares
     * a bucket is visible, and that is the same).
     */
    public static String key(String ip) {
        if (ip.indexOf(':') < 0) {
            return ip;
        }
        InetAddress address;
        try {
            address = InetAddress.ofLiteral(ip); // a literal only: never a DNS lookup
        } catch (IllegalArgumentException e) {
            return ip;
        }
        if (address instanceof Inet4Address v4) {
            return v4.getHostAddress(); // ::ffff:a.b.c.d
        }
        byte[] b = ((Inet6Address) address).getAddress();
        boolean compatible = ip.indexOf('.') >= 0;
        for (int i = 0; i < 12 && compatible; i++) {
            compatible = b[i] == 0;
        }
        if (compatible) { // the deprecated ::a.b.c.d notation
            return (b[12] & 0xFF) + "." + (b[13] & 0xFF) + "." + (b[14] & 0xFF) + "." + (b[15] & 0xFF);
        }
        StringBuilder net = new StringBuilder("v6/56:");
        for (int i = 0; i < 7; i++) { // 56 bits
            net.append(String.format("%02x", b[i] & 0xFF));
        }
        return net.toString();
    }
}
