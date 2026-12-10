# Native Android app: design and slices

**Date:** 2026-12-01
**Status:** Approved by the owner 2026-12-01, after a six-part review. Slices 1 to 9 started that day. Section 4.12 (offline) added the same day at the owner's request. Open: D6 and D10 to D12, answered in the prototype.
**Input:** [`research/2026-12-01-native-android-prototype.md`](./research/2026-12-01-native-android-prototype.md), prototype code in `prototypes/native-android/`.
**Read against:** `main` at `e7b3b79b795` and `rebase/upstream-rolling-v4.0`. Claims about today's app come from reading code, not running it, unless marked measured. Nothing in this spec has been tried on a device yet.

## 1. What we are building and why

A native Android app for Gallery (Kotlin, custom-drawn timeline, Compose around it) that ends at feature parity with the Flutter app on Android. The prototype measured 115 to 120 fps in the photo grid over 200,000 photos on a mid-range phone and tablet.

| Who | Said |
| --- | --- |
| Owner | Feature parity with the current mobile app is the end goal |
| Owner | Biggest core functionality first, nice-to-have later: timeline, albums and spaces before cleanup |
| Owner | Backup is extremely important and probably goes first, with a solid strategy |
| Owner | Carry the current test suite over and keep it passing |
| Owner | The prototype's benchmark tool guards every feature |
| Owner | A complete clickable prototype first, on fake data, showing the plan for the user interface |
| Owner | The Library page gets redesigned |
| Owner | The core is our own. Plan as if none of Immich's core will ever be public, but keep the option to switch later (3.1, 4.10) |
| Owner | Animation makes everything feel premium and very satisfying (section 6) |
| Owner | The app works well while offline and shows photos taken while offline (4.12) |
| Owner | Memories are a spotlight at the top of the main timeline, as today, and open into a full-screen player that shows one photo at a time, moves on by itself every few seconds, and moves on when tapped (2026-12-01) |
| Owner | Opening and closing a photo is as fast and energetic as in the current app (2026-12-01) |
| Owner | The timeline decisions in section 2 of the prototype report are requirements |

| Owner | Replacing the Flutter app in place comes only after a long period of testing and is **not part of this spec** (3.2) |

Everything else was proposed here and approved as a whole.

### Goals

1. No photo is ever lost or silently left behind, and the user can see that at any time.
2. Timeline, viewer, albums and spaces are fast enough that nobody notices loading (section 9).
3. Everything in the parity tables (section 7, appendices A to C) exists, or is listed with a reason.
4. Without a server, everything already on the device stays fast and usable, and new photos appear at once (4.12).
5. Every touch gets an immediate, physical answer (section 6).

### Non-goals

- iOS. It stays on Flutter. Taking Immich's native iOS app is a separate project.
- Replacing the installed Flutter app. Notes for that later spec: [`research/2026-12-01-native-android-replacement-notes.md`](./research/2026-12-01-native-android-replacement-notes.md).
- New server features. If a slice needs a server change, stop and raise it.
- Editing and searching while offline. Both need the server today (D13).
- Resumable uploads. The server has no endpoint for them.
- Features the Flutter app lacks on mobile: video trimming, color adjustment, person merge and hide, app lock, a Tags page, picture-in-picture.
- Passkeys. Gallery's Flutter build has them switched off (`mobile/lib/gallery/passkeys.dart`).

### Anti-goals (fails even if it works)

- A check mark that does not mean "backed up". Today's badge shows one while items are pending.
- Deleting anything from the device on the strength of stale data. (Before the upload path was proven, slice 11, was part of this too; the owner turned device deletion on ahead of it on 2026-12-06, see 16d.)
- Uploading one person's photos to another person's account.
- A fast timeline that is closed to TalkBack.
- Motion that blocks, stutters, or celebrates something that did not happen.
- Copying a known Flutter bug for parity's sake. Fix it and record the change in the ledger (section 8).

## 2. Constraints found while reading

| # | Finding | Effect |
| --- | --- | --- |
| 1 | Upstream's `native/` holds image codecs, thumbhash and the server image pipeline. No sync, database or upload code | Nothing to wait for |
| 2 | Sync checkpoints live on the server per session. An upgraded app with the old token and an empty database would receive only changes | Does not affect a separately installed app, which has its own session. Matters for a later replacement |
| 3 | A known sync type with no handler is acked and its data is lost. An unknown type aborts the sync | Request only what we decode, enforced by a test |
| 4 | Faces, people and memories sync for the owner only | Same split as `CLAUDE.md`, Mobile |
| 5 | With `x-immich-checksum`, Gallery answers a known checksum early, checks resolved duplicates, and **rejects received bytes that do not match** (400, `upload-guard.ts`). Stock Immich does not check the bytes | Always send it. It saves no bandwidth on plain HTTP/1.1 (measured): the whole body goes out first. The batch check is the saving. The server must not add `Connection: close` (502 behind nginx) |
| 6 | On Gallery, `bulk-upload-check` also answers for resolved duplicates: another asset's id, always `isTrashed: false`, even when that asset is in the trash. Stock Immich does not | "Duplicate" never proves the same bytes are safe. Resolve the returned id and compare its checksum, owner and trash state |
| 7 | A resolved-duplicate record disappears when its kept asset is deleted for good (`ON DELETE CASCADE`) | That photo then uploads normally |
| 8 | Android limits background work: job quotas by standby bucket, `dataSync` services capped at 6 h a day (15+) and not for automatic backup under Play policy, user-initiated transfers only while visible | 4.5 promises only what these allow |
| 9 | About 5,000 lines of Kotlin exist under the Flutter app (scan, hashing, HTTP with mTLS, trash, widgets, view intents). No tests | Reuse, tests first |
| 10 | Dart tests cannot run against Kotlin | Section 8 |
| 11 | The main timeline query is the fork's `shared_space_timeline.drift` | Port that one |
| 12 | It groups by local day but pages by `created_at`, so mixed time zones can put photos under the wrong header | Fixed by construction (4.3) |
| 13 | Widgets, pinned icons and queued jobs are stored by class name (`app.alextran.immich.*`) | Matters for a later replacement only |
| 14 | OAuth returns to `app.immich:///oauth-callback`; branding also registers `de.opennoodle.gallery`. Two installed apps would share the first | Auth Tab returns by callback and avoids this; the fallback may show a chooser. The preview never claims the second |

## 3. Approaches

### 3.1 Core

**Chosen by the owner: a Kotlin core of our own, replaceable later.** Nothing waits for or is scheduled around an upstream core.

| Option | Trade-off |
| --- | --- |
| **A. Kotlin core behind narrow ports (chosen)** | Backup can start now. One process and one language, so no engine lock between Dart and Kotlin. Sync rules exist twice (Dart for iOS, Kotlin), kept equal by shared fixtures |
| B. Wait for upstream's Rust core | Nothing to use today, no date |
| C. Our own Rust core | Live queries and cancellation across a language boundary, and it may still not match upstream's |
| D. Kotlin Multiplatform | Upstream looked at it for iOS and declined, so it would not line up with the core we may switch to |

Upstream has said their core is "largely a new construction" holding "all of our logic, state, server interaction" ([immich-app discussion 33515](https://github.com/immich-app/immich/discussions/33515)). If we ever switch, database and sync move together.

### 3.2 How it reaches users

**Chosen by the owner: installed beside the Flutter app**, as `de.opennoodle.gallery.preview`, for as long as testing needs. Whether and how it replaces the Flutter app is decided after that, in its own spec.

**Decided by the owner on 2026-12-10: the native app replaces the Flutter app in place.** The native release workflow (`gallery-release-native-mobile.yml`) builds it as `de.opennoodle.gallery` with the same signing key, and stays separate from the Flutter release workflow so either can be started on its own. Nothing is carried over: after the update the app starts fresh and people sign in again and choose their backup albums again. The native app never reads or deletes the Flutter app's files, so a later Flutter release over it finds its own data intact. Both workflows upload to the same listing and number builds by the clock, so whichever ran last is what testers get. Phones on Android 8 to 10 stay on the last Flutter version (section 3.3). Alternatives considered: replacing in place from the first release (users hit missing features), and a permanently separate app (two Android apps forever; still possible).

### 3.3 Oldest Android version

| Option | Trade-off |
| --- | --- |
| **A. Android 11, API 30 (chosen)** | Change tracking and the system trash exist everywhere: one scan path, no hard deletes. Android 8 to 10 users keep the Flutter app |
| B. Android 8, API 26, as today | Nobody is left out; a second scan path that rescans everything, and permanent deletes |

On Android 11 every device deletion shows the system prompt, and device-trash mirroring is unavailable (both as today). Device deletions go to the phone's trash (`MediaStore.createTrashRequest`, kept 30 days), except the copies of photos moved into the locked folder, which are deleted for good (`createDeleteRequest`) so that the phone's trash does not show them.

### 3.4 Where the code lives

This repository, top-level `gallery-android/`, listed in `docs/fork/ownership.yml`. Fixtures, the API spec, translations and the server change in one commit. Not `android/`, which upstream may take.

### 3.5 Local database

A new database on a **bundled** SQLite. It keeps Flutter's entity vocabulary (the same entities and relations, fork tables separate) and chooses its own storage: integers for time, compact ids and checksums, text for enums. Flutter's text dates and ordinal enums would cost speed and buy nothing, because remote data always comes from the server. The cross-app check compares a canonical export from each app.

**Settled by the spike** (`specs/research/2026-12-01-native-android-database-spike.md`): a thin layer of our own over `androidx.sqlite` and its bundled SQLite. Room cannot hold the schema (partial indexes, `WITHOUT ROWID`), SQLDelight runs the same SQLite on both sides only through a third-party alpha driver. The criteria were the Space timeline queries as SQL close to the original, partial unique indexes, notification on every table a query reads including subqueries, a 200,000-row index within budget, and `core:db` without Android. The timeline keeps the original's legs as separate queries whose results are combined in Kotlin; the original runs in a test as the oracle.

## 4. Architecture

### 4.1 Modules

```
 app ── wires everything; the only module that sees implementations
  │
 feature:* ── screens and state holders. See: core:api, core:rest, core:image, ui:*, backup facade.
  │            Never another feature.
 ui:design  ui:motion  ui:timeline  ui:map (the only one that knows what draws maps)
  │
 core:backup  core:media  core:image      above core:api; media implements its ports
  │
 core:api     ports and value types ◄── core:db, core:sync, core:device (implementations)
 core:model
 core:http    session, transport, endpoints (Android key store and network state injected);
              seen by rest, sync, image, backup, feature:viewer's video player
 core:rest    plain server features (shared links, activity, cleanup, search options, …)
```

`core:model`, `core:api`, `core:http`, `core:db`, `core:device`, `core:sync` and `core:backup` hold no Android code. `core:device` is the device index and the hasher: what to scan, what may go, what to hash; reading the phone is `core:media`'s and storing `core:db`'s, both behind ports. A module-graph test fails the build on any other edge.

`core:api` is six ports, not one large interface: **Session, Timeline, AssetMutations, Collections** (albums, spaces, people), **DeviceCatalog, SyncStatus**. Beside them, for `core:backup` and for no screen, `BackupFacts`: what device rows and synced rows together say about uploads. Features that only call the server use `core:rest` directly; a core swap would not touch them.

### 4.2 Shared types

| Type | What it is, and why |
| --- | --- |
| `AccountKey` | User id plus an id we generate at sign-in (servers expose none, and a URL changes with endpoint switching). Remote tables, journal, caches, jobs, album choices and device-album links belong to one; device rows and hashes belong to the device. After any endpoint change `GET /users/me` must return the same user before anything is sent |
| `Session` | `AccountKey` + generation. A confirmed 401 makes it `Expired`: writes stop and 4.4 rule 9 applies. Late results from an older generation are dropped. Sign-out cancels, joins, then wipes |
| `AssetRef` | Remote id and/or device key (volume, store version, id), with a row key that survives local → merged. Without it, finishing an upload breaks selection, scroll anchor, viewer and cached pages. Two device files with one checksum are one row |
| `TimelineSource` | Scope, order, capabilities, a flow of snapshots, details in batches, load more. Three kinds: database, paged server search, fixed list (memories, folders) |
| `Selection` | Set of `AssetRef` + source + cached owner and kind counts. Survives snapshot swaps, rotation and process death; tells the user when photos vanished from it |
| `Action` eligibility | Pure function of action × selection × surface × policy → hidden, disabled (why) or enabled (for which subset). The truth table is appendix B |
| `Policy`, `Capabilities` | Space role + admin settings; server features + config + the user's synced preferences. Unknown means absent and denied. Read-only mode is an input |
| `Mutation` | Call the server in chunks → patch the database with what it confirmed → (succeeded, failed by reason, undo). Outlives the screen. Patches carry a generation so a sync already in flight cannot revert the screen |
| `ServerList<T>` | Cached with age, refreshing, failed; paged; per account; one invalidation registry |
| `AppError` | Offline, unreachable, local network not allowed, unauthorized, forbidden, gone, unsupported, quota, validation, bug. Screens and backup reasons map from it |
| `ImageRequest` | (`AssetRef`, purpose, size, content version, space context). A resolver picks device, remote or space-person endpoint. No URLs in screens |
| `TaskProgress` | One store for uploads, downloads, shares and bulk actions |
| `Route` | Serializable destinations; one deep-link parser returning a route, "needs session", or unsupported |

### 4.3 Timeline

The grid never reads rows. It reads an immutable `IndexSnapshot(version)` of parallel arrays in order: row key (two longs), day, color, flags, section starts.

- Database timelines: one read ordered `group_date DESC, created_at DESC, row key DESC` (or the scope's order) feeds headers and cells, so they cannot disagree. The row key, not the id, breaks ties: it survives an upload, so a photo keeps its place.
- The dominant color is computed from the thumbhash when a row is written. `localDateTime` is wall-clock time, never converted. Device-only photos keep their instant; their day is recomputed when the zone changes.
- Changes are conflated: one build at a time, the next no sooner than five times the last build's duration unless the user caused it. Flag-only changes patch a copy. Pages and thumbnails key on (`AssetRef`, content version), never on position. First sync and hashing must not rebuild continuously.
- Scroll position is an anchor `AssetRef` plus offset. Process death restores scope, density and anchor; the index is rebuilt.
- Years and Months derive from the snapshot, off the main thread.
- Locked rows: see the privacy rule in section 7.

### 4.4 Sync

1. Write, then ack, in order, one run per type. Handlers are idempotent; deletes tolerate missing rows.
2. No foreign keys where streams can arrive out of order. Memory links are therefore stored as they arrive instead of parked.
3. Every type the app requests, and every entity type those can return, has a decoder and handler, enforced by an enum test. A type of a later server, or a line without its id, is held back: that type is not acknowledged from there on, so the server sends it again; everything else goes on, nothing is pruned in that stream, and `SyncCompleteV1` is not acknowledged. In a resync, tables it can bring rows to, and what is said about those rows, are not swept (an unknown type: none is); their stale rows stay visible, never count as backed up, and the reset goes on until a stream settles them. After the server's one reset nothing acknowledged is left for it to count 30 days from, so the app starts over itself after 30 days without a whole stream, once. Backup waits only while what is held decides which of the user's own photos the server has: assets, asset deletes, single-type resets, and later forms of those. The status says what is held.
4. Declared `features.syncRequestTypes` beat version checks; absent is not empty; where nothing is declared, today's version rules apply, with one correction: space albums only from 5.2.0 and hidden ones from 5.6.0. The Flutter app asks for both from 5.0.1 on, which 5.1.0 to 5.2.2 answer with 400 for the whole stream (measured on 5.2.0).
5. Pruning runs only after `SyncCompleteV1` with a known user, over six paths: owner, partner, album, space, space album, space library. Types are never pruned on an incomplete stream, and a stream without `SyncCompleteV1` is incomplete (today it counts as success).
6. `SyncResetV1` replaces remote and fork data and no device table. Existing rows are marked stale and **stay visible** until the resync's `SyncCompleteV1`, then whatever was not seen again is removed. Today the tables are emptied first, so after a month offline the timeline would go blank while it reloads. Rows marked stale never count as backed up. Links from device albums to server albums are stored per `AccountKey`, survive, are unusable until a complete sync, and are dropped only when a complete sync proves the album gone (today a reset loses them). What was not seen again goes in steps, so that other writes get in between. A stream asks the server to start over (`reset`) while nothing of this session has been stored: its checkpoints would be of rows that are not here.
7. One writer at a time, one process. A new session for another account clears remote tables before its first stream.
8. Websocket, foreground only: upload-ready batched (5 s, at most 10 s), edit-ready awaited by the editor, config updates refresh capabilities.
9. **Sign-out** turns backup off and clears token, PIN, widget credentials, endpoint switching and its consent; it keeps hashes, server address, headers, certificate. Album choices are offered again only to the same `AccountKey`. **A 401** counts only from a host already verified as this account's server; another machine at the local address proves nothing, nor does a gateway that answers in JSON: the server numbers its answers (`X-Correlation-ID`; `x-immich-cid` before Gallery 5 and Immich 3), `GET /users/me` has to say it too, and a ping without the token still has to be answered. It ends the session and clears account data, PIN and widget token, but keeps backup on for the same account to resume. A late 401 for an old token changes nothing.
10. Server config and the user's synced preferences drive the screens: trash on/off and days, external domain, map styles, update notices; ratings, tags, memories, minimum faces.
11. **Space people** (as built 2026-12-05, against open-noodle/gallery 1379 and `specs/2026-12-04-space-people-sync-design.md`): where the server declares them, the five space people types are requested (`SharedSpacePeopleV1`, `SharedSpaceAssetFacesV1`, `SharedSpacePersonFacesV1`, `SharedSpacePersonAliasesV1`, `SpacePersonFavoritesV1`). Persons, links, the viewer's nicknames and the two homes of an identity favorite get tables of their own (schema 7); faces go into `asset_face`. A stream that completes with all five requested and none of their lines held back sets `sync_state.space_people`; only then is a space's list built here (`DatabaseCollections.spacePeople`, the server's rules: not hidden, pets where the space has them, a shown face on a photo of the space's timeline or archive by its three ways, named or on `minFaces` photos by the stored `assetCount`, favorite by the identity rule). The page then works as the viewer's own people do: the synced list shows at once and the server's list takes its place when it answers; under the People or Pets filter the synced list stands in only when the server cannot be asked, told apart by kind. A person's own page and photos still come from the server. The viewer's nickname is the name shown, in both lists. Against a server without the types nothing changes.

### 4.5 Backup

**Principle: facts are stored, the plan is derived.** A stored plan would go stale against the server, and SQLite cannot commit two databases together.

- The core owns device rows, hashes, scope, and one set-based query `backupWork(after, limit)` plus its counts.
- `backup.sqlite` is a journal of what cannot be derived: attempts (`AccountKey`, device key, version, request id, phase, next attempt, error), accepted ids, manual requests. It lives outside the core, so a core switch leaves it alone.
- Order: journal `sending` → send → journal `accepted(id)` → optional stacking as its own retried phase. After a kill, `sending` becomes `checking`, never straight to upload.
- No automatic upload is planned before a complete sync in this session: after sign-in, a reset or a 401 the tables are empty and every photo would look missing. The status says "checking", not "waiting". The same while a part that decides about the user's own photos cannot be read (4.4, rule 3): "Gallery can't read part of your server's data; update the app".
- Reasons are either global, computed once (checking, no unmetered network, server unreachable, local network not allowed, permission, quota, battery, not charging, paused, signed out, off), or per photo (changed, unreadable, too large, rejected).

**What "backed up" means**

| For this account and checksum | Shown as | Upload | May the device copy be freed? |
| --- | --- | --- | --- |
| An owned, untrashed asset with the same checksum | Backed up | No | Yes, after a live check of that batch. Never when it cannot be checked live: locked assets are unreadable without the PIN |
| Accepted by the server, not yet seen in sync | Uploaded, confirming. If the next complete sync lacks it, the id is resolved; if it is gone, this becomes "Nothing" | No | No |
| An owned asset with it, in the server's trash | In the server's trash | No, as today | No |
| The server points to another asset (resolved duplicate), untrashed | Kept as a duplicate | No | No |
| The same, but that asset is in the trash | Needs attention | No | No |
| Nothing (including photos deleted for good on the server, as today) | Waiting, with the reason | Yes | No |
| Type the server does not support | Not supported, outside the totals; re-evaluated when the server's list or the app changes. No list means everything is accepted | No | No |

**Verify** runs `bulk-upload-check` for every selected photo and resolves every returned id by checksum, owner and trash state. Ids it may not read (locked) count as "backed up, not checkable". A disagreement with synced data starts a full resync (covers a server restored from an old backup).

**Device index**

- Store the MediaStore **version** and generation per volume. A version change forces a full pass and new ids: match by name, path, size and modified time, never by id, before any rehash, and drop the stored generation. Read the generation before scanning, store it after writing.
- Generation finds candidates. A hash is invalidated only when size or modified time changed, or a full pass cannot match the row (generation also moves on favorites and renames). A same-size edit within the same second moves nothing the media store reports (measured), so it cannot be detected afterwards. While hashing, the file's own times are read before and after; the digest is taken again while sending. The previous checksum is kept.
- A null cursor or failed query is an error, never "empty". Lost permission or a missing volume freezes rows; nothing is deleted or rehashed.
- Under partial photo access, every resume and every picker result compares the full visible set, because newly allowed photos keep their old generation (measured). Partial access is its own status ("only the photos you selected"), never "all backed up".
- Moving a photo between albums never deletes and re-adds it. Pending and trashed items are skipped.
- A scan ends by comparing the ids of all there is with what is indexed: what is missing here is read whatever its generation, and what is missing there goes only under full access, after version, volume and access were read again and had not changed. Otherwise the row is **unavailable**: kept with its checksum, not planned, not hashed, not counted. So is a row whose file is not on the disk (kept in a cloud), and a file whose card is out. Under partial access no generation is stored.
- The store keeps no path that survives a rebuild except folder and name, and a folder's bucket id is made from its path: that is the match. Another size or time at the same place is an edit, so the row and its previous checksum stay.
- The **previous checksum** is the one the server may hold: an edit of an edit that was never uploaded does not replace it.

**Hash and upload**

- SHA-1 of the unredacted original, read the same way for hash and upload (`setRequireOriginal`, and the original media format on API 31+). Without location permission the app says so and waits.
- Re-read the file version just before sending. Hash while sending; on a mismatch stop before the final boundary so no server keeps a torn file. That and a checksum-mismatch 400 both return the photo to discovery, with a cap. When the file did not change while it was sent and its bytes are others than those that were hashed, the new checksum is stored there and then: nothing else tells the index of an edit within the second.
- The HTTP client never sends a body again by itself, not even on a connection that had died: it would not ask first, and a lost answer would cost the whole file once more. The uploader asks and sends again at once the first time, then waits.
- An id the server accepted is looked for in sync. Two complete syncs without it, of which the second began after the upload, and it is asked about: gone means "nothing". There says little at first, because servers leave out of a stream what they are changing at that moment (measured: new photos, for a sync or two); after an hour it means that everything is synced again, once per session.
- Fields as today: device favorite, original name with extension fallback, dates without EXIF, duration, device id. Newest first. 200 and 201 both succeed.
- One uploader. Manual and share uploads use the same engine, jump the queue and ignore network rules; a manual and an automatic upload of one version are one job. Deselecting an album lets a running upload finish. A file deleted mid-upload aborts and is dropped once the index confirms.
- "Wi-Fi" means an **unmetered** network, as today, checked per upload and while running. In background the battery must not be low, as today. Jobs use a `NetworkRequest` without `VALIDATED` and without `NOT_VPN`, which the builder adds (plus `NOT_METERED` when the rule applies): it fires on Wi-Fi without internet on 11, 14 and 16 (measured), where `NETWORK_TYPE_*` never does. Reachability itself is checked by us.
- Per-photo backoff, clamped so a clock change cannot stall it. A photo during whose upload the process ended three times in a row waits like one that failed. After five failures of the server's in a row, of different photos, it is left alone for a while. If the journal cannot be written (device full), stop.
- Accounts: every upload carries its session generation. After another user signs in, nothing of the previous account's queue is sent.
- Backup off: nothing uploads, sync and hashing of selected albums continue, as today. Signed out: nothing runs. A setting takes effect at once (today the delay does nothing until charging is toggled).

**When it runs, and what we can promise**

| Trigger | Mechanism | Promise |
| --- | --- | --- |
| App open | In process | Now |
| App left while uploading | A regular job that **started while visible** and holds the uploader. Scheduled when uploading starts. Without it Android 15+ cuts the network about 5 s after leaving | No gap; about 20 min on 16, 30 min per run on 14 or charging |
| "Back up now", first large backup | User-initiated transfer job, API 34+, scheduled while visible, notification in `onStartJob`; its refusal is a return value, then a regular job. `dataSync` service started while visible on 30 to 33 | Continues after leaving; survived swipe, Doze, battery saver and process kill |
| New photo | Content-triggered job that hands work on and re-arms itself as its last act, under 1 s. It asks for a network, which it does not need: Android 16 makes jobs without one wait for others (measured in slice 9) | Active use: delay + 2 s. Otherwise seconds to hours |
| Periodic | One persisted job every 6 h, a second hourly while charging | Within hours; charging lifts most limits |
| Server or network back | The regular job left pending with its `NetworkRequest` | Seconds in active use |

Content jobs are re-armed on every path: end of job, stop, process start, boot, update. One upload session is kept as long as possible rather than many short ones. Hashing uses 4 threads, 1 with the screen off. Measured numbers: [`research/2026-12-01-native-android-background-spike.md`](./research/2026-12-01-native-android-background-spike.md). Nothing was measured on battery or on the tablet yet (slice 9).

No automatic foreground service. Every job stop reason is stored and shown where Android gives one (none on 11, none for a Task Manager stop: the exit reason says it). A Task Manager stop ends the process and the transfer job; triggers survive it. After force stop or hibernation nothing can run: the next open reconciles and says when backup stopped.

**What the user sees.** One true sentence: "All 12,480 photos are backed up, checked 4 minutes ago", "132 waiting for an unmetered network", "3 could not be uploaded", "Only the photos you selected are visible to Gallery", "No backup since Tuesday: the server can't be reached". Status also shows battery limits, hibernation, standby bucket, missing notification permission and local-network permission, each linking to its setting. A stale-backup notice uses an inexact alarm re-armed on success, boot and update. *(Reopens #892; owner agreed, D4.)*

### 4.6 Network and secrets

- OkHttp from `HttpClientManager.kt`: cookies, headers, mTLS, basic auth, punycode, `/.well-known/immich`. Video (media3) and images use the same client. Cleartext and user-installed certificates stay allowed, with a warning before credentials go over HTTP. http→https only to the same address. Errors and redirects are not cached. Validating another server never repoints the live client.
- **Addresses (29b).** The name of the Wi-Fi only orders what is tried; anybody can give theirs the same. A plain http address is used on a network where this account's server answered there before, and is otherwise sent nothing until the user checks it on that network. An address that was typed and never answered is asked by itself over https only. Last comes the address of the sign-in, which turning switching off returns to; today the app stays where it is. Where no Wi-Fi name was set none matches (today "none" matches "none"). Consent is both disclosures, as today, asked when switching is turned on and not at every visit.
- **What comes from outside has a size, a depth and a form.** Answers about one thing are at most 1 MB unpacked, lists 128 MB or an eighth of the heap, pictures a quarter of it, socket messages 1 MB, lines of the sync stream 16 MB; JSON is at most 64 deep (ART's stack ends at about 200). A line deeper than that is held back like any that cannot be read. Server text goes to a screen or a notification through `ServerText`. A token or cookie that could reach past itself is not used. What another host answers after a redirect says nothing about the server or the session. Questions name hosts in ASCII; elsewhere a host is shown in its own script only where no other can be taken for it.
- `x-gallery-app` on every request and the socket; device model and type headers as today.
- **Older servers:** the same gates as the Flutter app; no hard floor. If a server rejects the stream, say it is too old for sync and keep cached browsing. Features not yet loaded are not "unsupported".
- Generated client; unknown fields and enum values decode; absent and `null` stay distinct.
- Target API 36 at first preview. Before 37: request local-network permission when the server is on a local address, show denial as its own reason, re-check before background runs.
- Token encrypted with a Keystore key that does not need user presence. Databases and token in no-backup storage; extraction rules exclude cloud, device and cross-platform transfer, because restored MediaStore ids would map hashes to wrong photos. A Keystore failure signs out cleanly. Logs hold no tokens or addresses and export from slice 5.
- Locked screens and PIN set `FLAG_SECURE`; locked images never reach disk caches, widgets, notifications or recents.

### 4.7 Images and video

- Pages for dense levels and bitmaps for large ones, recycled explicitly; measure pages everywhere. On-disk cache of small decoded thumbnails (untested idea, slice 13d). Requests cancel and retry.
- Device copy preferred, unless "Prefer remote images" is on.
- Same formats as Flutter, a fixture each (JXL, AVIF below Android 12, RAW orientation, HEIC, GIF, WebP).
- Ultra HDR and HDR video; window color mode restored on close. Audio focus, becoming-noisy, pause when hidden, screen kept on while playing.
- On `UI_HIDDEN` all photo bitmaps are released. `largeHeap` off unless measured necessary.

### 4.8 Android rules

- One activity. Screens expose immutable state from a state holder, collected with the lifecycle.
- The back stack, each timeline's anchor and density, the open photo and its details state, search and selection survive rotation, resize, fold and process death, saved as ids. Large selections go to disk.
- Predictive back on every destination. Back order: zoom → details → viewer → selection → search → tab → leave (the Years/Months/All step is D6).
- Edge-to-edge with cutouts, caption bar and gesture insets; the scrubber sets gesture exclusion. Layout follows window size, not device type: split screen, desktop window, fold.
- Accessibility: `TimelineView` exposes photos (label, state, actions, collection info), headings and the scrubber; focus survives snapshot swaps. Every gesture has another way. 200% font, 48 dp targets, contrast over photos, keyboard, mouse, Switch Access.
- Right-to-left mirrors grid, scrubber, dock and gestures.
- Dynamic color, themed icon, per-app language, notification channels, shortcuts and Direct Share as native extras.
- Debug builds run StrictMode; R8 full mode; Baseline and Startup Profiles; native libraries 16 KB aligned, checked in CI; local log export includes exit reasons.
- Incoming URIs must be `content:` and never our own provider; outgoing shares grant access explicitly; shared files are copied before the sender closes.

### 4.9 Compatibility

| Pairing | What happens |
| --- | --- |
| New app, older Gallery | Undeclared types not requested (or today's version rule), features hidden |
| New app, stock Immich | Fork features hidden, everything else works. Its version is compared with the Immich this app is based on and not with Gallery's, so it is not called too old (the Flutter app does) |
| Older native app, newer server | Servers only add (`CLAUDE.md`, rule 6): unknown fields and features ignored. A server newer than the newest release (a build of its own, an RC) does not make the account sheet offer an app update, as there is no released app to get; the Flutter app offers one (changed, owner, 2026-12-06) |
| Flutter and native on one phone | Separate sessions. Both could back up; the check and checksum prevent duplicates. The app says so and testers keep one off |

### 4.10 Keeping the core replaceable

| # | Rule | Enforced by |
| --- | --- | --- |
| 1 | Screens, backup, widgets and timeline reach core data only through the six ports: no SQL, rows or sync types. Server-only features use `core:rest` | Module-graph test |
| 2 | Platform work (scan, storage, network state, clock, log) is passed in | The core modules hold no Android imports |
| 3 | Few, large calls: snapshots as arrays, details in batches, "this set changed". No per-photo calls | Review, benchmark |
| 4 | Ports speak in operations and results and hold no screen state | Review |
| 5 | One owner of the core database; the journal is separate | Rule 1 |
| 6 | A **conformance suite** tests the core from outside (stream, seed, HTTP in; timelines, lists, requests out). It starts with sync and status in slice 6 and grows with each slice. Fork cases carry a `fork` tag, which is the list of what another core would need | CI |

Codecs could be swapped alone; device index, sync, database and timeline queries together; backup last or never. Remote data is resynced on a switch.

### 4.11 Translations

From `i18n/` plus the overlay, branded by `branding/i18n/`, formatted at runtime as ICU messages (plurals, nested selects and tags exceed plain Android resources). Every listed locale with BCP-47 mapping; English per missing key. New strings follow the nine-locale rule.

### 4.12 Offline

**Offline means the server cannot be reached**, whatever the cause: no network, no internet, VPN down, server off, or on another network. Being online without the server is offline; a home server on a Wi-Fi without internet is online.

**Rule: the device is enough.** Every screen draws from local data first and never waits for the server. The network only adds.

**Start and session**

- A cold start opens the timeline from the database with no network call before the first photos. Offline costs no more than online (section 9).
- The device scan starts by itself, not after a sync attempt (today it follows one).
- An unreachable server never signs anyone out and never shows the sign-in screen. Only a confirmed 401 does (4.4, rule 9).
- After one failure, requests fail at once instead of each waiting for its own timeout. A probe with backoff, or any network change, tries again. At most 5 s pass before a foreground screen is known to be offline.

**Photos taken while offline**

- They are in the timeline within **2 seconds** of returning to the app, or while it is open: the media store is observed, and the row is written before hashing.
- They sit in the right day, from their own time and zone, with videos, motion photos, screenshots, bursts and edits, and open at full quality. Deleting or editing one elsewhere on the phone updates it too.
- Today a device photo shows only when its album is selected for backup. Here the **camera folder always shows** unless the user excludes it, with backup on, off or never set up (D14). Other albums follow the backup choice, as today.
- Each shows "not backed up yet". Hashing goes on offline, so a copy the server already has merges without it.
- On reconnect: sync, then hash what is left, then upload. Each photo keeps its place and identity throughout (`AssetRef`): no duplicate, no flicker, no jump, and an open viewer stays open.
- Survives app kill, reboot, time zone change, and weeks without a server. The plan waits as "server unreachable"; nothing is lost because nothing but facts was stored (4.5).

**What works without the server**

| Surface | Offline |
| --- | --- |
| Timeline, Years, Months, scrubber | Fully. Photos not cached show their color, then thumbhash |

**Known gap: photos only on this phone have no color** (seen on the A52, 2026-12-06; iOS has the same gap). A tile's color comes only from the server's thumbhash; `device_asset.color` is written as 0 and never computed. So on a phone with backup off, the scrubber's ribbon is almost all gray and uncached tiles are gray squares while scrolling or scrubbing. The fix, if taken: an average color from a tiny media-store thumbnail, worked out in the background, with the server's color winning once the photo is uploaded. The owner chose to leave it for now (2026-12-06).
| Viewer | Device copy at full quality; else the cached preview; else the thumbnail, with "full size not on this device". Videos play from the device or cache; otherwise the poster and that note |
| Albums, spaces, space albums, favorites, archive, trash, places, partner photos | Fully to browse, from synced data |
| Space members and roles, shared links, activity | Last known content, or "needs the server". Editing hidden |
| People | Last known page and faces; a person's photos that are synced |
| Memories | Last loaded lane |
| Map | Photos on the map; tiles only where cached |
| On this device, sharing device copies, set as | Fully |
| Folders | Last loaded folders and the synced photos in them, said to be as of then; never loaded: needs the server |
| Search, cleanup, editor, cast, depth scenes | Say they need the server, with the rest of the app one tap away |
| Locked folder | Closed: opening it needs the server |
| Backup status | True, with the time of the last contact |

**Actions.** An action that needs the server is shown disabled with "Offline" instead of failing after a wait. Device-only actions work. Deleting a device copy needs a live check, so it is disabled; so is deleting from the phone what the server deleted (the offer below is of the last sync, and the server may have the photo again). Nothing is queued (D13): a late archive could take a photo out of the locked folder, a late favorite could undo a newer choice from another device, and an album may be gone. Uploads are the only deferred work.

**Being told.** One quiet "Offline" mark in the header, and no repeated toasts or dialogs. Going back online makes no noise either.

**Cache**

- Thumbnails and previews have separate limits (1 GB each to start, as a setting) and evict the least recently used. Offline nothing is evicted to make room for what cannot load.
- On charger and unmetered network the newest 5,000 thumbnails and the recent memories and favorites are fetched ahead.
- The system may clear caches when storage is low; the timeline then shows colors and thumbhashes and keeps working.
- Keeping whole albums on the device is a later idea, not in this spec.

**Proof**

- Every screen's definition of done includes: opened offline from a cold start, lost the server while open, got it back while open.
- **The offline day**, on both devices, before Milestone 1: no server for a day; take 50 photos including bursts, videos, motion photos, an edit, a screenshot and a deletion; change time zone; kill the app; reboot; browse everything above. Reconnect: each photo appears once, is uploaded once, nothing moved, Verify shows nothing missing.
- A server that times out, one that refuses, a captive portal answering for it, and a slow trickle each have a test. A captive portal's page is never taken for an answer.
- A month offline: reset and resync without the timeline ever going blank.

## 5. User interface

### 5.1 Already settled

| Surface | Source |
| --- | --- |
| Years, Months, All; pinch in All; scrubber; placeholders | Prototype + report section 2 |
| Viewer: shared-element open and close, filmstrip, details by dragging up | Prototype |
| Dock: Photos, Spaces or Albums, Library, Search; folds on scroll. On tablets the bar stays at the **bottom**, as on iOS, with Photos, Albums, Spaces, Library and Search (owner, 2026-12-01). Phones in landscape use the rail. A later setting may let tablet users choose the rail | `2026-11-17-mobile-nav-dock-design.md`. The prototype's pill becomes its grouping row |
| Search: what it does, including every filter and its counts | `2026-10-23-mobile-search-redesign-design.md`. Parity is required; its look is not (owner, 2026-12-01) |
| Cleanup | `2026-10-29-mobile-library-cleanup-design.md` |
| Motion language | `2026-10-23-mobile-motion-language-design.md`, carried into section 6 |

**Dates and zooming in All** (owner, 2026-12-01, worked out in the iOS prototype; `research/2026-12-01-native-ios-prototype.md` on its branch, both apps alike):

- A grid filled with photos, no day headings. Day headings are a choice in the display-options menu. This replaces the Group by setting; tiles per row seeds the starting density.
- The title is the time on screen: a day, a range of days, months or years. It rolls, at most a few times a second.
- The two middle dense levels are one unbroken flow. Months are light chips down the leading edge at the row where each starts; a long press selects the month. The furthest level is one filled grid too, with the years as light chips down the leading edge, as on iOS (owner, 2026-12-03); with day headings on, years are blocks with a gap between them.
- Seven levels, as on iOS (owner, 2026-12-04; `specs/2026-12-04-android-follows-ios-design.md` section 4). The furthest has tiles half the size of the one before. Saved densities keep their meaning: only level 6 is new.

  | Level | Cell (dp) | Period | Without day headings | With day headings |
  | --- | --- | --- | --- | --- |
  | 0 | 190 | Day | Flow | Headings |
  | 1 | 132 | Day | Flow | Headings |
  | 2 | 100 | Day | Flow | Headings |
  | 3 | 60 | Month | Flow, month chips | Flow, month chips |
  | 4 | 36 | Month | Flow, month chips | Flow, month chips |
  | 5 | 22 | Year | Flow, year chips | Flow, year chips |
  | 6 | 11 | Year | Flow, year chips | Year blocks with a gap |

  From level 3 on (`PAGED`) blocks of rows are one picture. A chip stays 8 dp below where the photos begin while its month or year scrolls by; the next one pushes it up (6 dp apart), and it fades as it goes.

  Where several months (or years) start in one row, its chip names the **first** of them in reading order, the period the row's first new photos belong to, whether the list is newest-first or oldest-first (owner, 2026-12-06). The last one, as first built and as iOS still has it (`LevelLayer.label`), named rows that began with other months, and in small results nearly every row.
- A list that fits on one screen at level 2 (it does not scroll there) opens at level 2 when it would open at a level of month or year chips (owner, 2026-12-06): a chip covered most of a one-photo album. Only the first photos of a grid are placed so; the level is not kept, and the next grid opens where it would have. A level the user zooms to afterwards stays, and a list asked to open at a day level opens there. Android only for now; iOS opens such a list at its chips.
- Day headings turned on at a level of month or year chips (3 to 6) zoom the grid to level 2, the nearest with headings, so that the switch shows what it did (owner, 2026-12-06). That zoom is kept like any other. Turned off, the grid stays where it is. Android only for now; on iOS the switch changes nothing visible at those levels except year gaps at 6.
- Scrolled, the Library's title stands in white over a band that, as iOS's `Scrim`, covers the whole header: full strength down to where the header's row ends, 24 dp above where the photos begin, eased out 4 dp above them (owner, 2026-12-06). It is dark enough that white has at least 3:1 where no photo is under it and the page's light ground shows; iOS gets that from its dark material, Android from the tint alone (0.52 at the top, 0.46 where full strength ends).
- Dates fade out when a pinch starts and return when it settles.
- Photos do not slide sideways. Every other unbroken density starts part-way along its first row, so the pinched photo and its neighbours sit in the same cells at both. That row never changes; the others fade in place. The first row straightens once the top of the list rests on screen. Steps to or from day headings and year gaps cannot do this.
- The incoming grid waits for its pictures (at most 0.5 s) and fades over at least 240 ms above an opaque background. Both ends of the list stay pinned.
- The scrubber is on Months and Years too.
- On a tablet the bar keeps its own width and does not fold; the grouping row is a pill of its own.

Open from the report: pinch direction in Months and Years; Back from Years/Months/All; Years columns on a tablet in landscape; the days panel.

### 5.2 To prototype

The prototype grows into a clickable app on bundled fake data, with a hidden panel that switches states: first run, empty, loading, offline, syncing, every backup state, photos taken while offline and waiting, permission lost and partial, viewer role, 200,000 photos, light, dark, right-to-left, reduced motion. Benchmarked from day one. It stays throwaway: code is ported deliberately in later slices, with tests.

| Part | Screens |
| --- | --- |
| 1a | **P1 Shell** (dock, also on tablets; headers; transitions; rail with grouping and display options for phone landscape and as a tablet option), **P2 Library**, **P6 Viewer** (one bottom-edge layout for photo, stack, motion, video, zoomed, trash, locked: filmstrip, stack strip and controls compete), **P7 Selection** (bar, sheets, picker, undo) |
| 1b | **P3 Backup**, **P10 Sign-in and first run** |
| 1c | **P4 Spaces**, **P5 Albums**, space albums and folders |
| 1d | **P8 Search**, **P9 People, Places and map, Memories**, **P11 Settings and account sheet** |
| later | **P12 Cleanup, editor, slideshow, cast**, where they differ from existing designs |

A screen slice starts when its screen is approved. Slices without screens do not wait (D7, agreed). Motion is approved with each screen (section 6).

### 5.3 Library redesign

What is wrong today: the best space goes to Archive, Shared links and Trash; Spaces and Albums each appear twice; cards are look-alike gradient mosaics and the Places card always shows Hawaii; no direct way in to Videos, Map, Recently added or Recently taken (Map is behind Places; the other three are finished screens nothing opens); partners add one row each.

```
 A. Shelves                   B. Mosaic                  C. Pinned + index
 ┌────────────────────────┐   ┌────────────────────────┐ ┌────────────────────────┐
 │ Library            (P) │   │ Library            (P) │ │ Library            (P) │
 │ Albums*            All │   │ ┌──────────┐┌────────┐ │ │ Pinned                 │
 │ ┌─────┐┌─────┐┌─────┐  │   │ │ Albums*  ││ People │ │ │ ┌────┐┌────┐┌────┐┌──┐ │
 │ └─────┘└─────┘└─────┘  │   │ │  (photo) ││ ◯◯◯◯   │ │ │ │Fav ││Italy││Fam.││+ │ │
 │ [♥ Fav][▶ Video][New ] │   │ │          │└────────┘ │ │ └────┘└────┘└────┘└──┘ │
 │ People             All │   │ └──────────┘┌────────┐ │ │ Albums*             48 │
 │ ◯  ◯  ◯  ◯  ◯          │   │ ┌──────────┐│Favorit.│ │ │ People             112 │
 │ Places             Map │   │ │ Places   ││        │ │ │ Places · Map        37 │
 │ ┌──────────map───────┐ │   │ │  (map)   │└────────┘ │ │ Memories               │
 │ └────────────────────┘ │   │ └──────────┘┌────────┐ │ │ Videos           1,204 │
 │ Memories           All │   │ ┌──────────┐│Memories│ │ │ Recently added         │
 │ ───── more ─────       │   │ └──────────┘└────────┘ │ │ ───── more ─────       │
 │ On this device · Links │   │  more as a list        │ │ Archive · Locked · …   │
 └────────────────────────┘   └────────────────────────┘ └────────────────────────┘
 * Spaces instead, when Albums is in the dock. The one in the dock is not repeated.
```

**Owner, 2026-12-01: A with C's pinned row.** Tablets show both Spaces and Albums in the bar, so neither is repeated in Library there.

The trash is ordered by the day things went there, which is also when they leave (owner's pick; Flutter orders it by the day taken). Recently taken is in the quiet group and can be pinned. In all: Places centers on the user's own photos; Archive, Locked folder, Trash (when the server has it on), Shared links, Partners, Folders, On this device, Cleanup and Free up space form one quiet group; empty and not-yet-built sections are hidden; server-fed shelves show their last content first. The People shelf deliberately includes space people (today's card shows only your own).

## 6. Motion and feel

The owner wants everything to feel premium and very satisfying. **[E]** exists in the prototype or a design doc; **[P]** is proposed here. Every **[P]** is shown in the prototype before it is built.

### 6.1 Principles

1. Noticeable, not noisy.
2. Never block. Nothing the user waits on takes longer than `slow`; longer motion plays over live, usable content.
3. Motion starts at the finger, or at the object pressed.
4. Anything moving can be caught, reversed or retargeted from its current position and speed.
5. Never show a change that did not happen: removals play when the row leaves, the heart bursts when the server accepts, "backed up" celebrates only when true.
6. The same geometry before and after loading, in few steps.
7. Celebrate finishes only.
8. Springs move things. Fades and colors never overshoot.

### 6.2 Tokens

All motion uses these through one `ui:motion` module; a lint rule rejects raw `spring(`, `tween(` and haptic calls elsewhere.

| Spring | Damping, stiffness | Used for |
| --- | --- | --- |
| `flight` | .64, 1050 | A photo closing: arrives in about 126 ms with 7% overshoot, the current app's spring in its 300 ms flight (owner). On closing into a tile the overshoot is limited to the tile's size |
| `landing` | 1, 1050 | A photo opening, and settling back after a cancelled drag or back gesture: as quick as `flight`, with no overshoot. Growing past its size and back read as a flicker (owner, 2026-12-05); the photo is never drawn larger than its place |
| `photo` | .82, 380 | Double-tap zoom, details, album and space open |
| `density` | .86, 420 | Pinch settle, scrubber |
| `recoil` | .75, 420 | Cancelled drags, zoom and back |
| `depth` | .9, 260 | Years, Months, All |
| `dock` | .68, 240 | Dock fold, tab highlight ("springy", owner) |
| `gentle` | .635, 300 | Grid reflow, pill |
| `snappy` | .69, 600 | Toggles, selection, title roll |
| `bouncy` | .41, 380 | Press release, pops |
| `chromeIn`, `chromeOut` | .7, 420 and 1, 500 | Bars in and out |
| `bloom` | .6, 140 | Month bars |
| `fade` | 1, 1600 | All fades |

| Duration | ms | | Duration | ms |
| --- | --- | --- | --- | --- |
| `instant` | 90 | | `pageFade` | 320 |
| `quick` | 160 | | `wave` | 520 |
| `base` | 240 | | `send` (28 stagger) | 560 |
| `slow` | 400 | | `burst`, `confetti` | 780, 1100 |

Values come from the prototype and the Flutter motion kit, with near-duplicates merged. `photo` is close to Material 3 Expressive's default spatial spring; the app supplies its own `MotionScheme`.

### 6.3 Catalogue

Every row can be interrupted. Reduced motion is a `quick` fade unless stated.

| Surface | Motion | Haptic |
| --- | --- | --- |
| Launch | Shell settles 104→100% (`slow`); a `wave` reveals photos once, live underneath [E] | |
| Sign-in → first photos | Form gives way to the skeleton, then the same wave [P] | Confirm |
| Placeholder → photo | Color, (hash above 90 px), photo: `quick`; pages dissolve in scattered order, `pageFade` [E]. The wave plays for a whole screen's first content (launch, sign-in, new search results), never while scrolling | |
| Dock fold | All geometry on one `dock` value, 24 px down or up, 30 px from top [E] | |
| Tab switch | Fade, 98.5→100%, `base`; highlight on `dock` [E] | Tick |
| Years, Months, All | Upper layer swells 1→1.7 and fades, lower settles from the tapped card, `depth` [E] | Tick |
| Pinch in All | The pinched row stays in place; the other rows fade to the next density, one spring settles size and position (5.1) [E] | Tick per level |
| Pinch in Months, Years | Steps, following 45% of the finger, then `photo` [E] | Tick |
| Scrubber (All, Months, Years) | 1:1, ribbon bulge, hides when idle [E] | Start, fast tick per month, tick per year, end |
| Viewer open | Cell to full, crop and corner together, `landing` [E] | |
| Viewer close | `flight`, starting with the finger's speed, to the photo's **current** cell; off screen: reveal, then fly [E]; no source (widget, link): shrink to 90% and fade [P] | End on drag |
| Swipe photos | 1:1, 16 dp gap, controls stay [E] | |
| Zoom | Pinch, double-tap on `photo`; pan fling and edge rubber band [P] | |
| Details sheet | 1:1, photo shrinks with it, `photo` [E] | Threshold |
| Filmstrip | Focus grows; fling and snap [P] | Fast tick |
| Video | Poster does the flying; video fades in at rest [P] | |
| Motion photo | Hold: still → video `quick`, release back [P] | Long press |
| Selection | Tile shrinks 16%, check pops, `snappy` | Long press, then fast ticks |
| Action bar | `chromeIn`/`chromeOut`, dock swaps out, count rolls | |
| Trash, archive | Lift, arc into the button, `send`, at most 24 copies, only once the row leaves [E] | Confirm |
| Delete for good | Desaturate, shrink 8%, fade, `slow` (today's dissolve without its blur) [P] | Confirm |
| Grid reflow | Cells old → new on `gentle`; dense pages `pageFade` [P, untested] | |
| Undo | Photos fly back on their path; the bar drains [P] | Tick |
| Favorite | Pop, ring, seven hearts after the server accepts [E] | Toggle |
| Add to album or space | Copies arc into the toast's cover, which pops [P] | Confirm |
| Upload | Tile ring fills; a pop once, visible tiles only [P] | |
| Backup status | The sentence cross-fades, counts roll; success only when true [P] | |
| Search | Field settles, chips cascade 35 ms, results at 120 ms, once per opening; chips grow `base`; results dim then `wave` [E] | Tick |
| Sheets | Platform sheet, 1:1, predictive back | |
| Library shelves | Skeleton to content once; press 96%; no re-entrance on refresh [P] | |
| Album, space open | Cover becomes the page header (shared bounds), `photo` [P] | |
| Memories | Lane card grows into the player; photos drift slowly and cross-fade; progress bars fill; tap advances, hold pauses, swipe changes memory, drag down shrinks back into its card [P] | Tick on tap |
| Map | The map owns its motion; its sheet is 1:1 | |
| Cleanup deck | 1:1 with rotation, thresholds 28% / 16% / 800 dp/s, throw speed follows the finger, undo reverses [E] | Threshold, commit, finish |
| Widget → app | Viewer settles 90→100%; back goes to the grid [P] | |
| Sync line | Fades in after 400 ms, never moves content. No pull-to-refresh except where Flutter has it | |
| Empty, error | Fade and 8 px rise once; no looping art | Reject, only for a user's action |
| Press | Tiles 95%, cards 96%, controls 86 to 88%; 70 ms delay inside scrollers [E] | |

No sounds. No motion loops while idle except Spatial Scene and the memory player.

### 6.4 Gestures

- Track the finger 1:1 from the first slop crossing, without a jump. On release, project the speed; commit on distance **or** speed. Thresholds in dp, not px.
- A second touch catches any flight. A cancelled gesture always settles.
- Pinch settles at most one level away. Grid ends keep Android's stretch; other edges rubber-band.
- Predictive back follows the platform curve and never swallows cancellation.
- Compose shared elements do not work with a `View`, so every entry point implements one "source rect" interface for the viewer. Shared bounds only between Compose screens.

### 6.5 Haptics

One `Haptics` class with named effects mapped to platform action constants and fallbacks (Tick, fast Tick, Drag start, Threshold on/off, Toggle on/off, Confirm, Reject, Long press, End). Obeys the system setting and the app's own switch (default on, as today). Never while scrolling, on entrances, for background success, or twice per crossing.

### 6.6 Reduced motion and accessibility

- Android's "Remove animations" sets the scale to 0, which in Compose also removes fades. One `MotionPolicy` decides: movement ends at once, `quick` fades stay (D12). Finger tracking always stays.
- The prototype's hand-written clocks ignore the setting; the port uses the policy.
- Nothing is told by motion alone. Focus returns to the tile after closing. Undo time follows the accessibility timeout. Nothing flashes more than three times a second.

### 6.7 Performance rules for motion

- Animate translate, scale, rotate, alpha, clip and Canvas drawing, read in the draw phase. Never layout sizes, recomposition, allocation, new bitmaps or blur per frame. Exceptions (dock fold, chip widths, shared bounds) are measured.
- Nothing decodes or uploads to the GPU during a flight. A flight starts only when its target or placeholder is ready.
- Covered layers are not drawn. Titles change at most eight times a second. Blur is off by default: it needs API 31 and an offscreen buffer (D10).
- Budgets and scenes: section 9.

### 6.8 What not to do

Blur as filler, visible loading blocks, size changes, many loading steps, pinch driving the view picker (owner, report section 2); show/hide where one spring can do it (owner, dock); a gap opening for a grown card (rejected on web). Not attributed to the owner: spinners, a grid switching on all at once, wobble loops, bursts on every tap.

### 6.9 Prototype defects to fix while porting

Speed lost on viewer dismiss, recoil and details; zoom hard-clamped and pan without fling; scrubber jumps up to 40 dp when grabbed off-center; after rotation, closing can fly to a stale rectangle; closing cannot be interrupted; back preview is linear and swallows cancellation; dock threshold differs from the settled 24/30.

### 6.10 How a slice proves it

1. Its catalogue rows are listed and implemented.
2. Recordings at full and quarter speed, interrupted, and reduced, on phone and tablet. **The owner approves the feel on a device.**
3. Paused-clock tests: mid and end frames, interruption keeps value and speed, reduced variant, haptic once, cancel restores.
4. Benchmarks before and after.
5. Rotation mid-flight, right-to-left, 200% font, source scrolled away or deleted, Android 11 and 14.

## 7. Parity

**Target:** the Flutter app as it runs on Android after v4.0 lands, re-diffed at Milestone 3. "New entry" marks screens Flutter has but nothing opens. A slice also owns its rows in appendices A (behaviours), B (actions per surface) and C (settings).

| Area | Features | Slice |
| --- | --- | --- |
| Connect | Discovery, password, OAuth (button text, password login off, login disabled), custom headers, mTLS, forced password change, version warning, demo button, settings and logs before sign-in | 5 |
| Connect | Endpoint switching by network, location disclosure | 29 |
| Shell | Dock, rail, tabs, read-only mode, account sheet: settings, avatar change, quota, server info and update notice, free up space, logs, links, sign-out confirmation | 12 |
| Sync | All streams, websocket, reset, prune, server config and synced preferences, startup-failure screen | 6 |
| Backup | Device index, hashing, album include and exclude | 7 |
| Backup | Upload, check, stacking edits, manual upload, unsupported types | 8 |
| Backup | Triggers, charging, unmetered rules, delay | 9 |
| Backup | Status, badge, remainder, failures, options, permission and battery hints | 10 |
| Backup | Device albums to server albums, Organize now | 32 |
| Backup | Device trash mirroring (both ways), free up space (**code complete 2026-12-06**; the feel on the owner's phone is open) | 33 |
| Timeline | Own, partner, space and device photos, stacks, hides, badges, empty states, sync line, rotation | 13 |
| Timeline | Years, Months, All, scrubber, library view Both/Personal/Spaces | 14 |
| Viewer | Photo, video, motion, GIF, zoom, preload, **stack strip**, tap to navigate, basic details, HDR, predictive back, data saver video, filmstrip (new) | 15 |
| Actions | Select, drag select, **select a section from its heading**, share, download and its page, favorite, archive, trash, restore, delete (three ways), upload, **stack and unstack**, undo, profile picture, open in browser | 16 |
| Albums | List (search, filter, six sorts, grid/list, swipe delete), create, edit with date, options, users, leave, display order, cover, add-photos picker, pending uploads, slideshow and activity buttons when those exist | 17 |
| Spaces | List, create, edit, page (also offline), members, roles, add and remove, hide from timeline, delete; view in timeline | 18 |
| Spaces | Space albums, folders, link (also from an album), unlink, hide, space album page | 19 |
| Library | New page; favorites, archive, trash (retention banner, empty, restore all), on this device (device albums); new entries: videos, recently added, recently taken | 20 |
| Search | Search mode, chips, sheets, suggestions, smart search, similar photos, tag searches; scopes whose page exists, later slices add theirs | 21 |
| People | Page, person, space person, space people, name, birthday, pets filter, sort, favorites first | 22 |
| Details | Description, date, rating, tags, owner, appears in, people strip, OCR, troubleshoot; **date and tags also from a selection** | 23 |
| Places | Places, place page, map and its settings, location picker, edit location **from viewer and selection** | 24 |
| Memories | Lane at the top of Photos, player (auto-advance, tap forward and back, hold to pause, swipe between memories), epilogue, list with saved filter. Built in stage 2, part of Milestone 1 | 25 |
| Sharing | Shared links: list, create (viewer, selection, album, space-authorised), edit | 26 |
| Sharing | Partners | 27 |
| Sharing | Activity | 28 |
| Privacy | Locked folder: PIN, biometric, re-lock; lock and unlock from viewer and selection | 30 |
| Android | Share to, open with, deep links | 31 |
| Settings | Remaining sections (appendix C), language picker, logs, sync status, What's new (page and one-time dialog) | 29 |
| Edit | Crop, rotate, flip | 34 |
| Android | Widgets: random, memories, configuration | 35 |
| Extras | Folders view | 36 |
| Extras | Slideshow; cast, also while browsing | 37 |
| Extras | Spatial Scene, video person moments | 38 |
| Cleanup | Overview, rewind, queues, series, year, day photos | 39 |

**Deliberate changes** (ledger status `changed`): the People shelf includes space people; landscape keeps grouping and display options (today the rail has neither); adding photos to a space uploads device-only ones (today they are dropped silently); the space page opens offline (today an error); widgets send custom headers (today they do not); the camera folder always shows (D14); a sync reset keeps the timeline visible; device-album links survive a sync reset; incomplete streams are not success; the folders view keeps its order and shows what it last loaded offline (today the order starts at A to Z each time, and offline is an error); Cleanup stays in Library offline once the account had it and says it needs the server (today the entry vanishes), and its trash confirmation and finish screen say the photos on this phone stay; "Show that day" waits for search (slice 21).

**Not carried:** passkeys; iCloud features; the unreachable media summary pages; upstream's demo-login gesture; the unused `LocalFilesManagerPlugin`.

**Device deletion (16d), turned on by the owner on 2026-12-06, ahead of slice 11 and unlike iOS, where it stays off.** One constant, `DeviceDeletionSwitch.isOn` (`core/api`), now true in every build; with it false the app behaves as before: the server's trash only, the confirmation saying the device copy stays, and no Delete for photos only on this phone. With it on, Delete is three-way as in Flutter: photos only on this phone, or someone else's, go from the phone alone; the viewer's own go to the server's trash and their copies to the phone's trash, Android's prompt first, and declining it cancels the server half; a selection whose owned photos are all trashed or locked deletes for good, the copies too. "Delete from device" (remove device copy) deletes only copies whose bytes, read and hashed again just before, the server says it has now, untrashed and the user's own (`CheckedDeletion`, the 33.4 check); a copy changed between the check and the prompt stays and is said to. Locking checks the copies before the photos leave the timeline. Every deletion goes through `MediaStoreDeleter` (`app/platform`), the one file that calls the media store's delete and trash requests, and `DeviceDeletionRuleTest` holds that nothing reaches them around it.

**Deleted on the server, still on this phone** (owner, 2026-12-06, as on iOS). A photo deleted on the web stayed on the phone and, once deleted there for good, was uploaded again. Backup shows a card (never a popup, never the account picture's mark) counting the photos deleted on the server, in its trash or for good, that are still on this phone, with Delete from device, Keep on device and View all; the page lists them with their pictures, all chosen at first. Offered only for files of the backed-up albums whose exact bytes one of the user's own assets had: a partner's or a library's deletion, a sync reset, a locked photo, or bytes the server still has in any untrashed form do not count. Deletions for good are recorded as they sync (`AssetDeleteV1`) or as this app deletes for good (`remote_asset_gone`, core schema 8), and only where a file of the phone has the bytes. Delete reads each photo again just before Android's prompt, once for all: it must still be the bytes the server had, and the same file; what fails stays and is said to. Keep leaves the photo out as kept off the server (owner, 2026-12-06: before, Keep wrote a failure that never happened, so a kept photo showed under Left out as one "this phone could not read"). The journal records it on the attempt (`kept_off`, journal schema 5) with no failure; once the server deleted it for good it is in its own group, Kept off the server, whose Upload again uploads it once. One kept while still in the server's trash stays counted there, as before, and moves to Kept off the server when deleted for good; iOS shows it under Kept off the server at once. Kept on Android per file version like Leave out, where iOS keeps the device file whatever its version: an edit of a kept photo is a photo like any other. Left out shows a reason only where something failed or the file cannot be read; a photo left out without a try shows none. Schema 5 clears the version 4 placeholder failure (`'Unreadable'`, never tried) from such rows; keeps written by version 4 cannot be told from a leave-out and stay in Left out, now without a reason. While unanswered, those deleted for good are not uploaded again and count in no group but the card. This path is the one exception to the switch: while it is off, the deleter takes these photos only with a `DeletedOnServerAllowance`, which `DeletedOnServerCopies` alone makes after its checks, held by the same rule test.

**Free up space and device trash mirroring (33), built ahead of slice 11 by the owner's decision of 2026-12-06**, like 16d, and through the same seams: `DeviceDeletionSwitch`, the live check of `CheckedDeletion` and `MediaStoreDeleter` alone. *Free up space* is in the account sheet, as in Flutter, while the switch is on, someone is signed in and the app is not read-only. Presets of 30, 60 and 90 days and 1, 2 and 3 years or a date of the calendar (none chosen at first, appendix C); favorites stay on either side; a type and albums can be kept, those of messaging apps on first use, by a whole word of their name (Flutter matches the letters anywhere, so "Online" counted as LINE). A file may go when the user's own photo with its bytes is out of the server's trash, out of the locked folder and of no library (Flutter does not leave out the last two); files the rules let go but the server lacks are counted and stay. The size is the file's on this phone, not the server's. A preview shows every photo, as a plain grid without day headings. Delete from device asks once in the app, then reads each file again and asks the server again (`CheckedDeletion`), and Android 2,000 at a time; a declined question stops, and the rest stays. The result says how many went to the phone's trash, the space they take, what stayed and that emptying the phone's trash frees it. The screen stays on while the page is shown. *Device trash mirroring* is a switch in Advanced, off, shown from Android 12. Turned on, it opens Android's page for media management access (`MANAGE_MEDIA`, declared for it alone); without that access nothing moves and the setting says so. When the user's own photo goes to the server's trash, its copies in the backed-up albums go to the phone's trash; when it comes out, they come back (`createTrashRequest(…, false)`), unless it came out into the locked folder. A partner's or a library's trash never counts. Unlike Flutter, the phone's trash is not read and hashed: the app remembers what it moved (`device_trash_mirror`, core schema 9) and brings back only that; each file is read again before it goes and must still be the bytes the server trashed. What to move is derived from the database each time, on its changes, on every return to the app and when the setting changes; Android takes the requests only from a screen, so with work and no screen it waits for the app to be open. `DeviceDeletionRuleTest` covers the restorer and the mirror.

**Privacy rule from day one:** locked photos are never **displayed** before slice 30, with a test over every display query. They still take part in matching: the timeline hides a device copy, and backup counts it as present, because a locked, archived or trashed server row has that checksum. Filtering them there would show the device copy of a locked photo.

**Text in photos (the OCR overlay)** shows only what the server read (owner's decision, 2026-12-10): the visible rows of `asset_ocr` as sync stores them, so it works offline, and never a locked photo's. As in Flutter (`ocr_overlay.widget.dart`), a photo of the server's with text has a text button beside Spatial Scene (upstream's `show_text_recognition` / `hide_text_recognition`); it dims the photo but for each box, outlines the boxes, follows zoom and pan, and a tapped box shows its words turned with it; another photo turns it off. Photos only on this phone have no text until a reader on the phone is decided (ML Kit's on-device text recognition, bundled in the app rather than through Play services). The chosen words can be selected and copied, as Flutter's `SelectableText` can. Android adds a TalkBack node per box that reads its words and chooses it (Flutter's boxes say nothing), and while the text is shown a tap chooses or lets go of a box and never shows or hides the bars.

## 8. Tests: carrying the suite over

On `main`: 372 test files, about 3,170 cases (v4.0 has slightly more). Dart cannot run Kotlin, so each file takes one of four routes. The shares are estimates from sampling every directory and classifying files by what they use.

| Route | Share | How |
| --- | --- | --- |
| **Shared fixtures** | up to ~38% | Inputs and results are **exported** to JSON by Dart, checked by Dart, and run by Kotlin. Used for sync, timeline rules, search and pure logic, where drift would hurt. Elsewhere a database test is ported by hand when that is cheaper |
| **HTTP contracts** | ~6% | 628 recorded search and cleanup files already work this way, checked against a real server, with older-server and stock answers. Add sync, upload, albums, spaces |
| **Ported by hand** | ~50% or more | Service rules and screens; screen tests check behaviour, layout-only ones are replaced |
| **Not applicable** | ~4% | Flutter, Drift or iOS internals |

- **Parity ledger** (`gallery-android/parity/`): one row per Dart **file** (hash, slice, status); one row per **case** for backup, sync, timeline rules, permissions and actions. A new or changed Dart file becomes `todo` automatically and does not fail the Dart PR. A slice cannot close with a `todo`, and Milestone 3 needs none. `changed` and `na` need a reason.
- **Action matrix** (appendix B) is exported from Dart first as an enumerated fixture, because almost no Flutter test covers the sheets.
- Exporters live in `mobile/test/gallery/native_fixtures/`, so upstream's Dart tests are not edited.
- The sync recovery and teardown tests in `mobile/integration_test/` become process-death tests in 6 and 9.
- Existing Kotlin gets tests before it moves.
- **Cross-app check:** the same recorded stream into both apps, canonical exports equal.
- Every screen slice runs with "Don't keep activities", killed in the background, and resized while open. Managed emulators on API 30, 34, 36 and 37; screenshot tests for states.
- Backup and sync guards are mutation-checked once.

## 9. Performance gate

**Devices:** Samsung A52, Redmi Pad 2 Pro; a 4 GB phone to be added (D8). 200,000 photos, two passes.

| Measure | Budget |
| --- | --- |
| Largest gap, grid scenes | 50 ms |
| Largest gap, transitions and viewer | 33 ms |
| Frames over 33 ms, grid and transitions | under 1% |
| Main-thread stalls | 0 |
| Allocations in our drawing code | 0 per frame |
| Peak memory in front | 600 MB phone, 800 MB tablet |
| Memory while uploading in the background | 200 MB; also under the Android 17 memory limiter. Slice 9, 25 photos of 6 MB, app hidden, PSS, debug build: phone (A52, Android 14) 142 MB, emulators 94 MB (36) and 66 MB (30) |
| Index: full build at 200,000, incremental patch | 400 ms off the main thread, 16 ms. Confirmed on the A52 in slice 6a (380 and 5 ms) |
| Years and Months | no worse than `6-months-density`, then improve. Slice 14: cards are layers at known places; no frame over 33 ms in their flings, scrubs and pinches on the A52 (`6-months-density` 2 to 5%), 1 to 2% in switching (5%) |
| Cold start to first photos | from a Flutter baseline measured in slice 13; offline the same within 10% |
| A new device photo visible | 2 s |
| Grid and transitions **while** syncing, hashing and uploading | same as idle |
| Backup | time, battery and memory for 1,000 photos; scan of 50,000. Baselines in 7 to 9. Slice 7, device pending: emulator (API 36, 20,000 files) first scan 4.4 s, a new photo 90 ms, nothing changed 5 ms, 4 threads hash 480 files/s of 20 KB, Java heap 2 MB after it; JVM (50,000, without the media store) first scan 1.0 to 1.5 s, a rebuilt store 1.4 to 1.8 s, one new photo 30 to 50 ms |
| App size | recorded from slice 2 |

**The prototype today** (latest run `6-months-density`): phone peak memory 631 MB; tablet day fling gap 58 to 75 ms; tablet pinch out 1.0 to 1.5% over 33 ms; Months and Years 2 to 12% over 33 ms. These miss the budgets. The earlier `5-grid-final` run also had 2 tablet stalls and a 108 ms gap.

**New scenes:** viewer open, close, close after scrolling away; swipe; zoom; details drag; back preview and cancel; dock fold; tab cycle; drag select; remove 24 with reflow; search cycle; album open; sheet drag; deck throw; first wave; favorite burst; add-to flight; undo; upload ring and pop; shelves; memory open; widget open. Each idle and under load.

1. Slice 3 ports the harness and measures noise (ten runs of one build) on the prototype's grid; it moves to the real grid in 13.
2. Slices touching drawing, images, database, motion or background work commit before and after results from both devices. `tools/compare.py` takes the median of three and fails on a missed budget or a regression beyond the noise.
3. CI cannot host real devices, and the emulator passed the design that hung them. CI checks the results exist and pass, and runs the device-independent part.
4. Macrobenchmark and profiles for startup; JankStats local only. Injected touches skip the input pipeline, so touch latency is checked with a high-speed camera once per milestone.

## 10. Slices

The delivery order and its gates, kept here as a recorded exception to the `specs/` rule because other sections cite the numbers (as existing designs do). Step-by-step plans live outside `specs/`.

**A slice is done when:** it runs in portrait, landscape, split screen and tablet; light, dark, right-to-left; TalkBack walk-through; its states exist (empty, loading, error, permission) and it passes the offline check (4.12); its ledger rows and its rows in appendices A to C are closed; its motion is approved (6.10); its benchmarks pass; its own settings ship with it; it survives process death.

**Previews** use their own key, shared as APKs; Play internal testing from Milestone 2, with the photo, foreground-service, background-location and data-safety declarations prepared before, and the preview id registered for developer verification before 2027.

### Stage 0: groundwork

| # | Slice | Done when |
| --- | --- | --- |
| 1 | **Clickable prototype**, 1a to 1d (5.2) | Owner approves each screen and its motion; D5, D6, D9 to D12 answered; this spec updated |
| 2 | **Skeleton**: modules and graph test, `Session`, `AppError`, `Route`, CI, managed devices, StrictMode, R8, translations, RTL, API client, `ui:motion` tokens and lint, network security config | A preview installs beside Flutter; a forbidden import fails the build |
| 3 | **Benchmark** harness, noise, compare script | A deliberately slowed build fails |
| 4 | **Ledger and fixtures**, piloted on `scroll_drain` (39) and `collection_sort` (43) | Both apps run the same files in CI |

### Stage 1: backup

| # | Slice | Done when |
| --- | --- | --- |
| 5 | **Connect.** 5a session, password, transport, log export. 5b OAuth, mTLS, headers, older servers. A plain sign-in screen until P10 | Works with Gallery main, a Gallery without declared sync types, and stock Immich; sign-out and 401 rules tested |
| 6 | **Sync.** 6a database spike and schema (rows can be marked stale). 6b upstream assets and albums, ack, reset. 6c fork streams. 6d people, memories, rest, prune, websocket, config and preferences, scale, reachability | A reset never empties the visible tables; recorded streams give equal exports in both apps; conformance suite started; 100k-row test passes |
| 7 | **Device index and hashing** | Works with no server at all; a new photo is in the index within 2 s of being taken with the app open, or of returning. Tests for every rule in 4.5: version, generation, same-second edits, moves, volumes, permission lost and partial. The Flutter-database reader is built here: hashes and choices equal Flutter's on the owner's phone. Needs the Flutter database export, hidden in release builds today (`sync_status_and_actions.dart`): **one small Flutter change ships first** |
| 8 | **Upload engine.** 8a spike of transfer jobs, quotas and vendor limits (**done 2026-12-01**, phone on charger and emulators). 8b journal, plan, check, upload, fault hooks. 8c edits, stacking, manual (**8b and 8c code complete**; the comparison on the owner's phone is open) | Every row of both tables in 4.5 has a test; the plan equals Flutter's on the owner's phone or each difference is explained |
| 9 | **Background backup** (**code complete**; open: the phone on battery, a night, vendor limits, borrowed devices of D8) | Device matrix (D8): photo with app closed, reboot, doze, networks (metered, unmetered, VPN, Wi-Fi without internet), charger, app left mid-upload, long first backup; force stop and hibernation recover on next open |
| 10 | **Backup screens.** 10a status and first run (before the soak). 10b options, failures, verify, notices | Every state reachable, its sentence true |
| 11 | **Proof** (the suites and the offline day are built; **the soak is open**, `gallery-android/docs/soak.md`) | A seeded kill at every journal step plus injected faults, all pass; random runs nightly; then two weeks on the owner's phone with Flutter's backup off and Verify showing nothing missing, on a **pinned** backup build so stage 2 can continue. A behaviour change in sync, device index or upload restarts the two weeks |

**No release build deletes a device file before slice 11 passes**: the device part of 30 waits for it. 16d and 33 do not any more: the owner turned 16d on ahead of slice 11 on 2026-12-06 and had 33 built the same day (section 7); every deletion of both goes through `DeviceDeletionSwitch`, the live checks and `MediaStoreDeleter`. A matched photo is re-hashed and checked live before its device copy goes.

### Stage 2: daily driver

| # | Slice | Contains |
| --- | --- | --- |
| 12 | **Shell** | Dock (five tabs on tablets), rail for phone landscape, headers, back, account sheet, read-only mode, theme and haptics settings. Search button hidden until 21 |
| 13 | **Timeline: All.** 13a source, snapshots, incremental updates. 13b grid and accessibility. 13c space rules, stacks, hides, badges. 13d disk cache, pages at large levels, performance closure | Photos taken offline appear and merge (4.12). Also measured on a real large library |
| 14 | **Years, Months, scrubber, library view** | Density persists, seeded from tiles per row |
| 15 | **Viewer** | With stack strip |
| 16 | **Actions.** 16a selection, eligibility, mutations, undo. 16b favorite, archive, trash, restore, stack. 16c share, download, tasks. 16d device delete (on since 2026-12-06, section 7) | Appendix B is enforced as a fixture and extended by every later slice |
| 17 | **Albums** | |
| 18 | **Spaces.** 18a list and page. 18b create, edit, members, roles. 18c add, remove, hide | Space people come with 22 |
| 19 | **Space albums and folders** | |
| 20 | **Library** | The new page; sections for later slices hidden |
| 25 | **Memories** | Lane on Photos and the player, moved here from stage 3 by the owner. Follows 15 |

**Milestone 1: the owner uses it every day**, after the offline day passes.

### Stage 3: find and share

| # | Slice | # | Slice |
| --- | --- | --- | --- |
| 21 | **Search.** 21a source, results, filters. 21b sheets, remaining scopes (552 contracts) | 27 | **Partners** |
| 22 | **People** and space people | 28 | **Activity** |
| 23 | **Details and edits** | 29 | **Settings.** 29a remaining sections, languages, logs, sync status, What's new. 29b endpoint switching |
| 24 | **Places and map** | 30 | **Locked folder** |
| | | 31 | **Share to, open with, deep links** |
| 26 | **Shared links** | | |

**Milestone 2: public preview.**

### Stage 4: depth

| # | Slice | # | Slice |
| --- | --- | --- | --- |
| 32 | **Device albums to server albums** | 36 | **Folders view** |
| 33 | **Free up space, device trash mirroring** (code complete 2026-12-06, ahead of 11 by the owner's decision) | 37 | **Slideshow, cast** |
| 34 | **Editor** | 38 | **Spatial Scene, video person moments** |
| 35 | **Widgets** | 39 | **Cleanup**: overview and rewind; queues and bursts; year (76 contracts) |

**Milestone 3: parity.** No `todo` in the ledger, parity re-diffed against Flutter. A long period of testing beside the Flutter app follows. Replacing it is a separate spec.

Order within stages 3 and 4 is free, except: 23 after 22; 23's location parts after 24; 31 after 22, 25, 28; 30's device deletion after 11 (33 was built before it, owner, 2026-12-06); search scopes follow their pages.

## 11. Risks

| Risk | Answer |
| --- | --- |
| Two mobile codebases: fork features built twice while iOS is Flutter | Accepted. Fixtures and contracts are shared; one core for both later would end the double logic |
| The target moves | Ledger rows appear automatically; re-diff at Milestone 3 |
| Vendor and system limits on background work | Promises limited to what is possible (4.5), device matrix, honest status |
| Custom grid lags on accessibility or form factors | In 13b and the definition of done |
| The port boundary becomes ceremony | Six small ports, `core:rest` outside them, no mirrored types |
| Motion ambition breaks the frame budget | Every motion row has a scene and a budget; the motion changes, not the budget |
| Evidence is 966 demo photos repeated | Slice 13 measures a real library |

## 12. Decisions needed

| # | Question | Recommendation |
| --- | --- | --- |
| D1 | Core | **Decided 2026-12-01:** our own Kotlin core, replaceable |
| D2 | Replace the Flutter app in place? (3.2) | **Decided 2026-12-01:** only after long testing, not in this spec |
| D3 | Oldest Android version? (3.3) | **Decided:** Android 11 |
| D4 | Stale-backup notices, removed from Flutter by #892? (4.5) | **Decided:** yes |
| D5 | Library direction? (5.3) | **Decided 2026-12-01:** A with C's pinned row |
| D6 | Open timeline questions (5.1). Headings, Group by and zooming are decided | In the prototype |
| D7 | Build slices 2 to 9 while the prototype is reviewed? | **Decided:** yes |
| D8 | Test devices? Slice 9 wants Samsung, Xiaomi and Pixel over Android 11, 14, 16, and a 4 GB phone | **Decided:** start with A52 and Redmi, emulators marked as such; borrow the rest before slice 9 closes, because it unlocks device deletion |
| D9 | How a photo opens and closes | **Decided 2026-12-01:** as energetic as the current app (`flight`, 6.2). "Even jumpier" can be compared in the prototype. **Changed 2026-12-05:** opening lands without overshoot (`landing`): the bounce read as a flicker |
| D10 | Dock: tinted, or blurred glass on Android 12+? | Tinted unless blur passes the benchmark |
| D11 | Viewer back: pulled towards its tile (prototype) or the platform's 90% preview? | Towards the tile, with the platform's curve |
| D12 | Reduced motion: keep short fades, or nothing at all? | Keep short fades |
| D13 | Queue edits made offline? | **Decided 2026-12-01:** no, because favorite, archive and add to album can all conflict (4.12) |
| D14 | Show the camera folder in the timeline even when it is not selected for backup? (4.12) | **Decided 2026-12-01:** yes |

## 13. Left to the builder

Dependency injection, navigation and image library internals; module and package names ; concurrency, backoff and cache sizes; Room or SQLDelight by the spike; exact port signatures within 4.1, 4.2 and 4.10; contract layout (follow `mobile/test/fixtures/search_contract/README.md`).

## Appendix A: behaviours that are easy to lose

File names are under `mobile/lib/` (or `mobile/android/`); find them with `git ls-files`. R = rolling v4.0.

| Slice | Behaviour | Where today |
| --- | --- | --- |
| 2 | Cleartext and user certificates allowed; no Android backup | `network_security_config.xml` |
| 5 | Settings and logs reachable before sign-in | `login_form.dart` |
| 5 | Forced password change: non-admins, password login; ends at login | `change_password_form.dart` |
| 5 | A late 401 for an old token never ends a newer session | `auth_guard.dart` |
| 5 | Validating another server never repoints the live client | `api.service.dart` |
| 6 | Resume waits, cancels stale syncs, then syncs | `app_life_cycle.provider.dart` |
| 6 | Favorites come from the per-viewer stream, for any asset the viewer sees | `gallery_sync_stream.repository.dart` |
| 6 | Ratings, tags, memories, minimum faces follow synced preferences | `user_metadata.model.dart` |
| 6 | Config events refresh features; upload-ready is batched | `websocket.provider.dart` |
| 6 | Startup failure offers copy, share logs, clear data | `splash_screen.page.dart` |
| 7 | Sync and hashing run with backup off | `background_worker.service.dart` |
| 8 | Device favorite, original name, extension fallback, dates without EXIF | `foreground_upload.service.dart` |
| 8 | No type list means accept all; a changed list clears flags | R `server_info.service.dart` |
| 12 | Re-tapping Photos scrolls to top; back on another tab returns to Photos | `gallery_bottom_nav.widget.dart`, `gallery_tab_shell.page.dart` |
| 12 | Dock hides in selection and with the keyboard; swapping Spaces and Albums keeps the slot | same |
| 12 | Long-press avatar toggles read-only, tap changes it; read-only disables tabs, search, actions, selection | `app_bar_profile_info.dart`, `readonly_mode.provider.dart` |
| 13 | Main timeline uses the fork queries; upstream's drops space photos | `shared_space_timeline.repository.dart` |
| 13 | Partner photos are never filtered by my space hides | same |
| 13 | Own stacks collapse in albums, other people's do not | `album_stack_collapse.dart` |
| 13 | Space badge color only for exactly one space; counts all three paths; can be hidden | `space_badge.provider.dart` |
| 13 | A running or failed manual upload shows on its tile | `thumbnail_tile.widget.dart` |
| 13 | Prefer remote overrides the device copy | `image_provider.dart` |
| 14 | Library view shows only with a space on the timeline, is remembered, not applied to text search | `library_view.provider.dart`, `search_scope.dart` |
| 14 | Grouping is shared only on Photos; other pages keep their own | `main_timeline.page.dart` |
| 15 | Videos open with controls hidden; zoom hides controls and restores them | `asset_viewer.page.dart` |
| 15 | The page changes at scroll end, so a video plays on while dragging | same |
| 15 | The viewer follows its photo when the list changes and closes when it empties | same |
| 16 | Favorite uses `PUT /assets/favorites`, not the owner update | `favorite.action.dart` |
| 16 | Delete is three-way; a selection whose owned photos are all trashed or locked deletes for good; declining the device prompt cancels the server trash | `delete.action.dart` |
| 16 | Undo for archive, trash, restore, unlock; not favorite or delete | `presentation/actions/` |
| 16 | Share: long-press asks quality; cancellable; leftovers deleted at start | `share.action.dart`, R |
| 16 | Downloads go to `DCIM/Immich`, are hashed at once and not backed up again | `download.service.dart`, `download.action.dart` |
| 16 | Mixed selections favorite, archive, lock or stack only what is not yet so | `presentation/actions/` |
| 17 | Removing from an album triggers a sync | `space_sync_remote_album.service.dart` |
| 17 | Pickers hide albums the user cannot add to; existing photos are locked in the photo picker | `album_selector.widget.dart`, `remote_album.page.dart` |
| 18 | Space picker disabled for non-owned or locked photos and above the per-request limit; hides its own space | `selection_targets.dart` |
| 18 | Picker uploads device-only photos first; partial success keeps the rest selected | `gallery_action.notifier.dart` |
| 18 | Photos can stay in a space through linked albums or libraries; the message says so | `space_removal.dart` |
| 18 | First space load shows a sync banner, not an empty space | `sync_status_banner.dart` |
| 18 | Leaving a space closes its page without refetching | `space_members.page.dart` |
| 18 | Editors managing members is opt-in by the owner; unknown means off | `space_member_permissions.dart` |
| 18 | Viewers get no long-press menu on a space card | `spaces.page.dart` |
| 18 | Server lists are not reactive; tapping a tab refreshes them | `gallery_bottom_nav.widget.dart` |
| 18 | View in timeline: pop, leave search, set the target last; reversed for spaces | `view_in_timeline_action.dart` |
| 19 | The space album page opens itself for nested folders | `space_albums_duplicate_guard.dart` |
| 21 | Search rows are incomplete; the viewer fetches the asset | `search_timeline.dart` |
| 21 | Sections hidden or collapsed, sorts and people type persist; a screen's own filter is not a removable chip | `search_filter_prefs.dart` |
| 21 | Similar photos and tag chips open Photos search from anywhere | `similar_photos.action.dart`, `open_tag_filter.dart` |
| 22 | Space people edits and thumbnails use separate endpoints | `people.service.dart`, `person_thumbnail_url.dart` |
| 23 | Tag action needs tags enabled; others' tags are read-only; long-press copies a value | `tag.action.dart`, `sheet_tile.widget.dart` |
| 16 | Open in browser maps the timeline to its web path | `open_in_browser.action.dart` |
| 24 | `geo:` links are built by hand for some map apps; the map does not reload under an open viewer | `geo_uri.dart`, `map.widget.dart` |
| 25 | `GET /memories?for=` takes a plain date; without it the whole retention window returns | `CLAUDE.md`, Mobile |
| 25 | Memory playback ignores the autoplay setting; the lane leaves no gap when empty | `video_viewer.widget.dart`, `memory_lane.widget.dart` |
| 25 | View in timeline from a space-only memory photo opens that space | `memory_bottom_info.widget.dart` |
| 26 | Links use the external domain when set | `shared_link_item.dart` |
| 29 | Endpoint switching needs the accepted disclosure and also runs in background | `auth.service.dart` |
| 30 | Locked folder re-locks on background and on leaving | `locked_folder.page.dart` |
| 31 | Opened files: temporary copy, deferred until sign-in | `view_intent_handler_android.dart` |
| 31 | Schemes `immich://`, `noodle-gallery://`: memory, asset, album, space, people, activity. Accept both web hosts (branding registers one, code tests the other) | `deep_link.service.dart`, `apply-branding.sh` |
| 31 | Locked assets never open by link; trashed ones open as trash | R `deep_link.service.dart` |
| 32 | Linked albums update every 10 background uploads; a deleted one unlinks | `background_worker.service.dart` |
| 33 | Mirroring is opt-in, API 31+, backup albums only, also restores, stops without permission, and waits for the app to be open when a prompt is needed | `sync_stream.service.dart` |
| 33 | Free up space: date presets, favorites on either side kept, kept albums and types, messaging albums kept on first use, preview, server-trashed excluded; at most 2,000 per system request | `cleanup.service.dart` |
| 35 | Random: album, favorites or all; empty album falls back; own settings; refresh every 20 min; image byte budget | `widget/` |
| 36 | Folders: sort toggle, no selection | `folder.page.dart` |
| 37 | Cast icon on every main bar while casting; a device-only photo stops casting with a message | `immich_sliver_app_bar.dart`, `asset_viewer.page.dart` |
| 39 | A throw never uncovers a blank card and never waits for a decode; back asks apply, discard, keep going | cleanup design, `cleanup_deck.dart` |

| 5 | Log screen: list, detail with copy, clear all | `app_log*.page.dart` |
| 6 | Album, stack, delete, trash, restore, hidden and update socket events each start a sync | `websocket.provider.dart` |
| 6 | Data the app cannot read is held back: it never completes a sync for backup, and never sweeps rows | found by the iOS session |
| 10 | Album choice: select all, deselect all, removable chips, view an album's photos. Changing albums restarts hashing and a running backup | `backup_album_selection.page.dart` |
| 10 | Preparing and ready counts; remainder rows with album, date and checksum; upload speed; screen stays on here and in Free up space | `backup.page.dart`, `free_up_space_settings.dart` |
| 10, 16 | Grouped upload and per-file download notifications | iOS audit |
| 12 | Server-out-of-date notice for admins only; features a server lacks are hidden and never requested; two-pane settings on tablets; cleanup row with a live subtitle; partner rows in Library (as the spec has them in the quiet group) | iOS audit, `settings.page.dart` |
| 15 | Motion-photo button in the viewer's top bar; edit only for still images | `motion_photo_action_button.widget.dart`, `edit_asset.action.dart` |
| 17, 18, 39 | Pull to refresh on Albums, Spaces and Cleanup | `album.page.dart`, `spaces.page.dart`, `cleanup_overview.page.dart` |
| 17 | Pending-uploads sheet in an album | iOS audit |
| 18 | Space card: new-photos dot, "Anna added 12 new", member avatars; albums shelf on the space page | iOS audit |
| 18 | Two owner settings for editors (add members, change roles), each server default, on or off | `space_member_permissions.dart` |
| 21 | Recently updated people and A-Z in the People sheet; `@` and `#` in the field | iOS audit |
| 23 | Create a tag in the tag picker; age when taken in the people strip | iOS audit, not checked here |
| 37 | Slideshow: slow zoom and pause | iOS audit |

Rows marked "iOS audit" come from the iOS session's reading of `main` (section 10 of `2026-12-01-native-ios-app-design.md` on `feat/native-ios`); about a dozen were checked here and held.

Backup failures already fixed once in Flutter, each a regression test in 7 to 9: re-uploading what the server has (immich-31941), stacking an upload with itself (immich-31851), no retry on reconnect (immich-30909), previous-checksum timing (immich-31577, immich-31082), wrong dates without EXIF (immich-29193), sync frozen after resume (immich-28082), counters below zero (immich-26215), trashing after a cancelled prompt (immich-32522), a partner's checksum taken for one's own (immich-29973), server address in logs (immich-32550), a moved photo deleted by the album sweep.

## Appendix B: actions per surface (timeline selection)

S share, L link, D download, X trash/delete, F favorite, A archive, T tag, E date and location, K lock, G stack, C remove device copy, U upload, P add-to picker. Exported from Dart as a fixture in slice 16a, which corrects this table where it differs.

| Surface | Offers |
| --- | --- |
| Photos, person, place, map | S L D X F A T E K G C U P; Photos adds remove from spaces |
| Favorites | S L F A D X E K G C P (P only with a remote photo) |
| Archive | S L A F D X E K G C P |
| Album, owner | S L A F D X E K G C P, remove, cover (one photo) |
| Album, not owner | S L D C P |
| Space | S P; with a remote photo D F; editor and owner also L and remove |
| Space album | S D P; editor and owner remove |
| Partner | S D, albums only |
| Device album | S X C U P |
| Trash | X, restore |
| Locked | S D X, unlock |

E, T, K, G and A apply only to owned photos in a mixed selection; F to any remote photo. Troubleshoot everywhere when enabled, with one photo. The selection bar (changed, owner, 2026-12-06) puts Share and the add-to picker first and its Search after them, then favorite, restore, unlock and trash: a button's place does not move with who owns the selection. The sheet keeps this table's order.

Viewer: Add, on any photo on the server, opens the add-to picker of albums and spaces the selection bar uses, and for the owner also archive and lock (`add_action_button.widget.dart`; owner, 2026-12-06); a photo only on this phone has Upload in the bar, the upload the selection bar asks for, and Delete, which deletes it from the phone after Android's prompt (as Flutter; none while `DeviceDeletionSwitch` is off); the menu has Delete from device for a photo on both; locked shows share and the menu only; trash has no upload, edit, add or stack strip; view in timeline is owner-only and not from trash, archive, locked or device albums.

## Appendix C: settings and defaults

| Section (slice) | Items (default) |
| --- | --- |
| Advanced (headers, certificate, log level 5; read-only 12; prefer remote 13; mirroring 33; rest 29) | Troubleshooting (off); mirror server deletions (off, API 31+); log level (info); prefer remote images (off); headers; certificate; read-only (off); clear image cache |
| Viewer (15, 37) | Load original (off); tap to navigate (off); autoplay (on); loop (on); original video (off); Data Saver on mobile data (on, if declared); slideshow repeat (on), 5–30 s (5), contain/cover/blurred (blurred), direction (forward) |
| Backup (9, 10, 32) | Backup (off); mobile data videos (off), photos (off); charging only (off); delay 5 s/30 s/2 min/10 min (30 s); sync albums (off), Organize now |
| Free up space (33) | Keep favorites (on); keep type (none); keep albums; cutoff (none) |
| Language (5, 29) | Device language; searchable picker |
| Networking (29) | Address; automatic switching (off); network name, local endpoint; ordered external endpoints; disclosure (not accepted) |
| Notifications (10) | Permission, system settings |
| Preferences (12, 16) | Theme (system); primary color (indigo, 10 presets); system color (off); colorful (on); Spaces in dock (on); haptics (on); share quality (original) |
| Photo grid (13, 14) | Storage indicator (on); smooth scrubbing (off); space icons (on); tiles per row 2–6 (4) and group by (day): D6 |
| Sync status (29) | Counts; sync local, sync remote, hash; clear file cache; reset database (signs out first, then clears the app's data as a start that fails offers, so it also works on a broken database) |
| What's new (29) | Page and one-time dialog, not after a fresh sign-in |
| Remembered elsewhere | Album sort and view, people sort and filter, space sorts, map options, library view, search prefs, cleanup prefs |

Sources for Android limits: [foreground service timeouts](https://developer.android.com/develop/background-work/services/fgs/timeout), [Play foreground service policy](https://support.google.com/googleplay/android-developer/answer/13392821), [user-initiated transfers](https://developer.android.com/develop/background-work/background-tasks/uidt), [job quotas](https://developer.android.com/topic/performance/power/power-details), [hibernation](https://developer.android.com/topic/performance/app-hibernation), [partial photo access](https://developer.android.com/about/versions/14/changes/partial-photo-video-access), [local network](https://developer.android.com/privacy-and-security/local-network-permission), [predictive back](https://developer.android.com/design/ui/mobile/guides/patterns/predictive-back), [haptics](https://developer.android.com/develop/ui/views/haptics/haptics-principles).
