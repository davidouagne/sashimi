# Parallel work with Git worktrees

## Start a ticket

From the original checkout, run `git worktree list`. Choose an unused branch name and a new sibling directory outside every existing checkout. Use `main` for an independent ticket or the designated integration branch for a shared spec. Confirm the local base points to the intended commit.

Use `git worktree add -b <branch> <path> <base>`. For example, for independent ticket 42:

```sh
git worktree add -b docs/42 ../sashimi-42 main
git worktree list
git -C ../sashimi-42 branch --show-current
git -C ../sashimi-42 rev-parse HEAD main
```

Check that the new path lists `docs/42` and the two commit IDs match before editing. For a shared spec, substitute the integration branch for `main` in both commands. If either check fails, stop and confirm the intended branch and base with the ticket owner.

Run edits and checks in the new checkout. Each worktree has its own files and index, but all share the repository's branches.

## Remove a finished worktree

From the original checkout, confirm the owner has finished and check the target:

```sh
git worktree list
git -C ../sashimi-42 status --short --untracked-files=all --ignored
```

Verify the path and branch against the handover. If there are changes, untracked files or ignored outputs, preserve anything needed and let the owner finish cleanup. Git can discard ignored files even during ordinary removal.

Only when the target is clean, use `git worktree remove <path>` without forcing removal. This keeps the branch. Verify both results:

```sh
git worktree remove ../sashimi-42
git worktree list
git branch --list docs/42
```
