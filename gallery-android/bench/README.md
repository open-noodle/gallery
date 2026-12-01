# Benchmarks

What is here: `probe` (the harness), `host` (the app it measures: the real grid over a made-up index of 200,000, its pictures through the app's own
pipeline from generated files, and the shell), `pure` (pure code in JVM tests),
`src` (Macrobenchmark, profiles, smoke tests), `results` (committed runs), `budgets.toml` (limits, and which code needs
results), `noise.toml` (measured noise). How to run and judge: `../README.md`, "Performance gate".

## What needs results

`[[ci.covered]]` in `budgets.toml` maps paths to the scenes that cover them. CI asks a branch for results only when it changes
a listed path, and then for every scene of that entry, from both devices. Everything else (`core:db`, `core:sync`,
`core:backup`, the features) needs none: the app that is measured does not contain it yet. A path a base lists cannot be
taken off by the branch that changes it.

## A slice that adds its code

1. Make the measured app contain the code: a dependency in `host/build.gradle.kts`, the edge in `ModuleGraph`.
2. Add the scene: `scene("name", Kind.…)` in a `SceneProvider` (`probe`). Load that runs under other scenes, such as a sync,
   is started in a `step` before them, in scenes with their own names.
3. Add a budget if section 9 has one: `[phone.scenes."name"]`, or a new `[kinds.…]`.
4. List it in the same commit:

   ```toml
   [[ci.covered]]
   paths = ["core/db/src/main/**"]
   scenes = ["name"]
   ```

   A test fails when a listed scene does not exist.
5. After the last code change, `tools/bench.py slice-N SERIAL SERIAL`, then commit `results/slice-N`. A new scene has only its
   budget to meet until a later baseline contains it.

## Control: is the noise right?

Three more runs of the build the noise was measured with have to pass, with no limit touched. One command, the devices
unlocked, plugged in and left alone; `HOST_APK` is the APK of the `slice-3` runs (its sha256 is in every run's first line):

```bash
tools/bench.py slice-3-control-N $SERIAL --runs 3 --retries 1 --apk $HOST_APK; tools/compare.py check slice-3-control-N --only tablet
```

On the tablet the app stays installed: it asks the owner on screen before a new package is installed, not before `install -r`.

The result stands whatever it is. If it fails, the noise was underestimated: measure ten runs again (`tools/compare.py noise`)
instead of moving a limit to fit. `preliminary` in `noise.toml` lists the devices whose control has not passed yet:
there a regression beyond the noise only warns, while budgets, stalls, missing scenes and broken runs fail as everywhere.

- `slice-3-control` on the tablet failed at first (drag select by one slow frame, pinch in with a gap of 58 ms). The
  slow-frame floor and the pinch-in entry in `budgets.toml` were set after seeing it, so it proves nothing about them.
- `slice-3-control-2` (same APK, no limit touched) passed on the phone and failed on the tablet: pinch in, a gap of 75 ms in
  all three runs against 29 ms ± 33; fling days and pinch out just over 1% slow frames; the screen full after 607 ms against
  484 ms ± 100. The tablet's sessions differ by more than the runs within them, so ten runs in two sessions underestimate its
  noise. Nothing was adjusted; a failure on the tablet cannot be told from noise until it is measured over more sessions.
