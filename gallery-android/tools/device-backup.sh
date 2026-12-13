#!/usr/bin/env bash
# Backup on an emulator (ANDROID_SERIAL) against tools/testserver.sh's gallery, or the variant in GNA_VARIANT: the real media store,
# edits, a kill in the middle of an upload. Empties the emulator's camera folder. GNA_SET and GNA_PORT_OFFSET as for testserver.sh.
set -euo pipefail
cd "$(dirname "$0")/.."
: "${ANDROID_SERIAL:?the serial of an emulator}"
[[ "$ANDROID_SERIAL" == emulator-* ]] || { echo "emulators only"; exit 1; }
package=de.opennoodle.gallery.preview.debug
variant=${GNA_VARIANT:-gallery}
case "$variant" in gallery) port=24811 ;; old) port=24812 ;; immich) port=24813 ;; *) echo "unknown variant $variant"; exit 1 ;; esac
port=$((port + ${GNA_PORT_OFFSET:-0}))
sdk=$(adb shell getprop ro.build.version.sdk | tr -d '\r')
if ((sdk >= 34)); then media=(READ_MEDIA_IMAGES READ_MEDIA_VIDEO READ_MEDIA_VISUAL_USER_SELECTED)
elif ((sdk >= 33)); then media=(READ_MEDIA_IMAGES READ_MEDIA_VIDEO)
else media=(READ_EXTERNAL_STORAGE); fi

tools/testserver.sh up "$variant"
read -ra gradle_args <<<"${GNA_GRADLE_ARGS:-}"
./gradlew ${gradle_args[@]+"${gradle_args[@]}"} -q :app:assembleDebug :app:assembleDebugAndroidTest
adb uninstall "$package" >/dev/null 2>&1 || true
adb shell 'rm -rf /sdcard/DCIM/*; content delete --uri content://media/external/file --where "media_type=1 OR media_type=3"' >/dev/null
adb install -t app/build/outputs/apk/debug/app-debug.apk >/dev/null
adb install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk >/dev/null
for p in "${media[@]}" ACCESS_MEDIA_LOCATION; do adb shell pm grant "$package" "android.permission.$p"; done
# The cellular network, which costs: the first phase sees that nothing goes before it may.
adb shell svc data enable
adb shell svc wifi disable
adb logcat -G 16M
adb logcat -c
adb reverse "tcp:$port" "tcp:$port" >/dev/null

phase() {
  local out
  out=$(adb shell am instrument -w -e class de.opennoodle.gallery.app.BackupOnDeviceTest -e phase "$1" -e server "http://127.0.0.1:$port" \
    "$package.test/androidx.test.runner.AndroidJUnitRunner" || true)
  grep -q "phase $1 begins" <<<"$(adb logcat -d -s GalleryBackup)" || { echo "$out"; echo "there is no phase $1"; exit 1; }
  if [[ "${2:-}" == dies ]]; then
    grep -q 'Process crashed' <<<"$out" || { echo "$out"; echo "phase $1 should have died"; exit 1; }
  else
    grep -q '^OK' <<<"$out" || { echo "$out"; adb logcat -d | grep -E ' (backup|GalleryBackup)' | tail -40; echo "FAILED: $1"; exit 1; }
  fi
  echo "ok: $1"
  adb shell am force-stop "$package"
}

phase upload
phase edit
phase dies dies
phase after
adb logcat -d -s GalleryBackup | grep -E ' ms|assets|killed'
