# A motion photo is the photo again after it played (native Android app)

## Problem

In the viewer of the native Android app, a motion photo that has played stays on the last picture of its motion. It should be the
photo again. The two differ in sharpness and color, and most of all with an HDR photo, whose motion is SDR.

## Cause

Two things, both in `feature/viewer`:

- **Nobody hears the end.** At its end, `VideoLayer` notes `player.ended`, which only the controls of a video read. `motionPlaying`
  in `Viewer.kt` stays true, so the clip stays over the photo, and its button still says "Stop Motion Photo".
- **Letting go is not always heard.** The gesture block in `PhotoPage.kt` asks `motionPlaying` when the finger goes up. Compose starts
  that block at the first touch of a photo and does not renew it, so the value stays what it was then. If the first touch is the hold
  itself, it is false for good, and letting go never ends the motion. If the first touch comes while the button plays the motion, it
  is true for good, and any tap ends it.

## Behaviour

- **Given** a motion photo plays, by its button or held, **when** the motion ends, **then** the photo shows again and the button offers
  to play it. Played again, it starts from the beginning.
- **Given** it is held, **when** the finger is let go, **then** the photo shows again at once. Let go after the end, nothing changes.
- **Given** its button plays it, **when** the photo is tapped, **then** it plays on, and the bars come or go as always.
- A video that ends stays on its last picture, as before.

## Design

- `Viewer.kt` sets `motionPlaying` to false when `player.ended` turns true.
- `PhotoPage.kt` remembers within the gesture block that its finger began the motion, and ends it only then.

## iOS and Flutter

- **iOS** does this already: `ViewerController.stopMotion` at the end of the motion and when the finger is let go.
- **Flutter** ends it too (`_onPlaybackEnded` in `video_viewer.widget.dart`). There, letting go early lets it play to its end; Android
  keeps to iOS and to what its own code meant to do.

## Tests

`MotionPhotoTest` (JVM) has a test for each line under "Behaviour". Without the change, four of its six fail.

## Version pairings

Client-only: no server call, field or saved state changes.
