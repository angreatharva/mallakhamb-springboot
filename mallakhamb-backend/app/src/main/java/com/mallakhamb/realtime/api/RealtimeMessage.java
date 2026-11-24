package com.mallakhamb.realtime.api;

/**
 * An outbound Socket.IO message: a record per event that carries its {@link RealtimeEvent}, so a payload can't go
 * out under the wrong name (03 §4). The records are generated from the Stage-1 socket recordings (payload types)
 * and generated/REALTIME-PAYLOADS.md (payload keys per emit site); this interface becomes sealed over them then.
 */
public interface RealtimeMessage {

    /** The event this message is sent as. */
    RealtimeEvent event();
}
