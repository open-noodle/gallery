# Space people: sync them to the native apps like personal people

Status: draft, 2026-12-04. Server side only; the native iOS (`feat/native-ios`) and Android (`feat/native-android`)
apps implement the client side in their own branches, against the contract below.

## Why

Opening a space's People page in the native apps waits on `GET /shared-spaces/{id}/people` every time. Personal
people open instantly because they are never fetched: the server syncs the viewer's `person` rows (`PeopleV1`) and
the faces on their photos (`AssetFacesV3`), and each app builds the list with a local query (Android
`DatabaseCollections.kt` `PEOPLE`: person × asset_face × remote_asset, visible and not deleted, named or on enough
photos; iOS `PeopleQueries.swift`). Space people have no such stream. iOS caches the last response and refetches it
on every open; Android refetches the list, each person and their photos on every visit.

The owner wants the People page of a space to open instantly and stay correct without asking the server, built
**as close as possible to the existing personal-people pattern**: sync the raw rows, let the app compute the list.
Only the list must be local; tapping a person may still load that person's photos from the server.

## Goals

- Both native apps can build a space's People list from local data, with no request, matching what
  `GET /shared-spaces/{id}/people` (unfiltered, `withHidden=false`) returns: same people, names, nicknames, favorites,
  order.
- The data arrives through `POST /sync/stream` with the same shapes and mechanics as the existing streams: upserts by
  `updateId`, deletes from audit tables, per-space backfill when a member joins.
- Stock Immich clients and the Flutter app see no change.

## Non-goals

- A person's photo page, detail and edits (stay server requests).
- The Pets filter (`type=pet`), name search, time-scoped lists and paging. The Pets filter drops per-species groups
  with a check on `pet_search` that no synced row carries; it stays a server request (author's call; can be added
  later with a field on the person row).
- The Flutter app (`mobile/`). It can adopt the streams later.
- Other per-visit calls (space page extras, memory lane, global People page, tags): later, each its own design.

## Anti-goals

- A member receives people, faces, nicknames or favorites of a space they are not in, or another member's
  nicknames or favorites.
- Any existing sync type changes shape or frequency for apps that do not request the new ones.

## Approaches considered

**A. Sync the rows; the app computes the list (picked).** The personal-people pattern applied to spaces: stream space
person rows, the faces in the space's photos and the links between them, plus the viewer's own nicknames and
favorites. The app already holds the space's photos (all three ways a photo is in a space: `SharedSpaceAssetsV1`,
`LibraryAssetsV1`, `SharedSpaceAlbumAssetsV1`), so it can apply the server's "visible face on a visible photo in this
space" check itself. Exact, offline, no refetch. Cost: five request types, four audit tables, an RBAC matrix.

**B. A change marker on the space and member rows; the app caches the server's list.** Smaller server change, but
the app still refetches per change, and the marker re-sends existing rows to every client including Flutter (space
row on every recognition write, member rows on every favorite change, waking timeline queries). Not the existing
pattern.

**C. Server-projected per-viewer rows.** Hard to checkpoint: a photo leaving a space changes the list without
touching any person row.

The owner picked A on 2026-12-04, asking to keep it as close as possible to the existing pattern.

## Design

### Request types and entity types

All five are fork request types. The server lists them in `syncRequestTypes` (`GET /server/features`), which both
native apps already read before choosing what to request; stock Immich and Flutter clients never request them. They
are placed in
`GALLERY_SYNC_ORDER` after the shared-space asset types (faces must arrive after the photos they sit on) and before
the memory types (which must stay last). Each is modeled on an existing stream, named in the last column; the
builder copies that stream's handler, query and test shape.

| Request type                   | Entity types                                                                          | Source                                       | Modeled on                         |
| ------------------------------ | ------------------------------------------------------------------------------------- | -------------------------------------------- | ---------------------------------- |
| `SharedSpacePeopleV1`          | `SharedSpacePersonV1`, `SharedSpacePersonBackfillV1`, `SharedSpacePersonDeleteV1`     | `shared_space_person`                        | `SharedSpaceMembersV1`, `PeopleV1` |
| `SharedSpacePersonFacesV1`     | `SharedSpacePersonFaceV1`, `SharedSpacePersonFaceBackfillV1`, `SharedSpacePersonFaceDeleteV1` | `shared_space_person_face`           | `SharedSpaceToAssetsV1`            |
| `SharedSpaceAssetFacesV1`      | `SharedSpaceAssetFaceCreateV1`, `…UpdateV1`, `…BackfillV1`                             | `asset_face` of faces linked in the space    | `SharedSpaceAssetsV1`              |
| `SharedSpacePersonAliasesV1`   | `SharedSpacePersonAliasV1`, `SharedSpacePersonAliasDeleteV1`                          | the viewer's `shared_space_person_alias` rows | `AssetFavoritesV1`                 |
| `SpacePersonFavoritesV1`       | `FaceIdentityFavoriteV1`, `FaceIdentityFavoriteDeleteV1`, `PersonIdentityV1`, `PersonIdentityDeleteV1` | the viewer's `face_identity_favorite` and own `person_identity` rows | `AssetFavoritesV1` |

Names are proposals; the builder may adjust them to the fork's naming conventions before the API is generated.

### Payloads

- **`SyncSharedSpacePersonV1`**: `id`, `spaceId`, `name`, `birthDate` (`YYYY-MM-DD` or null, as the REST
  response sends it), `isHidden`, `type` (`person` / `pet`),
  `identityId`, `representativeFaceId`, `faceCount`, `assetCount`, `createdAt`, `updatedAt`. It follows
  `SyncPersonV1` where the fields exist. `assetCount` is the stored count the server's list uses for the
  `minFaces` threshold and the order; the app uses it the same way, so its list matches the server's even where
  that count is approximate. **Delete:** `{ personId, spaceId }`.
- **`SyncSharedSpacePersonFaceV1`**: `{ spaceId, personId, assetFaceId }` (`spaceId` joined from the person).
  **Delete:** `{ personId, assetFaceId }`, the table's key. The server moves a face between persons by rewriting
  `personId` in place (`reassignPersonFaces`, `reassignPersonFacesSafe`, the partial reassignment in
  `face-identity.repository.ts`), so the link table's update trigger writes the **old** key into the audit table
  whenever `personId` changes; the app receives a delete for the old link and an upsert for the new one.
- **Space asset faces**: reuse `SyncAssetFaceV3` unchanged (the fork already reuses `SyncAssetV1` for space
  assets). `personId` carries the same value `AssetFacesV3` would send, so the same face arriving through both
  streams writes the same row. The app stores these in its existing `asset_face` table. Entity types:
  `SharedSpaceAssetFaceCreateV1`, `SharedSpaceAssetFaceUpdateV1`, `SharedSpaceAssetFaceBackfillV1`. Update events
  carry two ack parts (`<updateId>|<faceId>`), because all the faces of one photo can share a checkpoint; the app
  acks them like any other event.
- **`SyncSharedSpacePersonAliasV1`**: `{ personId, alias, userId }` for the viewer's rows only. **Delete:**
  `{ personId }`.
- **`SyncFaceIdentityFavoriteV1`**: `{ identityId }`, viewer only. **`SyncPersonIdentityV1`**: `{ personId,
  identityId }` for persons the viewer owns, where `personId` is `person_identity.personGroupId`, the same value
  `SyncPersonV1.id` carries (`PersonSync` selects `personGroupId as id`). Deletes carry the same keys. With `PeopleV1` (which already carries
  `isFavorite`), these let the app apply the server's rule from `src/gallery/utils/identity-favorite.ts`: a space
  person is a favorite when the viewer owns a person linked to its identity and that person is a favorite, or,
  when they own none, when a `face_identity_favorite` row exists.

### Schema (fork tables only)

| Table                              | Adds                                                                   |
| ---------------------------------- | ---------------------------------------------------------------------- |
| `shared_space_person`              | already has `updateId`; new `shared_space_person_audit` + delete trigger |
| `shared_space_person_face`         | `updateId` (+ update trigger), new `shared_space_person_face_audit` + delete trigger |
| `shared_space_person_alias`        | `updateId`, new `shared_space_person_alias_audit` + delete trigger     |
| `face_identity_favorite`           | `updateId` (+ update trigger), new `face_identity_favorite_audit` + delete trigger |
| `person_identity`                  | `updateId` (+ update trigger; it has none today), new `person_identity_audit` + delete trigger |

`face_identity_favorite.identityId` and `person_identity.identityId` change in place when identities merge (both
foreign keys are `ON UPDATE CASCADE`, and `face-identity.repository.ts` rewrites `person_identity.identityId`). As for
the link table, their update triggers write the old key into the audit table when a key column changes, so the app
drops the old row.

Audit triggers follow the existing ones (`shared_space_member_delete_audit`, `shared_space_asset` audit): statement
-level, and skipped when the delete is a cascade from the space being deleted, since `SharedSpaceDeleteV1` already
tells the app to drop the whole space. The alias table's delete trigger skips aliases whose person row is gone, the
same way. The link table's delete trigger also skips links whose person row is gone
(a cascade from a person delete, detected the way the existing triggers detect a space cascade, by checking whether
the parent row still exists): `SharedSpacePersonDeleteV1` tells the app to drop that person and its links. The audit tables are cleaned by `cleanupAuditTables` like the others.

`asset_face` (upstream) needs nothing new: it already has `updateId`.

One fork migration, numbered above the newest upstream migration, adds the columns, audit tables and triggers. Its
`down()` drops them; all of it is derived sync bookkeeping, so there is nothing to move back. `revert-to-immich.sql`
drops the new tables and trigger functions; the revert spec covers them. No foreign key onto an upstream key is
added beyond what the audit tables need; any that is goes in `gallery-upstream-fks.json`.

### Scope rules (who receives what)

- Space-scoped types (people, person-face links, asset faces) go to members of the space, through
  `accessibleSpaces`, exactly like `SharedSpaceToAssetsV1`.
- Asset faces: only faces linked to a person of a space the viewer is in (a join through
  `shared_space_person_face`), on photos that pass `spaceVisibilityGate` and are not trashed for create and backfill
  (the same M-2 rule as space assets; the update side stays unfiltered so changes reach phones that hold the face).
- Aliases and favorites: only the viewer's own rows.
- A space with `faceRecognitionEnabled = false` still streams (the rows mostly do not change while it is off), and
  the app shows the empty state from the synced space row, as the server does. Author's call: filtering the streams
  by the flag would need a re-backfill when it is switched back on.

### Backfill on join

When a member joins a space (a new `shared_space_member.createId` past the checkpoint, as
`syncSharedSpaceMembersV1` handles today), the three space-scoped types backfill that space: persons, links, and
faces. Aliases and favorites are per user and need no backfill.

### What the app does (client contract)

- Requests the five types only when the server declares them (both apps already decide requests from what the server
  declares; `SyncServerFacts` on iOS). Against an older server it keeps today's fetch-and-cache behaviour.
- Stores space persons, links and aliases in new tables; faces in its existing `asset_face` table (both apps' tables
  have no foreign key on `person_id`, so a face whose person the viewer does not hold is stored as is, and the
  personal queries, which join `person` on `owner_id`, never see it). Each new table takes part in the app's reset
  sweep (`mark`) like the existing ones; a face row arriving through both `AssetFacesV3` and this stream must not be
  swept while either still holds it.
- Drops a space's persons and links when it drops the space (`SharedSpaceDeleteV1`, which is also how a member who
  leaves hears of it), and a person's links and the viewer's alias for it when it receives
  `SharedSpacePersonDeleteV1` (no separate alias or link deletes are sent for a deleted person).
  A face no stream references any more may be removed by the app's own housekeeping.
- Builds the list with the server's rules from `getPersonsBySpaceId` and `getSpacePeople`:
  - persons of the space, not hidden; pets only when the space's `petsEnabled`;
  - with at least one face that is visible, not deleted, on a photo that is not trashed, has visibility `timeline` or
    `archive`, and is in the space by any of the three ways. "In the space" is the predicate each app's space
    timeline already uses (Android `ScopeTimelines.kt`, the iOS equivalent), so the People page and the space's
    photo grid agree; the album-arm streams already leave out trashed albums server-side;
  - named (the shared `name` is not empty; an alias does not count), or `assetCount >= minFaces` (the
    `minFaces` value the apps already read for the personal list);
  - shown name: the viewer's alias, else the name; favorite by the identity rule above;
  - ordered: favorites first, then by trimmed shared name ascending with unnamed last, unnamed ones by `assetCount`
    descending, ties by `id` (`getPersonsBySpaceId`'s `orderBy`; hidden people are already excluded).
- Uses the server's stored `assetCount`, not a local photo count as the personal list does, because the server's
  space list uses the stored count for the threshold and the order; counting locally would drift from the server.
- Known difference: the server also excludes faces on offline library files (`asset.isOffline`), which no space
  asset stream carries. A person seen only in offline library files stays on the phone's list until the file is
  removed. Accepted.

### Version pairings

| App           | Server         | Sees                                                                             |
| ------------- | -------------- | -------------------------------------------------------------------------------- |
| new native    | new            | the five new types; People page built locally                                    |
| new native    | older Gallery  | types not declared, so not requested; today's server fetch and cache             |
| older Gallery app / Flutter | new | nothing new: it does not request the types                                   |
| stock Immich  | new            | nothing: it never requests these types                                           |

### Backwards compatibility (owner requirement)

The owner requires that nothing breaks for the Immich app or existing Gallery apps.

- **No existing sync type changes.** No field is added to, removed from or retyped on any existing entity type, and
  no existing stream's query, order or frequency changes. The new types reach only a client that names them in its
  request, and the stock Immich app, the stock CLI and the Flutter Gallery app never do.
- **No change on upstream tables.** The migration touches only fork tables (`shared_space_person`,
  `shared_space_person_face`, `shared_space_person_alias`, `face_identity_favorite`, `person_identity`) and adds
  fork audit tables. A stock Immich server booting on a Gallery database (rule 2) sees no new object on its own
  tables. `revert-to-immich.sql` removes everything added.
- **No REST change.** `GET /shared-spaces/{id}/people` and every other endpoint stay as they are; the native apps
  keep using them against older servers.
- **OpenAPI** gains new enum values in `SyncRequestType` and `SyncEntityType` and new models, additions only (rule
  6). A client generated from the older spec never sees the new values, because it never requests them.
- **Guard tests:** a medium test sends a request with only upstream types, and one with the Flutter app's current
  type list, and asserts that no new entity type appears and the output is unchanged; the stock-Immich revert
  validation workflow and the revert spec pass.

### Authorization

These are new reads, so rule 7 applies. A medium matrix
(`server/test/medium/specs/gallery/sync/space-people-sync-scope-matrix.spec.ts`, modeled on
`shared-space-hide-timeline-role-matrix.spec.ts`) runs the real sync stream for each actor: owner, editor, viewer,
non-member, server admin who is not a member, a member who left. It records which persons, links, faces, aliases and
favorites each receives, against a truth table written into this spec before the test:

| Actor                     | Space persons / links / faces | Own aliases / favorites | Others' aliases / favorites |
| ------------------------- | ----------------------------- | ----------------------- | --------------------------- |
| owner, editor, viewer     | yes                           | yes                     | no                          |
| non-member                | no                            | yes (own rows only)     | no                          |
| admin, not a member       | no                            | yes (own rows only)     | no                          |
| member who left           | none of the five types (the space goes through `SharedSpaceDeleteV1`) | yes | no |

It snapshots the grid and is mutation-checked once with the `accessibleSpaces` filter removed. The access and RBAC
oracles must stay unchanged.

## Performance

- **Opening the page** is one local SQLite query per space: persons of the space, an EXISTS through link, face and
  photo, and the three membership arms, all of which are indexed lookups. The apps add indexes on the link table
  by `person_id` and by `asset_face_id`, and on space persons by `space_id`. That is the same shape as the personal
  list, which already runs this way.
- **First sync** after the update downloads every space's persons, links and linked faces once: roughly one face
  row and one link per recognised face in the space's photos, the same order of size as personal faces today.
  After that only changes arrive.
- **Server queries** read by indexed `updateId` (persons, links, faces) and filter by `accessibleSpaces`, like the
  existing space streams. Face updates ride on `asset_face.updateId` and on the photo's `asset.updateId`: upstream's
  `asset_face_updatedAt` trigger deliberately leaves the face's `updateId` alone when only the photo is trashed,
  restored or changes visibility, so the update query unions one indexed read per key and checkpoints on the greater
  of the two. A face held back from create because its photo was trashed or locked arrives on restore or unlock.
  Cost: an edit to a space photo re-sends its linked faces, a few small rows.

## Risks

- **Volume on the phone.** One face row per face on the space's photos, the same order as personal faces today. A
  photo in several spaces sends its faces once per space (accepted, as for space assets).
- **The pattern's own gaps.** Wherever the space photo streams miss a photo, the app's list misses its people. The
  builder runs a medium test that compares the server's list with one computed from the streamed rows on a seeded
  space using all three ways a photo is in a space, trash, archive and hidden faces.

- **Person rows re-send on recounts.** `shared_space_person.updateId` moves on every write, including the count
  and cover updates face recognition makes, so during a large recognition run the same person rows reach each
  member's phone several times. The rows are small and go only to the native apps that request the stream; accepted.
  If it proves heavy, a later change can stop count-only writes from moving `updateId`.

## Testing

- Per stream: medium tests for upsert, delete, backfill on join and checkpoint resume, copied from the stream each
  one is modeled on. For links, also: a merge and a partial reassignment produce a delete of the old link and an
  upsert of the new; a person delete produces a person delete and no link deletes.
- The scope matrix above.
- An equivalence test: for a seeded space, the list computed from streamed rows (a reference implementation of the
  client rules in the test) equals `getSpacePeople`, before and after photo trash, removal from the space, album
  unlink, face hide, alias and favorite changes.
- Revert spec and the stock-Immich revert validation workflow.

## Left to the builder

- Final type names, trigger and function names.
- Whether `person_identity` already carries an `updateId`.
- The order of the five types within the fork section of `GALLERY_SYNC_ORDER`, within the constraints above.
