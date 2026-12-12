# Telling same-named tags apart in the search palette (#915)

## Problem

`GET /tags` lists the caller's own tags and the tags on assets shared with them through a space
(`ownedOrSpaceAccessible`). Two people's tags can share a name, and a nested tag has the same `name` as a
top-level one (`travel/japan` and `japan`). The palette showed only `name`, so these rows looked identical.

## Decision

- **Server:** `TagResponseDto` gains an optional `ownerId` (`GalleryTagResponseExtension`, one spread in
  upstream's schema). Only `GET /tags` sets it, from `tag.userId`. No access rule changes: the list is the same
  set of tags as before.
- **Web palette:** a tag row, its preview and its Recents entry show a second line: the parent path of a nested
  tag, and for a tag whose `ownerId` is not the viewer's, its owner's name, or "Shared" when the name is unknown.
  Names come from one `GET /users` per tag-cache fill, made only when some tag is someone else's. That endpoint
  lists other users only to admins or when `server.publicUsers` is on, so the "Shared" fallback is the normal
  case on private servers.
- Merging same-named tags into one row was rejected: tag search uses AND semantics (`hasTags`), so a merged row
  cannot select "either tag".

## Version pairings

| Pairing                 | Result                                                                                     |
| ----------------------- | ------------------------------------------------------------------------------------------ |
| New web, new server     | Parent path and owner shown.                                                               |
| New web, older server   | No `ownerId`: every tag reads as the viewer's own, no users call; parent path still shown. |
| Older web, new server   | Extra optional field ignored; rows look as before.                                         |
| Stock Immich clients    | Extra optional field ignored.                                                              |
| Recents saved before    | Entries carry no path or owner and render as before until picked again.                    |
