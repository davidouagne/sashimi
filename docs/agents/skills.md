# Shared skills

The skills in `.agents/skills/` come from the upstream plugin that [skills.json](../../skills.json) names. [skills-lock.json](../../skills-lock.json) pins its revision and the hash of every managed file. Claude Code reads them through the generated shortcuts in `.claude/skills/`. See the [upstream license](../../.agents/LICENSE-mattpocock).

`scripts/sync-skills.py` needs Python 3.10+ and Git, and never runs upstream code.

| Command | Effect | Network |
| --- | --- | --- |
| `python scripts/sync-skills.py --check` | Checks managed files against the lock and local shortcuts against their skills. CI runs it on every PR. | No |
| `python scripts/sync-skills.py` | Restores missing managed files from the locked revision. | Yes |
| `python scripts/sync-skills.py --update` | Moves the lock to the latest upstream release (highest `vX.Y.Z` tag). Never moves it back: a lock at or past that version is kept. | Yes |
| `python scripts/sync-skills.py --update <ref>` | Rewrites the lock at `<ref>`: the locked commit after changing `exclude`, or an unreleased upstream fix you need now. | Yes |

Add `--mirror <path>` to fetch from a local Git mirror, offline.

The script refuses to overwrite a managed file you edited, or to put a file where an unmanaged one sits. It checks every target before it writes any. To change a skill, change it upstream.

## Local skills

Edit `kotlin-*` and `quarkus-*` skills in `.agents/skills/<name>/SKILL.md`. Copy the complete front matter, including both `---` lines, into the matching `.claude/skills/<name>/SKILL.md` shortcut. Keep the shortcut body pointing to the skill.

`--check` discovers local skills and shortcuts in both trees. It compares the front matter as text, ignoring line endings and Markdown bodies. If a pair is incomplete, restore the missing file or remove the orphan shortcut when retiring a skill. Fix missing, empty or unterminated headers before copying them. Run `python scripts/sync-skills.py --check` again to verify the repair. The check writes nothing and these local files stay outside the lock.

## Excluded skills

`exclude` in `skills.json` lists skills the repo does not vendor:

- `setup-matt-pocock-skills`: it writes its block into `CLAUDE.md` whenever that file exists, which would split the instructions that `AGENTS.md` holds for every agent. Edit the `## Agent skills` section of `AGENTS.md` and `docs/agents/*.md` by hand instead. Other skills that say "run `/setup-matt-pocock-skills`" find that setup there.

## Weekly update

The Sync skills workflow (`.github/workflows/sync-skills.yml`) runs `--update` every Monday, or on manual dispatch, and opens a `chore/sync-skills-*` PR when upstream published a newer release. It needs the repository setting that allows GitHub Actions to create pull requests. The PR is opened with `GITHUB_TOKEN`, which triggers no `pull_request` workflow: close and reopen it to run the required checks. Before merging, review the pinned revision, the license, the skill instructions and any bundled script.
