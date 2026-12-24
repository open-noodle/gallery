# The size of a picture above its details (native Android app)

## Problem

With the details open, a landscape photo or video is tiny. It is 44% as wide as the screen, with black all around, though it would fit
above the details at its full width.

## Cause

Above the details 44% of the window's height is left, and every picture was made that much smaller, as if each was as high as the window.
Beside the details, in a wide window, it was the same with the width.

## Behaviour

- **Given** a picture that fits above its details as it is, **when** they open, **then** it goes up and keeps its size.
- **Given** a picture too high for that, **then** it gets as small as it has to. One as high as the window is as large as before.
- **Given** a wide window, **then** the same goes for the width beside the details.
- **Given** details half open, **then** the picture is on its way from one size to the other, along with them.

## Design

`placed()` in `PhotoPage.kt` compares the room with the picture as it fits the window, not with the window. The native iOS app does it this
way already (`applyInfo` in `ViewerController.swift`). The video and the box over a face follow `placed()`, see
`2026-12-23-android-video-details-design.md`.

The details are as high as before, 56% of the window. A picture that fills the room above them begins at the top of the window, below the
status bar, as one as high as the window already did.

## Left as it is

A picture can be zoomed above its open details, and how far it moves then goes by the whole window. Now that it is larger there, more of it
is behind the details: a 4:3 photo zoomed by a double tap shows less than half of its height.

## iOS

No change needed, see above.

## Tests

On the JVM: `VideoDetailsTest` measures where a video is above and beside its details, when it fits and when it does not. The four
tests fail without the change. `ExtrasScreenTest` checks that the box over a face gets smaller with the video.

## Version pairings

Client-only: no server call, field or saved state changes.
