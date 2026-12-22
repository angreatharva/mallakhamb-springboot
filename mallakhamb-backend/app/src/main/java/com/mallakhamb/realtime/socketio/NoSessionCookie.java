package com.mallakhamb.realtime.socketio;

import io.netty.channel.ChannelDuplexHandler;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPromise;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpHeaders;
import io.netty.handler.codec.http.HttpRequest;
import io.netty.handler.codec.http.HttpResponse;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Node's Socket.IO v4 sets no {@code io} cookie (its {@code cookie} option is off). netty-socketio sets one with the
 * session id and, worse, takes the session id of a new handshake from an {@code io} header or cookie: a browser that
 * reconnects lands on its old session and churns, and a client could choose its own session id. This drops the
 * {@code io} header and cookie on the way in and the {@code Set-Cookie: io} on the way out (K149).
 */
@ChannelHandler.Sharable
final class NoSessionCookie extends ChannelDuplexHandler {

    static final NoSessionCookie INSTANCE = new NoSessionCookie();

    private NoSessionCookie() {}

    @Override
    public void channelRead(ChannelHandlerContext ctx, Object msg) throws Exception {
        if (msg instanceof HttpRequest request) {
            strip(request.headers());
        }
        super.channelRead(ctx, msg);
    }

    @Override
    public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) throws Exception {
        if (msg instanceof HttpResponse response) {
            HttpHeaders headers = response.headers();
            List<String> kept = headers.getAll(HttpHeaderNames.SET_COOKIE).stream()
                    .filter(c -> !c.startsWith("io="))
                    .toList();
            headers.remove(HttpHeaderNames.SET_COOKIE);
            kept.forEach(c -> headers.add(HttpHeaderNames.SET_COOKIE, c));
        }
        super.write(ctx, msg, promise);
    }

    static void strip(HttpHeaders headers) {
        headers.remove("io");
        String cookie = headers.get(HttpHeaderNames.COOKIE);
        if (cookie == null) {
            return;
        }
        String kept = Arrays.stream(cookie.split(";"))
                .map(String::trim)
                .filter(c -> !c.isEmpty() && !c.startsWith("io="))
                .collect(Collectors.joining("; "));
        if (kept.isEmpty()) {
            headers.remove(HttpHeaderNames.COOKIE);
        } else {
            headers.set(HttpHeaderNames.COOKIE, kept);
        }
    }
}
