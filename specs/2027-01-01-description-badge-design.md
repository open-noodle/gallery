# Description badge on web thumbnails

## Problem

Nothing in a grid says that a photo has a description. Someone who writes captions for an album has to open
every photo to find the ones already done, and a guest who opens a shared link never learns that there is a
text to read. Immich users have asked for it (discussions 15619, 21029 and 33482).

## Behaviour

A small text icon (`mdiText`) in the bottom-left corner of a thumbnail whose photo or video has a description.
It is drawn like the space badge: white, 20 px, no background, 90 % opaque, with a thin dark shadow. It only
says that there is a description; the text stays in the viewer's info panel.

- **What counts.** A description with at least one character that is not white space. Camera texts imported
  from the file count too, as the info panel shows them like any other.
- **Where.** The web's photo grids: Photos, albums, spaces, people, favourites, archive, trash, search,
  folders, and shared links.
- **Shared links.** A guest sees the badge when the link shows metadata. When it hides metadata, the guest gets
  no badge and the response does not say why, as with the city and the country.
- **Stacks.** A stack shows what its cover has, like its other marks.
- **Next to the other marks.** The corner belongs to the heart, then to the archive icon, which already moves up
  for the heart. The badge takes the next free place above them. Beside them it would run into the owner's name
  on narrow thumbnails. A shared link draws neither icon, so there the badge is always in the corner. The other
  corners are taken: selection check and space badge at the top left, stack, video and 360° marks at the top
  right, owner's name at the bottom right.
- **Selected or hovered.** The badge stays, like the heart: nothing covers that corner.
- **After an edit.** Writing or clearing a description, in the viewer or for a whole selection, changes the
  badge at once.
- **Not a control.** It takes no click, and screen readers skip it (`aria-hidden`), like the space badge.

There is no badge on thumbnails without selection (the viewer's stack strip, the large files utility), as for
the space badge, nor in a memory's grid, whose response carries no metadata.

### Setting

**Show description icons on photos**, in the app settings, on by default and kept per browser. It follows the
switch the space icons already have. Without it, a library whose camera writes a text into every file would
carry the icon on every photo with no way out.

## Why a column of the time bucket

Two shapes were possible: an optional column on `GET /timeline/bucket`, or a batched endpoint like the space
badge's `POST /assets/spaces`.

The column wins:

- The query already joins `asset_exif`, so the column adds no join and no request.
- The caller is already authorised for the whole bucket, shared links included, and the gate on hidden metadata
  is already there. An endpoint would need a second copy of both, open to guests.
- The badge arrives with the photos instead of appearing later.

The endpoint would have touched fewer upstream lines. The space badge needs one because its answer depends on
the viewer and crosses the membership tables; a description is the same for everyone who may read it.

## Server

`getTimeBucket` selects `hasDescription` (`server/src/gallery/utils/description-badge.ts`), a yes or no
computed by Postgres (`description ~ '\S'`). The text never leaves the database. The column is declared by
`GalleryTimeBucketAssetResponseExtension`, spread into the response's DTO.

Who gets it:

| Caller                                                   | Answer                          |
| -------------------------------------------------------- | ------------------------------- |
| Owner, partner, album or space member with any role      | yes or no for each photo        |
| Shared link that shows metadata                          | yes or no for each photo        |
| Shared link that hides metadata                          | no column                       |
| Anyone else, a server admin who is not a member included | the bucket is refused as before |

"No column" rather than a column of `false`: the response must not claim that there is no description.

No one learns anything new: each caller who gets the column can already read the text on the asset itself.

## Web

`web/src/lib/gallery/description-badge/`:

- `DescriptionBadge.svelte`, the icon and its place.
- `description-badge.ts`:
  - `descriptionMark` reads the answer from a full asset response, for the grids that load those (search,
    folders, links to chosen photos). A response without metadata says nothing.
  - `isDescribed` answers for a thumbnail. Descriptions changed since the page was loaded are kept in one map,
    filled from the `AssetUpdate` and `AssetsUpdate` events, and count over what the grid loaded. The grids keep
    their photos in different ways (timeline months, search pages, cached folders), and one map saves a hook in
    each. It is emptied at logout.
  - A photo the server says nothing about has no badge, whatever the map holds.

`web/src/lib/gallery/thumbnail-badges/` holds what the two badges share, so that the upstream files keep one hook
for both: `ThumbnailBadges.svelte` (in `Thumbnail.svelte`), `ThumbnailBadgeSettings.svelte` (in the app settings)
and the style they are drawn with.

The cost of the map: after an edit in a tab, a later change to the same description by someone else shows in
that tab only after a reload. This concerns photos shared with you: for your own, the server announces each
written description (`on_asset_update`), whoever wrote it.

The Photos, album and space search asks for metadata (`withExif`), as the search page already did.

Postgres' `\S` and JavaScript's `trim()` disagree only on a description made of nothing but rare Unicode spaces.

## Native apps

Left for a later change. `gallery-ios` and `gallery-android` already sync the description into their local
database, so their grids can draw the badge without any server change. Their server-backed search results can
read the new column.

## Compatibility

- **Older app, newer server; stock Immich apps:** the column is optional and the apps ignore fields they do not
  know.
- **Newer web, older server:** no column, no badge, no error. In practice the server ships the web app.
- **Stock Immich server on a Gallery database, or the revert script:** nothing to do, no schema change.

## Upstream files

Against `refs/upstream/v4.0.1`, 9 added lines in five source files:

- `server/src/repositories/asset.repository.ts`: +405 before, +408 now (the import and the two selects).
- `server/src/dtos/time-bucket.dto.ts`: +30 before, +32 now (the import and the spread).
- `web/src/lib/managers/timeline-manager/timeline-month.svelte.ts`: +7 before, +8 now.
- `web/src/lib/managers/timeline-manager/types.ts`: +12 before, +13 now.
- `web/src/lib/utils/timeline-util.ts`: +1 before, +3 now.
- `Thumbnail.svelte` (+6) and `AppSettings.svelte` (+14) do not grow: their hook for the space badge now serves both
  badges.
- `server/test/medium/specs/services/timeline.service.spec.ts`: +1 line, as it lists every column of an empty
  bucket.
- Generated: `open-api/immich-openapi-specs.json`, `packages/sdk/src/fetch-client.ts` and
  `server/src/queries/asset.repository.sql`.

## Tests

- Server: `description-badge-matrix.medium.spec.ts` runs the real service against a database for every row of the
  table above (each album role, each space role, partner, non-member, admin who is not a member, both kinds of
  link) and four descriptions (text, text with spaces around it, only white space, empty), and checks that the
  text is in no answer. With the metadata gate removed, the "metadata hidden" row fails. Stacks follow their
  cover. `asset.repository.gallery.spec.ts` checks the query without a database. The access and RBAC oracles are
  unchanged.
- Web: the badge (each place in the corner, on a shared link, turned off, no answer, while selected, over no
  other icon of a real thumbnail, not on thumbnails without selection); the answer taken from a bucket and from a
  full response; changes from the viewer and from a selection, updates without metadata, logout; the list grid
  following an edit; the setting.
