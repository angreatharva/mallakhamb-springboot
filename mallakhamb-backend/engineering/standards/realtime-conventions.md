# Realtime conventions

Owns: Socket.IO. Design and the event matrix: `docs/springboot-migration/03-REALTIME.md`
(the spike results that shaped these rules are §3.1).

- Server: `com.socketio4j:netty-socketio-core`, started and stopped by our own `SmartLifecycle` bean (the starter is not used). It stops before the web server.
- Business modules depend only on `RealtimePublisher`; nothing outside `realtime.socketio` imports the library.
- Every outbound event is a `RealtimeMessage` record that carries its `RealtimeEvent`. Inbound payloads are validated records.
- Room ids come only from `Rooms`; inbound room ids are parsed by `Rooms.parse`, which rejects anything it couldn't have produced.
- Publish only after the database write succeeds, through `SideEffects.run` (recipe P6). A publish failure never fails the request.
- Payloads are converted to plain maps, lists and scalars with the app's Jackson 3 mapper before the library sees them, so `null` fields are kept and numbers and dates render as on HTTP (finding F12).

## Connection and auth

- The Origin allow-list is checked in the `AuthorizationListener` (the HTTP handshake). A request with no Origin is allowed, as in Node.
- The token is checked in the namespace `AuthTokenListener` (the v4 CONNECT packet): `auth.token`, else the role cookie named by `auth.userType`. A refusal returns CONNECT_ERROR `{ message }` with Node's text (finding F9).
- Work Node does on `connection` (session registry, judge auto-join, seat cache) runs on authentication success, never in a connect listener: that fires before the token check (finding F10).
- Websocket compression stays off (Node's `perMessageDeflate: false`); with it on, the 1 MB message limit doesn't hold (finding F11). Limits: 1 MB frame and HTTP body.
- Handlers never block the Netty event loop: they hand off to virtual threads behind a semaphore.
- Single instance, in-memory state (ADR-006). No Redis or broker without a decision.
