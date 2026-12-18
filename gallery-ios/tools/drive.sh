#!/bin/sh
# Plays a script of touches in the bench app and saves screenshots:
#   tools/drive.sh SIM OUTDIR "launch args" "steps"   e.g. tools/drive.sh ios_s13_phone /tmp/x "-big 1" "wait 2; shot a; up; shot b"
# The steps are in Bench/Drive/Drive.swift. NOBUILD=1 reuses the last build. APP=bundle.id drives another installed app.
cd "$(dirname "$0")/.." || exit 1
mkdir -p "$2" build
id=$(xcrun simctl list devices | grep "    $1 (" | head -1 | sed -E "s/.*\(([0-9A-F-]{36})\).*/\1/")
[ -n "$id" ] || { echo "no simulator $1"; exit 1; }
run() {
  xcodebuild -project GalleryPreview.xcodeproj -scheme GalleryBench -configuration Release -sdk iphonesimulator \
    -destination "platform=iOS Simulator,id=$id" -derivedDataPath build ARCHS=arm64 "$@"
}
# SwiftPM keeps what Package.swift said, whatever modules.json says since. What is in the environment is part of its key,
# so a module added to modules.json resolves (as tools/build.sh does).
GALLERY_GRAPH="$(shasum < modules.json | cut -c1-16)"
export GALLERY_GRAPH
if [ -z "$NOBUILD" ]; then
  xcodegen -q || exit 1
  # The unit tests look inside the app, which a release build does not allow.
  run -only-testing:BenchDrive ENABLE_TESTABILITY=YES build-for-testing >build/drive.log 2>&1 || { grep -E "error:" build/drive.log | sort -u | head -20; exit 1; }
fi
TEST_RUNNER_ARGS="$3" TEST_RUNNER_STEPS="$4" TEST_RUNNER_OUT="$2" TEST_RUNNER_APP="$APP" run -only-testing:BenchDrive/Drive/testDrive test-without-building 2>&1 |
  grep -E "DRIVE|error:|Failing|TEST EXECUTE|Crash|Element subtree|^ +→|label:" | head -"${LINES_MAX:-60}"
