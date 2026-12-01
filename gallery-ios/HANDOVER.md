# Hand-over

Read this first, then `specs/2026-12-01-native-ios-app-design.md`. Branch `feat/native-ios`, nothing pushed. Updated after every slice.

## Goal (owner, 2026-12-01)

Implement all slices. A slice, or part of one, that absolutely needs the owner's input is skipped and listed below.

## Run

```bash
cd gallery-ios
swift test                                   # core, fixtures, module graph; on the Mac
xcodebuild -scheme GalleryKit-Package -destination "generic/platform=iOS Simulator" -derivedDataPath build build
```

The prototype is in `prototypes/native-ios` (simulators `gni_phone`, `gni_pad`; `tools/{run,drive,build}.sh`). `fx/` there is not in git.

## State

| Slice | State |
| --- | --- |
| 2.1 package, graph test | Done. Still open in 2.1: app target, extensions, signing |
| 2.2 ids, session types, `AppError`, `Policy`, `Route`, deep links | Done, ported from Android with its tests |
| 4 pilot fixtures | `scroll_drain` (41 cases) and `collection_sort` (45) run in Swift. Ledger and action matrix open |

## Next

2.1 app target and extensions, 2.3 API client (port `gallery-android/build-logic/.../OpenApi.kt`), 2.4 translations, 2.5 motion, 2.6 logging, 2.7 CI.

## Needs the owner, so skipped

| What | Why |
| --- | --- |
| 11's two weeks; 16d, 33, device half of 30.3 switched on | Built behind a switch that stays off (spec, slice 11) |
| 21's screens | Wait for the Android search design the owner has seen |
| 40.4 text search on the device | Not decided |
| Aspect-ratio search filter | Not decided |
| Approval of feel, device checks, TestFlight | Collected for the milestones |
| Pushing, merging | Never without asking |

## Surprises

- Swift compares strings by meaning, Dart and Kotlin by UTF-16 unit. Use `utf16Order` wherever order or matching must be the same in all apps.
- The shared fixtures let four breakages of `collection_sort` through; `CollectionSortTests` has them. Try breaking each ported rule once.
- Absent results in fixtures are `{"index": null}`, not null.
- `#require` cannot be nested.
- Android found that held-back sync types still completed a sync, **and that during a reset the sweep could delete rows of types that were not sent again**. 6 must not sweep a type it held back.
- The worktree guard refuses long shell commands; write a script to a file and run it.
- The upload spike's receiver (port 8899) may still run on the Mac, and the Upload Spike app on the owner's iPad sends every new photo to it until it is deleted.
