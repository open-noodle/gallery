#!/bin/sh
# The simulator the screen tests run on, made from nothing, so that a run here and one on CI start alike:
#   tools/test-sim.sh [NAME]   prints its id. NAME defaults to ios_s16_phone, which tools/grid-tests.sh takes.
# An iPhone 17 Pro, whose screen the tests' coordinates and counts are measured on, on the newest iOS runtime installed;
# English (US). A simulator of that name that is already there is set the same.
# The keyboard: a simulator made here draws the software keyboard's keys, and so do the clones Xcode makes of it for parallel
# testing (WORKERS=4): tools/grid-tests.sh turns off its minimizing for a hardware keyboard, and KeyboardTests checks.
set -eu
name=${1:-ios_s16_phone}
# Simulator.app's own setting, for a simulator it shows: the Mac's keyboard is not the phone's.
defaults write com.apple.iphonesimulator ConnectHardwareKeyboard -bool false
id=$(xcrun simctl list devices | grep "    $name (" | head -1 | sed -E 's/.*\(([0-9A-F-]{36})\).*/\1/' || true)
if [ -z "$id" ]; then
  # RUNTIME=com.apple.CoreSimulator.SimRuntime.iOS-27-0 pins one; else the newest that is not one device's own.
  runtime=${RUNTIME:-$(xcrun simctl list runtimes iOS | grep -v unavailable | grep -Eo 'com\.apple\.CoreSimulator\.SimRuntime\.iOS-[0-9]+-[0-9]+$' | sort -t- -k2,2n -k3,3n | tail -1)}
  [ -n "$runtime" ] || { echo "no iOS runtime installed" >&2; exit 1; }
  id=$(xcrun simctl create "$name" com.apple.CoreSimulator.SimDeviceType.iPhone-17-Pro "$runtime")
fi
xcrun simctl boot "$id" 2>/dev/null || true
xcrun simctl bootstatus "$id" >/dev/null
xcrun simctl spawn "$id" defaults write -g AppleLanguages -array en
xcrun simctl spawn "$id" defaults write -g AppleLocale en_US
xcrun simctl spawn "$id" defaults write com.apple.keyboard.preferences AutomaticMinimizationEnabled -bool false
# Shut down: a test run boots it with these, and parallel runs clone it only while it is shut down.
xcrun simctl shutdown "$id"
echo "$id"
