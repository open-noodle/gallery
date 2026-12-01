#!/bin/sh
cd "$(dirname "$0")/.." || exit 1
xcodegen generate -q; xcodebuild -quiet -project GalleryProto.xcodeproj -scheme GalleryProto -configuration Release -sdk iphonesimulator -destination "generic/platform=iOS Simulator" -derivedDataPath build ARCHS=arm64 build 2>&1 | grep -E "error:" | grep "^/" | sort -u | head -50
