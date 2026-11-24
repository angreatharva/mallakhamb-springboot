# Engineering standards: the single source

The rules for writing code in `mallakhamb-backend/`. **Each rule lives in exactly
one file below.** Other files, skills and agents link to it; they don't restate
it. (`npm test` in `tools/node` fails if a rule line appears twice.)

Rules that tools enforce (formatting, layering, forbidden calls, literal bans)
are enforced by Spotless, ArchUnit and the tests, and are listed here only so
you know where they come from. The design reasoning behind the rules is in
`docs/springboot-migration/` (02, 04, 08, 09); the standards don't repeat it.

| File | Owns | Read it when |
|---|---|---|
| [standards/architecture.md](standards/architecture.md) | Modules and layers, where behaviour goes, the shape of a use case, when to add an interface | Any change to `:app` |
| [standards/enums-and-types.md](standards/enums-and-types.md) | Which type or catalogue to use for every concept (the lookup table), enums, typed ids, value objects | Any change; first look-up for "how do I name X" |
| [standards/naming.md](standards/naming.md) | Names of methods, classes, records, constants | New classes or methods |
| [standards/java-style.md](standards/java-style.md) | Language features, formatting, comments, logging style | Any Java change |
| [standards/error-handling.md](standards/error-handling.md) | Exceptions, error codes, the error envelope | Code that can fail |
| [standards/api-conventions.md](standards/api-conventions.md) | Wire compatibility: envelope, routes, DTOs, numbers and dates on the wire | Controllers and response records |
| [standards/mongodb-conventions.md](standards/mongodb-conventions.md) | Collections, field paths, Mongoose compatibility, the two hard aggregates | Persistence code |
| [standards/realtime-conventions.md](standards/realtime-conventions.md) | Socket.IO events, rooms, auth, publishing | Anything that emits or handles socket events |
| [standards/security-conventions.md](standards/security-conventions.md) | Authorization, ownership, secrets, what never gets logged | Routes, auth, logs |
| [standards/testing-conventions.md](standards/testing-conventions.md) | Golden vectors and JS parity, differential tests, test layout | Tests, and every engine |
| [recipes.md](recipes.md) | The approved code shape for each recurring task (P0–P12) | Implementing a use case |

**Status (2026-11-24):** most catalogues the standards name (`ErrorCode`,
`MessageKey`, `ApiRoutes`, `*Fields`, `Rooms`, `Capability`, `JsNumber`, …)
are generated at milestone 2a and don't exist yet. Until then, a unit that
needs one stops with `needs-lead` (see [enums-and-types.md](standards/enums-and-types.md)).
