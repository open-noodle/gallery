#!/usr/bin/env bash
# What other apps hand over, on an emulator (ANDROID_SERIAL) against tools/testserver.sh's gallery: the rules of reading, shares and
# links the whole way, and a share whose process ends in the middle. GNA_SET and GNA_PORT_OFFSET as for testserver.sh.
set -euo pipefail
cd "$(dirname "$0")/.."
: "${ANDROID_SERIAL:?the serial of an emulator}"
[[ "$ANDROID_SERIAL" == emulator-* ]] || { echo "emulators only"; exit 1; }
package=de.opennoodle.gallery.preview.debug
port=$((24811 + ${GNA_PORT_OFFSET:-0}))
tools/testserver.sh up gallery
read -ra gradle_args <<<"${GNA_GRADLE_ARGS:-}"
./gradlew ${gradle_args[@]+"${gradle_args[@]}"} -q :app:assembleDebug :app:assembleDebugAndroidTest
adb install -r -t app/build/outputs/apk/debug/app-debug.apk >/dev/null
adb install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk >/dev/null
adb reverse "tcp:$port" "tcp:$port" >/dev/null
run() { adb shell am instrument -w -e class de.opennoodle.gallery.app.IncomingOnDeviceTest${1:+#$1} -e server "http://127.0.0.1:$port" ${2:+-e phase $2} \
  "$package.test/androidx.test.runner.AndroidJUnitRunner" || true; }
out=$(run); grep -q '^OK' <<<"$out" || { echo "$out"; echo FAILED; exit 1; }
echo "ok: rules, shares, links"
out=$(run signedInForTheShell sign-in); grep -q '^OK' <<<"$out" || { echo "$out"; echo FAILED; exit 1; }
adb shell am start -a android.intent.action.SEND -t video/mp4 --eu android.intent.extra.STREAM content://de.opennoodle.gallery.test.sender/clip.mp4 \
  -n "$package/de.opennoodle.gallery.app.MainActivity" >/dev/null
bounds() { # the middle of what has the resource id $1, or nothing
  adb shell uiautomator dump /sdcard/incoming.xml >/dev/null
  adb shell cat /sdcard/incoming.xml | python3 -c "
import re,sys
m=re.search(r'resource-id=\"$1\"[^>]*bounds=\"\\[(\\d+),(\\d+)\\]\\[(\\d+),(\\d+)\\]', sys.stdin.read())
print(f'{(int(m[1])+int(m[3]))//2} {(int(m[2])+int(m[4]))//2}' if m else '')"
}
page() { for _ in $(seq 1 20); do at=$(bounds upload); [[ -n "$at" ]] && return; sleep 1; done; echo "no page: $1"; exit 1; }
page "after the share"
# Left, and its process ended as Android ends one in the background; recents bring the task back.
adb shell input keyevent HOME
sleep 2
adb shell am kill "$package"
[[ -z "$(adb shell pidof "$package")" ]] || { echo "still running"; exit 1; }
adb shell am start -n "$package/de.opennoodle.gallery.app.MainActivity" -a android.intent.action.MAIN -c android.intent.category.LAUNCHER >/dev/null
page "after the death"
read -r x y <<<"$at"
adb shell input tap "$x" "$y"
token=$(adb shell run-as "$package" cat no_backup/incoming-test-user)
for _ in $(seq 1 60); do
  total=$(curl -fsS "http://127.0.0.1:$port/api/assets/statistics" -H "Authorization: Bearer $token" | jq .total)
  [[ "$total" == 1 ]] && break; sleep 1
done
[[ "$total" == 1 ]] || { echo "nothing was uploaded after the death"; exit 1; }
echo "ok: a share survives the end of its process"
