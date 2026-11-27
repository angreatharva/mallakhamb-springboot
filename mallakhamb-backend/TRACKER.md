# Tracker

`[ ]` todo · `[~]` in progress · `[x]` done · `[!]` blocked. Pick up the `[~]` task; tick it and add a Log row when done.
Stage detail: [06-ROADMAP](../docs/springboot-migration/06-ROADMAP.md). Brief mapping: [10 §5](../docs/springboot-migration/10-BRIEF-RECONCILIATION.md).
Rules for this phase: D12 (local, unpushed work only), D2 (nothing shared before 21 Dec), no worktrees (one branch at a time).

## Morning queue (in order)

Each item says its branch, what "done" means, and what it waits for.
Run them **one after another** in this checkout. Two sessions sharing one
checkout would fight over branches and the build directory.

| # | Task | Branch | Done when | Waits for |
|---|---|---|---|---|
| ✅ M0 | **Unblock the network**: the Gradle wrapper (services.gradle.org), Maven Central, the npm registry | — | `./gradlew --version` prints 9.9.2; `npm ping` works | Owner: check VPN/proxy/firewall on this machine |
| ✅ M1 | **Verify the skeleton** as it is: `./gradlew build`, then `java -jar build/libs/*.war` starts | `master` | Build green; the app starts and stops cleanly | M0 |
| ✅ M2 | **Audit refresh** (S0.4–S0.6): regenerate API-MATRIX from `Server/docs/openapi.json`; diff `e364596..1ccade8` per area; update 01 §3–§6, 09 §1; list every behaviour change | `master` (docs only) | A "Changes since e364596" section in 01 and a regenerated matrix; new findings in MIGRATION-STATUS | Nothing (local files only). **Can run before M0** |
| ✅ M3 | **Gradle foundation**: move the skeleton into `:app`; `settings.gradle` with `:app`, `:kernel`, `:engines` (empty); `gradle/libs.versions.toml`; war named `mallakhamb-backend.war`, `bootJar`/`war` disabled; Spotless (one formatter); ArchUnit smoke rule; dependency locking | `stage/2-foundation` | `./gradlew clean :app:check :app:bootWar` green; `app/build/libs/mallakhamb-backend.war` runs with `java -jar` | M1 |
| ✅ M4 | **Socket.IO spike** (03 §3, S0–S14): a throwaway Boot 4.2.0 app + socketio4j netty-socketio + the real `socket.io-client` from `Web/` | `spike/socketio` (not merged) | Pass/fail written for every S-row in 03 §3; any hard fail goes to the owner | M1. Highest technical risk, so it comes early |
| ✅ M5 | **Port kit start** (`tools/node`): `package.json`, `golden` for the scoring engine first (vectors from `Server/src`), then `gen-enums` + `gen-catalogues` in report mode → `VOCABULARY-DRIFT.md` | `stage/1-kit` | `npm test` green; scoring vectors committed; drift report written | M0 (npm), M2 (so it reads the refreshed audit) |
| ✅ M6 | **Standards + skills skeleton**: `mallakhamb-backend/engineering/standards/` (split from `agent-kit/CONVENTIONS.md`, each rule in one file), `AGENTS.md` pointer, `port-unit` / `cop-update` / `port-reviewer` installed in the repo-root `.claude/` | `stage/2-foundation` | Files in place; no rule appears in two files | M3 |

**Tomorrow's realistic target:** M0 → M1 → M2 → M3. M4 is a two-day task and
starts once M3 is green. If M0 can't be fixed in the morning, do M2 first
(it needs no network).

## Stage 0 — audit refresh

- [x] S0.1 Reconcile the master brief with rev 4 (doc 10, MIGRATION-STATUS)
- [x] S0.2 Owner answers O1–O3 → D10, D11, D12 (2026-11-24)
- [x] S0.3 Verify the skeleton builds (M0, M1)
- [x] S0.4 Regenerate API-MATRIX at `1ccade8`: 298 ops (+78, none removed)
- [x] S0.5 Refresh 01-AUDIT: new §13 (changes since `e364596`)
- [x] S0.6 `cop-rules.js` changes → 09 §1, 08 `AgeGroup` note (F7)
- [x] S0.7 Fix the 4.1.2 → 4.2.0 drift (CLAUDE.md, README, ADR-010, 02, 03, 06)

## Stage 1 — discovery and recordings (local parts only, per D12)

- [x] `tools/node/golden`: vectors for every engine: scoring, ranking + tie-break, team, qualification, fees, eligibility, panel, running order (51 operations; 73,100 committed, 7.9M full, reproducible). Lot draw: random by design, no vectors
- [x] `tools/node/twinrun`: recorder, replayer and comparison. The season corpus is Node's own `setup:api` chain: 19 steps, 25,241 exchanges with their DB changes, on a private `mongod` (127.0.0.1:27117/27118, `twin_test_*` only, TTL monitor off), with a fake clock from 2026-09-19 and seeded `randomInt`. **Gate: replayed against Node twice, 0 diffs each.** Confirmed live on 2026-11-26 under the final rules: run 2 had 0 diffs, and run 1's only diff was the Excel template's ETag length, which is now noise (re-checked: 0). The corpus file is not committed (K34); rebuild it with `npm run twin:record`
- [x] Socket frame recorder for every event in 03 §5 (K36–K38; events the season never sends: F33)
- [x] Contract capture: Helmet headers, cookie attributes, CSRF format, error codes → `contract/` (44 cases from production-mode Node, K39; `npm run contract:check`; findings F37)
- [x] Call tracer (Node loaded with `-r`; `Server/` unchanged): `generated/CALL-GRAPH.json` (89/298 operations reached by the season, K40)
- [x] Context-pack builder (07 §2): `npm run context-pack -- <opId>|--all` → `build/context-packs/` (298 packs: 89 traced, 209 static; ≤ 12k tokens per file, K41)
- [x] `--target` for `testApi.js`: not applicable here (`Server/` is read-only; `twin:replay --url` covers it, K42)
- [x] `gen-enums`, `gen-catalogues` report mode → `generated/VOCABULARY-DRIFT.md`; every row decided in doc 11
- [!] Node performance baseline on the OCI VM shape: shared infrastructure, **after 21 Dec**

## Stage 2 — foundation (outline; details in 06)

- [x] `:app` / `:kernel` / `:engines` build, catalog, locking + verification, Spotless, ArchUnit (M3)
- [x] Error Prone + NullAway in the convention plugin: works on Java 25 (K43)
- [ ] `:tools` subproject for `portCheck` / `copCheck` (when the port kit needs it)
- [x] Socket.IO spike (M4): 14/14 pass, results in 03 §3.1; branch `spike/socketio` kept, not merged
- [ ] Re-check S1 (Caddy + TLS) on staging, and S12 stop ordering in a real shutdown (Stage 6/7)
- [x] Milestone 2a: kernel + catalogues **frozen 2026-11-24 (D13)**; review pack [doc 12](../docs/springboot-migration/12-MILESTONE-2A-REVIEW.md). Deferred items listed there move to their stages
- [~] Skeleton: config, envelope, errors, Mongo compat, security, `identity` module. Slices done: 1 web platform (K45), 2 configuration at startup (K46), 3a Mongo collections + indexes at startup (K47), 3b migration log (K48), fixes (K49, K50), 4 body parsing + Express send (K51, K52), 5a edge: Helmet, compression, HTTPS backstop, CORS (K53), review fixes (K54), 5b cookies + CSRF (K55), 5c JWT auth + route guards (K56); next: 5d competition scope, lock and limiters, then the query parser (`qs`), then identity, then the query parser (`qs`), then identity (with `MongooseCompat` on its first writes)
- [x] Standards (10 files) + recipes, `AGENTS.md`, skills `mallakhamb-backend` / `port-unit` / `cop-update`, agents `port-builder` / `port-reviewer` (M6); `npm test` fails on a duplicated rule
- [ ] `portCheck`, the formatting hook, exemplar module `team`, kit pilot
- [x] Tomcat 11 smoke test for the war (D11), local: `./gradlew :app:tomcatSmoke` green (K44). The CI job waits for 21 Dec

## Log

| Date | Task | Note |
|---|---|---|
| 2026-11-24 | S0.1 | Doc 10 written. Boot 4.2.0 adopted. Three owner questions raised. The audit is 44 commits stale. |
| 2026-11-24 | S0.2, S0.7 | Owner approved O1–O3 → D10–D12 in README. 4.1.2 references updated to 4.2.0. Morning queue M0–M6 planned. |
| 2026-11-24 | M0, M1 | Network fine. `./gradlew build` green (Gradle 9.9.2, JDK 25.0.5); the boot war starts in 2.1 s. The build emits 3 artifacts (plain jar, plain war, boot war), fixed in M3. |
| 2026-11-24 | M2 | API 220 → 298 ops (+78, none removed). Age group became an open value (F7). Judge unique indexes gained `competitionTypes`. 01 §13 written; counts updated across the docs. |
| 2026-11-24 | M3 | `stage/2-foundation`: `:kernel`, `:engines`, `:app` + `build-logic` convention plugin, version catalog, palantir via Spotless 8.12.0, ArchUnit 1.5.1 (2 rules), lockfiles, sha256 verification metadata (263 components), wrapper sha pinned, Mockito agent attached. `clean check :app:bootWar` green; the single `mallakhamb-backend.war` starts in 1.8 s. Next: M4 (Socket.IO spike). |
| 2026-11-24 | M4 | Spike on `spike/socketio` (`0187a6e`): socketio4j core 4.0.1 + our own lifecycle bean (the starter targets Boot 4.0) against socket.io-client 4.8.1: **14/14 pass**. Four findings fixed in the spike and carried into the design (F9–F12). Next: M5 (port kit: golden vectors). |
| 2026-11-24 | M5 | `stage/1-kit` (stacked on `stage/2-foundation`): `tools/node` with a guard that refuses `config-manager`/dotenv (and mongoose unless asked) before they load; scoring golden vectors (six operations; 12,099 committed, 1.2M full set reproducible, hashes in MANIFEST); `npm run gen` writes enums/catalogues JSON + VOCABULARY-DRIFT.md. `npm test` 7/7, `golden:verify` 0 mismatches. Next: M6 (standards + skills), or the remaining engines' vectors. |
| 2026-11-24 | golden (rest) | Seven more engines (ranking/tie-break, team, qualification, fees, eligibility, panel, running order) on `stage/1-kit`. Frozen clock + TZ=UTC; codec carries Date/Set/typed throws; the generator refuses an operation whose every case throws. Each branch was checked for coverage and widened where thin (tie-break step 3, ties at the finals cut). Scoring vectors unchanged byte for byte. `npm test` 11/11, `golden:verify` 73,100/0. Findings F16–F19, question O4. |
| 2026-11-24 | M6 | `stage/2-standards` (stacked on `stage/1-kit`): CONVENTIONS split into 10 standards files (each with an "Owns:" line; spike and golden-vector findings F9–F18 written in as rules), recipes moved, skills and agents installed with repo paths and "not built yet" status notes, new master skill `mallakhamb-backend` (task → standards routing, checks, report), `AGENTS.md` + `CLAUDE.md` import. `agent-kit/` removed; plan links updated. `standards.test.js` proved by planting a duplicate. `npm test` 14/14. Morning queue done. |
| 2026-11-24 | 2a part 1 | `stage/2-kernel`: doc 11 decides E1–E5, C1–C24, S1–S4. `gen/kernel.js` + `kernel-spec.js` generate 27 `WireEnum`s (subsets, `CompetitionType.display/fromAny`, `JudgeSeat` seat numbers and roles) and 18 typed ids into `kernel/src/generated/java`; it fails on any uncovered Mongoose field. Hand-written core: `WireEnum(s)`, `UnknownWireValueException`, `DisplayForm`, `AgeGroup`, `EntityIds`. 89 kernel tests against Node's table (tamper test: an edited enum fails both the Java tests and `--check`). `clean check :app:bootWar` green; `npm test` 15/15. Finding F20. |
| 2026-11-24 | 2a part 2 | `stage/2-kernel`, four commits: `JsNumber` (`f75c84e`; toString/toFixed/round/Number() match Node on 8k committed + 800k full cases; fixed one-digit subnormals), `ErrorCode`/`ErrorDetailValue` (`23f74f5`; statuses read at every site; 5 scan "codes" were details values, `OCR_UNAVAILABLE` was missing), `RealtimeEvent` (`d09b100`; 35 events with direction), `*Fields` (18 classes, 489 paths). Generators share `gen/output.js`; each fails on anything it can't classify; `npm run gen:all:check` in `npm test`. Build green (101 Java tests), `npm test` 18/18, golden 81,132/0. |
| 2026-11-24 | 2a part 3 | `stage/2-kernel`, four commits: `Capability`/`NodeGuard`/`route-security.json` (`891ca90`; the real Express stack read in a sandbox; one inline guard found, the competition lock), `AppProperties` (`36e7e5a`; 53 settings, both NODE_ENVs proven; `JsNumber.parseInt10`), `MessageKey` (`6682514`; 576 texts from the syntax tree), `CookieNames`/`HeaderNames`/`MetricNames` (`e937c1d`). New kit pieces: the Node sandbox (no .env, fake settings, network blocked; tested) and Babel. Build green (112 Java tests), `npm test` 23/23, 8 generators current, golden 83,132/0. Findings F23–F25. |
| 2026-11-24 | 2a finish | `stage/2-kernel`: `ApiRoutes` (`5f2d93b`), JSON + Mongo conversions (`6121db1`; Node vectors for JSON numbers and dates), value objects + `JsDate.parse` + no-radix `parseInt` (`0b5a88d`), `Rooms`/`RoomId`/`RealtimeMessage` + payload report (`bbece75`). Review pack doc 12. Build green (131 Java tests, single war), kit 24/24, 9 generators current, golden 104,649/0. Findings F26–F28, K27–K28. |
| 2026-11-24 | 2a freeze | Owner froze milestone 2a (D13): doc 11 decisions and K22–K28 confirmed. Changes only through generators, or with parity tests for hand-written pieces. |
| 2026-11-25 | Stage 1 twin-run | Recorder (proxy plus change stream with fences), replayer (identity binding and translation) and comparison (strict responses, DB net effect per document, route rules tied to findings). Season recorded: 25,241 exchanges. Two Node replays, 0 diffs each after the F31/F32 rules (re-checked from saved responses). Kit 45/45. Fixed along the way: the proxy's Host and Content-Length handling, gzip bodies, exit 78 counted as skipped, a fake-clock interval that kept scripts alive, the `seed:scores --all` step. Decisions K29–K35, findings F29–F32. |
| 2026-11-26 | Twin-run confirmed | Fresh live replay under the final rules: run 1 had 1 diff (the `excel-template` ETag, whose length follows the zip's compressed size, which moves with the timestamp inside it; the body is compared file by file, so the ETag is now noise as a whole), run 2 had 0. Run 1 re-checked: 0. Replay shuts down cleanly (ports free); the orphaned processes on 2026-11-25 came from stopping a run partway. |
| 2026-11-26 | Socket recorder | Real `socket.io-client` observers (admin per room, per coach, judge probes, sentinel fence) plus a scripted 34-entry `sockets` step for client-to-server events. Corpus format 2, 25,275 entries, 33,235 frames across the HTTP steps. Two live replays: run 1 had 0 diffs; run 2 had 1 (an async `error.stack` chain, F36), and both recompare to 0. Findings F33–F36, decisions K36–K38. |
| 2026-11-26 | Contract capture | `tools/node/contract`: Node in production mode (app.env.example settings) on accounts seeded by the season's first steps; 44 cases (health, CORS, HTTPS redirect, bad Host, CSRF missing/invalid/signed-only/Bearer, validation, bad JSON, 413, 401/403, and login/session/refresh/logout/after-logout per role) → `contract/cases.json` + `CONTRACT.md`. Second capture matched byte for byte. K39, F37. |
| 2026-11-27 | Call tracer | `tools/node/trace`: DI-container Proxy + AsyncLocalStorage per request and socket event, loaded with `--require`. Season recorded with `--trace` (same per-step counts as untraced): 42,836 trace lines → `generated/CALL-GRAPH.json` + `.md`, 89/298 operations and 8 socket events with their reached methods. 59/59 kit tests. K40. |
| 2026-11-27 | Context packs | `tools/node/context`: V8 function locations via an in-process inspector in the sandbox (closures read for forwarding handlers), Babel slices with util functions, static slices for the 209 unreached operations, side effects, recipe tags, single sources, corpus exchanges and DB diffs, MEMORY gotchas; 12k cap with splitting. 298 packs in ~10 s. `testApi.js --target` closed as not applicable (K42). |
| 2026-11-27 | Error Prone + NullAway | Error Prone 2.53.0, NullAway 0.14.4, JSpecify 1.0.1 via `net.ltgt.errorprone` 5.2.0. 6 nullness errors fixed (one through gen-kernel); 0 warnings; locks and verification metadata updated; probe proved the checks fail the build. `clean check :app:bootWar` green. |
| 2026-11-27 | Tomcat smoke | `:app:tomcatSmoke`: Tomcat 11.0.29 from Maven Central (verified; sha512 equals Apache's), war deployed as ROOT on 18080, Spring context started, Spring's 404 JSON for an unknown route. Green on the first run (37 s). |
| 2026-11-27 | Skeleton slice 1 | Web platform: `ApiEnvelope`, `ApiException` family, `GlobalExceptionHandler` (Node's production error body, sanitizer), `CorrelationIdFilter`, `@ApiController` prefixes, case-insensitive and trailing-slash matching, container error page, `GET /`. 6 HTTP tests (one byte-equal with Node's contract); `clean check :app:bootWar :app:tomcatSmoke` green. |
| 2026-11-27 | Skeleton slice 2 | `AppProperties` bean: generated reader + `AppPropertiesValidator` (Node's `validate()`, same messages); `NodeEnv` from env-style names in Spring's `Environment`. 7 tests; full check and Tomcat smoke green. |
| 2026-11-27 | Skeleton slice 3a | `gen-indexes` → `index-catalog.json`; `IndexReconciler` (Node's index-manager) and `MongooseCollections` (autoCreate) at startup; Node pool/timeouts. Oracle `contract/indexes.json` from Node's own reconcile; Java matches it on a real mongod (all 18 collections, both report runs). Second traced season: call graph stable (only fire-and-forget email counts vary, K40). Kit 64/64, Gradle check + smoke green. |
| 2026-11-27 | Skeleton slice 3b | `MigrationLog`: Node's step-3 report from the `migrations` collection, runs nothing (ADR-008). The Migration model's index joins the catalogue and the oracle (a real start builds it). Mongo tests 3/3 on a real mongod; Gradle check + smoke, kit 64/64, generators up to date. |
| 2026-11-27 | Skeleton slice 5c | JWT codec and TokenService byte-identical to Node's, logout list on `sessionrevocations`, cookie-beats-bearer, `authenticate` step for step, `@Requires` + AccessMatrix over the generated guards (gen-access: ordered roles, requiredRoles flag). New oracle `contract:auth`: all 185 vectors match; Node's unauthenticated/forbidden exchanges match on the wire. Gradle 179 tests + smoke, kit 64/64, all oracles and generators up to date. |
| 2026-11-27 | Skeleton slice 5b | Cookie parsing and Express Set-Cookie strings, CSRF (double submit + signed header, tokens interchangeable with Node's), `GET /api/csrf-token`. New oracle `contract:csrf`: every vector matches; Node's production CSRF exchanges match on the wire. Gradle 172 tests + smoke, kit 64/64, oracles and generators up to date. |
| 2026-11-27 | Skeleton slice 5a | Edge layers in createApp's order: Helmet (nonce), compression, HTTPS backstop, CORS. Values generated from Node's own middleware (`gen-headers`); negotiation oracle (`contract:negotiation`). Node's production cases replayed over a raw socket match (not-found, redirect, preflights, CORS refusal, bad-json). Drifts: brotli, Content-Type position, Tomcat's own Host check. Gradle 166 tests + smoke, kit 64/64, all oracles/generators up to date. |
| 2026-11-27 | Skeleton slice 4 | Body parsing as `express.json` + mongo-sanitize (V8 `JSON.parse` messages, charsets, gzip/deflate, 1 MB, sanitize quirks): all 8,913 Node vectors match (`contract/body-parsing.json`, new oracle `contract:body`). Express `res.send`: JS-exact JSON writer, weak ETag, 304. `FilterOrder` in createApp's order. Twin-run ignores Content-Type parameter whitespace (Tomcat drift). Gradle 157 tests + smoke, kit green, generators up to date. |
| 2026-11-27 | Skeleton fixes | Startup steps now run before the server listens (K49, was an `ApplicationRunner`); uncaught duplicate keys answer Node's 409 `DUPLICATE_ENTRY` (K50). Both tested on a real mongod. |
