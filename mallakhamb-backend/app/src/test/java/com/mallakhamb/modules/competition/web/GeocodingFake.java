package com.mallakhamb.modules.competition.web;

import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.bson.Document;

/**
 * tools/node/contract/geocoding-fake.js in Java: contract/geocoding-fake.json's answers in turn, each request written
 * to {@code e2e_geocoding}.
 */
final class GeocodingFake implements AutoCloseable {

    private final HttpServer server;
    private final MongoClient client;

    GeocodingFake(int port, String mongoUri, String db) throws IOException {
        String canned = Files.readString(Path.of(System.getProperty("contract.dir"), "geocoding-fake.json"));
        List<Document> answers = Document.parse("{\"answers\":" + canned + "}").getList("answers", Document.class);
        client = MongoClients.create(mongoUri);
        var log = client.getDatabase(db).getCollection("e2e_geocoding");
        AtomicInteger next = new AtomicInteger();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
        server.createContext("/", exchange -> {
            log.insertOne(new Document("method", exchange.getRequestMethod())
                    .append("url", exchange.getRequestURI().toString()));
            Document answer = answers.get(next.getAndIncrement() % answers.size());
            byte[] bytes = (answer.containsKey("raw")
                            ? answer.getString("raw")
                            : answer.get("body", Document.class).toJson())
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(answer.getInteger("status"), bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
    }

    @Override
    public void close() {
        server.stop(0);
        client.close();
    }
}
