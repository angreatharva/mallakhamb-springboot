package com.mallakhamb.testing;

import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoDatabase;
import java.io.IOException;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;
import org.bson.Document;
import org.jspecify.annotations.Nullable;

/**
 * A throwaway mongod for one test class: 127.0.0.1 on a port of its own (never 27017), data in a temp directory,
 * killed and removed when the next test class starts its own (test classes run one at a time in one fork) or when
 * the JVM exits. Tests only ever use twin_test_* databases on it.
 */
public final class PrivateMongod {

    /** The one still running: ~90 classes each keeping theirs until JVM exit ran an 8 GB machine out of memory. */
    private static @Nullable Runnable stopPrevious;

    private final int port;

    private PrivateMongod(int port) {
        this.port = port;
    }

    /** The mongod binary, or null (the test is then skipped). */
    public static @Nullable Path binary() {
        return Stream.of(
                        System.getenv("TWINRUN_MONGOD"),
                        "C:\\Program Files\\MongoDB\\Server\\8.2\\bin\\mongod.exe",
                        "/usr/bin/mongod",
                        "/usr/local/bin/mongod")
                .filter(p -> p != null && Files.isRegularFile(Path.of(p)))
                .map(Path::of)
                .findFirst()
                .orElse(null);
    }

    public static boolean open(int port) {
        try (Socket s = new Socket(InetAddress.getLoopbackAddress(), port)) {
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    /** Starts mongod on {@code port}; fails if the port is taken or there is no binary. */
    public static PrivateMongod start(int port) throws IOException, InterruptedException {
        return start(port, List.of());
    }

    /** As {@link #start}, a one-member replica set as the port kit runs Node on: what a transaction needs. */
    public static PrivateMongod startReplicaSet(int port) throws IOException, InterruptedException {
        PrivateMongod mongod = start(port, List.of("--replSet", "rs0"));
        try (MongoClient client = MongoClients.create("mongodb://127.0.0.1:" + port + "/?directConnection=true")) {
            MongoDatabase admin = client.getDatabase("admin");
            admin.runCommand(new Document(
                    "replSetInitiate",
                    new Document("_id", "rs0")
                            .append("members", List.of(new Document("_id", 0).append("host", "127.0.0.1:" + port)))));
            long deadline = System.currentTimeMillis() + 30_000;
            while (!admin.runCommand(new Document("hello", 1)).getBoolean("isWritablePrimary", false)) {
                if (System.currentTimeMillis() > deadline) {
                    throw new IllegalStateException("the replica set on " + port + " has no primary");
                }
                Thread.sleep(200);
            }
        }
        return mongod;
    }

    private static PrivateMongod start(int port, List<String> more) throws IOException, InterruptedException {
        if (port == 27017) {
            throw new IllegalArgumentException("27017 is the owner's MongoDB");
        }
        Path binary = binary();
        if (binary == null) {
            throw new IllegalStateException("no mongod binary (set TWINRUN_MONGOD)");
        }
        if (open(port)) {
            throw new IllegalStateException("something already listens on " + port);
        }
        synchronized (PrivateMongod.class) {
            if (stopPrevious != null) {
                stopPrevious.run();
                stopPrevious = null;
            }
        }
        Path dbPath = Files.createTempDirectory("twin-test-mongod-");
        List<String> command = new ArrayList<>(List.of(
                binary.toString(),
                "--port",
                String.valueOf(port),
                "--bind_ip",
                "127.0.0.1",
                "--dbpath",
                dbPath.toString(),
                "--setParameter",
                "ttlMonitorEnabled=false",
                "--quiet"));
        command.addAll(more);
        Process mongod = new ProcessBuilder(command)
                .redirectErrorStream(true)
                .redirectOutput(dbPath.resolve("mongod.log").toFile())
                .start();
        Runnable stop = () -> {
            mongod.destroy();
            try {
                mongod.waitFor();
                try (Stream<Path> files = Files.walk(dbPath)) {
                    files.sorted(Comparator.reverseOrder())
                            .forEach(p -> p.toFile().delete());
                }
            } catch (InterruptedException | IOException e) {
                // best effort: a temp directory left behind
            }
        };
        synchronized (PrivateMongod.class) {
            stopPrevious = stop;
        }
        Runtime.getRuntime().addShutdownHook(new Thread(stop));
        long deadline = System.currentTimeMillis() + 30_000;
        while (!open(port)) {
            if (!mongod.isAlive() || System.currentTimeMillis() > deadline) {
                throw new IllegalStateException("mongod did not start; see " + dbPath.resolve("mongod.log"));
            }
            Thread.sleep(200);
        }
        return new PrivateMongod(port);
    }

    public String uri(String database) {
        if (!database.startsWith("twin_test_")) {
            throw new IllegalArgumentException("tests use twin_test_* databases only");
        }
        return "mongodb://127.0.0.1:" + port + "/" + database + "?directConnection=true";
    }
}
