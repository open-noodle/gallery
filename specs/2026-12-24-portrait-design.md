# Portrait: blur and light from a depth map

## Summary

The web editor gains a **Portrait** tab: a lens blur, a slider that darkens or lightens what is behind the subject, and
six lights (Natural, Studio, Contour, Stage, Stage mono, High-key). A tap on the photo chooses what stays sharp and lit.
Everything is drawn by a depth map from the model that already makes Spatial Scenes. It builds on
`2026-12-24-crop-tools-design.md`.

The tab shows only when Spatial Scene is on. It is off by default, so nothing changes for a server that has not turned
it on.

## The depth map

Spatial Scene keeps a map of the photo **as it is shown**, edits included, and makes a new one after every edit. That map
cannot be used here: the blur would become part of the photo its own map is made from.

So Portrait has its own map, of the photo as it was taken, in `asset_image_depth` (one row per photo, a small PNG).

- **It is kept, and the first one stays.** A saved blur is drawn again whenever thumbnails are, for example after a
  change of their size. It must not look different because the model has changed since.
- **It is in the database, not in a file.** It is part of an edit rather than a thumbnail: nothing may clear it to
  save space, and there is no path to move between disk and S3.
- **It is made while the editor waits**, by `GET /assets/{id}/adjust/depth`. A job would stand in line behind a whole
  library's Spatial Scenes while somebody looks at a spinner. The second time, the stored map is the answer.
- The endpoint sends the bytes itself and never redirects to S3, because the editor has to read the pixels.

Turning Spatial Scene off later hides the tab for other photos. A photo with a saved blur keeps its tab, its map and its
look.

## What is stored

`asset_image_adjust` gains `blur`, `backdrop`, `focus`, `light`, `lightStrength`, `lightX`, `lightY` and `lightSize`
(`1802200000000-AddImageAdjustPortrait`), all optional in `PUT /assets/{id}/adjust`. Places are parts of the original
photo, before straightening and crop, so none of them moves when the crop does.

A focus or a place without a blur or a light is no edit, and is stored as nothing. A blur or light for a photo without a
depth map is refused.

## How it is drawn

`native/crates/native_core/src/portrait.rs` draws the saved photo and `web/src/lib/gallery/edit/portrait.ts` the preview.
Both run `tests/fixtures/portrait.csv`, which the Rust side writes. The portrait comes after the geometry and before the
colors, so a look applies to the blurred photo.

- **Depth** is worked out at 640 pixels. A guided filter with the photo's brightness makes the soft edges of the map
  follow hair and ears.
- **Blur** follows the lens blur of [RapidRAW](https://github.com/CyberTimon/RapidRAW), which has the same license as
  Gallery (AGPL-3.0): discs instead of a Gaussian, added up as light, so that a lamp becomes a bright disc instead of a
  grey smudge. Three layers of growing size are mixed by distance. Only what is itself out of focus spreads, so no color
  of a sharp person leaks into the background.
- **Lights** are shaped around the face, in faces, and fade away from it. What is bright already is lit less.

The numbers were judged on seven photos with real depth maps. That is how three faults of the first version were
found: the ground in front was taken for the subject, Studio burnt out anything white, and Contour drew a hard edge down
a landscape.

### What stays sharp until somebody taps

The largest face, if faces were found and the photo is not cropped or straightened. Otherwise what stands out around the
middle and above the lower third: the ground in front is always nearest and rarely the subject.

### While a slider moves

A new blur takes about 0.3 seconds at the preview's 1280 pixels. A slider draws it at 420 pixels while it moves and at
full size as soon as it rests. Moving the light, or a color, keeps the blur that is there.

## Who may do this

`GET /assets/{id}/adjust/depth` needs `asset.edit.create`, the permission to change the adjustment: owners, and editors of
a Space the photo is in. Somebody who may only look at the photo cannot make the server work for it. The other endpoints
and their permissions do not change.

## Older apps and servers

| Pairing                      | What happens                                                                                      |
| ---------------------------- | ------------------------------------------------------------------------------------------------- |
| Installed apps, newer server | Show the server's finished photo. A blur or light they do not send is kept.                       |
| Newer client, older server   | The missing values read as neutral, and there is no Portrait tab without the depth endpoint.      |
| Stock Immich app             | Sees the finished photo.                                                                          |
| Stock Immich server          | `scripts/revert-to-immich.sql` drops both tables and has the photos drawn again without the edit. |

App versions whose editor does not know the values show the preview without the blur. In the oldest of them, setting the
four values back to 0 removes it, as with looks and straightening.

`down()` cannot keep a blur anywhere an older Gallery could read. It has those photos drawn again without it, keeps every
other value, and drops the depth maps, which can be made again.

## On iPhone and Android

The apps have the same tab, with the lights first, because one tap on a light is the easy way in and the panel of a phone
shows about half of the controls at once.

- **The same arithmetic.** The Swift and Kotlin ports of `portrait.rs` replay `gallery-android/fixtures/portrait/portrait.json`,
  which the web writes from its own functions: the pictures of `portrait.csv`, where the subject is, what a tap means on a
  straightened photo, and the names of the apertures. A value of a pixel may be one off.
- **When the tab shows.** The server's adjustment holds the portrait values, and either it makes depth maps (Spatial Scene
  is on) or the photo has a blur or a light already.
- **The depth map** is fetched when the tab opens, or at once for a photo that has a blur. The request may take a minute,
  because the first one makes the map. If it fails, the panel says so and offers to try again; the rest of the editor
  works meanwhile.
- **A light this app does not know** (from a newer server) makes the app leave the whole portrait alone: it shows no tab
  and sends none of the values, so the server keeps them.
- **Tapping** is turned back through the crop, the mirroring, the quarter turns and the straightening to a place on the
  photo as it was taken, which is what is stored.

## Left for later

- RapidRAW's **Relight** (lamps placed in the scene, with shadows) needs a second model that knows which way each surface
  faces. Its **fog** needs only the depth map and would be the smaller step.
- The depth map the iPhone stores in its own portrait photos, which is more precise than an estimated one.
- Pets: Gallery knows where their faces are, and could aim at them as it does at people.
