# Hand-over

Read this first, then `specs/2026-12-01-native-ios-app-design.md`. Branch `feat/native-ios`, nothing pushed. Updated after every slice.

## Goal (owner, 2026-12-01)

Implement all slices. A slice, or part of one, that absolutely needs the owner's input is skipped and listed below.

## Run

```bash
cd gallery-ios
node tools/openapi.mjs && node tools/strings.mjs   # generated sources, not in git
swift test --manifest-cache none             # core, fixtures, module graph; on the Mac
tools/build.sh [GalleryPreview] [Extensions]  # generates, then builds for the simulator
```

The prototype is in `prototypes/native-ios` (simulators `gni_phone`, `gni_pad`; `tools/{run,drive,build}.sh`). `fx/` there is not in git.

## State

| Slice | State |
| --- | --- |
| 2 skeleton | Code complete: package, module graph and source rules as tests, app and three extension targets (not embedded until their slice), shared types, API client (`tools/openapi.mjs`), strings (`tools/strings.mjs`), motion tokens, log with redaction, privacy manifest, CI workflow (**never run**) |
| 4 fixtures, ledger | Code complete, merged 2026-12-01. Action rules (857 + 17,920 + 41 cases), search state (552 contracts) and cleanup sessions (76) in `CoreModel` and `CoreREST`; ledger in `parity/`; `FixtureCoverageTests` fails on anything new in the shared fixtures. Also done early: 16.2, 16.9, 16.10, the logic of 21 and 39, people sort, folders, stack rule, memory titles (facts and key, not words) |
| 6a database | Code complete, merged 2026-12-01 (236 tests, numbers in `specs/research/2026-12-01-native-ios-database-spike.md`, none from a device) |
| 5 sign-in | Built, merged 2026-12-01 (343 tests on its branch, 12 cases against real servers). **First attack round done and merged:** 23 kinds of attack worked, 22 fixed. **Second round done and merged:** 33 more (sync and socket included), all fixed. A third, narrow one follows 8, over the upload transport; also open: the single-cookie limit has no test, why one fake-proxy test once got no answer. Open: language picker, links waiting for a sign-in, translated Info.plist texts; never run: certificate import in its screen, share sheet, startup failure's clear and retry |
| 6b to 6d sync | Code complete, merged 2026-12-01: 21 of 21 shared scenarios, 29 of 29 conformance cases, 20 cases against three real servers, 108 simulated deaths. Not on a device or simulator |
| 7 device index, hashing | Code complete, merged 2026-12-01 (90 + 28 tests on the Mac and simulators). **Not wired into the app:** `DeviceIndex(SystemPhotoLibrary(), SystemPhotoReader(), DeviceStore(db), session:, foreground:, conditions: HashRules().conditions, freeSpace:)`, then `start()`; 9 drives `HashRules` |
| 3 benchmark, 13 grid | Merged 2026-12-01. The grid on moving snapshots equals the prototype at rest (0.1 to 0.4% of pixels; images in a folder outside the repo on the main session's Mac, kept outside the repo). **Open:** `testScrubberHeld` fails (a fling counts as stopped when the scrubber is taken while the list changes; cause unknown), ten noise runs and the slowed build never run, two-finger guard only checkable on a device, Months needs more memory than the prototype (296 against 233 MB) |
| 15 viewer | Code complete, merged 2026-12-01, opening and closing compared with the prototype curve by curve (recordings outside the repo). **Not wired into `App/`:** `ViewerServices` (`DatabaseViewerLibrary`, `PictureLoader` over `PicturePlaces` and `ViewerServerPictures` with slice 12's `PictureStore`, `VideoLoader` with `ServerVideos`, `ViewerMedia`), `GridView.onRest` to `ViewerReadiness.prepare(view.onScreen)`. Open: tiled decoding, a video that dies in the background, settings rows (29), edge swipe undriven |
| 8 uploads | Merged 2026-12-02: 226 tests, 7 against Gallery 5.11.1 and Immich 3.4.2, deaths at every step. Files are read to staging first (8 MB in memory, 256 MB free kept, 2 GB for iCloud) |
| 9b background, 10 backup screens | Merged 2026-12-03. Fixed: pruning dropped a try still `checking` (no times), so an edited photo was never stacked (`InterruptedTests`; Android had it too). Handing files to the system only over https without client certificate or proxy cookies (the system follows redirects unasked). Never run: BGTaskScheduler, continued task, background session, notifications (device checks). Not built: per-tile marks (needs UITimeline), progress notifications, restore from trash |
| 12 to 14 shell, Photos on real data | Merged 2026-12-03. Thumbnails in view first in reading order, then ahead, then the whole library in the background (Wi-Fi, not Low Power Mode, app in front, 4 at a time, to 90% of the limit); cache limits in Advanced with a line of what is on the device (13.8, 13.12, owner's request 2026-12-01). Not run against a real server; counting 70,000 not measured |
| 16 actions | Merged 2026-12-02. `DeviceDeletionSwitch.isOn = false`; only `PhotoDeleter.swift` may delete, lint holds it. Keyboard Escape and Delete did nothing in the drive run; notifications never seen |
| 17 albums, 18 spaces, 19 space albums | Merged 2026-12-03, against Android's recordings of three servers, every role against every control and call |
| 22, 23 people, details; 24 places, map | Merged 2026-12-03. MapLibre 7.0.0 (exact, official package), only the server's style, no cookies or credentials on its requests |
| 25 memories; 26 to 28 links, partners, activity | Merged 2026-12-03 |
| App wiring | Merged 2026-12-03 (`feat/native-ios-wire`): everything above is reachable in GalleryPreview; checked on a simulator against a local test server (sign-in, lane, viewer, favorite and undo, add to album, album and space pages, map, backup screen, a second account sees nothing of the first). Not checked: space albums in the app, a real backup, background tasks, videos, sharing and people pages, iPad |
| 34 editor, 39 cleanup, 29 settings | Merged and wired 2026-12-03. Editor: a save on the test server rotated and was reset; trim, adjust and someone else's photo not tried. Cleanup: overview and a session against the test server; no decision committed. Free up space (33) not built |
| 40 Live Text (40.1 to 40.3) | Merged 2026-12-03; works on the simulator against the test server (button, marks, data detectors, selection). Where Live Text finds text it owns the photo and the server's OCR boxes hide. Switch on by default (owner to confirm). At the merge the photo's VoiceOver actions were set by both the viewer and Live Text, each replacing the other's; now `viewerActions` + Live Text's. **No test of a photo with both yet** (needs the simulator suite with a fake reader). Device only: Visual Look Up, translate, timing, memory |
| 37 slideshow and cast | Merged 2026-12-03: slideshow seen against the test server; Google Cast through our own client (spec 7, no AirPlay), never against a receiver. Cast accepts any receiver certificate, as Flutter (only in `NetworkCast.swift`). A locked photo is never cast (fixed at merge, `aLockedPhotoIsNeverSentAndStopsWhatPlays`) |
| 30 locked folder | Merged 2026-12-03: PIN, Face ID (simulated), re-lock on background, leaving, idle and server timeout, app switcher covered, nothing of a locked photo on disk. The PIN is kept only with Face ID: keychain, `.biometryCurrentSet`, passcode set, this device, not synced; the keychain test names it as the second writer. Device only: a newly enrolled face invalidating it, the switcher picture |
| 31 share extension, links | Merged 2026-12-03: shared photos and a video reached the test server through the extension's own background session. **Upload keys are off** (`ShareUploadKeys.isOn = false`, owner to decide): the extension hands over and the app sends. Links of the signed-in server open photos, albums, spaces, people, memories; never a locked photo |
| 35 widgets | Merged 2026-12-03: random and memories widgets, fed by the app; a widget's photo opens in the viewer. Not in a device build while Xcode has no account (app groups) |
| 9c upload extension | Merged 2026-12-03 with `POST /assets/raw` on the server (declared as `rawUpload`; upstream: one line in `getFeatures`). Rules written after a complete sync, only on iOS 27, with full access and an upload key: **never offered while upload keys are off** (31), so 9b uploads. Never run on a device |
| 20 Library | Merged 2026-12-03: pinned row, shelves, lists of the database (favorites, videos, recently added and taken, archive, trash), trash emptied or restored through the server, the phone's albums |
| 32 device albums | Merged 2026-12-03: device albums to server albums, Organize now, uploads into albums as a follow-up; checked against Gallery 5.11, Gallery 5.2 and Immich 3.4.2 |
| 36 folders | Merged 2026-12-03 (36.1): tree, breadcrumbs, sort, viewer |
| 38 Spatial Scene, video moments | Merged 2026-12-03 (38.1, 38.2): depth from the server's map with the device's tilt (Core Motion, never sent), not under reduced motion; a video's people and their moments. Tilt only on a device |

## Working in parallel

The owner allows subagents for slices that need no input. Rules: own worktree and branch from `feat/native-ios`; own module folders (`Sources/<Module>`, `Tests/<Module>Tests`, found by themselves); add files to `CoreAPI` rather than editing `CoreAPI.swift`; never edit `HANDOVER.md`, the spec or another module, report instead; `swift test` green, each new rule broken once; commit on the branch, the main session merges. First wave (2026-12-01): 5 sign-in, 6a database, 3 and the grid on moving snapshots (4.3), 4 ledger and action matrix.

## Open after the wiring

- Fixed 2026-12-03: the viewer's controls were in the accessibility tree after all, but the list behind it was too (now hidden while the viewer is up), and its actions sat on the controller (now on the photo). The clock over a memory came from the toast window, always up and so deciding the status bar; it is now up only while a toast is. Not checked: real VoiceOver, Voice Control, a hardware keyboard (the simulator's test runner never delivers Escape or Delete).
- Bench UI tests `testInTheTrashThereIsNoStrip` and `testOfflineWhatNeedsTheServerIsDisabledAndAPhotoThatIsNotHereSaysSo` fail since before the wiring.
- Settings (29): endpoint switching (29.4) and the iCloud ids job not built; a reset keeps headers, client certificate and language. Once a timeline showed photos while sync status counted 0 server photos minutes earlier: not explained.
- Fixed 2026-12-03: three details sections never showed (People, text in the photo, albums it is in). Each drew nothing until it had read something and read only when drawn; the details now tell them of each photo (`ViewerDetailsSection.shown`), tested on a simulator by `PeopleStripTests` and `DetailsPartsTests`. No other view of the app has that shape.
- Nothing implements `PictureStore`: the viewer keeps no previews on the device.
- `SharedLinkCalls` wants `knowsSpaceLinks`, which `ServerFacts` lacks; the app uses "has spaces".
- A space's people come from the server (person sync is the owner's only; server streams for them are later work): the last list per account, space and filter is kept in `server_cache` and faces on disk (`KeptPeopleLists`, `KeptFaces`). View in timeline jumps by index; map options last a session; tile upload marks not wired (two `TileUpload` types).
- Public names in two modules (qualify where both are imported): BackupMark, InviteModel, Problem, Said, TileUpload. `CoreAPI.TileUpload` and FeaturePhotos' are different types, so tile marks are not wired.
- The bench needs `prototypes/native-ios/fx` although `project.yml` says optional.
- **Load-only test failures, open:** now and then a request to a local fake server gets no answer for the system's full 60 s (`aQuestionOfAnOAuthAttemptIsOverOnceSomeoneElseSignedIn`, earlier a fake-proxy and an upload test); `OrderTests.whatIsNotAheadAnyMoreIsNotFetched` explained 2026-12-03: a worker takes a photo from the ahead list just before it is replaced and asks for it after the rest was let go, so one photo per worker may still be fetched; the test allows that one. The fake-server stalls remain unexplained (2026-12-03: `aQuestionOfAnOAuthAttemptIsOverOnceSomeoneElseSignedIn` again in a full run, five of five alone in 0.03 s).

## Decided by the owner, 2026-12-03

- One design language, Liquid Glass (`UIDesign/Style.swift`): buttons by kind, three corners, one press, sheet bars; the accent everywhere (`Color.accentColor` draws system blue here).
- Navigation bar arranged by the user (Settings > Preferences > Navigation): Photos and Search fixed, Library removable (then in the account sheet), phone and iPad each their own; at most five tabs with the system's bar (beyond, iOS shows More); a bar of our own was declined.
- The Gallery mark (not the wordmark) at the top left of every tab's first page, at the same place on each.
- The account picture only on Photos and Library; photos in the server's trash give it no "!".
- No "Needs attention" page; Don't upload again for photos in the server's trash (Kept off the server undoes it).
- Photos deleted on the server: offered for deletion from the device in Backup, through iOS's confirmation; held back from upload until answered. `DeviceDeletionSwitch` stays off.
- Sign-in opens with Bloom, as Android. Search waits: the Android design is too plain; the owner prototypes it later.
- A personal test clone flips the personal bucket read-only (uploads 500 with AccessDenied) until `clone-personal.sh --down`.
- 2026-12-04: no "new network" question for a Tailscale address (100.64/10, fd7a:115c:a1e0::/48) while the device has one on a
  `utun` interface: the tunnel proves who answers, as https does (`Places.tunneled`). Chosen over an opt-in setting, which
  would have left everybody without the question. Account keys stay as before. A LAN address reached through a Tailscale
  subnet router is still asked for: nothing on the device tells that route apart from the café's network.
- The folded tab bar unfolds on our own spring (`BarUnfold`): the system snaps it open and has no call to animate that.

## Needs the owner, so skipped

| What | Why |
| --- | --- |
| 11's two weeks; 16d, 33, device half of 30.3 switched on | Built behind a switch that stays off (spec, slice 11) |
| 21's screens | Wait for the Android search design the owner has seen |
| 40.4 text search on the device | Not decided |
| Aspect-ratio search filter | Not decided |
| Approval of feel, device checks, TestFlight | Collected for the milestones |
| Viewer: sound | Automatic (follows the silent switch) until turned on, with a sound button Flutter lacks |
| Viewer: locked photos | Bar with share and the menu only (spec); the prototype shows more |
| Viewer: offline videos | Nothing is kept on the device yet |
| OAuth sheet | It shares Safari's cookies, as Flutter's does, so the next user may be signed in as the last one. Kept as Flutter; a private sheet would ask for the password each time |
| Device checks of 5 | Local network prompt and denial, fingerprint on Wi-Fi, VPN and cellular, a start before first unlock, certificate import, VoiceOver |
| Wording of the local network and photo permissions | English only so far |
| 7.8 | Needs the owner's device and one small Flutter change that shows its database export |
| Pushing, merging | Never without asking |
| Background thumbnails | Width 4 (about 45 min for 70,000 photos) or 6 to 8; the 1 GB default holds about 51,000 thumbnails |
| Space editors and others' photos | Server and web let them edit description, date, rating, tags and use the editor; Flutter only the owner. Details follow Flutter, the editor follows the server |
| Background upload only over https | A plain-http server or one with a client certificate backs up only while the app runs |
| Photo actions | The sixth button "More"; the trash toast saying the device copy stays; the photo library permission text |
| Memories | Video sound (muted now), swipe past the last photo, controls beside the island, a dark band while closing |
| Share upload key (31) | With it the extension sends by itself: an API key per device that may only upload, listed in the user's API keys, left on the server after sign-out until the next sign-in there (after an uninstall until deleted), sent as `x-api-key` which the system follows across redirects. Off for now |
| AirPlay | Spec 7 says Cast and no AirPlay button; still so? |
| Live Text default | On, as Apple's Photos |
| Endpoint switching (29.4) | Must fit "only addresses the user confirmed"; needs location and Wi-Fi information |
| Reset | Also clear headers and client certificate, as Flutter? |
| Space albums | Viewing them in read-only mode (hidden now); the web's per-member "hide from my timeline" |

## Surprises

- **Keychain:** the token is in the app's own group, extensions cannot read it. 9c, 31 and 35 hand each extension only what it needs.
- Hostile images: on Android a 100 MB interlaced PNG took 21 s to decode. Limit dimensions, bytes and time (13.8).
- SwiftUI has a `TimelineView`, so the grid's class is `GridView`. `Bench` and `bench` are one folder on this disk.
- Agents share the scratchpad: each uses a folder of its own.

- `LiveValue`: cancelling a reader while the value changes could hang for ever (fixed, with a test). PhotoKit is not called inside a cancellation handler.
- Xcode caches the package manifest too; `tools/build.sh` puts a hash of `modules.json` in the environment.
- `simctl privacy grant photos` still prompts; `tools/photo-library.sh` sets it in the simulator's database.
- A source rule forbids writing to the photo library anywhere; 16.6 (download) and 16d need a named exception each.
- Merging branches that close ledger rows: merge row by row (`status` closed on either side wins), never one side.

- **A hand-written continuation asks `Task.isCancelled` once.** Asked twice, it is resumed twice and the app ends; that happened in sign-out (`Later`, `LaterTests`) and explained a test run that vanished.
- **Open: memory of a first sync.** 232 MB took 55 to 84 MB with a pool per line and 84 to 277 without (release, taken in turns); under heavy load up to 458 with it. Not explained: probably `URLSession` holds more than a suspended task should while the database writes. No test holds the pool in place. To be measured on a device before a sync runs in the background (9).
- `URLSession` takes a chunked body without its last chunk as whole: only `SyncCompleteV1` proves a stream. It may drop bytes that arrive with a break; they are not acked and come again.
- **No artificial load, and few agents at a time:** the Mac is shared with the owner and the Android session.

- Run `CoreHTTPTests` with `--no-parallel`: they use real connections with 1.5 s limits, and at a load of 130 eight of them fail in parallel and none in series. Read such a failure before calling it load: the question is whether something was **sent**.
- `JSONSerialization` follows depth until the stack ends: any server could crash the app. `parsedJSON` in `CoreModel`, and a source rule.
- A session ends on a 401 only if it is the server's own (`X-Correlation-ID`, which Gallery and stock set on every error). Behind a proxy that strips it, an ended session looks unreachable.
- Answers are limited (1 MB sign-in, 128 MB JSON, 256 MB media): 6, 7, 13 and 16 must stream what is larger.
- `AppBase.clear` and the install marker do not know the database's folder yet: when 6 is wired.

- **`URLSession` sends a broken GET again by itself, twice, on new connections.** Nothing turns it off. Mitigated (changes of network and session cancel what runs, the background cancels plain-http GETs, answers from another network are not believed); milliseconds remain. A token reached a wrong server only over plain http, with the network changed within 1 to 5 ms and the app not yet told. **No relay** (a loopback port every app can reach, all bytes copied, rebuilt after each suspension). Second round: forbid cellular per request where the address was verified on Wi-Fi.
- `NWPath` has no DNS servers: the network fingerprint is gateways and subnet.
- A locked keychain fails the start instead of ending the session: iOS may start the app before the first unlock.
- Building without signing gives no entitlements; build ad hoc (`CODE_SIGN_IDENTITY=-`) to use the app on a simulator.
- Without `CFBundleLocalizations` the system mirrors nothing.
- A stock server is compared with the Immich this app is based on (`ImmichVersion` in project.yml), a Gallery one with the Gallery version.
- Immich 2 marks its errors with `x-immich-cid`, later ones with `X-Correlation-ID`.

- **SwiftPM caches the manifest.** A new `Tests/<X>Tests` folder is not seen and `swift test` passes without running it. Always `--manifest-cache none`, and check that the suite appears.
- `fullfsync` is on: `synchronous=FULL` alone stays in an Apple drive's cache. A commit costs about 4 ms.
- Foundation's calendar is Julian before 1582, Dart's is not: do not parse server times with `ISO8601FormatStyle`.
- Test and build timing on the Mac is worthless while agents and the Android session build (load 50).

- **`DeletePlan` and `LockPlan` list device photos. Nothing may act on them before slice 11:** 16 puts one switch, off and not in the app's settings, between those plans and PhotoKit, with a test that no path around it exists.
- Download is offered as Flutter does (also with a device copy) and acts only on photos without one (16.6).
- The cleanup probe reads `.gone`, `.forbidden` and `.unsupported` as a lasting no, so the transport must map 404 to one of them (5).
- `viewer-eligibility.json` has 17,920 rows; Android's README says 14,336.

- Swift compares strings by meaning, Dart and Kotlin by UTF-16 unit. Use `utf16Order` wherever order or matching must be the same in all apps.
- The shared fixtures let four breakages of `collection_sort` through; `CollectionSortTests` has them. Try breaking each ported rule once.
- Absent results in fixtures are `{"index": null}`, not null.
- `#require` cannot be nested.
- Android found that held-back sync types still completed a sync, **and that during a reset the sweep could delete rows of types that were not sent again**. 6 must not sweep a type it held back.
- The worktree guard refuses long shell commands; write a script to a file and run it.
- Slices built in parallel declared the same type names (`PhotoFacts`, `ServerPictures`, `AlbumMember`): renamed at merge to `PhotoDetails`, `ViewerServerPictures`, `AlbumRelation`. Run a duplicate check after each merge.
- Agents stop processes only by their own PID, never by name: a `pkill -f mutate.py` once hit other sessions' runs. A killed mutation run leaves its broken line (the original is only in memory); every rule list was checked against the merged code on 2026-12-03.
- Test servers of `gallery-android/tools/testserver.sh`: name the set `ios-…` and run `down` after use, or two sessions share one server.
- Tests that pass alone and fail under load were mostly the tests' timing: wait for what is checked, not for what comes before it.
- The upload spike's receiver (port 8899) may still run on the Mac, and the Upload Spike app on the owner's iPad sends every new photo to it until it is deleted.
