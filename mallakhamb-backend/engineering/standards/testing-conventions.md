# Testing conventions

Owns: how correctness is proven. Strategy: `docs/springboot-migration/04-TESTING.md`.

## Engines: golden vectors

- Every engine operation is tested against the golden vectors in `mallakhamb-backend/golden/<edition>/<engine>/<op>.jsonl`, generated from Node by `tools/node` (`npm run golden:gen`). Equality is exact: numbers compare as the JS-rendered string, outputs as JSON.
- Never edit a vector file, and never regenerate vectors to make a Java test pass. Vectors change only when Node changes (a re-sync), and the diff is a finding.
- Java engine tests run at the vectors' clock and zone (`MANIFEST.json`: `2026-11-24T06:30:00Z`, `UTC`).
- A thrown error in a vector (`throws.type`, `throws.message`) must be thrown by Java with the same message.

## JS parity rules for engines

- `double` arithmetic in the same order as the JS code; sums in the same loop order.
- `toFixed`, `Math.round` and parse round-trips only through `JsNumber`.
- Sorting must reproduce V8's `Array.prototype.sort` on the same comparator, including comparators that are not transitive (finding F16). Don't rely on `List.sort` agreeing.
- `localeCompare` is ICU collation (see the lookup table in enums-and-types.md).
- JS `\s` matches Unicode spaces: Java patterns use `UNICODE_CHARACTER_CLASS` or an explicit class. `slice`/`substring` count UTF-16 units in both languages; keep it that way (finding F18).
- A JS date-time string without a zone is local time; the zone is MIGRATION-STATUS O4.

## Generated catalogues

- Every generated catalogue has a parity test against a table its generator writes from Node (`*NodeParityTest`, `src/test/resources/node-*.tsv`), and `npm run gen:all:check` fails when a generated file differs from what Node produces now. Fix the generator or its spec, never the generated file or the table.
- The port kit loads Node code only through `requireServer` (pure modules) or `lib/sandbox.js` (the running app, with fake settings and no network).

## Everything else

- HTTP behaviour is proven by the twin-run (the same request against Node and Java, responses and database diffed), not by hand-written expectations.
- Unit tests for value objects, enums and use-case decisions; integration tests (`*IT`) with Testcontainers MongoDB (replica set).
- Architecture rules live in ArchUnit tests in `:app`; a new rule goes there, not in a review comment.
- A test that hits a network service other than local MongoDB or the OCR sidecar is a bug.
- Never report a test as passing without running it.
