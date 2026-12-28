# Save a copy in the photo editor

**Date:** 2026-12-24. Builds on the editor (looks, crop tools, portrait).

## Why

Edits have always been non-destructive: `asset_edit` and `asset_image_adjust` describe them, and the file never changes.
People still asked for a way to edit "without changing the original", because Save changes how the photo looks
everywhere it is shown. Phones answer this with a second photo. So Save stays what it is, **Save a copy** is added next
to it, and the docs compare the two.

## What it does

`POST /assets/{id}/edits/copy` takes what the editor shows, `edits` as in `PUT /assets/{id}/edits` and `adjust` as in
`PUT /assets/{id}/adjust`, both optional. `EditCopyService` renders the original with them at full size, uploads the
result through `AssetMediaService.uploadAsset` for the caller, and stacks it under the original. Neither the original
nor its stored edits are read as input or written, except that an adjust value the client does not send keeps the stored
one, the rule `PUT` has.

Decisions:

- **The server renders it.** It has the original at full size and is what draws every saved edit, so a copy looks like a
  save. A browser would have had to upload a picture it drew from the preview.
- **It runs in the request.** One photo takes about as long as one edit job, and the client needs the id. Batch presets
  should use a job instead.
- **Rendered, not a second asset with the same file and other edits.** A copy has to be a photo in every Immich app and
  after switching back to Immich, and `asset` has a unique index on owner and checksum.
- **JPEG at quality 92 or more** (the admin's full-size quality if that is higher), because a copy may be edited again;
  WebP when the photo has transparency.
- **The details are written into the file** (`getCopyTags`) from the database, not copied from the original's file, so
  the copy has the date, place and description as the user last changed them. A date without a known time zone stays
  without one. The file has no orientation tag: the pixels are upright.
- **Stacked, original on top.** The stack the original is in is reused, so its id and cover do not change.
- **No stack** for someone else's photo (a stack belongs to one owner) or in the locked folder (it shows every photo by
  itself, and moving one out would split the stack).
- **The same request again returns the same copy.** The same edits draw the same bytes, so a retry after a lost answer
  finds the first copy by its checksum. If that copy has been trashed, edited or put away since, the file gets an
  `ImageUniqueID` and becomes a new photo.

## Who may

Whoever may edit the photo (`asset.edit.create`: its owner, or an owner or editor of a space it is in) and may upload.
The copy always belongs to the caller, so this gives nobody a way to add photos to another library. Someone who may edit
a photo may download it already. `edit-copy-role-matrix.spec.ts` has the table; `S` is stacked, `C` a copy by itself:

| Actor               | Timeline | Archive | Hidden | Locked | Locked, unlocked session | Trashed | Not in the space |
| ------------------- | -------- | ------- | ------ | ------ | ------------------------ | ------- | ---------------- |
| Its owner           | S        | S       | S      | no     | C                        | C       | S                |
| Space owner, editor | C        | C       | no     | no     | no                       | no      | no               |
| Everyone else       | no       | no      | no     | no     | no                       | no      | no               |

A copy of one's own photo keeps its visibility; a copy of someone else's goes to the timeline, because archiving it was
their choice.

## Versions

- **Stock Immich apps, older Gallery apps:** see a normal photo and a normal stack.
- **A newer app on an older server:** the server says that it makes copies with `editCopy` in `GET /server/features`. It is
  absent on older servers and on stock Immich, and the apps then show no button. Web always matches its server and does
  not ask.
- **Switching back to Immich:** nothing to undo.

## In the iPhone and Android apps

A menu beside Save holds **Save a copy**. It sends the same request; the server draws the copy, and it arrives by the
sync. Decisions:

- **A flag, not a version.** The number of the release that will have the endpoint is not known while it is written. A
  new field in `GET /assets/{id}/adjust` would not do either: installed apps read an unknown field there as an edit of a
  newer server that they must not lose.
- **Every edit has to be known.** The copy is made of what is sent, so the button is hidden when the photo has a crop or
  turn the app cannot read. Unknown colour values are kept by the server's merge rule: an app that puts all its sliders
  back sends zeros instead of leaving `adjust` out. After **Reset** they have to go, which only leaving `adjust` out can
  say, so the button is off while a reset is followed by new colours on such a photo.
- **Also for saved edits.** The button works on an edited photo that was only opened, and is off for an untouched one.
- **Not offline.** Nothing is queued, like Save. A photo that is edited on the device itself becomes a new photo by
  Save already, so it has no such menu.

## Not covered

- Videos: a trimmed copy needs an encode, so it needs a job.
- An HDR photo keeps what the edited full-size picture keeps.
