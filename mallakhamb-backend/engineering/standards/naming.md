# Naming

Owns: names of classes, methods, records and constants.

- Controller method = the Node route's **operationId** (generated).
- Application service method = the use case as a verb phrase (`submitEntry`, `unlockAthlete`). Aliases (an admin route and a superadmin route doing the same thing) call one service method.
- Records: `<Thing>Request` and `<Thing>Response` in `web.dto`; `<Thing>Document` in `infrastructure`; plain nouns in `domain`.
- Mappers for composed responses: `<Thing>Mapper` in `web`.
- Booleans read as questions: `isSubmitted`, `hasMinimumJudges`, `canMoveTo`.
- Packages are lower-case, singular module names (`modules.scoring`, not `modules.scores`).
- Test classes: `<ClassUnderTest>Test` (unit), `<Feature>IT` (integration); test methods describe the rule (`fourJudgePanelDropsHighAndLow`).
