# Agent instructions: mallakhamb-backend

This is the Spring Boot port of the Mallakhamb backend. Repo-wide rules,
commands and branch model: the root `CLAUDE.md`. Current task: `TRACKER.md`.
Decisions, findings and open questions: `MIGRATION-STATUS.md`.

**How to write code here:** [engineering/README.md](engineering/README.md)
routes you to the standards for your task. Each rule lives in exactly one
standards file; don't copy rules into other instructions, link to them.

Workflows (Claude Code skills in the repo-root `.claude/`; other agents read the same files):

| Task | Follow |
|---|---|
| Any change in this directory | `.claude/skills/mallakhamb-backend/SKILL.md` |
| Port one Node operation | `.claude/skills/port-unit/SKILL.md` |
| A new Code of Points PDF | `.claude/skills/cop-update/SKILL.md` |
| Review a diff | `.claude/agents/port-reviewer.md` |
