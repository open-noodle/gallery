# Crop tools: straightening, guide lines and a drawn box

## Summary

The web editor's Crop panel gains three things above Immich's list of shapes: a **Straighten** slider with
**Auto-straighten**, eight kinds of **guide lines**, and **Draw a box**, which makes the next drag over the photo its
crop. It builds on `2026-12-24-editor-looks-design.md`.

Only straightening needs something new from the server. The guide lines belong to the browser, and a drawn box is saved
as Immich's own crop.

## Straightening keeps the size of the photo

Immich turns photos by quarters. A smaller angle leaves empty corners, and there are three ways to deal with those:
fill them, cut them off, or enlarge the photo until they are outside its frame.

Gallery does the last. The original is turned clockwise by up to 45 degrees around its middle and enlarged just enough to
fill its own frame:

```
zoom = cos |angle| + max(width / height, height / width) · sin |angle|
```

This happens **before** the crop. The straightened photo is exactly as large as the original, so a stored crop, the
photo's dimensions, and everything computed from them mean the same with and without it. Cutting the corners off would
have changed the size of the photo with every step of the slider, and with it every crop that was already there.

## Where it is stored

`straighten`, in degrees, is a column of `asset_image_adjust` (`1802150000000-AddImageAdjustStraighten`), 0 by default,
and an optional field of `PUT /assets/{id}/adjust`.

It is geometry and would fit better in `asset_edit`, next to crop and rotate. It is not there for the same reason the
colors are not: an installed app fails its sync on an action it cannot decode, and stock Immich apps would too.

The other adjustments are drawn after crop, rotate and mirror. This one is drawn before them, on the decoded original
(`straightenBitmap` in `server/src/gallery/utils/straighten.ts`).

### Faces and text move with it

The server shows face boxes and recognized text where the edited photo has them, and it turns a box that somebody draws
on the edited photo back into a place on the original. Both now go through the straightening. To get it to every place
that needs it without a query of its own, `withEdits` puts it in front of the edits it reads. That extra item stays
inside the server: `GET /assets/{id}/edits` and the sync read `asset_edit` itself.

A turned box is no longer a box. Its middle is moved and its sides grow with the photo, so a face box somebody draws on a
straightened photo comes back exactly where it was drawn.

### One formula, three places

Rust draws the saved photo, the server moves the boxes, and the browser draws the preview. All three run
`native/crates/native_core/tests/fixtures/straighten.csv`.

## Auto-straighten

`findStraighten` (`web/src/lib/gallery/edit/straighten.ts`) looks at a small copy of the photo in the browser. It takes
the edges that are nearly level or upright, tries small angles, and keeps the one at which the most edges fall into the
same rows and columns: a horizon that is level is one row, a tilted one is spread over many.

It says so when a photo is already straight and when there is nothing to go by, instead of guessing. No model and no
request is involved.

## Guide lines

Thirds, golden ratio, squares, center, diagonals, triangles, spiral, or none. They are drawn over the crop, follow it,
and are remembered on the device. Triangles and the spiral can be turned over. Squares appear by themselves while the
slider moves, because that is when lines to compare with help most.

## Drawing the crop

The next drag over the photo becomes the crop, in any direction, with a mouse or a finger, also on a photo that is turned
or mirrored. It is never smaller than Immich lets its corners be dragged, and a tap changes nothing. Afterwards it is an
ordinary crop with corners to drag.

## A crop that could be lost

`TransformManager` measured the photo on screen when a second copy of it had loaded. If the one on screen was later, the
crop's frame was 0 by 0, and saving would have dropped a stored crop. It now waits for the photo on screen. This is a bug
in Immich's editor and does not depend on anything above.

## Older apps and servers

| Pairing                      | What happens                                                                              |
| ---------------------------- | ----------------------------------------------------------------------------------------- |
| Installed apps, newer server | Show the server's finished, straightened photo. A value they do not send is kept.         |
| Newer client, older server   | A missing `straighten` reads as 0. The web app always comes with its own server.          |
| Stock Immich app             | Sees the finished photo.                                                                  |
| Stock Immich server          | `scripts/revert-to-immich.sql` drops the table and redraws photos that were straightened. |

In app versions from before their editors knew the value (`2026-12-24-editor-on-phones-design.md`):

- They open a straightened photo unstraightened, with its crop in the right place but on the leaning photo. The saved
  photo stays straight.
- They send `DELETE` when their four values are back at 0, which removes the straightening as it removes a look.
- Where an app moves face boxes by itself, they can be slightly off on a straightened photo. This is still so in current versions.

`down()` cannot move an angle anywhere an older Gallery could read. It drops the edited files of straightened photos and
clears their thumbhash, so the missing-thumbnails job draws them again from what is left.

## Who may do this

Nothing changes: the endpoint, its permission and the Space editor rule are those of the Adjust tool.

## Left for later

- Correcting perspective.
- Crop, rotate and mirror in the History list. Straightening is in it already.
