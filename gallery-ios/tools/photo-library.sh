#!/usr/bin/env bash
# The tests that need a photo library: tools/photo-library.sh <simulator> [all|limited|no] [target[/suite] ...]
# They add, edit and delete photos, so they only run on a simulator, and only on one named ios_s<slice>_*.
set -euo pipefail
cd "$(dirname "$0")/.."
sim="$1"
access="${2:-all}"
shift $(($# < 2 ? $# : 2))
case "$sim" in ios_s[0-9]*_*) ;; *) echo "not on $sim" >&2 && exit 1 ;; esac
id=$(xcrun simctl list devices | grep "    $sim (" | head -1 | sed -E "s/.*\(([0-9A-F-]{36})\).*/\1/")
host=de.opennoodle.gallery.photo-tests
node tools/openapi.mjs
node tools/strings.mjs
node tools/fetch-sqlite.mjs
xcodegen -q
# SwiftPM keeps what Package.swift said, whatever modules.json says since. What is in the environment is part of its key.
GALLERY_GRAPH="$(cat modules.json | shasum | cut -c1-16)"
export GALLERY_GRAPH
mkdir -p build
log=build/photo-library.log
xcrun simctl boot "$sim" 2>/dev/null || true
xcrun simctl bootstatus "$sim" >/dev/null
xcodebuild -project GalleryPreview.xcodeproj -scheme PhotoLibrary -destination "platform=iOS Simulator,id=$id" \
  -derivedDataPath build build-for-testing >"$log" 2>&1 || { grep -E "error:" "$log" | head -20; exit 1; }
xcrun simctl install "$sim" build/Build/Products/Debug-iphonesimulator/PhotoLibraryHost.app
# `simctl privacy grant` allows it as before iOS 14, and the system asks again.
case "$access" in all) value=2 ;; limited) value=3 ;; no) value=0 ;; esac
xcrun simctl privacy "$sim" grant photos "$host"
sqlite3 "$HOME/Library/Developer/CoreSimulator/Devices/$id/data/Library/TCC/TCC.db" \
  "UPDATE access SET auth_value = $value, auth_version = 2 WHERE service = 'kTCCServicePhotos' AND client = '$host'"
xcrun simctl spawn "$sim" launchctl kickstart -k user/foreground/com.apple.tccd 2>/dev/null || xcrun simctl spawn "$sim" killall tccd || true
only=()
for test in "$@"; do only+=("-only-testing:$test"); done
if xcodebuild -project GalleryPreview.xcodeproj -scheme PhotoLibrary -destination "platform=iOS Simulator,id=$id" \
  -derivedDataPath build test-without-building ${only[@]+"${only[@]}"} >"$log" 2>&1; then result=0; else result=1; fi
grep -E "^S[78] |✔|✘|error:|Test run|\*\* TEST" "$log" | head -200
exit $result
