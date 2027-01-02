# gallery-android/AGENTS.md

Rules for anyone (person or agent) changing the native Android app. Read `README.md` here for the
area you touch, and `AGENTS.md` at the repository root (its "Native apps" section: a change goes into both apps).

## Way of working

- Behaviours first, as Given/When/Then, from the Flutter code and tests for the same feature. Then
  tests watched failing for the expected reason, then code, then one end-to-end test across every seam. Code that arrived before its
  test is mutation-checked: break one line at a time, see a test fail.
- A test never observed failing is not a test. Say what was not seen failing.
- Parity comes from `mobile/`. Never copy a suspected Flutter bug; record it.
- Screens: every screen has empty, loading, error, offline and permission states, light and dark, right-to-left, 200% font, TalkBack,
  tablet and landscape, survives process death, and passes the offline check. A new screen follows the existing ones'
  visual language (`ui:design`). Motion uses `ui:motion` only.
- The owner approves the *feel* of a screen on a device; say which approvals are pending, never claim them.
- Settings ship with the feature that uses them. Strings: overlay `i18n/gallery/` en plus the twelve locales, reuse keys, run
  `node i18n/gallery/merge.mjs --check` and prettier.
- Keep the parity ledger in step: `node gallery-android/parity/ledger.mjs check` (`parity/README.md`).
- Device deletion sits behind `DeviceDeletionSwitch` (on). Every deletion goes through Android's own question, a copy said to be on
  the server is read, hashed and checked with the server again just before it goes, and `DeviceDeletionRuleTest` keeps every other way
  to the media store's deletion shut.

## Build

- JDK 21 and an Android SDK in `ANDROID_HOME`. Use `./gradlew --no-daemon …`; never `gradlew --stop`, which kills other builds
  sharing the daemon.
- Gate before reporting: `./gradlew --no-daemon check assembleDebug assembleRelease compileDebugAndroidTestKotlin`,
  `node --test gallery-android/parity/ledger.test.mjs`, and `python3 -m unittest discover -s tests` in `tools/` when touched. Add
  modules and edges in `ModuleGraph.kt` only as its rules allow: a feature never sees another, and only `app` sees implementations.
- Release builds run R8: check that what you ship survives it (resources by name, reflection, Compose).
- Benchmarks: a change to drawing, images, the database, motion or background work adds scenes and, when the devices are at
  hand, commits results (`bench/README.md`). CI does not ask for them. The phone binds, the tablet only warns on small slowdowns.
- How the shipped app behaves with 200,000 photos, on both platforms: follow `tools/realbench/README.md`. It wipes the preview app on
  the device, so ask its owner first.

## Devices and shared machines

- Emulators of your own only, at most two running, killed when done. Never touch emulators or devices another session uses.
- No personal details in anything committed (files or commit messages): write "the owner", never a name, email, server address,
  device serial or local path.
- Physical devices: take a lock (`mkdir <scratchpad>/lock-<serial>`; it is yours only if your own `mkdir` succeeded, `rmdir` it after)
  and never use a device while someone else's lock exists; numbers taken meanwhile are invalid. Never press power, change settings,
  reboot, touch photos or other apps, and never report numbers from a locked screen. Create device test files only under a folder of
  your own and delete them. A device where the app is signed in to a real account is not a test device: use `bench.host`,
  `preview.debug` or an emulator there.
- Stop processes by the PID you started, never `pkill -f` or `killall` by a name. Wait on a job's PID or run it in the background,
  never in a loop over `pgrep -f`/`ps | grep`, which finds its own command line. Timings on a loaded machine prove nothing; re-run a
  failure seen under load before believing or dismissing it.
- Test servers: only `tools/testserver.sh` (unique project and ports). Never a real server.
- Mutation runs use their own worktree and restore the file in a trap; afterwards `git status` is clean.

## Git

Small commits, measured tone, no Co-Authored-By. Never write an upstream PR as `#12345` (write `immich-12345`). Report what works,
what was seen failing, numbers, deviations from the Flutter app, suspected Flutter or server bugs, what is not tested, and pending owner
approvals. Claims in reports are spot-checked.
