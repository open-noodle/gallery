#!/bin/sh
# tools/drive.sh SIM OUTDIR "launch args" "steps"   e.g. tools/drive.sh gni_phone /tmp/x "-big 1" "wait 2; shot a; up; shot b"
# NOBUILD=1 reuses the last build.
cd "$(dirname "$0")/.." || exit 1
mkdir -p "$2"
id=$(xcrun simctl list devices | grep "    $1 (" | head -1 | sed -E "s/.*\(([0-9A-F-]{36})\).*/\1/")
if [ -z "$NOBUILD" ]; then
  xcodegen generate -q || exit 1
  xcodebuild -quiet -project GalleryProto.xcodeproj -scheme GalleryProto -configuration Release -sdk iphonesimulator \
    -destination "platform=iOS Simulator,id=$id" -derivedDataPath build ARCHS=arm64 build-for-testing 2>&1 | grep -E "error|warning: var|failed" | sort -u
fi
TEST_RUNNER_ARGS="$3" TEST_RUNNER_STEPS="$4" TEST_RUNNER_OUT="$2" xcodebuild -project GalleryProto.xcodeproj -scheme GalleryProto \
  -configuration Release -sdk iphonesimulator -destination "platform=iOS Simulator,id=$id" -derivedDataPath build ARCHS=arm64 test-without-building 2>&1 |
  grep -E "DRIVE|error:|Failing|TEST EXECUTE|Crash|Element subtree|^ +→|label:" | head -${LINES_MAX:-60}
