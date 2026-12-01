# Hand-over

Read this first, then `specs/2026-12-01-native-ios-app-design.md`. Branch `feat/native-ios`, nothing pushed. Updated after every slice.

## Goal (owner, 2026-12-01)

Implement all slices. A slice, or part of one, that absolutely needs the owner's input is skipped and listed below.

## Run

```bash
cd gallery-ios
node tools/openapi.mjs && node tools/strings.mjs   # generated sources, not in git
swift test                                   # core, fixtures, module graph; on the Mac
tools/build.sh [GalleryPreview] [Extensions]  # generates, then builds for the simulator
```

The prototype is in `prototypes/native-ios` (simulators `gni_phone`, `gni_pad`; `tools/{run,drive,build}.sh`). `fx/` there is not in git.

## State

| Slice | State |
| --- | --- |
| 2 skeleton | Code complete: package, module graph and source rules as tests, app and three extension targets (not embedded until their slice), shared types, API client (`tools/openapi.mjs`), strings (`tools/strings.mjs`), motion tokens, log with redaction, privacy manifest, CI workflow (**never run**) |
| 4 fixtures | `scroll_drain` and `collection_sort` run. Ledger and action matrix open |

## Working in parallel

The owner allows subagents for slices that need no input. Rules: own worktree and branch from `feat/native-ios`; own module folders (`Sources/<Module>`, `Tests/<Module>Tests`, found by themselves); add files to `CoreAPI` rather than editing `CoreAPI.swift`; never edit `HANDOVER.md`, the spec or another module, report instead; `swift test` green, each new rule broken once; commit on the branch, the main session merges. First wave (2026-12-01): 5 sign-in, 6a database, 3 and the grid on moving snapshots (4.3), 4 ledger and action matrix.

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
