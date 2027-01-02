# Gallery on top of Immich: layering design

Decided 2026-10-10, delivered by #1180, #1181, #1182 and #1186 (October 2026). This is the record of why the fork is
shaped the way it is after those pull requests and what still diverges on purpose. The rules that follow from it are in AGENTS.md, "Gallery sits on top of Immich".

## Goal

Gallery used to change Immich from the inside: fork columns on Immich tables, fork migration names in Immich's
ledger, fork strings in Immich's locale files, and fork logic inside Immich's services. Every Immich release then
conflicted with that code. The owner set five goals:

1. Gallery does not touch, or barely touches, Immich's tables.
2. Stock Immich apps keep working against Gallery.
3. Uninstalling Gallery and going back to Immich is safe.
4. Where Gallery and Immich overlap, Gallery adopts Immich's version.
5. Fewer conflicts when rebasing onto a new Immich release.

The owner's standing tie-break, recorded 2026-10-11: "i prefer to adopt immich v3.3.1 base code as much as possible,
or else the gallery is starting to be way too different from immich v3 to maintain. so whatever makes us closer to
immich v3 baseline".

## What each wave did

| Wave | PR    | What moved                                                                                                                                                                                                                                                                                                                                               |
| ---- | ----- | -------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| 0    | #1180 | Revert script cleans fork data (S3 guard, pets, rule memories, trims, space share links pruned by Immich's owner-or-editor album rule), proven by a seeded CI job. Stock clients get no fork sync types, unknown sync request types are dropped, and stock clients see the Immich base version.                                                          |
| 1    | #1181 | Fork migrations recorded in `gallery_migrations`; the Gallery app falls back cleanly on a stock Immich server; fork server code moved into `server/src/gallery`; the Dart client patch pipeline repaired.                                                                                                                                                |
| 2    | #1182 | Five fork columns moved to side tables and `library.createId` dropped; sync and access seams (`src/gallery/utils/gallery-sync.streams.ts`, `src/gallery/utils/access-grants.ts`); the i18n overlay (`i18n/gallery/`), so Immich's locale files are byte-identical to the tag; web filtered-timeline module and mobile timeline splits.                                                 |
| 3    | #1186 | `asset.isFavorite` restored as the owner's projection of `asset_favorite`, kept by triggers; viewer-scope and album-membership helpers; upstream search V3 adopted with four hooks; trims moved to `asset_video_trim` behind their own endpoint; one disk/S3 resolver (`StorageService.backendFor`); stock Immich round trip added to the revert CI job. |

Measured against Immich v3.3.1 (before on `main` at 2026-10-10, after at the #1186 head):

| Measure                                                                       | Before                        | After                        |
| ----------------------------------------------------------------------------- | ----------------------------- | ---------------------------- |
| Fork columns on Immich tables                                                 | 8 added, `isFavorite` removed | none                         |
| Immich table files the fork edits                                             | 8                             | 5, indexes and triggers only |
| Foreign keys from Immich tables into fork tables                              | 2                             | 0                            |
| Fork names in `kysely_migrations`                                             | 71, plus 2 aliases            | 0                            |
| Immich locale files the fork edits                                            | 57                            | 0                            |
| `sync.service.ts`, `sync.repository.ts`, `access.repository.ts` changed lines | about 3,400                   | about 400                    |
| Files in `server/src/gallery`                                                 | 6                             | 49                           |

## Decisions and their reasons

- **Migration order stays interleaved by name** across both folders, so installs from before v5.7.0 keep upgrading. Fork
  migrations are already separate by folder and ledger; running upstream first can be revisited once those installs
  are no longer an upgrade source.
- **Downgrades** follow the procedure in `docs/docs/install/upgrading.md`. A downgrade only affects RC users, which the
  owner accepted.
- **`person_personGroupId_key` stays** on `person`: it is a product rule (one person row per group), and a database
  index is race-safe where a service check is not. Immich's person sharing stays dormant
  (`specs/2026-10-01-upstream-person-sharing-dormant-design.md`).
- **The person files stay fork-owned.** Space people and pets run through `person.repository.ts` and `person.service.ts`, and so
  does face identity; the upstream preflight lists Immich's changes to them every cycle. Their fork-only members moved
  out (owner decision OD-8, 2026-10-16) and the files stay replay-owned: identity and merge, the face picker, admin face
  reads, people statistics and suggestion scans to `GalleryPersonRepository`; the recognition identity helpers and the
  shared-space reset to `FaceIdentityMaintenanceService`; the thumbnail access check to `gallery-people.service.ts`.
  Recognition's face KNN runs Immich's `SearchRepository.searchFaces` (one user per cluster group under Option M) with
  one hook, `excludeDeletedFaces`, because a soft-deleted face keeps its `face_search` row (INT-DUP-005, 2026-10-16).
- **Favorites:** `asset_favorite` is the source of truth for every user, `asset.isFavorite` is the owner's projection.
  Gallery code never writes the column; Immich's owner-only write paths (upload, copy, duplicate resolve) do, and a
  reverse trigger mirrors them. Paths a non-owner reaches (space editors hold `AssetUpdate`) write the caller's overlay
  row. Design: `specs/2026-07-20-per-user-favorites-design.md`.
- **Trims have their own endpoint** (`/assets/{id}/trim`) and table. Trim is not an `asset_edit` action, so Immich's
  edit code stays upstream text. Trims cut at keyframes (stream copy, no re-encode); the duration Gallery stores matches the file, and so
  does the one clients receive.
  The trimmed encode, poster and thumbnails come from the fork job `AssetVideoTrimGenerate`
  (`server/src/gallery/services/video-trim.service.ts`, a MediaService subclass using its protected
  `generateImageThumbnails` and `syncFiles`); the trim endpoints queue it, and Immich's edit-thumbnail job hands it
  every video. It sends `AssetEditReadyV2` like the edit job. The new JobName value appears in the OpenAPI `JobName`
  enum, as `MemoryRuleGenerate` does.
- **Search V3 is adopted** with four optional hooks on `AssetSearchScope`, each defaulting to Immich's behaviour.
  V3 follows Immich's trash rule and its `hasAlbums` reads `album_asset` only.
- **Birthday memories are Immich's** (owner decision OD-3, 2026-10-16): `onMemoriesCreate` dispatches upstream's
  `createBirthdayMemories` again, with the fork's on-this-day toggle as one `&&` in upstream's loop, and Gallery's
  birthday rule is gone. Lost, as accepted: the birthday toggles, the rule budget and the cross-years fallback; a
  pet with a birthday now gets a card, and birthdays in the first three days after the upgrade get none, because
  upstream's cursor already passed them. Delivery follows upstream: `birthday` reaches every client on MemoriesV2,
  MemoryToAssetsV2 and `GET /memories`, never on V1. In overlap reconciliation a `birthday` row is unmanaged: it claims its photos
  from that day's on-this-day card and is never stripped. Rows the old rule wrote (`type = 'rule'`,
  `ruleId = 'birthday'`) stay as they are: the rule only ever wrote days up to today, upstream's generator starts after
  its cursor (today + 3), so the two never cover the same birthday, and retention removes the old rows.
- **Only `x-gallery-app` makes a client a Gallery client** (owner decision, 2026-12-31). The server also took any app
  User-Agent of major 5 or higher for Gallery, which an Immich 5 app would match: it would get rule memories, which it
  cannot read, and Gallery's version number. Every Gallery client sends the header since 5.9.0 (2026-10-22). An older
  Gallery app on an updated server is now a stock client. Its photos, albums, uploads and
  Spaces keep working: it asks for the Space sync types whatever the version, and the server goes by the types asked for.
  It loses what the server decides by client: pets are left out of the unfiltered People list, album counts leave out
  Space contributions, a search by date uses Immich's bounds, people carry no photo count, and it gets no news of Gallery
  releases. `GET /memories` has no rule memories, and an app before 5.8.0 cannot read a birthday memory, so its memories
  may fail to load. Apps 5.2.0 to 5.2.2 go by the version for the albums of Spaces, so those stop syncing. The user updates the app to 5.9.0 or later. The exception for apps before 5.8.0 (`legacyGalleryApp`) is gone, because
  nothing reaches it any more.
- **Unknown sync request types are ignored**, so stock apps from a newer Immich release keep syncing.
- **Space links in a revert** follow Immich's rule: an album link survives only if its creator owns or edits the album.
- **Spaces stay visible** in the Gallery app while the server version is unknown (0.0.0); they hide once a stock
  server is identified.
- **No dead code:** upstream client files the fork had deleted stay deleted.
- **`gallery-core` is harmless to stock Immich** (OD-18): its WASM exports are no-ops that import only upstream's host
  functions, and `GalleryWorkflowHostService.runStep` runs its steps in TypeScript from one hunk in upstream's
  execute loop. Stock boots with the plugin enabled, and its Gallery steps do nothing there.

## Security fix found on the way: duplicate resolve

Immich v3.3.1 lets user A write onto user B's asset. A can read B's `duplicateId` on any asset response, put one of
A's own assets into B's group (`PUT /assets` checks only that A may update A's asset), then resolve the group keeping
B's asset (`POST /duplicates/resolve` never checks the kept ids). Resolve writes onto B's asset: A's favorite, the strictest
visibility, the highest rating, merged descriptions, a shared location, the group's tags. It also rewrites B's sidecar and clears the group. Gallery
refuses the join when the group holds another owner's asset and requires owner access on every kept asset. Both fixes
apply to Immich unchanged and can be offered upstream; Immich has not been contacted.

## What still diverges on purpose

- **People:** the person repository and service (+462 and +476 lines against the tag after OD-8), for the reasons above.
- **Timeline filters:** `asset.repository.ts` and `utils/database.ts` hold the filter panel's rules in one shared
  timeline function that five queries use; restoring Immich's inline chain would repeat each rule.
- **Older search fields:** `search.repository.ts` keeps the flat search endpoints' fork fields next to the V3 hooks,
  because released Gallery apps send them.
- **Generated files** (OpenAPI spec, SDK, SQL docs) still conflict and are regenerated, not merged.
- **Mobile timeline builders:** upstream's private builders in `timeline.repository.dart` take an optional
  `extraJoins` (the remote and place buckets, the `joinLocal` remote asset list) and `extraWhere` (the album, place and
  person builders), each defaulting to upstream's query, so `SharedSpaceTimelineRepository` (a `part` of that file)
  calls them instead of copying them. Real joins rather than `isInQuery` keep `.watch()` reactive to the Space tables,
  and a joined bucket counts distinct assets. The map route keeps its own builder: it widens upstream's owner predicate
  with an OR, which a narrowing hook cannot express.
- **Memory overlap reconciliation** (owner decision OD-5, 2026-10-15): rule memories outrank on-this-day memories, so
  `reconcileMemoryOverlap` strips assets from upstream `on_this_day` rows or deletes them, and `backfillMemoryOverlap`
  does the same to older rows. Stock clients receive only on-this-day memories, so they see fewer and smaller cards
  than Immich would make, and a stock server after a rollback keeps the reduced set. The alternative, a fork
  reservation table applied per client, touches the generator, search, four sync streams and audit synthesis.
- **The memories union** (`memoryAccessibleTo`, `server/src/gallery/utils/memory-access.ts`): `GET /memories` lists
  a memory through a hand-written owner/partner/Space union rather than `ownedOrSharedWithViewer`, because that helper
  would admit archived Space assets and drop the offline-library filter.
- **Upload clean-up on S3:** `AssetMediaService.uploadAsset` skips its clean-up once the file is on its way to the
  bucket, because another upload may already have been answered "duplicate" with that asset. It still cleans up when the
  server cannot read the file it received. The check sits in upstream's `catch`, because that is what removes the asset.
- **Fork facts in upstream rows.** Rule 1 holds for the schema, not for the data. Pets are `person` and `asset_face`
  rows, and their faces carry `sourceType = 'machine-learning'`, so a stock face re-detect deletes them (the
  switch-back guide warns against it during a trial). Also in upstream rows: `memory.type = 'rule'`,
  `asset.isEdited = true` on a trim with no `asset_edit` row, the `gallery-core` plugin rows, fork keys inside
  `system-config` and five fork `system_metadata` keys, fork strings in `api_key.permissions`, `memories.types` in
  `user_metadata` preferences, fork `SyncEntityType` values in `session_sync_checkpoint`, and `jit = off` on the
  database. The revert script removes each of them.

Not verified at runtime: a rollback to a v5.7 release (the procedure names what it loses: non-owner favorites and
`asset_face.createdBy`), real phones, and the ML image.
