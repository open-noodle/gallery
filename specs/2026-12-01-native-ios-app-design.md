# Native iOS app: design and slices

**Date:** 2026-12-01
**Status:** Decisions I1 to I6 taken by the owner (section 12). A builder read it cold and its questions are answered in place; the feature list was audited against the Flutter code by someone else. Build starts when the owner says so.
**Input:** [`research/2026-12-01-native-ios-prototype.md`](./research/2026-12-01-native-ios-prototype.md), prototype code in `prototypes/native-ios/`, `research/2026-12-01-native-apps-shared-findings.md` (branch `worktree-native-android-prototype`, the Android session's findings for both apps).
**Sister spec:** `2026-12-01-native-android-app-design.md`, read at `4d03c3ae07f` (branch `worktree-native-android-prototype`; the copy on `feat/native-android` is older). Called **Android** below, with its section number. Slice numbers are the same in both.
**Read against:** `main` at `e7b3b79b795`, `rebase/upstream-rolling-v4.0`, the iOS 27.2 SDK headers. Claims about today's app come from reading code, not running it. **[U]** marks what nobody has tried yet.

## 1. What we are building and why

A native iOS and iPadOS app for Gallery (SwiftUI shell, our own timeline and viewer) that ends at feature parity with the Flutter app on iOS.

| Who | Said (2026-12-01) |
| --- | --- |
| Owner | We can have it sooner than Immich ships theirs, and may switch to theirs one day |
| Owner | iOS-native shell, our own timeline, viewer and motion (approach A) |
| Owner | The prototype is a solid thing to build upon |
| Owner | One large spec that lists all features, in the Android order, so it can be implemented in one very long session. Not a copy of the Android spec, but nothing missing |
| Owner | Goal: implement all slices; one that absolutely needs the owner's input is skipped for now |
| Owner | Every decision in the prototype report's "Owner decisions" is a requirement |

Goals and anti-goals are Android section 1, with VoiceOver for TalkBack. Two are worth repeating because they decide designs here: **no photo is ever lost or silently left behind**, and **a check mark always means "backed up"**.

### Non-goals

- ~~Replacing the installed Flutter app.~~ Reversed by the owner on 2026-12-10 for the beta (3.4). The native app does not read the Flutter app's data. A tester signs in again, and backup should find what the server already has by its checksum (not yet checked against a library the Flutter app backed up). Widgets placed from the Flutter app go, because their extension IDs differ. The Flutter app's files stay in the container, unused.
- Features the Flutter app lacks on mobile: video trimming, color adjustment, person merge and hide, app lock, a Tags page, picture-in-picture. Also no AirPlay button, Siri, Shortcuts, Apple Watch, Live Activity of our own or iCloud sync of settings. What the system gives for free stays.
- Passkeys (off in Gallery's build). Android-only features: section 7.
- Several windows on iPad. One window that resizes to any size is in scope.
- Editing and searching offline; queued edits (Android D13).

### How this spec relates to Android's

| Kind of rule | Where it is |
| --- | --- |
| Features and their order | **Here, complete** (section 10). Each has a number |
| How it looks, moves and feels where the prototype has it | **The prototype's code**, with section 5's variant table. It wins over Android 5 and 6 and over this text, except for the defects listed in section 5 |
| Platform-independent rules: sync (4.4), backup (4.5, with the exceptions in our 4.5), network and secrets (4.6, with ours), offline (4.12), motion (6.1 to 6.8, and the proof in 6.10), appendix A row by row where not Android-only, with **each regression in its last paragraph a test in 7 to 9**, appendix B, appendix C | Android, at `4d03c3ae07f`, plus the device-index rules of `25728155c1d` (slice 7 branch). One source, so the apps cannot drift. They bind this app unless a line here says otherwise |
| Anything iOS decides: structure, photo library, background, system UI | Here |

If both are silent, the Flutter app's behavior is the answer. **Target:** Flutter and API as on `main` at `e7b3b79b795`, which is also where `feat/native-android` starts. When v4.0 lands, the branch takes it and the difference is closed as its own step; Milestone 3 re-diffs.

## 2. Constraints found while reading

| # | Finding | Effect |
| --- | --- | --- |
| 1 | iOS 26.1 added an extension (`com.apple.photos.background-upload`) through which **the system** uploads photo library files for an app, fetching them from iCloud when needed. Needs full library access. Jobs are limited and must be acknowledged; only headers of the answer can be read, from 26.4; iOS 27 can forbid expensive networks (SDK headers) | Could remove the largest weakness of backup on iOS |
| 1b | The form of the extension that iOS 27 replaces it with, the option against expensive networks and reading which file a job was for are **27.0 only** (SDK). One option covers photos and videos alike. Apple requires a fixed address in the extension's Info.plist (`BackgroundUploadURLBase`). It is **not enforced** on our iPad (development build, test mode): uploads to another, plain-HTTP, private address worked, also for photos taken after the app was swiped away. Whether a store build behaves the same, or Apple starts enforcing it, is unknown. The SDK shows no hook for certificate or password challenges. It says jobs are changed from the extension; whether the app may cancel one is unclear | The extension is used on 27 and later; 26.5 uses the other paths. More conditions in 4.5 |
| 2 | A job sends one file to a `URLRequest` we give it. Nothing in the headers builds a form around it, and `POST /assets` only accepts a form | Using it needs a server endpoint. Slice 9c, allowed by the owner (I3) |
| 3 | iOS 26 added `BGContinuedProcessingTask`: started by the user in front, keeps running after leaving, with progress the system shows and the user can cancel. It can be expired under load or if it seems stalled | "Back up now" and the first backup |
| 4 | Otherwise: refresh tasks of seconds, processing tasks when the system likes, and transfers handed to a background `URLSession`, which needs each body as a file on disk | 4.5 promises only this |
| 5 | Today's app hashes the current resource and uploads a file obtained another way | One reader for both here (4.5) |
| 6 | Server rows carry the photo's iCloud id, so a new phone gets hashes without reading files (`reconcileHashesFromCloudId`) | Kept, but such a hash is **inherited**. It shows as backed up, as today, because the match needs the same iCloud photo, edit time, creation date and place, to the second, which is all the other app stores. It is re-hashed when the file is local and the phone charges, counted apart by Verify, and never enough to free a device copy |
| 7 | With iCloud Photos on, deleting a photo on the device deletes it from iCloud and the person's other devices | Every device-delete text says so (16d, 33) |
| 8 | Local identifiers do not survive a move to another phone | Databases and token never leave the device in backups |
| 9 | The system ends a suspended app that holds a lock on a file in a shared container | No SQLite in the app group (4.1) |
| 10 | `AVPlayer` does not do client certificates or basic auth. Today's app runs a local proxy for both | Same (4.6) |
| 11 | The file name of a photo and "is current" of a resource are read through undocumented keys, in an app already in the store (the adjustment time is public since iOS 18) | Kept behind one type, with the public reading as fallback |
| 12 | About 4,000 lines of Swift exist under the Flutter app (scan, hashing, HTTP with client certificates, images, widgets). No tests | Reuse, tests first |
| 13 | Two apps claiming one URL scheme: iOS picks one | The preview answers only `noodle-gallery-preview://`, for widgets and tests. The real app (3.4) answers the two schemes the Flutter app registered, `noodle-gallery://` and `immich://`, and its widgets link with `noodle-gallery://`. It claims no web host: the Flutter app's `applinks:my.immich.app` is upstream's domain, whose site association names upstream's team. Sign-in uses `ASWebAuthenticationSession`, which needs no scheme registered (`app.immich` stays unregistered) |
| 14 | Rolling v4.0 handles display areas reserved by the system on new hardware (iOS 27.1, `reservedRegions`) | Layout follows the window and its reserved regions, never the device model |
| 15 | Upstream's `native/` has thumbhash, codecs and the image pipeline; no sync, database or upload | Nothing to wait for |
| 15b | Two likely Flutter bugs: an owner with one checksum as upload and as library asset counts twice; two device files with equal bytes show twice | Not copied (Android 4.2: one row) |
| 16 | Server findings in Android section 2, rows 2 to 7, 11 and 12 | Apply unchanged |

## 3. Approaches

### 3.1 Core

| Option | Trade-off |
| --- | --- |
| **A. A Swift core behind Android's six ports (chosen by the owner, I1)** | Starts now; one language; debuggable. Sync rules exist a third time (Dart, Kotlin, Swift), kept equal by the shared fixtures |
| B. Share the Kotlin core through Kotlin Multiplatform | The Kotlin core is being built right now, its database layer is AndroidX, and backup, photo library, images and network would be rewritten anyway |
| C. Wait for Immich's Rust core | Nothing to use, no date |
| D. Keep the Dart core, native screens over it | An engine in every background run, and the locks between the two that Android left behind |

If we switch to Immich's app or core later, database and sync move together; the ports are the cut.

### 3.2 User interface

**Chosen by the owner: A.** System tab bar, sheets, menus and navigation; our own grid, Years, Months, scrubber, viewer, memories and motion.

### 3.3 Oldest iOS

| Option | Trade-off |
| --- | --- |
| **A. iOS 26.5 (chosen by the owner, I2)** | One design language, the folding bar and continued tasks exist. Uploads by the system need 27 (finding 1b). An update away for every device that runs 26; devices stuck on 18 or older keep the Flutter app. The oldest simulator installed here is 26.5, so it is testable |
| B. iOS 18 | More devices; a second shell without the folding bar and glass, and no continued tasks |
| C. iOS 15, as today | Nobody left out; roughly a third design |

### 3.4 How it reaches testers

Development builds are `de.opennoodle.gallery.preview`, installed beside the Flutter app on the owner's devices.

**Owner, 2026-12-10: the beta ships in the Flutter app's own TestFlight record** (`de.opennoodle.gallery`), as its next build, not as a separate app. A tester's Flutter app is updated to the native one. One switch picks the identity: `GALLERY_IDENTITY` in `gallery-ios/Config/Signing.xcconfig`, `preview` by default, `gallery` for the real app. It sets the bundle ID and the extensions' IDs (`.widgets`, `.share`, `.upload`). It also sets the app group (Flutter's, `group.de.opennoodle.gallery.share`), the name (Noodle Gallery), the URL schemes (finding 13) and the version, which must be above the last Flutter build's (5.11.1, build 319). The version can be overridden on the command line. What this costs testers is listed under the non-goal it replaces (section 1).

### 3.5 Where the code lives

Top-level `gallery-ios/`, listed in `docs/fork/ownership.yml`, on a branch `feat/native-ios` started from `feat/native-android` (with slices 2 to 6a and 3 merged), taking 6b and 7 in as they merge; iOS slices 2 to 5 do not need them, because the fixtures and ledger are there. **First step:** merge `worktree-native-ios-prototype` (prototype, this spec, reports) and the Android spec and shared findings at `5efe0ddc550` into it. `gallery-android/` is only read: iOS-only fixtures live in `gallery-ios/fixtures/`, because a new tag or suite in the shared ones fails Android's coverage test. The prototype stays in `prototypes/native-ios/` as the reference, stays installed as `de.opennoodle.gallery.proto`, and is ported file by file, with tests.

### 3.6 Local database

Criteria as Android 3.5: the space timeline as SQL close to the original, partial indexes, `WITHOUT ROWID`, being told about every table a query reads, a 200,000-row index in budget, tests on the Mac. **A thin layer of our own, as Android built (about 400 lines), over one SQLite bundled for Mac, simulator and device.** GRDB learns of changes through SQLite's update hook, which is not called for `WITHOUT ROWID` tables (SDK header), and every link table is one; the system's SQLite differs between 26.5, 27.2 and the Mac, and query plans are pinned. `fullfsync` is on, because `synchronous=FULL` alone stays in an Apple drive's cache. Tables read come from `EXPLAIN`, a write counts if `total_changes()` moved; a test per table.

Schema from Android's slices 6a and 6b: 16-byte ids, row identity and its sequence, marks instead of emptying tables, the timeline's legs as separate queries combined in code, Drift's own query as the oracle on random worlds. Remembered before freezing it: `TileFlags` needs bits for GIF and the space badge.

**The device half is different here and is measured first in 6a.** Android has one album per file and its index relies on that. iOS has several albums per photo, and everything not excluded shows: a membership table without Recents (every photo that is not shared is in it), with "shows" and "selected" derived when read and nothing kept per account. Measured on a Mac and a simulator: `research/2026-12-01-native-ios-database-spike.md`.

## 4. Architecture

### 4.1 Modules

```
 App ── wires everything; the only target that sees implementations
  │
 Feature* ── screens and their state. See: CoreAPI, CoreREST, GalleryImages, UI*, the backup facade.
  │          Never another feature.
 UIDesign  UIMotion  UITimeline  GalleryStrings
  │
 CoreBackup  GalleryPhotos (PhotoKit)  GalleryImages
  │
 CoreAPI   six ports and value types ◄── CoreDB, CoreSync, CoreDevice
 CoreModel
 CoreHTTP  session, transport, endpoints      CoreREST  plain server features
  │
 Extensions: Widgets, Share, BackgroundUpload ── CoreModel, CoreHTTP and one small shared target only
```

- `CoreMedia` and `CoreImage` are Apple's names, hence `GalleryPhotos` and `GalleryImages`. `CoreDevice` decides what to scan, what may go and what to hash, without PhotoKit, so it runs under `swift test`; `GalleryPhotos` only reads. `CoreSync` sees HTTP and DB.
- One Swift package; `CoreModel`, `CoreAPI`, `CoreHTTP`, `CoreDB`, `CoreSync`, `CoreDevice`, `CoreREST` import neither UIKit nor Photos and run under `swift test` on the Mac. A graph test fails on any other import.
- Swift 6 language mode in the core, with strict concurrency; one actor owns writing to the database. An actor lets others in at every `await`, so a whole sync also holds a mutex: a cancelled one writes its last before the next starts. Work and its commit belong to a session. The timeline's drawing code may stay in Swift 5 mode, as in the prototype, behind the main actor.
- The **app group** holds no database. It holds the widget's credentials reference, staged share files, and for uploads a **rules file** the app writes whole and **outcome files** the extensions add, one per job. The app absorbs outcomes into its journal, and checksums into its rows, **before any sync** after start or return: a server row that arrives before the checksum makes a second row for the same photo.
- Files use "until first unlock" protection, so background runs work on a locked phone; the keychain items likewise, this device only. Databases, caches and journal are excluded from backups. Keychain items can outlive the app: an **install marker** beside the database is checked at start, and a token without it is wiped, because the server would send an empty database only changes. One database connection writes; the SQLite version is asserted, because 3.50.1 can corrupt its log with two writers.

### 4.2 Shared types

Android 4.2 applies by name: `AccountKey`, `Session`, `AssetRef`, `TimelineSource`, `Selection`, `Action` eligibility, `Policy` and `Capabilities`, `Mutation`, `ServerList`, `AppError` (with "network not verified"), `ImageRequest`, `TaskProgress`, `Route`. A device key is the local identifier; its version is adjustment time, creation date, dimensions and the current resource's name. The modification date also moves on favorites, so it only makes the photo worth a look; it never invalidates a hash (today's rule on iOS too). State restoration stands in for process death.

### 4.3 Timeline

Android 4.3 (index snapshots, never rows). The prototype's `Store` reads parallel arrays but its identity is a row number that never moves, and the timeline, viewer, scrubber and overview rely on that. **Keys replace row numbers before anything else is ported.** First, in a day: the prototype's grid on snapshots that rebuild while scrolling (insert at the top, upload merge, reset) at 200,000, with anchor, viewer and selection open. Positions are anchored to an `AssetRef`.

### 4.4 Sync

Android 4.4, all ten rules, as changed by its slice 6b (`b2402c2e81d`):

- A type or line that cannot be read is held back: not acked, no pruning, `SyncCompleteV1` not acked. **While an asset type is held the sync does not count as complete for backup, and a reset's sweep never removes rows of a type that was held** (Android confirmed both as bugs of its own, 2026-12-01).
- Space albums are requested from 5.2.0 on where declared, hidden ones from 5.6.0; Flutter's rule makes 5.1.0 to 5.2.2 answer 400 for the whole stream. Only the old test server shows this, no fixture does.
- `reset: true` while nothing of this session is stored. The sweep runs in steps.
- A sync stays with one address, and one that was asked for and failed is tried again.
- Declared sync types are remembered per account and server version, because a failed `features` call would fall back to version rules and a reset would drop fork rows.
- Payloads and socket events are decoded by hand, tolerant; only a missing id fails a line.
- The server may be silent for minutes: no read timeout (`URLSession`'s 60 s must go), a probe after 15 s of silence, runs cut at 5,000 lines or 4 MB, one run read ahead, a cut last line dropped, whole runs kept on a break. `URLSession` takes a chunked body without its end as whole, so only `SyncCompleteV1` proves a stream. An autorelease pool per line keeps a first sync's memory down; how much it needs is measured on a device. A hook before every sync absorbs the extensions' outcomes (4.1).
- **Space people** (as built 2026-12-06, against open-noodle/gallery 1379 and `specs/2026-12-04-space-people-sync-design.md`; Android's item 11). Where the server declares them in `SyncServerFacts`, the five types are requested: `SharedSpacePeopleV1`, `SharedSpaceAssetFacesV1`, `SharedSpacePersonFacesV1`, `SharedSpacePersonAliasesV1`, `SpacePersonFavoritesV1`. They are never sent by version alone. Persons, their face links, the viewer's nicknames and the two homes of an identity favorite get tables of their own (schema 7, the same as Android's, held by the shared canonical fixture). Their faces go into `asset_face`, as the viewer's own do. A stream that completes with all five requested and none of their lines held back sets `sync_state.space_people`; any other complete stream clears it, and so does a wipe. Only while it is set is a space's People list built on the phone, by the server's rules (`getPersonsBySpaceId`, `getSpacePeople`): not hidden; pets only where the space has them; a shown face, not deleted, on a photo of the space's timeline or archive that is not in the trash and is in the space by its three ways, the same predicate as the space's timeline; named (the shared name; a nickname does not count), or `assetCount >= minFaces` by the server's stored count; the shown name is the viewer's nickname, else the name; a favorite by the identity rule (the viewer's own person linked to the identity decides, else a favorite of the identity); ordered favorites first, then by trimmed name ascending with unnamed last, unnamed by `assetCount` descending, ties by id. The synced list shows at once, over the copy of the server's last answer, and the server's answer takes its place when it comes. Under the People or Pets filter the synced list stands in only when the server cannot be asked, told apart by kind. A person's own page and photos still come from the server. The nickname is the shown name in both lists. The cached server answer (`server_cache`) stays the fallback while the flag is not set. Against a server without the types nothing changes. Removal: dropping a space drops its persons, their links and the viewer's nicknames for them, and leaves the faces; `SharedSpacePersonDeleteV1` drops the person, their links and the viewer's nickname for them, since no separate deletes come with it. The reset sweep covers the new tables like the others. A face that both `AssetFacesV3` and the space stream hold is one row, written by whichever came last; it is not swept while either stream still sends it, and not while either type is held back.

The websocket lives while the app is in front. iOS adds: a photo's iCloud id metadata is a synced type (finding 6), and sign-out and 401 rules also cover the app group and the extensions' credentials.

### 4.5 Backup

Android 4.5 applies **whole**, including its "Hash and upload" list (re-read the version before sending, mismatch or 400 back to discovery with a cap, 200 and 201 both succeed, one job per version, backoff clamped, stop when the journal cannot be written, session generation on every upload, settings at once), except: `setRequireOriginal`, battery, `NetworkRequest`, the trigger table, and where it says MediaStore. There, this applies:

**Device index**

- Persistent change tokens give changes; a token that cannot be read, or anything less than full access, means a full pass. The token is stored after the rows.
- Under limited access every return to the app compares the whole visible set, and the status says "only the photos you selected". The system's picker for more photos is one tap away.
- An empty result after access was lost freezes the rows. Nothing is deleted or rehashed. A row that cannot be reached is **unavailable**: kept with its checksum, not planned, not hashed, not counted.
- Hidden photos stay out, as today. So does the recovered album. iCloud shared albums take part as today: indexed, marked as cloud, rechecked in full because change history omits them.
- Membership is many-to-many: a photo can be in several albums, unlike on Android. Include and exclude resolve per photo as today.
- An edit, or a revert, changes the current resource: new version, new hash (a revert has its own adjustment time; times are finer than a millisecond on a simulator). Everything that shows is hashed, selected albums first. The previous checksum is the one the server may hold: an edit of an edit that was never uploaded does not replace it.

**What may be freed, on iOS.** Besides Android's table: every part must be on the server. A Live Photo needs its video there with the same checksum. A photo with parts that are never uploaded (the unedited original behind an edit, the RAW beside a JPEG) is not offered by Free up space, which says how many it skipped and why. Photos only in iCloud are never offered: they take almost no space, and deleting one removes it from iCloud. An explicit delete (16d) is allowed and its text names what goes.

**Hash and upload**

- SHA-1 of the current resource, read by the same reader for hashing and sending; hashed again while sending. A mismatch stops before the last boundary.
- **iCloud-only photos.** Hashing never downloads unless the upload rules allow it, at a bounded rate and only with free space (2 GB kept). They wait as "in iCloud", with a count, and progress while fetching. Today hashing downloads them for selected albums with no network condition in the call, skips them in others, and the backup page gives them no count.
- **Live Photos:** video first, hidden, then the photo with its id, as today, as one journal entry with two phases. An edited Live Photo sends the edited pair. The video is hashed too. If the server has the photo without its video (today's app can leave it so), the photo **needs attention** and is repaired: the video is sent hidden and attached with `PUT /assets/{id}` (`livePhotoVideoId`, owner only). Today nothing is sent.
- Fields: device favorite, the original's name with the extension of the file that is sent, dates, duration, device id; cloud id, adjustment time and coordinates as metadata on the photo only.
- A staged body on disk is written, sent, and deleted; staging is capped (1 GB to start) and swept at start. One file larger than the cap is staged alone if 2 GB stay free; otherwise it is sent in front or in a continued task, and waits as "open the app to upload". An iCloud file fetched for hashing is kept for sending.
- Wi-Fi means not cellular, not expensive and not constrained. Photos and videos have their own cellular switches. iOS has no delay or charging option, as today.

**When it runs, and what we can promise**

| Trigger | Mechanism | Promise |
| --- | --- | --- |
| App open | In process | Now |
| App left while uploading | Running files finish under background time; prepared files are in a background `URLSession` | No gap for what was prepared [U: how much] |
| "Back up now", first backup | `BGContinuedProcessingTask`, submitted in front | Continues after leaving until done, cancelled or expired [U] |
| New photo, app closed | Refresh task (seconds): index, check, hand files to the session | When the system runs it: minutes to days |
| Charging, idle | Processing task | Often nightly |
| New photo, with the upload extension (9c), iOS 27 | The system wakes the extension and uploads | Without the app running, if the spike agrees [U] |
| Network or server back | The background session waits for connectivity | System decides |

Swiping the app away ends background transfers and stops refresh until it is opened again; the status says when backup last ran, and a local notification, re-armed on every success, says when backup has been stale. It needs no running app.

**The upload extension (9c).** It must handle photos the app has never seen, so it gets rules, not a list:

- The app writes a **rules file**, only after a complete sync in the session, and deletes it when backup is turned off, on sign-out, on a 401 and on a sync reset: account and session generation, server address, album choices, cellular switches, change token, versions the server already has or the app is sending. The extension asks the photo library what changed since, applies the rules, and creates jobs up to the limit.
- A local file is hashed first and sent with its checksum. A file that is only in iCloud is sent without one; the endpoint computes it, applies the same duplicate and trash rules, and answers id, checksum and status in headers. This is the one exception to "always send the checksum". Such a photo stays "uploaded, confirming" until the app has hashed it and it matches.
- A Live Photo is two jobs, video first; the photo's job is made when the video's is acknowledged.
- One network option covers everything, so the stricter switch wins: if only photos may use cellular, the extension waits for Wi-Fi and the other paths send photos.
- Off, with the reason in backup status, for: backup off, signed out, session expired, first sync not complete, iOS below 27, limited access, a plain-http server, client certificates, basic auth, a server without the endpoint. Custom headers work. Signing out disables it and cancels jobs; the server has already ended the token.
- **Two uploaders, one photo.** The app skips a version that has a job until its outcome, or a day. If the app may cancel jobs (9a), it does when it overtakes one. The server's check makes a double send harmless.

### 4.6 Network and secrets

- `URLSession`, with a client certificate from a `.p12` in the keychain, basic auth, `/.well-known/immich`. From `URLSessionManager.swift` **only the challenge code** is taken: it copies auth cookies to every known host whatever the port, keeps them in the app group, sends headers to every host and offers the certificate to whoever asks. Here one gate sets token, headers and certificate per request for one origin; no cookie storage; no other `URLSession` in the app (lint).
- `URLSession` repeats a broken GET or HEAD by itself on a new connection. A change of network or session cancels what runs, going to the background cancels plain-http GETs, and an answer from another network is not believed. The attack reached a wrong server only over plain http within 1 to 5 ms of a change; no relay is built.
- A 401 ends a session only if it is marked as the server's own (correlation id, or its known words where a proxy strips the header) and a ping answers. Answers of another host (S3) say nothing about the server. Answers have limits (1 MB sign-in, 128 MB JSON, 256 MB media). TLS 1.2 at least. Redirect questions show punycode. JSON deeper than 64 is none.
- **Verified network:** a fingerprint of gateways and subnet from the path (it has no DNS servers), without location permission; unknown means unverified; every network change makes a new session object, because the socket a request uses cannot be seen. States: "Use it on this network?", "Another server answers here", and their texts.
- Media may be redirected to S3: followed for GET only, with nothing of the session, never from https to http.
- An address typed without a scheme is tried over https, then plain http on the same host (port 80 unless one was typed), never with a user name or password in it; a server found over plain http is warned about before credentials (owner's review, 2026-12-06).
- **Plain-http servers get no background session and no upload extension**, because nothing can check the network there; the status says so and suggests https. Cleartext allowed, with a warning before credentials. Errors are not cached. Validating another server never repoints the live client.
- Background sessions always follow redirects and do not ask. So the address is resolved in front first; the token goes as a cookie bound to the host, never as a header; and a server that redirects uploads gets no background uploads, with that reason shown.
- Video goes through a resource loader or the local proxy so that certificates, basic auth and headers work.
- `x-gallery-app` on every request and socket. Generated client; unknown fields and enum values decode. What older servers answer (login, user, config, features) uses tolerant models by hand, because generated ones fail on a missing required field.
- **Sign-in rules, each a test** (the first Android version failed 18 of about 25 attacks): no redirect is followed with a body; origins (scheme, host, port) are compared, not hosts; custom headers and the certificate belong to an origin, and a server only typed in gets none; a 401 ends the session only if `GET /users/me` on this account's verified server also says 401 (the locked folder answers 401 too); plain `http` to a private address only on a network verified for this account, a new network asks once; a late `Set-Cookie` or a pending OAuth attempt never reaches the next user; sign-out survives a kill at every step; a known user at a new address is asked "Is this the same server?". Servers before immich-31276 need their web client's extra call after a password change.
- Local network permission: its own reason in backup and sign-in, rechecked before background runs.
- Android 4.6 applies otherwise: older-server gates, "this server is too old for sync" with cached browsing, features not loaded are not unsupported, https only to the same address, a valid https certificate counts as verified, punycode, device headers, a keychain failure signs out cleanly. Nothing secret in restored state or URLs.
- Token in the keychain, not per biometry. It is in the app's own group: an extension gets only what its slice hands it.
- Locked screens hide themselves in the app switcher and while inactive. iOS cannot block screenshots, so none is promised.

### 4.7 Images and video

- The prototype's tiles, `IOSurface` pages, thumbhash and small-square cache; plus an on-disk cache of small decoded thumbnails (13.8).
- Device copy preferred unless "Prefer remote images" is on; PhotoKit for device copies, never downloading from iCloud for the grid. Elsewhere an iCloud-only photo uses the server's preview or original if it has one; else it is fetched from iCloud with progress (viewer, share, profile picture), and offline it shows its thumbnail with "in iCloud".
- Formats with a fixture each: HEIC, JPEG XL, AVIF, WebP, GIF, RAW, panorama, Live Photo. What the system cannot decode falls back to the server's preview.
- HDR photos and video in the viewer; the grid stays standard range. Audio session: playback when unmuted, silent switch respected otherwise; paused when hidden; screen on while playing.
- A memory warning or going to the background releases all photo bitmaps.

### 4.8 iOS rules

- Scene lifecycle, one scene. Tabs, stacks, each timeline's anchor and density, the open photo, search and selection are restored.
- An album or a space opens at its top, at the zoom last settled on in any timeline. Where it was left is kept only with "Remember position in albums and spaces" on (the timeline settings, off by default; owner, 2026-12-06). A page that opens at a kept place puts its cover and a space's albums where that place leaves them, not at the top over the photos. "View in timeline" still opens a space at its photo.
- Back order: zoom → details → viewer → selection → search → page. The edge swipe works everywhere and can be caught.
- Every size: iPhone portrait and landscape, iPad in any window size, reserved regions, keyboard and pointer (hover, scroll wheel, arrow keys in the viewer, Escape, Cmd-A and Delete in selection).
- VoiceOver: photos with label, state and actions, headings, scrubber as an adjustable, rotor for days and months; focus returns to the tile; every gesture has another way. Dynamic Type to the largest size, Bold Text, Increase Contrast, Reduce Transparency, Switch Control, Voice Control.
- Right to left: grid, scrubber, gestures and flights mirror.
- A tab appears when its slice does. Search stays hidden until 21.
- The bar, sheets, menus, search field and swipe-back are the system's. No blur of our own over the grid.
- No third-party UI library. Allowed dependencies: a bundled SQLite and MapLibre. Socket.IO is by hand (117 lines on Android), its handshake without redirects.

### 4.9 Compatibility

Android 4.9. Flutter and native on one phone have separate sessions; both could back up, and the check prevents duplicates. The app says so.

### 4.10 Keeping the core replaceable

Android 4.10. The conformance suite is Kotlin (about 780 lines) against a scriptable server model, on slice 6b; it is ported to Swift, case by case.

### 4.11 Translations

`i18n/` plus the overlay, branded by `gallery-android/tools/brand-i18n.sh`, formatted at runtime as ICU messages. All locales; the app's own language picker and the system's per-app setting agree. Permission texts in `InfoPlist` for the same locales. New strings follow the nine-locale rule.

### 4.12 Offline

Android 4.12 in full, including the surface table, "nothing is queued" and the proof. D14 on iOS: every photo of the library shows in the timeline, selected for backup or not, except one that is in an excluded album (as today's query). iCloud shared albums show only when selected.

## 5. User interface

| Surface | Source |
| --- | --- |
| Timeline, zooming, dates, scrubber, title, Years, Months, viewer, memories, selection and its header and bar, flights, toast, Library, albums, spaces and people pages (hero header, cards, member circles, system zoom from the card), picker, Places, empty states, bar on iPhone and iPad | The prototype: `TimelineView`, `GridLayout`, `Tiles`, `Pages`, `Scrubber`, `Overview`, `Viewer`, `Memories`, `Selection`, `Model`, `Motion`, `Lists`, `LibraryTab`, `Shell`, `Fingers`, `Thumbs`. Approved by the owner on device |
| Search | What search looks like is being worked out for Android now; this app takes that result (owner, 2026-12-01; its prototype adds an aspect-ratio filter Flutter mobile lacks, for the owner to decide with it), with the system's search field and tab. What search does, with every filter and count, is `2026-10-23-mobile-search-redesign-design.md`: parity required, its look is not (owner) |
| Cleanup | `2026-10-29-mobile-library-cleanup-design.md` |
| Motion | Android 6, with the prototype's numbers in `Motion.swift` where they differ. The pull-to-close, `flight` and memory motion are the owner's approved feel |
| Dock settings | Spaces or Albums in the bar on iPhone; both on iPad |
| Sign-in, backup, creating and editing albums and spaces, members, name and birthday forms, map options, settings, shared links, editor, cleanup | **No prototype.** Built directly from system components (lists, forms, sheets), keeping today's content and order; the owner sees them at the milestones |

**Which variant of the prototype is the product**

| Panel value | Product |
| --- | --- |
| Dates | Filled grid (2), with month chips, and **year chips without gaps** at the furthest level. "Day headings" in the display menu is variant 1: headings, gaps between years, no year label. Variant 0 is dropped |
| Photo flight | Energetic (`landing` 0): 1100 / .635, kept from overshooting when it lands in a small tile |
| Years on a wide iPad | Three columns; `alwaysDays` off |
| Pinch in Months and Years | As the prototype's default (`pinchInForMore`); the owner tried it, an earlier remark on Android said the opposite, so it is on the milestone list |
| Library | A with C's pinned row (`.both`), **with** the Favorites, Videos and Recently tiles of A, without Spaces and Albums shelves on iPad |
| Panel, "hold title", fake states | Not in the product; debug builds keep a panel for states |
| Map | MapLibre everywhere, the Library shelf and Places page too |
| Tiles-per-row and smooth-scrubbing settings | Dropped: density persists, starting at the third level; the scrubber is continuous |

**Where the prototype differs from Android, it stays:** the title rolls after 0.32 s of rest, never twice within a second, every 1.4 s in a long scroll, on `gentle`. In a memory, **sideways changes the photo, up and down changes the memory**; pulling down closes from the first memory and pulling up from the epilogue; photos slide on `shot`. The scrubber keeps its own springs (they become tokens). Flights and the heart start at the tap; a refusal brings the photos back with a message, and nothing claims success before the server does. Undo puts tiles back with a fade and pop. Our own glass: scrubber, iPad grouping pill, toast, selection header and bar, page title, viewer title and buttons, memory buttons; each is measured. Bar folding, tab switching, sheets, edge stretch and album or space opening are the system's, so Android's rows for them do not apply. Android's other [P] rows are built directly and shown at the milestone.

**Numbers pinned by tests, from the sources:** densities 190, 132, 100, 60, 36, 22 pt, pages from the fourth; load gate 5 screens per second; rebase every 12,000 pt; next density prepared at rest; small squares 64 px, 64 MB; zoom fade at least 240 ms, waiting at most 0.5 s; selection long-press 0.38 s, press 0.07 s, edge scroll 110 pt at up to 1,500 pt/s; viewer closes at 12% or 900 pt/s, details at 35% or 600 pt/s on 56% of the height (a side panel in landscape), zoom to 5x, double-tap 2.5x or fill; toast 5 s with Undo, 2.5 s without; two-finger guard 0.3 s; hero 320 pt with 0.35 parallax; memory photo 5 s, video 3 to 15 s, no auto-advance under VoiceOver.

**Also from the prototype:** re-tapping Photos goes to All first, then to the top; other tabs pop to their root. The lane hides when the view is narrowed. The grouping row hides in trash, locked and selection. The display menu exists without any space, because Day headings are in it. Select all has no limit in the product (5,000 in the prototype), nor has a memory (24). A memory ticks on a tap, not when it moves on by itself.

Haptics: one class with named effects, obeying the app's switch and the system. Reduced motion: short fades, no movement (Android D12); finger tracking stays. Reduce Transparency: solid bars.

**Prototype defects to fix while porting:** VoiceOver exists only for the large levels; catching a flight, interrupting the zoom transition, pinching together, the opening wave, video, motion photos and the stack strip were never seen working; the densest iPad level shows colors for about half a second; the title for a limited or empty library; long-press on a month chip. Flights decode the whole photo on the main thread from a bundled file: visible tiles must keep a small uncropped image ready, and without one the square flies and cross-fades. `Thumbs.hold` is never set during flights. Landing in a tiny tile overshoots. Right to left: memory thirds and slides, the viewer's back button and the filmstrip. Reduced motion still scales on closing. The first-of-an-empty-collection crash.

## 6. Motion

Android 6.1 to 6.8 apply. iOS specifics: Core Animation and our stepped springs, never SwiftUI layout per frame; a spring that can be touched keeps position and speed; `CADisplayLink` asks for 120 Hz only while something moves; glass only where the system or section 5 lists it, measured. Each slice lists its catalogue rows, records them at full and quarter speed, interrupted and reduced, and the owner approves the feel on a device at the milestone. Android 6.10 applies: paused-clock tests, interruption keeps value and speed, haptic once, cancel restores, rotation in mid-flight, source gone.

## 7. What differs from Android's parity list

| Feature | On iOS |
| --- | --- |
| Delay and charging options for backup; battery-optimization hints; manage-media permission | None, as in Flutter on iOS |
| Device trash mirroring (33) | None. The rest of 33 exists |
| "Set as", view intents, Direct Share, themed icon, shortcuts, predictive back, system dynamic color | None. "Open in" for images exists (31) |
| Download folder `DCIM/Immich` | Saved to the photo library, hashed at once, not backed up again |
| **iOS only** | iCloud ids: kept locally, sent with uploads, filled in for older uploads, run by hand from Sync status; iCloud download progress and errors; shared-album notice in Free up space; limited photo access; Live Photos as pairs; photos kept as Live Photos on download; home-screen widget options (album name, full color) |
| Cast | The same protocol as today (local discovery, our own client) |

**Deliberate changes:** Android's list in section 7, where it applies, plus: iCloud-only photos have their own state and count; one reader for hashing and sending; device deletes name iCloud; the share extension uploads without opening the app: it stages the files, starts its own background session for what it prepared and leaves a request file. The app's journal takes over outcomes, failures and retries, so there is still one plan.

Privacy rule (locked photos are matched but never displayed before 30) and "trash before slice 11" (server only, the text says the device copy stays): Android section 7.

## 8. Tests

- Routes and ledger as Android section 8. `gallery-ios/parity/` has its own copy of the ledger tool and its own CSVs (Swift test names instead of Kotlin); the same JSON fixtures are replayed by Swift tests. Known limits: ids and checksums in sync fixtures are words, so they are translated to 16 bytes (as `SyncFixtureTest.Names`); expectations tagged `native-differs` and `native-undefined` exist only in Kotlin code and are ported; `ackDeletes` are Flutter's migrations and ignored; a favorite of an unsynced asset stays unstored on purpose. 21 sync scenarios, 857 action rows, 17,920 viewer combinations.
- Core: `swift test`. Screens: XCUITest on iPhone and iPad simulators, driven by the prototype's scripted driver, with screenshots for states. Photo library tests use a simulator library filled by script. The bench's photos: `prototypes/native-ios/fx/fixtures.json` and `map.json` are in git, and `gallery-ios/tools/fetch-fixtures.mjs` fetches the pictures they name from the public demo server by original file name (thumbnails as served, previews as WebP, the first seconds of each clip, the faces by person id; burst frames are crops it makes), failing with the names the demo lacks. The CI screen job runs it. The screen tests run a class per simulator on Xcode's clones (`WORKERS=4`); those clones draw the software keyboard's keys like any simulator (`KeyboardTests`, also after a hardware key and typing), and `tools/grid-tests.sh` turns the keyboard's minimizing for a hardware keyboard off on the simulator they are cloned from. A run once saw clones draw none; that did not come back with Xcode 27 on 2026-12-07, with Simulator's hardware keyboard setting on or off.
- A real server: `gallery-android/tools/testserver.sh` (current Gallery, old Gallery, stock Immich, mock OAuth) with its own set and port offset, so the Android session's servers are not hit, with seeded users, spaces and albums; end-to-end tests sign in against it, and against an older Gallery and stock Immich.
- iOS-only fixtures are in `gallery-ios/fixtures/`; every field in them has its own value, and swapping any two of a kind must fail a test. Every screen is swept in every state at 6,000 and 200,000 photos and with empty libraries, because taking the first of an empty collection was Android's known crash. An attacker reviews slice 5 **twice** (Android needed both), with `SessionManagerTest` and `SecretsStayTest` ported by name; a reviewer who has not seen the code reviews 7 to 9. The device index also runs on random sequences. Guards in backup and sync are mutation-checked once. Every upload phase has a kill test.
- **On a device only:** background runs, the upload extension, iCloud, cellular, Face ID, haptics, 120 Hz, thermal, VoiceOver by hand. Each has a row in `gallery-ios/device-checks.md` with who ran it, when and the result. A row nobody ran says so.

## 9. Performance gate

| Measure | Budget |
| --- | --- |
| Frames over 33 ms (60 Hz) or 16.7 ms (120 Hz), grid and transitions | under 1% |
| Largest gap | 33 ms |
| Main-thread stalls over 100 ms | 0 |
| Peak memory in front | 350 MB iPhone, 450 MB iPad (measured iPad grid today: 285 MB) |
| Memory while uploading in background | 120 MB |
| Extensions | Widgets 30 MB, share and upload under the system's limit, measured |
| Index: full build at 200,000, patch | 300 ms off the main thread, 16 ms [U] |
| Cold start to first photos | Flutter's baseline measured in 13; offline the same within 10% |
| A new device photo visible | 2 s |
| While syncing, hashing and uploading | Same as idle |
| Allocations per frame in our drawing | 0 |
| Years and Months | No worse than the prototype, then 120 Hz |
| 1,000 photos backed up; 50,000 scanned | Time, energy and memory recorded in 7 to 9, then a budget |
| App size | Recorded from 2 |
| Touch latency | High-speed camera once per milestone |
| When | For code a scene covers, not for every slice of a kind (Android narrowed it too); ten noise runs and a same-day control build first |
| Method | Median of three, regression beyond measured noise fails; a run on a locked or covered screen is refused |

Devices: iPad Air M4 (60 Hz) and iPhone 17 Pro Max (120 Hz). There is no old iPhone (owner), so how it runs on one is **unknown**, and said so wherever speed is claimed. The prototype's benchmark becomes the harness: results committed per slice that touches drawing, images, database or background work; a deliberately slowed build must fail. On devices, hitches come from `xctrace` (it sees dropped frames the display link cannot) with real touches by hand; on simulators the display link is used and the result marked so. Code complete may rest on the simulator and the iPad; closed needs the iPhone. The densest level is also measured on a real library in 13.

## 10. Slices

Every feature has a number; the ledger, commits and tests cite it. **e** marks a behavior that is easy to lose (Android appendix A names its source file).

**Code complete** means: the features exist; states empty, loading, error, offline and permission exist; iPhone, iPad, landscape, dark, right-to-left and large type were looked at on a simulator; VoiceOver labels exist; its tests and ledger rows pass; its settings ship with it. It is restored after being killed in the background, and it was looked at in resized windows. **Closed** means its device checks were also run and the owner approved its feel. The long session produces code-complete slices; closing needs the owner.

### Stage 0: groundwork

**1. Prototype.** Done: timeline, viewer, selection, memories, Library, shell. The rest is built directly (section 5).

**2. Skeleton**

| # | Feature |
| --- | --- |
| 2.1 | Package, targets, graph test, three extensions as empty targets, xcodegen, signing from a config file, bundle ids and app group for debug and release |
| 2.2 | `Session`, `AppError`, `Route` and one deep-link parser |
| 2.3 | API client generated by a port of Android's own generator (`build-logic/…/OpenApi.kt`): unknown values decode, absent and null stay distinct. Others were tried there and fail on both |
| 2.4 | Translations at runtime, RTL, pluralization fixtures |
| 2.5 | `UIMotion` tokens, haptics, reduced-motion policy; a lint rule rejects raw springs and haptics elsewhere |
| 2.6 | Logging with redaction in time linear in the line, short header values too, privacy manifest, transport exceptions (e: cleartext allowed) |
| 2.7 | CI on a macOS runner: core tests, build, graph, lint; simulator tests on demand |

**3. Benchmark harness.** Scenes of the prototype plus Android section 9's list, compare script, noise measured.

**4. Ledger and fixtures.** `scroll_drain`, `collection_sort`, sync streams and the action matrix run in Swift.

### Stage 1: backup

**5. Connect**

| # | Feature |
| --- | --- |
| 5.10 | Asks before going to another server a redirect names; "is this the same server?"; sign-in options unreadable: says so, retry, password still offered; session expired, sign-out failed, sign-in not saved: each with its text (Android's `connect_*` keys, `connect_handshake` reworded) |
| 5.1 | Server address entry, discovery, validation without repointing the live client (e), version warning, older servers and stock Immich |
| 5.2 | Password sign-in; password login off; login disabled; demo button. The welcome page (Bloom) and the password and new-password pages are one look: the brand's night with the intro's light at rest, dark lists, the ivory main button; the form answers from the intro's first moment, Return on the e-mail moves to the password, and the address typed survives a restart until somebody signs in. The app's own theme starts after sign-in |
| 5.3 | OAuth from its button, with the server's text; redirect `app.immich:///oauth-callback`, which identity providers have registered |
| 5.4 | Custom headers (before sign-in too) and the certificate belong to one server address, also on screen; client certificate import and removal, basic auth in the address |
| 5.5 | Forced password change: non-admins, password login, ends at login (e) |
| 5.6 | Settings and logs reachable before sign-in (e); log list, detail (copy message, copy stack), level, share, clear all |
| 5.7 | Cleartext warning; local network permission explained and recoverable |
| 5.8 | Sign-out and 401 rules (Android 4.4 rule 9): change state, save, cancel and join, hooks, finish at the next start; nobody signs in before the hooks ran; a late 401 for an old token does nothing (e) |
| 5.9 | Splash: start from stored session without the network; startup failure offers retry, copy, share logs, clear data (e) |

**6. Sync**

| # | Feature |
| --- | --- |
| 6a | Database spike and schema, index snapshot, stale marks |
| 6.1 | Upstream streams: users, partners, assets, exif, edits, albums, album users and assets, stacks, metadata, preferences |
| 6.2 | Fork streams: spaces, members, space assets, libraries, space albums and folders, per-viewer favorites (e), everything in the enum test |
| 6.3 | People, faces, memories, OCR, iCloud-id metadata |
| 6.4 | Ack order, reset keeps the timeline visible, prune after complete, incomplete is not success |
| 6.5 | Websocket: upload-ready batches, edit-ready, config, new-release; album update, stack, asset delete, trash, restore, hidden and update each start a sync; resume cancels stale syncs then syncs (e) |
| 6.6 | Server features, config and synced preferences drive screens (e) |
| 6.7 | Reachability: 1.5 s patience, 3 s probe, backoff, 502 to 504 and HTML are unreachable, a silent probe during an upload proves nothing, 30 s in background; captive portal, slow trickle |
| 6.8 | Full resync on demand (Verify, reset) |
| 6.9 | Process death at every step; 400,000 lines under a memory cap |

Done when canonical exports equal Dart's, the conformance suite passes, and 100,000 rows sync in a test.

**7. Device index and hashing**

| # | Feature |
| --- | --- |
| 7.1 | Permission: full, limited, denied, later changed; explanation and route to Settings; asked only when the user taps Allow under that explanation (Backup, or the empty Photos tab), never by itself after sign-in |
| 7.2 | Index from change history, full pass, albums (user, smart, shared), several albums per photo, library observer; new photo within 2 s |
| 7.3 | Hashing with cancel and bounded parallelism (batches of 32 as today, fewer in background); runs with backup off (e). A read without bytes for 30 s is given up, retried from 5 s to a day, five times, without holding others; failures have their own table so they do not rebuild the timeline |
| 7.4 | iCloud ids resolved, missing ones retried, hashes inherited and marked inherited |
| 7.5 | Album choice: include, exclude, search, select all, deselect all, chips that remove, view an album's photos, "(iCloud Shared Album)"; kept by account. Recents cannot be excluded, and a message says so (e). Changing albums restarts hashing and a running backup; changing cellular rules restarts the backup (e) |
| 7.7 | What PhotoKit reports for a same-second edit, a revert and a favorite is tested on a device and recorded; 4.2's version rule follows it |
| 7.8 | Hashes and album choices compared with the Flutter app's on the owner's device. Flutter hides its database export in release builds, so this needs one small Flutter change, as on Android |
| 7.6 | Device playback style, Live Photo, favorite, location, duration, dimensions recorded |

**8. Upload engine**

| # | Feature |
| --- | --- |
| 8.1 | Journal, plan, batch check, send with `x-immich-checksum`, kill at every phase |
| 8.2 | Live Photo pairs; iCloud fetch with progress; staging and its cap |
| 8.3 | Fields and metadata as 4.5 (e: original name, extension fallback, dates) |
| 8.4 | Stacking an edited upload onto its original; never with itself |
| 8.5 | Manual upload from selection and viewer, jumps the queue, ignores network rules; tile shows running and failed (e) |
| 8.6 | Quota, unsupported types (no list means accept all; a changed list clears flags) (e), too large, unreadable |
| 8.8 | A test for every row of both tables in Android 4.5 and of our 4.5; the plan equals Flutter's or each difference is explained |
| 8.7 | Three uploads at once in front as today, one in background; newest first |

**9. Background backup**

| # | Feature |
| --- | --- |
| 9a | Spike on the iPhone: leave mid-upload, continued task, refresh and processing timing, background session with client certificate, swipe away, low power; upload extension against a throwaway receiver: what the body is, iCloud files, who may cancel, after swipe-away, how soon |
| 9b | Refresh, processing, continued task and background session, wired to the journal; stop reasons stored |
| 9c | Upload extension as 4.5, **if 9a shows it works (I3)**: rules and outcome files, job limit, acknowledge, retry, cancel, expensive-network option, iCloud download jobs. Server: one additive Gallery endpoint taking a raw body, same guard and checksum rules, declared as a server feature; without it (older Gallery, stock Immich) the app uses 9b |
| 9.1 | Cellular rules per photo and video, checked while running |
| 9.2 | Reboot, update, permission change, signed out, server unreachable |

9c is built after 15: it is the youngest piece and nothing waits for it.

**10. Backup screens**

| # | Feature |
| --- | --- |
| 10.1 | One true sentence (states and wording from the Android prototype's 20, `BackupModel.kt`), counts (total, backed up, remainder, preparing while hashing, ready for upload, in iCloud, failed), last contact, on/off, Back up now |
| 10.2 | Albums summary and selection; excluded |
| 10.3 | Upload detail: running with progress, iCloud progress, speed, errors with reason and file facts; retry |
| 10.4 | Remainder list: source album, date, checksum; tap opens the photo in the timeline |
| 10.5 | Options: cellular for photos, for videos; album sync entry (32) |
| 10.6 | Verify; needs attention; kept as duplicate; unsupported |
| 10.7 | Notices: permission limited or lost, Background App Refresh off, Low Power Mode, local network off, notification permission, stale backup |
| 10.8 | First run: choose albums, what iCloud means, start |
| 10.9 | Badge in the header and per tile, never a check mark while items are pending |
| 10.10 | The screen stays on here and in Free up space while they work |
| 10.11 | System notifications: grouped progress for manual uploads and backup, per file for downloads (16.6), as today; a running continued task shows the system's own |

**11. Proof.** Seeded kills at every phase with injected faults in CI, random runs nightly, then two weeks on the owner's iPhone with Flutter's backup off and Verify clean, on a pinned build. A behavior change in sync, device index or upload restarts the two weeks. 16d, the device half of 30.3 and 33 are built behind one switch that the app cannot change. **The owner turned it on on 2026-12-06 without the two weeks** (the CI kill tests stay). What still guards a deletion: every plan reaches PhotoKit through the switch and one file, so one constant turns it off again; each copy that should stay on the server is read again and the server asked again before it goes (33.4; "delete everywhere" excepted); the system asks; the texts name iCloud and Recently Deleted; Free up space skips as in "What may be freed".

### Stage 2: daily driver

**12. Shell**

| # | Feature |
| --- | --- |
| 12.1 | Tabs: Photos, Spaces or Albums, Library, Search; five on iPad; folding on iPhone, steady on iPad; hides in selection and with the keyboard; swapping Spaces and Albums keeps the slot (e) |
| 12.2 | Grouping row and its iPad pill; display menu (what is shown, day headings) |
| 12.3 | Re-tap scrolls to top; tapping a server-backed tab refreshes it (e) |
| 12.4 | Account sheet: avatar and change, storage quota, server info and update notice ("server out of date" for admins only, "app out of date" for everyone, and only when a newer app is known to exist: app and server are released apart, so a server ahead of the app is not one) (e), settings, Free up space, logs, documentation, GitHub, licenses, sign-out confirmation |
| 12.5 | Read-only mode: long-press on the header or account-sheet avatar toggles (tapping the one in the sheet always changes the picture); disables tabs, search, actions, selection (e) |
| 12.6 | Theme (system, light, dark), accent colors (10), colorful interface, haptics, Spaces in the bar |
| 12.7 | Landscape phone keeps grouping and display options |
| 12.8 | Offline mark, sync line after 400 ms, backup badge |
| 12.9 | Features a server lacks are hidden and never requested: without Spaces no Spaces switch, Library row, link to space, or people and pets filter; cleanup is probed, hidden when unsupported and retried after a network error (e) |

**13. Timeline: All**

| # | Feature |
| --- | --- |
| 13.1 | Source, snapshots, incremental patches; own, partner, space (three paths) and device photos (e: fork queries) |
| 13.2 | Six densities, pinch, filled grid, month and year chips, rolling range title, day headings opt-in with year gaps; density persists |
| 13.3 | Space hides; partner photos are never filtered by them (e); archive rules |
| 13.4 | Stacks: own collapse in albums, others' do not (e); badge |
| 13.5 | Badges: video and duration, Live Photo, GIF, favorite, storage state, stack, space badge (color only for exactly one space; can be hidden) (e), upload state |
| 13.6 | Prefer remote images; storage indicator switch |
| 13.7 | Empty states (no photos, no permission, all filtered), first-sync state, skeleton, wave |
| 13.8 | Disk cache of small thumbnails; memory pressure. In view first and in reading order, then the screens around it, then the rest of the library in the background, newest first, up to the limit (owner, 2026-12-01) |
| 13.9 | VoiceOver for every density |
| 13.10 | Photos taken offline appear, merge and keep their place |
| 13.11 | Status-bar tap scrolls the top page's grid to the top, and only that one (e) |
| 13.12 | Limits of the thumbnail and preview caches as settings, 1 GB each to start (Android 4.12); a smaller one holds at once. What each uses, how many thumbnails are on the device and why loading rests are visible in settings and as one row of the account sheet (owner, 2026-12-01) |

**14. Years, Months, scrubber, library view**

| # | Feature |
| --- | --- |
| 14.1 | Years and Months cards, tap through, pinch steps, shared position |
| 14.2 | Scrubber on All, Months, Years and every grid page, with haptics |
| 14.3 | Both / Personal / Spaces: only with a space on the timeline, remembered, not applied to text search (e) |
| 14.4 | Grouping shared only on Photos; other pages keep their own (e) |

**15. Viewer**

| # | Feature |
| --- | --- |
| 15.1 | Open, close, catch, pull; current cell; off-screen reveal; no source |
| 15.2 | Photo zoom and pan; load original; HDR; tap to navigate |
| 15.3 | Video: play, pause, replay, time, scrub, loop, autoplay, original video, Data Saver video on mobile data, opens with controls hidden (e), plays on while dragging to the next (e) |
| 15.4 | Live Photo and Android motion photos: on hold, and a play and pause button in the top bar; GIF |
| 15.5 | Stack strip; filmstrip; preload |
| 15.6 | Details by dragging up: date, place, camera, file, description (read here, edited in 23); the title names the day as the details' date does, one style for both ("Wed, 1 Jan 2025" in the language's order) (e) |
| 15.7 | Follows its photo when the list changes, closes when empty (e); zoom hides and restores controls (e) |
| 15.8 | Bottom bar as the prototype: share, favorite, info, add, trash; title, back and menu on top. Add holds add to album or space, archive and lock; the menu holds the rest, edit first. Trash and locked variants (appendix B) |
| 15.9 | Menu: info, like activity (28), share, share link (26), cast (37), set album cover, similar photos (21), profile picture, view in timeline, slideshow (37), download, upload, open in browser, unstack, remove from album, restore, delete on device, delete, troubleshoot (23) |

**16. Actions**

| # | Feature |
| --- | --- |
| 16.1 | Selection: long-press, drag, by heading or month chip, count, clear, survives updates; tells when photos vanished |
| 16.2 | Eligibility as a pure function; Android appendix B as a fixture. The bar is the prototype's (Share, Favorite, Add to, Archive, Trash); everything else is in its More menu; select all |
| 16.3 | Favorite through `PUT /assets/favorites` (e); archive; trash; restore; delete for good; stack; unstack; mixed selections act only on what is not yet so (e) |
| 16.4 | Undo for archive, trash, restore, unlock; not favorite or delete (e) |
| 16.5 | Share: quality on long-press, cancellable, leftovers removed at start (e) |
| 16.6 | Download to the photo library, offered as the fixture says, acting only on photos with no device copy (e); Live Photos as pairs, a pair the library refuses is saved as a plain image, pairs left from an earlier run are saved at start (e); progress page and notifications; not backed up again (e) |
| 16.7 | Profile picture with crop; open in browser mapped to the right web page (e) |
| 16.8 | Add to album or space (17, 18), remove from spaces on Photos |
| 16.9 | Videos, recently added and recently taken offer the Photos set without remove from spaces (no row in appendix B) |
| 16.10 | Trash off on the server: the action is Delete and the Trash entry is hidden (e) |
| 16d | Delete on device and everywhere: three ways. "Remove device copy" needs the same live check and re-hash as 33.4, only "delete everywhere" does not; a selection whose owned photos are all trashed or locked deletes for good (e); declining the system prompt cancels the server half, for the trash and for good (e); a copy the device index still lists but Photos no longer has is already removed, asks nothing and goes on with the server half (e); a mix with someone else's photos deletes only mine on the server (e); names iCloud. Afterwards the toast says the copies here are in Recently Deleted in Photos, and Undo restores the server half only (e); a lock whose system prompt was declined says the photo is locked on the server but still in Photos on this device (e). One switch between the delete and lock plans and PhotoKit, and a test that nothing goes around it; **on since 2026-12-06** (11) |

**17. Albums**

| # | Feature |
| --- | --- |
| 17.1 | List: search, filter (all, mine, shared), six sorts and direction, grid or list, swipe delete, pull to refresh |
| 17.2 | Create with photos; edit name, description, date; delete; leave |
| 17.3 | Page: header, description, people, count, date range; order; cover; own grouping |
| 17.4 | Add photos picker (existing ones locked) (e); uploads device photos first; pending-uploads sheet in the album: progress, cancel, clear failed |
| 17.5 | Users: invite, remove (no role choice on mobile); options: comments and likes, linked spaces |
| 17.6 | Create shared link (26), link to a space (19), activity (28), slideshow (37) |
| 17.7 | Pickers hide albums the user cannot add to (e); removing triggers a sync (e) |

**18. Spaces**

| # | Feature |
| --- | --- |
| 18a | List: five sorts, search, pull to refresh, new-photos dot and "Anna added 12 new", member avatars, albums shelf on the space page with See all and the editors' Link tile, inside the grid's scrolling: sideways it scrolls itself, up and down the page (e); cards with viewers' limits (no menu for viewers) (e); page with header, first-load banner (e), works offline |
| 18b | Create with name and description; edit name, description, color; members: add, remove, roles, leave (closes the page without refetching) (e), also from the page's menu for whoever does not own it, with the same question (e); only owners remove members; editors adding members and editors changing roles are two owner settings, each server default, on or off, unknown means off (e); a space's creator counts as owner even when missing from the list (e); delete |
| 18c | Add photos (uploads device photos first; partial success keeps the rest selected) (e); remove, with "still here through an album or library" (e); show or hide on the timeline; view in timeline (e: order of pop, leave search, target) |
| 18.1 | Picker disabled for non-owned or locked photos and above the request limit; hides its own space (e) |

**19. Space albums and folders**

| # | Feature |
| --- | --- |
| 19.1 | List with folders, search, seven sorts, counts, hidden state, empty texts by role |
| 19.2 | New album, link an album (from space and from album), unlink (from both sides), show or hide in the space's photos |
| 19.3 | Folders: create, rename, move, delete, depth and count limits, name taken; nested pages (e); a folder that disappears closes its page, also under others (e); search ignores folders and shows each album's path (e); a failed link after create says the album exists (e) |
| 19.4 | Space album page: add, remove, timeline switch, unlink |

**20. Library**

| # | Feature |
| --- | --- |
| 20.1 | Shelves with a pinned row (decided): favorites, videos, recently added, recently taken, people, places and map, memories, albums or spaces |
| 20.2 | Quiet group: each partner's photos, cleanup with its live line (today's photos and years), archive, locked, trash, shared links, partners, folders, on this device, cleanup, Free up space |
| 20.3 | Pages: favorites, archive, trash (retention, empty, restore all); **new entries**, finished screens nothing opens today: videos, recently added, recently taken |
| 20.4 | On this device: device albums and their pages |
| 20.5 | Pin and unpin; sections for later slices and empty ones hidden |

**25. Memories** (here, as on Android)

| # | Feature |
| --- | --- |
| 25.1 | Lane at the top of Photos, from the server with local fallback; date sent as a plain date (e); no gap when empty (e) |
| 25.2 | Player: auto-advance (owner; not in today's app) with hold to pause, tap forward and back, sideways for photos, up and down for memories, pull to close, progress, epilogue; video ignores the autoplay setting (e) |
| 25.3 | View in timeline (a space-only photo opens its space) (e) |
| 25.4 | List with saved filter; generated memory types and their titles |

**Feel check, after 13 to 15 and again after 16 and 25.** Not only at the milestone: the same driver script on the same fixture photos runs in the prototype and the app, and the frames are put side by side; the pinned numbers are tests; benchmark results are compared with `prototypes/native-ios/bench/1-ipad-air-m4.txt` (60 fps, no gap over 16.7 ms in all 26 scenes) and a worse result is a failure even inside the budgets of section 9. A device build goes to the owner, next to the prototype. The session goes on meanwhile and takes corrections as they come.

**Milestone 1: the owner uses it every day**, after the offline day (Android 4.12) passes on both devices.

### Stage 3: find and share

**21. Search.** Its screens follow the Android search design once that exists. The source, results, scopes and contracts (21.4 to 21.8 without their screens) do not wait for it; if it is still missing when the session gets here, the other slices of this stage come first.

| # | Feature |
| --- | --- |
| 21.1 | Search tab and mode: field with scope hint, smart search, suggestions, `@` for people only and `#` for tags only (neither runs smart search), backspace removes the query token (e), sort (newest, oldest, relevance), total |
| 21.2 | Chips and sheets: people, places (countries, cities), tags (any, all), when (quick ranges, months, from and to) |
| 21.3 | More filters: media type, favorites, rating, camera, album (any, in, not in), file name and description (disabled during a text search) (e), OCR text, archived, untagged |
| 21.4 | Manage sections: hide, collapse, sort by count or name; persists (e); sections that cannot filter are greyed or hidden |
| 21.5 | People sheet: people and pets, space people with token ids (e), selected, most photographed, up to seven recently updated, A to Z with unnamed last |
| 21.6 | Scopes: photos, space, album, person, favorites, archive, videos, recently added and taken; a scope's own filter is not a removable chip (e) |
| 21.7 | Similar photos and tag chips open Photos search from anywhere (e) |
| 21.8 | Results: infinite scroll, rows incomplete so the viewer fetches (e), selection, scrubber |

The 628 recorded search and cleanup contracts run here and in 39.

**22. People**

| # | Feature |
| --- | --- |
| 22.1 | Page from the server with fallback: search, sort (most photos, name; favorites first is a tier, not a choice) (e), filter (all, people, pets) |
| 22.2 | Person page: name, birthday and age, count, photos, search inside, options |
| 22.3 | Add a name; edit name; edit birthday; space people through their own endpoints and thumbnails, read-only for viewers (e) |
| 22.4 | Space people page (hidden only when face recognition is explicitly off) (e); people shelf with space people |
| 22.5 | Space people synced where the server declares the five types (4.4): the list built on the phone by the server's rules shows at once, the server's answer replaces it (e); older server: the cached answer as before (e); a held line or a missing type keeps the list off (e); person delete, space delete, a link moved between persons, an identity merge (e); nickname as the shown name in both lists (e); favorite by the owned person, else the identity favorite (e); pets where enabled, hidden, faces on trashed or non-timeline photos, unnamed below `minFaces` (e); a face held by both streams survives the reset sweep (e) |

**23. Details and edits**

| # | Feature |
| --- | --- |
| 23.1 | Description, date and time with zone, rating with clear |
| 23.2 | Tags: add, create in the picker, remove, view all; only if enabled; others' are read-only (e); from a selection |
| 23.3 | Owner, appears in (albums, then the viewer's spaces that have the photo by any path, from what was synced) (e), people strip (server-resolved for others' photos, read-only; age when taken; tapping the person you came from goes back) (e), file facts, long-press copies (e) |
| 23.4 | OCR overlay and its switch, text selection |
| 23.5 | Date edit from a selection; troubleshoot page with cloud id and adjustment time |

**24. Places and map**

| # | Feature |
| --- | --- |
| 24.1 | Places list and search; place page |
| 24.2 | Map with the heat layer, sheet of photos in view with grouping, my location, does not reload under an open viewer (e) |
| 24.3 | Options: theme, favorites only, archived, partners, relative and custom dates; server's light and dark styles |
| 24.4 | Location picker; add and edit location from viewer and selection; open in a maps app |

**26. Shared links.** 26.1 list; 26.2 create from selection, viewer, album, space (allowed for editors, contributed photos noted); 26.3 edit: description, password, custom address, expiry choices and date, download, upload, metadata; 26.4 delete, copy, share; external domain (e).

**27. Partners.** 27.1 add, remove; 27.2 in timeline switch; 27.3 partner page with its actions (share, download, albums).

**28. Activity.** 28.1 album comments and likes, 28.2 per photo, 28.3 like from the viewer, 28.4 delete own, and the album owner anyone's, 28.5 counts; disabled albums.

**29. Settings**

| # | Feature |
| --- | --- |
| 29.1 | All sections of Android appendix C that apply, with today's defaults; searchable language picker |
| 29.2 | Sync status: counts, sync device, sync server, hash, iCloud ids, export database (debug builds only, as today), clear file cache, reset database (signs out first) |
| 29.3 | What's new page and one-time dialog, not after a fresh sign-in or on a fresh install (e) |
| 29.4 | Endpoint switching: Wi-Fi name, local address, ordered external addresses, disclosure first (e), location permission, also in background (e) |
| 29.5 | Notifications permission; clear image cache; troubleshooting switch |
| 29.6 | Two panes on iPad |

**30. Locked folder.** 30.1 PIN create and enter; 30.2 Face ID or Touch ID; re-lock in background and on leaving (e); 30.3 lock and unlock from viewer and selection (device half behind 11's switch, on since 2026-12-06: the copy is checked before the server locks it and removed after); 30.4 hidden in the app switcher; never in caches, widgets, notifications.

**31. Share to, open in, links.** 31.1 share extension for photos and videos (links and text are accepted today but upload nothing, so they are not offered): list, remove, upload without opening the app, progress, failure, signed out; 31.2 "Open in Gallery" for images and videos goes to the same upload page, kept until sign-in; 31.3 links: memory, asset, album, space, people, activity; the parser accepts both web hosts and both public schemes, the preview registers only its own; locked assets never, trashed as trash (e); `/albums/<id>/photos/<id>` opens the photo with its album, so comments and likes work; activity links do nothing when activity is off (e).

**Milestone 2: TestFlight.**

### Stage 4: depth

**32. Device albums to server albums.** 32.1 sync albums; 32.2 Organize now; 32.3 updates during background uploads, a deleted one unlinks (e).

**33. Free up space.** 33.1 cutoff presets and custom; 33.2 keep favorites, type, albums (messaging albums kept on first use) (e), all kept in the app's settings across starts (a preset as days back, a custom date as that date); 33.3 preview, size, confirmation; iCloud shared albums excluded and said so; 33.4 live check and re-hash of every photo, inherited hashes never enough; skips as in "What may be freed" (4.5); system prompt in batches; 33.5 texts name iCloud and Recently Deleted. Behind 11's switch, on since 2026-12-06; a page of backup's, which also counts what the server lacks, which stays.

**34. Editor.** 34.0 offered for still images only, not Live Photos or GIFs, not on servers before asset edits; existing edits are preloaded (e); 34.1 crop with ratios, free, original; 34.2 rotate; 34.3 flip; 34.4 reset, discard prompt, wait for the server's edit; offline disabled.

**35. Widgets.** 35.1 random: album, favorites or all; album name; full color; an empty album says so; 35.2 memories, falling back to random; 35.3 refresh as today, decode capped at twice the widget's long side; 35.4 custom headers; 35.5 opens the photo; signed-out and error states; locked photos never.

**36. Folders view.** 36.1 tree, breadcrumbs, photos, sort, empty and error; no selection (e).

**37. Slideshow and cast.** 37.1 slideshow: repeat, seconds, contain, cover, blurred, direction, slow zoom (off with reduced motion), tap for controls, pause, jump to its settings, from album and viewer; 37.2 cast: discovery, connect, photo, video with controls, while browsing, icon on main bars (e), a device-only photo stops it with a message (e).

**38. Spatial Scene and video moments.** 38.1 depth overlay with tilt, switch, unavailable state; a depth map made again on the web is picked up (no refresh button on mobile); 38.2 moments a person appears in a video, seek, none.

**39. Cleanup**

| # | Feature |
| --- | --- |
| 39.1 | Overview with pull to refresh: today's rewind, streak, quick wins, queues with counts, year; analysis progress |
| 39.2 | Rewind deck: swipe and button modes, grid mode, keep, trash, favorite, undo, details, open in library, resume |
| 39.3 | Finish: summary, review first, keep the rest, keep going; back asks apply, discard, keep going (e); apply partly failed |
| 39.4 | Queues: screenshots, blurry (strictness, hide faces, reasons), space hogs (min size, type), duplicates, bursts |
| 39.5 | Series: best only, keep all, suggested, stack instead, one copy, not duplicates, skip |
| 39.6 | Your year, month, day photos, calendar with legend |
| 39.7 | Marks kept between sessions; external library and space warnings; permanent delete prompt; empty trash |
| 39.8 | A throw never uncovers a blank card or waits for a decode (e) |

**Milestone 3: parity.** No `todo` in the ledger; re-diffed against Flutter.

**40. Text in photos with Apple's recognition** (owner, 2026-12-01: "we could consider"). Follows 15 and 23.

| # | Feature |
| --- | --- |
| 40.1 | Live Text in the viewer on still photos: select, copy, look up, translate, share, call, open links and addresses. On the device, for any photo on screen, offline too |
| 40.2 | Where the server has recognized text (23.4), both give one experience: Live Text for selecting, the server's boxes only where Apple's recognition is unavailable or finds nothing |
| 40.3 | A button that appears only when there is text; a switch in viewer settings; never on locked photos' caches; not during flights or zoom |
| 40.4 | **Proposed, not decided:** text of photos not yet on the server, found on the device. Search is server-only offline (D13), so this would be a new kind of search. Not built unless the owner asks |

### Coverage check

Every page Flutter can route to, by slice. **Not carried:** LocalMediaSummary, RemoteMediaSummary (unreachable).

| Slice | Pages |
| --- | --- |
| 5, 6 | Login, ChangePassword, HeaderSettings, AppLog, AppLogDetail, SplashScreen |
| 7, 10 | BackupAlbumSelection, Backup, BackupOptions, BackupAssetDetail, UploadDetail |
| 12 to 16 | GalleryTabShell, Settings, SettingsSub, MainTimeline, AssetViewer, DownloadInfo, ProfilePictureCrop |
| 17 | Albums, RemoteAlbum, CreateAlbum, AlbumOptions, UserSelection, AssetSelectionTimeline |
| 18, 19 | Spaces, SpaceDetail, SpaceMembers, SpaceMemberSelection, SpaceAlbums, SpaceAlbumDetail, SpaceLinkAlbum |
| 20, 25 | Library, Favorite, Archive, Trash, Video, RecentlyAdded, RecentlyTaken, LocalAlbums, LocalTimeline, Memory, MemoryList |
| 22 to 24 | PeopleCollection, Person, SpacePeople, AssetTroubleshoot, Place, PlaceDetail, Map, MapLocationPicker |
| 26 to 31 | SharedLink, SharedLinkEdit, Partner, PartnerDetail, Activities, SyncStatus, WhatsNew, LockedFolder, PinAuth, ShareIntent |
| 33 to 39 | CleanupPreview, EditImage, Folder, Slideshow, LibraryCleanup (Overview, Rewind, Queue, Year, Month, DayPhotos) |

Search (21) and widgets (35) have no routes of their own.

### How the long session runs

Android's slices 2 to 7 took about 18 hours of session time over five parallel worktrees, about 33,000 lines, half of them tests, with only three screens (review of its commits). Slices 13, 16, 18, 21 and 39 are larger. So this is one programme, planned to survive losing its context: **a written hand-over in `gallery-ios/HANDOVER.md` after every slice** (what is done, what is next, what surprised, how to run everything), and groups that a fresh session can pick up: 2 to 5; 6 and 7; 8 to 11; 12 to 16; 17 to 20 and 25; 21 to 24 and 26 to 31; 32 to 40.

The three riskiest assumptions are tested first, each within a day: the sign-in rules on `URLSession` (two servers on one host, a network change in mid-request, a late `Set-Cookie`, a 307), in slice 5 before any screen; the device half of the schema, in 6a; the prototype's grid on moving snapshots (4.3), before 13.


1. **Order** as listed. 9a was run on the owner's iPad; what is left of it (cellular, iPhone, days) is marked [U], and the session goes on.
2. **Nothing waits for the owner** except pushing, server changes and anything on the owner's devices. Where a choice is open, the recommendation here is built.
3. **Device checks are collected**, not asked one by one: one list per milestone.
4. One commit or more per feature group, citing numbers; local until the owner says otherwise. Slices that share no files may run in parallel worktrees: 17/18/20, 26/27/28, 34/35/36, 37/38/39.
5. After each slice: tests, a simulator walk through its states with screenshots, ledger update, this file corrected where reality differed.
6. A build goes to the owner's devices at each milestone and when a slice changes feel.
7. Stop and ask only for: a server change other than 9c's, a loss-of-data risk not covered here, a feature that cannot be built as written.

**Cannot finish by building alone:** the two weeks of 11 and everything it gates; the offline day; background timing over days; approval of feel; TestFlight review.

**Needed from the owner before or during:** app ids, app group and the upload extension registered for team signing (automatic signing does it when the account allows); the iPad (9a was run on it) and the iPhone when the owner has time.

## 11. Risks

| Risk | Answer |
| --- | --- |
| Three mobile codebases for a while | Accepted by building it. Fixtures and the action matrix are shared; a feature is specified once |
| Immich ships theirs midway | The ports, the same UI stack and the conformance suite keep the switch possible; the timeline and fork screens are what we would carry |
| Background limits | Promises limited (4.5), status honest, 9a first |
| The upload extension needs the server, is young, and cannot read answers fully; its fixed address may be enforced one day, or refused in review | Optional; everything works without it. Measured in `research/2026-12-01-native-ios-background-spike.md`. The first TestFlight build repeats the test before anyone relies on it |
| A session this long drifts from the spec | Numbered features, ledger, coverage check, this file corrected per slice |
| It takes longer than one session | Hand-over after every slice; groups a fresh session can take |
| Simulator-only evidence | Code complete and closed are different words; `device-checks.md` |
| Undocumented keys rejected in review | One type, public fallback; they are in the store today |
| The grid's accessibility and memory | 13.9, 13.8 and the budgets |

## 12. Decisions

| # | Question | Recommendation |
| --- | --- | --- |
| I1 | Core (3.1)? | **Decided 2026-12-01:** our own Swift core behind Android's ports |
| I2 | Oldest iOS (3.3)? | **Decided 2026-12-01:** 26.5 |
| I3 | One additive server endpoint so the system can upload while the app is closed (9c)? | **Decided 2026-12-01:** yes, after the reason was explained (a system upload is a bare file, the existing route only takes a form, and only answer headers can be read). 9a still tests the extension on the owner's iPhone before the endpoint is written |
| I4 | Map: MapLibre or Apple Maps? | **Decided 2026-12-01:** MapLibre with the server's styles |
| I5 | Branch from `feat/native-android` (3.5)? | **Decided 2026-12-01:** yes |
| I6 | Build screens without a prototype directly (5)? | **Decided 2026-12-01:** yes, shown at milestones |

Inherited from Android and already decided: stale-backup notices (D4), Library (D5), photo flight (D9), short fades under reduced motion (D12 is still marked open there; the recommendation is used), no queued edits (D13), Recents always shows (D14).

## 13. Left to the builder

Package names, view state pattern, navigation internals, concurrency and cache sizes, contract layout, how cast is written, share-extension layout.
