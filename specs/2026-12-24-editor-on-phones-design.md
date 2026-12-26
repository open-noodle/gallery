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
- Android keeps its undo and redo, which now cover looks, Auto and straightening. The iPhone editor has neither, as before.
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

## Left for later

- The histogram, the color switches and the History list.
- Holding the photo to compare it with the original.
