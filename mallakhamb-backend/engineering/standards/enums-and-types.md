# Types, enums and catalogues

Owns: which type or catalogue represents each concept, and the rules for enums,
typed ids and value objects. Design: `docs/springboot-migration/08-SINGLE-SOURCE-DESIGN.md`.

## Look it up, never spell it

| You need | Use | Never |
|---|---|---|
| A domain value (gender, seat, status, apparatus, level…) | the kernel `WireEnum` (`JudgeSeat.TIME_KEEPER`) | `"Time Keeper"` |
| An age group | the `AgeGroup` value type: COP brackets as constants, validated `Custom…` keys resolved against the competition (finding F7) | a closed enum, or `"Under14"` |
| A subset of values | the enum's named set (`JudgeSeat.EVALUATORS`) | re-listing the values |
| An id | the typed id (`TeamId`) | `ObjectId` or `String` in a signature |
| A category, panel, score identity, mark, money, time, email, login id, page | the value object (`Category`, `Mark`, `Money`, `PerformanceTime`, …) | loose fields and local parsing |
| An error | `ErrorCode` + `MessageKey` | a status number or message text |
| A socket event | a `RealtimeMessage` record | an event-name string |
| A room | `Rooms.scoring(category)` / `Rooms.competition(id)` | string concatenation |
| A Mongo field path | `<Doc>Fields.X` / `entrySet(...)` | a path string |
| A route path | `ApiRoutes.*` (generated) | a path string |
| Who may do it | `@Requires(Capability.X)`; ownership via `Ownership.*` | `role == …` / `userType == …` |
| A setting, limit or switch | an `AppProperties` field | `@Value`, `System.getenv`, a numeric literal |
| A COP number, table, wording or step order | the competition's `Rulebook` (09) or the engine | a numeric literal or copied text |
| The time | the injected `Clock` | `Instant.now()` |
| Rounding or JS-style rendering | `JsNumber` | `setScale`, `Math.round`, `String.format` |
| Ordering by a name (as Node's `localeCompare`) | the ICU collator in `platform.text` (finding F17) | `String.compareTo`, `Collator.getInstance()` |
| A cache, limiter, metric, audit action, email | `CacheName`, `RateLimitPolicy`, `MetricNames`, `AuditAction`, `EmailTemplate` | names as strings |

**If the thing you need isn't in a catalogue, don't create it locally.**
Record `needs-lead: add <concept> to <catalogue>` and stop the unit. The lead
adds it in the one place (usually by fixing a generator), and every module gets it.

## Enums

- The vocabulary enums and typed ids are generated into `kernel/src/generated/java` by `npm run gen:kernel` (from the Node reference and `tools/node/gen/kernel-spec.js`). Never edit a generated file: change the spec or the generator; `npm test` fails when the files and the generator disagree. Hand-written kernel code stays in `src/main/java`.

- Enum constants are clean Java (`TIME_KEEPER`); the wire value lives only in the constructor argument and is read through `wire()`.
- Never persist or send an ordinal, and never depend on declaration order unless the enum documents it (`rank`).
- Persisted and wire values are copied from Node byte for byte. A Node inconsistency is a row in `generated/VOCABULARY-DRIFT.md`, decided once, not patched in a module.
- Branch on an enum with an exhaustive `switch` and no `default`, or call the enum's own method (recipe P12).
- A state change is allowed only if the enum's `canMoveTo` says so (recipe P11).
- Values a user or the COP can change are data (rulebook, competition settings), never enum constants.

## Value objects and ids

- Records, validated in the compact constructor; invalid input throws the platform validation exception with a `MessageKey`.
- A value object owns its parsing and formatting. Nothing else parses a time string, an email or a mark.
- Typed ids wrap the hex string; conversion to `ObjectId` happens only in `platform.mongo`.
