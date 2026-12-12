#!/bin/sh
# Long runs of the bench app, driven from outside (Bench/Drive/SoakTests.swift):
#   tools/soak.sh SIM|DEVICE soak MINUTES       random scrolls, flings, pinches, the viewer, selection, search and tabs
#   tools/soak.sh SIM|DEVICE relaunch COUNT     started, used a little, killed at a random moment, COUNT times
# SIM is a simulator's name (ios_s16_phone); DEVICE a device's name or identifier as `xcrun devicectl list devices` shows it.
# SOAK_SEED=N plays a run again (each run prints its seed). SOAK_GROWTH_MB (120) bounds how much the footprint may grow from
# after the warm-up to the end; SOAK_PEAK_MB bounds it at any time (none by default; on a device: 350, an iPad 450, spec 9).
# NOBUILD=1 reuses the last build. The whole log is build/soak-WHAT.log; its SOAK lines and the verdict are printed, and
# crash reports of the bench that appeared meanwhile on this Mac (a simulator's) are named. A device's crash reports are in
# Xcode's Devices window, or `xcrun devicectl device info files --device ID --domain-type systemCrashLogs`.
cd "$(dirname "$0")/.." || exit 1
target=$1 what=$2 amount=$3
case "$what" in
  soak) var=SOAK_MINUTES test=testSoak ;;
  relaunch) var=RELAUNCHES test=testRelaunch ;;
  *) sed -n '2,10p' "$0"; exit 2 ;;
esac
[ -n "$amount" ] || { sed -n '2,10p' "$0"; exit 2; }
id=$(xcrun simctl list devices | grep "    $target (" | head -1 | sed -E "s/.*\(([0-9A-F-]{36})\).*/\1/")
if [ -n "$id" ]; then
  destination="platform=iOS Simulator,id=$id" data=build/tests
  set -- ARCHS=arm64
else
  mkdir -p build
  xcrun devicectl list devices --json-output build/devices.json >/dev/null 2>&1 || { echo "no simulator or device $target"; exit 1; }
  id=$(node -e '
    const [file, want] = process.argv.slice(1);
    const d = (JSON.parse(require("fs").readFileSync(file, "utf8")).result?.devices ?? [])
      .find((d) => [d.identifier, d.hardwareProperties?.udid, d.deviceProperties?.name].includes(want));
    if (d) console.log(d.hardwareProperties.udid);
  ' build/devices.json "$target")
  [ -n "$id" ] || { echo "no simulator or device $target"; exit 1; }
  destination="platform=iOS,id=$id" data=build/tests-device
  set -- -allowProvisioningUpdates
fi
mkdir -p build
log=build/soak-$what.log
run() {
  xcodebuild -project GalleryPreview.xcodeproj -scheme GalleryBench -configuration Debug -destination "$destination" \
    -derivedDataPath "$data" "$@"
}
if [ -z "$NOBUILD" ]; then
  xcodegen -q || exit 1
  run "$@" build-for-testing >"$log" 2>&1 || { grep -E "error:" "$log" | sort -u | head -20; exit 1; }
fi
marker=build/soak-started
touch "$marker"
env "TEST_RUNNER_$var=$amount" ${SOAK_SEED:+TEST_RUNNER_SOAK_SEED=$SOAK_SEED} \
  ${SOAK_GROWTH_MB:+TEST_RUNNER_SOAK_GROWTH_MB=$SOAK_GROWTH_MB} ${SOAK_PEAK_MB:+TEST_RUNNER_SOAK_PEAK_MB=$SOAK_PEAK_MB} \
  xcodebuild -project GalleryPreview.xcodeproj -scheme GalleryBench -configuration Debug -destination "$destination" \
  -derivedDataPath "$data" "$@" -only-testing:"BenchDrive/SoakTests/$test" test-without-building >"$log" 2>&1
status=$?
grep -E "SOAK |error: -\[|Test [Cc]ase .*(failed|passed)|\*\* TEST|crashed" "$log" | sed -E 's/^.*SOAK /SOAK /'
# The app's own record (Bench/App/Health.swift), kept going while its main thread is held: a simulator's only.
if [ "$data" = build/tests ]; then
  container=$(xcrun simctl get_app_container "$id" de.opennoodle.gallery.bench data 2>/dev/null)
  if [ -f "$container/Documents/health.log" ]; then
    cp "$container/Documents/health.log" "build/soak-$what-health.log"
    echo "the app's record, build/soak-$what-health.log: $(grep -c silent "build/soak-$what-health.log") seconds of a silent main thread; the last lines:"
    tail -3 "build/soak-$what-health.log"
  fi
fi
crashes=$(find "$HOME/Library/Logs/DiagnosticReports" -name 'GalleryBench*' -newer "$marker" 2>/dev/null)
[ -n "$crashes" ] && { echo "crash reports since the start:"; echo "$crashes"; status=1; }
exit $status
