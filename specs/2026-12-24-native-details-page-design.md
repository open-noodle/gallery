# The viewer's details page scrolls with its picture (native Android and iOS apps)

Discussion #1532. In both native apps, a photo or video and its details become one page. It scrolls as one piece, and the details push the
picture out at the top. The Flutter app and Google Photos work this way.

It builds on #1542 (HDR videos on Android), which changes the same video code.

## Problem

Today the details are a sheet over the lower 56% of the window. The picture above it moves up and gets smaller, and the sheet's own list
scrolls inside it.

- A swipe first moves the sheet, then its list, and on the way back the other way round. The change from one to the other is felt, most of all
  when swiping back from the details to the picture.
- Above a landscape picture most of the room stays black, while the details never get more than 56%.
- One can't go to the next photo with the details open. The Flutter app and Google Photos can.

## Behaviour

"Picture" means a photo or a video. "Stop" is where the page rests with its details open: they begin a third of the way down the window.

### Up and down

- **Given** a picture, **when** it is swiped up, **then** the page follows the finger, and the picture keeps its size. The details rise from near
  the lower edge of the window, faster than the picture, and fade in on the way. They have caught up with it at the stop, and go along with it from
  there. Closed, they go the same way back.
- **Given** the page is let go between the picture and the stop, **then** it goes where a fast swipe was heading. After a slow one it goes
  to the stop, or back to the picture if that is very close.
- **Given** the page is at the stop, **when** it is swiped up, **then** it scrolls on freely, and the picture leaves at the top.
- **Given** the page is below the stop, **when** it is flung back, **then** it halts at the stop. The next swipe goes back to the picture.
- **Given** a swipe that brings the page back to the picture, **then** it ends there. Closing the viewer takes a new pull down.
- **Given** open details, **when** Back, the round back button or the picture is tapped, **then** the page goes back to the picture. The
  viewer stays open. (The Flutter app leaves the viewer on Back and does nothing on a tap.)
- **Given** a finger that pulls the page up from the picture, **when** the system takes the touch away, **then** the page goes back to the
  picture.
- **Given** open details, **then** the picture can't be zoomed. A zoomed picture can't be swiped to its details, as today.

### Sideways

- **Given** open details, **when** the page is swiped sideways, **then** the next picture comes with its details open, at its stop.
- **Given** a picture whose details were scrolled, **when** one swipes to a neighbour and back, **then** they are where they were left.
- **Given** the details are closed, **then** all those positions are forgotten, and details opened again start at the stop.
- **Given** the row of people is wider than the window, **when** it is swiped sideways, **then** the row scrolls. The page turns with a
  swipe that begins anywhere else, or on a row that is at its end. A swipe that brings the row to its end does not turn it.

### Videos

- **Given** a video, **when** its details open or close, **then** it moves with the page, in the same frame, on the frame it was paused on.
  It is never resized, hidden or replaced by its still picture on the way.
- **Given** open details, **then** a video is paused. It plays on once they are closed, if it played before. One that was swiped to shows its
  first frame until then. The motion of a motion photo is held in the same way.

### Around it

- **Given** the details open, **then** the viewer's bars fade out and a round back button fades in at the place of the usual one. The status
  bar is shown on a dark strip, also if it was hidden before, as the details scroll beneath it. When they close, all is as it was before.
- **Given** a wide window (a phone on its side, a tablet), **then** the page is the same, with the details over the whole width. The panel
  beside the picture is gone. Text keeps clear of a camera cutout.
- **Given** the window is turned with its details open, **then** they are open in the new one, as far into the details as before. Android also
  brings them back after it ended the app. iOS brings them back at the stop.
- **Given** open details, **when** the list of photos changes (a backup, a sync), **then** they stay where they are, and a video on its frame.
- **Given** a text field in the details is being written in, **then** it stays above the keyboard.
- **Given** reduced motion, **then** buttons and Back move the page at once. It still follows a finger, and the details only fade in, right below
  the picture.
- **Given** a screen reader, **then** opening the details moves its focus to them, and closing them moves it back to the picture.

The small vibration that marks when a pull is far enough goes. That point is now so close to the picture that nearly every swipe would set it
off. The Flutter app has none.

## Where the page stops

In dp or pt. `H` is the window's height, `P` the picture's height as it fits the window. All values are the Flutter app's
(`asset_page.widget.dart`, `scroll_extensions.dart`).

| Name              | Value                                          |
| ----------------- | ---------------------------------------------- |
| Details begin at  | `B = (H + P) / 2 - 24`, measured on the page   |
| Stop              | `S = B - H / 3`                                |
| Details, at least | `H - (B - S)` high, so that `S` can be reached |
| Fast swipe        | more than 700 per second                       |
| "Very close"      | less than 30 from the picture                  |

The details cover the picture's lowest 24, so that no black shows in their round corners.

On their way in they are lower than that, as in Apple's Photos. `w` is how much of the way to the stop the page has gone, from 0 to 1:

| Name             | Value                                                                    |
| ---------------- | ------------------------------------------------------------------------ |
| Below the edge   | `(H - 60 - B) * (1 - w)²`, at least 0: at first 60 of them are in sight  |
| Faded in         | smoothly from 0 to 1 over the first three quarters of the way            |

At first they came up attached to the picture and faded in over the first 24. After the button that looked as if they popped up.

In a very low window (a small split screen) `S` can come out near 0. It is at least 60, so that open and closed stay apart.

What this means at the stop, on a phone of 412 × 915 dp:

| Picture       | Seen above the details                             |
| ------------- | -------------------------------------------------- |
| 16:9          | all of it, below about 100 dp of black             |
| 4:3           | all of it, below about 20 dp of black              |
| 3:4 portrait  | its lower 56%, without the strip the details cover |
| 9:16 portrait | its lower 42%, likewise                            |

These are starting values. They are settled on a phone before the iOS part is written.

On iOS they replace `Approved.Viewer.panel` (0.56), `detailsAt` (0.35) and `detailsSpeed` (600), which `PinnedTests` holds as approved on a
device, and `ViewerShape.detailsOver` (0.45). The PR says so.

## Approaches

- **A. A real scroller for every page (chosen).** The platform's own vertical scroller, with empty room for the picture above the details. The
  picture is drawn where the scroll position says. One number places everything, so nothing can drift apart, and flings, the keyboard and
  screen readers are the system's. The swipe that opens the details begins on the picture, among its own gestures, and has to be handed to
  the scroller by our code. The Flutter app does that too.
- **B. Keep the sheet and tie the picture to it.** The smallest change. But a fling still passes from the sheet to its list and back, which is
  the problem.
- **C. A position of our own, animated by our own code.** Full control over the feel. But flings, scrolling to a text field and screen reader
  support would have to be built twice. It is the way out if A can't be made to feel right on Android, and is decided before iOS is begun.

## Design

### The rules, shared

Where the details begin, where the stop is and where a page let go comes to rest are pure functions, in `core:model` on Android and
`CoreModel` on iOS. Both replay the same cases from a new `fixtures/details_page/details_page.json`, so the numbers can't differ between
the apps.

### Android (`feature/viewer`)

- **`Details.kt`:** `DetailsPanel` becomes the page's scroller, a `verticalScroll` over the whole page: room for the picture, then the details
  as they are today. Its fling asks the rules where to stop. It is there only while the details are open or on their way.
- **`PhotoPage.kt`:** `placed()` loses the shrinking and the place beside the details, and subtracts the scroll position. The video and the box
  over a face follow `placed()` already. A swipe up on the picture moves the scroller, and letting go ends in the same fling. Once the
  page rests, the scroller has the touches itself.
- **`Viewer.kt`:** keeps one fact for all pages, whether the details are open, and the positions of pages that were scrolled, as a distance from
  their stop. Both are saved with the window, and found again in the next one for whichever photo was opened. `ViewerMotion.info` stays as
  "how far open", 0 to 1, now read from the page in front, so the bars, Back and the pausing of videos work as before. Pages can be swiped
  while the details are open. The neighbours get their details once the page rests, not during the swipe.
- **`VideoLayer.kt`:** no change expected beyond what follows from `placed()`.
- **The round back button and the dark strip** are new and in a file of their own.
- **The small map** is drawn as soon as the details are made, also those of the neighbours. That makes three for every opening, and each was drawn by
  a `MapSnapshotter` of its own. Garbage, those are taken down on the main thread, which waits for the thread of each: on a Pixel 11 that held up
  16 of 50 swipes for up to 74 ms, and 8 of 49 before this change, with one map for each opening. Now one draws them all (`ui:map`, `SmallMaps`),
  and none of 50 had such a pause.
  One whose tiles don't come has three seconds if others wait, and is tried again after them.
  MapLibre answers with whatever frame is finished next, which may be one more of the map before. What may be that one is drawn again
  (`SureDrawer`).
  Making the map wait until the page rests was tried and taken back: a map that comes late catches the eye.

### iOS (`FeatureViewer`)

- **`DetailsMotion`** (new, without UIKit) holds how far the page in front is scrolled, whether the details are open, and where the other pages were
  left. It moves by a finger, by the viewer's spring to one of the stops, or runs out like a list when a finger threw it past them from the picture.
- **`PageDetails`** (new) is the details of one page: the `List` of today over the whole page, with room above it through which the picture is seen,
  and the ground of the details as a view beneath it. `PhotoPage` holds it and moves its picture. Picture, video, ground and list are placed by the
  same number in the same step.
- **Where it stops:** SwiftUI ignores a `ScrollTargetBehavior` on a `List` (tried on iOS 26.5). So the viewer listens to the list's own pan. Where a page is
  let go that may not rest there, the list's own movement ends and the viewer's spring takes over. A position set from outside holds, also while
  rows are added.
- **Laid out anew,** for another window or with other room around its rows, the list moves by itself for a moment. That is not taken for scrolling,
  and it is put back. On iOS 26.5 it does so as an animation, which is ended. With other rows it moves too, but sets itself right in the same moment,
  so there it is left alone. While the device turns the rows fade out: they are in their new places at once, and what lies beneath them is not.
- **A row that scrolls sideways,** such as that of the people, has the finger while it can go on that way. At its end the pager's pan comes first
  (`PagerScroll`).
- **The keyboard:** the list has the whole page, so it can't make room by itself. The page moves the line that is written in above the keyboard, with the
  same number as everything else, also when the device is turned or the text grows. Where the keyboard is, its layout guide says. What is being
  written is a draft (`PhotoEdits`), which the viewer sends when the details go, as the field may be gone before it hears that it lost the focus.
- **`ViewerController`:** the pan that opens the details stays, and moves the page 1:1. The single panel over all pages, its place at the side and the
  shrinking of the pager go. A few lists are kept to be used again, as the one panel was: a new one for each opening would make its first frame late.
- **One photo's state, now for several:** the people, albums, text and video moments in the details were kept for one photo. They are kept for the last
  five, or they would come in late after each swipe sideways. They go when the viewer closes.
- There is no small map in the details on iOS.

## Left as it is

- On Android, a video swiped sideways shows its still picture as soon as the swipe begins, and starts anew when it is come back to. That is so
  with closed details as well.
- What the details show, and how it is loaded.
- A photo of the phone whose upload ends while its details are open becomes another entry of the list. Its details stay open, but at the stop.

## Tests

Each is seen failing first.

- **Rules:** the shared fixture, in both apps: all picture shapes above, a wide and a very low window, slow and fast releases on either side of
  the stop.
- **Android, JVM:** each behaviour above, for a photo and for a video. `VideoDetailsTest` and `VideoTurnTest` expect the 56% and the panel at
  the side, and are changed to the new places.
- **Android, emulator:** while the page is dragged, flung and closed, screenshots compare the video's lower edge with the details' upper edge.
  This is for the `SurfaceView` of Android 14 and later. The `TextureView` of older versions is drawn by the window together with the details,
  so it can't lag behind them. It uses an 8-bit clip: the emulator draws part of the HDR one wrong.
- **Android, phone:** the feel, an HDR video beside an SDR one, and the time of the first frames of a swipe up compared with today's version,
  since the details are built then.
- **iOS:** the rules, `DetailsMotion` and the viewer's state run in the PR's checks. The screen tests need a simulator and don't run there:
  `Bench/Tests/ViewerTests.swift`, where those about the 56%, the tick and the panel at the side are changed, and `Bench/Drive/DetailsPageTests.swift`, which has a
  real finger.

No one has tried the iOS part on a device when the PR is opened. The PR says so and asks for it.

## Order

1. Android, tried on a phone and settled.
2. iOS, with the settled numbers.
3. One draft PR for both, which depends on #1542, with videos of before and after for each app.

## Version pairings

Client-only: no server call, field or stored data changes.
