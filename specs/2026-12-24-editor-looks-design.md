# Editor: one-tap looks, Auto, and everything behind them

## Summary

The web editor's Edit panel opens on ten one-tap looks and an **Auto** button. **Everything** opens the full panel on the
same edit: a histogram, all sliders, channel switches and the list of steps taken. It builds on
`2026-09-20-image-adjust-tool-design.md`; storage, rendering and the client wrapper described there are unchanged unless
this doc says so.

The aim is one editor for two kinds of people. Somebody who only taps gets a finished photo in two taps; a photographer
gets the numbers. Both move the same values, so neither has to start over in the other view.

## A look is a set of slider values

`web/src/lib/gallery/edit/looks.ts` lists the ten looks. The server never learns which look was used: it stores the
values.

- Every look can be changed by hand afterwards, because there is nothing in it that a slider cannot show.
- A look can be improved later without changing photos that already have it.
- A saved photo reopens with its values, not with the look marked as chosen. Storing the name was considered and left
  out: it would have to be cleared by every client that changes a value, and a stale name is worse than none.

A look takes the place of the other sliders and keeps **Invert**, so a scanned negative stays a positive.

**Auto** (`auto-adjust.ts`) works the same way: it reads the tones of a 200 pixel copy in the browser and sets
sliders. Its rules follow the auto adjustment of [RapidRAW](https://github.com/CyberTimon/RapidRAW), which has the same
license as Gallery (AGPL-3.0): the middle tone decides about the exposure, the range about the contrast, the share of
dark and bright pixels about shadows and highlights, and a color cast is left alone. The first version removed half of a
cast and pushed exposure and contrast to the edges of the range. Side by side on 39 photos and 10 darkened, flattened or
overexposed copies, that turned evening skies green and burnt bright ones out.

Two rules differ from RapidRAW's, because its result on the same photos was a grey sky and dark photos that stayed dark:

- White with nothing left in it stays white: only the part between 240 and 250 pulls the highlights down, and a photo
  with clipped white is not darkened.
- A dark photo is brightened by up to 60, as far as its brightest hundredth allows.

A film negative is the exception to the rule about color: its orange base becomes a blue cast, which Auto removes.

## Seven new values

`asset_image_adjust` gains `highlights`, `shadows`, `warmth`, `tint`, `vibrance`, `fade` and `vignette`
(`1801800000000-AddImageAdjustLooks`), all 0 by default. An adjustment stored before the migration renders exactly as it
did.

The first four values are CSS filter functions, which is why the browser could preview them for free. The new ones have
no CSS function:

| Step                  | Value                          | Where it runs                          |
| --------------------- | ------------------------------ | -------------------------------------- |
| `saturate()`          | saturation                     | as before                              |
| vibrance              | nearly gray colors change most | after saturation                       |
| `invert()`            | invert                         | as before                              |
| `brightness()`        | exposure                       | as before                              |
| `contrast()`          | contrast                       | as before                              |
| channel gains         | warmth, tint                   | after contrast                         |
| shadow/highlight bend | shadows, highlights            | after the gains                        |
| fade                  | lifts black, dims white        | after the bend                         |
| vignette              | darkens or lightens corners    | last, relative to the photo as cropped |

### One formula, two implementations

`Adjust` in `native/crates/native_core/src/gallery.rs` draws the saved photo; `adjustPixels` in
`web/src/lib/gallery/edit/image-adjust.ts` draws the preview. `native/crates/native_core/tests/fixtures/image_adjust.csv`
pins both: 52 cases, written by a third implementation, that both test suites read. A change to the arithmetic changes
the fixture and both sides, or a test fails.

`AdjustPreview.svelte` draws a canvas of at most 1280 pixels over the editor's own image, and only when a value needs it.
With only the four older values, the CSS filter still does the work. If the browser cannot read the photo's pixels, the
panel says that the preview is missing the newer values; saving still works.

Lifting shadows and lowering highlights reach twice as far as the opposite. With the same reach, the opposite direction
flattened the darkest or brightest tones into one; a test keeps the tones in order at every setting.

## Steps

The panel lists what was done, newest first, with undo, redo and a tap to go back. A slider drag is one step. The list
lives in the browser until the editor closes and covers looks, Auto and sliders, not crop, rotate and mirror.

Storing the steps was left out of this version. Gallery stores the result of an edit, one row per photo; a stored
history is a table of its own, with its own rules for who may read it in a Space, and it needs crop and rotate in it to
be honest.

## Histogram and channels

The histogram counts the pixels of the preview, after the adjustment: colors, brightness, or one graph per channel.
The channel switches only change what the editor shows, so that somebody can inspect one channel. They are not saved.

## Small screens

The editor's panel covered the whole photo in a phone's browser. Below 768 pixels it now takes the lower half and the
photo the upper half, for videos as well, and Save stays at the top of the panel while it scrolls.

## Older apps and servers

`PUT /assets/{id}/adjust` and its response gain the seven fields as optional.

| Pairing                      | What happens                                                                                               |
| ---------------------------- | ---------------------------------------------------------------------------------------------------------- |
| Installed apps, newer server | The photo everybody sees is the server's finished one. A value the app does not send keeps what is stored. |
| Newer client, older server   | A missing value reads as 0. The web app always comes with its own server, so this is for the apps.         |
| Stock Immich app             | Sees the finished photo, as before.                                                                        |
| Stock Immich server          | `scripts/revert-to-immich.sql` drops the table and redraws the photos, as before.                          |

A value the caller leaves out is kept rather than reset, so that an app that knows four sliders cannot take the rest of a
look away by moving one of them. A client that wants to remove everything calls `DELETE`, or sends every value as 0.

Two limits remain until the iPhone and Android editors know the new values:

- Their own preview draws the four values they know, so a photo with a look appears without the rest of it while it is
  being edited there. The saved photo has it.
- They send `DELETE` when their four values are back at 0, which removes a look as well. The server cannot tell that from
  a real reset.

`down()` cannot move the new values anywhere an older Gallery could read. It keeps the four older ones, drops the edited
files of photos that used a new one and clears their thumbhash, so the missing-thumbnails job draws them again.

## Who may do this

Nothing changes. The endpoints, their permissions and the Space editor rule are those of the Adjust tool.

## Left for later

- Crop: straightening by small angles, more grids, drawing the crop box: `2026-12-24-crop-tools-design.md`.
- Portrait blur and studio light from a photo's depth map: `2026-12-24-portrait-design.md`.
- Stickers and lenses.
- Saved presets, preset files, and applying one to many photos.
- Stored steps, including crop and rotate.
- Looks and the new sliders in the iPhone and Android apps, which also ends the two limits above.
