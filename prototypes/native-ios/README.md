# Native iOS look-and-feel prototype (throwaway)

Swift only: a UIKit timeline, with SwiftUI and the system's tab bar, sheets and navigation around it. Runs on bundled fake
data. No server, sync, backup or tests. Not part of any build or release. Counterpart of `prototypes/native-android/`.

    tools/fixtures.sh            # once: copies the photos the Android prototype downloaded (or run its tools/fetch_fixtures.py)
    tools/run.sh [simulator]     # build, install, launch; default gni_phone

Hidden panel: hold the Photos title, or Account, Prototype panel. Launch arguments: `-big 1` (200,000 photos), `-bench 1`, `-mode offline`,
`-tab 2`, `-panel 1`.

Scripted touches and screenshots: `tools/drive.sh` (steps in `Drive/Drive.swift`). Findings: `specs/research/2026-12-01-native-ios-prototype.md`.
