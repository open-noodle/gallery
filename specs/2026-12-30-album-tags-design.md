# Tags for albums

**Date:** 2026-12-30
**Status:** proposed, built on the server, the web and both apps
**Branch:** `mb-dev/album-tags`

## Why

With many albums, the list of albums has a search, a sort and "mine or shared", and nothing to say that a dozen of them
belong together. Photos have tags for that. Albums now have the same ones.

**Why not folders.** `2026-08-04-space-album-folders-design.md` keeps folders to Spaces, because permissions do not nest: a
folder of personal albums, some mine and some shared with me, has no answer to who may see or change it. A tag asks no such
question. It is flat for the album, it is private to the person who puts it on, and an album can have several.

## What it does

- **One set of tags.** The tags are the ones on photos, nested by `/`. There is no second kind, and no new place to manage them.
- **On an album**: the tags as chips, add (pick or type a new one) and remove, with the photo's own chip and picker.
- **Albums list**: a tag narrows the list to its albums and those of the tags below it, together with "mine or shared" and the
  search. The search also finds by tag name. The choice stays when an album is opened and left.
- **Tags page (web)**: a tag's albums are shown above its photos. A tag that is only on albums stays in the tree, and the nightly
  clean-up of empty tags leaves it.
- **Tagging an album never tags its photos**, and no photo's sidecar file is written.
- **The tags are the viewer's own.** Everybody who can open an album can tag it, also a viewer of a shared one. Nobody else sees it,
  the album's owner included.

## Data and API

`album_tag` (`tagId`, `albumId`) is a fork table with a row per tag on an album. Both keys cascade: deleting the tag or the album
removes the link, renaming or moving a tag keeps it, since its id stays. Whose tag it is says `tag.userId`; it is not stored twice.

| Endpoint             | Body                   | Answer                | Permission                               |
| -------------------- | ---------------------- | --------------------- | ---------------------------------------- |
| `GET /tags/albums`    |                        | `[{tagId, albumIds}]` | the caller's own tags                    |
| `PUT /tags/albums`    | `{tagIds, albumIds}`   | `{count}`             | own tags, albums the caller can read     |
| `DELETE /tags/albums` | `{tagIds, albumIds}`   | `{count}`             | own tags; the album may be out of reach  |

The whole list is one small answer (ids only). The clients match it with the albums they have and nest by themselves, so
`AlbumResponseDto` stays Immich's. An album that is no longer shared with the caller is in no list of theirs, so its tags show
nowhere; if it is shared again, they are still on it.

The truth table is `server/test/medium/specs/gallery/album-tags-matrix.medium.spec.ts`: every role of an album (owner, editor,
viewer) and of a Space it is linked to, somebody it is not shared with, and a server admin, for each operation.

## The apps read, they do not sync

Photo tags are not synced to the phones either: the apps ask for them. Album tags follow that. The last answer is kept in the
account's server cache, so the chips, the filter and the search by tag work offline; changing tags needs the server. This costs no
sync stream and no change to the phones' databases. Should photo tags be synced one day, these belong in the same step.

Neither app has a Tags page. A photo's tag opens the photos with it; an album's tag opens the albums with it.

## Which versions meet

| App or client               | Server                       | What is seen                                                             |
| --------------------------- | ---------------------------- | ------------------------------------------------------------------------ |
| older Gallery app           | with album tags              | as before; it never asks for them                                        |
| this app                    | older Gallery, or Immich     | `/tags/albums` is refused (400 or 404): no chips, no filter, no menu row |
| Immich's app                | with album tags              | as before                                                                |
| Immich server after a switch | database from Gallery       | `album_tag` is not read; `scripts/revert-to-immich.sql` removes it       |

Tags are off until a person turns them on (Account Settings, Features). While they are off, albums have none either.

## Left out

- **Several albums at once.** The albums page has no selection to add it to. The endpoint takes several, so a client can add it.
- **Albums inside a Space.** They have folders there. The personal album page of the same album has its tags.
- **Merging tags.** There is no such feature for photos.
- **Immich's own search page** and shared links: they are about photos.
