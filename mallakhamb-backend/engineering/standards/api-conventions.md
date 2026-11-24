# API conventions

Owns: what goes over HTTP. The React app's contract doesn't change (CLAUDE.md);
the full compatibility rules are in `docs/springboot-migration/02-TARGET-ARCHITECTURE.md` §7,
and every operation is listed in `docs/springboot-migration/API-MATRIX.md` (298).

- Every route answers at both `/api/...` and `/api/v1/...`, identically.
- Responses use the `{ success, data | error }` envelope through `ApiEnvelope`; never a bare body.
- Controllers are generated from the Node routes (recipe P0). Don't hand-write one, and don't add a route that Node doesn't have without an owner decision.
- Request bodies are `<Thing>Request` records with Bean Validation constraints whose messages are `MessageKey`s.
- Never return a `*Document`. Use the generated `Response.from(Document)`; a composed response gets a `*Mapper` in `web`. The record's fields are the PII allow-list: a field Node doesn't send isn't added.
- Numbers on the wire render as JS does (`9` not `9.0`; shortest round-trip) through `JsNumberSerializer`. Strings Node produces with `toFixed` stay strings.
- Dates on the wire are ISO-8601 UTC with milliseconds, as `Date.toJSON()` writes them.
- Field order, `null` versus absent, and empty arrays follow the twin-run recording, not taste.
- A change any client could notice (a field, a status, a message, a route) needs the owner and a row in API-MATRIX's "Frontend change" column.
