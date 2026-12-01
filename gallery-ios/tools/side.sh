#!/bin/sh
# The same script of touches in the prototype and in the bench app, frames next to each other, prototype on the left:
#   tools/side.sh SIM OUTDIR "prototype args" "bench args" "steps"
# NOBUILD=1 reuses the last builds. Needs the prototype's photos (prototypes/native-ios/tools/fixtures.sh).
here=$(cd "$(dirname "$0")" && pwd)
sim=$1 out=$2
mkdir -p "$out/proto" "$out/bench"
xcrun simctl boot "$sim" 2>/dev/null
xcrun simctl bootstatus "$sim" >/dev/null
xcrun simctl status_bar "$sim" override --time 9:41 --batteryState charged --batteryLevel 100 --wifiBars 3 --cellularBars 4 2>/dev/null
[ -n "$NOBUILD" ] || "$here/../../prototypes/native-ios/tools/run.sh" "$sim" >/dev/null || exit 1
"$here/drive.sh" "$sim" "$out/bench" "$4" "$5" | sed 's/^/bench  /'
APP=de.opennoodle.gallery.proto NOBUILD=1 "$here/drive.sh" "$sim" "$out/proto" "$3" "$5" | sed 's/^/proto  /'
swift "$here/side.swift" "$out"
