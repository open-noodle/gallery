# Benchmark

The bench app (`Bench/App`) moves the grid itself through scripted scenes over 200,000 photos, twice. It measures our work and the compositor's, not touch handling. Results are committed in `results`, per device, per slice that touches what a scene covers.

## Simulator

```bash
tools/bench.sh SIM OUT base 3            # three runs; SLOW=1 the slowed build, SCENES="scroll,years" only those
node tools/compare.mjs check Bench/results/SIM/noise.json OUT/base-*.json -- OUT/new-*.json
```

Run the control (the commit before) and the candidate on the same day, on an otherwise idle Mac, with `noise` from ten runs of one build (`compare.mjs noise`). Every file says `simulator: true`; such numbers are only ever compared with each other, and say nothing about a device.

## Device

1. Unlock it, put it on a table, let it cool, turn off Low Power Mode and auto-lock.
2. Build and install: `xcodebuild -project GalleryPreview.xcodeproj -scheme GalleryBench -configuration Release -destination "platform=iOS,id=<udid>" -derivedDataPath build/device -allowProvisioningUpdates build`, then `xcrun devicectl device install app --device <id> build/device/Build/Products/Release-iphoneos/GalleryBench.app`
3. Run: `xcrun devicectl device process launch --device <id> --terminate-existing -- de.opennoodle.gallery.bench -big 1 -personal 1 -bench base-1` (the `--` matters). About four minutes. A run on a locked or covered screen writes `refused` and the reason instead of numbers.
4. Copy: `xcrun devicectl device copy from --device <id> --domain-type appDataContainer --domain-identifier de.opennoodle.gallery.bench --source Documents/bench-base-1.json --destination base-1.json`

## Hitches

The display link cannot see a frame the render server drops. On a device (not a simulator), with real touches by hand or with the scenes:

```bash
xcrun xctrace record --template 'Animation Hitches' --device <id> --attach GalleryBench --time-limit 240s --output hitches.trace
xcrun xctrace export --input hitches.trace --xpath '/trace-toc/run/data/table[@schema="hitches"]' > hitches.xml
xcrun xctrace export --input hitches.trace --xpath '/trace-toc/run/data/table[@schema="os-signpost-interval"]' > scenes.xml
```

Every scene is a signpost interval named `scene` (subsystem `de.opennoodle.gallery.bench`), so hitches can be counted per scene. **Not run yet.**
