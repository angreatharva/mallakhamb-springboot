# Error handling

Owns: how code fails, and what the client sees when it does.

- Throw the platform exceptions (`ValidationException`, `NotFoundException`, `AuthorizationException`, `ConflictException`, `BusinessRuleException`, `ExternalServiceException`) with an `ErrorCode` and a `MessageKey`. The HTTP status comes from the `ErrorCode`.
- `GlobalExceptionHandler` in `platform.web` is the only place that turns an exception into a response. Controllers and services never build an error response.
- Never catch and ignore. Never catch `Exception` or `Throwable` except at the platform boundary (the handler, `SideEffects.run`, scheduled-job runners).
- Catch a specific exception only to translate it (for example a duplicate-key error into "retry", recipe P5) or to add context; rethrow with the cause attached.
- Error codes, messages and statuses copy Node exactly. If Node answers with a code, status or message that isn't in the catalogues, it's a generator gap: record `pack-gap` (the catalogue must hold the union: finding F14).
- Values Node sends inside `error.details` (`reason`, or `code` for edit limits) come from `ErrorDetailValue`, never a string.
- Validation messages come from `messages.properties` through `MessageKey`, with the same text Node sends.
- Internal details (stack traces, Mongo errors, class names) never reach the response body.
