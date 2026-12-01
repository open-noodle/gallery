#!/bin/sh
# tools/run.sh [simulator] [launch args...]
cd "$(dirname "$0")/.." || exit 1
sim=${1:-gni_phone}; [ $# -gt 0 ] && shift
xcodegen generate -q || exit 1
xcodebuild -quiet -project GalleryProto.xcodeproj -scheme GalleryProto -configuration Release -sdk iphonesimulator \
  -destination "generic/platform=iOS Simulator" -derivedDataPath build ARCHS=arm64 build || exit 1
xcrun simctl boot "$sim" 2>/dev/null; xcrun simctl bootstatus "$sim" >/dev/null
xcrun simctl install "$sim" build/Build/Products/Release-iphonesimulator/GalleryProto.app
xcrun simctl launch --terminate-running-process "$sim" de.opennoodle.gallery.proto "$@"
