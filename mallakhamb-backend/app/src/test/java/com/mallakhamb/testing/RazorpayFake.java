package com.mallakhamb.testing;

import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import org.bson.Document;

/**
 * tools/node/contract/razorpay-fake.js in Java, on the same contract/razorpay-fake.json: orders created (refused for
 * {@code refuseTeamName}), payments and orders fetched, payments captured, and each request written to {@code e2e_razorpay} as
 * {@code { method, path, keyId, body }}, so the replay compares what both servers sent.
 */
public final class RazorpayFake implements AutoCloseable {

    private final HttpServer server;
    private final MongoClient client;
    private int orders;
    private final java.util.Set<String> captured = java.util.concurrent.ConcurrentHashMap.newKeySet();

    public RazorpayFake(int port, String mongoUri, String db) throws IOException {
        Document canned =
                Document.parse(Files.readString(Path.of(System.getProperty("contract.dir"), "razorpay-fake.json")));
        client = MongoClients.create(mongoUri);
        var log = client.getDatabase(db).getCollection("e2e_razorpay");
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
        server.createContext("/", exchange -> {
            String raw = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            String auth = String.valueOf(exchange.getRequestHeaders().getFirst("Authorization"));
            String keyId = auth.startsWith("Basic ")
                    ? new String(Base64.getDecoder().decode(auth.substring(6)), StandardCharsets.UTF_8).split(":")[0]
                    : null;
            Document body = raw.isEmpty() ? null : Document.parse(raw);
            String path = exchange.getRequestURI().getRawPath();
            log.insertOne(new Document("method", exchange.getRequestMethod())
                    .append("path", path)
                    .append("keyId", keyId)
                    .append("body", body));
            String[] p = path.split("/");
            Document missing = new Document(
                    "error",
                    new Document("code", "BAD_REQUEST_ERROR").append("description", "The id provided does not exist"));
            if ("POST".equals(exchange.getRequestMethod()) && p.length == 3 && "orders".equals(p[2])) {
                Document notes = body == null ? new Document() : body.get("notes", new Document());
                if (canned.getString("refuseTeamName").equals(notes.get("teamName"))) {
                    send(exchange, 400, canned.get("refusal", Document.class));
                    return;
                }
                orders++;
                send(
                        exchange,
                        200,
                        new Document("id", "order_fake_" + orders)
                                .append("entity", "order")
                                .append("amount", body.get("amount"))
                                .append("currency", body.get("currency"))
                                .append("receipt", body.get("receipt"))
                                .append("status", "created")
                                .append("notes", notes));
                return;
            }
            if ("POST".equals(exchange.getRequestMethod()) && p.length == 5 && "capture".equals(p[4])) {
                String how = canned.get("capture", Document.class).getString(p[3]);
                if (how != null) {
                    captured.add(p[3]);
                }
                boolean taken = "taken".equals(how);
                send(
                        exchange,
                        taken ? 200 : 400,
                        taken ? entity(canned.get("payments", Document.class), p[3]) : missing);
                return;
            }
            Document found = "GET".equals(exchange.getRequestMethod()) && p.length == 4
                    ? entity(canned.get(p[2], new Document()), p[3])
                    : null;
            send(exchange, found == null ? 400 : 200, found == null ? missing : found);
        });
        server.start();
    }

    private Document entity(Document all, String id) {
        Document found = all.get(id, Document.class);
        return found == null || !captured.contains(id) ? found : new Document(found).append("status", "captured");
    }

    String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private static void send(HttpExchange exchange, int status, Document body) throws IOException {
        byte[] bytes = body.toJson().getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    @Override
    public void close() {
        server.stop(0);
        client.close();
    }
}
