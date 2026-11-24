---
name: mallakhamb-backend
description: The workflow for any change in mallakhamb-backend/ (the Spring Boot port of the Mallakhamb backend) that is not a routine port-unit - platform code, engines, a new standard or generator, a fix, a review. Says which engineering standards to load for the task, how to plan, which checks to run, and how to report. Use before writing or changing Java, Gradle or port-kit code in this repo.
---

# Working in mallakhamb-backend

For a routine port of one operation, use the `port-unit` skill instead. For a
new COP PDF, use `cop-update`.

## 1. Understand (read little, read the right thing)

1. `mallakhamb-backend/TRACKER.md` (the `[~]` task) and the open items in `MIGRATION-STATUS.md` that touch this task.
2. `mallakhamb-backend/engineering/README.md`, then **only** the standards this task needs:

| Task | Load |
|---|---|
| Engine (scoring, ranking, fees, eligibility, panel, running order, qualification) | testing-conventions, enums-and-types, java-style |
| Platform: config, web, errors, JSON | architecture, api-conventions, error-handling, java-style |
| Security, auth, cookies, CSRF | security-conventions, api-conventions, error-handling |
| Persistence, stores, indexes | mongodb-conventions, enums-and-types |
| Socket.IO | realtime-conventions, security-conventions |
| A module use case by hand | architecture, enums-and-types, recipes.md |
| Gradle, dependencies | architecture (subprojects); CLAUDE.md commands |
| Port kit (`tools/node`) | testing-conventions; CLAUDE.md (never `Server/.env`) |

3. The Node behaviour you are matching: `Server/MEMORY/` for the map, then the specific `Server/src` functions (with `file:line`). Never edit `Server/` or `Web/`.
4. The closest existing Java to copy the shape from (`modules/team` once it exists), found with Grep, not by reading whole packages.

## 2. Plan

Write a short plan before editing: the files you'll change, the behaviour each
change must have (with the Node `file:line` it matches), and the check that
proves it. If the task needs a decision that is shared or irreversible
(CLAUDE.md "Rules that don't bend"), stop and ask. A local, reversible choice:
make it and record it in `MIGRATION-STATUS.md` (K-rows).

## 3. Implement

Small, verifiable slices. Follow the standards you loaded; if a standard is
missing or wrong for this case, change the standard (one file) in the same
change, and say so in the report.

## 4. Check (run them; never report a check you didn't run)

From `mallakhamb-backend/`:
- `./gradlew spotlessApply` then `./gradlew clean check :app:bootWar`
- After a dependency change: `./gradlew resolveAndLockAll --write-locks` and `./gradlew --write-verification-metadata sha256 check`
- Engines: the golden-vector tests for the edition
- Port kit: `cd tools/node && npm test && npm run golden:verify`

## 5. Review

Review your own diff against the standards you loaded (or run the
`port-reviewer` agent on it). Run the `security-review` skill when auth,
cookies, CSRF, CORS or user data are touched.

## 6. Record and report

- Tick the task in `TRACKER.md` and add a Log row; new findings, decisions and drift go to `MIGRATION-STATUS.md`.
- Update a plan document in `docs/springboot-migration/` only if the change alters a decision or contract it states.
- Report in a few lines: what changed, which checks ran and their results, what is left or risky.

## Token discipline

- Don't print or re-read whole files or the project tree; use Grep and line ranges.
- Load standards per the table, not all of them.
- Prefer generators and templates to writing boilerplate; prefer the twin-run and golden vectors to reasoning about expected outputs.
