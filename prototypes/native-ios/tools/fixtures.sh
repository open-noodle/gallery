#!/bin/sh
# Copies the fixtures fetched by the Android prototype: tools/fixtures.sh [path to its app/src/main/assets/fx]
cd "$(dirname "$0")/.." || exit 1
src=${1:-../../../native-android-prototype/prototypes/native-android/app/src/main/assets/fx}
[ -d "$src" ] || { echo "not found: $src"; exit 1; }
rm -rf fx && cp -R "$src" fx
