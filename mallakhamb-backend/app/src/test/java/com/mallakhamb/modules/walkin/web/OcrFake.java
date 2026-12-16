package com.mallakhamb.modules.walkin.web;

import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import org.bson.Document;

/**
 * tools/node/contract/ocr-fake.js in Java, on the same contract/ocr-fake.json: {@code GET /health} answers its
 * {@code health} in turn, {@code POST /v1/read} its {@code reads} (cycling). Each request is written to {@code e2e_ocr}
 * as {@code { method, path, auth, body }}, the image replaced by its length and the layout by the sha256 of its text. An answer may also carry {@code location},
 * {@code raw} or {@code delayMs}.
 */
final class OcrFake implements AutoCloseable {

    private final HttpServer server;
    private final MongoClient client;
    private final Map<String, int[]> next = Map.of("health", new int[1], "reads", new int[1]);

    OcrFake(int port, String mongoUri, String db) throws IOException {
        Document canned =
                Document.parse(Files.readString(Path.of(System.getProperty("contract.dir"), "ocr-fake.json")));
        client = MongoClients.create(mongoUri);
        var log = client.getDatabase(db).getCollection("e2e_ocr");
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
        server.createContext("/", exchange -> {
            String raw = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            Document body = raw.isEmpty() ? null : Document.parse(raw);
            if (body != null && body.get("image") instanceof String image) {
                // the layout is sent whole with every photo: kept as the sha256 of the exact text the server sent
                String pages = raw.substring(raw.indexOf("\"pages\":") + 8, raw.lastIndexOf(",\"pageHint\":"));
                Document logged = new Document("image", image.length());
                body.forEach((k, v) -> {
                    if (!k.equals("image") && !k.equals("pages")) {
                        logged.put(k, v);
                    }
                });
                logged.put("pagesSha", sha256(pages));
                body = logged;
            }
            String method = exchange.getRequestMethod();
            String path = exchange.getRequestURI().getRawPath();
            log.insertOne(new Document("method", method)
                    .append("path", path)
                    .append("auth", exchange.getRequestHeaders().getFirst("Authorization"))
                    .append("body", body));
            String kind = method.equals("GET") && path.equals("/health")
                    ? "health"
                    : method.equals("POST") && path.equals("/v1/read") ? "reads" : null;
            List<Document> list = kind == null ? List.of() : canned.getList(kind, Document.class);
            Document answer;
            synchronized (next) {
                answer = list.isEmpty()
                        ? new Document("status", 404).append("body", new Document("error", "not found"))
                        : list.get(next.get(kind)[0]++ % list.size());
            }
            try {
                Thread.sleep(answer.getInteger("delayMs", 0));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            byte[] bytes = (answer.containsKey("raw")
                            ? answer.getString("raw")
                            : answer.get("body", Document.class).toJson())
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            if (answer.containsKey("location")) {
                exchange.getResponseHeaders().set("Location", answer.getString("location"));
            }
            try {
                exchange.sendResponseHeaders(answer.getInteger("status"), bytes.length);
                exchange.getResponseBody().write(bytes);
            } catch (IOException e) {
                // the server gave up waiting (the slow answer)
            }
            exchange.close();
        });
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor()); // the slow answer must not hold up the next
        server.start();
    }

    private static String sha256(String text) {
        try {
            return java.util.HexFormat.of()
                    .formatHex(java.security.MessageDigest.getInstance("SHA-256")
                            .digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public void close() {
        server.stop(0);
        client.close();
    }
}
