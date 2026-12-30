package com.mallakhamb.realtime.socketio;

import com.mallakhamb.engines.js.Js;
import com.mallakhamb.platform.access.CompetitionLock;
import com.mallakhamb.platform.config.AppProperties;
import com.mallakhamb.platform.json.JsJson;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.metrics.Metrics;
import com.mallakhamb.platform.mongo.MongooseCompat;
import com.mallakhamb.platform.security.auth.SessionRevocations;
import com.mallakhamb.platform.security.auth.TokenService;
import com.mallakhamb.platform.security.auth.UserDirectory;
import com.mallakhamb.realtime.api.Rooms;
import com.socketio4j.socketio.Configuration;
import com.socketio4j.socketio.SocketIOChannelInitializer;
import com.socketio4j.socketio.SocketIOClient;
import com.socketio4j.socketio.namespace.Namespace;
import io.netty.channel.ChannelPipeline;
import java.time.Clock;
import java.time.Instant;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import org.bson.Document;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.SmartLifecycle;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Component;

/**
 * socket.manager.js with scoring.handler.js and notification.handler.js's room events, on netty-socketio (ADR-003).
 * Runs on its own port ({@code SOCKET_PORT}; Caddy sends {@code /socket.io/*} there); with none set it does not start.
 * Handlers run on virtual threads behind a semaphore, off the Netty loop (S11); websocket compression stays off so
 * the 1 MB limit holds (S13).
 */
@Component
public class SocketIoServer implements SmartLifecycle, com.mallakhamb.realtime.api.RealtimePublisher {

    private static final Logger log = LoggerFactory.getLogger(SocketIoServer.class);
    private static final int ONE_MB = 1_000_000;

    /** One handler's refusal: Node's {@code throw new Error(message)}, sent back as {@code error}. */
    static final class Refusal extends RuntimeException {
        private static final long serialVersionUID = 1L;

        Refusal(String message) {
            super(message, null, false, false);
        }
    }

    @FunctionalInterface
    interface Handler {
        void handle(SocketIOClient client, Map<?, ?> data);
    }

    private final int port;
    private final AppProperties properties;
    private final TokenService tokens;
    private final SessionRevocations revocations;
    private final UserDirectory users;
    private final MongoTemplate mongo;
    private final MongooseCompat compat;
    private final Clock clock;
    private final JudgeSeats seats;
    private final Metrics metrics;
    private final Semaphore permits = new Semaphore(64);
    private final Map<String, Set<UUID>> sessionsByUser = new ConcurrentHashMap<>();
    private final Map<UUID, JudgeSeats.Cache> judgeCaches = new ConcurrentHashMap<>();
    // one queue per socket: its events are handled in the order they came, as Node starts them
    private final Map<UUID, ExecutorService> queues = new ConcurrentHashMap<>();
    private volatile com.socketio4j.socketio.@Nullable SocketIOServer server;

    public SocketIoServer(
            @Value("${SOCKET_PORT:0}") int port,
            AppProperties properties,
            TokenService tokens,
            SessionRevocations revocations,
            UserDirectory users,
            MongoTemplate mongo,
            MongooseCompat compat,
            Clock clock,
            Metrics metrics) {
        this.metrics = metrics;
        this.port = port;
        this.properties = properties;
        this.tokens = tokens;
        this.revocations = revocations;
        this.users = users;
        this.mongo = mongo;
        this.compat = compat;
        this.clock = clock;
        this.seats = new JudgeSeats(mongo, compat);
    }

    // ---- lifecycle

    @Override
    public synchronized void start() {
        if (server != null || port <= 0) {
            if (port <= 0) {
                log.atInfo().log("Socket.IO not started: no SOCKET_PORT");
            }
            return;
        }
        Configuration config = new Configuration();
        config.setHostname("0.0.0.0");
        config.setPort(port);
        config.setPingInterval(25_000);
        config.setPingTimeout(5_000);
        config.setFirstDataTimeout(10_000); // connectTimeout
        config.setMaxFramePayloadLength(ONE_MB);
        config.setMaxHttpContentLength(ONE_MB);
        config.setWebsocketCompression(false); // perMessageDeflate: false (S13)
        config.setHttpCompression(false);
        config.setOrigin(null); // echo the request Origin; the allow-list is checked at the handshake (S2, S3)
        SocketAuthenticator authenticator = new SocketAuthenticator(
                properties.server().nodeEnv(),
                properties.server().corsOrigins(),
                tokens,
                revocations,
                users,
                this::afterConnect);
        config.setAuthorizationListener(authenticator);
        config.setJsonSupport(new NodeJsonSupport());
        com.socketio4j.socketio.SocketIOServer s = new com.socketio4j.socketio.SocketIOServer(config);
        s.setPipelineFactory(new SocketIOChannelInitializer() {
            @Override
            protected void addSocketioHandlers(ChannelPipeline pipeline) {
                super.addSocketioHandlers(pipeline);
                pipeline.addBefore(AUTHORIZE_HANDLER, "noSessionCookie", NoSessionCookie.INSTANCE);
            }
        });
        s.getNamespace(Namespace.DEFAULT_NAME).addAuthTokenListener(authenticator);
        s.addDisconnectListener(this::onDisconnected);

        on(s, "join_scoring_room", this::joinScoringRoom);
        on(s, "leave_scoring_room", this::leaveScoringRoom);
        on(s, "score_update", this::scoreUpdate);
        on(s, "scores_saved", this::scoresSaved);
        on(s, "time_record", this::timeRecord);
        on(s, "time_received", this::timeReceived);
        on(s, "join_competition_room", this::joinCompetitionRoom);
        on(s, "leave_competition_room", this::leaveCompetitionRoom);
        s.start();
        server = s;
        metrics.socketRooms(() -> roomCount(s));
        log.atInfo().addKeyValue("port", port).log("Socket.IO server initialized");
    }

    /** Rooms in use, without the namespace's own room and each socket's own (socket.manager.js setRoomsSource). */
    private static int roomCount(com.socketio4j.socketio.SocketIOServer s) {
        Set<String> rooms = new java.util.HashSet<>();
        Set<String> own = new java.util.HashSet<>();
        for (SocketIOClient c : s.getAllClients()) {
            own.add(c.getSessionId().toString());
            rooms.addAll(c.getAllRooms());
        }
        rooms.removeAll(own);
        rooms.remove(Namespace.DEFAULT_NAME);
        return rooms.size();
    }

    @Override
    public synchronized void stop() {
        com.socketio4j.socketio.SocketIOServer s = server;
        server = null;
        if (s != null) {
            s.stop();
            sessionsByUser.clear();
            judgeCaches.clear();
            log.atInfo().log("Socket.IO server closed");
        }
    }

    @Override
    public boolean isRunning() {
        return server != null;
    }

    // ---- connection

    private static @Nullable String userId(SocketIOClient c) {
        return c.get(SocketAuthenticator.USER_ID);
    }

    private static @Nullable String userType(SocketIOClient c) {
        return c.get(SocketAuthenticator.USER_TYPE);
    }

    private static @Nullable String competitionId(SocketIOClient c) {
        return c.get(SocketAuthenticator.COMPETITION_ID);
    }

    /**
     * The token check runs on the Netty loop and sends the CONNECT reply after it returns: Node's connection work is
     * queued on that loop behind the reply (an event sent before it would be dropped by the client), then runs off it.
     */
    private void afterConnect(SocketIOClient client) {
        io.netty.util.concurrent.EventExecutor loop = io.netty.util.internal.ThreadExecutorMap.currentExecutor();
        Runnable work = () -> queue(client).execute(() -> {
            try {
                onConnected(client);
            } catch (RuntimeException e) {
                log.atError().setCause(e).log("Socket connection setup failed");
            }
        });
        if (loop != null) {
            loop.execute(work);
        } else {
            work.run();
        }
    }

    /** {@code handleConnection}: the user's sessions, a judge's seats joined, the token's competition joined. */
    private void onConnected(SocketIOClient client) {
        metrics.socketConnected();
        String user = userId(client);
        sessionsByUser
                .computeIfAbsent(String.valueOf(user), k -> ConcurrentHashMap.newKeySet())
                .add(client.getSessionId());
        if ("judge".equals(userType(client)) && user != null) {
            autoJoinJudge(client, user);
        }
        String competition = competitionId(client);
        if (competition != null) {
            client.joinRoom(Rooms.COMPETITION_PREFIX + competition);
        }
    }

    private ExecutorService queue(SocketIOClient client) {
        return queues.computeIfAbsent(
                client.getSessionId(),
                k -> Executors.newSingleThreadExecutor(Thread.ofVirtual().factory()));
    }

    private void onDisconnected(SocketIOClient client) {
        metrics.socketDisconnected();
        judgeCaches.remove(client.getSessionId());
        ExecutorService q = queues.remove(client.getSessionId());
        if (q != null) {
            q.shutdown();
        }
        String user = String.valueOf(userId(client));
        Set<UUID> ids = sessionsByUser.get(user);
        if (ids != null) {
            ids.remove(client.getSessionId());
            if (ids.isEmpty()) {
                sessionsByUser.remove(user);
            }
        }
    }

    private JudgeSeats.Cache cache(SocketIOClient client) {
        return judgeCaches.computeIfAbsent(client.getSessionId(), k -> seats.load(String.valueOf(userId(client))));
    }

    /** {@code autoJoinJudgeRoom}: every seat's rooms, one {@code room_joined} per seat and competition type. */
    private void autoJoinJudge(SocketIOClient client, String user) {
        try {
            JudgeSeats.Cache cache = seats.load(user);
            judgeCaches.put(client.getSessionId(), cache);
            for (JudgeSeats.Seat seat : cache.seats()) {
                if (!JsValues.truthy(seat.gender()) || !JsValues.truthy(seat.ageGroup())) {
                    continue;
                }
                for (Object type : JudgeSeats.types(seat.competitionTypes())) {
                    List<String> rooms = Rooms.scoringRoomIds(
                            JudgeSeats.str(seat.gender()), JudgeSeats.str(seat.ageGroup()), JudgeSeats.str(type));
                    rooms.forEach(client::joinRoom);
                    Map<String, Object> assignment = new LinkedHashMap<>();
                    assignment.put("gender", seat.gender());
                    assignment.put("ageGroup", seat.ageGroup());
                    assignment.put("competitionType", type);
                    if (seat.hasApparatus()) {
                        assignment.put("apparatus", seat.apparatus());
                    }
                    assignment.put(
                            "judgeType", JsValues.truthy(seat.judgeType()) ? seat.judgeType() : cache.judgeType());
                    Map<String, Object> joined = new LinkedHashMap<>();
                    joined.put("roomId", rooms.get(0));
                    joined.put("message", "Automatically joined your assigned scoring room");
                    joined.put("assignment", assignment);
                    client.sendEvent("room_joined", joined);
                }
            }
        } catch (RuntimeException e) {
            log.atError().setCause(e).log("Error auto-joining judge to room");
        }
    }

    // ---- dispatch

    /** {@code registerSocketEvents}: a handler's error goes back as {@code error} with the event's name. */
    private void on(com.socketio4j.socketio.SocketIOServer s, String event, Handler handler) {
        s.addEventListener(
                event,
                Object.class,
                (client, data, ack) -> queue(client).execute(() -> {
                    var done = metrics.socketEvent(event);
                    boolean failed = false;
                    try {
                        permits.acquire();
                        try {
                            handler.handle(client, data instanceof Map<?, ?> m ? m : Map.of());
                        } finally {
                            permits.release();
                        }
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    } catch (RuntimeException e) {
                        failed = true;
                        if (!(e instanceof Refusal)) {
                            log.atError()
                                    .setCause(e)
                                    .addKeyValue("eventName", event)
                                    .log("Socket event handler error");
                        }
                        Map<String, Object> error = new LinkedHashMap<>();
                        error.put(
                                "message",
                                e.getMessage() == null ? "An error occurred processing your request" : e.getMessage());
                        error.put("eventName", event);
                        client.sendEvent("error", error);
                    } finally {
                        done.accept(failed);
                    }
                }));
    }

    @FunctionalInterface
    private interface RoomCheck {
        boolean allows(SocketIOClient client, String roomId);
    }

    /** {@code joinRoom(socket, roomId, validator)}: a refusal is an {@code error} with {@code action: join_room}. */
    private boolean joinRoom(SocketIOClient client, @Nullable Object roomId, RoomCheck check) {
        try {
            if (!(roomId instanceof String room) || room.isEmpty()) {
                throw new Refusal("Invalid room ID");
            }
            if (!check.allows(client, room)) {
                throw new Refusal("Not authorized to join this room");
            }
            client.joinRoom(room);
            return true;
        } catch (RuntimeException e) {
            Map<String, Object> error = new LinkedHashMap<>();
            error.put("message", e.getMessage());
            error.put("action", "join_room");
            error.put("roomId", roomId);
            client.sendEvent("error", error);
            return false;
        }
    }

    private boolean isStaff(SocketIOClient client) {
        return "admin".equals(userType(client)) || "superadmin".equals(userType(client));
    }

    private boolean judgeAuthorized(SocketIOClient client, @Nullable Object roomId) {
        return JsValues.truthy(roomId) && cache(client).roomIds().contains(JsValues.string(roomId));
    }

    private Map<String, Object> message(String roomId, String text) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("roomId", roomId);
        m.put("message", text);
        return m;
    }

    private String now() {
        return JsJson.isoString(clock.millis());
    }

    // ---- scoring.handler.js

    private void joinScoringRoom(SocketIOClient client, Map<?, ?> data) {
        Object roomId = data.get("roomId");
        if (!JsValues.truthy(roomId)) {
            throw new Refusal("Room ID required");
        }
        boolean joined = joinRoom(client, roomId, (c, room) -> {
            if (isStaff(c)) {
                return true;
            }
            if (!"judge".equals(userType(c))) {
                return false;
            }
            return !room.startsWith(Rooms.SCORING_PREFIX) || judgeAuthorized(c, room);
        });
        if (joined) {
            client.sendEvent("room_joined", message(JsValues.string(roomId), "Successfully joined scoring room"));
        }
    }

    private void leaveScoringRoom(SocketIOClient client, Map<?, ?> data) {
        Object roomId = data.get("roomId");
        if (!JsValues.truthy(roomId)) {
            throw new Refusal("Room ID required");
        }
        client.leaveRoom(JsValues.string(roomId));
        client.sendEvent("room_left", message(JsValues.string(roomId), "Successfully left scoring room"));
    }

    /** {@code assertCompetitionUnlocked(socket)}: a write to a closed meet is refused, but for a super admin. */
    private void assertUnlocked(SocketIOClient client) {
        if ("superadmin".equals(userType(client))) {
            return;
        }
        String competition = competitionId(client);
        if (competition == null) {
            return;
        }
        Document meet;
        try {
            meet = compat.findOne(
                    mongo.getDb(),
                    "Competition",
                    compat.notDeleted("Competition", Map.of("_id", competition)),
                    "name endDate");
        } catch (RuntimeException e) {
            log.atWarn().addKeyValue("error", e.getMessage()).log("Competition lock: could not read competition");
            return;
        }
        Instant at = meet == null ? null : CompetitionLock.lockInstant(meet.get("endDate"));
        if (meet == null || at == null || !clock.instant().isAfter(at)) {
            return;
        }
        String name = JsValues.truthy(meet.get("name"))
                ? "\"" + JsValues.string(meet.get("name")) + "\""
                : "This competition";
        throw new Refusal(name + " closed at the end of " + at.toString().substring(0, 10)
                + " and is now locked. Only a super admin can make further changes.");
    }

    /** Socket.IO's {@code socket.to(room).emit}: everyone in the room but the sender. */
    private void toRoomExcept(SocketIOClient sender, String room, String event, Object payload) {
        var s = server;
        if (s != null) {
            s.getRoomOperations(room).sendEvent(event, sender, payload);
        }
    }

    /** A publish failure is logged and dropped: it never fails the write that caused it. */
    private void safely(String event, Runnable send) {
        try {
            send.run();
        } catch (RuntimeException e) {
            log.atError().setCause(e).addKeyValue("eventName", event).log("Socket emit failed");
        }
    }

    @Override
    public void toRoom(String room, String event, Map<String, ?> payload) {
        var s = server;
        if (s != null) {
            safely(event, () -> s.getRoomOperations(room).sendEvent(event, payload));
        }
    }

    @Override
    public void toRooms(Collection<String> rooms, String event, Map<String, ?> payload) {
        var s = server;
        if (s == null) {
            return;
        }
        safely(event, () -> {
            Set<SocketIOClient> targets = new LinkedHashSet<>();
            new LinkedHashSet<>(rooms)
                    .forEach(room -> targets.addAll(s.getRoomOperations(room).getClients()));
            targets.forEach(t -> t.sendEvent(event, payload));
        });
    }

    @Override
    public void toUser(String user, String event, Map<String, ?> payload) {
        var s = server;
        if (s == null) {
            return;
        }
        safely(event, () -> {
            for (UUID id : sessionsByUser.getOrDefault(user, Set.of())) {
                SocketIOClient c = s.getClient(id);
                if (c != null) {
                    c.sendEvent(event, payload);
                }
            }
        });
    }

    @Override
    public void toAll(String event, Map<String, ?> payload) {
        var s = server;
        if (s != null) {
            safely(event, () -> s.getBroadcastOperations().sendEvent(event, payload));
        }
    }

    private void bothForms(String roomId, java.util.function.Consumer<String> send) {
        send.accept(roomId);
        Optional<String> alt = Rooms.alternate(roomId);
        if (alt.isPresent() && !alt.get().equals(roomId)) {
            send.accept(alt.get());
        }
    }

    private void scoreUpdate(SocketIOClient client, Map<?, ?> data) {
        if (!"judge".equals(userType(client))) {
            throw new Refusal("Only judges can update scores");
        }
        assertUnlocked(client);
        Object roomId = data.get("roomId");
        Object playerId = data.get("playerId");
        Object judgeType = data.get("judgeType");
        if (!JsValues.truthy(roomId)
                || !JsValues.truthy(playerId)
                || !JsValues.truthy(judgeType)
                || !data.containsKey("score")) {
            throw new Refusal("Missing required fields: roomId, playerId, judgeType, score");
        }
        String room = JsValues.string(roomId);
        if (room.startsWith(Rooms.SCORING_PREFIX)) {
            if (!judgeAuthorized(client, room)) {
                throw new Refusal("Not authorized to score in this category");
            }
        } else if (!seats.canScore(String.valueOf(userId(client)), room.split("_", -1)[0])) {
            throw new Refusal("Not authorized to score in this competition");
        }
        JudgeSeats.Cache cache = cache(client);
        Object byRoom = cache.judgeTypeByRoom().get(room);
        Object assigned =
                JsValues.truthy(byRoom) ? byRoom : JsValues.truthy(cache.judgeType()) ? cache.judgeType() : null;
        if (JsValues.truthy(data.get("overrideBySenior"))
                && assigned != null
                && !Js.strictEquals(judgeType, assigned)) {
            throw new Refusal("A judge can only change their own score");
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("playerId", playerId);
        if (data.containsKey("playerName")) {
            payload.put("playerName", data.get("playerName"));
        }
        payload.put("judgeType", assigned != null ? assigned : judgeType);
        payload.put("judgeNo", JsValues.truthy(data.get("judgeNo")) ? data.get("judgeNo") : null);
        payload.put("score", data.get("score"));
        if (data.containsKey("breakdown")) {
            payload.put("breakdown", data.get("breakdown"));
        }
        payload.put("teamId", JsValues.truthy(data.get("teamId")) ? data.get("teamId") : null);
        payload.put("judgeId", userId(client));
        payload.put("apparatus", JsValues.truthy(data.get("apparatus")) ? data.get("apparatus") : null);
        payload.put("timestamp", now());
        bothForms(room, r -> toRoomExcept(client, r, "score_updated", payload));
        Map<String, Object> saved = new LinkedHashMap<>();
        saved.put("playerId", playerId);
        saved.put("teamId", JsValues.truthy(data.get("teamId")) ? data.get("teamId") : null);
        saved.put("score", data.get("score"));
        saved.put("broadcast", true);
        client.sendEvent("score_saved", saved);
    }

    private void timeRecord(SocketIOClient client, Map<?, ?> data) {
        if (!"judge".equals(userType(client))) {
            throw new Refusal("Only a Time Keeper can record a time");
        }
        assertUnlocked(client);
        Object roomId = data.get("roomId");
        Object playerId = data.get("playerId");
        double seconds = Js.toNumber(data.containsKey("seconds") ? data.get("seconds") : Js.UNDEFINED);
        if (!JsValues.truthy(roomId)
                || !JsValues.string(roomId).startsWith(Rooms.SCORING_PREFIX)
                || !JsValues.truthy(playerId)) {
            throw new Refusal("Missing required fields: roomId, playerId");
        }
        if (Double.isNaN(seconds)
                || seconds != Math.rint(seconds)
                || Double.isInfinite(seconds)
                || seconds < 0
                || seconds > 3600) {
            throw new Refusal("Time must be a whole number of seconds");
        }
        // how often and how long the stopwatch was held; older Time Keeper screens send neither
        double pauses = Js.toNumber(data.get("pauses") == null ? 0.0 : data.get("pauses"));
        double pausedSeconds = Js.toNumber(data.get("pausedSeconds") == null ? 0.0 : data.get("pausedSeconds"));
        if (pauses != Math.rint(pauses)
                || Double.isInfinite(pauses)
                || pauses < 0
                || pauses > 1000
                || pausedSeconds != Math.rint(pausedSeconds)
                || Double.isInfinite(pausedSeconds)
                || pausedSeconds < 0
                || pausedSeconds > 3600) {
            throw new Refusal("Pauses must be whole numbers");
        }
        String room = JsValues.string(roomId);
        Set<Object> types = cache(client).judgeTypesByRoom().get(room);
        if (!judgeAuthorized(client, room) || types == null || !types.contains("Time Keeper")) {
            throw new Refusal("Only the Time Keeper of this category can record a time");
        }
        Object name = cache(client).judgeName();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("playerId", playerId);
        payload.put("teamId", JsValues.truthy(data.get("teamId")) ? data.get("teamId") : null);
        payload.put("apparatus", JsValues.truthy(data.get("apparatus")) ? data.get("apparatus") : null);
        payload.put("seconds", seconds);
        payload.put("pauses", pauses);
        payload.put("pausedSeconds", pausedSeconds);
        payload.put("timeKeeperName", JsValues.truthy(name) ? name : null);
        payload.put("recordedBy", userId(client));
        payload.put("timestamp", now());
        bothForms(room, r -> toRoomExcept(client, r, "time_recorded", payload));
        // only for a page opened before time_received existed: relaying is not receiving
        Map<String, Object> ack = new LinkedHashMap<>(payload);
        ack.put("ack", true);
        client.sendEvent("time_recorded", ack);
    }

    /** The Scorer's sheet took a time: tell the Time Keeper's screen. */
    private void timeReceived(SocketIOClient client, Map<?, ?> data) {
        Object roomId = data.get("roomId");
        Object playerId = data.get("playerId");
        if (!JsValues.truthy(roomId)
                || !JsValues.string(roomId).startsWith(Rooms.SCORING_PREFIX)
                || !JsValues.truthy(playerId)
                || !(data.get("seconds") instanceof Number seconds)
                || Double.isInfinite(seconds.doubleValue())
                || seconds.doubleValue() != Math.rint(seconds.doubleValue())) {
            throw new Refusal("Missing required fields: roomId, playerId, seconds");
        }
        String room = JsValues.string(roomId);
        Set<Object> types = cache(client).judgeTypesByRoom().get(room);
        if (!"judge".equals(userType(client))
                || !judgeAuthorized(client, room)
                || types == null
                || !types.contains("Scorer")) {
            throw new Refusal("Only the Scorer of this category can confirm a time");
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("playerId", playerId);
        payload.put("teamId", JsValues.truthy(data.get("teamId")) ? data.get("teamId") : null);
        payload.put("apparatus", JsValues.truthy(data.get("apparatus")) ? data.get("apparatus") : null);
        payload.put("seconds", seconds);
        bothForms(room, r -> toRoomExcept(client, r, "time_received", payload));
    }

    private void scoresSaved(SocketIOClient client, Map<?, ?> data) {
        String type = userType(client);
        if (!"judge".equals(type) && !isStaff(client)) {
            throw new Refusal("Not authorized to save scores");
        }
        assertUnlocked(client);
        Object roomId = data.get("roomId");
        if (!JsValues.truthy(roomId)
                || !JsValues.truthy(data.get("playerId"))
                || !JsValues.truthy(data.get("scores"))) {
            throw new Refusal("Missing required fields: roomId, playerId, scores");
        }
        String room = JsValues.string(roomId);
        // as in Node: the "competition" is the room id's first part ("scoring"), so a judge is never allowed here
        if ("judge".equals(type) && !seats.canScore(String.valueOf(userId(client)), room.split("_", -1)[0])) {
            throw new Refusal("Not authorized to save scores in this competition");
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("playerId", data.get("playerId"));
        payload.put("scores", data.get("scores"));
        payload.put("savedBy", userId(client));
        payload.put("savedByType", type);
        payload.put("timestamp", now());
        bothForms(room, r -> toRoom(r, "scores_saved_notification", payload));
    }

    // ---- notification.handler.js

    private void joinCompetitionRoom(SocketIOClient client, Map<?, ?> data) {
        Object competition = data.get("competitionId");
        if (!JsValues.truthy(competition)) {
            throw new Refusal("competitionId required");
        }
        String room = Rooms.COMPETITION_PREFIX + JsValues.string(competition);
        boolean joined = joinRoom(
                client,
                room,
                (c, r) -> isStaff(c) || JsValues.string(competition).equals(competitionId(c)));
        if (joined) {
            client.sendEvent("room_joined", message(room, "Joined competition room"));
        }
    }

    private void leaveCompetitionRoom(SocketIOClient client, Map<?, ?> data) {
        Object competition = data.get("competitionId");
        if (!JsValues.truthy(competition)) {
            throw new Refusal("competitionId required");
        }
        String room = Rooms.COMPETITION_PREFIX + JsValues.string(competition);
        client.leaveRoom(room);
        client.sendEvent("room_left", message(room, "Left competition room"));
    }
}
