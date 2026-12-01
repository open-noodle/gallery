# Native Android look-and-feel prototype (throwaway)

Kotlin only: a custom-drawn timeline `View`, with Compose for everything around it. Read-only against a server.
No backup, no sync, no offline, no tests. Not part of any build or release.

    ./gradlew :app:installRelease

Learnings, results and how to benchmark: `specs/research/2026-12-01-native-android-prototype.md`.

Start straight into the public demo library, optionally inflated to 200k photos:

    adb shell am start -n de.opennoodle.gallery.proto/.MainActivity --ez demo true --ez stress true
