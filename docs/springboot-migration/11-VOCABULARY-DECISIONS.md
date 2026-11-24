# 11 — Vocabulary decisions (milestone 2a, part 1)

**Date:** 2026-11-24. **Input:** `mallakhamb-backend/generated/VOCABULARY-DRIFT.md`
(gen-enums and gen-catalogues at `1ccade8`). **Rule (08 §16):** each concept gets one
Java definition, and **no stored or wire value changes**. Where Node allows a
different set of values per field, Java keeps one type and the field accepts a
named **subset**. The generated document mapping enforces the subset, so a
field can never hold more than Node lets it.

These are local, reversible design choices (CLAUDE.md), taken by the lead.
They are enforced by the kernel generator (`tools/node/gen/kernel.js`): it
fails if any Mongoose enum field isn't covered by a decision below.

## Enum drift (E-rows)

| Row | Concept | Decision |
|---|---|---|
| E1 | **ageGroup**: entry pattern (7 COP brackets + `Custom…`) on Player, Team, entries, qualifiers; category pattern (+ `AllAges`) on Judge, Score, PerformanceOrder, TieBreakDraw, Qualification, startedAgeGroups | One **value type** `AgeGroup` (a record over the wire string), not an enum (F7). COP brackets and `ALL_AGES` are constants. Two parsers with Node's two patterns: `AgeGroup.entry(s)` (refuses `AllAges`) and `AgeGroup.category(s)`. Ranges, labels and order are COP/competition data, resolved in the engines, not in the kernel |
| E2 | **apparatus**: Qualification allows `null` | One enum `Apparatus`. `null` is an absent field (a nullable field, never a `NONE` constant: 08 §3) |
| E3 | **competitionType**: slug on most documents; slug subset `competition_2|3` on Qualification; display form `Competition I..III` on Score | One enum `CompetitionType` (wire = slug) with `display()` and `fromAny()`. Score stores the display form through `DisplayForm` (08 §4). Qualification's field accepts the named subset `CompetitionType.FINALS` |
| E4 | **gender**: WalkInRegistration rows allow `null`; Team stores it as `sex` | One enum `Gender`; nullable on walk-in rows; `Team.sex` is a field named `gender` mapped to `sex` |
| E5 | **userType**: five different lists (AccountRequest.userType, decidedBy.userType, AuditLog.adminType, RefreshToken.userType, Admin.role) | One enum `Role` (`player`, `coach`, `judge`, `admin`, `superadmin`) with named subsets, one per field: `ACCOUNT_REQUESTERS`, `REQUEST_DECIDERS`, `AUDITED_ACTORS`, `ADMIN_ROLES`; RefreshToken takes all. `Player.levelTeams[].setByType` adds `system`, which is not a role: a separate enum `LevelSetBy` |

Same field name, separate concepts (report §1.2): each gets its own enum:
`AccountRequestStatus`, `CompetitionStatus`, `QualificationStatus` (also
`slices[].status`), `WalkInStatus`; `AccountRequestKind`, `ImportKind`;
`TransactionSource`, `RowSource`. `newEmailType` (self/guardian) is the subset
`EmailType.CONTACT` of `EmailType` (self/guardian/none).

## Error codes (C-rows)

All 24 inline codes (C1–C24) join the one `ErrorCode` catalogue with their
wire values unchanged, and so do all 24 registry codes, including the 17 never
referenced (the union, F14). Keeping an unused code costs nothing; dropping one
could break a path the text scan missed. Each code's HTTP status is taken from
its Node throw sites. A code thrown with two different statuses is a finding,
not a choice. This is done in part 2 (`platform.error`, which needs Spring), not in the kernel.

## Socket events (S-rows)

| Row | Decision |
|---|---|
| S1/S3 `edits_restored` | Joins the `RealtimeEvent` catalogue (Node emits it, the Web app listens) |
| S2 `scores_saved_error` | **Not ported.** Node never emits it; the Web listeners are dead code. No Java event |
| S4 `score_saved` (two constants) | One `RealtimeEvent.SCORE_SAVED` |

`RealtimeEvent` lives in `:app` (`realtime.api`), part 2.

## Corrections to plan 08

- **Typed ids wrap the 24-hex string, not `org.bson.ObjectId`** (08 §5). The kernel is JDK-only. Conversion to `ObjectId` happens once, in `platform.mongo`. Ids are normalised to lower case, as `new ObjectId(hex).toString()` does.
- **`WireEnums.parse` throws the kernel's `UnknownWireValueException`** (08 §3 said `ValidationException`, which lives in the platform). `GlobalExceptionHandler` maps it to Node's validation error.
- **The kernel vocabulary is generated**, never hand-edited (`GENERATED` header). The exceptions are the small hand-written core: `WireEnum`, `WireEnums`, `UnknownWireValueException`, `DisplayForm`, `AgeGroup`, `EntityIds`.
