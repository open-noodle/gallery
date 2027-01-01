# Running the real-app benchmark

Step by step, for agents and people. What it measures and why: `specs/2026-12-31-native-real-app-bench-design.md`. Notes for each
platform: "The real app over a large library" in `gallery-android/README.md` and `gallery-ios/Bench/README.md`.

All commands are run from the repository root.

## 1. Before a run

- **Ask the owner of the device first, for every device.** A run replaces the app `de.opennoodle.gallery.preview` and deletes its data.
  The store app is never touched. Say which build will be measured and how long it takes.
- Time for one build: about half an hour on Android, 45 minutes on iOS.
- Ask for this on the device, and do not do it yourself: plugged in, unlocked, auto-lock off, left alone and not turned.
  - Android: USB debugging allowed. Xiaomi asks on the screen before each install and gives up after seconds: someone has to accept.
  - iPhone and iPad: same Wi-Fi as the computer, Developer Mode on, and Settings → Developer → Enable UI Automation on. The first run
    may ask for the passcode, for about a minute. The driver answers the app's own questions (local network, photos, connection).
- Android: take the device's lock (`gallery-android/AGENTS.md`), set `JAVA_HOME` (JDK 21) and `ANDROID_HOME`, put `adb` on the `PATH`.
- Docker has to run. Ports 28811 and 28812 have to be free (100 more for each further server).

The first time, make the library. It takes a few minutes and is kept in `~/.cache/gallery-realbench`:

```bash
uv run --with pillow --with piexif gallery-android/tools/realbench/library.py up
```

## 2. Run

Run it in the background and read its log: it prints each journey as it starts.

```bash
adb devices                          # SERIAL
xcrun devicectl list devices         # UDID: with --json-output FILE, hardwareProperties.udid

python3 gallery-android/tools/realbench/run.py SERIAL v6.1.0
python3 gallery-android/tools/realbench/ios.py UDID v6.1.0
```

- **A new kind of device, or a changed step:** first `--trial`, one pass of each journey, which leaves no result in the repository.
- **To compare builds:** `run.py SERIAL v6.1.0 HEAD v6.1.0`. How far the two measurements of the same build are apart is the noise.
- **Several devices at once:** give each its own server with `REALBENCH_SERVER=2`, `3` and so on in front. Start one after the
  other's first sync. Other heavy work on the computer can slow down what waits for the server, so say so with the results.

## 3. When it fails

The last line starts with `not a result:` and says what was missing and what was on the screen instead.

- What was measured by then is kept in a `.partial` file beside where the result would be. Fix the cause, then go on from there:
  `run.py SERIAL v6.1.0 --resume FILE.partial`. It installs and signs in again, then skips what it has.
- Look at the screen before you change a step: `adb -s SERIAL exec-out screencap -p`, or the `.log` and `.xcresult` of the journey in
  the folder that `ios.py` prints first.
- `Timed out while enabling automation mode` (iOS): the passcode question was not answered, or UI Automation is off.
- `the app on the device is not the build` (Android): the install was not accepted on the screen.
- A step that no longer finds its page: the steps are in `gallery-android/bench/…/RealAppBenchmark.kt` and
  `gallery-ios/Bench/RealApp/RealAppTests.swift`. Change both apps' step alike. Lists are longer on a phone or an upright tablet than on
  your emulator.

## 4. Results

```bash
python3 gallery-android/tools/realbench/report.py gallery-android/bench/real-results/DATE/MODEL
python3 gallery-android/tools/realbench/report.py gallery-ios/Bench/real-results/DATE/MODEL
```

- Commit the `.json`, never a `.partial`. It holds no serial number; keep it so, and keep them out of commit messages too.
- Compare only results of the same device and the same `library` version, and iOS only with iOS: XCTest takes 0.3 to 0.5 s to touch
  and look, so the shortest iOS times are that limit and not the app.
- Less than 5 %, or less than the noise, is no difference.
- A time that looks odd is checked against the journey's log before it is reported as the app's.

## 5. Afterwards

- `python3 gallery-android/tools/realbench/library.py down`, with the same `REALBENCH_SERVER`. `ios.py` does it itself, `run.py` does not.
- Release the lock, shut down simulators and emulators you started, and tell the owner the device is free again.
