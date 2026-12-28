# A video and its details (native Android app)

## Problem

In the viewer of the native Android app:

1. Open a video, swipe up for its details, and swipe them down again. The sound and the bar go on, but the picture stays the still one.
   It is the same after swiping to another photo and back. Only opening the video again from the library helps.
2. While the details are open, the video's thumbnail stands above them. For a video that has played for a while that is a leap back to its
   first frame.

## Cause

`ViewerMotion.info` says how far the details are open, from 0 to 1. The panel is composed while it is above 0.

1. A panel that is swiped down closes with a spring that ran in the panel's own scope. The spring swings a little past 0. At that moment
   the panel leaves the composition, its scope is cancelled, and the spring with it: `info` stays just below 0. The video plays once `info`
   is not above 0, but was shown only when it is 0. As `info` belongs to the viewer, another player of the same viewer is hidden too. Back, a
   tap, and a swipe on the picture close the details in the viewer's scope, which is why they worked.
2. The video had one place, that of the whole photo. When the details pushed the photo up and made it smaller, the video was hidden, and
   its poster did the moving.

## Behaviour

- **Given** a video plays, **when** its details are opened, **then** it pauses, and the frame it stopped on goes up with them, and gets
  smaller if it has to.
- **Given** a video above its details, **when** they are closed in any way (their handle, their list, Back), **then** it is as large as before
  and plays on.
- **Given** a video above its details, **when** the app is left and opened again, **then** the video still waits, and plays on once the
  details are closed.
- **Given** the motion of a motion photo plays, **when** the details are opened, **then** it stays above them in the same way.
- **Given** the details of a video were swiped down, **when** one goes to another photo and back, **then** the video is seen.
- **Given** a video plays, **when** it is dragged down to close the viewer, **then** its poster takes its place, as before.

## Design

- `DetailsPanel` moves `info` in the viewer's scope, so its spring ends at 0.
- `info` no longer hides the video. A layer moves and scales it to `placed()`, where the page draws its picture. The view is laid out once and
  only scaled: a view of another size would show its frame at the old size first. The box over a face goes along in the same way.
- Until now, a video held by its details started again when the app was left and opened again. Only the sound gave it away, as its poster
  hid the picture. Now it stays held.

## Not part of this

Dragged down to close the viewer, the video still gives way to its poster at once. This was noticed and left as it is on purpose: Google
Photos does the same, while the Immich app and our native iOS app keep the frame. The poster is what flies back into the tile.

When the window is made again with the details open (the phone is turned), the new player starts under them. The open PR #1483 takes care
of that.

## iOS and Flutter

No change needed. In the native iOS app the video's layer is part of the photo's stage, and the details pause it and move it with the stage.
The Flutter app and Google Photos keep the paused frame above the details as well.

## Tests

On the JVM. `VideoDetailsTest` has a test for each line under "Behaviour", for each way to close the details, and for the place and the size
of the video above them. The one with the panel beside the video fails when the panel animates in its own scope. `ExtrasScreenTest` checks
that the box over a face goes along. Without the change eight of these ten tests fail. The other two guard what worked before: closing with
Back, and the poster while dragging down, which fails when the video no longer hides for a drag.

## Version pairings

Client-only: no server call, field or saved state changes.
