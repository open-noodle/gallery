# Native Android prototype: what we learned

Input for the session that specs the full app. It covers what was built, what the owner decided, which structures held up
on real devices, which did not, and how to measure the next version. It is not a spec and makes no scope decisions.

- **Code:** `prototypes/native-android/` (Kotlin, about 3,600 lines), on branch `worktree-native-android-prototype`.
- **Raw benchmark output:** `prototypes/native-android/bench/`. **Scripts:** `prototypes/native-android/tools/`.
- Each claim below is **measured**, **inferred** (fits the evidence, not traced) or **untested**.

## 1. Context

Immich announced a native iOS proof of concept (SwiftUI/UIKit over a Rust core, discussion immich-33515). The idea here:
take their iOS app later, add the fork features to it, and build our own native Android app meanwhile.

What we found upstream when the prototype started, and which should be re-checked before relying on it:

- `native/` on upstream `main` held only image code (codecs, thumbhash, HDR). No sync, database or API core, and no iOS
  source.
- The announcement plans to share the core with Flutter on Android, and says upstream "may pursue native Android UI".

The prototype was scoped as look and feel only: read-only against a server, no backup, sync, offline, database or tests.

## 2. Owner decisions

Made by the owner while using it on a phone and a tablet. Treat these as requirements.

| Decision | Detail |
| --- | --- |
| Years, Months, All stay three separate views | Same contract as today's app: a year opens Months there, a month opens All there, nothing is filtered, switching keeps your place |
| Pinch in All is density only | It must not drive the Years/Months/All picker |
| Months: one per row by default, on every screen | Same card height for all months, month name always on the left |
| Years may have several columns on a tablet | |
| No blur as filler | A month with few photos must not leave a blurred area; it reads as a failed load |
| Pinch changes cards per row in Months and Years | See the open question below on direction |
| Loading should be as seamless as possible | No visible blocks, no size changes, few steps between placeholder and photo |

Open questions:

1. **Pinch direction in Months and Years.** The owner described zooming *in* as showing several cards per row. The prototype
   does the opposite, to match All: pinch together for more. Not confirmed.
2. **Headings at the dense levels of All** change from day to month to year. Proposed, not confirmed.
3. **Back** after Years, Months, All leaves the app. Proposed: step back up one view. Not confirmed.
4. **Years in tablet landscape** shows three columns. Two were mentioned as fine. Not confirmed.
5. **The days panel** that replaced the blur (section 4.5) has not been reviewed by the owner yet.

## 3. Code map

All in `prototypes/native-android/app/src/main/kotlin/de/opennoodle/gallery/proto/`. Line numbers will drift; the names won't.

| File | What it is | For the real app |
| --- | --- | --- |
| `GridLayout.kt` | Fixed-cell layout as arithmetic plus a binary search over sections | Keep the idea |
| `TimelineView.kt` | Custom `View`: scroll, fling, pinch, scrubber, selection, drawing | Keep the structure; lacks accessibility |
| `Pages.kt` | Dense levels: blocks of rows composed off-thread into one bitmap | Keep; the most important lesson |
| `Thumbs.kt` | Per-photo loader for the large levels | Rework (4.2) |
| `Overview.kt` | Years and Months in Compose, pinch density, month and day bars | Reuse the design |
| `MainActivity.kt` | Login, the three stacked views, header, pill, depth transition (`sink`) | Reuse the transition; the rest is scaffolding |
| `Viewer.kt` | Shared-element open and close, predictive back, filmstrip, video, HDR color mode | Reuse as reference |
| `Library.kt` | Whole library as parallel arrays; `inflate(200_000)` for scale | Replace with a database-backed index |
| `Api.kt`, `ThumbHash.kt` | Minimal client; thumbhash decoder port | Replace / reuse |
| `Bench.kt` | `Probe` (frame metrics, stall stacks) and `Bench` (injected gestures) | Port on day one |

Stack: AGP 8.11.2, Kotlin 2.2.20, Compose BOM 2026.03.01, minSdk 31, target 36, R8 on, AOT-compiled with
`cmd package compile -m speed` before every measurement.

## 4. What we learned

### 4.1 Never draw one GPU texture per photo in a dense grid (measured)

The first version drew each thumbnail as its own hardware bitmap. The tablet shows about 2,100 at full zoom-out. In a live
session of 16,545 frames: p90 57 ms, p99 150 ms, single hangs of 278 and 384 skipped frames, about 6,200 hardware bitmaps,
6,033 GL textures, 1.3 GB native heap with 117 MB in use.

- 506 of 513 stall samples had the main thread inside `HardwareRenderer.nSyncAndDrawFrame`. Our own `onDraw` cost 1 to 7 ms.
- GPU time was fine: p50 6 ms, p95 11 ms. The device was not too weak.
- simpleperf on the RenderThread showed time in per-thumbnail draws, sorting Skia's resource cache and releasing textures.
- **Inferred:** the 1 to 1.5 s hangs come from the garbage collector dropping thousands of bitmaps that are then freed
  together on the RenderThread. They also hit a plain day-view fling once enough bitmaps had built up.

`onDraw` timing alone looked excellent throughout, and so did the emulator. Neither showed this problem.

### 4.2 Pages (measured)

A page is a block of rows, about 512 px high, as wide as the screen. Worker threads decode at cell size straight into a
software bitmap, which is copied to a hardware bitmap and drawn as one quad. Roughly 6 textures on screen instead of 2,100.

Details that matter, all in `Pages.kt`:

- `want()` gets the visible pages each frame, then one margin page either side. Work is picked from that list, so anything
  scrolled away is dropped.
- `pick()` gives the next photo to the visible page furthest behind, so the screen fills evenly.
- Bitmaps are recycled explicitly on eviction. Budget: 8 screens of pixels.
- Decoding is limited to half the cores by a semaphore; 8 threads fetch. The main thread takes the lock only when the wanted
  list changes or a page is evicted or refreshed.
- At rest, a page is drawn on whole pixels so it is copied, not resampled.
- Selection and the photo open in the viewer are drawn over the page (`drawMarked`).

Levels 0 to 2 still use per-photo bitmaps (`Thumbs.kt`). The tablet's day view still showed one 108 ms gap in the final grid
run, so **consider pages, or explicit recycling, for every level**. That is untested.

### 4.3 Do no work nobody can see (measured)

- While content moves faster than about 5 screens per second (`pace` in `paintFrame`), nothing is requested or decoded.
  Before this, scrubbing queued loads for every position passed and used 5 to 6 cores.
- A layer fully covered by another must get alpha 0. The grid was still drawn underneath Years and Months.
- The Compose root read the top photo index, so it recomposed on almost every scroll frame. Pass it as a lambda, and limit
  the header title to about 8 changes per second, or a scrub stacks up dozens of running title animations.
- A card's twelve month bars were about 24 layout nodes. One `Canvas` replaced them. Custom accessibility actions keep the
  months reachable.

### 4.4 Loading states (reviewed on screen; "feels seamless" is for the owner to judge)

- The placeholder must have the same geometry as the result, gaps included. Ours is one pixel per photo drawn with filtering
  off, plus gap lines (`drawGaps`).
- Photos arrive in a scattered order (`Page.item`, a coprime stride) and whole pages cross-fade over 320 ms, so a screen
  dissolves in instead of filling block by block.
- Skip the thumbhash for tiny cells (90 px or less). It added a blurry step that said no more than the flat color.
- Filling a full dense screen took about 1.1 s on the phone and 1.9 s on the tablet (`screen full`; overstated, since it
  includes the margin pages). **Next idea, untested:** an on-disk cache of small decoded thumbnails.

### 4.5 Years and Months

- Years: cover with parallax, plus a bar per month; tapping a bar jumps to it.
- Months: a lead photo with the name, then a mosaic that widens with the screen. If the photos cannot fill the row, the last
  one fades into a tinted panel with a bar per day, which is tappable (`Days`).
- `highlights` picks the most colorful photo of each equal slice of the period, so a card shows the whole period. It once
  sliced by the requested count instead of the available count, so sparse months showed only their start.
- Load full previews only for tiles that are actually wide. Loading them for all mosaic tiles cost the tablet 12 fps in
  Months flings.
- Remaining jank: 4 to 6% of frames over 33 ms in fling scenes on both devices. With Android's overscroll stretch disabled,
  this fell to 0 to 4%. The benchmark flings into the list end, so the stretch effect is part of the number. We kept the effect.
- Pinching Months on the tablet is the weakest scene: 105 to 108 fps, 11 to 12% of frames over 33 ms. Not investigated.

### 4.6 Interaction

- Pinch in All keeps two layouts, each scaled so the pinched photo has the same size and position, and cross-fades them.
  A spring settles it; `slip` eases out the overshoot at either end rather than snapping.
- Pinch in Compose grids: intercept in the Initial pass, hold the card under the fingers with `requestScrollToItem`, then
  start the new layout at the size the card had and spring to 1 (`pinchable`).
- A hidden layer keeps its old scroll position. Re-enter at the anchor, or a tapped year opens the wrong place (`TrackTop`).
- Scroll position is a `Double`; at 200k items a `Float` would lose pixel precision.

## 5. Results

200,000 photos, all the way zoomed out, slower of two passes. Tablet: Redmi Pad 2 Pro (SM7635, 1600x2560). Phone: Samsung
A52 (SM7225, 1080x2400). Both at 120 Hz. "Now" is the `5-grid-final` run.

| Scene | Tablet before | Tablet now | Phone before | Phone now |
| --- | --- | --- | --- | --- |
| Scrub back and forth | 59 fps, gap 208 ms | 120 fps, 24 ms or less | 29 fps, 599 ms | 120 fps, 33 ms |
| Scrub top to bottom | 60 fps, 142 ms | 120 fps, 17 ms | 50 fps, 166 ms | 120 fps, 25 ms |
| Slow drag | 48 fps, 1,567 ms | 120 fps, 17 ms | 112 fps, 133 ms | 120 fps, 33 ms |
| Pinch out | 59 fps, 283 ms | 116 fps, 58 ms | 83 fps, 50 ms | 120 fps, 17 ms |
| Stall samples, whole run | 513 | 2 | 593 | 0 |
| Peak PSS | 1,156 MB | 787 MB | 877 MB | 587 MB |

Latest build (`6-months-density`):

| Scene | Tablet | Phone |
| --- | --- | --- |
| Fling Months | 113-114 fps, 4% over 33 ms | 115-116 fps, 4-5% |
| Pinch Months | 105-108 fps, 11-12% | 114-115 fps, 5% |
| Fling Years | 112-114 fps, 5-6% | 114 fps, 4-5% |
| Pinch Years | 110-112 fps, 4-7% | 115-116 fps, 2% |

Files in `bench/`, in order: `1` baseline, `2` pages only, `3` overview fixes, `4` overscroll-off experiment (not shipped),
`5` grid final, `6` Months and Years density. The baseline source no longer exists, only its output.

## 6. Benchmark technique

### Run it

```bash
cd prototypes/native-android
./gradlew :app:assembleRelease
python3 tools/bench.py app/build/outputs/apk/release/app-release.apk <tag> <serial> [<serial>...]
```

The script installs, AOT-compiles, launches with `--ez demo true --ez stress true --ez bench true`, samples `dumpsys meminfo`
every 5 s, waits for `done` in logcat (tag `bench`) and writes `bench/<tag>-<serial>.txt`. Pass `-` instead of an APK to
reuse the installed build. `--es only "pinch months"` runs matching scenes and skips the 200k requirement. `--ei zoom 5`
opens at a given level. `ADB` overrides the adb path.

The moved copies of the scripts were only adapted for the adb path; they have not been re-run from `tools/`.

### How it works

- **Gestures:** `Bench` builds `MotionEvent`s, one per vsync, and sends them through `Activity.dispatchTouchEvent`:
  flings, two-finger pinches and scrubs (sweep, shake, stepped). No extra permissions, unlike `adb shell input`, and it can
  do a pinch.
- **Frames:** `Window.OnFrameMetricsAvailableListener` gives each frame as ui, sync, issue (RenderThread), swap, gpu and
  wait. This split found the cause: every long hang was `issue`.
- **Gaps:** a Choreographer callback records the largest gap between frames, which is what a person sees as a hang.
- **Stalls:** a watchdog thread samples the main thread's stack whenever a 20 ms heartbeat is over 120 ms late.
- **Two passes per run:** pass 2 shows problems that only appear after memory has built up. Several hangs were pass 2 only.

### Finding the cause

1. `bench.py` for the scene and the stage that is slow.
2. The stall stacks in the output file, sorted and counted.
3. `tools/renderthread.py <serial> <wait-s> <dur-s>`: simpleperf on the RenderThread with off-CPU time. Needs
   `<profileable android:shell="true">`, already in the manifest.
4. `dumpsys gfxinfo` (GPU cache entries) and `dumpsys meminfo` (bitmap counts, native heap size against allocated).
5. One change per run. Two of our guesses were wrong or only partly right: delaying cover loads did almost nothing and was
   reverted; the overscroll test is what explained the Years and Months spikes.
6. `tools/record_loading.py <apk> <serial>` records the stepped scrub and tiles frames, to review loading states.

### Traps

- **A locked screen renders nothing** and the run still ends in `done`. Check that scene lines exist.
- **Emulator numbers mislead.** The emulator passed the design that hung real devices.
- Total frame time includes pipeline waiting; 10 to 14 ms at 120 Hz is normal. Compare `>33` and `gap`.
- Adaptive refresh can lower fps without jank. Read the gap too.
- Flings into a list end include the stretch effect.
- The Samsung reports no hardware bitmap count (`hw bitmaps peak 0` means missing, not zero).
- One run per build per device, on USB power, no thermal control. Differences of a few percent are noise.
- Injected events skip the system input pipeline, so touch latency is not measured.

### For the real app

Keep the in-app benchmark, and add Macrobenchmark with Baseline Profiles and JankStats for CI and field data (not tried here).
Proposed starting budgets on a mid-range phone and tablet, 200k photos, every grid scene, both passes: no gap over 50 ms,
under 1% of frames over 33 ms, no stall samples. The final grid run meets these on the phone except pinching in (1.8% over
33 ms in pass 1). The tablet also misses them on a day fling (gap 108 ms, 1.2%) and pinching out (gap 58 ms, 1.7%).

## 7. Limits of this evidence

- The data is the demo library, 966 photos, repeated to 200,000. Each row loads and decodes on its own, but the HTTP disk
  cache is warm after the first run. A real 200k library on a real server is untested.
- Untested: long real-finger sessions, TalkBack, rotation while in use, HDR and video beyond a look, low-memory devices,
  slow networks, offline, fold and desktop layouts.
- `TimelineView` has no accessibility support. A custom `View` needs an `ExploreByTouchHelper` or equivalent; design it in
  from the start.
- Do not copy: failed page loads are never retried, network calls are not cancelled, the demo token lives only in memory,
  `Periods.highlights` runs on the main thread, the library is loaded in full at start, and `recycle()` timing relies on
  native reference counting.

## 7a. Part 1a regressions, and what they were

A52, 200k, one change per run, raw in `bench/8-*`. "Control" is the `6-months-density` source rebuilt and run on the same phone
the same day. Only the named scenes were run, so compare these rows with each other, not with section 5. Share of frames over
33 ms, the two passes.

| Scene | Control | Part 1a | After the fix alone | Cause |
| --- | --- | --- | --- | --- |
| Pinch Months | 2.9, 4.3% | 3.8, 3.4% | none | Same share of late frames. The longest gap stayed above the control (33 to 42 ms): 50 and 33 here, 92 and 83 in the full run. Not explained |
| Album open | none | 5.2, 2.2%, gap 92, 67 | 2.7, 1.3%, gap 33, 25 | Every grid made its own six blurred tile glyphs on the GPU: 38 of the 43 ms its first frame took. Now shared. Before that, its list was made on the main thread |
| Switching | 2.0 to 3.7% | 6 to 10% | 3 to 7% | Partly composing Months or Years in the frame the switch starts (25 ms; kept composed now, 9 ms). The rest is the frame itself: both layers, header and dock take 6 ms of RenderThread and 8.5 ms of GPU at 120 Hz, so one late frame is never caught up |

The whole run (`9-part-1b-phone`, against `7-part-1a-phone`; memories, backup marks and the new sign-in came on top): album
101 to 103 fps, gap 67, 4.2 and 3.0% became 107 to 108 fps, gap 33, 2.8 and 2.0%. Switching 7.7 and 9.7% became 7.4 and 7.0%.
Pinch Months 6.1 and 6.6% became 7.1 and 4.5%. Fling Years varies most between runs: 5.1 and 3.5% in `6`, 0.0 and 3.2% in `7`,
6.1 and 8.2% now. Grid scenes stay at 118 to 120 fps. The budget of section 6 is met by the grid, not by Years, Months, switching
and album. Not measured on the tablet.

Tried for switching, no effect within the spread of about 2 points: no dock, no header, other tabs not composed, no badges, no
dock shadow, no window background, no list jump, home layer without its scale. Covers not drawn saves about 2 points.
Fading the layers without an offscreen buffer (`ModulateAlpha`) made it three times worse. One texture per tile at levels 0 to 2
was not the cause of any of the three.

For the real app: a control build from the same day belongs in every comparison; a custom `View` must not create GPU resources
in its constructor; overview layers are made while idle.

## 8. Questions the spec has to settle

1. **Core:** wait for upstream's Rust core, write Kotlin, or share with the Flutter app? Today upstream had nothing to reuse
   beyond image code.
2. **Local data:** schema, sync streams and how the timeline index is built from it. The grid needs, per photo, only an id,
   day, color, hash and a video flag, in order, with fast section starts.
3. **Fork features:** which ship first. `CLAUDE.md` (Mobile) lists contracts the Flutter app already solved: owner-scoped
   sync, server-backed people lists, space-person routing, `gallerySyncHandlers`, date-only query parameters.
4. **Compatibility:** Gallery versions mix (CLAUDE.md, rule 6); the app must send `x-gallery-app` to be treated as
   fork-aware.
5. **Backup:** not touched here at all, and upstream calls it their hardest area.
6. **Migration:** a new application id running beside the Flutter app, or an in-place replacement?
7. **The open product questions** in section 2.
