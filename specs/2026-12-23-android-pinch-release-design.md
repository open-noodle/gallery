# A photo stays where a pinch left it (native Android app)

## Problem

In the viewer of the native Android app, a photo zoomed with two fingers often jumps when they are lifted: it shoots to an edge or a
corner, away from what one zoomed into. Which way it goes looks random.

## Cause

`PhotoPage.kt` measures how fast a photo was moving when it is let go, so that it can glide on. During a pinch it measures the middle
between the fingers. Two fingers never leave the screen in the same event. When the first one goes, the "middle" is the finger that is
left, half the distance between them away. To the `VelocityTracker` that leap is a very fast movement, and the photo is thrown with it.
Which finger goes first decides the direction. Fingers that rest before they are lifted hide it, because the tracker forgets.

Pulling a photo down with two fingers has the same fault: there the position leaps from one finger to the other, and a small pull can
close the viewer.

## Behaviour

- **Given** a photo zoomed with a pinch, **when** the fingers are lifted one shortly after the other, in either order, **then** it stays
  where it is. If the last finger still moves, the photo glides on with that movement only.
- **Given** one finger of a pinch is lifted and the other moves on, **when** that one is lifted too, **then** the photo glides on with
  its speed, as before.
- **Given** a photo pulled down a little with two fingers, **when** they are lifted one after the other, **then** it comes back, as it
  does with one finger.
- **Given** a photo is pulled quickly to close it or to open its details, **when** a second finger touches the screen and leaves it first,
  **then** the pull counts as it does with one finger, as before.
- **Given** a second finger has just come down on a zoomed photo, **when** the system cancels the touch, **then** the photo stays where it is.

## Design

The tracker starts afresh whenever what it follows leaps: in a pinch, when the number of fingers changes; in a pull, which follows one
finger, when that finger is another one. In a pinch, the event in which a finger comes or goes is left out as well, since the middle does not
know a finger that has just come. The speed at the end is then that of the fingers that were there last, and never includes the leap.

A quick move of two fingers no longer throws the photo, unless one of them moves on. Before, the leap decided where such a throw went.

## Not part of this

A photo that does not fill the screen's height can be carried away from the middle by a pinch, and slides back when it is let go. That is
another cause and another change.

## iOS and Flutter

No change needed. iOS zooms with a `UIScrollView`, and its pull takes one finger only (`maximumNumberOfTouches` in
`ViewerController.swift`). In Flutter, `photo_view_core.dart` throws a photo only after a gesture that did not
change its size.

## Tests

`PinchTest` (JVM) has a test for each line under "Behaviour". Five of its eight fail without the change. The other three guard what worked
before: that a moving finger still throws the photo fails when the tracker is reset at every event, and that a quick pull closes the photo
or opens its details although a second finger touched the screen fails when it is reset at every change of the number of fingers.

## Version pairings

Client-only: no server call, field or saved state changes.
