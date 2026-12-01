# Native iOS prototype: what we learned so far

Counterpart of the native Android prototype (`2026-12-01-native-android-prototype.md` and `2026-12-01-native-android-app-design.md`, on
branch `worktree-native-android-prototype`). Throwaway code in `prototypes/native-ios/`. Checked on simulators with scripted touches. On the owner's
iPhone 17 Pro Max and iPad Air M4 it "feels really smooth"; the iPad grid was measured.

## Why

Owner, 2026-12-01: we can have a native iOS app sooner than Immich ships theirs, and may switch to theirs one day. The Android spec
lists iOS as a non-goal; this reopens it for a prototype only.

Immich's announcement (discussion immich-33515, read partly through a summary): SwiftUI with UIKit for the timeline and animations, over
a Rust core, to be merged into their repository "relatively soon". No date, and no iOS source in our copy of their main. So: same UI
stack as theirs, and screens that do not depend on what sits under them.

## Owner decisions

| Decision | Detail |
| --- | --- |
| Approach A: iOS-native shell, our timeline | System tab bar, sheets, menus, navigation. Our own grid, Years/Months/All, scrubber, viewer, motion |
| The scrubber gets a very satisfying animation, with glass | Asked for after seeing the first build |
| Memories are the spotlight at the top of Photos | As today: a lane above the first day, scrolling with it |
| A memory opens full screen | One photo at a time, moving on by itself every few seconds or on a tap, as today's viewer works; animations may improve |
| The tab bar stays at the bottom on a tablet | So photos get the room. Photos, Albums, Spaces, Library and Search all fit there |
| Opening and closing a photo is as energetic as today's app, memories too | Today: gentle spring squeezed into 300 ms, there in 82 ms, 7.6% over. Now a real spring of 1100 / .635, there in 88 ms |
| Zooming in All must not jump around | Two grids blending, dates over photos and gaps opening were distracting. Owner likes the calmer zooming below |
| The furthest out, a gap between years and no label | A year label was hard to see and turned up in the middle of the screen |
| The scrubber is on Months and Years too | The same one; the drop shows month and year, or the year alone |
| A grid filled with photos, no day headings | Day headings are an opt-in, in the same menu as what is shown. The title is the time on screen: a day, a range of days, months or years |
| On a tablet the bar does not take the whole width | With the system's accessory row the bar stretches, and resizes between tabs that have the row and tabs that do not. So the row is a pill of ours there, the bar keeps its size and neither folds |
| Long-press selects photos | Over the iOS preview with a menu, so it stays as in today's app |

The timeline decisions from the Android report apply unchanged.

## What the system gives us

| Need | Finding |
| --- | --- |
| Folding dock | `TabView` with `tabViewBottomAccessory(isEnabled:)` (iOS 26.1) and `tabBarMinimizeBehavior(.onScrollDown)` is the dock design: grouping row above the tabs, folding into one row. The row appears only where a grid is showing and steers that grid, in albums and spaces too. On Android the dock is 463 lines |
| Folding with a custom grid | Works once the grid's scroll view is announced with `setContentScrollView(_:for:)` up the controller chain |
| iPad | The system puts the tab bar at the top. Telling only the tab view that it is compact (`horizontalSizeClass`) keeps it at the bottom, folding; pages still get the real size class. With the grouping row both stretch to full width |
| Album and space open | The system zoom transition from the card |
| Right to left, dark, landscape | Little of our own work, apart from the grid's column order and the scrubber |

## What is built

Shell, timeline (six densities, pinch, selection, drag select, scrubber, wave), Years and Months, viewer (shared-element open, pull to
close, catchable flight, zoom, filmstrip, stack strip, video, motion photo, details), selection bar with flights and undo, Library in
four looks, Spaces, Albums, People, Places on the system map, Memories, offline day, hidden panel. Search is a stand-in.
Backup, sign-in, space management, settings and cleanup are not built; they follow once their Android designs settle.

Built but not yet seen working: catching a flight, a finger interrupting the zoom transition, arcs of photos flying into a button, the
opening wave, video and motion photos, stack strip, pinching together, reduced motion, haptics.

## Structure

- The scroll view only supplies position. Content is a layer moved as a whole, in coordinates rebased every 12,000 points, because layer
  positions lose precision at 200,000 photos.
- Large levels use one reused layer per photo; dense levels use pages drawn off the main thread into an `IOSurface`.
- A pinch scales and cross-fades two whole levels, so no tile is repositioned while fingers move.
- All springs use the Android spec's numbers (`Motion.swift`), stepped by us where they must be caught mid-flight.

- Years and Months place their cards at positions worked out beforehand. `LazyVGrid` guesses the height of what it has not built: opened
  part-way down it landed in the wrong place and corrected itself one card per frame, which the owner saw as flashing, and the corrections
  were taken for scrolling and moved the shared position. Only a finger may move that position.
- The memory lane is a plain view inside the grid's scroll view; the grid's own recognizers must ignore touches on it.

## Zooming in All

Panel, "Dates and zooming": headings as before, labels when dense (the opt-in), **no headings at all** (default: the time on screen is the title, chips for
months and years). In the last two:

- The two middle dense levels are one unbroken flow without headings or half-empty rows. Months are light chips in a
  column down the leading edge, at the row where each starts (owner, after a screenshot of another app); a long press on one selects
  the month (not tested).
- The furthest level is a block per year with a gap and the year in it. The newest year has no heading, so nothing shifts on the way out.
- Dates of either kind fade out when a pinch starts and return when it settles.
- The fade never runs faster than 240 ms and waits until the incoming grid has pictures (at most 0.5 s).
  The outgoing one has an opaque background, so there is no double exposure.
- 64 px squares of photos seen lately are kept in memory (64 MB), and the next denser level is prepared while nothing moves and the
  current one is complete. Without that, a short dissolve uncovers colour blocks.
- Photos do not slide sideways (owner; the model is Apple Photos, from a recording). Before a pinch every other unbroken density is made
  to start part-way along its first row, so that the pinched photo and its neighbours sit in the same cells at both. That row never
  changes; the others fade in place, following the fingers. The first row straightens once the top of the list is at rest on screen.
  Day headings and year gaps restart their rows, so a step to or from them cannot do this.
- Both ends of the list stay pinned, so nothing snaps back after a pinch.

Left: the densest level on an iPad is about 2,000 photos, so part of the screen is still colours for around half a second. An on-disk cache
of small decoded thumbnails is the likely answer, as the Android report also suggests. Untested there too.

## Our pages against UICollectionView

iPad Air 11 (M4), 60 Hz, iOS 27.2.1, release build, 200,000 photos, filled grid. Scenes: scroll, fling, scrub at four densities, plus
zooming for ours; two passes of one run each. Raw: `prototypes/native-ios/bench/`.

| | Ours | UICollectionView |
| --- | --- | --- |
| All 26 of our scenes, and theirs outside the densest level | 60 fps, no gap over 16.7 ms | 60 fps, one gap of 17.6 ms |
| Densest level, fling | 60 fps | 57 and 52 fps, gap up to 50 ms |
| Densest level, scrub | 60 fps | 9 and 6 fps, gaps of 166 and 250 ms |
| Memory | 98 to 285 MB | 65 to 936 MB |
| Thermal state, start and end | nominal | nominal |

Read with care:

- The gaps are between display-link ticks, so they show a blocked main thread. A frame the render server drops on its own is not counted.
- The content is moved by the benchmark, so touch handling is not measured, nor are the viewer, memories, scrubber glass or Years and Months.
- The collection view version has none of our load gating and never cancels requests. Part of the gap, and most of the memory, is that and
  not the view class. They are equal outside the densest level.
- Our memory is higher on the device than on the simulator (45 to 69 MB there). `IOSurface` pages may not all be in the number.
- The Android memory budget is 600 MB phone, 800 MB tablet.
- The iPhone was not measured: the run was stopped. So there is no 120 Hz result.

Run it: `xcrun devicectl device process launch --device <id> --terminate-existing -- de.opennoodle.gallery.proto -big 1 -bench 1 -dates 2`
(the `--` matters, or the arguments are taken by `devicectl` and nothing runs), then copy `Documents/bench.txt` from the app's container.

## Not yet known

1. Anything at 120 Hz, touch latency, dropped frames in the render server, and any of it on an older iPhone.
2. Whether glass over a moving grid, and the scrubber's glass in particular, holds 120 Hz.
3. Memory pressure, a real library, long sessions. VoiceOver: labels exist for the large levels only, never tried.
4. The oldest iOS version. The prototype needs 26.1; today's app supports older ones.
5. Sync and backup. They decide how soon there can be a real app, and none of it is touched here.
