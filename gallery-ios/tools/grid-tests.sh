#!/bin/sh
# The grid's tests that need a screen: tools/grid-tests.sh SIM [BenchTests|BenchDrive[/Class[/test]] ...]
# BenchTests look inside the app, BenchDrive touches it from outside. NOBUILD=1 reuses the last build.
# WORKERS=4 runs the test classes on four clones of the simulator at once (a class stays on one clone).
cd "$(dirname "$0")/.." || exit 1
sim=$1
shift
id=$(xcrun simctl list devices | grep "    $sim (" | head -1 | sed -E "s/.*\(([0-9A-F-]{36})\).*/\1/")
[ -n "$id" ] || { echo "no simulator $sim"; exit 1; }
# The keyboard's keys are drawn even when the system counts a hardware keyboard as attached, here and on the clones a
# parallel run makes of this simulator, which copy its settings (Bench/Drive/KeyboardTests.swift).
prefs="$HOME/Library/Developer/CoreSimulator/Devices/$id/data/Library/Preferences/com.apple.keyboard.preferences.plist"
if xcrun simctl list devices | grep -q "$id) (Booted)"; then
  xcrun simctl spawn "$id" defaults write com.apple.keyboard.preferences AutomaticMinimizationEnabled -bool false
elif [ -f "$prefs" ]; then
  plutil -replace AutomaticMinimizationEnabled -bool false "$prefs"
fi
only=""
for t in "${@:-BenchTests}"; do only="$only -only-testing:$t"; done
[ -n "$WORKERS" ] && only="$only -parallel-testing-enabled YES -parallel-testing-worker-count $WORKERS"
run() {
  xcodebuild -project GalleryPreview.xcodeproj -scheme GalleryBench -configuration Debug -destination "platform=iOS Simulator,id=$id" \
    -derivedDataPath build/tests ARCHS=arm64 "$@"
}
# SwiftPM keeps what Package.swift said, whatever modules.json says since. What is in the environment is part of its key,
# so a module added to modules.json resolves (as tools/build.sh does).
GALLERY_GRAPH="$(shasum < modules.json | cut -c1-16)"
export GALLERY_GRAPH
mkdir -p build
if [ -z "$NOBUILD" ]; then
  xcodegen -q || exit 1
  run build-for-testing >"build/grid-tests-$sim.log" 2>&1 || { grep -E "error:" "build/grid-tests-$sim.log" | sort -u | head -20; exit 1; }
fi
# shellcheck disable=SC2086
run $only test-without-building >"build/grid-tests-$sim.log" 2>&1
status=$?
grep -E "MOVING|error: -\[|Test [Cc]ase .*(failed|passed)|\*\* TEST|Crash|crashed" "build/grid-tests-$sim.log" | sed -E 's/^.*(GridTests|MovingListTests|Drive)\.swift/\1/' | head -"${LINES_MAX:-120}"
exit $status
