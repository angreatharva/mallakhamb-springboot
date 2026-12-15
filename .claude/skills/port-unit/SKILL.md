---
name: port-unit
description: Port one Node operation (by operationId) or one cluster of operations to the Spring Boot backend in mallakhamb-backend/, from its context pack, until portCheck is green. Use when asked to port a route, a unit, an operationId, or the next units of a module in the Mallakhamb Spring Boot migration.
---

# Port one unit to Spring Boot

> **Status (2026-11-24):** the context packs (`tools/node/context-pack`), the
> generated skeletons and `portCheck` are built in Stage 2 and don't exist yet.
> If `mallakhamb-backend/.port/` is missing, stop and say so; don't port by hand.

You fill in **generated** Java skeletons so they behave exactly like the Node
code in the context pack. Node has already decided the behaviour: don't improve
it, redesign it, or add features.

## Inputs (read these, and only these)

1. `mallakhamb-backend/engineering/README.md`, then only the standards files it routes you to for this unit, and `engineering/recipes.md` for the recipes the pack tags (once per session).
2. The pack: `mallakhamb-backend/.port/packs/<operationId>.md`. If it's missing, run `node mallakhamb-backend/tools/node/context-pack <operationId>`.
3. The Java files the pack lists under "Edit these". Open other files only when `portCheck` names them.

Never open whole Node services: the pack has the reached functions with
`file:line`. If something the logic needs is missing from the pack, write
`pack-gap: …` in the unit file (it's a kit bug) and read only that function.

## Steps

1. Read the unit state `mallakhamb-backend/.port/units/<operationId>.json`. If `status` is `green` or `accepted`, stop. If `attempts >= 3`, stop and report the blocker.
2. Implement the use-case method in its **scaffold** (the application-service method that throws `NotPortedException`), following the recipe(s) tagged in the pack and the exemplar module `modules/team` for structure.
3. Follow the standards. The ones units most often break: the lookup table in `standards/enums-and-types.md` (no literal for any catalogued concept; `needs-lead` when one is missing), `standards/api-conventions.md` (never add a response field), `standards/mongodb-conventions.md` (the two stores), `standards/realtime-conventions.md` (publish after the write).
4. Porting rules:
   - Don't edit files marked `GENERATED`, another module's packages, or `platform/`. If you need a change there, record `needs-lead: …` and stop the unit.
   - Keep each edit small; don't rewrite whole files; don't reformat (the hook formats).
   - If Node looks wrong, port it as it is and note it in the unit file.
5. Run `./gradlew portCheck --op=<operationId> --quick` while iterating and `./gradlew portCheck --op=<operationId>` to finish (from `mallakhamb-backend/`; `gradlew.bat` on Windows).
6. Fix only what the report names. **At most 3 full cycles.** After the third red run, stop.
7. Update the unit file: `status` (`green` | `blocked`), `attempts`, `recipes`, and one line of `notes` (a non-obvious decision or the blocker).
8. Move to the next unit in the order the lead gave, or stop if there is none.

## Report

One line per unit: `<operationId>: green | blocked (<reason>)`. No code in the
report; the diff is in git.
