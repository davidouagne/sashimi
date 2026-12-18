# Parallel work with Git worktrees

## Start a ticket

From the original checkout, run `git worktree list`. Choose an unused branch name and a new sibling directory outside every existing checkout. Claude Code may request approval for worktree commands, depending on the shell.

Choose the base for `git worktree add -b <branch> <path> <base>`:

- **Independent ticket** — Fetch `origin` and use `origin/main` so a stale local `main` cannot affect the PR branch.
- **Shared spec** — The integration branch is the single PR branch created from `main` for the whole spec. Start each local ticket branch at the agreed tip of that integration branch. Use that same ref in the creation and verification commands below.

For independent ticket 42, run these commands from the original checkout. Stop if the fetch fails. `--no-track` keeps `origin/main` from becoming the ticket branch's upstream.

```sh
git fetch origin
git worktree add --no-track -b feat/42 ../sashimi-42 origin/main
git worktree list
```

Check that the new path lists `feat/42`. Enter it with `cd ../sashimi-42` in Bash or `Set-Location ../sashimi-42` in PowerShell. Run the following inside the new worktree:

```sh
git branch --show-current
git rev-parse HEAD origin/main
```

Verify the branch is `feat/42` and both commit IDs match. If either check fails, stop and confirm the intended branch and base with the ticket owner.

Edit and test in the new checkout. For a shared spec, hand off the signed-off ticket commits in order. The integration branch owner can cherry-pick them onto the integration branch and run the combined checks there. This keeps the PR history linear.

## Remove a finished worktree

Confirm the owner has finished. Inside the ticket worktree, check the branch and files:

```sh
git branch --show-current
git status --short --untracked-files=all --ignored
```

Verify the path and branch against the handover. If there are changes, untracked files or ignored outputs, preserve anything needed and let the owner finish cleanup. Git can discard ignored files even during ordinary removal.

Once the target is clean, return to the original checkout. Run `git worktree list` and confirm the path still points to the expected branch. Use `git worktree remove <path>` without forcing removal. Verify the worktree is gone and the branch remains:

```sh
git worktree remove ../sashimi-42
git worktree list
git branch --list feat/42
```
