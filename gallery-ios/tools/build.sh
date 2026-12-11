#!/usr/bin/env bash
# Generates what is generated and builds for the simulator: tools/build.sh [scheme ...]
# Then, to run it: xcrun simctl install SIM build/Build/Products/Debug-iphonesimulator/GalleryPreview.app
# GALLERY_IDENTITY=gallery in the environment builds the real app instead of the preview (Config/Signing.xcconfig).
set -euo pipefail
cd "$(dirname "$0")/.."
node tools/openapi.mjs
node tools/strings.mjs
node tools/fetch-sqlite.mjs
xcodegen -q
# SwiftPM keeps what Package.swift said, whatever modules.json says since. What is in the environment is part of its key.
GALLERY_GRAPH="$(cat modules.json | shasum | cut -c1-16)"
export GALLERY_GRAPH
for scheme in "${@:-GalleryPreview}"; do
  log="build/$scheme.log"
  mkdir -p build
  # Signed ad hoc ("Sign to Run Locally"): an unsigned build has no entitlements, so the keychain answers -34018 and the app
  # cannot start. The team stays, for the keychain group's prefix; no account or profile is needed for a simulator.
  if xcodebuild -project GalleryPreview.xcodeproj -scheme "$scheme" -destination "generic/platform=iOS Simulator" \
    -derivedDataPath build CODE_SIGN_IDENTITY=- CODE_SIGN_STYLE=Manual PROVISIONING_PROFILE_SPECIFIER= \
    GALLERY_IDENTITY="${GALLERY_IDENTITY:-preview}" build >"$log" 2>&1; then
    echo "$scheme built"
  else
    grep -E "error:" "$log" | head -20
    exit 1
  fi
done
