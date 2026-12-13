#!/usr/bin/env bash
# Sign-in, sync and the device index together, on an emulator (ANDROID_SERIAL) against tools/testserver.sh's gallery: a photo on
# both sides shows once, a new one within two seconds, and all of it without the server. Empties the emulator's camera folder.
# GNA_SET and GNA_PORT_OFFSET as for testserver.sh.
set -euo pipefail
cd "$(dirname "$0")/.."
: "${ANDROID_SERIAL:?the serial of an emulator}"
[[ "$ANDROID_SERIAL" == emulator-* ]] || { echo "emulators only"; exit 1; }
package=de.opennoodle.gallery.preview.debug
port=$((24811 + ${GNA_PORT_OFFSET:-0}))
sdk=$(adb shell getprop ro.build.version.sdk | tr -d '\r')
if ((sdk >= 34)); then media=(READ_MEDIA_IMAGES READ_MEDIA_VIDEO READ_MEDIA_VISUAL_USER_SELECTED)
elif ((sdk >= 33)); then media=(READ_MEDIA_IMAGES READ_MEDIA_VIDEO)
else media=(READ_EXTERNAL_STORAGE); fi

tools/testserver.sh up gallery
read -ra gradle_args <<<"${GNA_GRADLE_ARGS:-}"
./gradlew ${gradle_args[@]+"${gradle_args[@]}"} -q :app:assembleDebug :app:assembleDebugAndroidTest
adb uninstall "$package" >/dev/null 2>&1 || true
adb shell 'rm -rf /sdcard/DCIM/*; content delete --uri content://media/external/file --where "media_type=1 OR media_type=3"' >/dev/null
adb install -t app/build/outputs/apk/debug/app-debug.apk >/dev/null
adb install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk >/dev/null
for p in "${media[@]}" ACCESS_MEDIA_LOCATION; do adb shell pm grant "$package" "android.permission.$p"; done
adb logcat -G 16M
adb logcat -c

phase() {
  local out
  out=$(adb shell am instrument -w -e class de.opennoodle.gallery.app.SyncAndDeviceTest -e phase "$1" -e server "http://127.0.0.1:$port" \
    "$package.test/androidx.test.runner.AndroidJUnitRunner" || true)
  if ! grep -q '^OK' <<<"$out" || ! grep -q "phase $1 begins" <<<"$(adb logcat -d -s GalleryBoth)"; then echo "$out"; echo "FAILED: $1"; exit 1; fi
  echo "ok: $1"
  adb shell am force-stop "$package"
}

adb reverse "tcp:$port" "tcp:$port" >/dev/null
phase online
adb reverse --remove "tcp:$port"
phase offline
adb reverse "tcp:$port" "tcp:$port" >/dev/null
phase back
adb logcat -d -s GalleryBoth | grep ' ms'
