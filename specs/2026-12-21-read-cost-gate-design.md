# Read cost gate

A check on server pull requests that fails when a read gets slower because the server is full, and names the query to
look at. It covers the whole library, not only Spaces. It follows #1466 (a 98-photo Space that took minutes on a large
server) and the nightly sweep of #1469.

## Why another check

The nightly Space read sweep (`space-read-sweep.medium.spec.ts`) times 424 reads on servers of 127k and 400k photos. It
finds reads that are slow in absolute terms. It leaves three gaps:

- **It runs after the merge.** A pull request only runs it when it changes the sweep.
- **It fails at a fixed time limit**, 6 s at 127k. A read that goes from 5 ms to 500 ms passes. With #1467 and #1470
  taken out again, the slowest read of the small Space took 5.7 s on a server of 100k photos, just under the limit.
- **It only knows the reads of a Space member.** People, tags, folders, albums, partner sharing and shared links are
  measured little or not at all.

Lower time limits do not close the gap: the runner's speed varies too much. So this check does not measure time.

## The rule

**A read should cost what its viewer can see, not what the server holds.**

1. Seed a server of 20,000 photos and count the pages and rows Postgres reads for each read.
2. Add 80,000 photos of other users, which no viewer here can see.
3. Count again.

Nothing any viewer can see has changed, so the work should not change much either. The counts come from `auto_explain`,
which reports the plan of every statement as it ran. They do not depend on the machine, and the plan is there to explain
the result.

Each read is measured with the plan Postgres makes for its parameters (`fresh`) and with the one it may keep on a
long-running server (`cached`), as in the sweep. The two are judged separately.

### Limits

| Result | When |
|---|---|
| Fails: a new read that grows | at least 2.5 times the work, and 8,000 pages or 30,000 rows more |
| Fails: a known one that got much worse | over 4 times what was accepted, and 30,000 pages or 200,000 rows more |
| Fails: an error | always |
| Goes on the list of known growth | at least 1.5 times the work, and 2,500 pages or 10,000 rows more |

A viewer sees up to 1,000 photos, and finding one and what belongs to it through the indexes takes up to 8 pages.
So a read may use 8,000 pages for the viewer's own photos. On the small server Postgres often scans the table instead, because that is cheaper there; that
switch is not growth. The gap between the first and the last row is for plans that flip between runs of the same code.

**Confirmation.** Postgres plans from a random sample of each table, and now and then a sample tips a plan that was close
to another one. One cached plan went from 3,559 to 104,102 pages that way, with the same code. No limit covers that. So
a read that is over a limit is measured twice more, each time on a new sample, and only fails when it is over the limit
every time. The report lists the others as not confirmed.

### Known growth

Many reads grow today. `read-cost.known-growth.json` lists them, with the pages and rows they took, so that the check can
fail on new ones from the first day. The list is also a to-do list. The report names the entries that no longer grow.

`READ_COST_UPDATE=1` rewrites the list. The diff shows what a pull request accepts, and the pull request should say why.

## What is measured

750 reads, each with both plans.

| Viewer | Reads | Who |
|---|---|---|
| `space` | 424 | a member of a 98-photo Space: all reads of the nightly sweep |
| `personal` | 268 | someone with 1,000 photos and nothing shared: timeline, 22 filters on 6 screens, search, map, people, tags, folders, memories, albums, stacks, duplicates, cleanup, download, every sync stream |
| `album` | 26 | a member of someone's shared album |
| `partner` | 22 | someone with a partner's photos on their timeline |
| `link` | 10 | visitors of a shared link to an album and to single photos |

**Coverage.** `read-cost-coverage.medium.spec.ts` goes through every controller and collects the routes that read: `GET`
routes, and `POST` routes that answer 200. Each one is measured, or is listed in that file with a reason. A new endpoint
that is neither fails the normal medium tests, in milliseconds and without a database. The spec sees which service
method a route calls, not which options it passes.

## When it fails

The message groups the reads by the query they come from. This is the output for an album condition that was changed on
purpose so that it could not use its index:

```
MapRepository.getAlbumMapMarkers, server/src/repositories/map.repository.ts:97
  album | shared album: map (cached plan)
    With 20,000 photos on the server it read 718 pages and 15,122 rows. After adding 80,000 photos this viewer cannot
    see: 1,564 pages and 73,700 rows.
    Costliest step: Seq Scan on "album_asset": 841 pages, 73,251 rows, 73,162 of them for nothing
    Try: This step reads all of "album_asset". Start from the rows the viewer can reach, or give the condition an index.
  album | shared album: map (fresh plan)
  link | album link: map (fresh plan)
  link | album link: map (cached plan)
```

On GitHub the same text is in the run summary and on the source line. The artifact has the full SQL and plan of each
finding, and a table of all measurements.

1. Open the line it names. The costliest step says which table is read too widely.
2. Run that read alone while fixing it. This needs Docker, as all medium tests do:

   ```bash
   cd server
   READ_COST=library READ_COST_ONLY='shared album: map$' pnpm exec vitest \
     --config test/vitest.config.medium.mjs run test/medium/specs/gallery/read-cost.medium.spec.ts
   ```

3. If the growth is right, accept it with `READ_COST_UPDATE=1` on a full run (without `READ_COST_ONLY`).

"Try" is a hint from the type of the costliest step. It can be wrong; the step itself is measured.

## Evidence

Measured on Postgres 14 in a container limited to 2 CPUs and 4 GB, with the library and the Space server at the same
time.

| Test | Result |
|---|---|
| The same code again, on newly seeded data | Three runs per server with the final rules, no false alarm |
| #1467 and #1470 taken out | Fails with 130 measurements from 14 queries in `space`, in the filter panel, the option lists and the timeline of a Space. The worst went from 1.9 to 8.5 million pages |
| An album condition that cannot use its index | Fails with 4 measurements, all from the one line that was changed |
| Time | 3.5 minutes for `library`, 4.5 for `space`, without the build. Not yet timed on GitHub |

An earlier version failed one clean run, when a plan flipped, and would have failed another with a list made from a
different run. The confirmation and the limits of 8,000 pages and 30,000 rows come from that. No clean run has needed the confirmation since; it was tested with a flip
made up for one read, which it dismissed, next to a real break, which still failed. Three runs are few, so watch the
first weeks in CI before making the check required.

## What it found outside Spaces

These reads grow today, for a viewer with 1,000 photos and a fresh plan. They are on the list, not fixed.

| Read | Pages before | after | Where |
|---|---|---|---|
| Faces of a person, for the cover picker | 112k | 700k | `GalleryPersonRepository.getRepresentativeFaces`: looks up faces once per photo on the server |
| Album list | 209k | 253k | `AlbumRepository.updateThumbnails`: every opening checks the covers of all albums on the server. The test data had covers to fill in, which adds to the count |
| Tag list | 29k | 202k | `TagRepository.getAll`: checks every tagged photo on the server for access |
| Folder tree | 17k | 87k | `ViewRepository.getUniqueOriginalPaths`: reads the timeline photos of all users |
| Memories | 7k | 43k | `MemoryRepository.searchAccessible`: checks the photos of all memories on the server |

The filter panel (`own: filter suggestions …`) grows in nearly every combination, to about 35k pages.

The numbers come from seeded data. They say where to look, not how slow a real server is.

## Database settings

The test database runs with the defaults of Postgres. The database image of a Gallery install does not:
`postgresql.ssd.conf` in `immich-app/base-images` sets `random_page_cost = 1.2` (default 4), `work_mem = 16MB` (4MB) and
`effective_io_concurrency = 200` (1). With the defaults Postgres prefers to scan whole tables, so it can pick plans that
no normal install gets. The gate sets the installed values (`INSTALLED_SETTINGS`).

The nightly sweep still uses the defaults. Three of its viewers were timed both ways at 127k photos, one run each: of 1,115
timings of 100 ms or more, 104 were over 3 times faster with the installed settings and 117 over 3 times slower. So some
of its slow reads are not slow on a real server, and some real ones do not show. Changing it moves all its timings, so
that is left as a separate decision.

## What it does not catch

- A read that is slow and does not grow with other users' photos, such as one that is slow for someone who owns 100,000
  photos. The nightly sweep covers part of that.
- A plan that only goes wrong on servers of more than 100,000 photos. That is what the nightly sweep is for.
- A read on the list that gets worse by less than the limit above.
- Smart search and face suggestions, which need embeddings; writes; background jobs; several users at once.
- A route measured with some options and slow with others.

## Next steps

- Compare each nightly sweep with earlier nights, adjusted for the speed of the runner. File name search at 400k went
  from about 6 ms to 650 ms between two runs, far under the limit, and nothing reported it.
- Take reads off the list, starting with the ones above.
