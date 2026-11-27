# Java style

Owns: language features, formatting, comments and log style.

## Enforced by tools

- Formatting: palantir-java-format through Spotless (`./gradlew spotlessApply`). Don't hand-format; don't argue with it.
- Java 25 toolchain; compile with `-parameters`.
- Error Prone + NullAway on every compile (`build-logic` convention plugin). Every `com.mallakhamb` package is null-marked: a type is non-null unless it is written `@Nullable` (`org.jspecify.annotations.Nullable`, on the type: `@Nullable String`). NullAway is off for test sources. A non-exhaustive domain-enum `switch`, or a `default` hiding enum values, fails the build.

## Language

- Records for DTOs, value objects and engine inputs/outputs. Plain classes for documents (they are mutable by Mongo mapping).
- Constructor injection only; one constructor; no field injection.
- No Lombok, no MapStruct: the response record is read line by line as the PII allow-list.
- `Optional` only as a return type for "may be absent", never as a field or parameter.
- Don't return `null` from public methods where an empty collection or `Optional` says it.
- Sealed interfaces only for closed hierarchies that are switched over (`RealtimeMessage`).
- `var` only where the type is on the same line.
- Prefer composition; no abstract base classes for services.

## Comments

- Comment *why*, not *what*. When behaviour looks odd but is deliberate Node parity, cite the Node `file:line`.
- No commented-out code.

## Logs

- Structured: `log.atInfo().addKeyValue(LogKeys.TEAM_ID, teamId).log(…)`. `LogKeys` is a catalogue.
- What must never be logged is in security-conventions.md.
