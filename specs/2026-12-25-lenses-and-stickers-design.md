# Lenses and uploaded stickers

**Date:** 2026-12-25. Builds on Markup (`2026-12-24-markup-design.md`) and the emoji stickers
(`2026-12-24-collage-looks-markup-design.md`).

## Why

The maintainer asked for a "more fun element" in the editor, "like funny filters", and people asked for lenses like those
of messaging apps and for stickers of their own. A tap has to be enough: nobody should have to place cat ears by hand.

## What a lens is

One mark in `asset_markup`, with `kind: 'lens'`: `points` are the left and the right eye, `lens` its name, `opacity` its
strength, `text` what a time stamp says. So a lens is kept, undone, cropped, copied and switched off like every drawing,
and needs no table and no endpoint of its own. Everything about it is measured from between the eyes in the distance
between them, so it turns, tilts and mirrors with the face.

The client draws it into `highlight` and `ink`, as it does with every mark, and the server needs to know neither the art
nor the names. A lens does up to three things:

- **Art on the face**: drawings made for Gallery (`lens-art.ts`).
- **A mood** over the whole photo: a tint that darkens, haze, grain, light through a blind. Once, however many faces have
  the lens. Grain is a small tile repeated over whole pixels, because noise does not compress and the picture would be too
  large to send.
- **Bends**, for big eyes or a wide grin. A picture on top cannot do that, so the client works out up to four circles
  (`bends`: middle, edge, how much is shown across and down) when it saves, and the server bends the photo itself (`bend`
  in `native/crates/native_core/src/bend.rs`), at full size. The editor runs the same arithmetic; `bend.csv` pins both.

Order: portrait, colors, **bends**, magnifiers, highlight, ink.

The mockup kept a lens in a new photo stacked with the original. Save a copy does that now for every edit, so a lens needs
no rule of its own.

## Finding the eyes

`GET /assets/{id}/markup/faces` asks the machine learning server for the faces of the untouched preview and returns only
their eyes. The model always found five landmarks to align a face and threw them away; the response now keeps them.

- It runs each time a Lenses tab opens and **nothing is stored**. The faces in `asset_face` have no eyes, are missing for
  photos that were not processed, and belong to the owner's people, which an editor of a space may not see.
- A machine learning server from before this change sends no landmarks. The eyes are then guessed from the box of the face.
- Nothing is found while facial recognition is off, or for most pets. The lens then waits in the middle with two dots to
  pull onto the eyes. When looking fails, the same happens.

It needs `asset.edit.create`, as saving the lens does.

## Whose sticker

`user_sticker` has the PNGs someone uploaded: at most 512 pixels, 200 per person, one row for the same picture. Only their
owner can list, read, use or delete them.

A photo can be edited by several people, so a mark that shows a sticker (`kind: 'picture'`) must not depend on the person
who put it there. `asset_markup.pictures` keeps the photo's own copy, and `GET` returns it with the marks. The rule in
`setMarkup`: **a sticker has to be the caller's own, or on this photo already.** Otherwise knowing an id would be enough
to see someone else's picture. `sticker-owner-matrix.spec.ts` runs every actor, sticker and operation.

A sticker on a collage is drawn into the new photo and needs no copy.

## Versions

- **Stock Immich apps, older Gallery apps:** see the photo with the lens, like every edited photo.
- **A Markup editor that does not know lenses:** `kind` and `lens` are open to additions, so an editor hides its drawing
  tools when a photo has a mark it does not know (`isKnown`). Saving would take that mark off.
- **A newer app on an older server:** the server refuses the new kinds, so an app offers them from the server version on.
- **Switching back to Immich:** the revert script drops `user_sticker`; `down()` takes lenses and pictures out of the marks
  first, since the older build cannot read them.

## Limits

- The four lenses that change the shape of a face need the pixels of the photo in the browser, and are switched off where
  it may not read them (S3 without CORS), like the magnifier.
- Lenses are not on collages: a lens belongs to the face of one photo.

## On iPhone and Android

Both editors have the same lenses, drawn by the apps themselves. The art and the numbers are written out of the web's
files by `web/src/lib/gallery/edit/export-lenses.ts`, and `gallery-android/fixtures/lenses/` pins the geometry, the bends and what choosing a lens does in all three clients.

- **Offered** when the server answers `GET /stickers`, which came in the same release, and looks are offered. A server
  that does not know them shows no tab, and the stickers of the person are not listed.
- **On a photo of the phone** nobody looks for faces, so a lens starts in the middle and is pulled onto the eyes. The app
  bends and draws at full size when it saves the new photo.
- **A sticker whose picture cannot be read** closes Markup and Lenses for that photo, because saving would lose it. While a
  sticker is still being fetched after the app was ended, saving fails rather than leaving it out.
- **Older apps** hide their Markup on a photo with a lens or an uploaded sticker, as with every mark they do not know.
