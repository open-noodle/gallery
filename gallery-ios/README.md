# Gallery for iOS

The native iOS and iPadOS app (Swift, SwiftUI), built to replace the Flutter app in `mobile/`. The rules it shares with the
Android app (one change in both apps, shared fixtures, shared strings, CI) are in the repository's `AGENTS.md`, "Native
apps".

## Layout

- `Package.swift` builds every module from `modules.json`, which says what each module may import. `Core*`, `ShareHandOver`
  and `GalleryStrings` are plain (Foundation and a few system frameworks, no UI) and run on the Mac; `UI*`, `Gallery*` and
  `Feature*` are the screens. `Tests/GraphTests` holds the graph and the source rules (for example: only
  `GalleryPhotos/PhotoDeleter.swift` deletes from the photo library, JSON is read only through `parsedJSON`).
- `project.yml` (XcodeGen) makes `GalleryPreview.xcodeproj`: the app (`App/`), its three extensions (`Extensions/`: share,
  widgets, background upload), the bench (`Bench/`) and the simulator-only test hosts (`SimulatorTests/`).
- `Sources/CoreREST/Generated` and `Sources/GalleryStrings/Generated` are generated from `open-api/` and the merged strings
  of `i18n/gallery/`, and
  the SQLite amalgamation is fetched (`Sources/CSQLite/README.md`); none of them is in git.
- `fixtures/` holds the iOS-only fixtures, `parity/` the ledger of which Flutter test each Swift test stands for, `Bench/`
  the grid benchmark and soak runs.

## Build and test

```bash
cd gallery-ios
node tools/openapi.mjs && node tools/strings.mjs && node tools/fetch-sqlite.mjs   # generated and fetched sources
swift test --manifest-cache none --no-parallel   # core, fixtures, module graph, source rules; on the Mac
tools/build.sh [GalleryPreview ...]               # generates the project and builds for the simulator
```

Without a Mac, `swift test --manifest-cache none --no-parallel` alone, in a `swift:6.4.4` container, builds and tests `CoreModel`,
`CoreAPI`, the shared cases, the module graph and the source rules (`Package.swift`, `#if os(Linux)`). It needs nothing generated,
and CI runs it on every pull request that touches the app or the shared cases ("Rules on Linux"). Code in those two modules has to build there: Foundation is
another one, without CFBoolean for example (`isJSONFlag`).

- Always pass `--manifest-cache none`: SwiftPM caches the manifest, so a new `Tests/<X>Tests` folder is otherwise not seen
  and `swift test` passes without running it. Check that a new suite appears in the output. Xcode caches it too;
  `tools/build.sh` puts a hash of `modules.json` in the environment for that reason.
- `CoreHTTPTests` use real connections with short limits: run them with `--no-parallel`. Before calling a failure "load",
  check whether the request was sent at all.
- CI ("Gallery iOS") skips the suites in `tools/slow-suites.txt` and the seeded backup kills; those run nightly ("Gallery
  iOS backup kills"). Run them locally before changing sync, HTTP or backup.
- Tests against real servers (`SyncEndToEndTests`, `SearchFlow*ServerTests` and others) use
  `gallery-android/tools/testserver.sh`: `GNA_SET=ios-<name> GNA_PORT_OFFSET=1100 … up`, then
  `GNA_SET=ios-<name> GNA_TESTSERVERS=1100 swift test`, and `down` afterwards, so two sessions never share a server.
- Screen tests need a simulator: `tools/test-sim.sh` makes the one they are measured on, `tools/grid-tests.sh SIM
  [BenchTests|BenchDrive/...]` runs the bench's UI tests (`WORKERS=4` on clones), `tools/photo-library.sh SIM` the tests
  that change a photo library (it sets the permission in the simulator's database, since `simctl privacy grant photos` still
  prompts). `tools/drive.sh` plays touches and takes screenshots. To run the app on a simulator, build it ad hoc
  (`CODE_SIGN_IDENTITY=-`): without signing it has no entitlements.
- Benchmarks and soak runs: `Bench/README.md`. Parity ledger: `parity/README.md`.

## Identity and release

`Config/Signing.xcconfig` decides which app is built. By default it is the preview, `de.opennoodle.gallery.preview`, named
"Gallery Preview", which installs beside the Flutter app and answers only its own URL scheme. `GALLERY_IDENTITY=gallery`
builds the real app, `de.opennoodle.gallery`, named "Noodle Gallery", with the Flutter app's app group and URL schemes, so it
is the next build of the same TestFlight and App Store record. `DEVELOPMENT_TEAM` there is the team that owns that record;
`Config/Signing.local.xcconfig` (not in git) may override any setting.

Releases go through "Release Gallery Native Mobile" (`.github/workflows/gallery-release-native-mobile.yml`): it archives
with `GALLERY_IDENTITY=gallery` and uploads to TestFlight. The version must not be below the last Flutter build's in the
store. Promoting a build to the App Store is manual.

## Decisions

- **Navigation bar:** arranged by the user (Settings > Preferences > Navigation), separately on phone and iPad. Photos and
  Search are always there; the Library can be removed (the account sheet then leads to it). Never arranged, both show
  Photos, Albums, Spaces, Collections (the Library) and Search; Spaces is left out on a server without spaces. The system's
  tab bar holds at most five before iOS adds More; a bar of our own was declined. The folded bar unfolds on our own spring
  (`BarUnfold`), since the system snaps it open and offers no call to animate that.
- **One design language,** Liquid Glass, in `UIDesign/Style.swift`: buttons by kind, three corner radii, one press style.
- **Deleting from the device:** `DeviceDeletionSwitch.isOn` (in `CoreAPI/Mutations.swift`) is the one switch between every
  plan that lists device photos and PhotoKit; `false` turns all of it off. Photos deleted on the server are offered for
  deletion from the device in Backup, through iOS's own confirmation, and held back from upload until answered.
- **Bursts:** every frame is indexed and backed up, and the frames become one stack on the server under the one Photos shows.
  On the device the app shows a burst as Photos does. Deleting its cover deletes every frame, so Free up space lets a cover go
  only when the server has them all, and never under limited access (`specs/2026-12-28-ios-burst-backup-design.md`).
- **Upload keys** (`ShareUploadKeys.isOn`, on): where the share extension may send by itself (https, no client certificate,
  no proxy cookies, no password in the address), the app makes an API key for this device that may only upload. It is
  listed in the user's API keys ("Gallery uploads from iPad 1a2b3c4d"), sent as `x-api-key`, replaced at the next sign-in on
  that server and otherwise left there after sign-out or uninstall. The account's token never leaves the app's keychain
  group. Without a key, the extension hands its files over and the app sends them.
- **Background upload extension** (iOS 27): offered only with an upload key, full photo access, a complete sync and a server
  that declares `rawUpload`; otherwise background backup uses the app's own background session.
- **The system's background session** is used only over https without client certificate or proxy cookies, because the
  system follows redirects by itself. A plain-http server, or one that needs a client certificate, backs up only while the
  app runs.
- **Tailscale:** no "new network" question for a Tailscale address (100.64/10, fd7a:115c:a1e0::/48) while the device has a
  `utun` interface with one (`Places.tunneled`): the tunnel proves who answers, as https does. A LAN address reached through
  a Tailscale subnet router is still asked about, since nothing on the device tells that route apart from another network.
- **OAuth** uses a sheet that shares Safari's cookies, as Flutter does; a private sheet would ask for the password every time.
- **Cast:** Google Cast through our own client, no AirPlay. Receivers present certificates no authority signs, so
  `NetworkCast.swift` (and only it) accepts them. A locked photo is never cast.
- **Locked folder PIN:** kept only with Face ID or Touch ID, in the keychain behind `.biometryCurrentSet`, this device only,
  never synced.
- **Live Text** is on by default, as in Apple's Photos. Where it finds text it owns the photo, and the server's OCR boxes hide.
- **A space's people** come from the server (person sync covers only the account's own people). The last list per account, space
  and filter is kept in `server_cache` and faces on disk (`KeptPeopleLists`, `KeptFaces`) for offline use.
- **Sessions:** a 401 ends a session only when it is the server's own: its correlation id (`X-Correlation-ID`, `x-immich-cid`
  on Immich 2, or in the body) or "Invalid user token". A proxy's 401 does not sign anyone out.
- **Which server it is** is decided in one place, `ServerKind`, by what `GET /server/features` says and never by a version
  number: Immich will reach numbers that a Gallery has. While its features were not read, nothing of Gallery's is offered or
  asked for. What each release can do is in `gallery-android/fixtures/server_facts`, which both apps replay.
- **Server versions:** a stock server is compared with the Immich version this app is based on (`ImmichVersion` in
  `project.yml`), a Gallery server with the Gallery version.
- **Changing photos, people and the account** goes by `PATCH`, which every Gallery from 5.0.0 and Immich from 3.0 has: Immich
  removes the `PUT` calls of the same paths in version 5. Older servers refuse these changes.

## Platform pitfalls

- `URLSession` resends a failed GET by itself on new connections and nothing turns it off. Network and session changes
  cancel what is running, the background cancels plain-http GETs, and answers from another network are not believed.
- `URLSession` accepts a chunked body that lacks its last chunk as complete: only `SyncCompleteV1` proves a sync stream ended.
- The local network permission cannot be asked for, and a connection looks the same while iOS is asking as after "Don't Allow"
  (`LocalNetwork` in `CoreHTTP`). The app stays active under the question on some devices; what it sees is that it becomes
  active again once it is answered, and that the system then opens a held connection itself if the answer was yes.
- `NWPath` exposes no DNS servers: the network fingerprint is gateways and subnet.
- `JSONSerialization` recurses until the stack ends, so any server could crash the app: use `parsedJSON` (`CoreModel`).
- Foundation's calendar is Julian before 1582 and Dart's is not: server times are parsed by hand, never with
  `ISO8601FormatStyle`.
- Swift compares strings by grapheme, Dart and Kotlin by UTF-16 unit: use `utf16Order` wherever order or matching must
  agree across the apps, and `unicodeScalars` where a word typed halfway must match (Hindi or Thai: a vowel sign that is not typed
  yet is part of the same `Character`).
- A hand-written continuation must check `Task.isCancelled` once; checked twice, it can be resumed twice and the app ends
  (`Later` in `CoreHTTP`).
- `synchronous=FULL` alone leaves a commit in an Apple drive's cache: `fullfsync` is on (about 4 ms per commit).
- A locked keychain fails the start rather than ending the session: iOS may start the app before the first unlock.
- Without `CFBundleLocalizations` the system mirrors nothing for right-to-left languages.
- Fixtures: an absent result is `{"index": null}`, not `null`. Port a fixture rule, then break it once to see a test fail:
  the shared fixtures let several `collection_sort` breakages through (`CollectionSortTests` covers them).
- Tests that pass alone and fail under load were mostly timing: wait for what is checked, not for what comes before it.

## Known issues

- **Upload progress under load:** about one run in 60 of `theBodyArrivesWholeWithItsLengthAndEverythingTheSessionCarries`, with
  the machine busy, the last progress report is short of the whole body although the body arrived whole. Not yet looked into.
  The fake servers no longer stall under load: every connection of theirs is started with `NWConnection.begin(on:)` and every
  connection they make onward with `NWConnection.open` (`Tests/CoreHTTPTests/Support/LocalServer.swift`, where the reasons are).
- **Memory of a first sync** varies widely between runs on a busy Mac (`SyncScaleTests` records it as a known issue);
  probably `URLSession` holding more than it should while the database writes. Not yet measured on a device.
- Upload marks on grid tiles are not wired: `CoreAPI.TileUpload` and `FeaturePhotos.TileUpload` are two different types.
  Other names exist in two modules too (`BackupMark`, `InviteModel`, `Problem`, `Said`); qualify them where both are imported.

## Device checks before a release

What a simulator or the Mac cannot show; run on an iPhone and an iPad from a TestFlight build.

- Backup: the background upload extension (with a `rawUpload` server: Live Photo video then photo, a refusal retried once,
  Wi-Fi only, iCloud-only photos, sign-out cancels); launch in the background after the app was ended (refresh, processing,
  background-session wake-up) with the run ending inside iOS's time; continued task while locked, in Low Power Mode and
  cancelled by the user; hours on battery; cellular.
- Sign-in and network: the local network prompt, its denial and recovery; the network fingerprint on Wi-Fi, VPN, cellular
  and a hotspot; a start before the first unlock after a reboot; certificate import; OAuth; sharing the log; the keychain
  after uninstall and reinstall and after a restore.
- Library: the first index and hashing of a large library (speed, energy, iCloud downloads, free space, bursts, RAW,
  edited Live Photos), limited access and its picker, and hashes equal to the Flutter app's for the same library; memory
  of a first sync, in front and in the background.
- Viewer and grid: the grid benchmark at 120 Hz with `xctrace` hitches (`Bench/README.md`); the feel of opening, closing
  and zoom; HDR, Live Photos, haptics, the silent switch; Visual Look Up and Live Text timing; spatial tilt.
- Locked folder: a newly enrolled face invalidates the PIN; nothing of a locked photo in the app switcher.
- Widgets in a signed build (app groups); Cast against a real receiver.
- Accessibility: VoiceOver, Voice Control, a hardware keyboard (the simulator's test runner never delivers Escape or
  Delete), pointer, Stage Manager.
