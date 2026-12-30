# Private mode

**Date:** 2026-12-27
**Discussion:** the proposal on Discord (https://wormangel.github.io/gallery-private-mode/, 2026-12-21) and
its round 2 mockups (https://wormangel.github.io/gallery-private-mode/round-2/, 2026-12-22). The maintainer greenlit it
and picked the quiet lock (option A), the tag tree on the web and a drill-down on the phones.
**Tickets:** immich-18645 ("Toggleable private mode"); in part immich-2451, immich-18470, immich-5158, immich-18296.
**Screens:** https://wormangel.github.io/gallery-private-mode/design/ (this design with the chosen mockups).
**Scope:** the whole feature, in three pull requests. PR 2: the private flag, the server check on every read path, link
and sync stream, the unlock, the web. PR 3: tag rules. PR 4: the phone apps. PR 1, parent tags in the Filter panel
(#1605, `2026-12-26-parent-tags-in-filters-design.md`), is merged and independent.

## Problem

Gallery is one timeline of a life, and some of it is nobody else's business: documents, a surprise being planned,
intimate moments, medical photos. Browsing with someone beside you, or showing the library to a friend, means scrolling
past them.

What exists does not fit:

| Option today                    | Stays in the timeline, albums, memories | Hidden from search, map, people | Never in shared links   | To see them again                 |
| ------------------------------- | --------------------------------------- | ------------------------------- | ----------------------- | --------------------------------- |
| Locked Folder                   | no, and it leaves every album           | yes                             | yes                     | PIN, then a separate page         |
| Archive                         | no; one switch away in search and map   | by default                      | no: album links show it | the Archive page, no PIN          |
| A Space hidden from my timeline | only inside the Space                   | no                              | no                      | one menu click, for anyone        |
| A second account                | no, a second library                    | yes                             | yes                     | log out and in; photos can't move |

Archive is also where people keep screenshots, receipts and scans, so sensitive photos would be buried there. A filter
chip (`tagIds.none`, immich-30179) is a view anyone can untick and does nothing for links or sync.

## What it is

A photo the owner marks **private** keeps its place in their timeline, albums, memories, people and map. While their
session is **locked**, the default, Gallery leaves it out of everything it serves them. Their **PIN**, the Locked Folder
PIN, unlocks private photos in that browser for a time they choose. **Nobody else ever gets them**: not partners, Space
members, album members, shared-link visitors (so not the Immich Public Proxy) or other users, whether the owner is
unlocked or not.

It is off by default. A user who never turns it on sees no button, badge or menu entry.

It is not encryption (files and database are as readable as today), not a classifier (nothing is private unless marked,
or in PR 3 tagged under a rule), and not a replacement for the Locked Folder, which stays the stronger option for photos
that should never be in the timeline.

## What changes in the system

In one sentence: Gallery gains **one more fact about a photo** (private or not) and **one more question it asks
before serving a photo or acting on it** (may this viewer see it now?). What Gallery stores and how it processes photos
stay as they are.

**Before.** Whether someone was served a photo depended on two things: their access (they own it, or it reaches them
through a partner, an album, a Space or a link) and the photo's visibility (timeline, archive, hidden, Locked). Every
read path, from the timeline to search, the map, people, memories, downloads and the phones' sync, returned every photo
that passed those two.

**After.** A third condition, answered in one place (`notPrivateFor`, `server/src/gallery/utils/asset-private.ts`):
_if the photo is private, the viewer must be its owner, on a session that is unlocked_, or the owner's own automation.
A photo that fails it is left out, exactly as if the viewer had no access to it: not listed, not opened, and not
changed (a request that names it by id is refused, as for any photo the viewer cannot reach). Nothing is ever shown in a
reduced form; private photos are simply not there.

| Part of the system                                                                                                                | Before                                                                 | After                                                                                                                                                                                                                                                                                                                                                                                             |
| --------------------------------------------------------------------------------------------------------------------------------- | ---------------------------------------------------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| Data                                                                                                                              | `asset.visibility` and the access tables decide                        | plus `asset_private` (one row per private photo), `session_private_unlock` (which sessions are unlocked, until when), `user_private_mode` (the setting), `asset_private_audit` (each unmark, for the phones' stream in PR 4). Immich's tables are unchanged; five triggers on them (on `user`: a PIN change locks; on `asset`: a Live Photo video half follows its still, and three that refresh stand-ins on phones when the photo standing in is changed or deleted) |
| Lists and searches (timeline, albums, Spaces, people, map, memories, search, explore, statistics, folders, duplicates, downloads) | every photo the viewer may access                                      | the same, minus the private photos the viewer may not see now. Added at the shared filters the fork already routes these through (timeline filter, viewer scope, search scope), and with a hook where a query had no shared filter (the lines are counted under "Where it applies")                                                                                                               |
| Opening one photo by id (thumbnail, original, video, download, edit, add to album or Space)                                       | `checkAccess` grants by access                                         | `checkAccess` then drops private photos the viewer may not see: one narrowing step, so every by-id path is covered at once                                                                                                                                                                                                                                                                        |
| Shared links                                                                                                                      | the link's photos                                                      | the link's photos minus every private one, for every visitor, always                                                                                                                                                                                                                                                                                                                              |
| Stored covers (album, Space, person)                                                                                              | any photo                                                              | kept as chosen, a private photo included; whoever may not see it gets a stand-in chosen at read time ("Counts and covers")                                                                                                                                                                                                                                                                        |
| Phones (sync)                                                                                                                     | each stream sends every photo it covers; the apps filter by visibility | the owner's own stream sends a private photo as _hidden_ (kept on the phone, never shown); every other stream leaves it out; marking sends the other phones a delete, unmarking sends everything back. A phone's own files are never touched                                                                                                                                                      |
| Live pushes (websocket)                                                                                                           | to the user's room                                                     | a private photo only to the owner's unlocked sessions                                                                                                                                                                                                                                                                                                                                             |
| New actions                                                                                                                       | none                                                                   | mark and unmark (owner only; unmarking needs an unlocked session, but for Undo), unlock with the PIN, lock, the setting, and "release all" before turning it off                                                                                                                                                                                                                                  |
| Switching back to Immich, downgrading                                                                                             | the revert script drops fork tables                                    | the script first moves private photos to the Locked Folder (or leaves them ordinary, when asked); the migration's `down()` refuses while any photo is private                                                                                                                                                                                                                                     |

**What does not change.** Private mode is about what is _shown_, not what a photo _goes through_. Every background job
treats a private photo like any other: metadata extraction, thumbnails, smart search, OCR, face and pet detection and
clustering, auto-classification, duplicate detection, memory generation, the storage template. Where a job reuses a
query that takes a viewer, it passes `PROCESSING` (themed memories, the storage template's album dates, the stack repair
after a trash). So when the owner unlocks,
a private photo is already searchable, recognised and in its memories. A workflow triggered by a private photo still
acts on it (case 2 below). Files on disk and backups are unchanged. Stock Immich clients receive less and nothing new to
decode.

### Who may see or act on a private photo

A Gallery server has many users; each photo has exactly one owner, the user who uploaded it, and the server admin is no
exception (`checkAccess` has no admin branch). Private mode is the owner's privacy, so it holds against every other
user, the admin included. There are exactly three cases, and every piece of code that serves or changes a photo falls
in one of them:

| Case                            | Who                                                                                                                                              | May see or act on a private photo      | How the code knows                                                                                                                                                                                                 |
| ------------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------ | -------------------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------ |
| 1. The owner, unlocked          | the owner on a session that is unlocked                                                                                                          | all of their own, to see and to change | `privateViewer(auth)` gives `{ userId, sessionId }`; the check reads `session_private_unlock`                                                                                                                      |
| 2. Processing of a photo        | background jobs on that photo; a workflow run triggered by it                                                                                    | that photo, as any other; nothing else | jobs read through queries that carry no check, or pass `PROCESSING` to one that takes a viewer; a workflow run's login carries the one photo (`AuthDto.workflowAssetIds`, `src/gallery/utils/workflow-private.ts`) |
| 3. Everyone and everything else | other users (partners, Space members, album members, the admin), shared-link visitors, API keys, a locked session, a workflow on any other photo | none                                   | no viewer, or a viewer the check refuses: the strict form                                                                                                                                                          |

**Why case 2 is one photo, not "the owner".** A first version marked a workflow's login as "the owner's own
automation" and let it see what the unlocked owner sees. That was wider than the job. A plugin's host functions (list
albums, add photos to an album, tag photos, send an HTTP request) take whatever ids the plugin passes, so a plugin
could reach every private photo of its owner's and send what it read out. And the reach would grow by itself: a host
function Immich adds later would hand plugins private photos with no Gallery line changing and no test failing. A flag
on `AuthDto` meaning "treat as the owner" would also invite other code to read it for other purposes. Scoped to the
photo the run processes, the exception is as wide as the processing and stays that wide. The trigger photo is always
the workflow owner's: Immich runs a workflow only on its own owner's photos (`workflow-execution.service.ts`, the
`authUserId !== workflow.ownerId` check), and the private check also requires the owner.

**How it reaches the check.** A workflow step either runs in TypeScript (the fork's gallery-core steps), or in the
plugin's WASM, which calls back into the server with a signed token. `workflowPrivateScope(type, entityId)` adds the
trigger photo's id to that token and to the login the step's writes use; `workflowPrivateClaim` reads it back from the
token. These are the upstream lines in `workflow-execution.service.ts` (the token signer and reader, the call that signs
it, the write's login, the import). The check (`notPrivateFor`) lets a private photo through for such a login only when
it is that photo and belongs to the login's user. Tests: `workflow-private-photos.medium.spec.ts` runs each core action
on a private photo, and checks that the login reaches no other private photo of its owner's and none of a partner's;
each of the three conditions was removed once and a test failed.

**Choosing the case in new code.** Code that answers a request passes the request's viewer (`privateViewer(auth)`):
the check itself gives non-owners the strict answer. Code that writes something everyone sees (a stored cover, an
email, other users' phone streams) uses the strict form: no viewer. Code that processes a photo for the photo's sake (a
job) reads it without the check, or passes `PROCESSING` where it reuses a query that takes a viewer. There is no fourth
case.

**A forgotten viewer cannot pass for a strict one.** Left out, a viewer means the strict form, which is right in case 3
and silently wrong elsewhere: a job that reuses a display query loses the owner's private photos (themed memories did),
and a request path hides them from the unlocked owner. The types cannot tell the two apart, so
the viewer gate (`test/gallery/private-viewer-gate.ts`) reads the program with the TypeScript checker and lists every call in
`server/src` that leaves the viewer out, each with one of ten reasons (shown to everyone, for others only, private
mode's own bookkeeping, stack members not read, result not read, option not read, the viewer passed another way, the
phone album and Space streams, phone stacks, the admin's face repair console as the Locked Folder). A
new call fails the gate until it passes `privateViewer(auth)` or `PROCESSING`, or is listed with its reason. When the
gate was written it found three processing reads that hid private photos (themed memories; the storage template's album
dates, so marking a photo could move the album's files to another folder; the stack repair after a trash, which skipped
private members) and two request paths that hid them from the unlocked owner (an album's stack strip; the person on a
face). `test/medium/specs/gallery/private-mode-processing.medium.spec.ts` pins the processing ones.

**Never stricter than the Locked Folder** (the owner's rule, 2026-12-27). The Locked Folder is the more private
place, so wherever Gallery lets a Locked Folder photo through, a private photo goes through too. The admin's takeout of a
user's library (`GET /admin/users/{id}/library-manifest`) therefore lists private photos, as it lists the Locked Folder
(the canary sweep requires it); the calendar heatmap counts them, for the owner and the admin, as it counts the Locked
Folder (Immich's query, unchanged; the RBAC oracle); and the admin's per-user counts include them, as the admin can count
the Locked Folder (`UserAdminService.getStatistics` passes `PROCESSING`;
`test/medium/specs/gallery/private-mode-like-locked-folder.medium.spec.ts`). The same rule keeps, for the admin, the
file of an integrity report (`GET /admin/integrity/report/{id}/file`, served whatever the photo's visibility) and the
face-repair writes that take bare face ids (`unconfirmFaces`, the rest-of-cluster moves); and, for the owner, the
websocket events that carry only ids (`on_asset_trash`, `on_asset_delete`, `on_asset_restore`, `on_asset_hidden`, to
the user's own sockets, as for Locked photos, and phones need the delete) and the tag list, which lists a tag used
only on private photos as it lists one used only in the Locked Folder. Where the Locked Folder is left out, so are
private photos: the face-repair scan, lists and counts (`face-repair.repository.ts`, `face-repair-scan.repository.ts`)
take the strict check beside each `reviewableAssetVisibility`, and the face-suggestion queues take the viewer (only
the owner's unlocked session sees or confirms a suggestion on a private photo). Stricter on purpose: the owner's own phone
gets the Locked Folder behind its PIN screen, but a private photo hidden, because today's apps have no way to lock again
and would show it in the timeline (until PR 4).

**API keys get no private photo** (decided 2026-12-27). A key is also what photo frames and kiosk apps use to show photos
to other people, so a key sees and changes no private photo, the owner's own tools included (the CLI, immich-go,
backup scripts). They miss private photos; to include one, unmark it from the web.

**The two forms of the check.** Where a query knows who is asking, it uses the viewer-aware form (the unlocked owner
sees their private photos). Where a result goes to everyone, or to someone who is never the owner (link visitors, stored
covers, partner and member sync streams), it uses the strict form: no private photo at all.

```mermaid
flowchart LR
  subgraph new[New in PR 2]
    AP[(asset_private)]
    SPU[(session_private_unlock)]
    CHK[notPrivateFor<br/>the one check]
    W[mark / unmark<br/>PrivateModeRepository]
  end
  Web[Web: mark, unlock, lock, badge] -->|PUT /assets/private, /private-mode| W
  W --> AP
  LISTS[Lists and searches] --> CHK
  ACC[checkAccess: by-id reads and writes] --> CHK
  LNK[Shared links, stored covers] -->|strict| CHK
  SYNC[Sync streams] --> CHK
  CHK --> AP
  CHK --> SPU
  W -->|tombstones, touches| SYNC
  SYNC --> OWN[owner's phones: sent as hidden]
  SYNC --> OTH[others' phones: left out, deleted on mark]
  JOBS[Background jobs, workflows]:::same
  classDef same stroke-dasharray: 4 4
```

## Decisions

| Question                    | Decision                                                                                                                                                                           |
| --------------------------- | ---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| Where privacy lives         | On the photo: a fork table `asset_private`, one row per private asset. Not on an album, Space or folder                                                                            |
| What counts as private      | The flag, or (PR 3) a tag under one of the owner's private tags. Worked out when photos are read                                                                                   |
| Who decides                 | The owner only. In PR 3 a viewer's own rules only ever hide more from that viewer                                                                                                  |
| Who sees private photos     | Their owner, while unlocked. Nobody else, ever                                                                                                                                     |
| What unlocks                | The Locked Folder PIN, with an unlock of its own: per session, for 5 min, 15 min (default), 1 hour or until locked                                                                 |
| Where it is enforced        | On the server, on every read path, link and sync stream. Clients only display                                                                                                      |
| Phones until PR 4           | Show no private photo, whatever the app, but for the two limits under Sync. The owner's phones keep the row, sent as hidden, without its album links; everyone else's never get it |
| Owner downloads and exports | Include private photos while unlocked, not while locked                                                                                                                            |
| Albums                      | A private photo stays in its albums. The owner sees it there while unlocked; nobody else does                                                                                      |
| Stored covers               | An album or Space cover, a stack's primary or a person's face is kept as chosen, private or not; whoever may not see it gets a stand-in at read time (owner, 2026-12-27)           |
| Turning private mode off    | Not while photos are private: settings offer "Mark all as not private" or "Move all to the Locked Folder"                                                                          |
| Switching back to Immich    | `immich-admin switch-to-immich` warns and offers to move private photos to the Locked Folder                                                                                       |
| Downgrading Gallery         | The migration's `down()` refuses while photos are private and names the two ways out; the admin chooses                                                                            |

**The flag is a fork table, not a visibility value.** `asset.visibility` is exclusive, and a private photo must also be
able to be archived, or hidden (the video half of a Live Photo). Rule 1 keeps Immich's tables Immich's. `asset_private`
is keyed by asset id alone, like `asset_image_adjust`: privacy is the owner's fact about the photo, where
`asset_favorite` is keyed by user and asset because anyone can favorite.

**Worked out when read, not copied by a job.** Copying tag rules into the flag, by a job or a workflow, drifts on every
untag, rename and tag move, cannot tell "I marked this" from "a rule marked it", and misses photos tagged before the
rule. Workflows also compare exact tag ids and have no untag trigger. One query-time check is always right, and PR 3 adds
a branch to it rather than a second mechanism.

**An unlock of its own.** The Locked Folder's unlock is one expiry on the session (`session.pinExpiresAt`), 15 minutes,
then topped up by 5 minutes on any request in the last 5 (`auth.service.ts` `validateSession`), so an active tab never
locks by itself. Private mode is what you open with someone beside you; it needs a duration the owner picks and a
countdown that means what it says. Unlocking private mode does not open the Locked Folder, nor the other way round.

**Phones are kept clean by the server.** The Locked Folder reaches phones today: the owner, partner and album sync
streams carry `visibility` and the apps filter (`gallery-ios/Sources/CoreDB/LockedQueries.swift` reads locked rows for
its Locked Folder screen). Until PR 4 no app can lock again or clear a cache, and stock and older apps never will (rules
2 and 6), so the server decides what reaches a phone.

**The owner's phones get no delete.** On Android, stock Immich and the Flutter app move the phone's own file to the
device trash when `AssetDeleteV1` arrives for a photo in a backup album, with "manage local media" on
(`mobile/lib/domain/services/sync_stream.service.dart` `_handleRemoteDeleted`). The native apps never touch the file on a
delete, but both record it as deleted on the server and put it on the backup screen's "Deleted on server" card, which
offers to delete the phone's copy (`gallery-ios/Sources/CoreDB/Removal.swift`, `BackupQueries.swift`;
`gallery-android/core/api/.../DeviceDeletion.kt`); iOS also shows the camera-roll copy again as a local-only tile. A
delete would make backup count the file as not uploaded, too. So the owner's phones keep the row and receive it as
hidden. Every app already treats hidden as never shown: it is what the video half of a Live Photo is, and both native
apps map a visibility they do not know to hidden, with the comment "may well be a private one"
(`gallery-ios/Sources/CoreSync/SyncEntity.swift`, `gallery-android/core/sync/.../SyncEntity.kt`).

## Rejected

- **A new `asset.visibility` value.** Exclusive (see above), and about sixty server files read visibility.
- **Tags only, with a reserved `private` tag.** Deleting or renaming the tag makes everything public; tags can be
  switched off per user (`preferences.tags.enabled`); they travel in XMP sidecars to other tools.
- **Sharing the Locked Folder unlock.** One PIN entry would open both, with no duration of its own, and the top-up means
  a countdown can't be trusted.
- **Hiding in the clients only.** The server would still send private photos over the API and sync, to every client.
- **Deleting private photos from the owner's phones on mark.** Trashes the phone's original on Android (see above).
- **A per-photo "never private" override against a tag rule (PR 3).** The definition would become three-way. The rule
  wins.
- **Blurring instead of hiding while locked.** A blurred tile still says "something is here". Blur may come later as an
  option (#954).
- **A per-link "include private photos" option.** Not in v1.

## The check

`server/src/gallery/utils/asset-private.ts`, in the shape of `favoriteExistsFor` (`server/src/utils/favorite.ts`: string
references, so CTE aliases work):

- `isPrivate(eb, assetIdRef)`: the only read helper that names `asset_private`. A gate in the style of
  `favorite-grep-gate.spec.ts` (`asset-private-gate.spec.ts`) lets a short list of files name the table, each with its
  reason: this one, the delete arms and the owner's sync projection (`private-sync.ts`), private mode's writes and owner
  counts (`private-mode.repository.ts`), the switch's count (`switch-to-immich.repository.ts`), the table, the trigger
  bodies, the schema registration and the migrations. PR 3 ORs the tag-rule branch in here.
- `notPrivateFor(eb, viewer?, assetIdRef, ownerIdRef)`: one `NOT EXISTS` on `asset_private` with the viewer inside it,
  "no row for this asset that the viewer may not see" (`owner <> viewer OR NOT unlocked`). No viewer means "never
  private". The obvious form, `NOT isPrivate OR (owner = viewer AND unlocked)`, returns the same rows, but the `OR` keeps
  Postgres from planning an anti-join: four times the baseline on the timeline's month list (Query cost). In PR 3 each
  branch is its own `NOT EXISTS` of the same shape.
- `privateViewer(auth)`: the user and session, or none for a shared link, an API key or a request without a session, as
  `favoriteViewerId` does.

**The unlock is read in SQL.** "The session is unlocked" is an uncorrelated `EXISTS` on `session_private_unlock`'s
primary key with `expiresAt IS NULL OR expiresAt > now()`. No per-request state, no hook in
`authenticate()`, and no gap between checking and reading.

**Viewer-aware where the query knows the viewer.** The chokepoints that already carry it take it with no upstream line:
`withTimeBucketAssetFilters` (`gallery/utils/time-bucket-filter.ts`), the `searchScopeV3` hooks and `resolveViewerScope`
(`utils/viewer-scope.ts`), the legacy search wrapper (`utils/asset-filter.ts`).

**Strict where every reader is someone else.** `sharedLinkAssetIsServable` (`utils/shared-link-space-tether.ts`): a link
visitor is never the owner. `spaceVisibilityGate` and `withDefaultVisibility` stay as they are; `notPrivateFor` without
a viewer goes beside them on arms that serve only others' photos. At the sites that also serve the owner's own rows
through such a gate (`time-bucket-filter.ts` album grid, `download.repository.ts` album download,
`map.repository.ts` album markers, `filter-suggestion.repository.ts`) it gets the viewer, so an unlocked owner still sees
their own private photos in their albums.

**By-id access narrows in `checkAccess`.** Narrowing stays inline in `utils/access.ts` (AGENTS.md, server seams): one
fork call wraps both branches and drops private ids the caller may not see, so a new upstream permission or arm is
covered without changes. It runs beside `checkOtherAccess` (`Promise.all`), so a thumbnail costs no extra round trip. It
covers reads (view, download, thumbnail, original, playback, files, faces), writes (update, delete, copy, edits) and
`AssetShare`: only the owner, unlocked, may add a private photo to an album, a Space or a link, where nobody else sees
it. A phone session is never unlocked before PR 4, so a phone that re-adds a photo to a linked album is refused and
nothing changes.

**A photo the caller cannot see is a photo that is not there**, for writes too: it fails the way a missing photo or a
missing link fails, with the same error, and nothing is changed. Adding to or removing from an album, a tag or a
memory (`asset.util.ts` `addAssets`/`removeAssets`), removing from a stack (`DELETE /stacks/{id}/assets/{assetId}`),
removing from a Space (hidden stack siblings are dropped after the stack is expanded), clearing duplicates, a
Space-scoped individual link (another member's private photo is dropped), "add all my photos" to a Space (strict: it
runs as a job), restoring or emptying the trash (only what the trash shows, so a locked session leaves private photos there for the usual 30-day cleanup; the Cleanup trash totals match; owner's decision 2026-12-28: act on what is on the screen, with no count of hidden ones, though Immich's "Restore all" and "Empty trash" also act on trashed Locked photos the trash does not show), and the
responses of creating and editing a shared link (`withoutPrivateLinkAssets`; the stored rows stay). Counts that
others read follow the same rule: a Space activity counts only the photos everyone can see, and logs nothing when all
were private; an album's "new photos" notification and email go to nobody, and `on_album_update` and the web's refresh
only to the person who added them, when every added photo is private (`albumAddAudience`); an album email whose stored cover is private carries the strict stand-in, or no picture. In a Space, an
editor cannot add another member's private photo to a linked album (`contributableAssetsQuery` takes the viewer, and
so do the picker's counts), re-adding one says nothing about whether it is there and removing it is refused
(`getContributedAssetIds`), the linked albums that hold a photo are listed only for photos the caller can see
(`getAssetLinkedAlbums`), and a face on a private photo cannot become a Space person, be attached, detached, deleted,
rejected, ignored or chosen as a person's picture (`isFaceAssignableInSpace`, `isFaceReachableInSpace`,
`updateSpacePerson`), except by the photo's owner while unlocked. A comment or like naming a private photo the caller
may not see answers 400 "Asset not found", exactly as one naming a photo that is not in the album
(`requireAlbumPhotoFor`, which looks the photo up in `album_asset` as the activity foreign key would; Immich lets that
key refuse it, with a 500). Removing from a stack the primary a caller sees in place of a private one is refused as
removing the primary is (`stackForAssetRemoval`, `stack-private.ts`), or the two answers would tell them the stack holds a
hidden photo. The unlocked owner adding a private photo already on an individual link is told "duplicate", as for any
photo already there (`linkAssetIdsSeenBy`: link reads leave out every private photo, so the add also looks at the
stored rows the caller may see); locked, they get "no permission", as before. A Space activity row written before a
photo was marked keeps its count ("added 3" while two are visible), as it does when one of them moves to the Locked
Folder: no activity row is ever rewritten; its photo ids are taken out when read. A Space's `lastActivityAt`
moves only when an add logs its activity, so an add of private photos only leaves it as it was, and a removal resets it from the newest
photo everyone sees (`getLastAssetAddedAt`).
Undo (unmarking within two minutes while locked) checks the time on every photo it is asked to unmark, and is open
to any of the owner's locked sessions, not only the one that marked.

### Where it applies

Read paths from a code map of `main` `4f571ac220c` (v6.0.1-6). "Upstream" marks files outside the fork namespaces, which
carry hooks only (rule 5); what they cost in lines is under the table.

| Surface                                                                                                          | How the check gets in                                                                                                                                                                                                                                                                                                                                                                                       |
| ---------------------------------------------------------------------------------------------------------------- | ----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| Timeline buckets and covers (personal, partner, archive, favourites, album, Space, person, tag, album-link grid) | `withTimeBucketAssetFilters`                                                                                                                                                                                                                                                                                                                                                                                |
| Search: metadata, smart, OCR, statistics, random, large; search V3; `/search/options`; smart facets              | the legacy wrapper and the V3 hooks; smart-facet query mode calls the legacy builder directly, with the check added in the fork file (`smart-facet.repository.ts`)                                                                                                                                                                                                                                          |
| Filter suggestions and suggestion values                                                                         | `filter-suggestion.repository.ts` (fork), beside its inline Locked checks                                                                                                                                                                                                                                                                                                                                   |
| Map markers, album map, filtered map                                                                             | `map.repository.ts` `mapMarkersQuery` (upstream); the filtered map through the legacy builder                                                                                                                                                                                                                                                                                                               |
| Memories (list, get, statistics)                                                                                 | `memory.repository.ts` (upstream), three builders; a memory left with no photo is not listed                                                                                                                                                                                                                                                                                                                |
| People: list, counts, cover, thumbnail, face crops, face search                                                  | `person.repository.ts` (upstream, recorded divergence), `face-identity.repository.ts`, `gallery-person.repository.ts` (the stored cover, chosen by `person-cover.repository.ts` whether private or not, is swapped for a stand-in at read time)                                                                                                                                                             |
| Albums: list counts, contributor counts, date ranges, cover pick                                                 | `album.repository.ts` (upstream) for the counts and dates; the automatic cover pick (`updateThumbnailBuilder`) is Immich's unchanged, and a private cover is swapped for a stand-in at read time                                                                                                                                                                                                            |
| Spaces: card count and cover, people, statistics, activity                                                       | `shared-space.repository.ts` (fork)                                                                                                                                                                                                                                                                                                                                                                         |
| Explore (cities, recently added), places                                                                         | `asset.repository.ts`, `search.repository.ts` (upstream)                                                                                                                                                                                                                                                                                                                                                    |
| Asset detail: stack children, bucket stack counts                                                                | `asset.repository.ts` (upstream)                                                                                                                                                                                                                                                                                                                                                                            |
| `/assets/statistics`, calendar heatmap                                                                           | `asset.repository.ts` (upstream). `/assets/statistics` follows the viewer. The heatmap is Immich's query unchanged: it counts the caller's Locked Folder photos, so it counts their private photos too, locked or not                                                                                                                                                                                       |
| Trash, folders view, activity, duplicates, stacks                                                                | the trash timeline through `withTimeBucketAssetFilters`, and its restore-all and empty in `trash.repository.ts`; `view-repository.ts`, `activity.repository.ts`, `duplicate.repository.ts`, `stack.repository.ts` (upstream)                                                                                                                                                                                |
| Downloads: info and zip                                                                                          | `download.repository.ts` (upstream) takes the viewer; the zip re-checks `AssetDownload` in `checkAccess`, and both use the same check, because `requireAccess` is all-or-nothing                                                                                                                                                                                                                            |
| Shared links: payload, cover, asset access (individual, album, Space, contribution arms)                         | `sharedLinkAssetIsServable`; the album arm of `checkSharedLinkAccess`, which reads no visibility today (a Locked photo leaves its albums, a private one does not)                                                                                                                                                                                                                                           |
| Websocket pushes of asset objects (`on_asset_update`, `AssetUploadReadyV2`, `AssetEditReadyV2`)                  | sent to the owner's unlocked sessions only, through the session rooms every socket joins (`websocket.repository.ts` `handleConnection`), never to the user's room. The phones write these payloads straight into their database, so a hidden row would be undone; they get the row through sync                                                                                                             |
| Video streaming (HLS)                                                                                            | `hls.service.ts` (upstream) checks the asset in the URL, but `getSegment` never compares it with the streaming session's asset, so a session id from while the photo was allowed keeps serving segments through any viewable asset id. One upstream condition (`session.assetId` must match); Locked videos have the same gap, so it is worth sending upstream                                              |
| Upload duplicate checks (`bulkUploadCheck`, the DUPLICATE answer)                                                | the owner's own checks answer as today (backup needs them); a shared-link upload of a matching file does not add the private photo to the link (`addToSharedLink`, `base.service.ts`), but the DUPLICATE answer still gives that visitor its id, as Immich gives a Locked photo's (`getUploadAssetIdByChecksum` has no visibility filter): the Locked Folder's rule, and the visitor already holds the file |
| Workflows, album emails                                                                                          | private photos are not named in album emails to other people. A workflow run acts on the photo that triggered it, private or not, and on no other private photo (see "Who may see or act on a private photo", case 2)                                                                                                                                                                                       |
| The badge (`isPrivate` on the asset detail and in the time buckets)                                              | the owner only, on a session: `applyAssetResponseOverlay` (fork) for the detail; in the buckets a column next to `isFavorite`, two spreads in `getTimeBucket` (`gallery/utils/private-bucket.ts`), sent only to a viewer on a session, as an added field (rule 6)                                                                                                                                           |
| By-id reads and writes                                                                                           | `checkAccess`                                                                                                                                                                                                                                                                                                                                                                                               |
| Sync                                                                                                             | see Sync                                                                                                                                                                                                                                                                                                                                                                                                    |

The code map counted about 20 upstream files and 45 to 55 hook lines, sync included: more than the proposal said. Built,
it is more again: 64 upstream source files (44 server, 20 web) whose diff against `refs/upstream/v4.0.1` grew by 599
lines in all (559 server, 40 web), and 7 upstream test files by 26. The largest are `sync.repository.ts` (+54),
`asset.table.ts` (+40, the triggers declared on the table), `stack.repository.ts` (+40), `album.service.ts` (+38),
`shared-link.service.ts` (+28), `duplicate.repository.ts` (+27), `asset.repository.ts` (+24), `download.repository.ts`
(+23) and `asset.service.ts` (+22); no upstream file shrank. Method (2026-12-29, after the third merge of `main`, at
`91995ba2d31`): for each file changed since `91995ba2d31` that exists at `refs/upstream/v4.0.1`, the added plus removed lines of
`git diff --numstat refs/upstream/v4.0.1 -- <file>` now, minus the same at `91995ba2d31`; generated SQL
(`server/src/queries/`), the OpenAPI spec, the generated SDK (`packages/sdk/`), `docs/` and lock files left out; a
test file is a `.spec.` file or one under `test/`. Most of it is because the
Locked Folder is kept out of albums by a write (going Locked removes the photo from every album,
`asset-visibility-transition.service.ts`), so album paths never needed a read-time check, and out of phones by the apps
themselves. The PR lists every hook and reports the diff against the upstream tag.

### Counts and covers

- A count is computed for the viewer who asks (precedent: the L1 note in `album.repository.ts`): the unlocked owner's
  album count includes their private photos, everyone else's does not.
- **Stored choices are never changed by private mode; stand-ins are chosen when read** (the owner's decision,
  2026-12-27: "this is only about visibility"). An album's `albumThumbnailAssetId`, a Space's `thumbnailAssetId`, a
  stack's `primaryAssetId`, a person's `faceAssetId` and a Space person's face keep what the owner (or Immich's own
  picker) chose, a private photo included: the unlocked owner picks a private cover like any other. Marking and
  unmarking change none of them; they only touch the rows (`updatedAt`) so phones receive what they should now show.
- **Who sees the choice:** a viewer who can see the chosen photo. Anyone else, the owner while locked included, gets a
  stand-in, the same one on every read so nothing flickers:
  - an album or a Space: its newest photo the viewer can see (`fileCreatedAt` descending, then id); none, no cover;
  - a stack: its first member the viewer can see, preferring members in the stored primary's view (Timeline or
    Archive) so the stack stays where Immich shows it, then Immich's member order (`fileCreatedAt`, then id), chosen
    once in SQL (`standInId`) so every read path, phones included, agrees, with a count of
    only what they can see; one member left shows as a plain photo (no stack), none and the stack is gone, also for
    writes (`PUT /stacks/{id}` is refused as not found) and for `GET /stacks?primaryAssetId=`, which matches the
    primary the viewer is shown; unstacking and deleting still act on the whole stack, for the owner; a stand-in may be
    archived, as Immich allows an archived primary (`src/gallery/utils/stack-stand-in.ts`);
  - a person or a Space person: the same person's face on a photo the viewer can see, cropped when asked for (a person
    is there to be recognised, so a picture of them beats none), chosen as the largest face, then the newest photo,
    then the face id (Gallery's cover-quality scores come from a job and cannot be read in a query); no such face and
    the person is not listed for that viewer. Members and link visitors also get a 404 by id. The owner, while locked,
    still finds them by id and on their own phone (`PeopleV1` keeps the stored `faceAssetId`; the phone asks the server
    for the picture, which serves the stand-in), with no picture: a person seen only in the Locked Folder is treated
    the same way (#869), and this is never stricter than that. Marking touches the people pictured on the photo, so
    phones fetch the picture again, and deletes from members' phones a Space person now seen only on private photos
    (`shared_space_person_audit`). Immich's automatic face picks no longer skip private photos.
  - a Space person's counts and face, in REST as on phones: `faceCount` and `assetCount` are the stored counts less
    the faces and photos hidden from this viewer, counted as the stored counts are (`GalleryPersonRepository.getSpacePersonViewerFields`, built from `hiddenSpacePersonCounts`,
    `viewerFaceCount`, `viewerAssetCount` and `spacePersonViewerFaceId` in
    `person-private.ts`), and `representativeFaceId` is the same stand-in face sync sends, the one the thumbnail serves
    (a stand-in is on a photo online and in the Timeline or Archive, as a phone holds). The list's
    `minimumFaceCount` threshold, its sort of unnamed people by photo count, and the Space's people totals and face
    statistics use the viewer's counts too, in SQL, so paging stays right. The hidden part is computed once per query
    from `privatePhotosHiddenFrom` (`asset-private.ts`, the same rule turned round), not once per row. Phones get the
    strict form of the same counts in `SharedSpacePersonV1` (`syncedSpacePersonCounts`, the hidden part joined once for
    the Spaces of the phone's user in the upserts, once for the Space in a backfill); marking and unmarking touch every
    Space person pictured on the photos, so phones get the new counts.
  - a Space person's face links (`SharedSpacePersonFaceSync`): faces on private photos are not sent; marking writes
    `shared_space_person_face_audit` rows so phones drop the links, and unmarking touches them so they come back.
  - Space activity: the name of a person seen only on photos hidden from this viewer is removed from update, delete,
    merge, face-assign and face-detach rows at read time (the rows stay, so paging is unchanged); a person deleted
    while seen only on private photos is marked `privateOnly` on the row, and their name is withheld from everyone.
  - the admin's Face cleanup console: a person takes no name from a Space profile whose faces are all on private
    photos, in the person page (`personDisplayName`) as in its person search (`searchOwnerPeople`), as it reads no
    Locked photo. The People page does the same for its reader (`FaceIdentityRepository`: names, name search, sort
    and header figures).
  - the "unidentified people" filter (`hasUnidentifiedPeople`, `unidentified-people.ts`): a Space profile whose faces
    are all on photos hidden from the viewer names no face for them (`spacePersonNotOnlyPrivate` in `isNamedInSpace`),
    so the filter agrees with the names the viewer is shown (`private-mode-unidentified-people.medium.spec.ts`).
  - face suggestions (`face-person-verdict.repository.ts`, the one eligibility predicate every queue uses, personal
    and Space, reads and claims): only the owner's unlocked session sees or confirms a suggestion on a private photo.
- **Phones get the stand-in.** A synced row naming a photo the phone lacks breaks Immich's app (foreign keys, above), so
  the album, Space, stack and Space person streams send the stand-in id, computed for the strict form, as every album
  stream is (the owner's own album streams leave private photos out too): a phone always gets the locked view, the
  owner's included. A folded stack sends no stack row, and its last visible photo comes without `stackId`, on the
  owner's, partner, album (`syncAlbumAssetColumns`), Space, Space album and library streams. Marking and unmarking touch the albums and Spaces whose
  stored cover is the photo or which hold it while their cover is hidden, and the stack and its other members, so
  phones receive the change; that includes the Spaces holding the photo through a linked library or a Space album.
  Unmarking brings the chosen one back. The mark's member touch skips members another transaction is writing, as the
  triggers below do (`PrivateModeRepository.touchStacksOf`, `private-mode-mark-concurrency.medium.spec.ts`). A stand-in also changes when the photo standing in, or another candidate, is
  trashed, restored, moved between views, re-dated, restacked, moved to another library, goes offline, gets its
  thumbnail, or is deleted: migration `1802410000000-AddPrivateStandInTouch` adds three depth-guarded fork triggers on
  `asset`. `asset_private_stand_in_update` (AFTER UPDATE of `deletedAt`, `status`, `visibility`, `fileCreatedAt`,
  `stackId`, `libraryId`, `isOffline` or whether `thumbhash` is set) touches the stack holding a private photo and its
  other members; it and `asset_private_stand_in_delete` (BEFORE DELETE, while the photo's links still exist) touch the
  albums and Spaces whose stored cover is private that hold the photo (directly, through a library or through a Space
  album); `asset_private_stand_in_deleted` (AFTER DELETE, per statement) touches the stack and its remaining members,
  since a row trigger may not change rows its own statement deletes. The member touches skip members another
  transaction is writing (`FOR NO KEY UPDATE SKIP LOCKED`, `1802420000000-SkipLockedPrivateStandInMembers`): that write
  moves their `updateId` anyway, and waiting for it deadlocks with its own trigger, which waits for the stack. Immich's delete job removes rows without trashing them
  first (emptying the trash, library removal), so the delete arms are needed. Nothing runs on a server with no private
  photo. A user's deletion cascades into their photos below depth 0, as Immich's own audit trigger does, so it touches
  nothing: their stacks go with them, and an album or Space whose stored cover was theirs loses it through the foreign
  key, which re-sends the row. Left open: another user's album or Space with a private cover whose stand-in was one of
  the deleted user's photos keeps that stand-in on phones until its row next changes (a trigger at that depth could
  touch rows the same cascade deletes, which would make the user's deletion fail).
- **Where a stored cover id is shown:** album responses (`withAlbumCoverStandIns`, `src/gallery/utils/cover-stand-in.ts`),
  `GET /albums/names` (whose counts and dates also follow the viewer), Space cards, detail and mosaic, linked albums,
  shared-link responses and the link preview image (a public URL, so the strict form). Naming a cover the caller cannot
  see is refused, so a locked owner or an editor cannot set a private photo by id.
- Immich's automatic cover picks are Immich's again (they no longer skip private photos): a stand-in covers the case.
- The Locked Folder takes a photo out of its albums, so it changes stored covers; private mode, which only hides,
  changes none (never stricter than the Locked Folder).

### Live Photos and stacks

- A Live Photo's two halves are one photo, as in Immich: marking or unmarking either half, by its id, marks or
  unmarks both. When a video half is linked to a still that is already private (the metadata job links them after
  both uploads), the trigger `asset_live_photo_private` on `asset` marks the video half too, so no stream sends it to
  anyone else; no upstream code line. Unlinking leaves the video half private, and the owner unmarks it like any other
  photo. By id, each half is judged by its own flag, like any photo.
- Marking acts on the photos picked, as favorites do (`2026-07-20-per-user-favorites-design.md` §5.4). A locked viewer
  sees a stack's other photos, with a stand-in primary when the chosen one is private ("Counts and covers").

## Sync

Until PR 4, phones show no private photo. Everything is decided on the server, in the two writes of
`PrivateModeRepository` (`markPrivate(ids)`, `unmarkPrivate(ids)`) and a predicate on the streams. One other write
makes a photo private: the `asset_live_photo_private` trigger marks a video half when it is linked to a private
still. It writes no touches or Space tombstones. A video half is hidden, so no app shows it on its own; a partner's or
member's phone that already received the half before the link keeps that hidden row, as it keeps the hidden half of
a Locked photo, and gets nothing more. They take asset ids,
so PR 3 calls them when a tag write, a tag move or a rule change makes photos private or public. Each runs its sync
side (the tombstones, the `updatedAt` touches) in the same transaction as the `asset_private` write (one fork
repository, so the #595 reason against a transaction in `asset-visibility-transition.service.ts` does not apply), and
each acts only on the photos whose flag it changed, so running it again changes nothing.

- **The owner's streams** (`AssetSync` in `sync.repository.ts`, projected by `privateOwnerSyncAsset`): the row is
  sent with `visibility = 'hidden'`, no thumbhash and no `stackId` while it is private (a Locked photo stays `locked`).
  Marking bumps the asset's `updateId`, so the phones receive the hidden row; unmarking bumps it again with the real
  values. No delete, no device trash, no new upload, no child row without its asset. Without the stack id, the stack
  viewers that do not filter hidden (Immich's and the Flutter app's stack children, `remote_asset.repository.dart`; the
  Android app's stack strip, `DatabaseTimelines.kt`) leave it out. The owner's other streams (`AssetExifSync`, the owner's own faces through `AssetFaceSync`,
  `AssetEditSync`, `AssetOcrSync`, `AssetMetadataSync`, `MemoryToAssetSync`, `PersonSync`) send their rows for a private
  photo unchanged, before its first sync too: Immich sends them for a Locked photo the same way (no stream at
  `refs/upstream/v4.0.1` filters by visibility; the apps hide by the asset row), so this is the Locked Folder's rule
  (the canary sweep allows exactly these). The cost: the row's metadata, EXIF, faces and text stay in the owner's own
  phone database. Thumbnails and originals are refused by `checkAccess`.
- **Album streams leave it out for every receiver, the owner too.** `AlbumAssetSync` and `AlbumAssetExifSync` send the
  owner's own photos as well, with their real visibility (`sync.repository.ts`, no owner filter), which would undo the
  hidden row; and the album pages of Immich's app and the Flutter app list every linked row whatever its visibility
  (`timeline.repository.dart` `remoteAlbum`, upstream lines 205 and 254). So `AlbumAssetSync`, `AlbumAssetExifSync` and
  `AlbumToAssetSync` leave a private photo out for everyone, and marking deletes its album links (below). The owner's
  phones keep the photo through `AssetSync` alone. The native apps filter albums, and get the same streams.
- **Everyone else's streams** (partners, Spaces, libraries, Space albums): every upsert and backfill arm leaves private
  assets out, together with the rows tied to them (EXIF, album and Space links, faces, stacks, covers). Memory links,
  edits, OCR and metadata go only to the owner, so they have no arm for anyone else. Immich's app and the Flutter app keep foreign keys on (`mobile/lib/data/db/main/database.dart`, `PRAGMA
foreign_keys = ON`): a batch holding a row whose asset the phone lacks fails, is never acked, and that phone's sync
  stops there on every retry. An album row whose `thumbnailAssetId` is a private photo would do it, so the album, Space
  and stack streams send the stand-in ("Counts and covers"). The native apps have no foreign keys between synced tables and would store an
  orphan unseen. In the library arms the owner's branch skips `spaceVisibilityGate`, but not this filter: the owner's
  library-member streams would otherwise send the row with its real visibility, as the album streams would. The same
  holds for the cluster-group faces (`AssetFaceSync`, which sends faces on other owners' photos: the owner's own still
  come, through `syncNotPrivateUnlessOwn`) and the favourites stream (a user's favourite on someone else's private photo
  is left out; on their own it is sent, beside the hidden row). The Space streams use `spaceSyncGate`, which is
  `spaceVisibilityGate` and this filter together, in all 36 places; the four library arms put `spaceVisibilityGate`
  alone in the non-owner branch, since this filter already covers both branches there. Nothing static forces a new Space arm to use it:
  the Space guard accepts either name, so an arm with `spaceVisibilityGate` alone passes it, and only the canary sweep
  and the sync specs would catch the leak.
- **Marking deletes it from their phones.** Partners: a union arm in `PartnerAssetsSync.getDeletes`; plain albums: a
  union arm in `AlbumToAssetSync.getDeletes`, under its one `ORDER BY id` and its own `album_user` audience, so every
  member and the owner drop the link. Both arms read the flag itself: `asset_private.createId` is a v7 uuid like an
  audit id, so a photo marked since the phone's ack is deleted, and one marked, unmarked and marked again gets a new
  `createId` and is deleted again. The album arm sends a row per link, so its id is the `createId` with its last four
  bytes taken from the album: a phone acks each link on its own, and a sync cut between two links sends the rest. No tombstone table is needed, because the flag row stays as long as the photo is
  private (`src/gallery/utils/private-sync.ts`; three upstream lines per arm: `.clearOrderBy()`, `.union(...)` and `.orderBy(...)`). `PartnerAssetDeleteV1` only deletes
  rows on the phone; every app's `AlbumToAssetDeleteV1` handler deletes only the link row. Gallery's apps then prune a
  photo left with no path at the end of the sync; stock Immich's app does not (its prune is commented out at
  `refs/upstream/v4.0.1`, `sync_stream.service.dart`), so an album member who is not the owner also gets a
  `PartnerAssetDeleteV1` for the photo itself, a type every app already requests and applies to the asset row. The
  owner gets none (they keep the hidden row), and on unmark the album streams send the photo back.
- **Only to phones that could have had it.** A delete names the photo and, through the v7 `createId`, when it was
  marked, so it goes only where the photo could have arrived: the partnership, or the album membership and the album
  link, existed before the mark, and without an ack the phone's login (`SyncQueryOptions.sessionId`) predates it too,
  with one second of slack for the commit. A fresh install or a reset therefore learns nothing from these two arms
  about photos marked before it. The Space, Space-album and library deletes are different: they reuse the visibility
  purge tombstones (`shared_space_asset_audit`, `shared_space_album_asset_audit`, `shared_space_library_asset_audit`)
  that a flip to Locked or Hidden writes the same way, and their arms have no such floor, so a phone with no ack, or
  a member who joined later, receives a delete naming the photo's id, for a Locked photo as for a private one. That is
  the Locked Folder's rule; the sync spec allows `SharedSpaceToAssetDeleteV1` for a late joiner. With an ack, a photo uploaded and marked between two syncs still gets its delete, as Immich's own
  deletes do.
- **Stamped last.** `markPrivate` and `unmarkPrivate` write the flag's `createId` and touch the photo's `updateId` as
  their last statements (`PrivateModeRepository.stampLast`), so a sync running during the transaction cannot ack a
  later row and skip them: the window is the commit, as for Immich's own single-statement writes. Spaces,
  libraries and Space albums: the purge tombstones the Locked Folder uses (#757, `shared-space.repository.ts`,
  `2026-07-07-space-album-library-visibility-purge-design.md`), written by `PrivateModeRepository.markPrivate` in the
  same transaction as the flag.
- **Not rows in `album_asset_audit`.** The audience would be the same, but the fork has never written an upstream audit
  table from server code (rule 1: only the revert script writes one, `person_audit`), and after a switch back a stock
  server would read the rows as real deletes while the `album_asset` rows are still there; phones would not get those
  links back until the rows change.
- **Unmarking sends it back whole.** A row the phone deleted comes back only when its watermark passes the phone's ack.
  The emitter touches `updatedAt` on the asset, its EXIF (the "L4" note in `asset-visibility-transition.service.ts`), its
  album and Space links, faces and stack, as `emitDirectAssetVisibilityRestore` and `emitLibraryAssetVisibilityRestore`
  already do.
- `asset_private_audit` (filled on delete) is the flag's own tombstone for PR 4's stream, not the mark-time delete.

**What phones still show until PR 4.** From a sweep of every list and count in the three apps and Immich's, two things
the server cannot reach:

- A private photo still in the phone's camera roll shows on that phone's device-folder pages, in every app, because
  those pages list the phone's own files (the Flutter app does the same for Locked photos; the phone's own photo app
  shows the file anyway). The native apps link it to the server row, whose picture and details the server refuses while
  locked.
- A private photo in the trash shows in the Trash of Immich's app and the Flutter app (`timeline.repository.dart`
  `trash`, upstream line 332, filters only `deletedAt`): no picture (no thumbhash, thumbnail refused), but the EXIF the
  phone already has. Sending it as not trashed would hide it, but these apps trash and restore the phone's own files from
  `deletedAt` (`_syncAssetTrashStatus`), and the phone's files are the one thing this design must not touch. Both
  native apps' Trash leaves hidden out.

Free up space in the native apps counts the server copy as safe and offers to delete the phone's copy, as for any
backed-up photo; the original stays on the server. Phones that showed a private photo before it was marked may keep its
thumbnail in their cache: the Flutter app evicts none, the native apps skip disk caching only for Locked photos, and an
Android home-screen widget keeps its picture until its next refresh. PR 4 clears them.

## Unlock

- **Data.** `session_private_unlock`: `sessionId` (primary key, foreign key to `session.id`, cascade), `expiresAt` (null
  = until locked), `createdAt`. A new `session_pkey` group in `gallery-upstream-fks.json`. Logout, session cleanup and
  user deletion remove it through the cascade. A password change signs out the user's other sessions (upstream), which
  removes theirs, and `PrivateModeService.onAuthChangePassword` locks the session that changed it. A child session
  (`session.parentId`, e.g. casting) does not inherit it, so casting a private photo fails while unlocked (it fails
  closed). Tested in `test/medium/specs/gallery/private-mode-lock.medium.spec.ts`.
- **Endpoints** (fork controller `private-mode.controller.ts`, tagged Authentication beside the Locked Folder's):
  `GET /private-mode` (the setting, the admin cap, whether this session is unlocked and until when, the number of
  private photos, whether a PIN exists), `PUT /private-mode` (the setting), `POST /private-mode/unlock` with the PIN
  (the same bcrypt compare as `validatePinCode`), `POST /private-mode/lock`, and `POST /private-mode/release`
  (`{ to: 'ordinary' | 'locked' }`, the way out before turning it off). The state is also on the auth status response,
  as two added, optional fields,
  `privateUnlocked` and `privateUnlockedUntil` (rule 6: absent means locked, or an older server; the time is absent
  when unlocked until locked), filled by one fork call in `AuthService.getAuthStatus`. Unlocking needs a user session,
  as the Locked Folder's does: API keys and shared links are refused with upstream's "This endpoint can only be used
  with a session token" (unlock, lock, release, unmark, the album count), and are always locked.
- **Duration.** The owner's setting, fixed at unlock; no top-up, so no write on every request and a countdown that is
  true. "Until I lock" lasts until the owner locks, the session ends or the PIN changes. An admin may cap the longest
  unlock (`GalleryServerExtension`, rule 5); by default every choice is allowed. Lowering the cap shortens the
  unlocks already granted to what the new cap allows from when each began, and ends one already past it
  (`PrivateModeService.onConfigUpdate`, `capUnlocks`); raising or removing it changes none.
- **PIN change and reset.** A trigger on `user.pinCode` deletes the user's unlock rows, as `resetPinCode` locks every
  Locked Folder session: no upstream service line; the trigger is declared on the table, which adds 12 lines to
  `user.table.ts` against the upstream tag. A reset by password lets the password holder set a new PIN, and so unlock
  private photos; the settings page says so.
- **Live updates.** Lock and unlock send the existing auth-status resource event, with `/private-mode` and the asset
  lists, so the owner's other tabs on that session follow. Marking, unmarking and releasing also send the asset lists
  to everyone who may see the photos (partners, album users, Space members), read before the write. Expiry sends nothing: no job runs at the moment an unlock
  ends, and each tab knows `privateUnlockedUntil` and asks the server when its countdown ends. The countdown runs on
  the browser's clock and the views reload on the server's answer: a clock behind the server's only delays the
  reload, and when the server still counts the same unlock (a clock ahead) the tab locks the session, so the photos
  leave the screen when the countdown said they would, never under a locked view.
- **Who may change what** (owner, 2026-12-27). Marking is open to every caller that may update the photo: a locked
  session and an API key too, because marking only hides. Unmarking, and changing how long an unlock lasts, take an
  unlocked session. That holds while private mode is off too, when nothing is unlocked (turning it off locks every
  session of the user, after every check of the request has passed), so the length cannot change
  then: otherwise a locked session could turn it off (allowed with no private photos), choose "until I lock" and turn
  it on again. An API key does not get the count of private photos.
- **Limits kept as the Locked Folder's** (owner, 2026-12-27). No limit on wrong PIN tries, as the Locked Folder's
  unlock has none; one could come later for both. An admin can set a user's password and PIN
  (`PUT /admin/users/{id}`), then sign in as them and unlock: the Locked Folder has the same limit, and an admin who
  runs the server can read its database anyway. Private mode is visibility, not encryption.

## Settings and API

- **Setting.** Private mode on or off, and the unlock duration, per user, in a fork table `user_private_mode` (`userId`
  primary key, foreign key to `user.id`, cascade; a `user_pkey` entry in `gallery-upstream-fks.json`). Not user
  preferences: `memories.types` is the only fork setting stored there, inline in upstream's preferences DTO and
  defaults, with its own line in `revert-to-immich.sql` and the revert spec, and a stock server silently drops a key it
  does not know on the next save (`getPreferencesPartial`). Every other per-user fork setting kept on the server has a
  fork table (`shared_space_member` columns, `shared_space_album_hidden`, `face_identity_favorite`, `asset_favorite`,
  `cleanup_decision`), which costs no upstream line and goes with the revert. Turning it on needs a PIN (the page creates
  one if there is none). Off by default. The check never reads the setting: it gates only the web controls and the mark and
  unlock endpoints, so turning it off can't expose anything. Turning it off needs no private photos; the page offers
  "Mark all N as not private", "Move all to the Locked Folder" (both need an unlocked session) or cancel.
- **Marking.** `PUT /assets/private` `{ ids, isPrivate }`, beside `PUT /assets/favorites` in `GalleryAssetController`;
  owner only, for every id (a Space editor may change many things on a member's photo, never this). Refused while
  private mode is off. Marking only hides, so it works while locked and from an API key. Unmarking shows the photos to
  everyone they are shared with, so it needs an unlocked session, with one exception: the Undo after marking while
  locked may unmark, from the same kind of session, photos marked in the last two minutes.

**Truth table for the endpoints** (the role matrix, `server/test/medium/specs/gallery/private-mode-role-matrix.medium.spec.ts`,
takes its expectations from it). O owns the photos; they sit in a Space owned by S (O, E and V are its editor, editor
and viewer) and in O's album shared with the album editor A and the album viewer W; P is O's partner; N is in neither,
and M is an admin in neither. Everyone has a PIN. "Mode" is the actor's own private mode setting. The other actors act
from a session that is unlocked when their mode is on (locked for "unlock, right PIN", so the matrix sees the row
written). "Release all" acts on the actor's own private photos only. y = done, n = refused.

| Actor, mode                    | Mark | Unmark (marked earlier) | Unmark (just marked) | Unlock, right PIN | Unlock, wrong PIN | Lock | Release all | Turn off               |
| ------------------------------ | ---- | ----------------------- | -------------------- | ----------------- | ----------------- | ---- | ----------- | ---------------------- |
| O, locked session, on          | y    | n                       | y                    | y                 | n                 | y    | n           | n (has private photos) |
| O, unlocked session, on        | y    | y                       | y                    | y                 | n                 | y    | y           | n (has private photos) |
| O, API key, on                 | y    | n                       | n                    | n                 | n                 | n    | n           | n (has private photos) |
| O, any session, off            | n    | n                       | n                    | n                 | n                 | y    | n           | y (no change)          |
| O, API key, off                | n    | n                       | n                    | n                 | n                 | n    | n           | y (no change)          |
| P, S, E, V, A, W, N, M, on     | n    | n                       | n                    | y                 | n                 | y    | y (none)    | y                      |
| P, S, E, V, A, W, N, M, off    | n    | n                       | n                    | n                 | n                 | y    | n           | y                      |
| Shared-link visitor (O's link) | n    | n                       | n                    | n                 | n                 | n    | n           | n                      |

A refusal changes nothing: no flag, unlock or setting row is written.

- **Responses.** `isPrivate`, optional, through `applyAssetResponseOverlay`, only to the owner (nobody else gets a private
  asset to describe).
- **Time buckets.** An optional `isPrivate` column, one boolean per asset like `isFavorite`, through a spread in
  `TimeBucketAssetResponseDto` and a fork helper in `getTimeBucket`'s select and `array_agg` (about three upstream hook
  lines). It is true only in the unlocked owner's buckets, since nobody else gets a private row. Rejected: a batched
  lookup like the Space badge (`space-badges.svelte.ts`, `POST /assets/spaces`), which costs no upstream line, but that
  badge answers a question about other people (which Spaces hold a photo) that changes through their actions; this one
  is the viewer's own fact about the photo, the shape `isFavorite` already has in the payload. A lookup would cost a
  request per batch of thumbnails and on every navigation, could show a private photo without its badge for a moment,
  and would be one more endpoint for the oracles. Stock and native clients ignore keys they do not know (iOS `Codable`,
  Android `ignoreUnknownKeys`).

## Web

Screens: https://wormangel.github.io/gallery-private-mode/design/.

The state (`GET /private-mode`) is loaded once per tab by whichever piece shows first: the lock ring, the account
button, Settings, the private photos page, the share notices, a thumbnail's badge, the info row or a menu. Pages with no
top bar (an album, a person) opened by their URL get it from the badge and the menus (`private-menu-items.spec.ts`).

| Where                                         | What                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                            |
| --------------------------------------------- | --------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| Top bar                                       | Nothing while locked. While unlocked, an open lock in a ring that empties as the unlock runs out; clicking it locks                                                                                                                                                                                                                                                                                                                                                                                             |
| Account menu                                  | "Show private photos" (the PIN in a dialog) / "Hide private photos · 14 min"                                                                                                                                                                                                                                                                                                                                                                                                                                    |
| Photo menu                                    | "Mark as private" next to "Move to locked folder", with "Hidden while private mode is locked"; "Mark as not private" on a private photo                                                                                                                                                                                                                                                                                                                                                                         |
| Selection menu                                | "Mark as private" and "Mark as not private", on the timeline, albums, Spaces, favourites, archive and a person's page                                                                                                                                                                                                                                                                                                                                                                                           |
| Marking while locked                          | The photos leave the view at once, with an Undo toast                                                                                                                                                                                                                                                                                                                                                                                                                                                           |
| Thumbnails while unlocked                     | A small "Private" badge                                                                                                                                                                                                                                                                                                                                                                                                                                                                                         |
| Info panel                                    | "Marked private" (PR 3: "Private because of tag …", a link)                                                                                                                                                                                                                                                                                                                                                                                                                                                     |
| Sharing                                       | "N private photos in this album won't be shown on the link" when creating a link to an album or a selection, and "… won't be shown to them" when sharing an album with users: a line beside the excluded-count notice. Albums ask `GET /private-mode/albums/{id}` (the caller's own private photos in it, not trashed, no video halves; a login session with read access only); a selection is counted in the browser, since only an unlocked owner can select a private photo                                  |
| Account settings → Private mode               | On/off; "Unlock for" (5 min, 15 min, 1 hour, Until I lock), which asks for the PIN first while locked; the count of private photos with "Show"; one line on how it differs from the Locked Folder                                                                                                                                                                                                                                                                                                               |
| Private photos page (`/private`, from "Show") | Unlocked: a timeline of the user's own private photos (select all, download, "Mark as not private", after which they leave the page). Locked: the count and "Show private photos". With private mode off (or a server without it) the page sends to the photos page (owner, 2026-12-28). Served by an optional `isPrivate` filter on the timeline routes, which returns the caller's own private photos only on their own unlocked session and nothing to anyone else (`onlyOwnPrivateFor`, `asset-private.ts`) |
| Lock, unlock, expiry                          | Every timeline reloads (`privateMode.onViewChange`, wired into `TimelineManager` by `reloadOnPrivateViewChange`), every other open query is refetched, the page's route data is loaded again (`invalidateAll`: the People page, an album, a person), and the viewer closes on a photo no longer allowed; a lock also ends the selection. What loads its own data reloads on `privateMode.viewVersion` or `onViewChange`: every filter panel is mounted again (`{#key privateMode.viewVersion}`; `private-filter-panels.spec.ts` finds every mount), the map fetches its markers and dates again, and a Space's Photos page (the new-photos count) and People page fetch again                                                                                                                                                                         |

The PIN prompt today is a full page (`routes/auth/pin-prompt`); private mode needs a dialog, so the page stays where it
is. The countdown comes from `unlockedUntil` on `GET /private-mode`, and each auth-status fetch updates it from `privateUnlockedUntil`. Strings go in `i18n/gallery/` (en
and the nine maintained locales).

**Media after a lock.** Thumbnails, originals and video segments are sent `private, max-age=86400`, with
`stale-while-revalidate` (`CacheControl.PrivateWithCache`, `utils/file.ts`), Locked photos included; Gallery keeps that.
The web never asks for a private photo's address while locked, so a copy the browser kept is reachable only by reading
its cache, which this feature does not protect against (it is not encryption). In S3 redirect mode a presigned address
handed out while unlocked keeps working until it expires (`IMMICH_S3_PRESIGNED_URL_EXPIRY`, one hour by default), as
for a Locked photo.

The top bar and the account menu (`NavigationBar.svelte`, `AccountInfoPanel.svelte`) have no fork hook yet: one line
each, rendering a fork component.

## Tag rules (PR 3)

- `tag_private`: one row per tag whose whole branch is private, keyed by tag id (a tag belongs to one user); children
  come from `tag_closure`. A table rather than tag ids in user preferences, because its foreign key follows a deleted tag.
- One more branch in `isPrivate`. With no rules, no tag lookup.
- Every write that can change the answer calls the sync emitter: tagging and untagging, a tag move or delete, a rule
  added or removed, tags from XMP sidecars and Auto-Classification.
- Settings → "Tags that make photos private" (every level, with counts); the info panel says "Private because of tag …".

## Phone apps (PR 4)

The same quiet lock: nothing while locked, the ring while unlocked, lock and unlock in the account sheet, the Locked
Folder PIN. A new sync type, asked for only by an app that can lock, carries the true visibility and the flag; private
photos reach that app only while its session is unlocked, and on lock, on expiry and on start it deletes them from its
database and its thumbnail cache. Both native apps in the same PR, with a What's new entry.

Its own PR, after this one (owner, 2026-12-28). The apps are released on their own schedule, so an app with PR 4 will
run against servers without private mode, sometimes for weeks: it treats a missing `GET /private-mode`, a missing field
or a sync type the server does not offer as "private mode not available", shows no control, and never fails or shows an
error because of it (rule 6). Each app tests that pairing.

## Versions

| Pairing                                        | What it sees                                                                                                                                                          |
| ---------------------------------------------- | --------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| Stock Immich app on a Gallery server           | No private photo, but for the two limits under Sync. Its owner's own rows arrive hidden, without album links; others' never arrive. Marking on the web hides it there |
| Older Gallery app (any version before PR 4)    | The same                                                                                                                                                              |
| App with PR 4 on a server without private mode | No lock control (the server does not offer the sync type); everything as before                                                                                       |
| Web                                            | Served by the server, always the same version                                                                                                                         |
| Stock Immich server on a Gallery database      | The fork tables are invisible to it: private photos are ordinary photos, shown to everyone they are shared with                                                       |
| An older Gallery after a downgrade             | Reached only once no photo is private: `down()` refuses until then (see below)                                                                                        |

## Switching back

`immich-admin switch-to-immich` counts private photos in its `check()`, before it changes anything, and `--dry-run`
reports the count. If there are any, it says so: Immich has no private mode, so they will show in the timeline, albums
and links like any other photo. Its summary gives the count, then it asks "Move the private photos to the Locked Folder? [Y/n]", as it asks
about Spaces (`switch-to-immich.command.ts`). Yes moves them, as the Locked Folder's own move does
(`asset-visibility-transition.service.ts`): out of their albums, and out of the archive, since a visibility is one
value; and out of their individual links (below). No leaves them as ordinary photos. `--yes` takes the default; `--private-as-ordinary`, beside `--discard-spaces`
and `--keep-favorites`, takes the other. The answer reaches the script as a `gallery.private_photos` session setting, as
`gallery.convert_spaces` does. The switching guide in `docs/docs/guides/` says the same. `scripts/revert-to-immich.sql`
drops `asset_private`, `asset_private_audit`, `session_private_unlock`, `user_private_mode`, the five triggers (the
`user.pinCode` lock, the Live Photo pairing, the three stand-in touches) and their functions; PR 3 adds `tag_private`
to the list. The move itself is the script's own copy (a step of section 0b), not a call to the server: the script
runs on a database with no Gallery server to call. On the same photos it ends in the same visibility, album and link
rows as `PrivateModeService.releasePrivatePhotos`: both also take the photos out of individual shared links, which
Immich's own Locked move leaves in place, and an individual link reads no visibility, so it would serve them again.
The script also drops an individual link it leaves empty, as its other link prune does; the service leaves the owner
their link. A medium test in `private-mode-release.medium.spec.ts` runs both on the same seed and pins that one
difference.

**Downgrading.** A migration's `down()` cannot ask (`gallery-migrations.ts` takes `run` or `revert`, no options), and an
older Gallery has nowhere to put "private". So `down()` refuses while any photo is private, as
`1790900000000-SplitSharedPersonGroups` refuses while split groups exist: the error gives the count and the two ways
out, and the private flags, settings and unlocks stay. Reverts go newest first, so the stand-in triggers
(`1802420000000-SkipLockedPrivateStandInMembers` and `1802410000000-AddPrivateStandInTouch`, which hold no data) are
undone before `AddPrivateMode` refuses; the migration spec checks both. `immich-admin private-photos --to-locked` moves them all to their owners' Locked Folders, as
above; `--make-ordinary` unmarks them, and they show to everyone they are shared with. `switch-to-immich` does not call
this code: it passes the answer to the script, which moves the photos itself (above). Each owner can do either beforehand in Settings → Private mode. With no private photo left, `down()` drops the
tables: the settings and unlocks left mean nothing to an older Gallery. `docs/docs/install/upgrading.md`, "Rolling back
to an earlier release", gets the step.

## Query cost

Measured on `main` `4f571ac220c` with a medium probe in the shape of #1605's: the real `getTimeBuckets`,
`getTimeBucket` (one month) and `searchMetadata` (first page) SQL, the check added after `deletedAt is null`, run with
`EXPLAIN ANALYZE`, best of three, on one owner's library with 1,000 other sessions in the session table. The probe
was kept outside the repository (in the job folder, 2026-12-27), so these numbers cannot be reproduced from the tree;
the guard below pins the plan shape they depend on. Every form
returned the same rows as the baseline when unlocked, and the right rows when locked. Milliseconds, baseline → locked
(unlocked within 15% of locked):

| Library | Private | Month list, `NOT EXISTS` form | Month list, `OR` form | One month  | Search page |
| ------- | ------- | ----------------------------- | --------------------- | ---------- | ----------- |
| 20,000  | none    | 3.5 → 8.2                     | 7.8                   | 3.2 → 3.4  | 0.14 → 0.22 |
| 20,000  | 100     | 3.8 → 4.7                     | 4.3                   | 3.2 → 3.3  | 0.14 → 0.23 |
| 20,000  | 10%     | 4.1 → 4.8                     | 9.3                   | 3.2 → 3.3  | 0.14 → 0.26 |
| 200,000 | none    | 19.3 → 38.0                   | 84.4                  | 2.4 → 2.8  | 0.14 → 0.21 |
| 200,000 | 100     | 18.9 → 27.8                   | 50.0                  | 2.6 → 2.5  | 0.15 → 0.21 |
| 200,000 | 10%     | 23.1 → 30.4                   | 93.5                  | 2.5 → 3.7  | 0.15 → 0.29 |
| 200,000 | 50%     | 22.9 → 38.5                   |                       | 2.4 → 14.0 | 0.14 → 0.48 |

- The month list scans the whole library; the check adds 7 to 19 ms at 200,000 photos, once per timeline load.
  With an empty `asset_private` Postgres picks a nested-loop anti-join, the 38 ms row; with rows, a hash anti-join.
- The `OR` form is planned as a correlated subquery run per row: four times the baseline. The cost guard pins the
  `NOT EXISTS` form.
- `asset.id NOT IN (SELECT …)` was as fast as the baseline while `asset_private` was small, but it is fast only as a
  hashed subquery, built from every private photo on the server, not the viewer's. When the planner expects that list
  not to fit in `hash_mem` (`work_mem`, 4 MB here, times `hash_mem_multiplier`), it plans a subquery that scans the list
  for every row. The build alone took 10 ms on one search page at 100,000 private photos. Rejected.
- One month and search pages use the asset index and read few rows; 50% private is a stress case, not an expected one.

The guard (`private-mode-query-cost.medium.spec.ts`) reads plans, not timings, as
`filter-parent-tags-query-cost.medium.spec.ts` counts rows read: on 3,000 photos, 300 of them private, one
timeline-shaped query (not the three production queries) is planned for three viewers (strict, the
unlocked owner, another user on a session), and it fails when `asset_private` runs as a per-row subplan instead of an anti-join. The rejected `OR`
form is planned beside it as a control and must show the subplan, so the test proves it can tell the two apart. The Space
people counts have their own plan test in `private-mode-faces-review.medium.spec.ts`.

## Tests

Rule 7, and the maintainer's request on the proposal: nothing may leak.

**Truth table.** The tests take their expectations from this table, not from the production check.

| Viewer                                               | Not private | Private                     | Private and archived       | Private, in an album / Space / link | Private, video half |
| ---------------------------------------------------- | ----------- | --------------------------- | -------------------------- | ----------------------------------- | ------------------- |
| Owner, locked                                        | shown       | hidden                      | hidden                     | hidden                              | hidden              |
| Owner, unlocked (this session)                       | shown       | shown, badge                | where archived photos show | shown                               | through the still   |
| Owner, another session                               | shown       | hidden                      | hidden                     | hidden                              | hidden              |
| Owner, API key                                       | shown       | hidden                      | hidden                     | hidden                              | hidden              |
| Partner                                              | shown       | hidden                      | hidden                     | hidden                              | hidden              |
| Space owner / editor / viewer, album editor / viewer | shown       | hidden                      | hidden                     | hidden                              | hidden              |
| Shared-link visitor (individual, album, Space link)  | shown       | hidden                      | hidden                     | hidden                              | hidden              |
| Other user, admin who is not a member                | as today    | hidden                      | hidden                     | hidden                              | hidden              |
| Owner's phone, any app until PR 4                    | synced      | row synced as hidden        | row synced as hidden       | row synced as hidden                | hidden              |
| Anyone else's phone                                  | synced      | not synced, deleted on mark | not synced                 | not synced                          | not synced          |

"Hidden" includes counts, covers, people, map, memories, statistics, downloads, websocket pushes and existence by id (as
for a photo the viewer cannot see).

**What enforces it.**

- `access-oracle.medium.spec.ts` and `rbac-oracle.medium.spec.ts`: private fixtures (own, archived, in a Space, in an
  album, in an individual link, a contribution, a stack primary and member, a video half) and an `ownerPrivateUnlocked`
  actor. Only that actor's snapshot may gain the private labels. The RBAC oracle also gets the surfaces it lacks today:
  people, smart search and smart facets, bucket covers, the heatmap, activity, album covers, Space cards, stack children.
  Beside the snapshots, checks a reader can follow: a count beside a list of the same request equals the list's length;
  the unlocked owner is granted each of their private photos, the unlocked space editor only their contribution, the
  owner's API key what the locked owner is, and an admin who is no member no private photo; and the fixtures the
  shared world leaves out (a private face joined to an identity, private stacks in an album, a tag used only on a
  private photo, a private Space cover) are shown to the unlocked owner only. A call that fails with anything but an
  HTTP exception fails the oracle instead of being recorded.
- A canary sweep (medium): one private photo with unique markers (id, file name, city, tag, person, description), and
  three more private photos swept by their ids: one in the trash, and a Live Photo's still and video half (Hidden, with
  a thumbhash, so the owner's phones must get the half as hidden with none); every
  GET route, found by reflection as `controllers/index.spec.ts` finds them, and every sync stream, called as each actor;
  no marker may appear where the truth table says hidden. A route the sweep can't call must be listed with its reason.
  Built as `test/medium/specs/gallery/private-mode-canary-sweep.medium.spec.ts`: real HTTP through the production
  controllers and guard, 14 actors, 178 of the 196 GET routes (the 18 others are listed with their reasons; a route
  without `@Authenticated` is refused by the guard, so it would answer no one and fail the sweep; 15 of the 178 answer
  no actor, each listed with its reason), every by-id route with each of the four private photos' ids, the Favorites
  filter with the owner's hearts shared with the Space (the canary's among them), the POST routes
  that only read (search, search options, download info and archive; smart search needs the mocked encoder and is in
  the RBAC oracle), and all 51 sync request types; it also fails if the unlocked owner misses a marker, if an actor
  misses the ordinary photo beside the canary on a route or on the sync streams its relation gives it, or if an
  allowance is never used. A string sweep cannot see a count; counts are the RBAC oracle's. Other writes (POST, PUT,
  PATCH, DELETE) are covered case by case, each with a control: `private-mode-writes`,
  `private-mode-activity`, `private-mode-space-album-contributions`, `private-mode-space-face-writes` and
  `private-mode-faces-review` (`test/medium/specs/gallery/`).
- The two static gates run in `src/gallery/utils/private-mode-gates.spec.ts`, over one program of the whole server (each
  needs the TypeScript checker over all of `server/src`; built once, they take about half the memory of a full type
  check). Their lists are in `test/gallery/`.
- The viewer gate, `test/gallery/private-viewer-gate.ts`: every call that leaves a viewer out, or an options object
  that carries one, is listed with its reason (see "A forgotten viewer cannot pass for a strict one").
- The photo-read gate, `test/gallery/private-read-gate.ts`: with the TypeScript checker it finds every
  function in `server/src` that reads a table about a photo (one with a photo or face column, found from the schema),
  follows its calls, and lists those that never reach the check. Each is allowlisted (`file::function`) with one of
  nine reasons and, above it, the evidence from its callers; classifying the first 696 found eight gaps, fixed. It
  shows the check is on the path, not that it is used right; the tests above show that. Beside it,
  `asset-private-gate.spec.ts` keeps the `asset_private` table to the files listed under "The check". The older
  Space guard (`shared-space-album-scope.guard.spec.ts`) only gained the `spaceSyncGate` marker.
- Sync specs per stream and receiver (`sync-private-mode.spec.ts`, `-deletes`, `-stand-in-touch` and `-receivers`):
  mark and unmark for the owner, a partner, an album member, a Space member of each role and a library member; marking
  twice sends nothing more to the owner, a partner or an album member; a stock app and a Gallery app (a request naming
  a fork type) get the same rows; a fresh phone of the owner, a partner or an album member gets no EXIF, album link or
  stack naming a photo the batch does not deliver (the Space and library receivers are not in that check); the owner
  never gets `AssetDeleteV1` for a mark; no album stream carries a private photo to anyone, its owner included; the owner's row
  has no `stackId` or thumbhash; websocket pushes reach only unlocked session rooms (the routing in
  `private-outbound.spec.ts`, its query against the database in `private-mode-push-recipients.medium.spec.ts`).
  **What the safety nets found** (2026-12-27, all fixed unless marked): the canary sweep found Space members reading a
  tag used only on another member's private photo; the photos of a Space person including private ones, for Space
  members, the locked owner and an API key; every Cleanup view (rewind, calendar, queues, counts) reading the owner's
  private photos while locked, and Cleanup's commit acting on them; and the admin's face-repair crop and preview of a
  face in a private photo. The RBAC oracle found person statistics leaving out the unlocked owner's own private photos,
  and a stack's detail giving the locked owner and partners the id of a private primary and counting it (closed by the
  stand-ins). The canary also confirmed the person cover and name gap (closed by the person stand-in) and lists the admin library manifest,
  which includes private photos as it includes the Locked Folder (kept: "Never stricter than the Locked Folder"). Widening the viewer gate to
  options objects found the person statistics and the person lookup by Space profile.

- The way back: `down()` refuses with private photos and changes nothing, and both answers of the switch script leave
  the expected rows (`database-migration.service.spec.ts`, "private photos on the way back"); `private-photos
--to-locked` and `--make-ordinary` through the command, and the script's own move against the service's
  (`private-mode-release.medium.spec.ts`). The Revert Validation workflow seeds a private photo and checks only the
  default answer (moved to the Locked Folder, out of its album and link).
- A role matrix (model `shared-space-hide-timeline-role-matrix.spec.ts`) for marking, unmarking, unlocking, locking and
  turning private mode off: every actor × private mode on/off × operation, checking the database after a refusal. The
  two settings gates it does not vary, turning on without a PIN and an "unlock for" past the admin's cap, are in
  `private-mode-settings-gates.medium.spec.ts`, which also checks that a refusal writes nothing.
- The cost guard ("Query cost"); it plans the rejected `OR` form as its own negative control.
- Mutation checks: each spec that records one in its header was run once with the code it guards changed (the check,
  a filter, a gate or a projection) and failed. `private-mode-like-locked-folder`, `-query-cost` and `-show-private`
  record none.
