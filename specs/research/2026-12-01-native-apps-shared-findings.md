# Findings from the native Android work that apply to a native iOS app

Written 2026-12-01 for the iOS prototype session and whoever specs the iOS app. Android is a few hours ahead: prototype part 1, slices 2, 4, 6a and the background spike are done; 5, 6b to 6d and 7 are in review or in work. **M** measured or executed, **C** read in code, **I** inferred, **P** plan or opinion. Things that only concern Android are left out or marked.

Where things are (branches of this repository, nothing pushed):

| What | Where |
| --- | --- |
| Spec, 39 slices, appendices A (easy-to-lose behaviours), B (actions per surface), C (settings and defaults) | `specs/2026-12-01-native-android-app-design.md` on `worktree-native-android-prototype` |
| App code | `gallery-android/` on `feat/native-android` |
| Shared fixtures and the test ledger | `gallery-android/fixtures/`, `gallery-android/parity/` on `feat/native-android` |
| Local test servers (current Gallery, old Gallery, stock Immich, mock OAuth) | `gallery-android/tools/testserver.sh` |
| Spikes | `specs/research/2026-12-01-native-android-database-spike.md`, `…-background-spike.md` |
| Search design and hand-over (being written) | `prototypes/native-android/SEARCH-HANDOVER.md` on `prototype-search` |

## 1. Server facts

1. **A new install with an old token receives only changes.** Sync checkpoints live on the server per session. A new session starts fresh. Reset first with `DELETE /sync/ack` when reusing a token. **C**
2. **Declare exactly the sync types you can decode.** A known type without a handler is acked and its data is lost until a reset; an unknown type aborts Flutter's whole sync. `features.syncRequestTypes` beats version checks; absent is not the same as empty. Older servers return 400 for the whole stream on an unknown type. **C**
3. **`x-gallery-app` on every request and the socket**, or the server treats the client as stock Immich (reports the Immich base version, withholds release events). **C**
4. **Deciding whether a photo is backed up.** Gallery's `bulk-upload-check` answers "duplicate" for resolved duplicates too: another asset's id, always `isTrashed: false`, even when that asset is in the trash. Compare the returned asset's checksum, owner and trash state before ever calling something backed up or safe to delete. Stock Immich does not answer for them. **C**
5. `x-immich-checksum`: Gallery also rejects bytes that do not match it (400), stock does not. It saves no upload bandwidth on plain HTTP/1.1 (measured with our own test servers and nginx); the batch check does. **M** The server must not add `Connection: close`. **M**
6. The server keeps the resolved-duplicate record only while the kept asset exists (cascade). **C**
7. OpenAPI-generated models **fail on older servers** when a required field is missing. Use tolerant models for anything old servers answer (login, user, config, features). **M** (our sign-in, two servers)
8. `SyncResetV1` (30+ days offline, or requested) makes Flutter empty its tables first, so the timeline goes blank while reloading. Keep old rows visible, marked stale, until `SyncCompleteV1`; stale rows never count as backed up. **P**
9. Faces, people and memories sync for the owner only; space people, the People page and the memory lane come from the server. **C** Space people use other endpoints for edits and thumbnails. **C**
10. Favorites: `PUT /assets/favorites` (per viewer), not the owner update. **C**
11. Date-only query parameters must be formatted by hand; `GET /memories?for=` without it returns the whole retention window. **C**
12. Servers before immich-31276 demand a new password forever unless the app also makes the call their web client makes. **M**

## 2. Mistakes worth not repeating

| Mistake | What to do |
| --- | --- |
| Stored backup plan ("done") in a database separate from the server's data | Store facts and attempts, derive the plan. Nothing across two database files is atomic |
| "Read from server state" without "uploaded, not yet synced" | Add that state; it must end, or a photo is silently left behind |
| Planning uploads before a complete sync in the session | Every photo looks missing. Show "checking" |
| Locked photos "excluded from every query" | Never *display* them, but they must take part in matching, or the device copy of a locked photo appears in the timeline |
| One identity per photo in screens | `AssetRef` = server id and/or device key, stable when an upload finishes. Otherwise selection, scroll, viewer and cached pages break |
| Account = user id | Scope everything to an account key; sign-out turns backup off; a late answer from an old session is dropped. Otherwise A's camera roll uploads to B |
| Same test data in every field | Our first fixtures used one date everywhere; swapping fields changed nothing. Give every field its own value and prove that swapping any two fails a test (222 pairs did not) |
| Counting on a status badge | Flutter's badge shows a check while items wait **C** |

## 3. Security, checked by an adversarial reviewer against the Android sign-in **M**

The first version failed 18 of about 25 attacks. All of these apply to `URLSession` too:

- Never follow redirects with a body (307/308 carries the password); compare **origin** (scheme, host, port), not host.
- Bind custom headers and client certificates to an origin; a server the user only typed in gets none.
- A 401 ends the session only from a host verified as this account's server, and only if `GET /users/me` also answers 401 (the locked folder answers 401 too).
- Plain `http` to a private address is used only on a network verified for this account; a new network asks once. `https` with a valid certificate counts as verified.
- Proxy cookies and late `Set-Cookie` after sign-out must not reach the next user; a pending OAuth attempt dies with any sign-in.
- Sign-out must survive a kill at every step; nothing secret in saved state, logs or URLs.
- A known user on a new address: ask "Is this the same server?" instead of silently making a second account.

## 4. Backup

- Content: hash and upload must read the **same bytes**; hash while sending and stop on a mismatch. iOS adds iCloud originals and Live Photo pairs (still and motion upload as two linked assets). **C**
- An edit in the same second that keeps the size cannot be seen on Android **M**; check what `PhotoKit` reports on iOS.
- Android needs explicit freezing when permission is lost or partial: never delete rows because a photo became invisible. The iOS limited library is the same case. **P**
- Background runs are opportunistic; promise "within hours", show the last success and the reason for waiting, and say it when the system stopped us. iOS has its own rules (`BGProcessingTask`, background `URLSession`); verify on a device before promising. **P**
- Photo-level backoff, one uploader, manual uploads through the same engine.
- The state table in the spec (4.5) and Verify are platform-neutral; the fault cases list in slice 11 is too.
- Gallery fixes that were regressions before in Flutter are listed at the end of appendix A.

## 5. Data layer **M** unless marked

- Our table vocabulary keeps Immich's entities but uses integers for time, 16-byte ids and text enums.
- The shape of the main timeline query cost more than SQLite: one query per leg in id order, sets combined in code, took 384 ms for 200,000 + 50,000 on a mid-range phone against about 900 ms (I) for Flutter's shape.
- Order by day, then time, then a stable key. Flutter groups by local day but pages by time, so mixed zones can land under the wrong header. **C**
- A grid index of flat arrays (two longs per key, day, color, flags) feeds headers and cells; conflate rebuilds, patch single changes (about 2 ms).
- SQLite 3.50.1 (the one Android bundles) has a WAL-reset bug: one writing connection only. Check the version iOS ships or bundle your own.
- Two likely Flutter bugs to avoid copying: an owner with the same checksum as an upload and as a library asset counts twice; two device files with equal bytes show twice. **C**

## 6. Shared fixtures (usable from Swift as they are)

- 22 sync scenarios (NDJSON streams, expected acks, canonical tables; 111 entity types), pure logic, 857 rows of the action matrix and the viewer eligibility table (14,336 combinations). `gallery-android/fixtures/`. Each is exported and checked by the Dart app.
- 552 search and 76 cleanup HTTP recordings in `mobile/test/fixtures/`. The matcher rules are in their READMEs; ours is about 100 lines.
- The ledger lists every Flutter test file (cases only for backup, sync, timeline rules, permissions, actions). The same CSV can track the Swift side.
- Tell the reader what differs on purpose: `flutter-only`, `native-differs`, `native-undefined` tags. iOS will need its own tag for iOS-only behaviour.

## 7. Performance and motion

- One GPU texture per photo in a dense grid is the killer on Android (report 4.1); iOS uses pages already. Same lesson, other mechanism.
- Animation budgets, motion catalogue and token numbers: spec section 6. Flutter's photo flight, computed from its source, peaks at 126 ms with 7.6% overshoot (the iOS notes say it arrives in 82 ms, which is the first crossing); ours is damping .64, stiffness 1050 (iOS: 1100/.635). Limit the overshoot when landing in a tiny tile or the rectangle inverts.
- A pinch felt jumpy because the anchor drifted (max 1,414 px), the focus was ignored, the settle spring ran after a second movement, and levels were cut off by a pinch-distance limit. Own two-finger tracking and one spring for size and position brought the error to 0 px. **M** (our prototype)
- Measure the benchmark's noise first, name each device and refresh rate, refuse numbers from a locked screen, and run a deliberately slowed build to prove the gate fails.
- Emulators and simulators hid the worst problems; only a device counts.

## 8. Prototype and design decisions already made by the owner on Android

Library A with C's pinned row (tablets: no Spaces/Albums shelf, because both are in the bar); bottom bar on tablets; memories on Photos and a player; photo flight as energetic as today; every screen must work offline, with photos taken while offline appearing within 2 s and the camera folder always shown; no offline edits (they can conflict); no server search offline; search keeps every filter and its counts, look is free; replacing the Flutter app only after long testing. Open, with our picks, at the end of section 12 of the spec.

Known crash pattern: anything that takes the first of an empty collection (covers of a space with no photos, empty libraries at 200k). Sweep every screen in every state, at 6,000 and 200,000 photos, before showing the owner.

## 9. Process notes

Independent reviewers found more than self-review: a builder reading only the spec, then six reviewers on one question each, then an attacker for security. Ask each for execution, not opinion. Some confident claims in their reports were wrong (a date mapping, a file count, two server facts of our own): spot-check with one deliberate breakage.
