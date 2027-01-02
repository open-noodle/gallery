# Gallery for Android, native

The native Android app: Kotlin, Compose, a custom-drawn timeline. Built here it installs beside the
Flutter app as `de.opennoodle.gallery.preview` (`.debug` for debug builds). The release (`.github/workflows/gallery-release-native-mobile.yml`)
builds it as `de.opennoodle.gallery`, the Flutter app's id, signed with the Flutter app's upload key, so that a tester's next update is
this app.

## Build

Needs JDK 21, Node, Python 3.11 and `jq` on the PATH (mise provides the first two), and an Android SDK in `ANDROID_HOME`.

| | |
| --- | --- |
| `./gradlew assembleDebug` | debug app |
| `./gradlew check assembleDebug assembleRelease compileDebugAndroidTestKotlin` | the full gate, what CI runs |
| `mise //gallery-android:smoke` | smoke test on the connected device |
| `./gradlew :app:generateReleaseBaselineProfile` | refresh the Baseline and Startup Profiles on a device |
| `mise //gallery-android:startup` | cold start of the release build on the connected device (Macrobenchmark) |
| `./gradlew :core:db:test --tests '*BenchmarkTest*' -Pbenchmark` | the database's numbers on this machine |
| `./gradlew :core:db-bench:connectedReleaseAndroidTest` | the same on the connected device, in the log under `GalleryDb` |
| `./gradlew :app:recordApkSize -Plabel=NAME` | add the release size to `bench/apk-size.tsv` |
| `tools/testserver.sh up` | throwaway servers: current Gallery, an older one, stock Immich, each with an identity provider |
| `mise //gallery-android:e2e` | sign-in against those servers on the emulator `ANDROID_SERIAL` names |
| `GNA_TESTSERVERS=1 ./gradlew :core:rest:test :core:sync:test :core:backup:test` | sign-in, sync and backup against the same servers, without a device |
| `./gradlew :core:sync:scaleTest` | syncs of 100,000 and more photos in little memory, with their numbers |
| `./gradlew check -Pscale` | the slower tier as well, as the nightly workflow runs it: `scaleTest` and the wall-clock bounds of `PureBenchmark`, which otherwise run their bodies once |
| `tools/device-index.sh` | the device index on the emulator `ANDROID_SERIAL` names: the real media store, permissions taken away, deaths, a reboot, a rebuilt store; `numbers 20000` for timings. Empties its camera folder |
| `tools/device-backup.sh` | backup on the emulator `ANDROID_SERIAL` names: the real media store, edits, a kill in the middle of an upload. `GNA_VARIANT` is the server |
| `./gradlew :core:backup:test --tests '*FaultTest*' -Pruns=1000` | more random worlds of failures; `-Pseed=…` is one of them again, `-Pfirst=…` where they begin |
| `./gradlew :core:backup:test --tests '*FaultMatrixTest*' -Pfault="a reboot"` | one named fault at every moment of a backup; without `-Pfault` all of them, at two moments each, with `-Pruns` at every one |
| `tools/device-background.py emulator-5720 [step …]` | background backup on an emulator of one's own (Android 11, 14, 16): app closed, left, reboot, doze, networks, charger, force stop, hibernation, a video too large for a job (`too_large`, about 25 min). On a phone only what changes nothing |
| `tools/offline-day.py emulator-5720` | a day without the server: photos taken, edited and deleted, the app killed, the phone rebooted, then the server back |
| `tools/overnight.sh prepare\|status\|collect\|clean` | a night on battery on a real phone (`docs/overnight.md`) |
| `tools/soak-report take\|show` | two weeks of daily use on a real phone (`docs/soak.md`) |
| `GNA_PORT_OFFSET=… tools/record_collections.py` | what the three test servers answer about albums and spaces: `contracts/collections`, for the contract tests |
| `GNA_PORT_OFFSET=… tools/record_sharing.py` | the same about shared links, partners and activity: `contracts/sharing` |
| `GNA_SET=… GNA_PORT_OFFSET=… tools/record_people.py` | the same of people, whom it makes itself: `contracts/people` |
| `GNA_SET=… GNA_PORT_OFFSET=… tools/record_locked.py` | the same about PIN, elevation and locked photos: `contracts/locked` |
| `GNA_SET=… GNA_PORT_OFFSET=… tools/record_folders.py` | the same of folders and their photos: `contracts/folders` |
| `./gradlew :core:device:test -Psequences=3000` | more random sequences of what can happen to a phone |
| `./gradlew :core:device:test --tests '*BenchmarkTest*' -Pbenchmark` | a scan of 50,000 |
| `tools/compare-flutter.sh export.sqlite` | checksums and album choices of the debug app on the connected phone against an exported Flutter database |

A release build is signed with `GALLERY_PREVIEW_KEYSTORE`, `GALLERY_PREVIEW_KEYSTORE_PASSWORD`, `GALLERY_PREVIEW_KEY_ALIAS`
and `GALLERY_PREVIEW_KEY_PASSWORD`, or with the debug key when the first is unset. `GALLERY_ANDROID_APPLICATION_ID`,
`GALLERY_ANDROID_VERSION_NAME` and `GALLERY_ANDROID_VERSION_CODE` set the id and version; a build under another id than the
preview's is refused without its key. Without a version name a build gets the newest Gallery release's, from its tag
(`branding/scripts/latest-version.sh`). The app compares its version with its server's.

The recordings in `contracts/` stay as they were made; those of older servers show that the app still works with them. `RecordedCallsTest`
holds the ones of the current Gallery against `open-api/immich-openapi-specs.json`: after an Immich update it names each call that is
gone, each field no longer taken or answered and each new required one. What does no harm is listed there with the reason. It does not see
calls that were never recorded. One thing in them was changed by hand: `PATCH /assets` in `contracts/locked` was recorded as `PUT`, which the
servers they came from answer in the same way (`asset.controller.ts`), and which Immich removes in version 5.

## Performance gate

CI does not run or ask for this: it needs the two devices, so a pull request is not held up by it. Run it by hand when a change
could make scrolling, pictures or motion slower.

```bash
tools/bench.py TAG SERIAL [SERIAL...]   # three runs on each device, after the last commit that changes code
tools/compare.py check TAG              # budgets, and regressions beyond the noise
git add bench/results/TAG
tools/compare.py ci --base main         # whether the branch has the results its changes ask for, and they pass
```

- **The tag** is any new name, such as the branch's. `ci` reads every tag whose results the
  branch adds or changes, and counts one when it measured the covered code as it is at the branch's head, whatever its name. Never
  write into the baseline's tag (`[gate] baseline` in `bench/budgets.toml`): `ci` fails a branch that edits its base's baseline.
- **Time:** three runs on a phone and a tablet take about an hour, more when a run fails and is retried
  (`--retries 1`). Write the serials out: in zsh an unquoted `$D` holding two serials is one argument.
- **Only a whole run counts.** `--only SCENE` is for looking; `ci` never accepts it, so a scene that failed is measured
  again with all the others.
- **When `check` fails**, it is a regression until a control says otherwise. Build the base commit in a worktree of its own and
  measure it on the same day and the same devices as the head (`--only` with the failing scenes is enough for the control). If the
  base misses the same way, the day or the device moved: then raise the scene's `[phone.known."…"]` / `[tablet.known."…"]` entry,
  with its `until`, or move the baseline with a dated reason in `budgets.toml`. Peak memory (`pss`) is one sample of the syncing
  scenes and moves by tens of MB between runs of one build (on the phone up to 70 MB within an hour).
  A limit is never raised to fit without such a control.

- Devices are plugged in, unlocked and left alone. A locked screen, a touch, a crash, a missing scene or a throttling device
  is an error (`run-N.failed.txt`, which git ignores), never a result. The run counts allocations in a third pass, which says nothing about time.
- `bench/budgets.toml` holds the budgets and which code needs results (`bench/README.md`), `bench/noise.toml` how far two medians
  of three of one build are apart (`tools/compare.py noise TAG`, ten runs), `bench/results/TAG/MODEL/` the runs.
- Results are tied to the content of the covered paths, so they survive a rebase and not a change to the code. Builds with
  uncommitted changes, `--only` and `--extra` are for looking and do not count in `ci`; `--apk` counts only beside runs of
  the same tag that built the same bytes.
- **Known problems of the tools**, causes not found:
  - A run has installed a host APK built before the last change. Every run's first line has the sha256 of the APK it measured: compare it
    with `bench/host/build/outputs/apk/release/host-release.apk`, or build `:bench:host:assembleRelease` yourself and pass `--apk`.
  - A serial that is no device stops `bench.py` with an `IndexError` in `size_class`, and it still exits 0: read its output, not
    its status.
  - `--only syncing` fails with a `NullPointerException` in `EditorBench` (`editor.opened!!`).
  - On a tablet, `--only` runs often lose about 25 frame reports and fail; `--retries` gets past it.
- `bench/probe` is the harness and knows no screen: a screen gives it a `SceneProvider`. `bench/host` is the app it
  measures: the real grid with a made-up index, and the shell. `adb shell am start -n de.opennoodle.gallery.bench.host/.HostActivity` opens it to play with.
- `bench/pure`: `PureBenchmark` times pure code in JVM tests, in CI (example: `RedactionBenchmark`).
- JankStats logs one line per visit to an activity under `gallery-jank`, in debug builds and in
  `:app:installBenchmarkRelease -Pgallery.probe`. Nothing is stored or sent, and no release contains it.

## The real app over a large library

`tools/bench.py` above says which drawing change made something slower, in an app put together for it. This one says what a user
gets: the build that ships, driven by touch, over 200,000 photos on a throwaway server. It compares any builds since v6.0.1 and needs
no upkeep for a new screen, only when a step it takes has moved. CI does not run it. **How to run it, step by step:
`tools/realbench/README.md`.**

```bash
uv run --with pillow --with piexif tools/realbench/library.py up          # once: makes the library, a few minutes
tools/realbench/run.py SERIAL v6.0.1 HEAD v6.0.1                          # about half an hour a build
tools/realbench/run.py SERIAL v6.1.0   # with REALBENCH_SERVER=2 in front: beside a run on another device
tools/realbench/report.py bench/real-results/DATE/MODEL                   # a table; add it to the pull request
```

- It installs `de.opennoodle.gallery.preview` over what is there and **clears its data**. The store app is never touched. The device is
  plugged in, unlocked and left alone, and the computer does nothing else: the server runs on it.
- Name the build to compare with twice, first and last. How far its two measurements are apart is the noise; less than 5 % is never
  called a difference.
- First sync, cold start, fling, scrub, a photo with its details, a filter, a file name, the map, a place, a person, an album of
  10,000, a space of 20,000, a memory, and favorites, trash and folders: `bench/src/…/RealAppBenchmark.kt`. Each checks what it reached and fails with the tags it saw instead. It uses only tags that v6.0.1 has too, or older builds cannot be measured.
- `--trial` takes one pass, on an emulator too, to see whether a changed step works; `--traces FOLDER` keeps the Perfetto traces.
- The library comes from a seed and is kept in `~/.cache/gallery-realbench` with the builds. Raise its `VERSION` with a change
  to `library.py` or `pictures.py`: results of two versions cannot be compared. `library.py down` removes the server.
- Xiaomi's Android asks on the screen before each install over USB, and gives up after a few seconds: accept both, the app and the driver.
- iOS is measured over the same library: `../gallery-ios/Bench/README.md`.

## Rules the build enforces

- **Modules** (`moduleGraphCheck`): the edges between modules, listed in `build-logic`'s `ModuleGraph`. `core:model`, `core:api`,
  `core:http`, `core:db`, `core:device`, `core:sync` and `core:backup` hold
  no Android code; `core:db` and `core:backup` may use `androidx.sqlite`, which is not Android's.
- **Motion** (`motionCheck`): springs, durations and haptics come from `ui:motion`.
- **Android 11** (`androidApiCheck`): the plain modules compile against a JDK; nothing they call may be missing on API 30.
- **No harness in a release** (`releaseContentsCheckRelease`): neither the benchmark harness nor JankStats.
- **16 KB pages** (`nativeAlignmentCheckRelease`), Android lint and compiler warnings as errors.
- **Strings**: `tr(S.some_key)`. `S` is generated from the merged and branded `i18n/`, so a missing key does not compile.
  New strings go in `i18n/gallery/` (see `AGENTS.md`, i18n), never in `res/values`.

## People

`CollectionsPort.people`. A person is a `PersonRef`: the viewer's own (synced, with faces of their own photos only) or, with a space,
the profile of it, which only the server knows. The two have ids, pictures and edits of their own; `personAccess` says who may edit.
`peopleList` decides what a page shows of the server's last list, the viewer's own people and the filter. Every list of people has
the topic `CollectionTopics.PEOPLE`: a new one joins it, and `people.again()` reads those that somebody looks at.

`feature:people` has the pages. `PeopleShelf` is for the Library: the app passes it in as a slot, with `rememberPeopleShelf`, and
calls `again()` when the tab is tapped. `PersonGrid` is where a person's photos are drawn: the app hands in the timeline's grid
(`PersonTimelineGrid`).
The space page opens `Route.SpacePeople` where `SpaceOperation.ViewPeople` allows it.

## What a server sends

Not trusted, whoever it is. `HttpTransport`, `Discovery` and `fetchMedia` bound the size of an answer (`Most`) and the depth of its
JSON (`ServerJson`); whoever reads a body another way does the same. Text of a server's goes to a screen, a notification or a log
through `ServerText`. Saved state holds no secret (`SignIn.withoutPassword`). Attacks: the tests named `Hostile…`.

## Database

`core:db` is SQL over the bundled SQLite: a thin layer of our own over `androidx.sqlite`, so any SQL runs (partial unique indexes, `WITHOUT ROWID`, the Space timeline's query) and the same SQLite runs on the phone and the JVM.
A schema change is a new `schema/N.sql`, never an edit of one that shipped, plus its frozen copy in `src/test/resources`; the
test prints it. A remote table is also an entry of `RemoteTable`.

## Sync

`core:sync` holds the rules of sync. `SyncEntity` names every type with how its line is read, so a new one is one entry, and
`SyncEntityTest` fails while the server has a type or field that is not there. `SyncRequest` names what brings it; which are asked
for is `requestTypes`. `SyncDeathTest` ends the process at every step and needs no change for a new type.

What any core has to do is in `testing:conformance`, said with ports only; `Category(Fork::class)` marks what only
Gallery needs. Streams recorded from the Flutter app: `fixtures/sync`.

## Device index

`core:device` decides which files are indexed and hashed, and holds no Android code; `core:media` reads the phone for it and
`core:db` keeps the rows, both behind ports of `core:api`. Its tests run on the JVM against the real database and `Phone`, which has
the media store's habits as they were measured. A rule about the store itself is tested in `core:media` on an emulator.

## Backup

`core:backup` is the uploader. It sees the core through `BackupFacts` and the other ports, and keeps `backup.sqlite`, the journal
of what cannot be derived (schema: `schema/N.sql`, as in `core:db`). The plan is derived anew each time (`UploadQueue`); what
"backed up" means (`Standing`) and what is in the way of all photos (`Gate`) are pure functions with every combination tested.
`BackupEngine.run(reason, budget)` is what a screen, a job or a service calls, and says why it stopped.

- Backup's first run suggests the phone's camera folders (`DCIM/Camera` and folders named as cameras name theirs, `isCameraFolder`)
  as long as no album is chosen (`suggestion`).
- A file that jobs were stopped in twice while sending it (`CUTS`, usually a large video) is left to a run that may take long
  (`Transfer` or `Service`); jobs go on with the others.

`Steps` is told of every write to the journal and of every phase of a request: `DeathTest` ends the process at each, `FaultTest`
does everything at once. A new write or request needs no change there. `Cloud` is the server both run against, `App` all of the app
but its screens. Debug builds also take commands from the shell: `BackupReceiver` and `ControlReceiver`.

## Device albums into server albums

`LinkedAlbums` (`BackupSettings.syncAlbums`, off): each chosen device album goes into an album of the user's own of the same
name, made when there is none. The link is in the journal (`album_link`), so a reset of sync keeps it; an upload goes in as its
follow-up, what the server has from elsewhere when the engine prepares (at most hourly) or on "Organize into albums". Nothing is taken
out of an album, and what the user took out is not put back (`album_added`). Two devices that make an album at once settle on the
oldest and delete their own while it is empty. A deleted server album unlinks; it is made again only when the user chooses albums or
turns this on. The screens start it through `OrganizeRun`. `LinkedAlbumsDeathTest` ends the process at every step.

## Background backup

`Schedule` says which jobs there are and when (pure, every combination tested); `BackgroundBackup` is what each of them does and what
Android's callbacks mean; `app/background` is Android's side of it and decides nothing. They are JobScheduler's own jobs: WorkManager
has no transfers, and its network constraint wants the internet.

| Job | Begins | Does |
| --- | --- | --- |
| `Upload` | when uploading begins while the app is visible, and whenever something waits | holds the uploader, so leaving the app makes no gap |
| `Transfer` (14+), `Service` | `backUpNow()`, or backup turned on with many photos waiting | the same, for hours; a refusal falls back to `Upload` |
| `NewPhotos` | a photo, after the user's delay | hands on to `Upload`, and puts itself again as its last act |
| `Periodic`, `Charging` | every 6 h, every hour on the charger; survive a reboot | the same as `Upload`; with backup off only sync and checksums |

- **A job that is put while it runs is ended, and a periodic one begins its period anew**: `Schedule.changes` never does either.
- A job with a network wants `INTERNET`, not `VALIDATED`, and allows a VPN, which a `NetworkRequest` excludes unless told. `NewPhotos` wants
  one too although it needs none: Android 16 lets jobs without a network wait for others (measured: not begun after 3.7 min against 1 s).
- Every run is in the journal (`run`), with what ended it: `BackgroundBackup.report()`, the device page, the log.
- While `Service` runs, `Upload` waits ten minutes ahead of it and is put off again and again: a service whose process was killed begins not again.
- `GlobalReason.Paused` and `NotCharging` are new reasons; a pause ends by itself.
- `Android` in the tests is the job scheduler with its measured habits. `BackgroundDeathTest` ends the process at every step of a job,
  `FaultMatrixTest` does every named fault at every moment, `FaultTest` everything at once. The nightly workflow does more of each.
- `./gradlew :app:assembleRelease -Pgallery.control` is the release with `ControlReceiver`, for the shell alone.

**Play.** No service in the foreground from Android 14 on (the component is switched off there, `FOREGROUND_SERVICE` ends with 33 and there is
no `FOREGROUND_SERVICE_DATA_SYNC`), so there is nothing to declare for it. Transfers begin only by the user's doing: "Back up now", or
turning backup on. Automatic backup uses regular jobs. Not asked for: exact alarms, wake locks of our own, exemption from battery optimization
(its state is only read; the app's settings may link to Android's page). `RUN_USER_INITIATED_JOBS`, `RECEIVE_BOOT_COMPLETED` and
`POST_NOTIFICATIONS` need no declaration; photos and videos do ("core functionality: backup").

## Backup screens

`feature:backup` says what backup does. `say(Situation)` is the one sentence, a pure function over what the engine, the device index
and Android report; `SayTest` goes through every combination and holds that nothing pending is ever called backed up, and
`src/test/resources/said.txt` is every state in words. `problems` are the cards, `mark` the account picture, `notice` and
`staleNotice` what is told outside the app: photos waiting (unreadable ones included, since they are not backed up either) for
longer than `STALE_AFTER` (three days) since backup was last whole or turned on, and the end of the session, which no upload may live to report.
Strings are chosen in `Words.kt`.

A new state is an entry in `src/debug`'s `States` or `Pages`: it is then in the gallery of states
(`adb shell am start -n de.opennoodle.gallery.preview.debug/de.opennoodle.gallery.app.BackupGalleryActivity`), in the
pictures of every setup and, for the status, in `said.txt`. The app gathers the situation in `BackupScreens` and does
what the pages ask for in `BackupPages`. Sign-in (`feature:connect`) is drawn from the same steps (`ui:design`'s `Steps`).

## Shell

`feature:shell` shows what the features register and knows none of it. A feature changes `app/Registry.kt` and `Destination` in
`AppContent.kt`, not the shell:

- **A tab's page** is a `TabPage(Tab.X) { host -> … }` in `Registry.tabs()`, built on `ui:design`'s `shell` package only. It leaves
  `host.room` free, reports its scrolling (`Modifier.foldsDock`, or `host.dock` from a view of its own), and may set `host.title`,
  `actions`, `grouping`, `display` and `selecting`. `host.taps`: `again` scrolls to the top, every tap asks server lists again.
  `host.isShown` pauses what nobody sees. `host.policy` says what read-only mode leaves.
- **A page** is a `Route` (listed in `Registry.canOpen`, so that links to it open) and a branch of `Destination`; `host.open(route)`.
- **Back**: `OnBack` or `OnBackGesture` with the layer. Never `BackHandler`: the order would be the order of composition.
- Search: `Registry.search()`. Backup: `BackupSlot` for the header's picture and the account sheet; other rows there: `AccountRow`.
- **A setting of the device** is a field of `AppSettings` with its default; a wide window's settings show `Route.sections` beside
  their list.
- Screens are tested on the JVM (`gallery.ui-test`): semantics, motion with a stopped clock, and pictures in `src/test/pictures`,
  drawn anew with `./gradlew :feature:x:testDebugUnitTest -Pgallery.recordPictures`. `bench`'s `ShellTest` is the rest, on an emulator of one's own.
- `app/src/main/assets/licenses.tsv` is what the release contains: `./gradlew :app:recordLicenses` after a change of dependencies.

## Timelines and pictures

`TimelinePort` opens a `TimelineSource` per `TimelineScope`; `core:db`'s `ScopeTimelines` holds one query per scope and
`IndexFeed` when it is read: one build at a time, resting five times as long as it took (200 ms at least), patches where only
tiles changed, at once for a write marked `urgent`. A screen collects snapshots and follows them with `positionOf` and
`SnapshotDiff`; a source it opened it closes. What is not in the database is a `TimelineProvider`. A new scope goes into
`ScopeTimelineTest` (its privacy test names them all), `ScopeOracleTest` and the table list of `DatabaseTimelinesTest`.

`core:image` gets pictures: `locations` decides from where, `ImageLoader` fetches, keeps and decodes, `Pages` draws dense levels
into pages keyed by the photos on them, `Tiles` holds one picture per photo. All of it is JVM code over a bitmap type; only
`BitmapGraphics`, `AndroidDecode` and `AndroidDeviceImages` know Android. The system decodes: no JPEG XL, and AVIF from Android 12.

`ui:timeline` is the grid. `GridModel` knows where every photo is and how two fingers zoom, without Android and without a clock;
`GridPainter` plans a frame and then draws it without making an object; `TimelineView` has fingers, keys and frames; `GridNodes` is
what a screen reader finds; `Timeline` puts it on a page, with a lane pinned above the photos. A page gives it snapshots, a
`GridSelection`, `TileUploads` and what it says on tiles (`FactsLoader`); a viewer asks it for places (`PhotoPlaces`).
Small copies of pictures are on the disk as they are in memory (`SquareStore`), so a dense screen needs no decoding.
`ui:timeline`'s `overview` shows Years and Months of any snapshot, and any page with photos by day can have them:
`TimelineLayers` lays them over the grid, which it finds again through `AllPhotos`; `OverviewState` is the page's
`GroupingControl` and keeps the photo the three share, which only the user moves; `rememberOverviewIndex` derives months, years and
covers off the main thread; `rememberOverviewTitle` is the header, `libraryViewGroup` and `stepColumns` are menu entries. Cards are
layers (`RenderNode`) at places worked out beforehand: nothing is composed, measured or drawn anew while they move. What D6
leaves open is `OverviewFlags`. `scrub.Scrubber` is the scrubber of all three: what scrolls is a `Scrubbed`.

| | |
| --- | --- |
| `./gradlew :ui:timeline:connectedDebugAndroidTest` | the grid with a GPU, a screen reader's tree, a sweep of every state |
| `./gradlew :core:image:connectedDebugAndroidTest` | formats, pages and the media store on the connected emulator |
| `./gradlew :core:sync:scaleTest` | includes an open timeline during a first sync of 100,000 |

## Actions

`eligibility` in `core:api` is the whole rule of what an action does to a selection (the action matrix); a screen shows what `offeredActions`
returns. `Selection` holds rows and what is known of them; before a mutation takes photos away it is told (`leaves`), afterwards what was
done (`settled`). `AssetMutations` in `core:sync` asks the server in steps and writes what it confirmed with `core:db`'s `Patches.kt`,
where a new field that sync also writes needs its case: a stream that began before a change must not take it back (`PatchTest` runs
every field against every order). Mutations live in `Mutation`, what any core has to do with one in `MutationConformance`.

Files of the phone are deleted only behind `DeviceDeletionSwitch` (on; iOS keeps its own off): every deletion goes through Android's
own question, a copy said to be on the server is read, hashed and checked with the server again just before it goes, and
`DeviceDeletionRuleTest` keeps every other way to the media store's deletion shut.

`feature:actions` is the bar of a selection on any page: `SelectionActions(scope, selection, surface, context, ports, handlers)` holds what is
offered, the question before an action (`Question`: each says what stays on this phone), the work and what is said after (`ActionMessage`,
with an undo where there is one). `SelectionActionsLayer` draws the bar, its sheet, its questions and its messages over a page.
It does share, download, upload, favorite, archive, trash, delete for good, restore and stack itself; another feature's action is an
`ActionHandler` handed in, and is offered only then (`BarFixtureTest` holds the bar to the action matrix with all of them). The app's
`PhotoActions` joins the locked folder, locations, links, albums and spaces, and troubleshooting; a page passes its `Surface`.
`AppActionTransfers` is what the core's shares, downloads and uploader are to it; `TaskNotices` tells of downloads (one notification each,
with a cancel button) and of changes that take longer than two seconds, and says at the next start which ones a dead process left.

## Albums and spaces

`CollectionsPort` (implemented by `core:sync`'s `Collections`): lists come from the database and are there without the server;
`start(change)` and `add(target, photos)` ask the server and then write what it confirmed. What a stream that was under way may still
contradict is remembered as a patch (`Patches.kt`, `CollectionPatches.kt`); a change of a new table joins `RemoteTable.isPatched` and
`CollectionPatchTest`'s list of cases. `albumAccess`, `spaceAccess` and `memberActions` say what each role is offered; a new operation
fails `CollectionPolicyTest` until its row is there.

What only the server knows is a `ServerList` from the one `ServerLists`: kept per account with its age, read when somebody looks and
a change invalidated its topic (`CollectionTopics`), or with `eachVisit`. Later server lists are made the same way
(`LiveCollectionLists`). The server's answers are read by hand: an older server leaves out what the description of a newer one requires.

`ServerList.patch` shows what the server has confirmed before the list is read again.

`feature:collections` has the pages: the Albums and Spaces tabs (`AlbumsTab`, `SpacesTab`, their models kept by `AppCore`), and as
`Route`s an album, a space, its members, its albums and folders (`SpaceAlbums` opens itself for a folder), an album of a space, and the
photo picker `AddPhotos`. The app draws them in `CollectionsDestination` and hands them `CollectionHooks`: what opens a photo, a link and
which pages exist. A page's photos are a `PhotoGrid`: `TimelineGrid` in the app, Years, Months and All of its own, the page's header in
the grid's lane. `AddToSheet` is the picker of albums and spaces for any selection (`AddToChoices` says what it offers). What each role
sees on a space's page and its members' page is `SpaceRoleMatrixTest`, against a truth table of its own and a snapshot of the grid.

## Shared links, partners, activity

`feature:sharing` has the pages; the app draws them in `SharingDestination`. Others lead there by `Route`:

- **A link to make**: `core.linkPhotos.routeOf(LinkDraft.of(selection, viewer, space))`, or a `LinkDraft` with an `album`. A `space` is
  named only where the viewer may (`spaceAccess(ShareLink)`); what is said about others' photos is the page's (`LinkWarning`).
- **Activity**: `Route.AlbumActivity(album, asset)`, offered where `hasActivity(album)`.
- **Partners** are in `CollectionsPort`. `TimelineHost` draws a partner's photos; the app hands in `PlainTimeline`, a plain grid
  without the timeline's selection and scrubber.
- **Rows of Library** are `LibraryRows` in `Registry.library`, in the order of the Library's quiet group.

## Library

`feature:library` is the Library tab (shelves under a pinned row) and the pages of its lists. A feature puts its part into
`Registry.librarySlots`: a shelf (`LibraryShelf`: albums, spaces, people, places, memories), rows of the quiet group (`LibraryRows`
in `Registry.library`, in their order) and what it knows of its pages in the pinned row (`PinFaces`). A shelf draws nothing
where it has nothing. `ShelfScope.taps` are the tab's taps, after which a server list is asked
again. Which of Albums and Spaces leads is `leadShelf`: the one the bar does not show (`TabHost.tabs`), neither when it shows
both, as the bar as it came does on a phone and a tablet (`Bar.standard`: Library, Albums, Spaces, Collections, Search).

`LibraryModel` reads each list's count and newest photo (`summaryOf`) from the database while somebody looks, so all of it is
there without the server. Pins are `AppSettings.libraryPins`, a page each as its own text (`Pins`): one this version cannot read is
left out, one whose page is gone is not shown and keeps its place. `ListPage` is any list as a grid with Years and Months; the
trash is by the day things went there, and its actions are `TrashActions`.

| | |
| --- | --- |
| `./gradlew :feature:library:testDebugUnitTest` | the page, the pins, the lists' pages and their pictures |
| `./gradlew :bench:connectedBenchmarkReleaseAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=de.opennoodle.gallery.bench.LibraryTest -Pandroid.testInstrumentationRunnerArguments.servers=gallery,old,immich` | Library against the test servers and without them, on the emulator |

## Places and maps

What draws maps is `ui:map`'s alone, behind `MapEngine` (MapLibre: it draws the server's styles as the web and the Flutter app do, BSD-licensed, no Google services). It shows what
the server's style says, and what it fetches goes through a client that knows nothing of the session. `MarkerIndex` joins photos that are
near each other, so an engine only gets the few dozen markers in sight. Tests draw a map of one color (`FakeEngine`).

`CollectionsPort.places` has cities and markers, `TimelineScope.Place` and `TimelineScope.Map` their photos; all of it is in the database.
`feature:places` has the pages:

- **Library**: `PlacesShelf` with `rememberPlaces`.
- **Grid and viewer**: `PhotosHost` draws a page's photos, `OpenPhoto` opens one with the list it is seen in. A covered map
  (`MapModel.cover`) reads and changes nothing. The app hands in `PlainPhotos`, not the timeline's grid: that needs `GridPictures`
  for any scope (`PhotosPictures` reads the main timeline's details) and, in the map's sheet, nested scrolling between its view and
  the sheet.
- **Edit location** (viewer, details and selection): `EditLocationOf(assets, …)`, offered where `eligibility(EditLocation)` allows it.
- **Details**: `MapEngine.picture` for the small map, `Activity.viewPlace` for other map apps.

## Memories

`CollectionsPort.memories`: the lane of the day, the list, and what a link finds. The server's answer comes first, since memories sync
for their owner only; `laneOf` says what is shown without it, and photos are as they are known here (`KnownPhotos`), or not at all where
they may not be shown any more. `MemoryWords` makes titles of the server's facts.

`feature:memories`: `MemoryStage` opens the player over everything and keeps it across rotation and process death; it is the session's
(`LocalMemoryStage`). `MemoryLane(memories, stage)` is for a grid's `lane` slot, `MemoryRow` for a shelf; whatever opens a memory gives it
`MemoryCards`, which it flies out of and back into. `MemoryPlay` is the order of things without a screen, `PlayerState` what moves. Moving
pictures are `ClipSources`: the app's go through the session's connection (`MemoryClips`).

The player is drawn by `ShellContent.over`, above the bar and all pages: back reaches it first, and while `OverHost.covers` nothing beneath
it is drawn. The photo viewer can lie there as well.

## Locked folder

`LockedFolder` in `core:rest` is whether locked photos may be seen. It begins closed in every process, only the PIN (or the one kept under a
finger, `AndroidBiometrics`) opens it, and leaving, the background, the screen, the server going and a quarter of an hour without a touch
close it: at once here, and on the server as soon as that can be told, which a mark on the disk remembers over a death (`LockedVault`).
The server takes any number of wrong PINs, and the app adds no limit of its own.

- **Who shows a locked photo**: `TimelineScope.Locked`, which `DatabaseTimelines` empties itself when the folder closes. `LockedRuleTest` lists
  every timeline, list query and place that reads photos; a new one fails until somebody has looked at it.
- **An open folder elevates the whole session**: the server then answers searches, memories and pictures with locked photos too. Who shows
  what the server lists leaves out `visibility: locked`, and who asks for a picture by an id alone asks `DatabaseLockedPhotos.contains` first.
- **Caches**: pictures of locked photos are kept nowhere (`ImageSubject.Photo.isLocked`), and those kept before are forgotten (`forgetLocked`).
  A new cache joins `Images.forget`. Names go through `nameForOthers` where a notification or a list of tasks has them.
- **Shares** of them go through `LockedShareProvider`, which shows the system's list of apps nothing, and are gone after ten minutes.
- **The page**: `LockedScreen` is `FLAG_SECURE` until something else has been drawn, and has keys of its own. `LockedGrid` is where the grid
  comes in.
- **The viewer over it** opens from `PlainLockedGrid`'s `onOpen` with `TimelineScope.Locked`. `ViewerStage` opens and restores nothing of that
  scope while the folder is closed, closes it with its slideshow when the folder does (its list only goes back to loading), and gives a
  television none of it. `LockedGuard` keeps what is over the folder as secret as the page and counts touches there as use of it. Its menu is
  a list of its own (`lockedMenu`), and `LockedViewerActions` sends each entry the folder's own way; what is in neither does nothing.
  Its details are read through `LockedDetails`, which opens no page, no other app and no map: a page would stay when the folder locks, and the
  map keeps what it drew on the disk. What is written or selected in them is kept there by `TextStays`, in their sheets too: a new window with a field
  in it, other than a `Sheet`, has to ask `LocalTextStays` itself.
- **Locking from elsewhere**: `rememberLockPhotos(mutations, messages).start(eligible)` asks what has to be asked (`Locking`).

## Links, shares, open with

Nothing another app hands over is trusted, and nothing of it changes or deletes a file.

- **Links**: `DeepLinkParser` reads `immich://` and `noodle-gallery://` as the Flutter app does, and the paths of `my.immich.app` and
  `my.noodle.gallery`, which name a place and never a server: a link opens on the server signed in to, or waits for a sign-in
  (`MainViewModel`'s pending route), and nothing else it carries is read. No link leads to the sign-in, the locked folder or what
  another app shared. What opens nothing says so (`LinkNotice`); read-only mode opens nothing from outside. A photo is found with
  `TimelinePort.linked`: shown, in the viewer's own trash (it opens as trash), or not here, which a locked one is too.
- **The claim**: the filters are on `.Links`, an alias that is off in the manifest; `LinkClaim` turns it on at every start only where no
  other app answers the links, because the Flutter app's widgets open them without naming a package.
- **Shares and open with** (`feature:incoming`): `IncomingReader` takes `content:` addresses only, never one of this app's providers,
  at most 500, each copied at once into `no_backup/incoming` (`BatchStore`) as far as the phone has room; names are cleaned
  (`IncomingRules`). `Route.Incoming` and `Route.OpenedFile` show a batch; uploads are the uploader's (`BackupEngine.requestShared`,
  into an album or a space), go on when the page is left, and survive a death (`BackupEngine.requested`). `IncomingKeeper` drops a copy
  once uploaded and a batch once its page was left and nothing is on its way; `sweep` takes what is a day old.
- `IncomingOnDeviceTest` on an emulator: the rules with another package's provider (`SenderProvider`), and with `-e server` the
  whole way on a server of `tools/testserver.sh`.

## Folders

Where the originals lie on the server (`view/folder/unique-paths`, `view/folder`), which every server has: stock Immich lists the
viewer's own photos, Gallery also those of their spaces. `FolderLists` (`core:rest`'s `LiveFolderLists`) keeps both answers as
`ServerList`s, read on every visit and again after a sync while somebody looks; `folderTree` makes the tree, and a folder is its path.

`feature:folders` has the page, one `Route.Folder(path)` per level, so back and a process death need nothing more; a crumb goes back
to its page (`toFolder`). A folder's photos are the server's ids that are synced here (`TimelineScope.RemoteAssets`, in the user's
order), in the timeline's grid without a selection; those not here yet are counted. The order is `AppSettings.folderOrder`.

- **Library**: `folderRows()` in `Registry.library`. The row needs nothing else, and is never hidden.
- **Viewer**: a tap opens `Route.Asset`.

## Library Cleanup

`core:rest`'s `cleanup` package holds all of it but the pages: `LiveCleanupServer` sends exactly what the web and the Flutter app send
(`mobile/test/fixtures/cleanup_contract`), `CleanupHub` is one signed-in session's (the probe, the calendar, the day years the Library row and
the overview share), `PhotoSession` the rewind and the photo queues, `SeriesSession` Bursts and Duplicates. Marks are local until Apply and
kept per user and day or queue in `MarksStore`, written in the order they change. `CleanupContractTest` walks the Flutter flows through the
real sessions against the strict contract server and serves all 76 fixtures.

- **Who is asked**: a Gallery (`ServerFacts.kind`). Stock Immich and an unknown server get nothing; a 404 or 403 is
  "no" for good; a network failure "no for now", unless the account had it before (`ServerCache`), when it says it needs the server.
- **Trash** goes through `POST /cleanup/commit`; its undo and a burst's stack through `Mutation.Restore` and `Mutation.Stack`
  (`MutationCleanupActions`). No file of this phone is touched, and the confirmation and the finish screen say so.
- `feature:cleanup` has the pages (`OverviewPage`, `SessionPage`, `SeriesPage`, `YearPage`) and `cleanupRows` for Library; the app draws
  them in `CleanupDestination`. Choices are `AppSettings.cleanup`. A photo opens `Route.Asset`.

## Spatial Scene and moments in videos

`core:rest`'s `extras`: what the server says of a photo's depth (`spatialFactsOf`, read by hand from `GET /assets/{id}`), its actions
(`refreshDepth`, `offerSpatialScene`), who is in a video (`peopleInVideo`) and when (`momentsOf`). Nothing of it is synced. Pictures go
through the image loader as `ImageSubject.Depth` (kept with previews) and `ImageSubject.Moment` (with thumbnails), so a scene or a
moment seen before opens offline; the rest says it needs the server. `ExtrasContractTest` replays `tools/record_extras.py`.

- **Who has it**: `Capability.SpatialScene` (the server's feature flag) and Android 13 for the shader (`drawsScenes`); a photo's own
  actions only where the server sends `spatialSceneChoice` (releases after 5.11.1) and lets this viewer edit it (`SpatialFacts.mayChange`).
  Moments where the server is a Gallery and answers `GET /faces/{id}/sightings` (`listsMoments`: only a missing route says no).
- **The viewer**: `ViewerExtras` is the app's (`AppViewerExtras`); `SpatialState` and `MomentsState` live for one opening. The scene is
  drawn in the page's own canvas by `ScenePainter` (AGSL), moved by `SceneMotion` (frames and the accelerometer while it shows and
  the app is in front), a held finger (`steering`), or the page's "Look around" action.
- **A person's page**: `PersonVideos` lists their videos; one opens with `ViewerStage.open(…, person =)`, their moments open and the
  video goes to the starred one.

## Editor

`core:rest`'s `editor` package holds all of it but the pages. Crop, mirror and turn are Immich's (`/assets/{id}/edits`, from 2.6.0 or
where `AssetEditsV1` is declared); trims (`/trim`) and colours (`/adjust`) are Gallery's side tables, from 5.9.0 only, because an older
Gallery kept trims as an action of `asset_edit` and every installed app fails its sync on an action it cannot decode. Only those three
actions are ever sent (`EditAction.wire`), and a photo whose edits hold one of a kind this app does not know keeps them: crop and turn are
then not offered (`TransformEdits.of` is null). `EditorServer` and `EditTools` say who gets what: stills, and videos of two
seconds or more, of the viewer's own, and of others where the server says so (`POST /assets/editable`, from 5.8.0): a space's owners and
editors edit its members' photos, as on iOS and the web. `EditRights` asks about each such photo once, when it is looked at; without a
yes there is no Edit. Turning a selection is still for the viewer's own (`AssetAction.Rotate`).

- `Orientation` is one of the eight a photo can have, so any list of mirrors and turns compares by what it does; `CropFrame` is the crop
  as seen and dragged, in pixels of the photo as seen. `AdjustPixels` draws colours as the server saves them (each step clamped, as the
  web's CSS filters), within one step of its values; `AdjustRenderer` runs it off the main thread into two bitmaps that take turns.
- `EditSession` reads, keeps the undo history (`EditHistory`: a drag is one step) and saves in the server's order: colours, then crop and
  turn once the server has drawn those (the sync's `edited`), so two jobs never draw one photo at once; a trim on its own. What was saved
  before a failure is not sent again. Its `Kept` form survives the process.
- `Rotations` turns a selection, keeping each photo's crop and mirror (`AssetAction.Rotate`, Gallery's: the Flutter app has none).
- `feature:editor`: `EditorStage` lies over the viewer in `ShellContent.over` and is kept across process death; `EditorPorts` is the
  app's (`app/Editor.kt`): the unedited preview (`edited=false`), the original video for trimming, the session's calls. Offline the
  viewer's Edit is dimmed and the editor does not open; a server lost while it is open holds Save and keeps the changes. Saved edits
  reach the grid and the viewer through the sync, which stores the edit's event (`AssetEditReadyV2`) with the asset's new thumbhash.

`GNA_SET=… GNA_PORT_OFFSET=… tools/record_editor.py` records what the three servers answer: `contracts/editor`, for `EditContractTest`.
`bench`'s `EditorTest` runs it on an emulator against them; `bench/host`'s `EditorBench` has the scenes `editor colors`, `editor crop` and
`editor turn`.

## Widgets

`feature:widget`: `WidgetRefresher` chooses a photo from what was synced (`WidgetPhotos`), asks the server whether it may still be
seen, and puts it into `WidgetStore`, which holds no address and no secret; `PhotoWidget` draws what is there. Requests and pictures
go through the session like every other, and its end empties the store (`sessionEnd`). `WidgetWork` is one periodic job per widget,
without the system's network constraint, which asks for the internet. The names of receivers and worker never change.
`WidgetHost` is the application; WorkManager is made when a widget first wants it, with job numbers of its own.

`./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=de.opennoodle.gallery.app.WidgetOnDeviceTest`
binds them as a launcher does, on an emulator where nobody is signed in.

## Slideshow and cast

`ViewerStage.play(scope, from)` plays any `TimelineScope` over everything (`SlideshowOverlay`): from the viewer's menu, an album's bar
and an album's selection. `SlideClock` is Flutter's controller (a video plays to its end, its time only watches for a stall) with time
given by the caller; `SlideOrder` is forward, backward or shuffle (each slide once per round, seeded, so process death keeps the order).
`OpenShow` is what survives process death. Settings: `ViewerSettings.slideshow`, drawn by `SlideshowOptions` in Viewer settings and in
the slideshow's own sheet.

`Casting` (core:api) is the port; `app/cast` speaks Google Cast's channel itself, as Flutter's `cast` package does: mDNS
`_googlecast._tcp` (`CastNsd`), TLS to the receiver (`CastTls`, unchecked, as Flutter), the default media receiver `CC1AD845`. No
Google library, so no licence or Play services: a build for F-Droid keeps it, and `-Pgallery.cast=false` builds `Casting.None`, which
hides every way in. The receiver fetches each photo itself with `apiKey=` of a key that may only view and download photos
(`core:rest` `CastKeys`), made when the first photo is cast and deleted when casting ends; one an ended process left is deleted at the
next start of that account (`ServerCastMedia`). Flutter sends `sessionKey=` of a new 15-minute session instead (`CastKeysEndToEndTest`
shows what that session can do). Tests: `FakeReceiver` is a television over TLS that can fetch what it is sent.

## Addresses, and the rest of the settings

`AddressSwitcher` (`core:http`, as `ServerAddresses`) moves the session between the addresses of its server. A Wi-Fi's name only says
what is tried first: where anything secret may go is `ServerConnection.standing`, `move` and `allow`, and an address that was only
typed is asked by itself over https alone. It looks at every start of the process, so background work needs no call of its own.

- **Troubleshoot** is offered where `AppSettings.troubleshooting`; it opens `Route.Troubleshoot(ref.row)`.
- **A section of the settings** is an entry of `Section`, in `Route.sections`, drawn in `AppContent`'s `Section` or `SettingsPages.kt`.
- **What's new** is `WhatsNew`: the Flutter app's batch and release, which `WhatsNewTest` compares, with its pictures copied by the build.

## Generated, never committed

- `ui:design`: string catalogs from `tools/brand-i18n.sh`, which runs the Flutter build's own merge and branding. The few strings
  the system shows without the app (widget names) become resources too: `systemStrings`.
