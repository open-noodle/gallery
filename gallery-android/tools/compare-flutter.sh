#!/usr/bin/env bash
# The checksums and album choices of the debug app on the connected device against a database the Flutter app exported
# (Settings, Sync status, Export database). compare-flutter.sh <export.sqlite> [--take-choices]
#
# Sign in to the debug app with the same account, open it and give it full access. --take-choices once, so that the same albums
# are hashed; then again without it when hashing is UpToDate. It reads the phone and uploads nothing.
set -euo pipefail
export_file=${1:?the exported database}
package=de.opennoodle.gallery.preview.debug
choices=false
[[ "${2:-}" == --take-choices ]] && choices=true
adb push "$export_file" /data/local/tmp/flutter.sqlite >/dev/null
adb shell "run-as $package sh -c 'mkdir -p files && rm -f files/comparison.txt files/flutter.sqlite* && cat > files/flutter.sqlite' < /data/local/tmp/flutter.sqlite; rm /data/local/tmp/flutter.sqlite"
adb shell am broadcast --receiver-foreground -n "$package/de.opennoodle.gallery.app.CompareReceiver" --ez choices "$choices" >/dev/null
for _ in $(seq 120); do
  if adb shell "run-as $package cat files/comparison.txt" 2>/dev/null; then
    adb shell "run-as $package sh -c 'rm -f files/flutter.sqlite* files/comparison.txt'"
    exit
  fi
  sleep 1
done
echo "no answer"
exit 1
