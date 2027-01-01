# The tag explorer groups tags of the same value and offers edits only on your own tag

Status: implemented; design of 2026-12-12, revised 2026-12-13 for #1398. Base: `main` at `b586cb20a15` (which includes
#1398, the tag owner in `GET /tags`) with commits A (`specs/2026-12-11-tag-non-owner-owner-metadata-design.md`), B
(`specs/2026-12-12-tag-picker-own-tag-design.md`) and C (`specs/2026-12-12-tag-remove-own-on-others-photo-design.md`)
of this PR on top; every path and line below refers to that state, except under "Upstream impact", which was measured
again after the move to Immich `v4.0.1`.

## Summary

Since #647 the tag explorer lists the caller's own tags and every tag on a photo the caller sees through a space, and
since commit B equal values from different users are common. The explorer then shows one node for the value whose id is
whichever tag came last, shows only that tag's photos, and offers rename, recolour and delete on it even when it is
another user's tag, which the server refuses. With this change the explorer keeps one node per full value, opening it
shows the photos of every visible tag of that value, and rename, recolour and delete appear only when the caller owns a
tag of that value and act on that tag. The explorer sends every id of the value it already has from `GET /tags` in the
timeline's existing `tagIds` field, so the photos need no server change, and it tells the caller's own tags by the
`ownerId` that `GET /tags` carries since #1398. Web only: no server, API, permission or stored data change, and no
change to `tree-utils.ts`, `tag.service.ts` or the `+page.ts` loader.

## Problem

1. **One node, random winner.** The explorer builds its tree with `TreeNode.fromTags`
   (`web/src/lib/utils/tree-utils.ts:33-42`): one node per path, and the `id` and `color` of the last tag read overwrite
   the earlier ones. `GET /tags` (`TagService.getAll`, `server/src/services/tag.service.ts:28-31`) returns the caller's
   tags plus every tag directly linked to a photo the caller sees through a space (`TagRepository.getAll` and
   `ownedOrSpaceAccessible`, `server/src/repositories/tag.repository.ts:71-94`), ordered by value only (`:77`). With
   equal values the order is not defined, so which tag the node stands for is not either.
2. **Only that tag's photos.** The page asks the timeline for the node's single `tagId`
   (`web/src/routes/(user)/tags/[[photos=photos]]/[[assetId=id]]/+page.svelte:54-60`). The server checks it
   (`requireTimelineTagAccess`, `server/src/gallery/utils/timeline-tag-access.ts:14-25`), folds it into `tagIds`
   (`server/src/gallery/utils/timeline-scope.ts:78-79`) and filters on that id and its children
   (`withAnyTagId`, `server/src/gallery/utils/time-bucket-filter.ts:267`; `server/src/utils/database.ts:420-428`).
   Photos carrying another user's tag of the same value are missing.
3. **Edits offered on other users' tags.** `getTagActions` (`web/src/lib/services/tag.service.ts:12-34`) offers rename
   and recolour (`TagEditModal`, `PUT /tags/{id}`, `:54-71`) and delete (`DELETE /tags/{id}`, `:73-98`) on every node
   except the root (`:22`, `:29`). On another user's tag the server refuses (`Permission.TagUpdate` and `TagDelete` are
   tag-owner only, `server/src/utils/access.ts:339-343`) and the web shows the generic `errors.something_went_wrong`.

Example: E is an Editor of space S; E and the owner O of a photo in S both have a tag `Wedding`. E opens the tag
explorer and `Wedding`: depending on the order, E sees the photos of E's tag or of O's tag, never both. Renaming
`Wedding` works when the node happens to carry E's tag and fails otherwise.

## Goals and non-goals

Goals:

1. One node per full value in the explorer tree, at every level of the hierarchy.
2. Opening a value shows every photo the caller can see on that page that carries any tag of that value the caller can
   see.
3. Rename, recolour and delete only when the caller owns a tag of that value, acting on that tag.
4. No user id leaves the server beyond what `GET /tags` returns since #1398, and no photo or tag becomes visible that is
   not visible today.

Non-goals:

1. The tag suggestions of the search and filter panel (`getAccessibleTags`,
   `server/src/gallery/repositories/filter-suggestion.repository.ts:432-460`), which list one entry per tag (open
   question 3).
2. Mobile: the app has no tag explorer (tag lists only in the tag picker, `mobile/lib/widgets/common/tag_picker.dart:87`,
   and the search sheet, `mobile/lib/gallery/search/widgets/search_sheets.widget.dart:1017-1029`).
3. Editing or deleting other users' tags; merging tags of different users into one tag.
4. Marking values that hold only other users' tags (open question 2).

## Current state

| Step              | Code                                                                                         | Upstream or fork                         | Behaviour                                                                 |
| ----------------- | -------------------------------------------------------------------------------------------- | ---------------------------------------- | ------------------------------------------------------------------------- |
| Load              | `+page.ts:11`                                                                                | upstream, identical to the tag           | `GET /tags`                                                               |
| Owner             | `TagService.getAll`, `server/src/services/tag.service.ts:28-31`; `TagRepository.getAll`, `server/src/repositories/tag.repository.ts:75` | upstream file, fork line (#1398)         | every listed tag carries `ownerId` (optional field, `server/src/gallery/dtos/tag.dto.ts:7-14`); other endpoints do not |
| Tree              | `+page.svelte:46`, `TreeNode.fromTags`, `tree-utils.ts:33-42`                                | page upstream (+35 / −2 vs tag); tree upstream, identical | one node per path; last tag wins `id` and `color`                         |
| Photos            | `+page.svelte:54-60`                                                                         | fork lines in the upstream page          | timeline with `tagId`, `withSharedSpaces`, `visibility: timeline`         |
| Tag check         | `timeline-tag-access.ts:14-25`; `access.sharedSpace.checkTagAccess`, `server/src/gallery/repositories/access.repository.ts:522-540` | fork                                     | own tag (`TagRead`) or a tag linked to a photo shared with the caller through a space |
| Fold and filter   | `timeline-scope.ts:78-79`, `time-bucket-filter.ts:267`                                       | fork                                     | `tagId` becomes `tagIds = [tagId]`; any of these tags or their children    |
| Actions           | `+page.svelte:109`, `getTagActions`, `tag.service.ts:12-34`                                  | service upstream, identical              | create always; edit and delete on every non-root node                     |
| After an edit     | `+page.svelte:89-107`                                                                        | upstream                                 | rename navigates to the new value, delete to the parent; both reload `GET /tags` |
| Create            | `TagCreateModal.svelte:17-21` → `handleCreateTag`, `PUT /tags`                               | upstream, identical                      | creates the caller's own tag under the node's path; uses no tag id         |

Facts that shape the design:

- **The timeline already accepts several tag ids.** The fork's `tagIds` query field (`server/src/gallery/dtos/time-bucket.dto.ts:40-43`)
  means "any of these tags". It is not access checked, by design: "The filter panel's `tagIds` are not checked: they
  carry partner and album tags, and the bucket query confines them to assets the caller can see"
  (`timeline-tag-access.ts:6-13`). The web `TimelineManager` options accept it.
- **Only the explorer sends `tagId`.** In the web it is set only at `+page.svelte:56`; the command palette uses
  `tagIds` (`web/src/lib/managers/global-search-manager.svelte.ts:1754-1760`); the app sends no `tagId` to the
  timeline.
- **`TreeNode` and `fromTags`.** `fromTags` is used only by the explorer; `fromPaths` serves the folder view
  (`web/src/lib/queries/view.query.ts:6`). The tree components (`Tree`, `TreeItems`, `TreeItemThumbnails`,
  `TreeBreadcrumbs`) read `path`, `value`, `id`, `color` and `hasAssets` from the node.
- **Hierarchy.** Nodes are keyed by full path, so grouping by value already holds at every level; only `id` and `color`
  are overwritten. A parent node gets an id only when a tag of exactly that path is in `GET /tags`. `GET /tags` lists
  another user's tag only when it is linked directly to a space photo (`tag.repository.ts:85-92` joins `tag_asset` on the
  tag itself), so another user's parent tag whose photos all sit under a child is not listed.
- **Unique key.** `tag` is unique on `(userId, value)` (`server/src/schema/tables/tag.table.ts:17`), so a lookup by
  `userId` uses that index; there is no index whose first column is `value`.

## Options considered

Part 1, the photos of all tags of a value:

1. **P1b, the web sends every id of the value in the existing `tagIds` field (chosen).** The explorer already holds
   every id of the value from `GET /tags`, which lists exactly the tags the caller may see. The timeline accepts several
   ids (`server/src/gallery/dtos/time-bucket.dto.ts:40-43`), includes each id's children the same way it does for
   `tagId`, and confines the result to photos the caller can see. No server change, no new query, nothing to measure.
2. **P1a, widen `tagId` on the server in the fork timeline scope.** Rejected. It needs a new fork repository method that
   looks up the tags of the same value; `tag` has no index with `value` first (its unique key is `(userId, value)`,
   `server/src/schema/tables/tag.table.ts:17`), so every timeline request with a `tagId` would scan `tag`, and it would
   repeat on the server a list the client already has. The timeline's `tagIds` field makes the server change unnecessary.

Part 2, which tags are the caller's:

1. **Use `ownerId` from `GET /tags` (chosen).** Since #1398 (fixing #915) every tag in `GET /tags` carries the id of
   its owner (`TagService.getAll`, `server/src/services/tag.service.ts:30`, reading `tag.userId` in
   `TagRepository.getAll`, `server/src/repositories/tag.repository.ts:75`). The explorer compares it with the logged-in
   user's id. No server change, no extra request.
2. **P2a, a fork endpoint `GET /tags/own` with the caller's own tag ids.** Superseded by #1398: it would return
   information the explorer already receives in `GET /tags`, at the cost of a fork controller, service, repository, DTO
   and an extra request. An earlier version of this design chose it before #1398 was merged.
3. **P2b, a per-reader boolean on `TagResponseDto`.** Superseded the same way: `ownerId` answers the question.
4. Commit C keeps its own per-reader field (`removableTagIds` on `GET /assets/{id}`), because `ownerId` is set only in
   `GET /tags`; tags in asset responses carry no owner.

## Design

### Timeline request (P1b): `tagId` and `tagIds` together

The page sends both fields: `tagId` stays the node's id (the caller's own tag of the value when there is one, see Web),
and `tagIds` carries every id of the value from `GET /tags`, the node's id included. What the server and the web then
do, checked in the code:

1. **Filter and children: unchanged rule.** Today `tagId` is folded into `tagIds = [tagId]` only when no `tagIds` are
   sent (`server/src/gallery/utils/timeline-scope.ts:78-79`), then deleted (`:88`), and the bucket list and every
   bucket filter on `tagIds` through `withAnyTagId` (`server/src/gallery/utils/time-bucket-filter.ts:267`,
   `server/src/repositories/asset.repository.ts:949`, `:986`). `withAnyTagId` matches a photo whose tag is any of the
   ids or a descendant of one through `tag_closure` (`server/src/gallery/utils/database.ts:69-79`). So the node `A`
   shows the photos of every listed `A` and of their children, exactly as one `A` does today. Another user's `A` that is
   not itself linked to a photo the caller sees is not in `GET /tags`; its children's photos then appear under `A/B` but
   not under `A`, as today.
2. **Access check: kept.** `requireTimelineTagAccess` runs on `tagId` (`server/src/services/timeline.service.ts:96-98`),
   so the node's id is still checked and an unknown or deleted id still answers 400 as today. The other ids are not
   checked, as for every `tagIds` request (`server/src/gallery/utils/timeline-tag-access.ts:10-12`); an unknown one
   matches nothing.
3. **Scope: unchanged.** `withSharedSpaces` and `visibility` stay in the options (`+page.svelte:54-60`); the tag filter
   is one more condition on the photos the caller's timeline returns.
4. **Updates in the open view: any tag of the value counts.** `TimelineManager.isExcluded`
   (`web/src/lib/managers/timeline-manager/timeline-manager.svelte.ts`) decides whether a new or changed photo belongs
   to the view. Upstream compares the photo's tags with the option's `tagId` only. The changes come from the socket and
   from the web itself: marking a photo as a favorite in the viewer, editing it or rotating it emits `AssetUpdate` with
   the full asset, its tag ids included, for every reader who may do so. With `tagId` alone, a photo that carries only
   another user's tag of the value would therefore leave the view on such a change until the page reloads. So the line
   asks `carriesAnyTag` whether the photo carries `tagId` or one of `tagIds`. It still applies only when `tagId` is set,
   which only the explorer does: the views that send `tagIds` alone (the filter panel) keep ignoring tags here, a
   timeline with `tagId` alone behaves as upstream's, and a photo that comes without tags, as from a bucket, stays.
   Unchanged and as upstream: a photo that carries only a child tag (`A/B`, viewed under `A`) leaves the view on such a
   change until the page reloads, because the web compares ids and does not know the children.
5. **Asset viewer navigation, bucket counts, URL.** Navigation inside the page walks the assets the timeline loaded,
   and the counts come from the same filtered bucket query, so both follow the widened set. The page URL keeps only the
   path (`?path=`, `+page.ts:14`); the ids are recomputed from `GET /tags` on every load, so a deep link opens the
   current set.
6. **Query length.** The SDK repeats the parameter per id (`tagIds=<id>&tagIds=<id>`, oazapfts `explode`), 44 bytes
   per id. By calculation, not measured: a request line limit of 8 KiB, common in proxies, is reached at about 180 ids,
   and Node's default limit of 16 KiB for the request line and headers together at roughly 330. The count is bounded by
   the number of users whose tag of the value is on a photo the caller sees; a known limit, not handled.
7. **Shared links.** The explorer route needs a logged-in user (`authenticate`, `+page.ts:8`); a shared link session
   has no tag explorer.

### Web

`web/src/lib/gallery/utils/tag-explorer.ts` (new fork file):

1. `ownTagIds(tags)`: the ids of the tags whose `ownerId` is the logged-in user's (`authManager`). A tag without
   `ownerId` (a server before #1398) counts as not the caller's, so edits stay hidden (fail closed); nobody logged in
   gives an empty set.
2. `orderForExplorer(tags, ownIds)`: returns the tags so that, within each value, the caller's own tag comes last and
   the others keep their server order, reversed. Passed to the unchanged `TreeNode.fromTags`, whose last write wins, the
   node then carries the caller's own id and colour when there is one, and otherwise the first other tag's id and
   colour in the server's order.
3. `explorerTagActions(actions, node, ownIds)`: returns `{ Create, Update, Delete }` with `Update` and `Delete` offered
   only when `node.id` is one of `ownIds`; `Create` unchanged.
4. `tagIdsOfValue(tags, path)`: every id in `tags` whose value equals `path`, in the server's order; empty for a path no
   listed tag has.
5. `carriesAnyTag(photoTagIds, { tagId, tagIds })`: whether the photo carries `tagId` or one of `tagIds`.

`web/src/lib/managers/timeline-manager/timeline-manager.svelte.ts` (upstream file with fork lines), the hook: one import
and the tag line of `isExcluded`, which calls `carriesAnyTag` in place of `includes` (see "Timeline request", 4).

`web/src/routes/(user)/tags/[[photos=photos]]/[[assetId=id]]/+page.svelte` (upstream file with fork lines), the
hooks:

1. One namespace import of the helpers (`import * as tagExplorer`).
2. `const ownIds = $derived(tagExplorer.ownTagIds(tags));`, so it follows every reload of `GET /tags` after a rename,
   delete or create (`:89-91`).
3. `:46` `TreeNode.fromTags(tags)` becomes `TreeNode.fromTags(tagExplorer.orderForExplorer(tags, ownIds))`.
4. In the timeline options (`:54-60`), next to `tagId: tag?.id`, one added line
   `tagIds: tagExplorer.tagIdsOfValue(tags, tag.path)`.
5. `:109` `getTagActions($t, tag)` becomes `tagExplorer.explorerTagActions(getTagActions($t, tag), tag, ownIds)`.

`tree-utils.ts`, `tag.service.ts`, `TagEditModal.svelte`, `TagCreateModal.svelte` and `+page.ts` stay as they are.

### Behaviour

- E and O both have `Wedding`: E sees one `Wedding`; opening it shows the photos of E's tag and of O's tag that E can
  see in the explorer's timeline (E's own photos and photos in E's spaces). E can rename, recolour or delete; the action
  acts on E's tag. After a rename to `Our wedding`, the page navigates to `Our wedding` (`:93-99`) and reloads: E's tag
  is there, and `Wedding` remains for O's tag with O's photos, without edit actions for E.
- Only O has `Wedding`: E sees `Wedding` with O's photos E can see, and no rename, recolour or delete.
- Create works as today: it always creates the caller's own tag under the node's path.
- Admin: nothing. Mobile: nothing.

## Authorization

No permission changes; `requireTimelineTagAccess` still checks the node's id as today, and the other ids come from
`GET /tags`, which lists only tags the caller may see. Truth table for a photo P1 of owner O in space S carrying O's tag `Wedding`, a photo P2 of an Editor
E of S in S carrying E's tag `Wedding`, a photo P3 of O outside any space carrying O's tag `Wedding`, and a photo P4 of
a user X outside S carrying X's private tag `Wedding`. "Photos" are those the explorer's timeline returns for the
`Wedding` node (own photos and photos in the caller's spaces, `withSharedSpaces`, visibility timeline); every member
shows S on the timeline (`showInTimeline`, default true, `server/src/schema/tables/shared-space-member.table.ts:95-96`),
and a member who hides S gets neither P1 nor P2, today and after. "Through a space" means the space paths of
`sharedWithViewer` (`server/src/utils/shared-space-album-scope.ts:489-497`); an album share or a partner share is not
one. Today, then with this change.

| Actor                                   | `Wedding` in the tree | Photos today                                      | Photos new        | Edit and delete today | Edit and delete new |
| --------------------------------------- | --------------------- | ------------------------------------------------- | ----------------- | --------------------- | ------------------- |
| O (photo owner)                         | yes                   | P1 and P3, or P2, depending on the winning tag    | P1, P2, P3        | offered (fails on E's) | offered, on O's tag |
| Owner of S, no own `Wedding`            | yes                   | P1, or P2                                         | P1, P2            | offered, fails        | not offered         |
| Editor E of S                           | yes                   | P2, or P1                                         | P1, P2            | offered (fails on O's) | offered, on E's tag |
| Viewer of S                             | yes                   | P1, or P2                                         | P1, P2            | offered, fails        | not offered         |
| Partner of O                            | no                    | n/a                                               | n/a               | n/a                   | n/a                 |
| Album editor of an album with P1        | no                    | n/a                                               | n/a               | n/a                   | n/a                 |
| Album viewer of an album with P1        | no                    | n/a                                               | n/a               | n/a                   | n/a                 |
| Shared link session                     | explorer not available | n/a                                              | n/a               | n/a                   | n/a                 |
| Non-member                              | no                    | n/a                                               | n/a               | n/a                   | n/a                 |
| Server admin, not a member              | no                    | n/a                                               | n/a               | n/a                   | n/a                 |

Basis: `GET /tags` lists O's and E's tags to every member of S (both are linked to photos in S) and to nobody outside
it who has no own tag of the value (`ownedOrSpaceAccessible`). P3 reaches O through ownership only, so the Owner,
Editor and Viewer of S do not see it today under O's tag either. X's tag is never in `GET /tags` for these actors: it
is neither theirs nor linked to a photo they see through a space, so the explorer never sends it and P4 never appears.
Even a client that sent X's id would not get P4: `tagIds` only narrows the photos the caller's timeline returns
(`time-bucket-filter.ts:267` is one more condition in `withTimeBucketAssetFilters`, applied to the caller's timeline
scope), as the comment at `timeline-tag-access.ts:10-12` records. The partner and album members see P1 in their own
views, but the explorer lists no tag of the value for them, today and after.

The change widens no access: every photo in the new column is one the actor can already open today through one of the
individual tags of the value, which the medium test below checks for every actor. The edit gate only hides controls,
so it ships on by default.

## Compatibility

| Pairing                         | What it sees                                                                                              |
| ------------------------------- | --------------------------------------------------------------------------------------------------------- |
| Web, any                        | same version as the server that serves it                                                                 |
| Gallery app, any version        | unchanged; no server or API change                                                                        |
| Stock Immich app                | unchanged                                                                                                 |
| Any client using `tagId`        | unchanged; the server's handling of `tagId` and `tagIds` does not change                                  |
| Stock Immich server on the data | nothing stored, nothing to see                                                                            |

A web build that meets a server before #1398 gets tags without `ownerId` and hides the edit actions (fail closed); this
pairing does not occur in practice because the server serves the web.

## Upstream impact

Measured with `git diff --numstat` against the tag `v4.0.1` and against `main`.

| File                                                                     | Base vs tag | With this change vs tag | Change vs base | What changes                                     |
| ------------------------------------------------------------------------ | ----------- | ----------------------- | -------------- | ------------------------------------------------ |
| `web/src/routes/(user)/tags/[[photos=photos]]/[[assetId=id]]/+page.svelte` | +41 / −2    | +47 / −4                | +6 / −2        | one namespace import of the helpers; `tags`, `ownIds` and the tree as derived lines; one added `tagIds` line in the options; the actions line 1:1 |
| `web/src/lib/utils/tree-utils.ts`                                         | identical   | identical               | none           | none                                             |
| `web/src/lib/services/tag.service.ts`                                     | identical   | identical               | none           | none                                             |
| `web/src/routes/(user)/tags/[[photos=photos]]/[[assetId=id]]/+page.ts`    | identical   | identical               | none           | none                                             |
| `web/src/lib/managers/timeline-manager/timeline-manager.svelte.ts`        | +154 / −30  | +156 / −31              | +2 / −1        | one import; the tag line of `isExcluded` calls `carriesAnyTag` |
| `docs/docs/features/tags.md`                                              | +1 / −1     | +3 / −1                 | +2             | the shared space paragraph (commits B, C and D)  |
| `open-api/immich-openapi-specs.json`, `packages/sdk/src/fetch-client.ts`  | generated   | generated               | none           | none                                             |

Fork files: `web/src/lib/gallery/utils/tag-explorer.ts`, the server medium test and the web tests below. No server
code, no OpenAPI or SDK change, no migration, no change to `scripts/revert-to-immich.sql` or
`gallery-upstream-fks.json`, no i18n string.

## Switch-back

Nothing is stored. Nothing to revert.

## Performance

No extra request: the own ids come from the `GET /tags` answer the page already loads. The timeline gets no new statement. `withAnyTagId` takes a list already (`= any(...)` on `tag_closure.id_ancestor`), so
a value held by k users costs the same query with k ids instead of one, the shape the filter panel's multi-tag requests
already use. The ids per value come from the `GET /tags` answer the page has loaded; building them is linear in the
number of tags.

## Security and privacy

This change returns nothing new: `ownerId` in `GET /tags` comes from #1398, and the explorer uses it only to compare
with the logged-in user. The explorer sends only ids it got from `GET /tags`, and `tagIds` cannot add a photo outside
the caller's timeline scope.

## Testing

1. No server unit change: the server is unchanged; `ownerId` is covered by the tests of #1398.
2. Medium, `server/test/medium/specs/gallery/tag-explorer-same-value.medium.spec.ts` (fork test file, AGENTS.md rule 7
   shape), the ten actors of commit A's table over the world of the truth table above (P1 to P4). Per actor:
   1. `ids`: the ids of the value in the actor's real `TagService.getAll` answer, as the explorer computes them.
   2. `today`: for each of those ids alone, the real `TimelineService` bucket list and buckets with `tagId` set to it,
      united.
   3. `new`: the real `TimelineService` with `tagId` set to each id in turn and `tagIds` set to all of `ids`; every
      answer must be the same set.
   4. Assert `new` equals `today` for every actor, and both equal the literal table (`toEqual`); P4 is in no actor's
      set.
   5. Negative case: `new` again with X's tag id added to `tagIds`; P4 still in no actor's set.
   6. Among the listed tags of the value, exactly the actor's own tag carries the actor as `ownerId`.
   This matrix has not been mutation-checked: the code this design changes lives in the web and was mutation-checked
   there (item 5).
3. Web unit, `tag-explorer.spec.ts`: `ownTagIds` takes the tags whose `ownerId` is the logged-in user's, none without
   `ownerId` and none when logged out; `orderForExplorer` puts the own tag last per value and keeps others reversed;
   `fromTags` over it gives the own id and colour, otherwise the first other tag's; `tagIdsOfValue` returns every id of
   exactly that value and none of a parent or child value; `explorerTagActions` offers edit and delete only on an own
   id, keeps create.
4. Web component, the existing fork spec `tags-page.spec.ts`: one node for a value held by two users; the timeline is
   asked with the caller's own id as `tagId` and both ids as `tagIds`; edit and delete are offered on a node with an own
   id and absent without one and when the tags carry no `ownerId`. The page layout is replaced by a test wrapper that
   lists the offered actions (`web/src/lib/gallery/__mocks__/actions-page-layout.test-wrapper.svelte`). The own ids are
   derived from the loaded tags, so the reload after a rename needs no extra line.
5. Mutation-checked in the web unit tests of items 3 and 4: with the edit gate in `explorerTagActions` always open,
   3 of 25 tests failed; with `tagIdsOfValue` returning only the first id, 2 of 25 failed.
6. Web unit, `timeline-manager.tags.gallery.spec.ts` (fork sibling of upstream's spec): in a view with `tagId` and `tagIds`, a
   photo marked as a favorite stays when it carries any tag of the value and leaves when it carries none; a new photo is
   added on the same rule; `tagId` alone and `tagIds` alone behave as before. `tag-explorer.spec.ts` covers
   `carriesAnyTag`. Mutation-checked: with upstream's line in `isExcluded`, 3 of the 9 tests failed; with `carriesAnyTag`
   always true, 4 of the 9.

## Documentation

`docs/docs/features/tags.md`, the shared space paragraph from commits B and C: one sentence that the Tags page lists
each tag name once with the photos of everyone's tags of that name you can see, and that you can rename or delete only
your own.

## Open questions

1. Should the explorer show one entry per value with all photos (this design), or keep one entry per tag and show its
   owner?
2. Should values that hold only other users' tags be marked in the tree?
3. Should the search and filter suggestions group tags of the same value in a later change?
