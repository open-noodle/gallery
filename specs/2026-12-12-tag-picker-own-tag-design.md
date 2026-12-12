# Picking a tag in the tag dialog tags with the caller's own tag of that value

Status: design, 2026-12-12. Base: `main` at `bc906bc646f` with commit A of this PR
(`specs/2026-12-11-tag-non-owner-owner-metadata-design.md`) on top; every path and line below refers to that state.
Upstream reference: Immich `v3.4.2` (`branding/config.json` `upstream.version`), diffs measured against the tag
`v3.4.2`. Supersedes the unmerged draft `specs/2026-11-28-tag-picker-visible-tags-design.md`, whose approach it keeps.

## Summary

The web tag dialog offers every tag the caller can see, including tags other users own, but the server applies only
the caller's own tags, so picking another user's tag tags nothing. The dialog now lists each full tag value once
(values with an empty path part keep one option per tag, as today) and, on submit, resolves every picked value to the
caller's own tag of that value with the existing `PUT /tags` upsert, creating it when missing, then tags with those
ids. The single-photo Tag action (keyboard shortcut `t` and command
palette) is offered only on a photo the caller may edit, the same condition as the add-tag button in the detail panel.
Web only: no server, API, permission, schema or i18n change, and no line in an upstream file for the action condition.

## Problem

1. **The dialog offers tags the caller cannot use.** `AssetTagModal.svelte:25-27` loads `GET /tags`
   (`TagService.getAll`, `server/src/services/tag.service.ts:28-31`), which since #647 returns the caller's own tags
   plus every tag on an asset the caller sees through a space (`TagRepository.getAll` and `ownedOrSpaceAccessible`,
   `server/src/repositories/tag.repository.ts:71-94`). Each option carries the tag id (`AssetTagModal.svelte:74`).
2. **Picking such a tag tags nothing.** A picked option adds its id (`AssetTagModal.svelte:44-45`); submit sends the ids
   to `PUT /tags/assets` (`:34`, `handleTagAssets`, `web/src/lib/services/asset.service.ts:570-582`).
   `TagService.bulkTagAssets` keeps only the tag ids that pass `Permission.TagAsset`
   (`server/src/services/tag.service.ts:97-100`), which is granted to the tag's owner only
   (`server/src/utils/access.ts:339-343`). Since #1358 the web shows a warning that tags were skipped instead of a
   success (`web/src/lib/gallery/utils/tag-assets-result.ts:13-43`), but the photo is still not tagged.
3. **The same value can appear twice.** When the caller owns a value that another user's visible tag also has, the
   dialog lists two options with the same label (options keyed by id, `AssetTagModal.svelte:74`); only one of them
   works. The client cannot tell them apart: `TagResponseDto` has no owner field (`server/src/dtos/tag.dto.ts:51-63`).
4. **Today's workaround** is to type the value with different letter case, which offers "create" (an exact label match
   suppresses it, `web/src/lib/components/shared-components/Combobox.svelte:269-271`) and makes a differently spelled
   own tag.
5. **The single-photo Tag action ignores editability.** The action (`asset.service.ts:331-337`) is offered whenever the
   user is logged in and has tags enabled (`:334`). The detail panel shows its button only when the photo is editable
   (`web/src/lib/components/asset-viewer/DetailPanelTags.svelte:113-115`), but the photo viewer registers the same
   action for the keyboard shortcut `t` and the command palette without that condition
   (`web/src/lib/components/asset-viewer/AssetViewer.svelte:481`, `:506`). A space Viewer, a partner or an album
   member can open the dialog on a photo they may not edit; the server then skips the photo.

Since #992 a space Owner or Editor may tag a member's photo with a tag they own, and since #1344 and commit A that tag
stays the caller's and stays out of the photo owner's metadata, so tagging with the caller's own tag of the picked value
is the intended shape.

## Goals and non-goals

Goals:

1. A user who may edit a photo and picks any tag the dialog offers ends up with the photo tagged with a tag they own
   whose full value equals the picked value (single photo and multi-select).
2. The dialog lists each resolvable full value once.
3. The single-photo Tag action, including shortcut `t` and the command palette, is offered only on an editable photo.
4. No server, API, schema, permission or i18n change.

Non-goals:

1. Removing a tag from a photo (commit C of this PR).
2. Grouping tags of the same value in the tag explorer (commit D of this PR).
3. Showing equal values once in the detail panel (open question 3).
4. Mobile. The app offers the tag action only on photos the user owns (`ownedAssetsActionProvider`,
   `mobile/lib/presentation/actions/tag.action.dart:11-22`), so the Editor case does not exist there. An owner who picks
   another member's visible tag on their own photo in the app gets the same drop (open question 4).
5. Any change to who may tag which photo on the server.
6. Matching values without regard to letter case. The unique key is `(userId, value)`, exact
   (`server/src/schema/tables/tag.table.ts:17`).
7. Cleaning up own tags that end up with no photo (see Known limits).

## Current state

| Step                  | Code                                                                              | Behaviour                                                                                                                      |
| --------------------- | --------------------------------------------------------------------------------- | ------------------------------------------------------------------------------------------------------------------------------ |
| Dialog options        | `AssetTagModal.svelte:25-27`, `:74`                                               | `GET /tags`: own tags plus space-visible tags of others, one option per tag id, sorted by value (`tag.repository.ts:77`)       |
| Pick existing         | `AssetTagModal.svelte:44-45`                                                      | adds the option's id                                                                                                           |
| Type new              | `AssetTagModal.svelte:46-50`                                                      | `PUT /tags` upsert of the typed value into the caller's namespace at selection time, adds the returned id                     |
| Submit                | `AssetTagModal.svelte:29-37` → `handleTagAssets`                                  | `PUT /tags/assets` with the selected ids                                                                                       |
| Server tagging        | `tag.service.ts:96-117`                                                           | applies only tag ids the caller owns and only to photos the caller may edit (`checkAssetEditAccess`)                          |
| Upsert                | `upsertTags`, `server/src/utils/tag.ts:5-25`; `upsertValue`, `tag.repository.ts:60-69` | dedupes the values, splits each on `/`, drops empty parts, upserts per level on `(userId, value)`, returns one tag per value with at least one part, in input order |
| Single-photo action   | `asset.service.ts:331-337`                                                        | offered when logged in and tags enabled; used by the detail panel button and by shortcut `t` and the command palette          |
| Multi-select action   | `web/src/lib/gallery/asset-actions.ts:111-130`; upstream `asset.service.ts:126-137` | offered when every selected photo is the caller's, or on a space surface when the server reports at least one editable photo; sends only the editable subset |
| Empty tag cleanup     | `TagService.handleTagCleanup`, `tag.service.ts:163-167`; `deleteEmptyTags`, `tag.repository.ts:249-267` | deletes every tag with no linked photo in its subtree; runs only when an admin starts it (`ManualJobName.TagCleanup`, `server/src/services/job.service.ts:14-15`), not nightly (`server/src/services/queue.service.ts:316-329`) |

Every web path that tags photos goes through this dialog: `handleTagAssets` has one caller (`AssetTagModal.svelte:34`),
and the dialog is opened only from `asset-actions.ts:127`, `asset.service.ts:132` and `asset.service.ts:335`. The
workflow step picker `SchemaTagPicker.svelte` also lists `GET /tags`, but it configures a workflow, not a tagging
request, and is out of scope.

### Values the upsert does not return unchanged

`upsertTags` drops empty path parts (`tag.ts:11`). A stored value with an empty part comes back changed (`A/` as `A`,
`A//B` as `A/B`), and a value with no non-empty part (the empty value) returns no tag at all. Such values exist because
`TagCreateDto.name` and `TagUpdateDto.name` accept the empty string (regex `^[^/]*$`, `server/src/dtos/tag.dto.ts:11-13`,
`:23-26`): creating a child with an empty name under `A` stores `A/`, renaming a tag to the empty name stores its parent
path plus `/`. A positional mapping of the upsert result breaks on them; the design maps by value and leaves them out.

## Options considered

1. **Resolve in the web, by value, before tagging (chosen, variant W).** Reuses the path a typed value already takes, so
   the result is what the user gets today by typing the same value. No server or API change, nothing new for older apps,
   stock clients or a switch back.
2. **Resolve in `TagService.bulkTagAssets` (variant S).** Every client would benefit, but an existing upstream endpoint
   would change meaning (ids of other users' tags create tags in the caller's namespace) for every client, with more
   code in an upstream service method.
3. **A fork endpoint "tag by value" (variant N).** Adds API surface and OpenAPI regeneration for what two existing calls
   already do.
4. **Hide other users' tags from the dialog.** Takes away the shared vocabulary #647 introduced.
5. **Prefer the caller's own tag when deduplicating the list.** Not possible: the client does not know which tag is the
   caller's (`TagResponseDto` has no owner field). Not needed either: submit resolves by value, so which id an option
   carries does not change the result.

For the action condition:

1. **Override `Tag` in the fork's single-asset action layer (chosen).** `getAssetActions` already hands its actions to
   `getGalleryAssetActions` (`asset.service.ts:413`), which replaces actions Gallery changes and already gates `Rate`
   on `isEditable()` (`web/src/lib/gallery/asset-actions.ts:243-251`). No upstream line.
2. **One more condition in `asset.service.ts:334`.** Grows the upstream file by a changed line and an import for no
   gain.

## Design

### Fork helpers

`web/src/lib/gallery/utils/tag-picker-resolve.ts` (new fork file) exports:

1. `tagPickerOptions(tags)`: the options `{ id, label: value, value: id }` in the server's order. Tags with a
   resolvable value (defined below) are merged to one option per full value, keeping the first tag of each value.
   Tags whose value is not resolvable (an empty part or the empty value) keep one option per tag, keyed by id, as
   today, so a user can still pick their own such tag, which is then sent unchanged. Pure function.
2. `tagWithOwnTags(tagAssets, assetIds, pickedIds, tagsById)`: resolves and tags; returns `true` when tagging ran and
   reported success, `false` otherwise. `tagAssets` is `handleTagAssets`, passed in by the dialog so the helper does not
   import `asset.service.ts` (which imports the dialog).

`tagWithOwnTags` works like this:

1. Maps each picked id to its value through the dialog's `tagMap`; ids without a known value are kept as they are.
2. Splits the values into resolvable and kept as is. A value is resolvable when it has no empty part: the same split
   the server does (`value.split('/').filter(Boolean).join('/') === value`) leaves it unchanged and non-empty.
3. Sends all resolvable values, deduplicated, in one `PUT /tags` call (`upsertTags`).
4. Maps the answer by value: for each resolvable value, the returned tag whose `value` equals it. A value with no match
   in the answer (not expected for a resolvable value) keeps its picked id.
5. Calls `tagAssets(assetIds, ids)` with the resolved ids plus the kept ids, deduplicated.
6. If the upsert fails, shows the existing error (`handleError` with `errors.failed_to_tag_assets`) and returns `false`
   without tagging; the dialog stays open with its selection, and the next submit resolves again.

A value that is not resolvable keeps today's behaviour: its picked id is sent unchanged. If the tag is the caller's own,
the photo is tagged with it; if it is another user's, the server skips it and the existing #1358 warning reports a
skipped tag. No new message, and no own tag with a changed value is created.

### Hooks in the upstream dialog

`web/src/lib/modals/AssetTagModal.svelte`, three lines:

1. One import of the two helpers.
2. `:74` `options={allTags.map(...)}` becomes `options={tagPickerOptions(allTags)}`.
3. `:34` `if (await handleTagAssets(assetIds, [...selectedIds])) {` becomes
   `if (await tagWithOwnTags(handleTagAssets, assetIds, [...selectedIds], tagMap)) {`.

`handleSelect` (`:39-51`) and the typed-value upsert stay upstream's. A typed value is upserted at selection time as
today and again at submit, which returns the same id.

### Action condition

`web/src/lib/gallery/asset-actions.ts`:

1. `UpstreamAssetActions` (`:181-192`) gains `'Tag'`.
2. `getGalleryAssetActions` adds
   `const Tag: ActionItem = { ...upstream.Tag, $if: () => !!authUser && isEditable() && authManager.preferences.tags.enabled };`
   where `isEditable` is the existing `() => canEditAsset(asset, { userId: authUser?.id })` (`:245`) and `authUser` is
   set only when logged in (`:202`). The `!!authUser` keeps upstream's logged-in condition, which `isEditable()` alone
   does not imply, because `canEditAsset` returns the server's `canEdit` before it looks at the user.
3. The returned object (`:311-326`) lists `Tag` among the replaced actions.

This is exactly the condition of the detail panel's button: `DetailPanel.svelte:59` computes
`canEdit = canEditAsset(asset, { userId: authManager.authenticated ? authManager.user.id : undefined })` and passes it
to `DetailPanelTags`, which renders the button only when `canEdit` is true (`DetailPanelTags.svelte:113-115`).
`HeaderActionButton` also honours `$if` (`web/src/lib/components/HeaderActionButton.svelte:14`), so the button keeps
its behaviour. The shortcut and the palette run an action only when `$if` is true (`@immich/ui`
`command-palette-manager`, `isEnabled` filter for the list and the shortcut dispatcher).

`canEditAsset` (`web/src/lib/utils/asset-editability.ts:20-39`, a fork file) returns the server's `asset.canEdit` when
present. The photo viewer and the detail panel read the photo through `GET /assets/{id}`
(`web/src/lib/managers/asset-viewer-manager.svelte.ts:254`), where `applyAssetResponseOverlay` sets
`canEdit = checkAssetEditAccess(...)` (`server/src/gallery/utils/asset-response-overlay.ts:103-106`): owner
(`Permission.AssetUpdate`, owner only, `access.ts:219-221`) plus, outside a shared link, the space edit grant (space
Owner or Editor of a space the photo's owner is a member of, `server/src/gallery/utils/access-grants.ts:60-68`). For a
shared link session it is ownership through the link only, and `Permission.AssetUpdate` is not among the shared link
grants (`access.ts`, `checkSharedLinkAccess`), so it is false. When `canEdit` is absent, `canEditAsset` falls back to
ownership, which fails closed for everyone but the owner.

### Behaviour

Example: E is an Editor of space S; owner O's photo in S carries O's tag `Wedding`. E opens the photo, opens the dialog,
types `Wed`, picks `Wedding` (listed once), submits. The web sends `PUT /tags` with `["Wedding"]`, receives E's own tag
`Wedding` (created if E had none), and tags the photo with it. Everyone who can see the photo now sees `Wedding` twice
in the detail panel, one chip per tag (`server/src/utils/database.ts:403-411` lists every tag on the photo); whether the
panel should merge equal values is open question 3. O's tag list, `asset_exif.tags` and library folder are unchanged
(commit A).

Effects to know:

1. A picked value the caller did not hold yet appears in the caller's own tag list, as a typed value does today.
2. Picking a tag the caller already owns tags with the same id as today, but now through one extra `PUT /tags` request.
   The upsert of an existing value runs `DO UPDATE SET parentId` (`tag.repository.ts:66`), which keeps the id and the
   parent and moves `updatedAt`. Upstream's typed-value path has the same effect.
3. The success and skipped messages of #1358 stay as they are.

### Known limits

1. **Own tag created, photo skipped.** The own tag is created before tagging. If the server then skips every photo
   (for example a multi-select whose editable subset changed between the selection and the submit, or a photo the
   caller lost edit access to while the dialog was open), the caller keeps an own tag with no photo. The multi-select
   sends only the editable subset and does not open the dialog when nothing is editable (`asset-actions.ts:117-125`),
   so this needs a change on the server side in between. The tag stays until an admin runs the tag cleanup job, which
   runs only on demand. The same happens today when a typed value is upserted at selection time and the dialog is then
   cancelled.
2. **Empty name or empty parts.** A value with an empty part or the empty value is not resolved and not merged in the
   list (see Design): it keeps one option per tag, which may show two options with the same label as today. Picking
   the caller's own such tag tags with it; picking another user's tag with such a value still tags nothing and shows
   the #1358 warning.
3. **Letter case.** `Wedding` and `wedding` remain two values and two options.

## Authorization

No permission changes; the server's checks are the same. The dialog creates tags only in the caller's own namespace
(`TagService.upsert` uses `auth.user.id`, `tag.service.ts:83-86`; `Permission.TagCreate`, which every user holds), and
the tagging request goes through the unchanged `bulkTagAssets` checks. The web never sends another user's tag id to a
write endpoint any more, except for the unresolvable values above, which the server skips as today. The action
condition is a client-side affordance that narrows what is offered; it decides nothing on the server.

Truth table for a photo of owner O, where O is a member of space S, and a tag `T` that another user owns and the actor
sees in the dialog. "Dialog" columns: whether the actor can open the tag dialog on O's photo that way. "Shortcut `t` and
palette" shows today, then with this change.

| Actor                                   | Detail panel button | Shortcut `t` and palette | Multi-select                                        | Result of picking `T` and submitting                                    |
| --------------------------------------- | ------------------- | ------------------------ | --------------------------------------------------- | ----------------------------------------------------------------------- |
| O (photo owner)                         | yes                 | yes, yes                 | yes                                                 | own tag `T` created or found, photo tagged (today: skipped with warning) |
| Owner of S                              | yes                 | yes, yes                 | yes on a space surface, editable subset only        | own tag `T` created or found, photo tagged (today: skipped with warning) |
| Editor of S                             | yes                 | yes, yes                 | yes on a space surface, editable subset only        | own tag `T` created or found, photo tagged (today: skipped with warning) |
| Viewer of S                             | no                  | yes, no                  | no                                                  | no dialog (today through `t`: own tag created for a typed value, photo skipped) |
| Partner of O                            | no                  | yes, no                  | no                                                  | no dialog (today through `t`: as for the Viewer)                         |
| Album editor of an album with the photo | no                  | yes, no                  | no                                                  | no dialog (today through `t`: as for the Viewer)                         |
| Album viewer of an album with the photo | no                  | yes, no                  | no                                                  | no dialog (today through `t`: as for the Viewer)                         |
| Shared link session                     | no                  | see below, no            | no                                                  | no dialog; the tag routes answer 403 (commit A)                          |
| Non-member                              | no                  | no, no                   | no                                                  | cannot open the photo                                                    |
| Server admin, not a member              | no                  | no, no                   | no                                                  | cannot open the photo                                                    |

Basis: the detail panel and the new action condition read `asset.canEdit`, true exactly for O, the Owner and the Editor
of S (`checkAssetEditAccess`); a partner and album members get read access only (`access.ts`, `AssetRead`), not edit.
The multi-select is offered when every selected photo is the caller's (`isAllUserOwned`,
`web/src/lib/managers/asset-multi-select-manager.svelte.ts:30-32`) or, where the selection toolbar resolves
`POST /assets/editable`, when at least one is editable (`asset-actions.ts:111-116`). The detail panel hides the tag
section on a shared link page (`DetailPanelTags.svelte:68`); a shared link session's `canEdit` is false, so the action
is not offered either. Today the shared link page offers the action only if the visitor's browser also holds a logged-in
session (inferred from `authManager.authenticated`), and the tag routes reject the link session.

The change narrows an affordance and completes an existing permission (#992); it widens nothing, so it ships on by
default.

## Compatibility

| Pairing                         | What it sees                                                                        |
| ------------------------------- | ----------------------------------------------------------------------------------- |
| Web, any                        | same version as the server that serves it                                           |
| Older or newer Gallery app      | unchanged; no API or response change                                                |
| Stock Immich app                | unchanged                                                                           |
| Stock Immich server on the data | ordinary per-user `tag` and `tag_asset` rows, as a typed value creates today        |
| Server without `canEdit`        | not possible for this web; `canEditAsset` would fall back to ownership (fail closed) |

## Upstream impact

Measured with `git diff --numstat` against the tag and against the base.

| File                                      | Base vs tag | With this change vs tag | Change vs base | What changes                                                    |
| ----------------------------------------- | ----------- | ----------------------- | -------------- | --------------------------------------------------------------- |
| `web/src/lib/modals/AssetTagModal.svelte` | identical   | +3 / −2                 | +3 / −2        | one import, the option list (`:74`) and the submit line (`:34`) |
| `web/src/lib/services/asset.service.ts`   | +30 / −9    | +30 / −9                | none           | none; the action condition lives in the fork action layer       |
| `docs/docs/features/tags.md`              | +1 / −1     | +3 / −1                 | +2             | the paragraph from Documentation                                |

Fork files: `web/src/lib/gallery/utils/tag-picker-resolve.ts` and its spec (new), `web/src/lib/gallery/asset-actions.ts`
(changed), `web/src/lib/modals/AssetTagModal.gallery.spec.ts` (new) and `web/src/lib/services/asset.service.gallery.spec.ts`
(changed). No server, OpenAPI, SDK, mobile or i18n file.

## Switch-back

Nothing fork-specific is stored. The rows are ordinary tags and tag links in the caller's namespace, which a stock Immich
server serves as they are; `scripts/revert-to-immich.sql` needs no change.

## Performance

One extra `PUT /tags` per submit, carrying only the picked values. The server upserts each value level by level, one
statement per path part (`tag.ts:14-17`), so the cost grows with the number of picked values times their depth, a
handful of statements for a usual pick. The option list is built client side from the unchanged `GET /tags` answer; the
deduplication is linear in the number of tags.

## Security and privacy

No new data leaves the server: the values are the ones `GET /tags` already returns to the caller. Creating an own tag
with another user's value copies only that value into the caller's namespace, which the caller can already do by typing
it. The action condition only hides an entry point.

## Testing

All web, runnable locally (vitest browser mode), no Docker.

1. Unit, `tag-picker-resolve.spec.ts`:
   1. `tagPickerOptions`: one option per value; two tags with the same value give one option; hierarchy values are
      labelled with the full value; two tags with the value `A/` (and two with the empty value) keep two options with
      their own ids; the server's order is kept.
   2. `tagWithOwnTags`: another user's tag resolves to the caller's own id, matched by value even when the answer comes
      in a different order; the caller's own tag keeps its id; a hierarchy value is sent exactly; duplicate values are
      sent once; values `A/`, `A//B` and the empty value are not sent to `PUT /tags` and keep their picked ids; an
      upsert failure calls `handleError` and never calls `tagAssets`; the return value follows `tagAssets`.
2. Component, `AssetTagModal.gallery.spec.ts` (fork sibling of the upstream dialog): the list shows one option per
   value; picking another user's tag tags with the caller's own id and closes; the caller's own tag tags with the same
   id; a typed value is still created and used; an upsert failure tags nothing and keeps the dialog open. After picking
   an option the test moves focus away from the dialog's input and waits until the options are gone before it clicks
   the submit button. Reason, measured on the draft's component tests: with focus in the input the option list is
   open; pressing the submit button moves focus, the list closes, and in the test page, which renders without the app's styles, the list sits in the page flow, so
   the button moves up (21 px in the measurement) between mouse down and mouse up and the click event never fires. The
   draft's five component tests failed for this reason only; with the form submitted directly, the draft tagged with the
   caller's own id and closed.
3. Action condition, `asset.service.gallery.spec.ts`: `getAssetActions(...).Tag.$if()` over the actors of the truth
   table, expressed as what the web receives: owner (`canEdit` true), space Owner and Editor of a member's photo
   (`canEdit` true, not owner), space Viewer, partner, album editor, album viewer (`canEdit` false), shared link session
   (`canEdit` false), logged out; plus `canEdit` absent for the owner (true) and for a non-owner (false), and tags
   disabled (false). Mutation check: with the override removed the logged-in non-editing rows turn true.
4. No server test changes: the server is unchanged, and its tagging and access paths are covered by the existing unit
   and medium tests and by commit A's matrix. No web e2e: the web e2e suite has no tagging journey with two users and a
   space to extend.

AGENTS.md rule 7 asks for an enumerating medium matrix for authorization decisions on the server; this change adds
none. The client-side condition is enumerated by test 3.

## Documentation

`docs/docs/features/tags.md` does not describe tagging in shared spaces. One short paragraph there: in a shared space
an Owner or Editor can tag a member's photo; picking a tag that another member created tags the photo with your own tag
of the same name, created when you do not have it yet; tags you put on a photo you do not own stay yours and are not
written to the owner's tags or sidecar file (commit A). The page's opening sentence, upstream text, says that tag
changes are written back to a sidecar; it stays unchanged and holds for the owner's own changes.

## Open questions

1. When a user picks another member's tag, is creating the user's own tag of the same value the intended behaviour, or
   should picking other users' tags be prevented?
2. Should the dialog show each value once (this design), or keep one entry per tag and mark the other users' tags?
3. Should the detail panel show equal values once when several users put a tag of that value on the photo, or keep one
   chip per tag?
4. Should the mobile app get the same resolution for an owner who picks another member's visible tag on their own
   photo, in a later change?
5. Does the editability condition for the single-photo Tag action (shortcut `t` and command palette) belong in this PR,
   or should it be a separate fix?
