# AI stars

An AI model can look at a library and mark the best shots. That mark is an **AI star**. It is not a favorite: a favorite is one person's choice, a star is a machine's suggestion about the photo, the same for everyone who may see it. Gallery ships no such model. It stores and shows what one says through the API.

## Decision

One row per starred photo in a fork table, `asset_ai_star (assetId, createdAt)`, keyed to `asset.id` and deleted with it. A photo is starred when it has a row. There is no user column, and setting a star twice inserts nothing the second time.

### Why not a tag

- **Tags are written into files.** A tag change locks `asset_exif.tags`, rewrites the XMP sidecar and re-reads the metadata. A star must not touch files, and a re-read must not be able to drop it.
- **A tag cannot look different.** Timelines do not load tags per photo, so a badge would need the same per-photo column as the table, computed from a tag name somebody can rename or delete.
- **It mixes with the owner's own tags**, in the tag tree, in search and in the filter panel.

`asset_favorite` with a special user was also set aside: every favorite query would have to exclude that user.

## Who may do what

| Actor                                                       | Set or clear | See and filter                   |
| ----------------------------------------------------------- | ------------ | -------------------------------- |
| The photo's owner                                           | yes          | yes                              |
| Owner or editor of a space the photo is in                  | yes          | yes                              |
| Space viewer, album member, partner                         | no           | on the photos they may see       |
| Anyone else, also an administrator who is none of the above | no           | no                               |
| Visitor of a shared link                                    | no           | no: always false, filter refused |

Setting follows the rule for description and rating (`requireAssetEditAccess`), because a star is a shared fact about the photo as those are. `ai-star.medium.spec.ts` runs the real service for every row above and checks the table afterwards.

## API

- `PUT /assets/ai-stars {ids, isAiStarred}` sets or clears in bulk (permission `asset.update`). One refused id refuses the whole request, as `PUT /assets` does.
- `isAiStarred` (true or false) filters the timeline, metadata and smart search, the map, the filter suggestions and `POST /search/options`, and combines with every other filter. `hasAiStars` in the suggestions and in the options' availability says whether to offer it.
- `isAiStarred` is returned by the time bucket, search results and `GET /assets/{id}`.
- `aiStars: true` in `GET /server/features` tells an app that the server knows the filter. A server without it would ignore the parameter and return every photo.

## Sync

`isAiStarred` is an optional field of `SyncAssetV1` and `SyncAssetV2`, filled on every asset stream (own, partner, album, space, library, space album). Setting or clearing a star also moves `asset.updatedAt`, in the same statement and only for photos whose star really changed, so the existing streams send the photo again on every path. This was preferred to a stream of its own: that would need a delete audit table, a trigger and one more request type for a single boolean, and each path a photo is shared by would need its own copy.

## Apps and web

- An amber four-pointed star sits at the bottom left of a thumbnail, after the heart, and in the viewer beside the date (apps) or as a label (web). It is shown, not tapped: only the API sets stars.
- **AI stars** is one more filter in the web's filter panel and one more search widget in both apps, wherever those already filter, also inside an album or a space. It is offered only when a photo of the current scope has a star.
- The apps read the star from their own database (`remote_asset.is_ai_starred`, schema 11 on Android and 9 on iOS). It is one bit of the generated `tile` column the timelines read. Android's `tile` had no bit left, so its layout is now the one iOS has.
- An event or a server that does not mention the star leaves what is stored.
- **Cost:** photos already in the app came without their star, so the new schema asks for one full sync after the update. What is on screen stays, and the acknowledged positions are simply forgotten. The alternative is that stars set before the app was updated stay invisible until the photo changes for another reason.

## Versions

| Pairing                            | Result                                                                                             |
| ---------------------------------- | -------------------------------------------------------------------------------------------------- |
| Older app or web, new server       | Unchanged: every new response field is optional, and an unknown sync field is ignored              |
| New app, older server              | `aiStars` is absent, so the filter is not offered and never sent; no field in the sync, so no star |
| New web, older server              | `hasAiStars` is absent, so the filter is not offered; no badge                                     |
| Stock Immich app, new server       | Unchanged: it ignores the field                                                                    |
| Stock Immich on a Gallery database | Ignores the table                                                                                  |

`down()` of `1802700000000-AddAssetAiStar` drops the table. Unlike other fork data the rows have no older place to go back to; the model can set them again.
