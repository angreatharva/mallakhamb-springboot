# Realtime conventions

Owns: Socket.IO. Design and the event matrix: `docs/springboot-migration/03-REALTIME.md`
(the spike results that shaped these rules are §3.1).

- Server: `com.socketio4j:netty-socketio-core`, started and stopped by our own `SmartLifecycle` bean (the starter is not used). It stops before the web server.
- Business modules depend only on `RealtimePublisher`; nothing outside `realtime.socketio` imports the library.
- Outbound payloads are ordered maps built in Node's key order (the contract compares frames key for key); `RealtimeEvent` names them. Inbound payloads are read as Node reads them (a missing key is undefined, a `null` is a value).
- Room ids the server builds come only from `Rooms`. Inbound room ids are taken as Node takes them: any non-empty string (a judge may join a room that is not a scoring room, as in Node); the authorisation is what refuses.
- Publish only after the database write succeeds, through `SideEffects.run` (recipe P6). A publish failure never fails the request.
- The library's `JsonSupport` writes plain values (maps, lists, scalars) with `JsJson`, so frames are `JSON.stringify`'s: `null` fields kept, `9` not `9.0`, dates as ISO strings (finding F12). Its own packets stay on its Jackson 2 mapper.

## Connection and auth

- The Origin allow-list is checked in the `AuthorizationListener` (the HTTP handshake). A request with no Origin is allowed, as in Node.
- The token is checked in the namespace `AuthTokenListener` (the v4 CONNECT packet): `auth.token`, else the role cookie named by `auth.userType`. A refusal returns CONNECT_ERROR `{ message }` with Node's text (finding F9).
- Work Node does on `connection` (session registry, judge auto-join, seat cache) starts on authentication success, never in a connect listener: that fires before the token check (finding F10). It is queued on the Netty loop behind the CONNECT reply (an event sent before that reply is dropped by the client), then runs on a virtual thread.
- No `io` session cookie, as Node: `NoSessionCookie` drops netty-socketio's `Set-Cookie: io` and the inbound `io` header and cookie, from which it would otherwise reuse a session id (a reconnecting browser churns, a client picks its own id; K149).
- The server runs on its own port, `SOCKET_PORT` (Caddy sends `/socket.io/*` there); with no port set it does not start (tests and tools that don't need it).
- Websocket compression stays off (Node's `perMessageDeflate: false`); with it on, the 1 MB message limit doesn't hold (finding F11). Limits: 1 MB frame and HTTP body.
- Handlers never block the Netty event loop: they hand off to a virtual thread per socket, behind a semaphore. A socket's events are handled in the order they came (one queue per socket), as Node starts them; different sockets run in parallel.
- Business modules publish through `RealtimePublisher` (`toRoom`, `toRooms` once per socket, `toUser` by the token's string id, `toAll`) after their write; a publish never throws into the write.
- Single instance, in-memory state (ADR-006). No Redis or broker without a decision.
