# Safe switching between Immich and Gallery

## Why

Many people try Gallery on the day they update Immich. Until Gallery ships a release based on that Immich, their
database is too new for it. They followed the guide, got a restart loop with stack traces, and were told to restore a
backup they did not need. Two causes were ours:

- The live guides are built from `main`, which moves to a new Immich before a release does. On 2026-12-22 the guide
  said "v4.0.1 or older" and `IMMICH_VERSION=v5`; `v5` was 5.12.0, which opens Immich 3.4 databases.
- The refusal came from inside the migration transaction, after steps that can update the vector extension, rebuild
  vector indexes and drop an extension.

Going back was a manual procedure, and it failed for a user whose migration records were out of order (#1375).

## Decisions

**The check runs in the supervisor, before any worker.** `blockIncompatibleDatabase` is one call in `main.ts`. It only
reads. The check inside `bootstrapGalleryLedger` stays, because restoring a backup gets there without a start; both use
`findUnknownMigrations`. Maintenance mode skips the check, so an admin can still restore a backup.
`DB_SKIP_MIGRATIONS` skips it too, as it skips the migrations.

**Migrations decide, versions explain.** Of the seven stable Immich releases from 3.3.6 to 4.0.1, two added migrations.
Refusing a higher version number would have turned away Immich 3.4.3 users from Gallery 5.12.0, which is based on 3.4.2
and opens their database. The version on the page comes from `version_history`. Gallery writes there too, so a version
from 5 up is not shown as Immich's once Gallery has run on the database.

**A blocked container stays up.** Compose files say `restart: always`, so exiting means a loop, and many people never
open the log. Every request gets a 503, so health checks and apps do not take it for a working server.

**The version table follows releases.** `.github/scripts/immich-compatibility.mjs` compares the migrations of published
Gallery and Immich releases. The docs build runs it, and both release workflows start a docs build. If GitHub does not
answer, the committed table is used: it can only be older, and an older table never promises too much. A pull request
per release was the alternative; it would leave the guide wrong until someone merged it.

**Leaving is a command around the existing script.** `immich-admin switch-to-immich` checks, asks, backs up and clears
the queues. `scripts/revert-to-immich.sql` still does the cleanup, because it is what the nightly validation has proven.
The command passes the migration records Immich expects, and the script compares them before its commit, so a database
Immich would refuse stays a Gallery database.

**Record order is repaired at startup.** Stock Immich needs `kysely_migrations`, sorted by time, to be in name order.
Every start raises the time of rows that are not. That covers trying Immich without leaving as well as leaving.

**The command refuses a database that a newer Immich has used since.** The script does not know what that Immich
changed. The person can keep using it, or run the command from the Gallery release that supports it.

## Rejected

- **Starting on a newer database and ignoring what is new.** Immich 4.0 changed column types, replaced an index and
  added a required column without a default (`asset_video.timeBaseNum`), so Gallery 5.12 would fail to save videos.
- **Undoing Immich's migrations.** An older Gallery does not have their `down()`, and running one can delete data.
- **Restoring the backup from before the switch as the normal way back.** It drops every upload, album and edit since.

## Who sees what

| Start                                      | Result                                                      |
| ------------------------------------------ | ----------------------------------------------------------- |
| Gallery on an older or equal Immich        | starts and migrates, as before                              |
| Gallery on a higher Immich, same migrations | starts                                                      |
| Gallery on a newer Immich database         | page: go back to Immich, no backup needed                   |
| Gallery on its own database after a newer Immich ran | page: start that Immich again and wait            |
| Gallery on a newer Gallery's database      | page: use that version, or follow the rollback guide        |
| Stock Immich on a Gallery database         | starts at the base version, as before                       |

Apps are unaffected: they see a server that is not available.
