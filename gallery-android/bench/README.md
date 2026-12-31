# Benchmarks

What is here: `probe` (the harness), `host` (the app it measures: the app as it is signed in, `BenchApp`, its shell, tabs and what opens over
them as `AppContent` puts them, over a made-up index of 200,000, its pictures through the app's own
pipeline from generated files), `pure` (pure code in JVM tests),
`src` (Macrobenchmark, profiles, smoke tests), `results` (committed runs), `budgets.toml` (limits, and which code needs
results), `noise.toml` (measured noise). How to run and judge: `../README.md`, "Performance gate".

`src/…/RealAppBenchmark.kt` measures the real app over a large library instead, any build of it, and keeps its runs in `real-results`:
`../README.md`, "The real app over a large library". Budgets and `ci` do not apply to it.

## What needs results

`[[ci.covered]]` in `budgets.toml` maps paths to the scenes that cover them. `tools/compare.py ci` asks a branch for results
only when it changes a listed path, and then for every scene of that entry, from both devices. Everything else (`core:db`,
`core:sync`, `core:backup`, the features no scene draws) needs none: the app that is measured does not run it. A path a base
lists cannot be taken off by the branch that changes it.

## Code a scene should cover

1. Make the measured app contain the code: a dependency in `host/build.gradle.kts`, the edge in `ModuleGraph`.
2. Add the scene: `scene("name", Kind.…)` in a `SceneProvider` (`probe`). Load that runs under other scenes, such as a sync,
   is started in a `step` before them, in scenes with their own names.
3. Add a budget if the scene needs one of its own: `[phone.scenes."name"]`, or a new `[kinds.…]`.
4. List it in the same commit:

   ```toml
   [[ci.covered]]
   paths = ["core/db/src/main/**"]
   scenes = ["name"]
   ```

   A test fails when a listed scene does not exist.
5. After the last code change, `tools/bench.py TAG SERIAL SERIAL`, then commit `results/TAG`. A new scene has only its
   budget to meet until a later baseline contains it.

## Noise

`noise.toml` holds, per device and scene, how far two medians of three runs of one build are apart (`tools/compare.py noise TAG`,
ten runs or more; `[tags]` names the results it was measured from). A difference to the baseline within it is not a regression.

The noise was measured with an earlier host app that drew the grid alone, so it covers the grid's scenes only; the others are held
to the floors in `budgets.toml`. On the tablet, sessions differ by more than the runs within them: its noise comes from eight sessions
of two runs over three and a half hours, and temperature, brightness and thermal status did not explain the differences, so
`bench.py` waits for none of them.

**Control.** Whether the noise is right is checked by three more runs of the build it was measured with, compared with
`tools/compare.py check TAG --baseline <the noise's tag>`: it passes with no `WARN` and no `FAIL … noise`. If it fails, the noise
was underestimated: measure ten runs again instead of moving a limit to fit. `preliminary` in `noise.toml` lists the devices
whose control has not passed: there a regression beyond the noise only warns, while budgets, stalls, missing scenes and broken runs
fail as everywhere. The tablet is preliminary: with 62 metrics each held to its 99th percentile, one miss is what chance alone
often gives, so the rule needs a limit for all metrics together before it can pass.
