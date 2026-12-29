# Fixes for the old repo (approved, O7)

Two production bugs found while porting. The owner approved fixing both on
2026-12-16 (O7). They must not ship before 21 Dec 2026 (D2: the December meets
run on Node).

| Patch | Finding | What changes |
|---|---|---|
| [F45-team-fields.patch](F45-team-fields.patch) | F45, security, medium | A team is created and updated with `name` and `description` only (`sanitizeTeamData`, and coach.service.js `createTeam`). Before, any field in the body was saved, so a coach could name any coach as a co-coach of their team. The Web app only sends `name` and `description`, so no screen changes. |
| [F53-model-email.patch](F53-model-email.patch) | F53, medium | The Coach, Player and JudgeAccount models accept a top-level domain of 4+ letters (`.info`, `.email`, `.online`). The new pattern also has no nested repetition, so it cannot backtrack badly. |
| [K166-alert-rules-java.patch](K166-alert-rules-java.patch) | K166, monitoring | Not part of O7. `apply-alerts.js` gets the two rules already live in Grafana since 2026-12-29. Then run `node deploy/monitoring/alerts/export-yaml.js` to regenerate the YAML. No jest test, no deploy. |

Each patch includes its jest test. Checked on 2026-12-16:

- The patches apply cleanly to the `1ccade8` snapshot and to the old repo's `master` at `5579135` (dry run only).
- With the fixes: the new tests pass (39), unit and security suites pass (1,088), and the related integration suites pass (107).
- Without the fixes: 14 of the new tests fail.

## After 21 Dec

1. In the old repo, on a branch from `master`, run
   `git apply docs/springboot-migration/fixes/F45-team-fields.patch` (and F53),
   using this repo's copy of each patch. Then run `npm test` in `Server/` and open a PR. The owner merges and deploys it.
2. Here, run `Sync Node reference to <sha>` (CLAUDE.md), which re-syncs `Server/` and `Web/`.
3. Re-record the oracles that pin the old behaviour, then change Java to match:
   - F45: `contract:teams` sends a `coCoaches` in the body. Java's `TeamService.sanitizeTeamData` and the coach team create (K87) pick the same two fields.
   - F53: `contract:walkincoach` records the `.test` refusal. Java's model email pattern takes the new one.
4. Close F45 and F53 in `MIGRATION-STATUS.md`.
