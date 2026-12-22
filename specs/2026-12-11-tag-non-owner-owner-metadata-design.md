# A tag change by someone other than the asset owner leaves the owner's metadata alone

Status: implemented; design of 2026-12-11. Base: `main` at `bc906bc646f`; every path and line below refers to that
commit, except under "Upstream impact", which was measured again after the move to Immich `v4.0.1`.

## Summary

Since #992 a space Owner or Editor may put their own tag on a member's photo, and since #1344 that tag stays out of the
photo owner's tag list and metadata. The tag operations still rewrite the owner's metadata for such a photo: they write
the owner's tag values into `asset_exif.tags`, lock the `tags` property, and the following sidecar job writes that
locked list into the XMP sidecar next to the owner's original, creating the sidecar if there is none. The owner's tag
list has not changed, so nothing new is written, but a file in the owner's library folder is created or rewritten by
someone else's action.

This change skips the owner metadata update for every asset whose owner is not the caller. A tag operation by anyone
other than the asset owner then locks nothing and writes nothing into the library folder, neither the original nor a
sidecar. The asset owner's own tag operations behave exactly as today. No API, schema, permission, web or mobile
change.

## Problem

1. **The link operations rewrite the owner's metadata per affected asset.** `bulkTagAssets`, `addAssets` and
   `removeAssets` call `updateTags(assetId)` for every asset whose link changed (`server/src/services/tag.service.ts:110`,
   `:131`, `:152`).
2. **`updateTags` writes and locks.** It reads the owner's tag values (`assetRepository.getForUpdateTags`, which since
   #1344 returns only tags owned by the asset's owner, `server/src/repositories/asset.repository.ts:1464-1478`, filter
   at `:1474-1475`) and upserts them into `asset_exif.tags` with `tags` added to `lockedProperties`
   (`tag.service.ts:169-175`, `updateLockedColumns` in `server/src/utils/database.ts:1325-1329`, behaviour `append`).
3. **The events queue a sidecar write.** `AssetTag` and `AssetUntag` queue `SidecarWrite` for the asset
   (`server/src/services/metadata.service.ts:505-513`). Rename and delete queue it directly (`tag.service.ts:186`).
4. **The sidecar write writes every locked property.** `handleSidecarWrite` writes the locked properties into the
   asset's sidecar, an existing one or a new `<original>.xmp`, then unlocks them (`metadata.service.ts:516-566`). With
   `tags` locked it writes `TagsList`.
5. **Rename and delete do the same for every linked asset.** `update` (when the value changes) and `remove` call
   `syncAssetTags`, which runs `updateTags` for every asset linked to the tag or its descendants and queues
   `SidecarWrite` for each (`tag.service.ts:77-78`, `:91-92`, `:177-187`; the asset list comes from
   `server/src/repositories/tag.repository.ts:47-57`).

The caller always owns the tag being changed: `Permission.TagAsset`, `TagUpdate` and `TagDelete` are granted to the
tag's owner only (`server/src/utils/access.ts:339-343`), and the fork adds no grant for them
(`server/src/gallery/utils/access-grants.ts:20-43`). So in all five paths "the changed tag belongs to the asset owner"
is the same as "the caller owns the asset".

Effect on a library that Gallery can write to (derived): a space editor tagging a member's photo, or removing their tag
from it, or renaming or deleting a tag that is on a member's photo, creates or rewrites an `.xmp` next to the member's
original. Once a sidecar carries `TagsList`, later extraction prefers it over the original's `Keywords` and
`HierarchicalSubject` (`metadata.service.ts:662`, `:670-672`). On a read-only mount the write fails with a logged
warning only (`server/src/repositories/metadata.repository.ts:142-152`).

## Goals and non-goals

Goals:

1. A tag operation by anyone other than the asset owner leaves that asset's `asset_exif.tags` and `lockedProperties`
   unchanged and writes no file into the library folder.
2. Covered operations: `PUT /tags/assets`, `PUT /tags/{id}/assets`, `DELETE /tags/{id}/assets`, `PUT /tags/{id}` (a
   name change), `DELETE /tags/{id}`, and `DELETE /tags/assets`, which came with Immich v4.
3. The asset owner's own tag operations behave exactly as today, sidecar included.
4. Every listener of `AssetTag` and `AssetUntag` keeps receiving the event, in particular the workflow trigger
   (`server/src/services/workflow-execution.service.ts:326-327`).

Non-goals:

- The owner's own tag operations still write the sidecar, as in Immich.
- Duplicate resolution, which copies tag values of the whole group into the kept assets' exif and sidecar
  (`server/src/services/duplicate.service.ts:200-224`), is separate.
- No cleanup of sidecars written before this change.
- The sidecar job and its follow-up extraction keep running for every affected asset (see Design).
- No API, schema, permission, web or mobile change.

## Current state

| Step             | Code                                                     | Today                                                                                                                                                                              |
| ---------------- | -------------------------------------------------------- | ---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| Link change      | `tag.service.ts:95-114`, `:116-135`, `:137-156`          | per changed asset: `updateTags`, then `AssetTag` or `AssetUntag`                                                                                                                   |
| Rename, delete   | `tag.service.ts:61-80`, `:87-93`, `:177-187`             | per linked asset: `updateTags`; then `SidecarWrite` for all                                                                                                                        |
| Owner tag values | `asset.repository.ts:1464-1478`                          | only tags owned by the asset owner (since #1344)                                                                                                                                   |
| Exif write       | `tag.service.ts:169-175`                                 | upsert `asset_exif.tags`, lock `tags`                                                                                                                                              |
| Sidecar job      | `metadata.service.ts:505-513`, `:516-566`                | queued per asset; writes locked properties; `Skipped` when nothing is locked (`:553-556`)                                                                                          |
| Follow-up        | `server/src/services/job.service.ts:106-107`, `:124-129` | after `Success` or `Skipped`, `AssetExtractMetadata` with source `sidecar-write`                                                                                                   |
| Extraction       | `metadata.service.ts:258-451`                            | reads original and sidecar, upserts `asset_exif`, `applyTagList` replaces the owner's tag links only (`tag.repository.ts:227-247`, `server/src/gallery/utils/asset-owner-tags.ts`) |

The follow-up extraction writes no file into the library folder. Its only file write is a motion photo's embedded
video, extracted into Gallery's own `encoded-video` storage (`metadata.service.ts:861`, path from
`server/src/gallery/utils/storage-keys.ts:50-56`), and the storage template it triggers skips external assets
(`server/src/services/storage-template.service.ts:240-245`). Source `sidecar-write` is handled specially in two
places: the owner receives `on_asset_update` (`server/src/services/notification.service.ts:181-195`), and no workflow
is triggered (`workflow-execution.service.ts:314`).

### Who can change a tag link on an asset they do not own

Every actor the access checks of the five operations can meet, for a photo owned by user O:

- **Tag** (`PUT /tags/assets`): the asset ids pass `checkAssetEditAccess` (`access-grants.ts:60-68`): `AssetUpdate`,
  which is owner only (`access.ts:219-221`, no fork grant for it), united with `checkSpaceEditAccess`, which admits a
  space Owner or Editor of a space O is a member of (`server/src/gallery/repositories/access.repository.ts:250-358`,
  roles at `:269`, `:295`, `:312`, owner membership at `:273-276`, `:299-302`, `:334`). A shared link session gets
  only `AssetUpdate`, which shared links never hold (`access.ts:117-155`).
- **Tag** (`PUT /tags/{id}/assets`): the asset ids need `AssetUpdate` (`tag.service.ts:123`), owner only.
- **Untag** (`DELETE /tags/{id}/assets`): the tag's owner may unlink it from any asset that carries it, without any
  check on the asset (`canAlwaysRemove: Permission.TagDelete`, `server/src/utils/asset.util.ts:83-87`,
  `tag.service.ts:138-144`).
- **Rename, delete** (`PUT`/`DELETE /tags/{id}`): the tag's owner, for every asset that carries the tag or a
  descendant.
- **Shared links** never reach these routes: none of them is a shared link route (`server/src/controllers/tag.controller.ts`),
  and the guard rejects a shared link session on them (`server/src/services/auth.service.ts:225-228`).
- **Other writers of tag links**: workflows run only as the asset's owner (`workflow-execution.service.ts:425-426`);
  classification links the owner's `Auto/...` tag (`server/src/services/classification.service.ts:198-203`);
  metadata extraction links the owner's tags (`metadata.service.ts:694-704`); duplicate resolution is a non-goal.

So a non-owner can create a link on O's photo only as a space Owner or Editor, and can remove, rename or delete a link
of their own tag on O's photo whatever their current role, as long as the link exists (for example from a former
Editor role).

## Options considered

1. **Skip `updateTags` for assets the caller does not own (chosen).** One ownership query per request decides which
   assets get the owner metadata update. With nothing locked, the sidecar job finds nothing to write and returns
   `Skipped` before it touches any file (`metadata.service.ts:553-556`). The events and the sidecar job stay as they
   are.
2. **Also stop the sidecar job for such assets.** Removes the follow-up extraction too, but needs a hook in upstream's
   event handlers, and `AssetUntag` carries no actor (`tag.service.ts:153`). Rejected: the extraction writes no file
   into the library folder and is what upstream runs after every tag operation.
3. **Compare the owner's values with the stored `asset_exif.tags` inside `updateTags` and skip when equal.** Weaker: it
   still writes when the two differ for an unrelated reason, and it costs a read per asset. Rejected.
4. **Suppress the events.** Rejected: the workflow trigger listens to `AssetTag`.
5. **An admin setting.** Rejected: this completes #1344 (the tag never reaches the owner's metadata), it does not widen
   or narrow what anyone may do.

### Which ownership query

The upstream unit tests in `server/src/services/tag.service.spec.ts` use the shared access mock, whose
`asset.checkOwnerAccess` returns an empty set unless a case says otherwise
(`server/test/repositories/access.repository.mock.ts:30`).

- **A. Reuse `access.asset.checkOwnerAccess` (recommended).** "Own assets" from the existing chunked owner query
  (`access.repository.ts:199-214`), called with `hasElevatedPermission` true so that it is a pure ownership check that
  also counts the owner's Locked and trashed assets. No new query, no `mise sql`. Three upstream unit test cases reach
  `updateTags` without saying who owns the asset; with the empty default they would skip it and fail, so each gets
  one added line stating ownership (see Upstream impact). No existing assertion changes. If the query wrongly returned
  an empty set, the owner's own tag change would not reach `asset_exif` and the sidecar (fails closed: no file written,
  but the owner's metadata misses the change).
- **B. A new fork query for the assets the caller does not own.** For example `access.spaceAsset.checkNotOwned`, with a
  mock default of an empty set, which means "skip nothing", that is upstream's behaviour, so the upstream unit tests
  stay unchanged. Costs: a new repository method with `@GenerateSql`, regenerated query documentation (`mise sql`,
  CI only here), and one added default line in `server/test/repositories/access.repository.mock.ts`, an upstream file
  that already carries the fork's access mocks. If the query wrongly returned an empty set, a non-owner's action would
  write the owner's sidecar again (fails open toward today's behaviour).

Recommendation: A. It adds no query, its test lines make ownership explicit in the cases that depend on it, and its
upstream footprint is three test lines against one mock line plus a generated file for B. The choice is listed as open
question 1.

## Design

### Rule

The owner metadata update (`updateTags`) runs only for assets the caller owns. Because the caller owns every tag they
can change, this is exactly "only when the changed tag belongs to the asset's owner", the only case in which the
owner's tag list can change since #1344.

### Ownership query

A fork helper, for example `ownAssetIds(access, auth, assetIds)` in `server/src/gallery/utils/`, returns the subset of
the given asset ids owned by the caller, through option A above. It is chunked (`@ChunkedSet`), so a rename touching
tens of thousands of assets stays one query per chunk.

### Hooks in `TagService`

- `bulkTagAssets`, `addAssets`, `removeAssets`: compute the caller's own assets once, before the existing loop, over
  the asset ids the method already holds (the permitted ids in `bulkTagAssets`, the requested ids in `addAssets` and
  `removeAssets`, a superset of the changed ones); inside the loop pass that set to `updateTags`. The events stay
  unconditional.
- `updateTags(assetId, ownAssetIds)`: return early when the asset is not in the set.
- `syncAssetTags(auth, assetIds)`: compute the set once, pass it to `updateTags`; the `SidecarWrite` queueing stays for
  every asset. `update` and `remove` pass `auth`.

### Behaviour

- Asset owner's own operation: exactly as today. Exif written, `tags` locked, sidecar written, then extraction.
- Anyone else: no exif write and no lock. The sidecar job still runs, finds nothing locked and returns `Skipped`
  without touching a file. The follow-up extraction still runs, as after every tag operation upstream. It only reads
  the original and the sidecar, rewrites the owner's `asset_exif` row with the values it read, and `applyTagList`
  replaces only the owner's tag links, so the caller's tag link stays. Two consequences, both as after every tag
  operation today:
  - the owner's exif row is re-sent to the owner's clients by the exif sync;
  - the owner receives an `on_asset_update` websocket event (`notification.service.ts:181-195`).
- If another property of the asset is locked for an unrelated reason, the sidecar job writes that property, as today.

## Authorization

No permission changes; every access check is the same. The rule decides only a side effect. Truth table for a photo
of owner O, where O is a member of space S. "Own tag" is a tag the actor owns. "Existing link" means a link of the
actor's own tag on O's photo that is already there. "Skipped" means `PUT /tags/assets` answers 200 and links nothing
for that photo; "no_permission" is the per-id answer of `PUT /tags/{id}/assets`.

| Actor                                   | `PUT /tags/assets` with own tag                   | `PUT /tags/{id}/assets` with own tag          | Untag, rename or delete own tag on an existing link | O's `asset_exif.tags` and lock                                     | File in O's library folder  |
| --------------------------------------- | ------------------------------------------------- | --------------------------------------------- | --------------------------------------------------- | ------------------------------------------------------------------ | --------------------------- |
| O (asset owner)                         | linked (unchanged)                                | linked (unchanged)                            | allowed (unchanged)                                 | updated and `tags` locked, unlocked by the sidecar job (unchanged) | sidecar written (unchanged) |
| Owner of S                              | linked (unchanged, #992)                          | no_permission (unchanged)                     | allowed (unchanged)                                 | unchanged                                                          | none                        |
| Editor of S                             | linked (unchanged, #992)                          | no_permission (unchanged)                     | allowed (unchanged)                                 | unchanged                                                          | none                        |
| Viewer of S                             | skipped (unchanged)                               | no_permission (unchanged)                     | allowed (unchanged)                                 | unchanged                                                          | none                        |
| Partner of O                            | skipped (unchanged)                               | no_permission (unchanged)                     | allowed (unchanged)                                 | unchanged                                                          | none                        |
| Album editor of an album with the photo | skipped (unchanged)                               | no_permission (unchanged)                     | allowed (unchanged)                                 | unchanged                                                          | none                        |
| Album viewer of an album with the photo | skipped (unchanged)                               | no_permission (unchanged)                     | allowed (unchanged)                                 | unchanged                                                          | none                        |
| Shared link session                     | 403 over HTTP; skipped at the service (unchanged) | 403 over HTTP; 400 at the service (unchanged) | 403 over HTTP; 400 at the service (unchanged)       | unchanged                                                          | none                        |
| Non-member                              | skipped (unchanged)                               | no_permission (unchanged)                     | allowed (unchanged)                                 | unchanged                                                          | none                        |
| Server admin, not a member              | skipped (unchanged)                               | no_permission (unchanged)                     | allowed (unchanged)                                 | unchanged                                                          | none                        |

Only the last two columns are new: for every row except O they were "updated and locked" and "sidecar written" before
this change, wherever the actor's action reached O's photo.

## Compatibility

| Pairing                                   | What it sees                    |
| ----------------------------------------- | ------------------------------- |
| Web, any                                  | unchanged; served by the server |
| Gallery app, any version                  | unchanged; no API change        |
| Stock Immich app on a Gallery server      | unchanged                       |
| Stock Immich server on a Gallery database | nothing stored by this change   |

## Upstream impact

Measured with `git diff --numstat` against the tag `v4.0.1`.

| File                                      | Before   | With this change | Change   |
| ----------------------------------------- | -------- | ---------------- | -------- |
| `server/src/services/tag.service.ts`      | +5 / −3  | +24 / −12        | +19 / −9 |
| `server/src/services/tag.service.spec.ts` | +24 / −4 | +27 / −4         | +3 / −0  |

- `tag.service.ts`: one import of the fork helper; one added line before the loops in `bulkTagAssets`,
  `bulkUntagAssets`, `addAssets` and `removeAssets`, and the existing `updateTags` call in each changed to pass the set;
  `updateTags` with a changed signature and one early return; `syncAssetTags` with a changed signature, one added line
  and the changed `updateTags` call; its two callers changed to pass `auth`.
- `tag.service.spec.ts`: three added lines, one each in "should update a tag", "should remove a tag" and "should accept
  accept ids that are tagged and reject the rest":
  `mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set(['asset-1']))`. Why: these cases run `updateTags` for
  `asset-1` but never state who owns `asset-1`; with option A the default empty owner set would make the code skip the
  write. The first two assert the exif write and would fail without the line; the third asserts only the removal and
  gets the line so that it still exercises the owner's path. No existing assertion changes. The other cases already
  state ownership or never reach `updateTags`. The fork test `server/src/gallery/utils/tag-bulk-feedback.spec.ts` states
  ownership in every case.

A smaller footprint in `tag.service.ts` is possible by moving the loops into a fork helper that takes `updateTags` as a
callback, but that moves upstream's loop bodies out of the file, which the project avoids for rebase safety.

## Switch-back

Nothing is stored. A stock Immich server writes the sidecar again on every tag operation.

## Performance

- One extra chunked ownership query per request (per chunk for large renames).
- Fewer writes: no exif upsert for assets the caller does not own.
- The sidecar job and the extraction still run per affected asset, as today.

## Security and privacy

- No access changes; the helper only classifies assets the caller already passed the existing checks for.
- Another user's action no longer creates or rewrites files in the owner's library folder.
- Known limit: a sidecar that already carries another user's tag value from before #1344 is not cleaned up when that
  user removes their tag; extraction turns such a value into an owner tag, as it does today.

## Testing

- Medium, fork file `server/test/medium/specs/gallery/tag-non-owner-owner-metadata.medium.spec.ts`, modelled on
  `tag-owner-tree-matrix.medium.spec.ts`. Actors: every row of the Authorization table. Operations: the five covered
  operations, each with the actor's own tag on O's photo; where the actor cannot create the link, it is seeded directly
  as an existing link. Expectations are the table written out cell by cell. Per cell it checks the response, then O's
  `asset_exif.tags` and `lockedProperties`; runs the real `handleSidecarWrite` and expects `Skipped` for every non-owner
  cell (storage mocked, no file written); then runs the real extraction and checks that the actor's tag link is still
  on the photo. The shared link row is checked at the service (skipped for `PUT /tags/assets`, 400 from
  `requireAccess` for the others) and once over HTTP in the API e2e test, where the route guard answers 403. The grid is compared with `toEqual` against the literal table
  (CI does not write new snapshots). Mutation-checked once in CI with the ownership check in `TagService.updateTags`
  removed: the 27 non-owner cells that reach O's photo and the grid failed, each finding `tags` locked, the sidecar
  job `success` and a sidecar file; O's cells and the shared link cells stayed green.
- Unit: the fork helper; the three upstream cases with their added ownership line; fork unit tests that a non-owner's
  `removeAssets`, `bulkUntagAssets` and rename skip `upsertExif` but still emit `AssetUntag` or queue `SidecarWrite`.
  The medium matrix does not run `bulkUntagAssets`; it shares `updateTags` and the owned set with `removeAssets`.
- Unchanged and green: the upstream medium test "should sync renamed tags and descendants to the exif table"
  (`server/test/medium/specs/services/tag.service.spec.ts:61-88`), the #1344 matrix, the access and RBAC oracles.

## Documentation

None user-facing. The code comment on the hook points to this design.

## Open questions

1. Which ownership query: option A (existing owner check, three added lines in the upstream unit test file) or option
   B (a new fork query whose default mock keeps the upstream unit tests unchanged, plus a mock default and regenerated
   query documentation)? This design recommends A.
2. Is it acceptable that the extraction after a sidecar job still runs for an asset whose metadata did not change,
   re-sending the owner's exif row and an `on_asset_update` event to the owner, or should a later change skip the
   sidecar job when nothing is locked?
3. Should the owner's own tag operations stop writing sidecars into external libraries, for example behind an admin
   setting? This design leaves them as in Immich.
4. Duplicate resolution copies tag values of every asset in the group into the kept assets' exif and sidecar
   (`server/src/services/duplicate.service.ts:200-224`). Should that follow the same owner rule in a separate change?
