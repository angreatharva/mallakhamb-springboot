# Architecture

Owns: module and layer boundaries, where behaviour goes, the shape of a use
case, when an interface is allowed. Design: `docs/springboot-migration/02-TARGET-ARCHITECTURE.md` §1–§3.

## Gradle subprojects

| Project | May depend on | Holds |
|---|---|---|
| `:kernel` | the JDK only | wire enums, typed ids, value objects (08 §2) |
| `:engines` | `:kernel` (+ a JSON reader for rulebooks) | the pure domain engines; each takes a `Rulebook` |
| `:app` | `:kernel`, `:engines`, Spring | modules, platform, realtime |

Gradle keeps frameworks off the `:kernel` and `:engines` classpath; ArchUnit
(`LayeringTest`) checks the rest. A new subproject needs a decision in
MIGRATION-STATUS.

## Modules in `:app`

- Business code lives in `com.mallakhamb.modules.<module>`, one package per module in API-MATRIX's "Java module" column.
- A module talks to another only through that module's `api` package. Never import another module's `application`, `domain` or `infrastructure`.
- `platform/` (config, web, security, mongo, json, errors) is shared plumbing. Modules use it; they don't change it. A change there is a lead task.
- Create a layer only when the module has something to put in it. No empty packages, no pass-through classes.

## Where behaviour goes

- Intrinsic to a value: a method on the enum or value object (`seat.isEvaluator()`, `money.toPaise()`).
- A competition rule: the engine.
- Who may act: `AccessMatrix` / `Ownership` (see security-conventions.md).
- Orchestration: the application service.

If you are writing the same `if` in a second place, it belongs in one of the first three.

## Shape of a use-case method

1. Load (stores or repositories; projections only).
2. Decide (engines, enum behaviour, value objects; no I/O).
3. Write (one store call, or a transaction where the recipe says so).
4. Side effects through `SideEffects.run`, in this order: audit, cache eviction, realtime, email. A side-effect failure is logged and never fails the request.
5. Return the response record.

## When to add an interface

Only for: a store of one of the two hard aggregates (`CompetitionEntriesStore`,
`ScoreSheetStore`), an external system (email, payment, OCR), and the realtime
publisher. Everything else is a concrete class. The clock is the JDK's `Clock`.
