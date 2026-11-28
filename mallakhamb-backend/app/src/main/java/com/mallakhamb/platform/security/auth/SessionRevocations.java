package com.mallakhamb.platform.security.auth;

import com.mongodb.client.MongoCollection;
import com.mongodb.client.model.Filters;
import java.time.Clock;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.bson.BsonDateTime;
import org.bson.Document;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Logouts (services/auth/token-invalidation.service.js as production runs it: no REDIS_URL, so a process-wide map
 * written through to the {@code sessionrevocations} collection and loaded from it on first use). A token whose
 * {@code iat} is before the user's last logout is refused. Node and Java read and write the same collection, so a
 * logout survives the cutover; neither sees the other's new logouts until it restarts, as Node already behaves
 * across restarts of two processes (deploy/COMMON.md F17: one active server).
 */
public final class SessionRevocations {

    /** Where logouts are kept across restarts (bootstrap.js's store). */
    public interface Store {
        /** Deletes the expired records, returns the rest as user id and revocation time (ms). */
        java.util.List<Map.Entry<String, Long>> load(long nowMs);

        /** Upsert: the later revocation time, a new expiry. */
        void save(String userId, long revokedAtMs, long expiresAtMs);
    }

    /** The {@code sessionrevocations} collection, as Node's store reads and writes it. */
    public static Store mongo(
            com.mongodb.client.MongoDatabase db, com.mallakhamb.platform.mongo.MongooseCompat compat) {
        MongoCollection<Document> collection =
                db.getCollection(compat.model("SessionRevocation").collection());
        return new Store() {
            @Override
            public java.util.List<Map.Entry<String, Long>> load(long nowMs) {
                BsonDateTime now = new BsonDateTime(nowMs);
                collection.deleteMany(Filters.lte("expiresAt", now));
                java.util.List<Map.Entry<String, Long>> out = new java.util.ArrayList<>();
                for (Document d : collection.find(Filters.gt("expiresAt", now))) {
                    out.add(Map.entry(
                            String.valueOf(d.get("_id")),
                            d.get("revokedAt", java.util.Date.class).toInstant().toEpochMilli()));
                }
                return out;
            }

            @Override
            public void save(String userId, long revokedAtMs, long expiresAtMs) {
                // bootstrap.js's store: updateOne({ _id }, { $max: { revokedAt }, $set: { expiresAt } }, { upsert })
                compat.updateOne(
                        db,
                        "SessionRevocation",
                        Map.of("_id", userId),
                        new org.bson.Document(
                                        "$max",
                                        new org.bson.Document(
                                                "revokedAt",
                                                java.util.Date.from(java.time.Instant.ofEpochMilli(revokedAtMs))))
                                .append(
                                        "$set",
                                        new org.bson.Document(
                                                "expiresAt",
                                                java.util.Date.from(java.time.Instant.ofEpochMilli(expiresAtMs)))),
                        true);
            }
        };
    }

    static final long RETENTION_MS = 7L * 24 * 60 * 60 * 1000;
    private static final Logger log = LoggerFactory.getLogger(SessionRevocations.class);

    private final Store store;
    private final Clock clock;
    private final Map<String, Long> logouts = new ConcurrentHashMap<>();
    private volatile boolean hydrated;

    public SessionRevocations(Store store, Clock clock) {
        this.store = store;
        this.clock = clock;
    }

    /** {@code hydrate()}: once; expired records are deleted, the rest loaded (the latest per user kept). */
    private void hydrate() {
        if (hydrated) {
            return;
        }
        synchronized (this) {
            if (hydrated) {
                return;
            }
            try {
                int count = 0;
                for (Map.Entry<String, Long> e : store.load(clock.millis())) {
                    logouts.merge(e.getKey(), e.getValue(), Math::max);
                    count++;
                }
                log.atInfo().addKeyValue("count", count).log("Session revocations loaded");
            } catch (RuntimeException e) {
                log.atError().setCause(e).log("Could not load session revocations"); // Node logs and goes on
            }
            hydrated = true;
        }
    }

    /** {@code recordLogout(userId)}. */
    public void recordLogout(String userId) {
        long now = clock.millis();
        try {
            store.save(userId, now, now + RETENTION_MS);
        } catch (RuntimeException e) {
            log.atError().setCause(e).log("Could not persist session revocation");
        }
        logouts.put(userId, now);
    }

    /** {@code isTokenLoggedOut(userId, iat)}: issued before the last logout. */
    public boolean isLoggedOut(String userId, double issuedAtSeconds) {
        hydrate();
        Long at = logouts.get(userId);
        return at != null && at != 0 && issuedAtSeconds * 1000 < at;
    }

    /** {@code clearLogoutRecord(userId)}. */
    public void clear(String userId) {
        logouts.remove(userId);
    }
}
