# Native iOS prototype: what we learned so far

Counterpart of the native Android prototype (`2026-12-01-native-android-prototype.md` and `2026-12-01-native-android-app-design.md`, on
branch `worktree-native-android-prototype`). Throwaway code in `prototypes/native-ios/`. Everything here was seen on simulators only,
driven by scripted touches. **Nothing has run on a device**, so nothing here says how fast or how good it feels.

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

The timeline decisions from the Android report apply unchanged.

## What the system gives us

| Need | Finding |
| --- | --- |
| Folding dock | `TabView` with `tabViewBottomAccessory(isEnabled:)` (iOS 26.1) and `tabBarMinimizeBehavior(.onScrollDown)` is the dock design: grouping row above the tabs, folding into one row. The row appears only where a grid is showing and steers that grid, in albums and spaces too. On Android the dock is 463 lines |
| Folding with a custom grid | Works once the grid's scroll view is announced with `setContentScrollView(_:for:)` up the controller chain |
| iPad | The tab bar moves to the top by itself. The accessory stays at the bottom at full width, which looks wide |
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

## Our pages against UICollectionView

Simulator, M5 Max, 200,000 photos, 60 Hz, scripted positions. Scenes: scroll, fling, scrub at four densities, two passes.

| | Ours | UICollectionView |
| --- | --- | --- |
| All scenes except the densest level | 60 fps, no gap over 17 ms | 60 fps, one gap of 25 ms |
| Densest level, scrub | 60 fps | 33 to 34 fps, 49 to 51% of frames over 33 ms |
| Memory | 45 to 69 MB | up to 1,158 MB |

Read with care: the collection view version has none of our load gating and never cancels requests, so part of the gap, and most of the
memory, is that and not the view class. `IOSurface` memory may not be in our number. The two are equal at the large levels.

## Not yet known

1. Frame rate, memory, touch latency and feel on a device, and on an older iPhone. The two devices at hand are fast.
2. Whether glass over a moving grid, and the scrubber's glass in particular, holds 120 Hz.
3. Memory pressure, a real library, long sessions. VoiceOver: labels exist for the large levels only, never tried.
4. Long-press selects, as in our app today. iOS habit is a preview with a menu.
5. The oldest iOS version. The prototype needs 26.1; today's app supports older ones.
6. Sync and backup. They decide how soon there can be a real app, and none of it is touched here.
