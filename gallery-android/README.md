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
| `GNA_TESTSERVERS=1 ./gradlew :core:rest:test` | the same servers without a device |

| `tools/device-index.sh` | the device index on the emulator `ANDROID_SERIAL` names: the real media store, permissions taken away, deaths, a reboot, a rebuilt store; `numbers 20000` for timings. Empties its camera folder |
| `./gradlew :core:device:test -Psequences=3000` | more random sequences of what can happen to a phone |
| `./gradlew :core:device:test --tests '*BenchmarkTest*' -Pbenchmark` | a scan of 50,000 |
| `tools/compare-flutter.sh export.sqlite` | checksums and album choices of the debug app on the connected phone against an exported Flutter database |

A release build is signed with `GALLERY_PREVIEW_KEYSTORE`, `GALLERY_PREVIEW_KEYSTORE_PASSWORD`, `GALLERY_PREVIEW_KEY_ALIAS`
and `GALLERY_PREVIEW_KEY_PASSWORD`, or with the debug key when the first is unset.

## Rules the build enforces

- **Modules** (`moduleGraphCheck`): the edges of spec 4.1, listed in `build-logic`'s `ModuleGraph`. `core:model`, `core:api`,
  `core:http`, `core:db`, `core:device` and `core:sync` hold no Android code; `core:db` may use `androidx.sqlite`, which is not Android's.
- **Motion** (`motionCheck`): springs, durations and haptics come from `ui:motion`.
- **Android 11** (`androidApiCheck`): the plain modules compile against a JDK; nothing they call may be missing on API 30.
- **16 KB pages** (`nativeAlignmentCheckRelease`), Android lint and compiler warnings as errors.
- **Strings**: `tr(S.some_key)`. `S` is generated from the merged and branded `i18n/`, so a missing key does not compile.
  New strings go in `i18n/gallery/` (see `AGENTS.md`, i18n), never in `res/values`.

## Database

`core:db` is SQL over the bundled SQLite (why: [`specs/research/2026-12-01-native-android-database-spike.md`](../specs/research/2026-12-01-native-android-database-spike.md)).
A schema change is a new `schema/N.sql`, never an edit of one that shipped, plus its frozen copy in `src/test/resources`; the
test prints it. A remote table is also an entry of `RemoteTable`.

## Device index

`core:device` decides which files are indexed and hashed, and holds no Android code; `core:media` reads the phone for it and
`core:db` keeps the rows, both behind ports of `core:api`. Its tests run on the JVM against the real database and `Phone`, which has
the media store's habits as they were measured. A rule about the store itself is tested in `core:media` on an emulator.

## Generated, never committed

- `core:rest`: models and calls from `open-api/immich-openapi-specs.json`, by `build-logic`'s `OpenApi` (its comment says
  why not OpenAPI Generator).
- `ui:design`: string catalogs from `tools/brand-i18n.sh`, which runs the Flutter build's own merge and branding.
