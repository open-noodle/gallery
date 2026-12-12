# gallery-android/AGENTS.md

Rules for anyone (person or agent) building slices of `specs/2026-12-01-native-android-app-design.md`. Read that spec's sections 4, 5, 6, 7, 8, 9, 10 and appendices A to C for your slice, `README.md` here, and `CLAUDE.md` at the repository root.

## Way of working

- Behaviours first, as Given/When/Then, from the spec, appendix A/B/C rows and the Flutter code and tests for the same feature. Then tests watched failing for the expected reason, then code, then one end-to-end test across every seam. No plan files. Code that arrived before its test is mutation-checked: break one line at a time, see a test fail.
- A test never observed failing is not a test. State what was not seen failing.
- Parity comes from `mobile/` (main plus `origin/rebase/upstream-rolling-v4.0`). Where the spec says "changed", do that. Never copy a suspected Flutter bug; record it.
- Screens: the look follows the prototype (`prototypes/native-android` on the newest prototype branch) and its motion tokens; every screen has empty, loading, error, offline and permission states, light and dark, right-to-left, 200% font, TalkBack, tablet and landscape, survives process death, and passes the offline check (4.12). A screen without a prototype uses Flutter's structure in the prototype's visual language. Motion uses `ui:motion` only.
- The owner approves the *feel* on a device; a slice is "code complete" without it. Say which approvals are pending. Never claim them.
- Settings ship with the feature that uses them. Strings: overlay `i18n/gallery/` en plus the nine locales, reuse keys, run `node i18n/gallery/merge.mjs --check` and prettier.
- Close the slice's ledger rows: `node gallery-android/parity/ledger.mjs check --slice N`.
- Device deletion sits behind `DeviceDeletionSwitch`, which the owner turned on on 2026-12-06 (ahead of slice 11's soak). Every deletion still goes through Android's own question, a copy said to be on the server is read, hashed and checked with the server again just before it goes, and `DeviceDeletionRuleTest` keeps every other way to the media store's deletion shut.

## Build

- `ANDROID_HOME=/opt/homebrew/share/android-commandlinetools`, JDK 21. Use `./gradlew --no-daemon …`. **Never `gradlew --stop`**: the daemon is shared and it kills other builds.
- Gate before reporting: `./gradlew --no-daemon check assembleDebug assembleRelease compileDebugAndroidTestKotlin`, `node gallery-android/parity/ledger.test.mjs` via `node --test`, `python3 -m unittest` in `tools/` when touched. Add modules and edges in `ModuleGraph.kt` only as 4.1 allows.
- Release builds run R8: check that what you ship survives it (resources by name, reflection, Compose).
- Benchmarks: a slice adding drawing, image, database, motion or background work adds scenes and commits results; the phone binds, the tablet only warns on small slowdowns.

## Devices and shared machine

- Your own AVD only, named `gna_<slice>…`, at most two running, killed when done. Never touch other AVDs or emulators (`emulator-5560` is another project's). Emulators share one network daemon: no heavy emulator networking.
- No personal details in anything committed (files or commit messages): write "the owner", never a name, email, server address or device owner's details. The branch is pushed.
- A device lock is yours only if your own `mkdir` of it succeeded. Never write into, reuse, rename or remove a lock directory you did not create, and never use the device while one exists. Numbers taken while someone else held the lock are invalid.
- Stop processes by PID you started, never `pkill -f` or `killall` by a name: other sessions run the same tools. Mutation runs use their own worktree and restore the file in a trap; after a run check `git status` is clean.
- On the tablet 8dcc0b0fb8e7 the app `de.opennoodle.gallery.preview` is signed in to the owner's own server: never install, launch, drive, clear, screenshot or read logs of it there. Use `bench.host`, `preview.debug` or an emulator.
- Waiting: never `until ! pgrep -f something` or `ps | grep something` in a loop: it finds its own command line and never ends. Run the job itself in the background and be notified, or wait on its PID. The machine is shared and often overloaded: timings on it prove nothing, use one emulator and one build at a time. If `uptime` shows a load over 60, wait before heavy steps (build, emulator, e2e): another session may be running a load test. Flaky failures under load are re-run when the load is low before they are believed or dismissed.
- Physical devices (phone `R5CR910DN5F`, tablet `8dcc0b0fb8e7`): benchmarks and looks allowed any time. Take `mkdir <scratchpad>/lock-<serial>` first (wait while it exists, at most 25 minutes, `rmdir` after). Never press power, change settings, reboot, touch photos or other apps; never report numbers from a locked screen. Create device test files only under a folder of your own and delete them. On the tablet never uninstall a test package and use one fixed id per app (each new id asks the owner); on the phone uninstalling is fine.
- Test servers: only `tools/testserver.sh` (unique project and ports). Never a real server.
- Other agents run at the same time. Work in your own worktree. Do not edit another agent's files; if you must, say so in your report.

## Git

Small commits, measured tone, no Co-Authored-By, no push. Never write an upstream PR as `#12345` (write `immich-12345`). Rebase/merge `feat/native-android` before reporting. Report: what works, seen failing, numbers, deviations from the spec, suspected Flutter or server bugs, what later slices need, what is not tested, pending owner approvals. Claims in reports are spot-checked.
