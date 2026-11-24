# MongoDB conventions

Owns: persistence. Design: `docs/springboot-migration/02-TARGET-ARCHITECTURE.md` §6 and ADR-002/004/008.

- Same collections, field names, enum values, indexes and `__v` as Mongoose (D1). Spring Data MongoDB with `MongoTemplate`; derived repositories only for simple CRUD.
- Field paths come from the generated `<Doc>Fields`; never a path string.
- Every write goes through `MongooseCompat`: `createdAt` on insert, `updatedAt` on every write, `__v: 0` on insert, `$inc __v` where Mongoose increments it.
- No automatic index creation. Indexes are declared in `IndexCatalog` and reconciled at startup by `IndexReconciler`, which reports conflicts and never fixes them. (Judge unique indexes include `competitionTypes`: finding F8.)
- Reading a user collection always uses the generated projection (recipe P1). There is no "find everything" method on a user collection.
- Writes to `registeredTeams[]` only through `CompetitionEntriesStore`, addressed by team (recipe P4).
- Writes to score sheets only through `ScoreSheetStore`, `__v`-guarded with retry (recipe P5).
- Aggregation pipelines are ported stage by stage in Node's order, with the Node `file:line` above each (recipe P3).
- Mixed and map fields are `org.bson.Document` / `Map<String, Object>` in documents and normalised in code, as Node does.
- Transactions only where Node already depends on one, or where a recipe says so.
- All reads go to the primary.
- Tools and tests only ever connect to `mongodb://127.0.0.1/twin_test_*` or Testcontainers. Never `Server/.env`, never Atlas.
