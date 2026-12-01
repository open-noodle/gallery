#!/usr/bin/env bash
# Generates what is generated and builds for the simulator: tools/build.sh [scheme ...]
set -euo pipefail
cd "$(dirname "$0")/.."
node tools/openapi.mjs
node tools/strings.mjs
xcodegen -q
# SwiftPM keeps what Package.swift said, whatever modules.json says since. What is in the environment is part of its key.
GALLERY_GRAPH="$(cat modules.json | shasum | cut -c1-16)"
export GALLERY_GRAPH
for scheme in "${@:-GalleryPreview}"; do
  log="build/$scheme.log"
  mkdir -p build
  if xcodebuild -project GalleryPreview.xcodeproj -scheme "$scheme" -destination "generic/platform=iOS Simulator" \
    -derivedDataPath build CODE_SIGNING_ALLOWED=NO build >"$log" 2>&1; then
    echo "$scheme built"
  else
    grep -E "error:" "$log" | head -20
    exit 1
  fi
done
