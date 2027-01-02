# Immich updates land as a merge commit

Replaces `2026-05-09-rolling-upstream-rebase-design.md`. The procedure is in
`docs/docs/developer/upstream-rebase-process.md`; this records why.

## Decision

An update is one commit with two parents: Gallery's branch tip and the Immich release. `make upstream-merge`
builds it. It lands through a pull request with "Create a merge commit". Gallery's commits are not replayed and
`main` is not force-pushed.

## Why the replay goes

- It no longer decided anything. In the 4.0 cycle the replay took Gallery's side of every conflicted hunk, and one
  last commit set the tree to a merge that had been resolved separately. The merge was the work; the replay re-created
  about 2,000 commits around it.
- It rewrote `main`. Every open pull request had to be moved to the new history, and the original commits of
  #1332 and #1435 are no longer in it.
- It lost work for a while. Two release candidate cycles pulled nothing from `main`, and 27 commits were missing until
  someone cherry-picked them by hand.
- It left debris: over 200 `backup/` branches, and an ownership baseline orphaned by each force-push.

The 2026-05-09 design and the process document said "never merge `origin/main` into the rolling branch", without a
reason. It was right for a replayed branch, where a merge would have put the old copies of Gallery's commits beside the
new ones. Without a replay there are no second copies.

The price is that `main`'s history is no longer a straight line. `git log --first-parent main` still reads as one.
The number of conflicts does not change.

GitHub's ahead/behind counter stays right, because Immich's commits become part of `main`'s history. Simulated on
2027-01-01 with Immich's main, which Gallery was 182 commits behind and 2,324 ahead of: a merge commit gives 0 behind
and 2,325 ahead. A squashed update leaves it at 182 behind, so the pull request must not be squashed.

## The base

The base is always named: the Immich release in `upstream.version`, or, on a branch that already took a later Immich
commit, that commit (recorded in the merge commit's `Upstream-Merge` trailer). Git's own choice is wrong because Immich
tags on release branches. Measured on 2026-12-31, conflicted files:

| Update                               | Git's base | Named base |
| ------------------------------------ | ---------- | ---------- |
| Gallery 5.12.0, Immich 3.4.2 → 4.0.1 | 551        | 328        |
| Gallery main, Immich 4.0.1 → main    | 137        | 69         |

`git merge` accepts no base, so the command merges a stand-in commit that has the release's files and the named base as
its parent, then writes the real release into `MERGE_HEAD`. Everything after that is an ordinary merge, `git merge
--abort` included.

## What is automated

The 2026-05-09 design also ruled out automating conflict resolution. This automates only conflicts with one right
answer: deletions and replacements Gallery made on purpose, generated files, and import lists. It prints what Immich
changed in every file it kept, because those files stop conflicting.

Import lists are the largest single cause: Gallery adds an import beside one Immich changes. They are merged as sets
against the base. A union of the two sides, which an earlier tool did, brings back imports one side removed. A file is
left alone when anything but comments sits between its imports, when a comment would be lost, or when one name would come
from two modules. In the update to 4.0.1 this settles 36 files, and in 34 the imports equal what the team landed by
hand; the other two keep one unused import, which lint reports.

A clean text merge can still fail to compile, so `CONTINUE=1` runs the server and web type checks first. In the trial
merge of Immich main, the server check found seven such errors in files git had merged without a conflict: tests still
calling methods that Immich renamed or removed.

`mobile/` is merged normally. Keeping it frozen was considered and not chosen.

## Afterwards

The rolling commands stay for one update as a fallback. After the first update that lands this way, delete them with
`batch.ts`, `rolling.ts`, `ready.ts`, `coverage.ts`, `scripts/upstream-review-pr.sh` and their Make targets.
