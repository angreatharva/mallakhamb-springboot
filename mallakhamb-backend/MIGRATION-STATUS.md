# Migration status

Node reference: old-repo `master` at **`1ccade8`** (2026-11-23).
Plan: revision 4 + [10-BRIEF-RECONCILIATION](../docs/springboot-migration/10-BRIEF-RECONCILIATION.md).
Current stage: **0 — audit refresh** (see [TRACKER.md](TRACKER.md)).

## Owner decisions

| # | Question | Recommendation | Status |
|---|---|---|---|
| O1 | COP admin inside the app (upload, review, publish, roll back; editions in MongoDB) vs rev 4's file rulebook + skill | Both, in order: runtime in Stage 3, then the skill after cutover, then the in-app admin as an additive post-cutover feature | **Approved** → D10 |
| O2 | Deploy the war to an external servlet container? | No: `java -jar` under systemd. One CI smoke test deploys it to a throwaway Tomcat 11 | **Approved** → D11 |
| O3 | Local, unpushed migration code before 21 Dec? | Yes, it touches nothing shared | **Approved** → D12 |
| 2a | Freeze milestone 2a (doc 12)? | Yes | **Approved** → D13 (2026-11-24) |
| O4 | **What time zone do the production VMs (and Render) run in?** No systemd unit sets `TZ`, so Node uses the system zone. JS reads a date-time without a zone (`2026-12-12T05:30:00`) in that zone (fee windows, ages). The Java JVM must use the same one. | Check with `timedatectl` on each VM. The vectors assume UTC; if a VM says Asia/Kolkata, regenerate in that zone | Open (owner: VM access) |

## Local decisions (2026-11-24)

| # | Decision |
|---|---|
| K1 | Spring Boot **4.2.0** (GA; the skeleton already uses it). D9 is amended from 4.1.2. |
| K2 | Gradle wrapper 9.9.2. |
| K3 | Engines keep `JsNumber` double semantics and match the golden vectors. No general `BigDecimal` arithmetic in scoring. |
| K4 | Generators stay in Node (`tools/node`); `scripts/*.ps1` are thin wrappers. |
| K5 | Skills live in the repo-root `.claude/skills/`; `mallakhamb-backend/AGENTS.md` only points to them. |
| K6 | Standards move to `mallakhamb-backend/engineering/standards/`; each rule lives in one file only. |
| K7 | Rev 4 stage numbering is kept; the brief's stages are mapped in 10 §5. |
| K8 | Spring Modulith: spike only; ArchUnit by default. |
| K9 | No OpenTelemetry. The Dockerfile is for local/CI only. Production stays on systemd. |
| K12 | Shared Gradle setup lives in one Groovy convention plugin (`build-logic/mallakhamb.java-conventions`), loaded once by the root `build.gradle` (`apply false`) so Spotless's build service is shared. Test library versions come from the Boot BOM in every subproject. |
| K13 | `bootWar` is the only artifact: `war` and `jar` are disabled. The executable war still deploys to a plain Tomcat 11 (lib-provided), which is what the D11 smoke test needs. |
| K14 | Socket.IO runs `com.socketio4j:netty-socketio-core` 4.0.1 directly from a `SmartLifecycle` bean. The starter is not used: it is built for Boot 4.0.6. |
| K15 | Golden vectors live in `mallakhamb-backend/golden/<edition>/<engine>/<op>.jsonl` (LF pinned): curated edges + 2,000 fast-check cases per operation committed. The full set (200,000 per operation) is rebuilt into `build/golden-full` and checked against the hashes in `MANIFEST.json`. A codec keeps -0, NaN, ±Infinity and `undefined` arguments. |
| K16 | `stage/1-kit` is stacked on `stage/2-foundation`, because the Stage 0 docs and tracker live there. Merge order into master: stage/2-foundation, then stage/1-kit. |
| K17 | Golden vectors are computed at a frozen clock (`2026-11-24T06:30:00Z`) in `TZ=UTC` (`golden/env.js`, recorded in MANIFEST). Committed counts are trimmed per operation where inputs are large; the full set carries 50k–200k per operation. |
| K18 | `stage/2-standards` continues the stack: master ← stage/2-foundation ← stage/1-kit ← stage/2-standards. Merge in that order. |
| K19 | Agent kit: no project `code-review` skill (it would shadow the built-in one; the `port-reviewer` agent reviews diffs). The brief's `implement-feature` skill is the `mallakhamb-backend` skill. The "each rule in one file" rule is enforced by `tools/node/test/standards.test.js`. |
| K20 | Generated Java goes in `src/generated/java` (a second source directory, excluded from Spotless); hand-written code stays in `src/main/java`. The `spotless:off` toggle didn't protect whole files in Spotless 8. |
| K21 | `stage/2-kernel` continues the stack (after `stage/2-standards`). |
| K22 | `JsNumber` lives in the kernel (`kernel.number`), not `engines.scoring` as 04 §3 sketched: it is JDK-only, and both the engines and the JSON layer need it. |
| K23 | Generated `:app` catalogues go to `app/src/generated/java` (same rule as K20). `*Fields` classes sit in `platform.mongo.fields` until the documents generator places them next to their documents. |
| K24 | Rate-limit policies, cache keys, audit actions and email templates are catalogued with the module that owns them, from the checklist in `generated/NAMES.md`; generating them now would freeze names nobody uses yet. |
| K25 | The kit may load the real Node app only through `lib/sandbox.js` (child process, empty environment plus fake settings, `dotenv` stubbed, outbound network blocked), proven by `test/sandbox.test.js`. `requireServer` still refuses the config manager outside it. |
| K26 | Messages are formatted by `MessageTexts` (`{n}` placeholders, `{{`/`}}` for literal braces), not `MessageFormat`, whose apostrophe rules would change Node's texts. |
| K27 | `PageQuery`, `PlayerLoginId`, `EmailAddress`, `Category`, `ScoreIdentity` are kernel value objects; `Rooms`/`RoomId` live in `:app` `realtime.api` (a transport concept). `RealtimeMessage` stays a plain interface until its records exist. |
| K28 | `JsDate.parse` reproduces V8 for ISO-shaped strings only and throws `UnsupportedDateFormatException` for V8's legacy formats, so a guess never passes for a parse. |
| K29 | Twin-run database: its own `mongod` (single-node replica set like production, for change streams) on 127.0.0.1:27117 when recording and 27118 when replaying, with data under `build/twinrun`, wiped on every start. Its TTL monitor is off (see F29). `lib/mongo.js` refuses port 27017 and any URI other than `mongodb://127.0.0.1:<port>/twin_test_*`. Every Node process the twin-run starts loads `twinrun/guard-preload.js`: `dotenv` is stubbed, connections go to loopback only and never to 27017, and DNS resolves only localhost (`test/twinrun-guard.test.js`). |
| K30 | Twin-run settings are fixed fakes (`TWIN_SETTINGS` in `twinrun/node-server.js`): JWT/CSRF secrets, discount code `TWINRUNFREE`, `EMAIL_PROVIDER=none`, rate limits off, **`TZ=UTC` until O4 is answered**. Database names end in `_e2e` because Node allows `EMAIL_PROVIDER=none` only there. |
| K31 | Twin-run clock: only `Date` is faked (fake-timers). It starts at the corpus's instant (default `2026-09-19T09:00:00Z`, 14 days before the first seed meet) and runs at real speed; its interval is unref'd so scripts can exit. Times are compared by class, not value. |
| K32 | The corpus is Node's own season (`Server/scripts`, the `setup:api` steps in `twinrun/steps.js`) driven through a recording proxy, one exchange at a time. DB changes come from a change stream, cut per exchange by a fence write to `twin_test_fence`. Compressed bodies are stored decoded, with their encoding named. Bootstrap steps (`createSuperAdmin.js`) are re-run on replay and their writes compared. |
| K33 | Comparison (`twinrun/compare.js`, `db-diff.js`, `replay.js`; tested). **Responses** must match exactly: status, header names and order, fixed text, numbers, key order, array order. **The database** is compared as each request's net effect per document: an insert with its later updates folded in, the union of the paths an update set and unset, a replace, or a delete. Documents pair through bound ids, and fresh inserts pair by content. This is because Node writes concurrently inside one request (finalize-all, mails) and Java may order or batch its writes differently. Stored documents compare without key order. Identity tokens (ObjectId, CSRF, uuid, hex tokens) must pair one-to-one across the whole run, and the pairs translate later requests. JWTs re-pair to the latest token (F30); their claims are compared and the signature is not. May differ freely: times (ISO, HTTP dates, EJSON dates, `RateLimit-Reset` seconds), salted hashes, sealed values (`v1:` random IV). Zip bodies (.xlsx) are compared file by file, so the weak ETag (body length plus hash) counts as noise. Route-specific relaxations live in `twinrun/compare-rules.json`, and each must name a finding (now F31 and F32). Accepted differences go to `twinrun/allowed-diffs.json` (none so far). `--recompare=<run>` re-checks a saved replay without servers. |
| K34 | The recorded corpus (`twinrun/corpus/<name>/exchanges.jsonl.gz`; the season is 25,241 exchanges, 17.8 MB) is **not committed**: each re-record would add the full size to history, and Node rebuilds it in about 55 minutes (`npm run twin:record`). `meta.json` is committed with the file's sha256, and the replay refuses any other file. Easy to reverse: commit it, or move it to Git LFS, if Stage 2 needs it shared. |
| K35 | Twin-run randomness: the server under test loads `twinrun/random-preload.js`, so `crypto.randomInt` (lot draws, OTP codes, generated passwords) draws from mulberry32 seeded with `TWINRUN_SEED` (20261219, recorded in `meta.json`). `randomInt(min, max) = min + floor(next() / 2^32 * (max - min))`. The first values are pinned in `test/twinrun-random.test.js`. Java's twin-run profile must implement the same generator, so the draws match across stacks. Random bytes (tokens, nonces, IVs) stay random. |
| K10 | D4's parallel worktrees are superseded: one branch at a time, in this checkout. |

## Findings

| # | Finding |
|---|---|
| F1 | Plan rev 4 audited `e364596`. The snapshot is `1ccade8`: 44 commits and 74 `Server/src` files later (models, routes, `cop-rules.js`, cookie/login utilities). The audit must be refreshed before porting. |
| F2 | `tools/node/` (gen, golden, twinrun) does not exist. The npm commands in CLAUDE.md cannot run yet. |
| F3 | ~~The skeleton is a single project.~~ Resolved in M3: `:kernel` / `:engines` / `:app`. Embedded Tomcat is 11.0.27. |
| F4 | ~~The build is unverified (wrapper download timed out).~~ Resolved 2026-11-24: the network works, the build is green and the war starts. |
| F6 | The API is **298 operations**, not 220: `207bf46` documented 75 missing routes, and features added 3 more. None were removed (01 §13.1). The spec was not re-checked against the live router (that would load `Server/.env`). |
| F7 | **Age group is open**: 10 schema fields now accept per-competition `Custom…` keys. 08's closed `AgeGroup` enum becomes a value type (01 §13.2, 08 note). |
| F9 | Socket.IO: token auth goes in the namespace `AuthTokenListener` (CONNECT packet). It returns CONNECT_ERROR `{message}` with no client retry, like Node. `AuthorizationListener` runs before `auth` exists; it is only for the Origin check (03 §3.1 S5). |
| F10 | Socket.IO: the connect listener fires **before** the token check. Node's `connection` work (session registry, judge auto-join) must run on auth success (S8). |
| F11 | Socket.IO: websocket compression is on by default and lets a message over 1 MB through (the limit applies to the compressed frame). It must be **off**, matching Node's `perMessageDeflate: false` (S13). |
| F12 | Socket.IO: the library's Jackson 2 mapper drops nulls and writes `9.0`. Payloads are converted to plain values with the app's Jackson 3 mapper; nulls are kept (S9). Minor differences: no `maxPayload` in the handshake, an extra `io` cookie (S10). |
| F13 | gen-enums: **78** enum/pattern fields (08 said 77) in 16 of the 18 models. 5 concepts have more than one definition: ageGroup (entry vs category pattern, the AllAges split), apparatus and gender (a nullable variant), competitionType (slug, a slug subset in Qualification, display form in Score), userType (4 different lists). See `generated/VOCABULARY-DRIFT.md`. |
| F14 | gen-catalogues: the registry has 24 error codes; the code answers with **24 more** written inline; 17 registry codes are never used. The Java `ErrorCode` catalogue must hold the union. |
| F15 | Socket events: `edits_restored` is emitted as a literal outside the registry; the Web app listens for `scores_saved_error`, which Node **never emits** (so Java won't either); `score_saved` has two constant names. |
| F16 | Tie-break: `applyTieBreaker` sorts with a comparator that is not transitive across mixed panel sizes. Java's `List.sort` may order differently or throw. The Java engine must reproduce V8's array sort; the vectors pin the order (04 §3). |
| F17 | `localeCompare` is used at 7 sites (running order, team apparatus order, all-round fallback, admin lists). It is ICU collation, not code-point order. Java needs an ICU collator matched to V8's ICU (04 §3). |
| F18 | Custom age-group labels: JS `s` (Unicode spaces), UTF-16 `slice`, locale-free `toLowerCase`. Java regexes need `UNICODE_CHARACTER_CLASS` (or an explicit class) to match. |
| F19 | `scripts/seed/panel-plan.json` holds personal-looking judge e-mail addresses; the vectors use synthetic ones. Worth checking in the old repo whether those are real people. |
| F20 | Ids: Node's `isValidObjectId` util requires 24 hex characters, but about 54 sites call Mongoose's raw `ObjectId.isValid`, which also accepts **any 12-character string**. At those routes a 12-character id reaches the database ("not found") where a strict typed id would answer "invalid id" (a different status). The kernel stays strict. Each such route is handled at port time and confirmed by the twin-run. |
| F21 | Error details: Node sends 14 upper-case values in `error.details.reason` (or `.code` for `EDIT_LIMIT_REACHED`) that clients branch on; they are a catalogue of their own (`ErrorDetailValue`), not error codes. The M5 scan had misfiled five of them as codes and missed `OCR_UNAVAILABLE`. |
| F22 | Socket events: Node sends 29 outbound events, of which the Web app listens to 10. The rest go to nobody today but are kept (wire contract; a future client may listen). |
| F23 | `NotFoundError(resource)` is given a whole sentence at about 30 sites (`new NotFoundError('Competition not found')`, `` `${userType} not found` ``), so clients receive "Competition not found not found". The port keeps it byte for byte; the fix belongs in the old repo (then re-sync). |
| F24 | Access: 298 operations use 25 distinct guard chains = 10 role capabilities × competition scope × the after-the-meet lock. The lock (`requireUnlockedCompetition`, sometimes keyed on a path param) is an inline closure, found only by inspecting middleware source. `requireRole` admits on `userType` **or** the admin's `role` field; refusals put `requiredRoles` on `error` itself. |
| F25 | Metrics: Node already uses Micrometer-style names (`http_server_requests_seconds`, …), so Java can keep the dashboards' 16 app series; panels on Node runtime metrics (`nodejs_*`, `process_*`) need JVM equivalents at cutover. |
| F26 | Node has two performance-time parsers that disagree: the tie-break reads `"1:05:00"` as h:m:s (3900 s), the time deduction as `parseFloat` (1). No shared `PerformanceTime`; each engine keeps Node's own (golden-pinned). |
| F27 | Date strings reach `new Date(s)` both validated (`isISO8601`, 10 sites) and unvalidated (other fields, Mongoose casting). V8 accepts legacy formats (`2014/05/01`, US `01/05/2014`) and rolls over days (`2014-04-31` is 1 May). Java reproduces every ISO-shaped case and refuses legacy formats (K28); whether any legacy format arrives in practice is a twin-run question. |
| F28 | `pagination.util` calls `parseInt(x)` without a radix, so `page=0x10` is page 16; config reads use `parseInt(x, 10)`. Both are in `JsNumber` (`parseInt`, `parseInt10`) and used where Node uses each. |
| F29 | Twin-run: identical requests gave different database changes run to run (players step 1,363 / 1,376 / 1,377). The cause was MongoDB's TTL monitor deleting `refreshtokens` (`expiresAt`, the only TTL index in Node) on the database's real clock while the servers ran on the twin-run's fake clock. These are background deletes no request causes, so the twin-run's `mongod` runs with `ttlMonitorEnabled=false`. Java must still declare the same TTL index (`expires: 0`); the index comparison, not the twin-run, proves that. Node uses no `$$NOW` or `$currentDate`, so no other server-clock reads exist. |
| F30 | Node's access JWT is a pure function of its claims and the second it is issued, so two logins by one account in the same second get **the same token** (the refresh tokens differ). This is harmless and kept, but a token alone cannot tell the two sessions apart. Java will do the same if it signs the same claims. |
| F31 | The same lot-draw request (`POST /api/admin/lots/draw`) stored its `performanceorders` document with the identity fields in a different order on two runs (`competitionType, ageGroup, competition, gender` against the reverse). Values were equal. The write is a single `upsertByCategory` (`findOneAndUpdate` with the identity as both the filter and `$setOnInsert`, upsert). **Cause not yet traced**; check it again on the seeded re-record. Not a wire difference unless a response returns the raw document. |
| F32 | `getJudges` (`judge-panel.service.js`, used by `/api/admin|judge|public/judges`) sorts by `createdAt` alone, and so does a judge's `getAssignments` (`judge-account.service.js`, shown at `/api/judge/assignments` and inside `/api/judge/profile`). Seats created in the same millisecond tie, and MongoDB returns ties in no fixed order, so the same request lists judges in a different order run to run. The judge screens count rows and the admin list pads seats, so nothing breaks, but the order is not stable. A fix for the old repo is to add `_id` as a tiebreaker (then re-sync); until then the twin-run compares these lists as multisets (`compare-rules.json`). |
| F8 | The judge unique indexes now include `competitionTypes`. `IndexReconciler` must declare the new keys. |
| F5 | COP PDF sha256 `a59f1d50…2c2f`, 78 pages, English only. The cover says Nov 2022; the PDF was printed in Sep 2023 from "FINAL Aug. 2023". 32 pages (PDF pp. 33–66) are image-only element catalogue pages and need OCR. |

## Drift

| Where | Says | Actual |
|---|---|---|
| CLAUDE.md, README D9, ADR-010, 02, 03, 06 | Boot 4.1.2 | Fixed 2026-11-24 (K1) |
| README D4 | parallel worktrees | Fixed 2026-11-24 (K10) |

## Blockers

- None.
