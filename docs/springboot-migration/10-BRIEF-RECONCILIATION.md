# 10 — Reconciling the master engineering brief with plan revision 4

**Date:** 2026-11-24. **Input:** the owner's "Master Engineering Plan & Implementation
Prompt" (the *brief*), pasted on 2026-11-23. **Against:** plan revision 4
([README](README.md), D1–D9, ADR-001…015) and this repo at `b3516d3`.

The brief and revision 4 agree on almost everything: modular monolith, MongoDB
kept, Socket.IO protocol kept, `:app` subproject, deterministic generators plus
skills, a versioned COP rulebook with a person approving every edition, an LLM
that never scores. This file records **only** where they differ, what was
decided locally, and what still needs the owner. Nothing here changes a wire
contract.

## 1. Stage 0 audit: what exists and what is missing

The brief's Stage 0 asks for 12 audit deliverables. Revision 4 already holds
most of them. **But it was written against old-repo `e364596` (2026-11-14), and
the snapshot here is `1ccade8`: 44 commits later, 74 files in `Server/src`
(+2650/−281).** These changed: `cop-rules.js`, 10 models (`Competition`,
`Score`, `TieBreakDraw`, `Qualification`, `WalkInRegistration`, …), 6 route
files, the cookie and login-response utilities, and the qualification and age
eligibility utilities. Every inventory below must be refreshed before it is
trusted.

| # | Brief deliverable | Where it lives now | State |
|---|---|---|---|
| 1 | Existing architecture diagram | [01 §2](01-AUDIT.md), `Server/MEMORY/01-ARCHITECTURE.md` | Refresh |
| 2 | Module inventory | [02 §2](02-TARGET-ARCHITECTURE.md), `Server/MEMORY/modules/` | Refresh |
| 3 | API inventory | [API-MATRIX](API-MATRIX.md) (220 ops, generated from `Server/docs/openapi.json`) | Regenerate: 6 route files changed |
| 4 | Database inventory | [01 §4](01-AUDIT.md), `Server/MEMORY/04-DATA-MODEL.md` | Refresh: 10 models changed |
| 5 | Socket.IO event inventory | [01 §6](01-AUDIT.md), [03 §5](03-REALTIME.md) | Re-check |
| 6 | Auth and authorization report | [01 §5](01-AUDIT.md), `Server/MEMORY/06-AUTH-AND-SECURITY.md` | Refresh: cookie and login utilities changed |
| 7 | AI skills and scripts audit | [07](07-CODEGEN-AND-AGENT-KIT.md), agent-kit (now `mallakhamb-backend/engineering/` + `.claude/`) | Done in §4 below |
| 8 | Code quality assessment | [01 §8, §11](01-AUDIT.md) | Re-check |
| 9 | COP document assessment | [09 §1](09-COP-RULEBOOK-ENGINE.md) + §3 below | **New facts in §3** |
| 10 | Migration dependency graph | [06 §3](06-ROADMAP.md) | OK |
| 11 | Technical debt report | [01 §8](01-AUDIT.md) | Re-check |
| 12 | Risk register | [01 §12](01-AUDIT.md) | Add R-new below |

The frontend audit (brief §2.2) lives in `Web/MEMORY/`, [03 §1](03-REALTIME.md)
and the API matrix. The performance baseline (brief §12) lives in [01 §10](01-AUDIT.md).

**This refresh is the old Stage 1 task "Discovery refresh"**, moved forward:
it reads only local files, so D2 does not block it.

## 2. Conflicts between the brief and revision 4

### Decided here (local and reversible; recorded in MIGRATION-STATUS)

| # | Topic | Brief | Rev 4 | Decision |
|---|---|---|---|---|
| K1 | Spring Boot | **4.2.0** | 4.1.2 (D9) | **4.2.0.** It is GA, and the owner's new Initializr skeleton already uses it. D9 is amended. Rev 4 rejected 4.2 only as a "snapshot or RC". |
| K2 | Gradle | wrapper 9.9.2 | "Gradle 9" | 9.9.2, already in the wrapper. |
| K3 | Score arithmetic | "`BigDecimal` for scoring" | `JsNumber`: doubles with exact `toFixed` parity, golden vectors | **Keep `JsNumber`.** BigDecimal arithmetic would give different results from Node on real sheets, and the brief forbids silent recalculation of historical results. `BigDecimal` is used only inside `JsNumber` (for `toFixed`). Money follows whatever the fees engine's golden vectors show; this has not been checked yet. |
| K4 | Generator and context scripts | `new-module.ps1`, `build-ai-context.ps1` | Node port kit (`tools/node`, which `require`s `Server/src`) | **Node does the work; thin `scripts/*.ps1` wrappers** with the brief's names call it. The generators must read the Node source, and CI runs Linux. |
| K5 | Skill location | `mallakhamb-backend/.claude/skills/` | `.claude/` at repo root (Stage 2) | **Repo root `.claude/skills/`.** Sessions open at the repo root. `mallakhamb-backend/AGENTS.md` is a short pointer, with no copied rules. |
| K6 | Standards layout | `engineering/standards/*.md` (10 files) | `agent-kit/CONVENTIONS.md`, `RECIPES.md`, 08 | **Adopt the brief's layout** in `mallakhamb-backend/engineering/` in Stage 2. Each rule lives in one file only. `CONVENTIONS.md` is split, not copied. |
| K7 | Stage numbering | 0–9 | 0–8 with dates and gates | **Keep rev 4's numbering** (the dates hang off D2 and the meet calendar). Mapping in §5. |
| K8 | Spring Modulith | evaluate | Gradle subprojects + ArchUnit | A half-day check in the Stage-2 spike. ArchUnit stays the default. Modulith comes in only if it works on Boot 4.2 and adds something ArchUnit doesn't. |
| K9 | OpenTelemetry, Docker | evaluate | OTel rejected (one service); systemd, no Docker | No OTel. A Dockerfile only for local/CI integration (Testcontainers already covers Mongo). Production stays systemd (D3). |
| K10 | Parallel agents | — | D4: "parallel worktrees" | **Superseded** by the owner's no-worktree rule (2026-11-23). One module branch at a time. |
| K11 | Enum codes | example uses `registration_open`-style codes | wire values copied from Node | Wire values come from Node byte for byte. The brief's example is only illustrative, as it says itself. |

### Needs the owner

| # | Topic | Brief | Rev 4 | Recommendation |
|---|---|---|---|---|
| **O1** | **COP admin in the app** | Upload PDF, extraction progress, review, simulate, publish and roll back, all in the app. Editions stored in MongoDB. The AI interpretation runs as an app pipeline. | Rulebook as committed JSON files. The reader is a Claude skill run by a developer. In-app upload is "only if the owner asks" (ADR-015). | **Do both, in order.** Stage 3: the rulebook runtime (unchanged). Right after cutover: the skill, self-tested on the 2022 PDF. Then the in-app admin as a **post-cutover, additive** feature with a `cop_editions` collection, new routes and new Web screens. It is a new user flow and needs Web changes, which this repo freezes until cutover. The in-app extractor would also need an LLM API key and an OCR path on the VM. |
| **O2** | **External servlet container** | "Verify deployment to the intended external Servlet 6.1+ container" | `java -jar` only. External Tomcat is not supported (Netty Socket.IO port, AOT cache, systemd limits). | **`java -jar` under systemd stays the deployment** (this is what `deploy/` shows). Add one CI smoke test that deploys the war to a throwaway Tomcat 11, to prove the artifact is valid. Socket.IO stays off in that test. |
| **O3** | **Local code before 21 Dec** | Stages 1–3 now | README: "No migration code … before 21 Dec". CLAUDE.md (2026-11-23): only *shared* things are frozen. | **Allow local, unpushed work in this repo now** (audit refresh, Gradle foundation, standards, generators, engines against golden vectors). Nothing touches CI, VMs, the old repo or real data. This matches CLAUDE.md and the skeleton that already exists. |

## 3. COP document assessment (brief §2.4)

Checked with PyMuPDF on `Server/docs/COP Mallakhamb.pdf` (the Web copy is
byte-identical):

- **sha256** `a59f1d503ad22f0911c177562ee87d6f1c7bb1de280775d1c6788cab4b722c2f`, 78 pages.
- The cover says **"EDITION – November, 2022"**. The PDF metadata says it was
  printed on 2023-09-17 from a Word file titled *"COP MS WORD FINAL Aug. 2023"*.
  The code's label `COP Nov 2022` matches the cover. The August 2023 print may
  differ from what Node encodes. **This is unverified**: the reader's self-test
  will settle it.
- **English only.** No page has Devanagari in its text layer. The scanned
  pages sampled also carry English labels. Marathi support is therefore not
  needed for this edition. The pipeline should still keep it possible.
- **46 pages have a text layer** (rules, §1.12 tie-break, competition types,
  deductions). **32 pages are image-only** (PDF pp. 33–66, printed pp. 26–59).
  These are the element catalogue: drawings with A/B/C class element names.
  The pipeline needs OCR **only** for these pages. `ocr/` already ships PyMuPDF.
- The rule categories in the brief that do appear: difficulty classes and
  values, execution, combination, deductions, eligibility and age groups,
  tie-break. Bonus points have not been checked yet.

The authoritative PDF **is** available, so COP rule work is not blocked.

## 4. Existing AI skills and scripts (brief §2.3)

- `agent-kit/` (`port-unit`, `cop-update`, `port-builder`, `port-reviewer`,
  `CONVENTIONS`, `RECIPES`) is a draft and is not installed in `.claude/`. A
  scan finds no stale references (no Maven, no 4.1.2, no worktrees).
- **Missing, though CLAUDE.md names them:** `mallakhamb-backend/TRACKER.md`,
  `MIGRATION-STATUS.md` (both created now) and **`mallakhamb-backend/tools/node/`**
  (the generators, `golden`, `twinrun`). The `npm run gen/golden/twin` commands
  in CLAUDE.md do not run yet. The only tool that exists is
  `docs/springboot-migration/tools/gen-api-matrix.js`.
- The brief also asks for an `implement-feature` and a `code-review` skill.
  `port-unit` covers the first while porting. `port-reviewer` covers the second.
  After cutover, `implement-feature` is `port-unit` without the Node oracle.
  Build it then, not now (YAGNI).

## 5. Stage mapping

| Brief stage | Rev 4 stage |
|---|---|
| 0 Audit | 0 + Stage-1 discovery refresh (now) |
| 1 Standards, ADRs, skill structure | 2 (milestone 2a) |
| 2 Gradle foundation | 2 |
| 3 Coding automation | 2 (generators, `portCheck`, pilot) |
| 4 Core backend | 2 (skeleton gate) |
| 5 Business modules | 3 (engines) + 4 |
| 6 Real-time | 5 |
| 7 COP intelligence | 3 (runtime); after cutover (reader, admin; O1) |
| 8 End-to-end | 6 |
| 9 Production readiness | 7 + 8 |

## 6. New risk

| # | Risk | Mitigation |
|---|---|---|
| R-new-1 | The audit is 44 commits stale. Porting from it would copy old behaviour. | Refresh first (TRACKER S0). Re-sync rule in CLAUDE.md for later drift. |
| R-new-2 | The Gradle wrapper cannot download its distribution here (connect timeout on 2026-11-24). The skeleton build is **unverified**. | Retry on a working network, or pre-seed `~/.gradle/wrapper/dists`. |
| R-new-3 | The COP was printed in Aug 2023 but the code says Nov 2022. A later amendment may not be in Node. | Reader self-test diff, owner review of any difference. |
