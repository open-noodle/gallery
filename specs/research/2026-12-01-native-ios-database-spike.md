# Native iOS: database spike

Slice 6a of `specs/2026-12-01-native-ios-app-design.md` (3.6). Every number is marked **M** measured, **I** inferred or **U** untested. Android's twin is `2026-12-01-native-android-database-spike.md`; what is the same is not repeated. **Nothing here was run on a device.**

Taken from Android: slice 7's branch at `9c396765597` (schema, rows, timeline, backup plan, tests), and from slice 6b's at `fe8edb9ff89` what is held back (`sync_held`, `completed_mark`, the sweep that keeps tables).

## Decision

A thin layer of our own (`Sql`, `Transaction`, `CoreDatabase`, `Changes`, `Migrations`, about 780 lines with comments) over SQLite 3.54.1, vendored as a C target that only `CoreDB` may import. The same source runs in `swift test`, in the simulator and on devices. FTS, R-tree and loadable extensions are not compiled in; STAT4 is, as on Android, though nothing runs `ANALYZE`.

| Question | Answer |
| --- | --- |
| Told of changes to `WITHOUT ROWID` tables | Yes. Tables come from the opcodes of `EXPLAIN`, a write counts if `total_changes()` moved. A test writes to each of the 41 tables, and observes each of the 31 that are `WITHOUT ROWID` **M** |
| Same SQLite everywhere | A test names the version and the compile options. All tests pass on the Mac (macOS 26.6.2) and on an iPhone 17 Pro simulator with iOS 26.5 **M** |
| Blocking calls and Swift concurrency | One actor per connection, each on a serial queue of its own, so a slow query holds no thread of the cooperative pool. What runs on a connection is synchronous: nothing else gets in at an `await` |
| Cancelled tasks | A read or write that has not begun does not begin. A waiting read takes no connection with it (200 rounds of 12 reads, half cancelled **M**). A write that has begun decides for itself |

## Findings that shaped the design

1. **`synchronous = FULL` is not enough on Apple systems.** It calls `fsync`, which hands the data to the drive but not out of its cache. Android's reason for FULL (the server is acked right after the commit) needs `PRAGMA fullfsync` and `checkpoint_fullfsync` as well. One commit of one row, on this Mac **M**: 4.1 ms on the disk, 0.06 ms handed to the drive, 0.02 ms with `NORMAL`. A sync run or a batch of hashes is one commit, so 4 ms is nothing next to it; writes one by one, as favorites are, take 4 ms. On an iPhone **U**.
2. **The device half: sets in code, and Recents is not a list.** Measured first, with 50,000 photos, 76,445 memberships, three excluded albums holding about 13% of the photos (Mac, median of 7, processor time) **M**:

   | How it is asked which photos show | Time |
   | --- | --- |
   | Flutter's shape: every photo listed in Recents too, both questions and the server match per photo | 63 ms |
   | The same without the server match | 52 ms |
   | Per photo, Recents derived from `is_shared` | 23 ms |
   | Sets in code: excluded photos 0.21 ms, selected shared ones 0.03 ms, all photos in order 2.7 ms | **3 ms** |
   | and the server matches as a set | 20 ms |

   So a membership table without Recents (76,445 rows instead of 125,445, stored in 18 instead of 64 ms), and nothing materialized per account. A column per account would have to be rewritten with every choice and every membership, to save 0.2 ms **I**. For backup the same question is asked per photo where a page is read (0.3 against 0.8 ms for the newest 500) and as two sets SQLite builds where all are counted (7 against 22 ms) **M**.
3. **D14 is Flutter's own query with Recents always selected.** That makes Flutter's local half usable as it is: the oracle runs `spaceMergedAsset` and `mergedAsset` from the `.drift` files, unchanged, over temporary views that give our tables Drift's names. Where the fork changes its query, our test changes with it.
4. **A space badge fits the snapshot.** The paths are read anyway, so the number of the viewer's spaces (up to 15) and the color of the only one are 8 bits of a tile's flags. They are worked out when a snapshot is built and kept by patches. The oracle is `space_badge.provider.dart`'s query.
5. **`tile` needed another layout.** 24 bits day, 24 color, 1 whether there is one, 15 flags: Android's has 7 bits and GIF is the eighth. Days of the years 1 to 9999 fit.
6. **A plan that does not say `COVERING` can be covering.** With a generated column in the index SQLite 3.54 prints `USING INDEX` and reads no column of the table (`DeferredSeek` that never happens). The test looks at the opcodes.
7. **iCloud metadata is in whole seconds.** The Flutter app stores and sends whole seconds for creation and adjustment; PhotoKit has fractions. Inheriting a hash therefore compares seconds, or no native photo would ever match.
8. **Foundation's calendar is Julian before 1582**, Dart's, Java's and SQLite's are not. Day 0001-01-01 is two days off. Days are computed by arithmetic here; whoever parses server times with `ISO8601FormatStyle` (6.1) meets it again.
9. **SwiftPM remembers the manifest.** A new folder in `Tests/` is not seen until `Package.swift` itself changes, and `swift test` is then green without running it. `swift test --manifest-cache none` sees it.

## Numbers

Seed of Android's shape, other random numbers: 200,000 assets (70% mine, 10% a partner's, 20% of other members through spaces), 50,000 device photos, half of them Live Photos, 2,000 albums, 50 spaces of which a tenth hidden, 100,000 album links, 164 MB. Release build. The Mac is an M5 Max that other agents kept busy (load average 30 to 50, during the simulator run 100), so **the processor time is the number to compare**, with the median of the clock in brackets. 5 to 30 runs each. The simulator runs on the same Mac: it says that the code works there, not how fast a phone is.

| | Mac **M** | Simulator, iOS 26.5 **M** | Android: JVM / A52 **M** | Budget |
| --- | --- | --- | --- | --- |
| Full build, 187,478 rows, 5,226 days | 103 ms (107) | 121 ms (127) | 91 / 384 ms | 300 ms |
| The same, the first after opening | 158 ms (529) | 122 ms (126) | 125 / 387 and 467 ms | |
| Personal / spaces only | 79 / 95 ms | 90 / 109 ms | 72 / 81, 332 / 356 ms | |
| Full build during continuous writes | (119 ms) | (174 ms) | 106 / 415 ms | |
| Device alone, server tables empty | 14 ms | 19 ms | 16 / 86 ms | |
| Patch 1 / 100 / 500 tiles | 0.13 / 0.19 / 0.57 ms | 0.29 / 0.34 / 0.74 ms | 0.9 / 0.7 / 1.2, 2.3 / 2.6 / 4.6 ms | 16 ms |
| Album of 70 / of 189,466 | 0.5 ms / 1.0 s | 0.6 ms / 1.2 s | not built there | |
| Space of 1,597 / of 187,366 | 6.5 / 296 ms | 6.1 / 362 ms | not built there | |
| Device album of 29,136 / Recents of 48,617 | 89 / 135 ms | 98 / 153 ms | not built there | |
| Favorite written (the commit waits for the disk) | 0.2 ms (4.1) | 0.2 ms (4.1) | 0.1 / 0.7 ms | |
| Backup counts / first page of 500 / all pages | 89 / 68 / 98 ms | 109 / 72 / 107 ms | 34 / 21 / 32, 128 / 73 / 117 ms | |
| Upsert 5,000 assets, stored / new | 138 / 290 ms | 351 / 420 ms | 118 / 99, 624 / 468 ms | |
| 5,000 album links | 28 ms | 37 ms | 32 / 88 ms | |
| Inherit 40,000 checksums by iCloud id | 261 ms | 453 ms | iOS only | |
| Reset: mark / sweep when all came back | 0.3 / 49 ms | 0.8 / 64 ms | 1 / 36, 4 / 129 ms | |
| Reset: sweep when nothing did, in 141 steps of 5,000 | 7.4 s, longest step 309 ms | 14.7 s, longest 748 ms | 2.1 / 10.4 s in one go | |

Inside the 103 ms of the Mac **M**: assets 34, direct space paths 25, device matches 19, album paths 6, device photos 3; the rest is ours.

Where iOS is slower than Android's JVM and why: new assets have random checksums here and consecutive ones there **I**; the backup plan also asks after the video of each Live Photo, which is two more lookups per Live Photo on the server **I**; steps of a sweep look for the next 5,000 stale rows each time **I**.

**Budget of section 9**: 300 ms for a full build of 200,000 is kept with a factor of 2.5 on the Mac, 16 ms for a patch with a factor of 28. On an iPhone or iPad **U**; they are of the Mac's class per core **I**, so it should hold. An album with everything in it takes a second: the cost is linear (5.4 µs per photo), an album of 10,000 takes about 55 ms **I**.

`CoreDB` compiles for devices; SQLite adds 0.73 MB of arm64 code **M**.

Not measured: any device **U**, memory of a build **U** (the published arrays are 20 bytes per photo, 3.7 MB here **I**), energy **U**, 1 million assets **U**, a write-ahead log grown by a reader held open for minutes **U**, the database on a locked phone **U**.

## Schema decisions worth knowing

- One file, one schema script, as a Swift literal: no resource bundle a release build could lack (Android's first release build lacked its file). It is **not frozen** until a build reaches testers; the frozen copy in the tests changes with it until then.
- Remote half: Android's tables with Android's names, plus an index on `remote_asset_cloud_id.cloud_id`.
- `device_asset`: local identifier, the version of 4.2 (adjustment time, creation date, dimensions, name of the current resource), `is_shared`, coordinates, `cloud_id`, `available`, `in_cloud`, `checksum`, `paired_checksum` (a Live Photo's video), `inherited`, `previous_checksum`, `other_parts` (original behind an edit, RAW beside a JPEG: what free up space must skip). `CHECK` constraints keep impossible combinations out: no paired checksum with an inherited one.
- No `recheck` state: it exists on Android because the store's generation moves without saying why. An inherited checksum is what is hashed again here, by an index of its own. If 7.7 finds an edit that moves only the modification date, the state is needed after all.
- `device_album_asset` holds user, smart and shared albums, never Recents. An album's row can go and come back; the choice is kept by the collection's identifier.
- A photo whose bytes change leaves its row key to the server photo and takes its memberships along (`ON UPDATE CASCADE`).
- Device tables have foreign keys among themselves, unlike remote ones: the scan writes them in order.
- Backup: `needsVideo` (the server has the photo of a Live Photo and no video in any untrashed copy) is work of its own kind with the asset to attach to; `inCloud` and `hashing` are parts of `waiting`; `inherited` is a part of `backedUp`. A server row with **another** video counts as backed up; whether such a copy may be freed is 33's question, which has `paired_checksum` for it.

## Differences from Flutter, all deliberate

Two device photos with the same bytes are one photo; the library shows without being selected (D14); an album never displays locked photos or the moving part of a Live Photo, where Flutter's query has no condition on visibility; ties within one instant are broken by the row key; a hash is inherited only for a photo without one, as today, and compared to the second.
