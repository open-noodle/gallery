# Gallery for Android, native

The native Android app: Kotlin, Compose, a custom-drawn timeline. Design and slices:
[`specs/2026-12-01-native-android-app-design.md`](../specs/2026-12-01-native-android-app-design.md). It installs beside the
Flutter app as `de.opennoodle.gallery.preview` (`.debug` for debug builds).

## Build

Needs JDK 21, Node and `jq` on the PATH (mise provides the first two), and an Android SDK in `ANDROID_HOME`.

| | |
| --- | --- |
| `./gradlew assembleDebug` | debug app |
| `./gradlew check assembleDebug assembleRelease` | the full gate, what CI runs |
| `mise //gallery-android:smoke` | smoke test on the connected device |
| `./gradlew :app:generateReleaseBaselineProfile` | refresh the Baseline and Startup Profiles on a device |
| `./gradlew :core:db:test --tests '*BenchmarkTest*' -Pbenchmark` | the database's numbers on this machine |
| `./gradlew :core:db-bench:connectedReleaseAndroidTest` | the same on the connected device, in the log under `GalleryDb` |
| `./gradlew :app:recordApkSize -Plabel=slice-N` | add the release size to `bench/apk-size.tsv` |

| `tools/testserver.sh up` | throwaway servers: current Gallery, an older one, stock Immich, each with an identity provider |
| `mise //gallery-android:e2e` | sign-in against those servers on the emulator `ANDROID_SERIAL` names |
| `GNA_TESTSERVERS=1 ./gradlew :core:rest:test :core:sync:test` | sign-in and sync against the same servers, without a device |
| `./gradlew :core:sync:scaleTest` | syncs of 100,000 and more photos in little memory, with their numbers |

A release build is signed with `GALLERY_PREVIEW_KEYSTORE`, `GALLERY_PREVIEW_KEYSTORE_PASSWORD`, `GALLERY_PREVIEW_KEY_ALIAS`
and `GALLERY_PREVIEW_KEY_PASSWORD`, or with the debug key when the first is unset.

## Rules the build enforces

- **Modules** (`moduleGraphCheck`): the edges of spec 4.1, listed in `build-logic`'s `ModuleGraph`. `core:model`, `core:api`,
  `core:http`, `core:db` and `core:sync` hold no Android code; `core:db` may use `androidx.sqlite`, which is not Android's.
- **Motion** (`motionCheck`): springs, durations and haptics come from `ui:motion`.
- **Android 11** (`androidApiCheck`): the plain modules compile against a JDK; nothing they call may be missing on API 30.
- **16 KB pages** (`nativeAlignmentCheckRelease`), Android lint and compiler warnings as errors.
- **Strings**: `tr(S.some_key)`. `S` is generated from the merged and branded `i18n/`, so a missing key does not compile.
  New strings go in `i18n/gallery/` (see `AGENTS.md`, i18n), never in `res/values`.

## Database

`core:db` is SQL over the bundled SQLite (why: [`specs/research/2026-12-01-native-android-database-spike.md`](../specs/research/2026-12-01-native-android-database-spike.md)).
A schema change is a new `schema/N.sql`, never an edit of one that shipped, plus its frozen copy in `src/test/resources`; the
test prints it. A remote table is also an entry of `RemoteTable`.

## Sync

`core:sync` holds the rules of spec 4.4. `SyncEntity` names every type with how its line is read, so a new one is one entry, and
`SyncEntityTest` fails while the server has a type or field that is not there. `SyncRequest` names what brings it; which are asked
for is `requestTypes`. `SyncDeathTest` ends the process at every step and needs no change for a new type.

What any core has to do is in `testing:conformance` (4.10, rule 6), said with ports only; `Category(Fork::class)` marks what only
Gallery needs. Streams recorded from the Flutter app: `fixtures/sync`.

## Generated, never committed

- `core:rest`: models and calls from `open-api/immich-openapi-specs.json`, by `build-logic`'s `OpenApi` (its comment says
  why not OpenAPI Generator).
- `ui:design`: string catalogs from `tools/brand-i18n.sh`, which runs the Flutter build's own merge and branding.
