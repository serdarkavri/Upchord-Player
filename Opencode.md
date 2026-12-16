# Opencode.md — UpChord

Read `AGENTS.md` first for the repository map, build commands and conventions.
Read `Memory.md` for durable decisions and known failure modes. This file adds
only OpenCode-specific working rules.

## Working rules

- Inspect the repository before editing. Use file reads and targeted searches;
  do not assume structure from names.
- Keep changes scoped. One concern per change. No drive-by refactors or
  reformatting.
- Preserve existing comments, especially those recording measured failures.
- Prefer dedicated tools over shell commands when a tool can do the job.
- Run the relevant tests and build the affected variant. Do not claim a build
  or test passed unless it was run.
- Never write secrets, keystores, `local.properties`, APKs or build output into
  the repository.

## OpenCode specifics

- This repository has no OpenCode-specific configuration; `AGENTS.md` is the
  canonical instruction file.
- `AGENTS.md` is tracked; `.claude/` and other local agent session files are
  gitignored.
- Use the Gradle wrapper (`./gradlew`), not a system Gradle.
- Android modules `:app`, `:tv` and `:wearos` are included only when an Android
  SDK is present.
- Web commands run from `web/` with corepack pnpm and Node 22+.

## Commits and PRs

- No `Co-Authored-By` trailer and no AI attribution line.
- Commit messages in normal English: what changed and why.
- Code, comments and docs: English.
- The source protocol is an **addon**, never "Eclipse".
