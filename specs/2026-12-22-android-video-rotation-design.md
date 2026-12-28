# A playing video goes on when the Android window is made again

Issue #1480. In the native Android app, a video playing in the viewer starts again from 0:00 when the phone turns. This
change hands the playing video over to the new window, so that it goes on from where it was and its sound does not break.

Android only. The iOS app needs no change (see "iOS and Flutter").

## Cause

1. `MainActivity` declares no `android:configChanges`, so a rotation (and a theme, language, split-screen or display-size
   change) destroys and recreates the Activity.
2. The old window is stopped first, and `VideoLayer` (feature/viewer) pauses its clip on `ON_STOP`.
3. The clip, an `ExoPlayer`, is opened in the composition and released when the composition goes.
4. The new window restores the viewer on the same photo, opens a new clip, and starts it at 0:00, playing only if autoplay
   is on. The viewer's `Player` state (playing, muted, ended) was the composition's too, so nothing of it is left.

## Behaviour

- **Given** a video plays in the viewer, **when** the window is made again, **then** the same video goes on from where it
  is, without a break in its sound, whether or not autoplay is on.
- **Given** it is paused or has ended, **when** the window is made again, **then** it stays so, at the same position.
- **Given** it is muted, **then** it stays muted. Today it comes back with sound.
- **Given** its details are open and hold it, **then** it stays held, and plays on when they close if it played before.
- **Given** it was opened from a person's page, which takes it to that person's moment and pauses it there, **then** the new
  window does not take it there a second time; resting there, it keeps the box over the face. Turned before the moments
  came, it is still taken there once they do.
- **Given** another app has the sound for a while (a call rings), **then** the new window does not ask for it back: the video
  goes on by itself once the sound is given back.
- **Given** the app is left or the screen goes off, **then** the video pauses, and plays on when the app comes back if it
  played, as today. This also holds when the window is made again while the app is away.
- **Given** the new window does not show the video (the viewer closed, the session ended, another photo is open), **then**
  the video stops and its player is released.
- **Given** the window is closed for good, or the process ends, **then** it behaves as today.

## Approaches

- **A. Hand the player over (chosen).** The player is built with the application context, so it can outlive the Activity.
  A keeper that belongs to the Activity's `ViewModel` holds it between the two windows, and the new one gives it its own
  view. The sound goes on, and nothing is loaded again. It costs a rule for every way the new window may not claim it.
- **B. Save the position and open a new player there.** Simpler, and it would also cover process death. But the sound
  stops while the new player opens the file and fills its buffer, which for a video from the server takes a moment on every
  turn, and the seek has to wait for the file to be read.
- **C. `android:configChanges` on `MainActivity`.** What the Flutter app does. It changes how the whole app handles every
  configuration change, and goes around the restoration the app and its tests are built on. It would not cover a change
  the app itself recreates the Activity for.

## Design

### The clip can change its view

`Clip` (feature/viewer `Clips.kt`):

- `start(into, listener)` prepares the player the first time only. After that it only gives the player the new view and
  listener. Today every call sets the source again, which goes back to 0:00. `VideoLayer` also called it twice for the
  first view of every video, which prepared it twice; it calls it once per view now.
- A new `detach()` takes back the view and the listener and leaves the player as it is. The player then holds nothing of
  the old window.
- What happened while nobody listened is told to the new listener: that the clip ended, or that it failed. Whether it still
  plays is read from the clip, as another app may have taken the sound meanwhile.

### The keeper

`KeptClip`, a plain class in feature/viewer, holds at most one clip, with the photo's `AssetRef`, whether it is the original
file, whether it is muted, and whether it is to play though it is paused (the app was away, or its details or a finger held
it). `MainViewModel` owns it, so it survives exactly what the
Activity's recreation does, and is released in `onCleared`. `ViewerStage` is given it by `rememberViewer`.

- **Put in:** when `VideoLayer` leaves the composition while the Activity `isChangingConfigurations`. The `ON_STOP` observer
  does not pause in that case. A clip that failed is released as today, and so is a motion photo's clip: it plays only
  while it is asked for, and the new window does not ask.
- **Taken out:** `VideoLayer` asks the keeper before it opens a clip. The photo and the file must be the same. A clip for
  anything else is released there, so two never play.
- **Released unclaimed:** when the viewer closes (`ViewerStage.close`), when the account goes (`MainViewModel`), when the
  viewer shows another photo, when the new window stops without being made again, and at the latest 5 seconds after it was
  put in. So a video never plays on unseen.

### The new window

- `VideoLayer` takes the muted, ended and playing state over into `Player`, and marks it started, so autoplay does not
  decide. A clip paused only because the app was away plays on once the window is started.
- `MomentsState` does not go to the person's moment when the clip was handed over and had been there. The box over the face
  and whether it had been there come with the clip.
- `ExoClip` passes `play` and `mute` on only where they change something. Media3 asks for the sound again each time it is told,
  also where another app has it for a while.
- `VideoLayer` is composed only once the viewer has landed, and a restored viewer flies in from 90%. While a clip for its
  photo waits, the viewer opens in place, without that flight, and the clip shows on its first frame without its fade.
- Until that first frame the poster shows for a moment while the sound goes on. Media3 plays on without a view, and
  draws a paused video's picture into a new view by itself (seen on the emulator). It does not for one that ended: that one
  shows its poster until it is played again.

## Version pairings

Client-only. No server call, field or saved state changes its shape. A server sees one video request fewer per rotation.

## iOS and Flutter

- **iOS:** no change. A rotation lays the same `ViewerController` out again (`resized`), and its `VideoSession` is closed
  only when another photo is in front or the viewer goes. Read in the code, not run on a device.
- **Flutter:** `mobile/` sets `configChanges`, so its player plays on. After this change the native app does the same. No
  Flutter test stands for this, so the parity ledger gains no rows.

## Tests

Each is watched failing before the change it covers.

- **JVM (Robolectric), feature/viewer**, with the viewer's window made again (`StateRestorationTester`) and a fake clip:
  - a playing clip is the same one after, was neither paused nor released, and plays with autoplay off;
  - a paused, an ended, a muted and a held one each stay so;
  - a video opened from a person's page is not taken to the moment again and keeps its box; turned before the moments came it
    is taken there; one swiped to is not;
  - a window that stops for good pauses, as today; one made again while the app is away plays on only when it is back;
  - an unclaimed clip is released: the viewer closed, another photo open, the new window stopped, 5 seconds passed;
  - a motion photo's clip and a failed one are released, not kept.
- **JVM, app:** `MainViewModel` releases the kept clip when it is cleared.
- **JVM, feature/viewer, the real player** on a source that needs no decoder: another view leaves it where it is, an end
  nobody heard is told to the next listener, a sound lent to another app is not asked for again, and once detached it holds
  neither the view nor the listener.
- **Device (`app/src/androidTest`)**, on an emulator, with a server of the test's own as `MemoriesOnDeviceTest` has, so
  that requests can be counted: a video with sound, the screen turned while it plays and turned back, and turned while it is
  paused. Its position moves with the clock, or stays; the new view gets a picture; the video is asked for once. Without the
  change it went from 3.1 s to 0.4 s.
- **By hand, on a phone:** the sound over a real rotation, which no test hears.
- The gate in `gallery-android/AGENTS.md`. No strings change. The flight changes only for a handed-over video, so no
  benchmark scene is added.

## Not changed here

- After process death a video starts from the beginning, as today.
- Videos in the slideshow and in memories also open their player in the composition, so they start again too. Each has its
  own timing to carry over, so they are left out.
- The viewer's bars are hidden again after a rotation, as today.
- #1474 (a viewer over a search) is separate. Until it is in, a video opened from a search can come back as another photo;
  its clip is then released.

## Found while testing, not changed here

- `MainActivity`s are not let go of after a turn, with or without a video: `SystemBarLooks` keeps every window in a
  `WeakHashMap` whose values hold their keys, and the view models hold the first activity through what they were made
  with (`ConnectModel.localNetworkAllowed`). A heap dump showed nothing of the video holding one.
- An app left while the details hold a playing video plays it under them when it comes back.
- A video that failed is opened again once the server is back, but its new player seems to get no view, as the view of the
  first is still there. Read in the code, not tried.
