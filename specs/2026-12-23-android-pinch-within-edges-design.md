# A pinched photo stays within its edges (native Android app)

## Problem

In the viewer of the native Android app, a photo that does not fill the screen, such as a landscape photo on an upright phone, leaves the
middle of the screen when it is zoomed with two fingers beside its middle. Once they are lifted, it slides back. What one zoomed into moves
away after the fact.

The iOS and Flutter apps keep such a photo in the middle while it is zoomed, so nothing is left to correct.

## Cause

`PhotoPage.kt` zooms around the spot between the fingers without a limit. Only the movement of the fingers meets the resistance past an edge
(`ZoomBox.rubberX`/`rubberY`), not the shift that zooming around a spot brings. When the photo is let go, `settle` brings it back within its
edges. A double tap has no such slide, as `ZoomBox.doubleTap` keeps to the edges from the start.

## Behaviour

- **Given** a photo lower than the screen, **when** two fingers zoom in above or below its middle, or only one of them moves, **then** it
  stays in the middle of the height, and nothing moves when they are lifted at rest. The same goes across for a photo narrower than the
  screen.
- **Given** a photo larger than the screen, **when** it is zoomed near its edge, **then** the edge is not pulled into the screen.
- **Given** one finger pulled a photo past its edge, **when** a second one joins, **then** the photo does not leap back, and goes no further.
- One finger still pulls a zoomed photo past its edge against a resistance, and it springs back. Pinched below its size, a photo still goes
  with the fingers. Both as before.

## Design

`ZoomBox.pinchedX` and `pinchedY` zoom around the spot, move with the fingers, and then limit the place to the photo's room at the new
scale, plus what it was already past that same edge. `PhotoPage.kt` uses them while two or more fingers are down and the scale is 1 or more;
otherwise it does what it did.

The spot between the fingers therefore moves away from them for as long as the photo does not fill the screen in that direction. The
other apps do the same.

What still moves when a photo is let go, as before:

- a photo that was past its edge when the pinch began, or that a pinch took below its size and back up again in one go: it keeps that
  distance until it is let go, instead of leaping back under the fingers;
- a photo whose last finger moves on, as with any drag;
- a photo pinched beyond its largest scale, which shrinks back to it, or hardly zoomed at all (below 1.05), which goes back to its size.

## iOS and Flutter

No change needed. iOS centres the photo at each step of a zoom (`scrollViewDidZoom` in `FeatureViewer/PhotoPage.swift`). Flutter limits the
place while zooming in (`clampPosition` in `photo_view_core.dart`).

## Tests

- `ZoomTest`: the place after a step of a pinch, inside, at and past an edge.
- `PinchTest`: a photo stays in the middle of the height while it is zoomed beside its middle and once let go, also when only one finger
  moves. Both tests fail without the change. Two more guard what stays: one finger pulls past an edge, a second one does not make the photo
  leap, and it springs back; pinched below its size, the photo goes with the fingers. Each fails when its half of the condition in
  `PhotoPage.kt` is taken out.

## Version pairings

Client-only: no server call, field or saved state changes.
