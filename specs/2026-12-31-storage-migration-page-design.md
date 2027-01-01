# The Storage Migration page shows where the files are and what a migration does

**Scope:** web, Administration → Storage Migration. The page does what it did before, with the same endpoints. How a
migration works is in `specs/2026-03-05-storage-migration-design.md`.

## Why

The page was a form for the API, and the admin had to know the rest:

- It offered both directions. The server accepts one: towards the storage it saves new uploads to.
- "Delete source files" was one checkbox among others. Nothing said that such a migration cannot be rolled back, and
  there was no confirmation.
- A rollback needs the batch ID, and the page never showed it. It was only in the server log.
- Progress was the job queue's counters. "Completed" was always 0, because the queue forgets a job when it is done.
- An error was a toast, also when it said that S3 cannot be reached.

## What it shows

One view for each situation, with a title that says where things stand:

| Situation                                  | View                                                                        |
| ------------------------------------------ | --------------------------------------------------------------------------- |
| The server saves to S3, files are on disk  | Where the files are, and the plan: file types, external libraries, copies   |
| The server saves to disk, files are in S3  | The same for the way back                                                   |
| Everything is in S3                        | That it is done. External libraries can still be included if they were not  |
| The server saves to disk, nothing is in S3 | The setting that switches it to S3                                          |
| A migration runs                           | Files still to go and files being copied, with the batch ID                 |
| A migration ended while the page was open  | The first view again with the new counts, how many files stayed, and the ID |
| The server did not answer                  | What it said, in its own words, and a button to ask again                   |

Rolling back is at the bottom of every view but the running one.

## Decisions

- **The direction is not a choice.** `s3Storage` in the server features says where new uploads go. The page names the
  setting that turns it around. When the server comes back with the other one, the page starts over in that direction.
- **Three estimates say where every file is.** What can move to S3 is on disk, and what can move to disk is in S3. The
  third one, with external libraries, tells their files apart. They are counted again after a migration and a rollback.
  A count that is still running then is dropped, because its answer would be from before.
- **Left alone, a migration deletes nothing and keeps external libraries out.** Deleting is one of two choices that
  say what follows from them, and it is confirmed in a dialog. A warning names the admin's own folders if files there
  would be deleted.
- **What was confirmed is what starts.** The dialog closes with the view it asks about: when the server switches, when
  another migration runs, and when the admin leaves. A start is sent with the direction the dialog named. If the server
  has switched by then, it refuses, and does not delete from the other storage.
- **The batch ID is shown only where a rollback works.** A rollback checks nothing. Without the old copies, it points
  Gallery at files that are gone, and a new migration skips those. The page says so at the rollback, and does not offer
  the ID of a migration that deletes them.
- **The result is what is left.** The server keeps no result of a migration. The page counts again, compares that with
  what was chosen, and sends the admin to the server log for the reason a file stayed.
- **A result stays until the admin leaves.** The batch ID and the outcome of a rollback are there, too, when the files
  cannot be counted afterwards. The counts are asked for again with a button, because a reload would lose both.
- **A batch ID stays while it is of use.** A rollback changes what is left, so after one the page no longer says how the
  last migration went. It keeps the batch ID until all files of that migration are rolled back: another migration may
  have been rolled back, or only some of the files. Those that were not can be tried again with the same ID, so it stays
  in the form, too.
- **A start and a rollback wait for each other.** The server does not check this.
- **A page that is opened later knows less.** The batch ID and the choices are only known to the page that started the
  migration. The text beside the ID says so.
- **A request that got no answer is not called failed.** A rollback is one request for all files, and a proxy may give
  up on it before the server is done. Only a refusal is a failure, also for a start. After a rollback without an answer
  the page counts the files again and no longer says how the last migration went. It does the same when the server then
  finds no file under the batch ID, because the first try may have finished in the meantime.
- **An answer is where the admin is.** It scrolls into view, because the button is often far from it. After a rollback
  it comes last, because the page may grow with the new counts and push it off the screen. It is a toast when the page
  was left in the meantime: a server that cannot reach S3 may take minutes to say so.
- **A change of the settings says "recreate the container".** A restart keeps the old environment.

## Not included

A percentage, a stop button, a list of past migrations or of files that stayed. The server has none of this, and the
page does not pretend to.

## Where it is

`web/src/lib/gallery/storage-migration/`, with the queries in `web/src/lib/gallery/queries/storage-migration.query.ts`.
`StorageMigrationPage.svelte` decides between the running view and `MigrationSetup.svelte`, which holds the others.
`followed-migration.svelte.ts` remembers the migration the page has seen. No upstream file is changed by hand: the
OpenAPI document and the TypeScript client are generated again.

## Compatibility

The web app comes with its server, so the page always meets the API it was built for. The apps do not use these
endpoints.

## Tests

The parts have specs for what they decide, in English, because most of their texts contain numbers.
`StorageMigrationPage.spec.ts` runs the whole page against a server that answers the way the real one does: every view
of the table, and the way from a start to an end or a rollback.
