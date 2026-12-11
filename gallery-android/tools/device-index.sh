#!/usr/bin/env bash
# The device index on an emulator (ANDROID_SERIAL): real media store, permissions taken away, deaths, a reboot, a rebuilt store.
# device-index.sh [all|store|access|death|numbers] [count]. It empties DCIM, Pictures and Download, so it refuses a real phone.
set -euo pipefail
cd "$(dirname "$0")/.."
: "${ANDROID_SERIAL:?the serial of an emulator}"
[[ "$ANDROID_SERIAL" == emulator-* ]] || { echo "emulators only"; exit 1; }
part=${1:-all}
count=${2:-2000}
package=de.opennoodle.gallery.core.media.test
sdk=$(adb shell getprop ro.build.version.sdk | tr -d '\r')
if ((sdk >= 33)); then media=(READ_MEDIA_IMAGES READ_MEDIA_VIDEO); else media=(READ_EXTERNAL_STORAGE); fi
selected=READ_MEDIA_VISUAL_USER_SELECTED

permission() { local verb=$1; shift; for p in "$@"; do adb shell pm "$verb" "$package" "android.permission.$p"; done; }
wants() { [[ "$part" == all || "$part" == "$1" ]]; }

# A run that ends in a crash of the instrumentation is what some phases are for.
run() {
  local out
  out=$(adb shell am instrument -w -e class "$1" -e phase "${2:--}" -e count "$count" "$package/androidx.test.runner.AndroidJUnitRunner" || true)
  if [[ "${3:-}" == dies ]]; then
    grep -q 'Process crashed' <<<"$out" || { echo "$out"; echo "phase $2 should have died"; exit 1; }
  else
    grep -q '^OK' <<<"$out" || { echo "$out"; echo "FAILED: $1 ${2:-}"; exit 1; }
  fi
  [[ -z "${2:-}" ]] || grep -q "phase $2 begins" <<<"$(adb logcat -d -s GalleryDevice)" || { echo "there is no phase $2"; exit 1; }
  echo "ok: ${1##*.} ${2:-}"
}
phase() { run de.opennoodle.gallery.core.media.Phases "$@"; }
rebooted() { adb wait-for-device; until [[ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" == 1 ]]; do sleep 1; done; sleep 5; }

./gradlew -q :core:media:assembleDebugAndroidTest
adb uninstall "$package" >/dev/null 2>&1 || true
adb install -t core/media/build/outputs/apk/androidTest/debug/media-debug-androidTest.apk >/dev/null
adb shell settings put global verifier_verify_adb_installs 0
adb logcat -G 32M
adb logcat -c
permission grant "${media[@]}" ACCESS_MEDIA_LOCATION
((sdk >= 34)) && permission grant "$selected"

if wants store; then
  # A card, so that one can be taken out.
  if ! grep -q mounted <<<"$(adb shell sm list-volumes public)"; then
    adb shell sm set-virtual-disk true
    sleep 8
    disk=$(adb shell sm list-disks | tr -d '\r' | head -1)
    [[ -n "$disk" ]] && adb shell sm partition "$disk" public && sleep 8
  fi
  run de.opennoodle.gallery.core.media.MediaStoreTest
  run de.opennoodle.gallery.core.media.DeviceLibraryTest
fi

if wants access; then
  phase full
  if ((sdk >= 34)); then
    permission revoke "${media[@]}"
    phase partial
    permission revoke "$selected"
  else
    permission revoke "${media[@]}"
  fi
  phase none
  permission grant "${media[@]}"
  ((sdk >= 34)) && permission grant "$selected"
  ((sdk >= 34)) && phase again
  permission revoke ACCESS_MEDIA_LOCATION
  phase nolocation
  permission grant ACCESS_MEDIA_LOCATION
fi

if wants death || wants numbers; then
  phase make
  wants numbers && phase numbers
fi

if wants death; then
  phase midscan dies
  phase midhash dies
  phase rest
  adb reboot
  rebooted
  phase reboot
  provider=$(adb shell pm list packages | tr -d '\r' | sed -n 's/^package:\(com\.\(google\.\)\{0,1\}android\.providers\.media\.module\)$/\1/p')
  adb shell pm clear "$provider" >/dev/null
  # Android 11 may not mount the volume again by itself. Then its own scan of the disk fills the store.
  adb reboot
  rebooted
  adb shell content call --uri content://media --method scan_volume --arg external_primary >/dev/null
  phase rebuilt
fi

adb logcat -d -s GalleryDevice | grep GalleryDevice || true
