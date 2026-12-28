# HDR videos in the native Android app

Discussion #1475. The native Android app shows HDR videos as SDR, also those the phone recorded itself. This change shows them
in HDR in the viewer, as the iOS app does.

It builds on #1483, which changes the same code. HDR photos have another cause and are #1507.

## Cause

The viewer plays videos into a `TextureView`. Its picture is drawn as a part of the app's window, and Android
[turns HDR into SDR](https://developer.android.com/media/grow/hdr-playback) on the way. A `SurfaceView` has a layer of its own, which
goes to the screen as the decoder made it. The player already decodes HDR; only the view is in its way.

## Behaviour

- **Given** a phone with Android 14 or later and an HDR screen, **when** an HDR video plays in the viewer, **then** it shows in
  HDR: HLG, HDR10 and Dolby Vision, as far as the phone can decode them.
- **Given** any other video, or a screen without HDR, **then** it looks as it does today.
- **Given** a phone below Android 14, **then** nothing changes.
- **Given** any video, **then** these stay as they are:
  - it fades in over its poster on its first frame, and never shows a black picture before;
  - it gives way to its poster while it is dragged;
  - it stays in sight above its details (#1521) and can be zoomed (#1525);
  - it goes on over a turn of the phone (#1480), and after the app was left;
  - the viewer's controls and the box over a face lie on top of it.
- **Given** the phone is turned, **then** the poster shows for a moment until the video's first frame in the new window, as today.
  The poster is SDR, so an HDR video is darker for that moment.

## Which videos are HDR

| Played from                                  | HDR                                                      |
| -------------------------------------------- | -------------------------------------------------------- |
| The phone's own file                         | Yes                                                      |
| The server's original (Force original video) | Yes                                                      |
| The server's converted copy                  | Only if the server keeps HDR. By default it makes it SDR |

What is loaded does not change.

## No setting

iOS plays HDR videos in HDR without asking, and its **View Full HDR** is for photos only. Android does the same. A video is
HDR as a whole and was graded for it, and the phones' own photos apps show it so.

## Approaches

- **A. A `SurfaceView` for every video in the viewer, from Android 14 on (chosen).** One path for HDR and SDR. Android
  [recommends it](https://developer.android.com/media/media3/ui/surface) for playback anyway, for less power and steadier frames.
- **B. A `SurfaceView` on every Android version.** A `SurfaceView` lies behind the window and is seen through a hole in it. Only
  from Android 14 on can that hole be half open (`SurfaceView.clearSurfaceViewPort` of 11 to 14 compared). Before, the video would
  cut in where it fades today.
- **C. A `SurfaceView` for HDR videos only.** SDR videos would not change at all. But that a video is HDR is known only once
  its file has been opened, so its view would be swapped while it starts, and there would be two paths on the same phone.
- **D. A `TextureView` in a window whose color mode is HDR.** What #1507 does for photos. A `TextureView` still turns the video into SDR.

## Design

All in feature/viewer.

- **The view:** `VideoLayer` makes a `SurfaceView` from API 34 on, else a `TextureView`, in one small function that is given the API level.
- **Its lifetime:** the surface follows the view's attachment (`SURFACE_LIFECYCLE_FOLLOWS_ATTACHMENT`, API 34), as Media3's own
  `PlayerView` does. It is kept while the app is left, so that coming back shows no gap.
- **Its alpha:** set on the view itself, no longer on a `graphicsLayer` around it. The hole in the window follows the view's own alpha
  only: seen on the emulator, a layer at half alpha showed the video in full, and the view at half alpha showed it mixed with its poster.
  Both kinds of view are treated alike.
- **The clip:** `Clip.start` takes a `View`. `ExoClip` gives it to the player as what it is, and refuses any other kind. `detach` stays as it
  is: Media3's `clearVideoSurface` lets go of both.
- **The slideshow** shares `Clip` and keeps its `TextureView`.

The window's color mode is not touched: the video's layer says itself that it is HDR.

## Proven first

A throwaway build was tried before this was written:

- **Emulator (API 36)**, with an AV1 video in HLG: the video's layer reaches the compositor as `BT2020_ITU_HLG`. With the `TextureView`
  there is no such layer. Screenshots while it opened, turned four times, showed its details, was dragged and let go, was left and
  came back, and closed: the same order of poster and video as with the `TextureView`, and no black picture between them.
- **The same emulator, on top of #1521 and #1525:** the video is moved, made smaller and zoomed by a layer around its view, and the
  `SurfaceView` follows it. Screenshots while the details were pulled up, opened and closed, also where the video has to get smaller for
  them, and while it was zoomed by a double tap and a pinch and moved: always in its place and its shape, with no gap in it and none
  of the poster beside it.
- **A Pixel 11 with Android 17:** videos of its own camera, and three originals from the server, among them a Dolby Vision one of an
  iPhone 15 Pro, all play in HDR.

## Version pairings

Client-only. No server call, field, setting or saved state changes.

## iOS and Flutter

- **iOS:** no change. It plays into an `AVPlayerLayer`, which shows HDR.
- **Flutter:** no change. No Flutter test stands for this, so the parity ledger gains no rows.

## Tests

Each is watched failing before the change it covers.

- **JVM (Robolectric):**
  - the view is a `SurfaceView` from API 34 on and a `TextureView` below;
  - its own alpha is 0 until the first frame, then 1, and 0 while it is dragged, but not above its details or zoomed;
  - the real player goes from one `SurfaceView` to another where it is, and holds nothing of the first once detached. What is tested with
    a `TextureView` today stays.
- **Device (`androidTest`, API 36 emulator)**, with a server of the test's own and a short HLG video:
  - the video's layer is HLG in the compositor;
  - the video is really seen on the screen, over its poster, which no JVM test sees;
  - `VideoRotationOnDeviceTest` reads its picture from the `SurfaceView`.
- **By hand, on a phone with an HDR screen**, against the phone's own photos app: HDR and SDR videos, local and from the server; Dolby
  Vision; a motion photo; turning, swiping, dragging, details, zooming, leaving and coming back.
- The gate in `gallery-android/AGENTS.md`.
- **Performance results:** `feature/viewer` is covered by the gate, and its baselines were measured on the maintainer's phone and tablet. The
  check fails until they run `tools/bench.py` there.

## Not changed here

- **The slideshow, memories, the editor and videos opened from another app** keep their `TextureView` and stay SDR. Slideshow and memories fade
  and move their videos in their own ways, so each needs a look of its own.
- **The server's converted copies.** Keeping HDR there is the server's setting.
