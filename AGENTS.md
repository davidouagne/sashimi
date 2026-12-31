# sashimi

Edit this file, not `CLAUDE.md` or `GEMINI.md`: they only import it.

## Git safety

Create a branch from `main` and leave PR merges to maintainers.

- Never force-push, including with `--force-with-lease`. After the first push, make changes in new commits.
- Never push directly to `main`.
- Never merge a pull request.

## Commit policy

Use Conventional Commits for every commit ([ADR-0002](docs/adr/0002-commit-policy.md)). Keep the full `type(scope): subject` header within 72 characters, with no trailing period. The scope is optional.

- Only `feat`, `fix` (including security fixes) and `deps` (bundled dependency updates) trigger a release.
- Other types are `test`, `docs`, `build` and `chore`. Use `build` or `chore` for CI changes and `chore` for refactors.
- Use `git commit -s` to add the required DCO `Signed-off-by` trailer to every commit.
- Keep a clean history without merge commits. Never merge `main` into your branch. PRs land on `main` only via **Rebase and merge**.
- Before the first push, rebase onto `main` if needed. If a published branch needs a rebase, stop and ask a maintainer to handle it.

## Working in parallel

For parallel tickets or a shared spec, follow the [worktree guide](docs/agents/worktrees.md). Give each ticket its own branch and worktree.

Before editing, run `git status --short` and agree on who owns shared files. At handover, list the branch, affected files, checks run and remaining dependencies.

## Architecture

The code follows a hexagonal architecture ([ADR-0007](docs/adr/0007-hexagonal-architecture.md)), and `ArchitectureTest` fails on any violation. Fix the dependency rather than relax a rule; changing a rule requires updating the ADR.

## Before pushing

Run the [Gradle checks](CONTRIBUTING.md#opening-a-pull-request) locally.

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
