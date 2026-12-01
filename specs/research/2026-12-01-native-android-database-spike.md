# Native Android: database spike

Slice 6a of `specs/2026-12-01-native-android-app-design.md` (3.5). Every number is marked **M** measured, **I** inferred or **U** untested.

## Decision

**A thin layer of our own over `androidx.sqlite` with its bundled SQLite.** About 250 lines (`Sql`, `CoreDatabase`, `Transaction`, `Migrations`) replace what Room or SQLDelight would generate. SQL is plain text and every statement runs in a test.

| Criterion (3.5) | Room 3.0.3 | SQLDelight 2.4.1 | Thin layer, androidx.sqlite 2.7.1 |
| --- | --- | --- | --- |
| SQL close to the Space timeline | Its grammar rejects `AS MATERIALIZED` **M** | Accepts the whole query **M** | Any SQL **M** |
| Partial unique indexes | Not in `@Entity`. Made by hand they work until the first migration, which then fails: "Migration didn't properly handle" **M** | Yes **M** | Yes **M** |
| `WITHOUT ROWID`, `STRICT`, generated columns | No (its schema is generated) **I** | Yes, except the word `VIRTUAL` **M** | Yes **M** |
| Notified of tables in subqueries | Yes **M** (trigger per table, a cost per changed row **I**) | Yes, at compile time **M** | Yes: read from the compiled program, below **M** |
| 200,000-row index | 30 to 100 ms for a plain scan into objects, JVM, loaded **M** | 325 to 380 ms where the thin layer took 200 **M** (same machine, same minute, same query) | 380 ms on the A52, whole timeline **M** |
| `core:db` without Android, tests on the JVM | Yes **M** | Yes **M** | Yes **M** |
| Same SQLite on device and JVM | Yes **M** | Only through a third-party driver, `sqldelight-androidx-driver` 0.5.0-alpha.11; the official JVM and Android drivers bring different ones **M** | Yes, 3.50.1 on both **M** |
| 16 KB pages | Same library | Same library | `arm64-v8a` and `x86_64` segments aligned to 0x4000 **M** |
| License | Apache 2.0 | Apache 2.0 | Apache 2.0 **M** |
| Maintenance | AndroidX, stable since 2026 | The driver we need is a third-party alpha | AndroidX, stable; three small interfaces. |

Room is out on the schema. SQLDelight would do, at the price of an alpha driver and boxed values per cell. What the thin layer gives up is compile-time checking of SQL: a typo fails a test instead of the build.

## Findings that shaped the design

1. **Which tables a statement reads is read from SQLite.** `EXPLAIN` lists the opcodes; `OpenRead`, `OpenWrite` and `Clear` name root pages, and `sqlite_schema` names their tables. Subqueries, triggers and foreign keys are included, nothing is parsed, and the result is cached per statement (15 ms for the six timeline statements on the A52 **M**). A write counts only if `total_changes()` moved, so an idle sync rebuilds nothing. Cost per row: none.
2. **The Drift query's shape is the cost, not SQLite.** It asks up to three questions per asset, in time order, each at a random place of an index on 16-byte ids. Asking each leg once in the order of those ids walks two indexes side by side. On the A52, 200,000 remote + 50,000 device **M**:

   | Shape | Remote half | Device half | Whole, as arrays |
   | --- | --- | --- | --- |
   | Drift's, with upstream's plan forced (`CROSS JOIN`) | 702 ms | 93 + 47 ms | about 900 ms **I** |
   | Hidden paths as a set, the rest as Drift | 370 ms | 265 ms | 693 ms |
   | One query per leg in id order, sets in Kotlin | 143 + 111 ms | 108 + 19 ms | **380 ms** |

   `OracleTest` runs Drift's own query, word for word, against the result on 120 random worlds in all three library views.
3. **Without statistics SQLite starts the space joins from the viewer's memberships** (a lookup per space per asset) as soon as an index on `(user_id, …)` exists. `CROSS JOIN` and `INDEXED BY` fix the order, and a test holds the plan.
4. **Native calls per row matter**: one `getLong` is about 60 ns on the A52 **I** (1.15 million calls in 104 ms **M**). Day, color and flags are one generated integer, `tile`; the key and the owner's class are another.
5. **`WITHOUT ROWID` pays for link tables**: 25% smaller (8.7 against 11.6 MB for 100,000 album links), the same write time **M**. `remote_asset` keeps a rowid, because it is the row key.
6. **Page cache, mmap**: 8, 32, 64 MB and mmap are within 3% of each other on the A52 **M**. 8 MB it is.
7. **SQLite 3.50.1 has the WAL-reset bug** (fixed in 3.51.3). It needs two connections that write or checkpoint at the same moment; here only one ever does either. The bundled library is raised when 2.8 (3.53.4 in its alpha) is stable; a test names the version so that nobody misses it.
8. **Ids are always UUIDs**: every synced entity has a generated `uuid` key on the server (users, assets, albums, stacks, people's groups, faces, memories, edits, OCR, libraries, spaces, folders). `user_metadata.key` is an enum. The sync DTOs say `z.string()` for several of them; the database column is `uuid`. 16-byte blobs hold them all.
9. `synchronous = FULL`: the server is acked right after the commit, so a commit lost to a power cut would be missing until a reset. One commit: 0.6 ms median, 67 ms worst on the A52 **M**.

## Numbers

Seed: 200,000 assets (70% mine, 10% a partner's, 20% of other members through spaces), 50,000 device files, 2,000 albums, 50 spaces of which a tenth hidden, 100,000 album links, 154 MB. Release build, compiled ahead of time. Median of 5 to 30 runs.

| | A52 (SM-A526U1, Snapdragon 750G) **M** | Emulator API 34 **M** | JVM, M-series **M** | Budget |
| --- | --- | --- | --- | --- |
| Full build, everything | 380 ms | EMU_BOTH | JVM_BOTH | 400 ms |
| The same, first in a fresh process | 467 ms | EMU_COLD | JVM_COLD | |
| Personal / spaces only | 433 / 351 ms | EMU_PS | JVM_PS | |
| Full build during continuous writes | 412 ms | EMU_WR | JVM_WR | |
| Device alone (no account's data) | 84 ms | EMU_DEV | JVM_DEV | |
| Patch 1 / 100 / 500 tiles | 2.5 / 3.2 / 4.6 ms | EMU_PATCH | JVM_PATCH | 16 ms |
| Favorite written and noticed by a watcher | 2.0 ms | EMU_FAV | JVM_FAV | |
| Backup counts / first page of 500 / all pages | 130 / 75 / 120 ms | EMU_BK | JVM_BK | |
| Upsert 5,000 assets, stored / new | 643 / 455 ms | EMU_UP | JVM_UP | |
| 5,000 album links | 90 ms | EMU_LK | JVM_LK | |
| Reset: mark / sweep when all came back / when nothing did | 1 ms / U / 9.4 s | EMU_RS | JVM_RS | |

Emulator and JVM shared a machine with a load average of 30 to 45: read them as upper bounds. The device was idle, thermal status 0.

**Budget of section 9 confirmed**: 400 ms holds warm with this seed, which is heavier than most libraries (nobody's hides and spaces cost nothing when there are none). The first build of a cold process is 70 ms over; slice 13 shows the newest screens from a bounded read before the whole index.

Not measured: 4 GB phone **U**, 1 million assets **U** (the build is linear, so about 2 s **I**), a write-ahead log grown by a reader held open for minutes **U**.

## Schema decisions worth knowing

- One file, `core.sqlite`. Remote tables hold one account (`sync_state`); device tables belong to the phone; choices and links to an `account`. No foreign keys among remote tables.
- `mark` on every remote row is the reset generation it was last seen in. A reset adds one to `sync_state.mark` and nothing else; rows below it are stale, visible, never backed up, and swept by the next complete sync. A new session of the same account is a reset too: the server's checkpoints are per session.
- **Row identity** is `remote_asset.row_key` / `device_asset.row_key`, drawn from one sequence and never reused. A new server row of the viewer's takes the key of the device file it is the upload of. A file whose bytes change leaves that key to the server row and gets a new one. `RowKey.high` is 0 for both.
- A device file is in exactly one album (a MediaStore row has one bucket), so membership is a column and a move is an update. A choice is kept by volume and bucket id, not by the album's row, and outlives it.
- The device trash mirror (`trashed_local_asset`) is left to slice 33, per-account key tables to nobody: there is one `account` row per sign-in.
- Order of the timeline is day, instant, then **row key** descending, where 4.3 says id: an upload keeps its place even among photos of the same millisecond.
- Two choices the Flutter app does not make: two device files with the same bytes are one photo, and the camera folder shows without being selected (D14).
