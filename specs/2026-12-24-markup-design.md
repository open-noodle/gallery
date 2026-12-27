# Markup in the photo editor

**Date:** 2026-12-24. Builds on the editor (looks, crop tools, portrait) and on Save a copy.

## Why

People asked for a pencil with thickness and colors, to draw arrows on photos. Markup on the iPhone is what most of them
know, so the tab has its tools: pen, highlighter, pencil, eraser, ruler, shapes that neaten themselves, text, signature
and magnifier.

## What is stored

`asset_markup` has one row per photo: `marks`, the drawing as a list of lines and shapes, and `highlight` and `ink`, two
transparent PNGs of it over the whole untouched photo. `GET`, `PUT` and `DELETE /assets/{id}/markup` read and write it
with the permissions of the other edits; `GET` returns only the marks. `POST /assets/{id}/edits/copy` takes the same body
as `markup`.

- **Marks, so a drawing can be changed later**, as every other edit can.
- **Pictures drawn by the client, so the server needs no fonts** and a saved photo looks like the editor showed it. The
  server checks that they are PNGs of at most 4096 pixels, and that a mark never comes without its picture.
- **Two pictures**, because a highlighter darkens what is under it and ink covers it. What only darkens cannot be seen on
  a dark photo, so a highlighter also leaves half of its color in `ink`.
- **The magnifier is worked out by the server** (`magnify` in `native/crates/native_core/src/markup.rs`), because it shows
  the photo itself, at full size. The editor runs the same arithmetic; `magnify.csv` pins both.
- **Places are parts of the untouched photo** and thicknesses are thousandths of its long edge, so nothing moves when the
  crop, the size or the rotation changes.

Order: portrait, colors, magnifiers, highlight, ink, and all of it goes through straighten, crop, rotate and mirror with
the photo. So colors do not change the ink, and a crop cuts it.

Text, stars, bubbles and signatures are drawn upright for the rotation the photo has. That is part of the picture, so the
editor draws and saves the pictures again when the photo is rotated, mirrored or straightened. Quick Rotate outside the
editor turns them with the photo.

## Saving

Up to three jobs, one after another: markup, adjustment, transform. Each waits for the job before it, so two never render
the same photo at once. Only what changed is saved.

The tab is hidden when `GET` fails: saving would replace a drawing the editor does not know about.

## Versions

- **Stock Immich apps, older Gallery apps:** see the photo with the drawing, like every edited photo. Their editors know
  nothing of `asset_markup` and leave it alone.
- **A newer app on an older server:** the endpoint is missing (404), so the tab has to stay hidden.
- **Switching back to Immich:** `scripts/revert-to-immich.sql` drops the table and the pictures made with it; Immich makes
  its own from the original, which never had the drawing.

## Limits

- **A drawing is not a redaction.** The original keeps what is under it. The docs say so and point to Save a copy.
- A font can look different in the editor on another device. The saved picture keeps the font it was drawn with until
  someone saves the drawing again.
- A magnifier shows the photo, not the ink on it.

## In the iPhone and Android apps

Both apps have the same tools, and open and save the same marks. Their geometry replays the web's cases
(`gallery-android/fixtures/markup/`). Decisions:

- **The app draws its two pictures itself**, with the device's fonts, as the web does. They are at most as large as the
  photo and get smaller when they would be more than the server takes.
- **Undo and redo are the editor's**, not a second pair in the tab: a line, a move and all the typing in a text are one
  step each.
- **A second finger takes back the line** the first one began, and the two zoom and move the photo, up to four times. The
  photo itself gets larger on the stage, not a picture of it, so handles and the reach of a finger keep their size. Crop
  does not zoom: its frame has to be seen whole.
- **What is added lies in the middle of what the crop keeps**, so it is on the screen, and beside what was added there
  before (`freePlace`, the same on the web and in the shared cases).
- **The panel is as high for every tool**, so the photo does not move. What is selected is therefore changed in a bar
  that floats beside it on the photo, as in iOS. Text, Shapes and Signature are buttons with their names; iOS has them
  behind a plus, which people did not find.
- **Undo, redo and Reset are in the top bar** for every tool, Reset in its menu. Reset can be undone, so it does not ask.
- **"Draw a box" for a crop is on the web only.** A finger pulls the corners as fast.
- **The signature stays on the device**, with the account it belongs to: someone else who signs in there does not get it.
- **Photos that are only on the phone** can be drawn on too. There the app also lays the drawing on the photo, in the
  server's order.
- **A drawing with something this app does not know** hides the tab, and Save a copy with it, because both would lose
  that part.
- **Any color:** iPhone uses the system's color picker; Android has none, so the app has sliders for hue, saturation and
  brightness.
