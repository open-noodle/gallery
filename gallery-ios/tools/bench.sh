#!/bin/sh
# Runs the benchmark on a simulator and copies its file: tools/bench.sh SIM OUTDIR LABEL [RUNS] [launch args]
#   SLOW=1 builds the deliberately slowed app, NOBUILD=1 reuses the last build, SCENES="scroll,fling" runs only those.
# On a device see Bench/README.md.
cd "$(dirname "$0")/.." || exit 1
sim=$1 out=$2 label=$3 runs=${4:-1}
if [ $# -ge 4 ]; then shift 4; else shift 3; fi
id=$(xcrun simctl list devices | grep "    $sim (" | head -1 | sed -E "s/.*\(([0-9A-F-]{36})\).*/\1/")
[ -n "$id" ] || { echo "no simulator $sim"; exit 1; }
app=de.opennoodle.gallery.bench
data=build/bench${SLOW:+-slow}
mkdir -p "$out" build
if [ -z "$NOBUILD" ]; then
  xcodegen -q || exit 1
  set -- "$@"
  xcodebuild -project GalleryPreview.xcodeproj -scheme GalleryBench -configuration Release -destination "generic/platform=iOS Simulator" \
    -derivedDataPath "$data" ARCHS=arm64 CODE_SIGNING_ALLOWED=NO ${SLOW:+"SWIFT_ACTIVE_COMPILATION_CONDITIONS=BENCH_SLOW"} build \
    >build/bench.log 2>&1 || { grep -E "error:" build/bench.log | sort -u | head; exit 1; }
fi
xcrun simctl boot "$id" 2>/dev/null
xcrun simctl bootstatus "$id" >/dev/null
xcrun simctl install "$id" "$data/Build/Products/Release-iphonesimulator/GalleryBench.app" || exit 1
n=1
while [ "$n" -le "$runs" ]; do
  name=$label-$n
  file=$(xcrun simctl get_app_container "$id" $app data)/Documents/bench-$name.json
  # A file from an earlier run of the same name would read as this one, done before it started.
  rm -f "$file"
  xcrun simctl launch --terminate-running-process "$id" $app -shell YES -memories 1 -big 1 -personal 1 -bench "$name" ${SCENES:+-scenes "$SCENES"} "$@" >/dev/null || exit 1
  tries=0
  until grep -qE '"done" : true|"refused" : ' "$file" 2>/dev/null; do
    tries=$((tries + 1))
    [ $tries -gt 400 ] && { echo "$name did not finish"; exit 1; }
    sleep 1
  done
  cp "$file" "$out/$name.json"
  grep -E '"refused"' "$out/$name.json" && echo "$name was refused"
  echo "$name load $(sysctl -n vm.loadavg)"
  n=$((n + 1))
done
xcrun simctl terminate "$id" $app 2>/dev/null
true
