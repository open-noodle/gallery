# Editing a photo on the phone

## Summary

Both apps can edit a photo that is only on the phone, and a photo that is on the phone and the server while the server
cannot be reached. The edit is drawn on the phone and saved as **another photo**; the one it was made of is not touched.
It builds on `2026-12-24-editor-on-phones-design.md`.

The question came from a tester: can the editor be used for photos that are not uploaded, yet or at all? The web cannot:
it only ever shows what the server has. A phone has the file.

## Where a photo is edited

| Photo | Server reachable | Server away |
| --- | --- | --- |
| Only on the phone | on the phone | on the phone |
| On the phone and the server | on the server | on the phone |
| On both, already edited on the server | on the server | not until the server is back |
| Only on the server | on the server | not until the server is back |
| In the trash or the locked folder, or read-only mode | nowhere | nowhere |

`gallery-android/fixtures/edit_place/edit_place.json` holds this table for both apps (`editPlace`, `EditPlace.of`).

- **The server stays first.** There, an edit can be undone at any time and every device shows it. A copy on the phone is a
  second photo for good, so it is made only where the server cannot do it.
- **A photo that is edited on the server is not edited from its file.** The file does not show those edits, and a copy
  without them would look like they were lost.
- **Whose photo it is does not matter for a file.** Somebody else's photo that is also on this phone can be edited offline,
  because nothing of theirs changes.
- **Portrait is left out**, as its depth map is made by the server. So are videos: cutting one on the phone is a feature of
  its own.
- **Live Photos and motion photos** are edited as the still in them, and the editor says that the new photo has no motion.
  Where the server would edit the photo they still cannot be edited, as before.

## Why another photo, and not the same one

iOS can keep an edit beside the original, and Android can write to a photo after asking. Both change a file the app has
backed up or is about to, by its checksum: the photo would then count as new, or be uploaded in two versions. A new file
has none of that, needs no question from Android, and matches **Save a copy** on the web.

The new photo is backed up like any other, if its album or folder is. It is not stacked with the original: neither is
known to the server at that moment. That can be added later.

## How it is drawn

In the order the server draws: straightened, colored, cropped, mirrored, turned. The colors are the ones the editor's
preview already uses, which `editor/editor.json` holds to the server's. The result is a JPEG of quality 92, named after
the photo (`IMG_1234_edited.jpg`).

- **Size.** Every pixel up to 50 megapixels. Two pictures of that size are in memory at once, about 400 MB; a larger photo
  is scaled down to it.
- **What the file says.** Date, place, camera and lens are kept. A file without a date, such as a screenshot, gets the
  phone's date for it, or it would move to today. The turn is in the pixels, so the file no longer names one. Left out are
  the camera's private notes and, on Android, XMP: they name the burst or the moving part of the original.
- **HDR.** What is brighter than white is lost, as it is with an edit on the server.
- **Place on Android.** If the user does not let the app read where photos were taken, Android removes it from the file, and
  the copy has none either.
- **Files on the way.** Android reads the photo into the app's cache, where it goes when the editor closes. What a killed
  app left goes at the next start.

## Different app and server versions

Nothing is asked of a server, so every version of one behaves the same, stock Immich included. The new photo arrives as an
ordinary upload. Older apps show it like any photo.

## Upstream files

None. There is no server or web change.
