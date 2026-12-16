package com.mallakhamb.modules.walkin.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.mallakhamb.platform.config.AppPropertiesReader;
import com.mallakhamb.platform.config.NodeEnv;
import com.mallakhamb.platform.error.ApiException;
import com.mallakhamb.platform.error.ErrorCode;
import com.sun.net.httpserver.HttpServer;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** ocr.client.js's queue: one read at the sidecar, MAX_WAITING more in line, any more refused as busy. */
class OcrClientQueueTest {

    @Test
    void oneReadsThreeWaitAndTheFifthIsBusy() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger arrived = new AtomicInteger();
        AtomicInteger maxAtOnce = new AtomicInteger();
        AtomicInteger atOnce = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.setExecutor(Executors.newCachedThreadPool());
        server.createContext("/v1/read", exchange -> {
            maxAtOnce.accumulateAndGet(atOnce.incrementAndGet(), Math::max);
            arrived.incrementAndGet();
            try {
                release.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            byte[] body = "{\"page\":1}".getBytes(StandardCharsets.UTF_8);
            atOnce.decrementAndGet();
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        OcrClient ocr = new OcrClient(AppPropertiesReader.read(new NodeEnv(Map.of(
                "MONGODB_URI",
                "mongodb://test",
                "JWT_SECRET",
                "x".repeat(32),
                "OCR_URL",
                "http://127.0.0.1:" + server.getAddress().getPort()))));
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<Object>> reads = new ArrayList<>();
            for (int i = 0; i < 1 + OcrClient.MAX_WAITING; i++) {
                reads.add(pool.submit(() -> ocr.readPage(new byte[] {1}, List.of(), null)));
            }
            while (arrived.get() < 1) {
                Thread.sleep(10);
            }
            Thread.sleep(200); // the other three are in line by now
            ApiException busy = null;
            try {
                ocr.readPage(new byte[] {1}, List.of(), null);
            } catch (ApiException e) {
                busy = e;
            }
            assertThat(busy).isNotNull();
            assertThat(busy.code()).isEqualTo(ErrorCode.OCR_BUSY);
            release.countDown();
            for (Future<Object> read : reads) {
                assertThat(read.get(10, TimeUnit.SECONDS)).isEqualTo(Map.of("page", 1.0));
            }
        } finally {
            server.stop(0);
        }
        assertThat(maxAtOnce.get()).isEqualTo(1);
        assertThat(arrived.get()).isEqualTo(1 + OcrClient.MAX_WAITING);
    }
}
