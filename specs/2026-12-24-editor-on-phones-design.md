# Looks, Auto and the crop tools on iPhone and Android

The web editor's looks, Auto, seven newer sliders and crop tools (`2026-12-24-editor-looks-design.md`,
`2026-12-24-crop-tools-design.md`), in both native apps. The server does not change.

## What was wrong before

The apps' editors knew four values of an adjustment. A photo with a look opened without it, and putting the four sliders
back to zero sent `DELETE`, which took the look and the straightening away as well.

## One arithmetic, three languages

A preview that differs from the saved photo is worse than none, so the apps draw with the server's arithmetic and not
with a platform filter. `web/src/lib/gallery/edit/export-editor-fixture.ts` writes
`gallery-android/fixtures/editor/editor.json` from the web's functions, which `web/src/lib/gallery/edit` already holds
to the server's, and the Swift and Kotlin ports replay it: colours, looks at several strengths, Auto, straightening and its
zoom, finding a horizon, guide lines, and drawing a box. The web's own spec fails when the file is out of date.

Auto keeps its credit to RapidRAW (AGPL-3.0) in both ports.

## The screens

- **Looks, Adjust, Crop**, opening on Looks, on both. Looks come first because one tap is the easy way in; the sliders stand
  beside them because they show what a look or Auto did.
- Against a server without looks: Crop and Adjust, as before.
- iPhone: the panel takes at most half of the screen, so that the crop tools fit without scrolling.
- Undo and redo cover everything the editor changes, on both; see History below.
- The guide lines chosen are remembered on the device, with the app's other settings.

## What the server knows decides what is shown

`GET /assets/{id}/adjust` answers with every value the server knows. The apps read which ones are there and:

| The answer has                | The app                                                                              |
| ----------------------------- | ------------------------------------------------------------------------------------ |
| Only the four older values    | Offers those four, and sends only those                                              |
| Also the seven newer ones     | Offers looks, Auto and all sliders                                                   |
| Also `straighten`             | Offers Straighten and Auto-straighten                                                |
| Values this app does not know | Leaves them out of what it sends, and the server keeps them; only Reset removes them |

A slider at zero is sent as zero. `DELETE` is sent for Reset, or when an older server is left with nothing. If Reset is
followed by new values on a server that holds something the app does not know, the app removes first and then saves, so that
Reset means the photo as it was taken.

Drawing a box and guide lines need nothing from the server and are always there. The Portrait tab is described in
`2026-12-24-portrait-design.md`.

## History

Both apps list every step since the editor opened, newest first, and go to the one that is tapped. The web's list covers looks and
sliders; the apps' editors keep the whole draft at each step, so theirs also has crops, turns, trims, portraits and drawings.

- **A step is what one finger did**: a drag counts once, when it is let go. A text counts once, when it is no longer being typed.
- **Its name is worked out from the two drafts beside it** (`EditStep`) and not stored, so undo, redo and a history kept over a
  process death need nothing new. `gallery-android/fixtures/edit_steps/edit_steps.json` holds both apps to the same names.
- **Fifty steps are kept**, and always the photo as it was opened, which is the last entry of the list.
- A new change takes the place of the steps that were undone, as with any undo.
- Nothing of it is saved: closing the editor clears it, as on the web. Android keeps it when the system ends the app in the background.

On iPhone, undo, redo and History stand in the bar at the top. On Android the bar has no room for a third button at 360 dp or in
large text, so History is a row under each tool, beside Reset.

In a collage, which has no such list, Markup keeps an undo and redo of its own.

## Histogram and color switches

As on the web (`2026-12-24-editor-looks-design.md`): colors, brightness, or one graph per color, counted from a small copy of the
photo in its new colors, by the web's counting (`tones` in `editor.json`). It stays in sight while the sliders scroll; where there is
no room for that, such as a phone on its side or very large text, it scrolls with them.

A color that is switched off is missing only on the photo in the editor, and only while the switches are on the screen, so that no
photo seems to have lost a color. It is never saved, and drawings keep theirs.

## Left for later

- Holding the photo to compare it with the original.
