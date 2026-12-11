#!/bin/sh
# Runs the benchmark on a device and commits nothing: tools/bench-device.sh DEVICE TAG [RUNS] [launch args]
#   DEVICE is its name or identifier as `xcrun devicectl list devices` shows it. Each run lands in
#   Bench/results/TAG/CLASS/run-N.json (CLASS iphone or ipad), with what the covered code held (`compare.mjs digest`), the
#   commit, whether the tree had changes, and the app's checksum, which `compare.mjs ci` reads.
#   NOBUILD=1 reuses the last build, SCENES="scroll,rest" runs only those (such a run does not count for the gate).
# Before: unlock the device, put it on a table, let it cool, turn off Low Power Mode and auto-lock, close other apps.
# A run on a locked or covered screen is refused by the bench itself and stops this script.
# devicectl reaches simulators too: one of those (ios_s16_phone) proves the plumbing, and its runs go to build/results-simulated,
# never to Bench/results.
cd "$(dirname "$0")/.." || exit 1
device=$1 tag=$2 runs=${3:-3}
[ -n "$device" ] && [ -n "$tag" ] || { sed -n '2,8p' "$0"; exit 2; }
if [ $# -ge 3 ]; then shift 3; else shift 2; fi
app=de.opennoodle.gallery.bench
data=build/device
mkdir -p build
list=build/devices.json
xcrun devicectl list devices --json-output "$list" >/dev/null 2>&1 || { echo "devicectl cannot list devices"; exit 1; }
# udid, the class, the model.
# shellcheck disable=SC2016 # JavaScript, with its own template strings.
facts=$(node -e '
  const [file, want] = process.argv.slice(1);
  const all = JSON.parse(require("fs").readFileSync(file, "utf8")).result?.devices ?? [];
  const d = all.find((d) => [d.identifier, d.hardwareProperties?.udid, d.deviceProperties?.name].includes(want));
  if (!d) { console.error(`no device ${want}: ${all.map((d) => d.deviceProperties?.name).join(", ")}`); process.exit(1); }
  const h = d.hardwareProperties ?? {};
  console.log(h.udid, /ipad/i.test(h.deviceType ?? h.productType ?? "") ? "ipad" : "iphone", h.productType ?? "?", h.reality ?? "physical");
' "$list" "$device") || exit 1
read -r udid class model reality <<EOF
$facts
EOF
echo "$device: $model ($class, $reality), $udid"
if [ "$reality" = simulated ]; then
  data=build/device-simulated
  platform="iOS Simulator" products=Release-iphonesimulator results=build/results-simulated
  xcrun simctl boot "$udid" 2>/dev/null
  xcrun simctl bootstatus "$udid" >/dev/null
else
  platform=iOS products=Release-iphoneos results=Bench/results
fi
if [ -z "$NOBUILD" ]; then
  xcodegen -q || exit 1
  if [ "$reality" = simulated ]; then
    set -- ARCHS=arm64 CODE_SIGNING_ALLOWED=NO -- "$@"
  else
    set -- -allowProvisioningUpdates -- "$@"
  fi
  extra=""
  while [ "$1" != -- ]; do extra="$extra $1"; shift; done
  shift
  # shellcheck disable=SC2086
  xcodebuild -project GalleryPreview.xcodeproj -scheme GalleryBench -configuration Release -destination "platform=$platform,id=$udid" \
    -derivedDataPath "$data" $extra build >build/bench-device.log 2>&1 \
    || { grep -E "error:" build/bench-device.log | sort -u | head; exit 1; }
fi
bundle="$data/Build/Products/$products/GalleryBench.app"
xcrun devicectl device install app --device "$udid" "$bundle" >/dev/null || exit 1
sources=$(node tools/compare.mjs digest HEAD)
commit=$(git rev-parse HEAD)
dirty=false
# Its own results are not a change of what it measures.
[ -n "$(git status --porcelain -- . ':!Bench/results')" ] && dirty=true
built=$(shasum -a 256 "$bundle/GalleryBench" | cut -c1-16)
out=$results/$tag/$class
mkdir -p "$out"
n=1
while [ "$n" -le "$runs" ]; do
  name=$tag-$n
  xcrun devicectl device process launch --device "$udid" --terminate-existing -- $app -shell YES -memories 1 -big 1 -personal 1 -bench "$name" \
    ${SCENES:+-scenes "$SCENES"} "$@" >/dev/null || exit 1
  file=build/bench-$name.json
  rm -f "$file"
  tries=0
  # About seven minutes at 200,000 photos; the file is written after each scene.
  until grep -qE '"done" : true|"refused" : ' "$file" 2>/dev/null; do
    tries=$((tries + 1))
    [ $tries -gt 180 ] && { echo "$name did not finish"; exit 1; }
    sleep 10
    if [ "$reality" = simulated ]; then
      # devicectl cannot copy a simulator's files.
      cp "$(xcrun simctl get_app_container "$udid" $app data)/Documents/bench-$name.json" "$file" 2>/dev/null
    else
      xcrun devicectl device copy from --device "$udid" --domain-type appDataContainer --domain-identifier $app \
        --source "Documents/bench-$name.json" --destination "$file" >/dev/null 2>&1
    fi
  done
  if grep -qE '"refused" : ' "$file"; then
    echo "$name was refused: $(node -e 'console.log(require(process.argv[1]).refused)' "$PWD/$file")"
    exit 1
  fi
  node -e '
    const fs = require("fs");
    const [file, to, sources, commit, dirty, built, only] = process.argv.slice(1);
    const run = JSON.parse(fs.readFileSync(file, "utf8"));
    Object.assign(run, { sources, commit, dirty: dirty === "true", built, ...(only ? { only } : {}) });
    fs.writeFileSync(to, JSON.stringify(run, undefined, 1) + "\n");
  ' "$file" "$out/run-$n.json" "$sources" "$commit" "$dirty" "$built" "$SCENES"
  node tools/compare.mjs budgets "$out/run-$n.json"
  n=$((n + 1))
done
echo "$runs runs in $out. Commit them with the change they measure."
true
