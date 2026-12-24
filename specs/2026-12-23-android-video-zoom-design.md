# Zooming into a video (native Android app)

## Problem

In the viewer of the native Android app a photo zooms with two fingers or a double tap, and a video does not. Two fingers on a video drag
it down instead, and may close the viewer. The Flutter app and the native iOS app zoom videos.

## Cause

`PhotoPage.kt` leaves videos out of the pinch and the double tap. The video could not have followed them: it had one place, and was hidden
while its page was zoomed. Since `2026-12-23-android-video-details-design.md` it is drawn where its picture is.

## Behaviour

- **Given** a video, **when** two fingers move apart on it, **then** it gets larger under them, up to the same 12 times as a photo, and
  plays on, or stays paused if it was.
- **Given** a video, **when** it is tapped twice, **then** it zooms in as far as a photo does. Tapped twice again, it is as before.
- **Given** a zoomed video, **when** one finger moves, **then** the video moves with it. The page does not turn and the viewer stays open.
- **Given** a zoomed video, **then** the bars and the video's controls are away, as over a zoomed photo.
- **Given** a video pinched smaller than the screen, **when** it is let go, **then** it springs back.
- **Given** a zoomed motion photo, **when** it is held, **then** its motion plays as large as the photo. Before, only its sound was there.
- **Given** the box over a face, **when** the video is zoomed, **then** the box stays over the face.

## Design

The two exceptions for videos in `PhotoPage.kt` go, and so does the rule that a video is hidden while its page is zoomed. The gestures,
their limits and the way back are those of a photo. The layer that moves and scales the video follows `placed()`, as above its details.

A zoomed video has no more detail than its file. The server's playback file is what plays, or the original if the setting asks for it.

## iOS and Flutter

No change needed. In Flutter a video is in a `PhotoView` like a photo (`asset_page.widget.dart`), in the native iOS app it is in the zooming
stage. In both it zooms like a photo, by a double tap too: up to 5 times on iOS, and further than here in Flutter, whose limit goes by the
video's pixels.

## Left as it is

As over a photo, and to be changed for both together, if at all:

- The first Back on a zoomed picture leaves it zoomed and shows the bars again, the next one closes the viewer. The Immich app, the Flutter
  app and Google Photos close the viewer at once.
- A double tap or two fingers on the picture above its open details zoom it there.

Without `2026-12-22-android-motion-photo-end-design.md` (#1506) the motion of a motion photo stays on its last frame after a finger held it.
Zooming hid that frame, and now it grows with the photo. With #1506 the photo is back when the motion ends.

## Tests

On the JVM: `VideoZoomTest` for two fingers, a double tap and back, one finger on a zoomed video, a video pinched smaller, a paused
video and its controls, and a motion photo, and `ExtrasScreenTest` for the box over a face. All seven fail without the change.

## Version pairings

Client-only: no server call, field or saved state changes.
