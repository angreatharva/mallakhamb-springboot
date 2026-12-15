# 12 — Milestone 2a: kernel and catalogues, review pack for the freeze

> **FROZEN 2026-11-24 by the owner (D13).** Changes from here: generated pieces only through their generators and specs; hand-written kernel and platform pieces only with their parity tests in the same change. New catalogue entries come from Node through the generators, never added locally.

**Date:** 2026-11-24. **Branch:** `stage/2-kernel` (stacked on `stage/2-standards` ← `stage/1-kit` ← `stage/2-foundation`).
**Gate (06 Stage 2):** "kernel and catalogues reviewed and frozen, every drift row decided." This page is what to
review. **Freezing means:** from now on these change only through their generators (or, for the hand-written
core, through a reviewed change with its parity test), never by editing a module locally.

## What exists, where it comes from, how it is proven

| Piece | Where | Source of truth | Proof |
|---|---|---|---|
| 27 vocabulary enums + named subsets, `VocabularyTypes` | `:kernel` (generated) | Mongoose schemas + config modules, decisions in doc 11 | `VocabularyNodeParityTest` (62), `gen:kernel --check`; fails on any uncovered schema field |
| `AgeGroup` value type | `:kernel` | `cop-rules.js` patterns (F7) | `AgeGroupNodeParityTest` (18) |
| 18 typed ids | `:kernel` (generated) | the 18 models | `EntityIdTest` (9) |
| `JsNumber`, `JsString`, `JsDate` | `:kernel` | the JS language | 9 operations × 200k Node vectors each (`JsNumberGoldenTest`, full set run) |
| `PageQuery`, `PlayerLoginId`, `EmailAddress`, `Category`, `ScoreIdentity` | `:kernel` | `pagination.util`, `player-login-id.util`, `sanitization.util`, the score index | `ValueObjectsGoldenTest` (Node vectors) |
| `ErrorCode` (44), `ErrorDetailValue` (14) | `:app` (generated) | `error-codes.js` + every site, read | `ErrorCatalogueNodeParityTest`; fails on an unclassified literal |
| `MessageKey` (576) + `messages.properties`, `MessageTexts` | `:app` | every client-facing message (syntax tree) | `MessageCatalogueNodeParityTest` |
| `RealtimeEvent` (35), `Rooms`, `RoomId`, `RealtimeMessage` | `:app` | Node's socket usage, `scoring-room.util` | `RealtimeEventNodeParityTest`, `RoomsGoldenTest` |
| `*Fields` (18 models, 489 paths) | `:app` (generated) | Mongoose schemas | `FieldsNodeParityTest` |
| `Capability` (10), `NodeGuard` (8), `route-security.json` (298 ops), `ApiRoutes` | `:app` (generated) | the running Express stack (sandbox) | `RouteSecurityManifestTest`, `ApiRoutesTest`; fails on any unknown guard |
| `AppProperties` (53) + `NodeEnv` | `:app` | `config-manager.js` (sandbox) | `AppPropertiesNodeParityTest`, both NODE_ENVs |
| `CookieNames`, `HeaderNames`, `MetricNames` | `:app` (generated) | `cookie.util`, syntax tree, the Prometheus registry | `NamesNodeParityTest` |
| `KernelJacksonModule`, `MongoConversions` | `:app` | Node's JSON and Mongoose storage | `KernelJacksonModuleTest` (Node vectors), `MongoConversionsTest`, `PlatformConversionsWiringTest` |

All of it regenerates with `npm run gen:all`; `npm run gen:all:check` (run by `npm test`) fails if anything differs
from what Node produces now. Totals on 2026-11-24: 131 Java tests, kit 24/24, golden 104,649 committed cases, 0
mismatches.

## Not in the freeze, on purpose (each with where it lands)

| Item | Why not now | Lands with |
|---|---|---|
| `RealtimeMessage` records (and sealing the interface) | Payload field types need real frames | Stage-1 socket recorder; keys already in `generated/REALTIME-PAYLOADS.md` |
| `RateLimitPolicy`, `CacheName`, `AuditAction`, `EmailTemplate` | Module-local; freezing unused names is guesswork (K24) | Their modules; checklist `generated/NAMES.md` |
| `Money`, a single `PerformanceTime` | No single Node rule (Money); Node's two time parsers disagree (F26) | Payment module; each engine keeps its parser |
| `AppPropertiesValidator`, the 11 stray env reads | Conditional rules, ported by hand | Stage-2 skeleton (config slice); checklist `generated/CONFIG.md` |
| `AccessMatrix` evaluation, `@Requires` interceptor | Needs the security filter chain | Stage-2 skeleton (security slice) |

## Decisions to confirm at the freeze

- doc 11: E1–E5 (one type per concept, subsets per field), the error and detail catalogues, S2 (`scores_saved_error` not ported).
- K22–K28 in MIGRATION-STATUS (JsNumber in the kernel, generated sources dir, module-local catalogues later, the sandbox, `MessageTexts` formatting, `JsDate` refusing V8's legacy date formats).
- Node quirks kept byte for byte: F23 ("… not found not found"), the room first-occurrence rewrite, `parseInt` without radix in pagination (F28).
