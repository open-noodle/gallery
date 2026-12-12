# Remove your own tag from a photo you do not own

Status: design, 2026-12-12. Base: `main` at `bc906bc646f` with commits A
(`specs/2026-12-11-tag-non-owner-owner-metadata-design.md`) and B (`specs/2026-12-12-tag-picker-own-tag-design.md`) of
this PR on top; every path and line below refers to that state. Upstream reference: Immich `v3.4.2`
(`branding/config.json` `upstream.version`), diffs measured against the tag `v3.4.2`.

## Summary

A space Owner or Editor who put their own tag on a member's photo cannot take it off again in the web: the detail
panel shows the remove control only to the photo's owner, because the client cannot tell the caller's tags from other
users' tags. The server already lets a tag's owner unlink it from any photo. The single-photo response now carries
`removableTagIds`, the ids of the tags on the photo that the caller owns, computed per reader in the existing fork
overlay of `GET /assets/{id}`, and the detail panel shows the remove control exactly on those tags. The photo owner no
longer sees a remove control on other users' tags, which fails today. No permission, stored data or upstream query
changes; one optional response field and one changed line in an upstream component.

## Problem

1. **A non-owner cannot remove their own tag in the web.** `DetailPanelTags.svelte:76` renders the remove control only
   when `isOwner`. Its Props comment (`:18-28`) records why: removal would succeed for the caller's own tag, but
   `TagResponseDto` has no owner field (`server/src/dtos/tag.dto.ts:51-63`), so the client cannot tell which tags are
   the caller's.
2. **The server already allows it.** `TagService.removeAssets` (`server/src/services/tag.service.ts:141-161`) requires
   `Permission.TagAsset` on the tag (`:142`), which only the tag's owner holds (`server/src/utils/access.ts:339-343`),
   and then unlinks every requested photo the tag is on, without a check on the photo
   (`canAlwaysRemove: Permission.TagDelete`, `server/src/utils/asset.util.ts:75-87`). Since commit A this writes nothing
   into the photo owner's metadata or library folder (`tag.service.ts:150-157`).
3. **The photo owner sees a control that fails.** On another user's tag the owner's request fails `TagAsset`, and the
   web does not evaluate the per-id answer (`removeTag`, `web/src/lib/utils/asset-utils.ts:32-48`; the panel reloads
   the photo, `DetailPanelTags.svelte:44-49`), so nothing visible happens.

Today's workaround for a space Editor is to delete the whole tag in the tag explorer, which removes it from every photo.

## Goals and non-goals

Goals:

1. On a photo they can see, a user sees a remove control exactly on the tags they own; using it removes that tag from
   that photo only.
2. The client learns which tags are the caller's from the server, per reader, and the response never says who owns any
   other tag.
3. Nothing is written into the photo owner's metadata or library folder (commit A).
4. Additive API only; stock and older clients keep working, and the web keeps today's behaviour when the field is
   absent.

Non-goals:

1. The photo owner removing other users' tags from their photo (open question 1).
2. Bulk removal, the tag explorer (commit D), search.
3. Mobile. The app shows a remove control only on photos the user owns, on every tag (`UntagAction` with
   `ownedAssetsActionProvider`, `mobile/lib/presentation/actions/tag.action.dart:11-22`,
   `mobile/lib/presentation/widgets/asset_viewer/asset_details/tag_details.widget.dart:85-88`); its control on another
   user's tag fails as on the web today. A later change.
4. Marking other users' tags in the detail panel.

## Current state

| Step                   | Code                                                                                             | Behaviour                                                                                          |
| ---------------------- | ------------------------------------------------------------------------------------------------ | -------------------------------------------------------------------------------------------------- |
| Tags on a photo        | `AssetService.get`, `server/src/services/asset.service.ts:87`; `withTags`, `server/src/utils/database.ts:403-411` | every tag on the photo, of every user, as `TagResponseDto` without an owner                         |
| Fork overlay           | `applyAssetResponseOverlay`, `server/src/gallery/utils/asset-response-overlay.ts:32-107`          | adds `canEdit` (`:103-106`) and space fields; a shared link session gets only the Spatial Scene fields (`:48-52`) |
| Remove control         | `DetailPanelTags.svelte:76`                                                                      | on every tag for the photo owner, on none for anyone else                                          |
| Tag section visibility | `DetailPanelTags.svelte:68`                                                                      | hidden on a shared link page; shown to the owner, to an editor, and to any reader when the photo has tags (#796) |
| Remove request         | `removeTag`, `asset-utils.ts:32-48` → `DELETE /tags/{id}/assets`                                 | per-id answer not evaluated; the panel reloads the photo                                           |
| Server removal         | `tag.service.ts:141-161`, `asset.util.ts:75-87`                                                  | the tag's owner unlinks it from any photo it is on; anyone else gets 400                           |
| Tag owner check        | `TagAccess.checkOwnerAccess`, `server/src/repositories/access.repository.ts:687-705`             | `SELECT id FROM tag WHERE id IN (...) AND userId = $1`, chunked (`@ChunkedSet`)                    |

## Options considered

1. **`removableTagIds` on the single-photo response (chosen, variant R).** Computed per reader in the overlay that
   already computes `canEdit`, so it costs no upstream query and tells each reader only about their own tags.
2. **An owner field on `TagResponseDto` (variant O).** Rejected after checking the code:
   - The tag owner is not in the data the mapper sees. The type `Tag` has no `userId` (`server/src/database.ts:98-105`)
     and `columns.tag` does not select it (`database.ts:428`). `columns.tag` feeds `TagRepository.get`, `getByValue` and
     `getAll` (`tag.repository.ts:33`, `:40`, `:75`), `withTags`, duplicates (`duplicate.repository.ts:67`, `:138`) and
     stacks (`stack.repository.ts:43`). The field would need two more lines in the upstream `database.ts` and would
     change the generated query documentation in `asset.repository.sql`, `duplicate.repository.sql`,
     `tag.repository.sql` and `stack.repository.sql` (nine select lists).
   - It would disclose who tagged a photo to readers outside the space. `GET /assets/{id}` lists every tag on the photo
     to any reader (#796), including a partner or an album member who is not in the space, and `GET /users/{id}`
     resolves any user id to a name and email for any logged-in user (`server/src/controllers/user.controller.ts:198-206`,
     `server/src/services/user.service.ts:104-107`). Space members already see each other's ids
     (`GET /shared-spaces/{id}/members`), readers outside the space do not.
3. **Try the removal and hide the control on failure.** Shows controls that fail first; rejected.
4. **Also let the photo owner remove any tag from their photo, and report all tags as removable to them.** A wider
   permission and a separate decision (open question 1); left out.

## Design

### Server

`server/src/gallery/utils/removable-tag-ids.ts` (new fork file):

```ts
export const resolveRemovableTagIds = async (
  access: AccessRepository,
  auth: AuthDto,
  tags: Pick<TagResponseDto, 'id'>[] | undefined,
): Promise<string[]> => {
  const tagIds = (tags ?? []).map(({ id }) => id);
  if (tagIds.length === 0) {
    return [];
  }
  const own = await access.tag.checkOwnerAccess(auth.user.id, new Set(tagIds));
  return tagIds.filter((id) => own.has(id));
};
```

The answer keeps the order of `data.tags`. The photo owner gets only their own tags, like everyone else.

`server/src/gallery/utils/asset-response-overlay.ts` (fork file): one line after `data.canEdit` (`:106`),
`data.removableTagIds = await resolveRemovableTagIds(deps.access, auth, data.tags);`, its import, and the overlay's doc
comment names the field. The line sits after the shared link return (`:50-52`), so a shared link session never gets the
field.

`server/src/gallery/dtos/asset-response.dto.ts` (fork file): `GalleryAssetResponseExtension` gains

```ts
removableTagIds: z
  .array(z.string())
  .optional()
  .describe(
    'IDs of the tags on this asset that the caller owns and so may remove from it. Present only on single-asset reads outside shared links; absent from list responses.',
  ),
```

Upstream's `AssetResponseSchema` already spreads the extension (`server/src/dtos/asset-response.dto.ts:117`), so the
upstream DTO file does not change. OpenAPI (`open-api/immich-openapi-specs.json`) and the TypeScript SDK
(`packages/sdk/src/fetch-client.ts`) are regenerated; the Dart client is generated at build time and not committed.

Name: `removableTagIds` follows the fork's single-read fields on the same response (`canEdit`, `resolvedSpaceId`): it
says what the client may do, not who owns what.

### Web

`web/src/lib/components/asset-viewer/DetailPanelTags.svelte` (upstream file), one changed line at `:76`:

```svelte
onClose={(asset.removableTagIds?.includes(tag.id) ?? isOwner) ? () => handleRemove(tag.id) : undefined}
```

With the field the control follows it; without it (a list surface or an older server) today's `isOwner` stays. No
helper: the condition is one expression and a fork helper would add an import line to the upstream file. The Props
comment at `:18-28` and the template comment above the section (`:62-67`), both fork text, are rewritten to say that
removal follows `removableTagIds`. After a removal or
an added tag the panel reloads the photo (`:44-55`), so the field is current.

### Behaviour

Example: E is an Editor of space S and put E's own tag `Wedding` on O's photo; O's tag `Holiday` is on it too. E sees a
remove control on `Wedding` and none on `Holiday`; removing it unlinks E's tag from this photo only, E's tag stays in
E's tag list, and O's metadata and library folder are untouched (commit A). O sees a remove control on `Holiday` and
none on `Wedding`. Admin: nothing. Mobile: unchanged.

## Authorization

No permission changes; the server's answers to `DELETE /tags/{id}/assets` are the same. The field reports a fact the
server already acts on (the caller owns the tag). Truth table for a photo of owner O, where O is a member of space S,
with O's own tag and, where stated, a link of the actor's own tag on the photo ("own tag"; for actors who cannot create
one, a link left from an earlier role). "Another user's tag" is any tag on the photo the actor does not own. Today, then
with this change.

| Actor                                   | `removableTagIds`                    | Control on own tag | Control on another user's tag | Server on own tag | Server on another user's tag |
| --------------------------------------- | ------------------------------------ | ------------------ | ----------------------------- | ----------------- | ---------------------------- |
| O (photo owner)                         | O's own tags on the photo            | yes, yes           | yes (fails), no               | removed           | 400 (unchanged)              |
| Owner of S                              | the actor's own tags on the photo    | no, yes            | no, no                        | removed           | 400 (unchanged)              |
| Editor of S                             | the actor's own tags on the photo    | no, yes            | no, no                        | removed           | 400 (unchanged)              |
| Viewer of S                             | the actor's own tags on the photo    | no, yes            | no, no                        | removed           | 400 (unchanged)              |
| Partner of O                            | the actor's own tags on the photo    | no, yes            | no, no                        | removed           | 400 (unchanged)              |
| Album editor of an album with the photo | the actor's own tags on the photo    | no, yes            | no, no                        | removed           | 400 (unchanged)              |
| Album viewer of an album with the photo | the actor's own tags on the photo    | no, yes            | no, no                        | removed           | 400 (unchanged)              |
| Shared link session                     | absent                               | no, no             | no, no                        | 403 (route guard) | 403 (route guard)            |
| Non-member                              | n/a, cannot read the photo           | n/a                | n/a                           | removed           | 400 (unchanged)              |
| Server admin, not a member              | n/a, cannot read the photo           | n/a                | n/a                           | removed           | 400 (unchanged)              |

Basis: the control is in the tag section, which a shared link page hides (`DetailPanelTags.svelte:68`), and the overlay
returns before `canEdit` for a shared link session (`asset-response-overlay.ts:50-52`). A non-member and an admin who
is not a member cannot read the photo (`AssetService.get` requires `AssetRead`), but upstream lets them unlink their
own tag from it if a link exists (`asset.util.ts:83-87`); that path is unchanged. The server columns hold for every
row whether or not the web shows the control.

The change narrows the photo owner's control and widens no permission, so it ships on by default.

## Compatibility

| Pairing                         | What it sees                                                                                               |
| ------------------------------- | ---------------------------------------------------------------------------------------------------------- |
| Web, any                        | same version as the server that serves it                                                                  |
| Gallery app, any version        | the field in `GET /assets/{id}`, ignored: the generated Dart `fromJson` reads known keys only              |
| Stock Immich app                | the same, ignored (same generator template)                                                                |
| Stock Immich server on the data | nothing stored, nothing to see                                                                             |
| Web on a server without it      | not possible; would fall back to `isOwner` (today's behaviour)                                             |

The Dart check: the generated model reads each property by key and builds the object from those reads only
(read in the generated `TagResponseDto.fromJson`; every model, `AssetResponseDto` included, comes from the same
generator template, patched by `open-api/templates/mobile/serialization/native/native_class.mustache.patch`, which
upstream also uses). An unknown key is never read; for the stock app this is inferred from the shared template. The app reads tags on a photo from `GET /assets/{id}`
(`mobile/lib/repositories/asset_api.repository.dart:76-78`), so the field reaches it and is ignored. No sync stream
carries tags (`SyncEntityType` in `server/src/enum.ts` has no tag type).

## Upstream impact

Measured with `git diff --numstat` against the tag and against the base.

| File                                                         | Base vs tag | With this change vs tag | Change vs base | What changes                                                                                    |
| ------------------------------------------------------------ | ----------- | ----------------------- | -------------- | ----------------------------------------------------------------------------------------------- |
| `web/src/lib/components/asset-viewer/DetailPanelTags.svelte` | +68 / −10   | +68 / −10               | +11 / −11      | the `onClose` condition at `:76`, a line the fork already changed; the fork comments rewritten |
| `server/src/dtos/asset-response.dto.ts`                      | +17 / −3    | +17 / −3                | none           | none; the fork extension is already spread                                                      |
| `docs/docs/features/tags.md`                                 | +1 / −1     | +3 / −1                 | +2             | the shared space paragraph (commits B and C)                                                    |
| `open-api/immich-openapi-specs.json`                         | generated   | generated               | +7             | the optional field                                                                              |
| `packages/sdk/src/fetch-client.ts`                           | generated   | generated               | +2             | the optional field                                                                              |

Fork files: `server/src/gallery/utils/removable-tag-ids.ts` and its spec (new),
`server/src/gallery/utils/asset-response-overlay.ts` and `server/src/gallery/dtos/asset-response.dto.ts` (changed), the
medium test below (new), `web/src/lib/components/asset-viewer/DetailPanelTags.spec.ts` (changed). No migration, no
change to `scripts/revert-to-immich.sql`, `gallery-upstream-fks.json`, i18n or mobile.

## Switch-back

Nothing is stored; the field is computed on each read. Nothing to revert.

## Performance

One query per `GET /assets/{id}` for a logged-in reader outside a shared link, and only when the photo has tags
(`resolveRemovableTagIds` returns without a query otherwise): `TagAccess.checkOwnerAccess`, a primary key lookup on
`tag.id` for the photo's tag ids, filtered by `userId`. It is chunked by `@ChunkedSet` at 65,500 ids per statement
(`DATABASE_PARAMETER_CHUNK_SIZE`, `server/src/decorators.ts:31`), so a photo with N tags costs one statement up to that
size and reads N index entries; real photos carry a handful of tags. List endpoints are not affected: the overlay runs
only on the single read.

## Security and privacy

The field tells a reader which tags on the photo are their own, which they can already work out from their own tag list.
It says nothing about who owns any other tag, so readers outside a space learn nothing new about who tagged the photo
(see option 2). Shared link sessions do not get it.

## Testing

1. Server unit, `server/src/gallery/utils/removable-tag-ids.spec.ts`: an empty tag list makes no query; only the
   caller's own tags are returned, in the order of the photo's tags; the photo owner gets only their own tags; the
   owner check is called with the caller's id and the photo's tag ids.
2. Overlay unit (the existing overlay spec, fork file): the field is set for a logged-in reader and absent for a shared
   link session.
3. Medium, `server/test/medium/specs/gallery/tag-removable-ids.medium.spec.ts` (fork test file, AGENTS.md rule 7 shape):
   the ten actors of this design's table over O's photo in S with O's tag and the actor's own tag linked; per actor it
   runs the real `AssetService.get` and records `removableTagIds` (or the read error), then the real
   `TagService.removeAssets` for the actor's own tag and for O's tag and records the per-id answer or the error, and
   reads the `tag_asset` rows afterwards so a refused removal leaves the link. The grid is compared with `toEqual`
   against the literal table written in the test. Mutation-checked once in CI with the owner filter in
   `resolveRemovableTagIds` removed: 8 tests failed, the 7 actors who can read the photo (each now reporting the other
   users' tags as removable) and the grid; the shared link, non-member and admin non-member rows stayed green.
4. Web component, `DetailPanelTags.spec.ts` (fork file): with `removableTagIds` the control appears exactly on the
   listed tags, for the owner and for a non-owner editor; an empty list shows no control, also to the owner; without the
   field the owner keeps a control on every tag and a non-owner gets none (fallback).
5. Unchanged and green: commit A's matrix, whose untag column already covers the server side of removing one's own tag.

## Documentation

`docs/docs/features/tags.md`, the shared space paragraph added in commit B: one sentence that you can remove your own
tags from such a photo, and only your own.

## Open questions

1. Should the photo owner be able to remove other users' tags from their own photo, in a separate change, for
   example behind an admin setting?
2. For the tag explorer (commit D): should it get its owner information only for `GET /tags`, for example a
   per-reader field on that list, rather than an owner id on every `TagResponseDto`?
