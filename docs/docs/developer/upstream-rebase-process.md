# Taking An Immich Update

Gallery is a fork of Immich. An update merges an Immich release into Gallery in
one commit with two parents, Gallery's branch and the Immich release. Gallery's
own commits are never rewritten. The reasons are in
[`specs/2026-12-31-upstream-merge-design.md`](https://github.com/open-noodle/gallery/blob/main/specs/2026-12-31-upstream-merge-design.md).

A merge without conflicts is not a finished update. Immich can change something
Gallery builds on in a way that merges cleanly and drops Gallery behaviour, so
the checks below matter as much as the conflicts.

## Source Of Truth

Fork ownership is tracked in:

```text
docs/fork/ownership.yml
```

The manifest is the source of truth for:

- fork-owned files and directories
- upstream extension paths where Gallery behavior is injected into upstream code
- expected symbols that must survive in extension files
- Gallery-owned database migrations and migration globs
- shipped mobile Drift versions
- generated artifacts that need explicit review
- CI workflow invariants
- package patches
- risk patterns and required checks

If a fork feature is missing from the manifest, add it there first.

## 1. Start

Start from a clean `main`, on a new branch, with both Immich releases fetched:
the one Gallery is on (`upstream.version` in `branding/config.json`) and the one
you are taking.

```bash
git fetch origin main
git switch -c update/immich-vX.Y.Z origin/main
git fetch https://github.com/immich-app/immich.git \
  refs/tags/vOLD:refs/upstream/vOLD refs/tags/vX.Y.Z:refs/upstream/vX.Y.Z
make upstream-merge TARGET=refs/upstream/vX.Y.Z
```

The command settles the conflicts that have one right answer:

| Files                                                                                                              | What it does                                                              |
| ------------------------------------------------------------------------------------------------------------------ | ------------------------------------------------------------------------- |
| Paths Gallery deleted on purpose (`FORK_DELETED_PATHS` in `tools/upstream-preflight/src/fork-deletions.ts`)        | They stay deleted, also when Immich adds files under them                 |
| Files Gallery replaced (`KEEP_OURS` in `src/upstream-merge.ts`): translated readmes, artwork, the two People pages | They stay as Gallery has them                                             |
| Lockfiles, API spec, SDK, SQL query docs                                                                           | It takes Immich's side, to be generated again                             |
| Import lists in `.ts` and `.svelte`                                                                                | It merges them as sets: what each side added, minus what one side removed |

It prints what it settled and what Immich changed in every file it kept or left
deleted. **Read that part.** Those files no longer conflict, so nothing else will
tell you about a fix you need. The report is also saved; the last line says where.

`git merge --abort` takes you back to the start.

## 2. Settle the rest

What is left are normal conflicts. Settle each one and `git add` it. When Immich
deleted a file that Gallery changed, or the other way round, decide where
Gallery's change goes now. If Gallery deletes one more Immich file for good, add
it to `FORK_DELETED_PATHS`.

Set `upstream.version` in `branding/config.json` to the new release. The next
update starts from it.

## 3. Generate, format and commit

Run the generators the report lists, then format and `git add` the result.

```bash
make upstream-merge CONTINUE=1
```

This refuses while a conflict, a conflict marker or an unadded file is left. It
then runs the server and web type checks and creates the merge commit.

After that, run the tests of what the update touched, and always these:

```bash
make ci-invariants-check
make fork-patches-check
make commit-autolink-check RANGE=refs/upstream/vX.Y.Z..HEAD
node i18n/gallery/merge.mjs --check
pnpm --filter @gallery/upstream-preflight run test
```

`make upstream-preflight` lists the incoming Immich commits by risk. Run it before
the merge to see what to test. Fixes go into normal commits after the merge.

## 4. Keep up with `main`

While the branch is open, bring Gallery's new commits in with a normal merge:

```bash
git fetch origin main
git merge origin/main
```

Do not rebase the branch and do not force-push it. Contributors' open pull
requests need nothing special either: they merge `main` as usual.

## 5. Land it

Open a pull request against `main` and land it with **Create a merge commit**.
Never squash or rebase it: both drop the Immich release from `main`'s history,
and the next `make upstream-merge` then stops because it cannot find its base.
GitHub's count of how far Gallery is behind Immich would also stay as if the
update had never landed.
Only an Immich release lands on `main`, never a commit in between.

To review only the decisions the update made, compare the merge commit with the
merge as Git left it:

```bash
M=<merge commit>
git diff "$(git merge-tree --write-tree --merge-base=refs/upstream/vOLD $M^1 $M^2 | head -1)" $M
```

Afterwards, check that the release is part of `main`:

```bash
git fetch origin main
git merge-base --is-ancestor refs/upstream/vX.Y.Z origin/main && echo ok
```

## Release Candidates And Long Updates

Build release candidates from the update branch and tag them there. Its commits
do not change, so every RC stays in the history of the release that follows.

A large update can take Immich in steps: run `make upstream-merge` again on the
same branch with a later target. It then starts from the Immich commit the branch
took last, which the merge commit records in its message. The last step before
landing must be the release tag. The result is that release plus Gallery's
changes, so work Immich left out of the release goes away again.

## Why The Base Is Explicit

Immich cuts its releases on `release/*` branches, and changes there reach
Immich's `main` as different commits. A release tag is therefore usually not part
of Immich's `main`. Left alone, Git compares with the commit where the release
branch started and shows every release-only change as a conflict: 551 files
instead of 328 for the update to 4.0.1. A merge commit does not cure that, so
never run a plain `git merge` against Immich. `make upstream-merge` passes the
right base.

## Mobile Drift

`mobile/` is merged like any other folder. Its Drift versions are the one part to
handle with care: a wrong version corrupts databases already on people's phones.

- Keep Gallery's shipped versions unchanged.
- Append Immich's new migrations above Gallery's highest version.
- Keep `schemaVersion` equal to the highest checked-in snapshot.
- Keep `mobile/drift_schemas/main/drift_schema_vN.json` contiguous.
- Keep every `fromNToN+1` callback present exactly once.

`make mobile-drift-rebase-check` lists the collisions before you start.

## CI And Patch Checks

Run these before the pull request:

```bash
make ci-invariants-check
make fork-patches-check
```

`make ci-invariants-check` verifies manifest-defined workflow invariants, such
as keeping jobs off Immich's self-hosted runners and keeping Gallery image names
in release workflows.

Immich's workflows keep its `create-workflow-token` step. Gallery has no app
secret for it, so the step falls back to `github.token`, with the rights of the
job's `permissions:`. Do not remove the step: Immich updates its version often,
and each update would conflict.

Some upstream workflows stay in the tree as upstream's unedited text and are
switched off in the repository settings, so an update never stops on them. The
owner does that once per repository:

```bash
for f in backport check-openapi cli docs-deploy docs-destroy fix-format prepare-release sdk weblate-lock; do
  gh workflow disable "$f.yml" --repo open-noodle/gallery
done
```

No check can see a repository setting. If one of these starts running, for
example `docs-destroy.yml` failing on closed pull requests, run the command
again.

`make fork-patches-check` verifies package patch metadata, including expected
patch files and references in `pnpm-workspace.yaml`.

## The Old Rolling Commands

`make upstream-rebase-ready`, `upstream-batch-plan`, `upstream-next-batch`,
`upstream-rolling-*`, `upstream-sync-fork-main`, `upstream-postrebase-audit`,
`rebase-confidence-check` and `upstream-review-pr` belong to the earlier process,
which replayed every Gallery commit onto Immich. They stay for one more update,
in case the merge does not work out, and are deleted after the first update that
lands this way. `specs/2026-05-09-rolling-upstream-rebase-design.md` describes
them. Do not mix the two processes on one branch.

## Troubleshooting

### `upstream-merge` says the base is not in this branch's history

Either `upstream.version` was raised before the merge, or the last update was
squashed. In the first case, put the old version back until the merge is started.

### CI invariant checks fail

Read the exact workflow path and forbidden pattern in the output. Either restore
the Gallery invariant or add a narrow manifest exception only when the exception
is intentional and documented.

### Patch checks fail

Confirm the expected patch file exists and `pnpm-workspace.yaml` references it.
Do not remove a fork patch just to make the check pass; verify whether the patch
is still required against the upstream version.
