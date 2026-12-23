# Node baseline and Node-vs-Java comparison on the VM shape (K161)

Measured 2026-12-23 on **app-02, the production standby** (`VM.Standard.A1.Flex`, 1 OCPU, 4 GB, aarch64, Ubuntu
24.04.5, UTC), with the owner's go-ahead for "standby measuring only".
- **Database:** a throwaway `mongod` on 127.0.0.1:27217 (`twin_test_perf`, its own one-node replica set, 0.25 GB
  cache). The production `mongod` on 27017 was never touched.
- **Node:** 24.22.0, the production release `decb4c0`, copied without its `.env`, with the twin-run guard preloaded
  (loopback only, never 27017, `dotenv` stubbed).
- **Java:** Temurin 25.0.5.1+2 JRE, `mallakhamb-backend.war` from `master` `9953ca1` (sha256 `36b465b8…8d76`).
- **Isolation:** every process ran under `nice 10`, so the production `mongod` kept priority, and the run would
  have stopped at once if app-02 had been promoted. `mallakhamb.service`, Caddy and app-01 were not changed.
  Afterwards everything was deleted, and app-02 was checked back to its prior state.

Raw outputs are in [2026-12-23-app02/](2026-12-23-app02/).

## Stage 1: Node baseline (in-process harness, `scripts/perf`)

| Script | Result |
|---|---|
| `benchmarkApi.js --teams=100` | every route p95 ≤ 30 ms at 100 teams × 10 athletes (table in `benchmarkApi.txt`) |
| `loadTest.js --concurrency=1,5,20` | 62 / 114 / 146 req/s, p95 23 / 70 / 149 ms, 0 errors; saturated at 20 callers (1 CPU) |
| `socketLoad.js` (6 panels × 6 seats, 30 slips each) | connect p95 12 ms, fan-out p95 10 ms, 900/900 delivered |
| `countQueries.js` | in `countQueries.txt` |
| `meetDay.js --minutes=5` (no slips) | PASS: p95 64–103 ms on every endpoint, 0 5xx |

## Stage 7 preview: the same meet day against each server

`meetDay.js --target=… --minutes=10 --slips` (8 panels × 7 seats, 200 spectators), one server at a time, a fresh
`seedScale --teams=100` fixture before each run. Node ran as `node scripts/startup.js`. Java ran with the 05 §2
flags (`-Xms384m -Xmx640m`, metaspace 192m, code cache 96m, Serial GC by the JVM's 1-CPU default).

| Endpoint, p95 (p99) ms | Node 24 | Java 25 |
|---|---|---|
| GET /public/scores (results page) | 39.9 (106) | **10.2** (21.7) |
| GET /public/submitted-teams (judge dashboard) | 95.1 (227) | **35.4** (76.7) |
| GET /judge/lots (time keeper) | 98.2 (202) | **37.3** (82) |
| GET /judge/scores/team (scorer) | 71.2 (160) | **19.9** (42.4) |
| POST /public/save-score (slip) | 1882 (14896) | **111** (884) |
| 5xx / network errors | 0 / 0 | 0 / 0 |
| C6C criteria (p95 < 500 ms, 0 5xx) | FAIL (the slip) | **PASS** |
| Server RSS, max over the run | 460 MB | **377 MB** |
| VM MemAvailable, min | 2144 MB | 2169 MB |

**Java GC:** 113 pauses in total. After warm-up they stayed under 10 ms. Longer pauses:
- three full GCs at startup, 83–189 ms (metadata threshold);
- one 191 ms full GC 84 s in, when the code cache filled (`CodeCache GC Threshold`). That is under the 200 ms pass
  mark, but too close, so the Stage 6 drop-in now sets `-XX:ReservedCodeCacheSize=128m`.

Java started in 13.8–16.5 s.

**Shutdown order (S12) on a real SIGTERM**, the signal systemd sends: Socket.IO closed first, then Tomcat's graceful
shutdown began and completed. That is the order 03 §3 requires.

## Not covered here (still Stage 7, on staging)

- The 8 h soak.
- `socketLoad` and the 200-client reconnect storm against Java.
- Failover and rollback drills.
- `benchmarkApi`/`loadTest` against Java: those scripts only start Node in-process. `meetDay --target` is the only
  one that takes an outside server.
- Runs with the nightly e2e running at the same time.

One run each, so treat the numbers as indicative, not statistically tight.
