# One set of agent instructions and skills for every coding agent

**Status:** accepted

Contributors use different coding agents (Claude Code, Codex, Copilot, Cursor, Gemini CLI). The repository's instructions and skills used to live in Claude Code's own files (`CLAUDE.md`, `.claude/skills/`) and plugin, which other agents do not read. The move to a shared setup must lose nothing for Claude Code: after it, a Claude Code session loads at least the instructions, skills, permissions and plugins it loaded before. The setup follows `aphp/fhir-mapbuilder`.

## 1. `AGENTS.md` is the single source of instructions

`AGENTS.md` holds the instructions; `CLAUDE.md` and `GEMINI.md` only contain `@./AGENTS.md`. Claude Code reads `AGENTS.md` only when no `CLAUDE.md` exists, and Gemini CLI does not read it by default, so each gets a one-line import file. Other agents read `AGENTS.md` directly. No other agent-specific instruction file is kept.

## 2. Skills live in `.agents/skills/`; Claude Code reads them through shortcuts

Every skill lives in `.agents/skills/<name>/`, which Codex and Copilot discover. Claude Code discovers only `.claude/skills/`, where `<name>/SKILL.md` is a shortcut: the skill's own front matter, so that Claude Code matches it on the same description, and a body telling it to read and follow `.agents/skills/<name>/SKILL.md`.

Rejected alternatives:

- **Symbolic links** from `.claude/skills/` to `.agents/skills/`: a Windows checkout can turn a link into a plain text file, and Claude Code would then silently lose every skill.
- **Skills in `.claude/skills/` only**, with a link from `.agents/skills/`: Claude Code keeps working, but Codex depends on the same fragile link, and the skills stay in a Claude-named folder.
- **Full copies in both folders**, kept equal by a script: no fragile link, but every skill twice in the diff and the review.

Consequence: Copilot reads both folders and lists each skill twice.

## 3. Upstream skills are vendored and pinned, not installed as a plugin

The Matt Pocock skills, previously the Claude Code plugin `mattpocock-skills`, are vendored. `scripts/sync-skills.py` writes `.agents/skills/`, the shortcuts and `skills-lock.json` (revision and per-file hash), CI fails on drift (`--check`), and `sync-skills.yml` proposes each upstream release as a PR for review. The plugin is disabled, as it would list each skill twice for Claude Code. `setup-matt-pocock-skills` is excluded: it writes into `CLAUDE.md`. See `docs/agents/skills.md`.

The local `kotlin-*` and `quarkus-*` skills have no synced upstream; their shortcuts are hand-written.
