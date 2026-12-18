# sashimi

Edit this file, not `CLAUDE.md` or `GEMINI.md`: they only import it.

## Commit policy

Follow [ADR-0002](docs/adr/0002-commit-policy.md) for every commit.

- Use Conventional Commits (`type(scope): subject`, scope optional). Choose `feat`, `fix`, `test`, `docs`, `chore`, `build`, or `deps`.
- Limit the entire header to 72 characters and omit the trailing period.
- Use `git commit -s` to add the required DCO `Signed-off-by` trailer to every commit.
- Rebase your branch onto `main` to update it. Use only **Rebase and merge** for PRs.

## Skills

The skills in [.agents/skills/](.agents/skills/) are shared by every agent. If your tool does not discover them, open `.agents/skills/<name>/SKILL.md` when a skill is requested and resolve its supporting files from that folder. The skills are written for Claude Code; read them this way:

- "the Skill tool", or `/<name>`: open `.agents/skills/<name>/SKILL.md` and follow it.
- A sub-agent: if your tool has none, do its brief yourself, one sub-agent after another, and keep each report separate.
- `/clear` or a fresh session: drop what you no longer need, or start a new session.

The Matt Pocock skills are vendored: don't edit them, their shortcuts in `.claude/skills/` or `skills-lock.json` by hand. `scripts/sync-skills.py` manages them, and CI fails on any drift. The `kotlin-*` and `quarkus-*` skills are local. See [docs/agents/skills.md](docs/agents/skills.md).

## Agent skills

### Issue tracker

Issues tracked as GitHub Issues via the `gh` CLI. See `docs/agents/issue-tracker.md`.

### Triage labels

Default canonical labels (needs-triage, needs-info, ready-for-agent, ready-for-human, wontfix). See `docs/agents/triage-labels.md`.

### Domain docs

Single-context layout (`CONTEXT.md` + `docs/adr/` at repo root). See `docs/agents/domain.md`.
