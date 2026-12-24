# View Full HDR in the native Android app

Discussion #1475. The iOS app can show HDR photos at their full brightness (**View Full HDR**, off by default). The native
Android app always shows them as SDR. This change adds the same setting to Android.

Photos only. HDR videos have another cause and get a change of their own (see "Not changed here").

## Cause

An Ultra HDR photo is an SDR picture with a gain map, which says how much brighter each part may be. From Android 14 on, the
system decodes the gain map into the `Bitmap` (`hasGainmap()`), and shows it only in a window whose color mode is
`COLOR_MODE_HDR`. The app never sets that mode.

## Behaviour

"HDR photo" means that the picture on screen has a gain map.

- **Given** View Full HDR is off (the default), **then** every photo looks as it does today.
- **Given** it is on, **when** an HDR photo is open and at rest in the viewer, **then** it shows at its full brightness, also
  while it is zoomed or its details are open.
- **Given** an HDR photo is shown so, **when** the user swipes, **then** nothing changes until the next photo has settled and
  its preview has come or failed. Then the window follows that photo. Two HDR photos in a row do not flicker.
- **Given** an HDR photo is shown so, **when** the viewer begins to close, a video settles, or the slideshow starts, **then** the
  window is as before.
- **Given** a drag down, **then** it stays HDR until the viewer begins to close, so that one let go again does not flicker.
- **Given** the window is made again (the phone turned), **then** the screen stays bright: the old window is HDR to its end, and the
  new one from its first frame.
- **Given** a phone below Android 14, or a screen without HDR, **then** the setting is not listed and nothing changes.

## Where HDR pictures come from

The setting does not change what is loaded, as on iOS.

| Picture                                                      | Has a gain map                                                                                |
| ------------------------------------------------------------ | --------------------------------------------------------------------------------------------- |
| The phone's own file                                         | Yes. Used first, unless Prefer remote is on or the photo was edited on the server             |
| The server's original                                        | Yes. Loaded when zoomed beyond the preview, or with Load original image                       |
| The server's JPEG preview, from immich-33757 on (Gallery v6) | Yes, and Android 15 or later reads it (see below). Previews made before have to be made again |
| The server's preview before that                             | No                                                                                            |
| The small picture shown first                                | Not relied on                                                                                 |

A v6 preview describes its gain map only as ISO 21496-1 has it, without the older XMP. Android 14 finds a gain map through the XMP
alone, and Android 15 reads both (seen in the source of the Skia each of them ships; no Android 14 device was tried). On Android 14
such a preview is therefore SDR, and the photo turns HDR once its original is loaded. The phone's own files are not concerned, as
long as its camera writes the XMP.

Asking for the original whenever the setting is on was considered and left out. The app cannot know that a photo is HDR before
it has the file, so every photo would cost its original, and with v6 there is no need.

## Approaches

- **A. The window is HDR while an HDR photo is open (chosen).** It is what Android's guide advises, and it leaves drawing,
  zooming and flights as they are.
- **B. HDR for the whole app, in the manifest.** The least code. Android advises against it, as it costs the device resources on
  every screen.
- **C. HDR photos in a view of their own above the page.** It keeps the window SDR, but zoom, swipes, the flight and the text
  overlay are all drawn on the page's canvas and would have to be built a second time.

## Design

- **Setting:** `ViewerSettings.hdr: Boolean = false` (core/api `AppSettings.kt`), named as on iOS. Settings stored before it read
  as off.
- **Row:** `ViewerSettingsScreen` gets `showsHdr`, as it has `hasDataSaver`, and lists the switch below **Load original image**
  with the existing strings `viewer_hdr` and `viewer_hdr_description`. The app passes true from API 34 on where
  `Configuration.isScreenHdr` is true.
- **What the page knows:** `PictureNote`, which already tells the viewer about the open photo's picture, also says whether its
  preview has come or failed, and whether the picture has a gain map. Only the settled page writes it. A video counts as having
  none: with v6, its poster may have one.
- **The rule:** a pure function in `Rules.kt` that takes those facts, the setting, whether the viewer has landed or is closing,
  and whether the slideshow plays. It answers HDR, not HDR, or "leave it".
- **The window:** a composable beside `SystemBars` sets `window.colorMode` when the answer changes, and sets
  `COLOR_MODE_DEFAULT` when the viewer goes. It does nothing below API 34.
- **Over a turn:** the Activity is made again. The old window is not given back, and its mode is saved with the viewer's state, so
  that the new window has it before its first frame. While the viewer opens, the rule says "leave it". The photo itself opens as
  after every turn, with its small picture first, which has no gain map: its highlights come back with the preview. That is so for
  every photo and not only for HDR ones, so a change of its own keeps the picture over a turn.
- **Decoding and drawing:** unchanged. `ImageDecoder` keeps the gain map while it scales and crops, and the page draws the bitmap
  on a hardware canvas, which applies it.

## Proven first

Nothing of the above was built before these two were seen, with throwaway code:

- **Decoding**, on an API 36 emulator: four HDR photos of `immich-app/test-assets` (from a Pixel 6 Pro and a Pixel 8a, one with both
  XMP and ISO 21496-1 metadata, one with ISO 21496-1 alone) went through `AndroidDecode` at full size, scaled to 1080 and cut to a
  square of 200. All kept their gain map. So did the previews that a v6.0.0-rc.1 server made of the four.
- **Drawing**, on a Pixel 11 with Android 17, with photos of its own camera in a build whose window was always HDR: as bright as in
  Google Photos, getting bright and dark again smoothly, and staying bright while zoomed and moved. `Display.getHdrSdrRatio()` was
  5.0 with an HDR photo open and 1.0 outside the viewer.

## The default

Off, as on iOS, whose code gives the reason: the highlights "went far brighter than the rest of the screen". Both apps should
agree, so this change does not decide otherwise.

It is worth another look by the maintainer, and the PR asks for it. Phones take HDR photos by default, their own photos apps show
them so, and somebody who does not know the setting will take the app for one that cannot. Off is a careful start for something
new; on could follow in both apps once it has been used for a while. From Android 15 on, `Window.setDesiredHdrHeadroom` could
also limit how much brighter the highlights get, which may answer the reason for off.

## Version pairings

Client-only. No server call or field changes. The stored settings gain one field with a default.

## iOS and Flutter

- **iOS:** no change, it has the setting.
- **Flutter:** has none, so the parity ledger gains no rows.

## Tests

Each is watched failing before the change it covers.

- **JVM:**
  - the rule, for every line under "Behaviour";
  - the setting is off by default and for settings stored before it, and is kept when changed;
  - the row is there with `showsHdr` and not without, and changes the setting;
  - the window's color mode follows the rule, and is the default after the viewer has gone.
- **Device (`androidTest`, API 36 emulator):**
  - `AndroidDecode` keeps the gain map at full size, scaled, and cut to a square, with its bright side where it was. An SDR
    picture has none;
  - the window of the real app is HDR on an HDR photo, also after the phone is turned, and not on an SDR one, after closing, or
    with the setting off.

  Android's own encoder makes the pictures in the test, so no samples are added to the repository.

- **By hand, on a phone with an HDR screen**, as an emulator and a screenshot show SDR: brightness against the phone's own
  photos app; swiping between HDR and SDR photos; zoom, details, closing and turning; a motion photo; an original from the
  server; a preview from a v6 server. `Display.getHdrSdrRatio()` is noted as a number beside what is seen.
- The gate in `gallery-android/AGENTS.md`.
- **Performance results:** `feature/viewer` is covered by the gate, and its baselines were measured on the maintainer's phone
  and tablet. The check fails until they run `tools/bench.py` there.

## Docs

`docs/docs/features/native-apps/settings.mdx`: the setting is on both platforms, on Android from 14 on and with an HDR screen.

## Not changed here

- **HDR videos.** They are drawn into a `TextureView`, which Android turns into SDR. A `SurfaceView` shows HDR, and as on iOS
  this needs no setting. It changes the code of #1483, so it follows that one.
- **The slideshow and memories** stay SDR. On iOS too, only the viewer's photo asks for full HDR.
- **HDR pictures without a gain map**, such as some AVIFs, look as they do today.
- **Spatial scenes** are drawn by a shader of their own and are not looked at here.
