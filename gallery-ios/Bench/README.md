# Benchmark

The bench app (`Bench/App`) moves the grid itself through scripted scenes over 200,000 photos, twice. It measures our work and the compositor's, not touch handling. Every scene records its frames, its footprint at the end (`memory`) and the most it was during the scene (`peak`, both `task_vm_info` `phys_footprint`, what the system's memory limit counts). A run also records when the photos came (`start`: from the process's start to the first frame, to every photo on screen showing a picture, and to every one sharp) and the most its footprint was (`peak`). The `rest` scenes are memory at rest in All, Months, Years and with the viewer open: nothing moves for a while after the view came up. Scene names are `Bench.names` in `Bench.swift`; a run whose scenes are not those refuses.

What is here: `budgets.toml` (the limits of spec 9 per kind of scene and device class, and which code needs results), `results` (committed device runs, per tag and device class), `noise` (measured noise per device class).

## Simulator

```bash
tools/bench.sh SIM OUT base 3            # three runs; SLOW=1 the slowed build, SCENES="scroll,years" only those
node tools/compare.mjs check Bench/results/SIM/noise.json OUT/base-*.json -- OUT/new-*.json
node tools/compare.mjs budgets OUT/*.json   # whether each could be used; a simulator's has no budgets
```

Run the control (the commit before) and the candidate on the same day, on an otherwise idle Mac, with `noise` from ten runs of one build (`compare.mjs noise`). Every file says `simulator: true`; such numbers are only ever compared with each other, say nothing about a device, and are never committed under `results`. A run on a Mac whose load is above its processor count is refused (`BUSY=1` looks anyway).

## Device

1. Unlock it, put it on a table, let it cool, turn off Low Power Mode and auto-lock, close other apps.
2. `tools/bench-device.sh DEVICE TAG 3`: builds the Release bench, installs it, launches it with `-big 1 -personal 1 -bench TAG-N` (through `devicectl … launch -- …`), waits until the run says done or refused (about four minutes; it copies the file every ten seconds), and copies it to `Bench/results/TAG/iphone|ipad/run-N.json`, adding what the covered code held (`compare.mjs digest`), the commit, whether the tree had changes and the app's checksum. A refused run stops it with the reason. `DEVICE` is a name or identifier from `xcrun devicectl list devices`.
3. `node tools/compare.mjs budgets Bench/results/TAG/*/run-*.json`, and against a baseline: `node tools/compare.mjs check Bench/noise/iphone.json Bench/results/BASE/iphone/*.json -- Bench/results/TAG/iphone/*.json`.

`devicectl` reaches simulators too: `tools/bench-device.sh ios_s16_phone TAG 1` proves the plumbing and writes to `build/results-simulated`, never to `results`.

By hand, the same steps: `xcodebuild -project GalleryPreview.xcodeproj -scheme GalleryBench -configuration Release -destination "platform=iOS,id=<udid>" -derivedDataPath build/device -allowProvisioningUpdates build`, `xcrun devicectl device install app --device <id> build/device/Build/Products/Release-iphoneos/GalleryBench.app`, `xcrun devicectl device process launch --device <id> --terminate-existing -- de.opennoodle.gallery.bench -shell YES -memories 1 -big 1 -personal 1 -bench base-1` (the `--` matters), `xcrun devicectl device copy from --device <id> --domain-type appDataContainer --domain-identifier de.opennoodle.gallery.bench --source Documents/bench-base-1.json --destination base-1.json`.

## Gate

As Android's (`gallery-android/bench/README.md`). `[[ci.covered]]` in `budgets.toml` maps paths (from `gallery-ios`) to the scenes that cover them; `compare.mjs ci --base REF` (CI's "Performance results") asks a branch for results only when it changes a listed path, and then for every scene of that entry, from an iPhone and an iPad, three runs each, of the code as it is (`sources`), held to the budgets and to the baseline beyond the noise. A path the base lists cannot be taken off by the branch that changes it. `tools/compare.test.mjs` fails when a listed scene is not in `Bench.names`, or a scene of `Bench.names` has no kind in `budgets.toml`.

**No device baseline yet.** `gate.baseline` is empty, so `ci` names the scenes a branch would need and passes. To start the gate, on both devices: ten runs of one build (`tools/bench-device.sh DEVICE base 10`), `node tools/compare.mjs noise Bench/noise/iphone.json Bench/results/base/iphone/*.json` (and `ipad`), a same-day control of three more runs that must pass `check`, then `baseline = "base"` in `budgets.toml`, committed with the results.

The budgets: section 9 has numbers for frames (under 1% late, 33 ms gap, no stall over 100 ms) and peak memory (350 MB iPhone, 450 MB iPad); Months and Years have none ("no worse than the prototype"), so they take Android's overview kind (50 ms gap, no stall) until the prototype is measured on these devices; the start has none until Flutter's is measured (slice 13), so it is held to the baseline only.

## Not in the bench: a first sync

The bench has no database, no sync and no server: its library is a snapshot in memory. A first sync of a large library from a fake server runs on the Mac in `Tests/CoreSyncTests/SyncScaleTests.swift` (400,000 lines through the whole engine in a process of its own, peak footprint recorded; time is not, the Mac being too busy). The smallest way to measure it on a device: a `GallerySync` scene host, a small app target that links `CoreDB`, `CoreSync` and `CoreHTTP`, with `SyncServerModel`'s streaming answer (`lazily` in `SyncScaleTests`) served from inside the process on a loopback port, and a scene that times a 200,000-asset first sync and records the footprint as these runs do. It needs the test server's code moved from `Tests/CoreSyncTests` to a target both can use.

## Long runs

`Bench/Drive/SoakTests.swift`, through `tools/soak.sh`. The app runs with `-health 1`, which shows its footprint, the longest time its main thread took to answer (asked four times a second from a thread of its own), how often that was over two seconds, and how many photos show a picture, in a label the test reads.

```bash
tools/soak.sh ios_s16_phone soak 20        # random actions for 20 minutes, a seed printed (SOAK_SEED=N plays it again)
tools/soak.sh ios_s16_phone relaunch 30    # launched, used a little or not at all, killed at a random moment, 30 times
SOAK_PEAK_MB=350 tools/soak.sh DEVICE soak 20   # on a device (an iPad: 450)
```

The soak scrolls, flings, pinches, opens and closes the viewer (and swipes and zooms in it), selects and clears, opens and closes search, switches tabs and between Years, Months and All. It fails when the app is gone (a crash), when the main thread did not answer for over two seconds, when the footprint grew by more than `SOAK_GROWTH_MB` (120) from after the warm-up to the end, or went over `SOAK_PEAK_MB`. The relaunches fail when a start shows no photos within 30 s. Crash reports of a simulator appear on the Mac and are named at the end; a device's are in Xcode's Devices window.

## Hitches

The display link cannot see a frame the render server drops. On a device (not a simulator), with real touches by hand or with the scenes:

```bash
xcrun xctrace record --template 'Animation Hitches' --device <id> --attach GalleryBench --time-limit 240s --output hitches.trace
xcrun xctrace export --input hitches.trace --xpath '/trace-toc/run/data/table[@schema="hitches"]' > hitches.xml
xcrun xctrace export --input hitches.trace --xpath '/trace-toc/run/data/table[@schema="os-signpost-interval"]' > scenes.xml
```

Every scene is a signpost interval named `scene` (subsystem `de.opennoodle.gallery.bench`), so hitches can be counted per scene. **Not run yet.**

## What the real app reports

The app (not the bench) subscribes to MetricKit (`App/SystemReporting.swift`): crash, hang, CPU, disk-write and launch diagnostics and each day's numbers are written as text beside the log (`SystemReports`, redacted as the log is) and are part of the log Settings shares. MetricKit delivers on devices only, and a day's numbers about once a day: there is nothing to see on a simulator.
