# The open photo stays on the screen when the phone turns (native Android app)

## Problem

Turning the phone with a photo open makes the photo flicker: the screen fades from the app's plain background, white or black by the
theme, then the small, blurry picture shows, and then the photo fades in over it. It lasts about half a second on an emulator. It is
most visible with an HDR photo (#1475), whose small picture is SDR: the bright parts go dark and come back.

## Cause

Android makes the Activity again when the phone turns, and nothing of the picture on the screen gets to the new window:

- **The whole app fades in again.** `Arrival` in `AppContent.kt` is for the sign-in form giving way to the app. It runs in every new
  window, so also after a turn.
- **The viewer waits for its list.** Until the list is read from the database, the viewer has no page to draw.
- **The page starts from nothing.** It loads the small picture first, then the preview, and fades that in. If the original is wanted
  (by the setting, or after a zoom), it comes last. It is kept nowhere, so it is downloaded again with every turn.

## Behaviour

- **Given** a photo is open, **when** the phone is turned, **then** the photo is there from the first frame of the new window, in the
  sharpness it had, and nothing fades in.
- **Given** it is turned again, also before everything is loaded, **then** the same holds.
- **Given** the original is shown, **when** the phone is turned or the photo is zoomed out again, **then** the original stays: no
  preview takes its place, and it is not downloaded again. With servers before v6, only the original of a photo is HDR.
- **Given** the new window is larger, **then** the photo is there from the first frame too, and gets as sharp as the larger window needs.
- **Given** the user swiped to another photo before, **then** it is that photo's picture.
- **Given** the app is opened, or somebody signs in, **then** the app fades in as before.

Android's own turning animation stays as it is.

## Design

- **`Arrival`** saves that it has run (`rememberSaveable`) and starts from fully visible in a window that is made again.
- **`KeptPicture`** holds at most one bitmap, with the row and the color of its photo. `MainViewModel` owns it, as it outlives the
  window. It keeps no view, context or composable.
- **The old window** gives the bitmap of the open photo to it when it goes, but only if the window is made again (`isMadeAgain`, from
  the change for videos, #1483). A window that goes for good keeps nothing.
- **The new window** takes it if it is of the photo it opens on, and lets go of it if not. The viewer then starts open instead of
  fading in, and draws the picture where the page will have it, until the list is read. The page starts with it.
- **What the picture is** goes with it (`PictureMade`: preview or original, the pixels it was made for, and the version of the photo's
  content). The page never loads one that is less sharp than what it shows, also without a turn, so zooming out keeps the original until
  the page goes. The same again it skips only for a given picture: otherwise it reads it anew when the connection comes or goes, as
  before. Newer content, and an offline stand-in of another size, are always loaded. So is a picture made for a smaller window than the
  one it is in now (a foldable that opens, a split screen that ends, another display size): it stands in until the larger one is there.
- **HDR** (`specs/2026-12-22-android-view-full-hdr-design.md`): a page that loads nothing, as it has it all, says that its picture is
  known, or the window would not follow it from HDR to SDR and back.
- **One owner at a time:** who puts a bitmap in does not touch it again, and who takes it out recycles it, when a
  sharper one has come or when its page goes. Before the list is read there is no page: the viewer itself hands the picture on if the
  window is made again by then. Closing the viewer lets go of one that nobody took.

## Not chosen

- **`configChanges`**, so that the window stays: every screen would have to handle the change by itself. #1481 and #1483 decided
  against it for the same reason.
- **A cache of decoded pictures:** it would hold more memory all the time, for something that happens at a turn.

## Tests

- `PhotoTurnTest` (JVM): the picture is there before the list is read and survives repeated turns, also ones before the list is read; an
  original is neither loaded again nor given up for a preview, also after a zoom; a larger window loads for its size, a smaller one
  nothing; what is missing, stood in for or edited is loaded; the picture is recycled with its page; a swipe, another photo, and a
  window that goes for good.
- `HdrWindowTest` (JVM): after a turn, the window's color mode follows a photo whose picture was kept like any other.
- `ArrivalTest` (JVM): the app fades in once, and is there in every frame of a window that is made again.

## Version pairings

Client-only: no server call, field or setting changes.
