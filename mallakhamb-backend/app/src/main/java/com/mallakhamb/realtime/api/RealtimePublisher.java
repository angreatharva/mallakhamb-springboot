package com.mallakhamb.realtime.api;

import java.util.Collection;
import java.util.Map;

/**
 * What business modules send to sockets (03 §4), after their write has succeeded. A send never fails the caller: with
 * no server running, or a send that throws, it is logged and dropped, as Node's emits are.
 */
public interface RealtimePublisher {

    /** {@code io.to(room).emit(event, payload)}: everyone in the room. */
    void toRoom(String room, String event, Map<String, ?> payload);

    /** {@code emitToRooms}: once per socket across the rooms. */
    void toRooms(Collection<String> rooms, String event, Map<String, ?> payload);

    /** {@code emitToUser}: every session of the user. */
    void toUser(String userId, String event, Map<String, ?> payload);

    /** {@code io.emit}: everyone connected. */
    void toAll(String event, Map<String, ?> payload);
}
