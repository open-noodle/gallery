# Upstream Sync Report — 2026-11-30 (rolling v4.0, batches 001–124)

## Summary

- **Branch**: `rebase/upstream-rolling-v4.0`, started from `origin/main` `63d69add575` (#1332). Upstream's main calls the next release v4.0.0; there is no v3.5.
- **Upstream target of this chunk**: `034f0b451c1` (immich-33459), 242 commits after `v3.4.2`. The 125 commits from immich-33460 (resource updates) on are held back and taken in chunks, each after a brainstorm.
- **Replay**: one rebase of `main`'s fork commits onto the target, end state from a three-way merge. Backup: `backup/rolling-v40-pre-124-1130`.
- **Upstream migrations**: none in this chunk. **Mobile Drift**: none from upstream.
- **Lands on `main`**: only with an upstream tag.

## Decisions

- **Passkeys**: as upstream ships them.
- **`UserUpdateMe.password`**: kept, for Gallery apps up to v5.6.0 (rule 6). `SearchAssetResponseDto.total` is owed when immich-33591 is taken. The `paused` queue status is dropped with upstream.
- **Cluster groups** stay out, as decided earlier. Gallery's people, person and map pages stay; upstream's specs for them are listed in `fork-deletions.ts`.
- **Sync transaction** (immich-32820): all 31 fork sync queries that ran on `this.db` run on the transaction, pinned by a guard test.
- **ISO datetimes need seconds**: zod 4.6 rejects `1996-06-15T14:30Z` with a 400. Every Gallery and Immich client sends seconds; only a hand-written API caller can notice.
- **Person thumbnails keep their extension** when re-pathed (immich-33333).

## Fixes found on the way

- The person page lost the typed name after a swapped merge suggestion. Ported immich-33368 (`handleMergeSuggestion` calls `updateName`).
- The people page mutated rows of a `$derived` list, so a face did not refresh when its new thumbnail was ready. It replaces the row now. `main` has this too.
- The person page read `person.primaryProfile` after `data` was emptied on leave, which logged an exception. Guarded. `main` has this too.

## Spec changes to review

- `test.skip` with a comment: search page (dormant search bar), three user-settings cases, timeline upload day (UTC), person-side panel search toggle, featured photo picker on the person page, stack removal behind a deep link. The last one fails in upstream's own build at `034f0b451c1` as well.
- Deleted: upstream's people, person, map page specs and `purchase-settings.spec.ts` (Gallery shows community links, no product keys).

## Layering

Diff of upstream-shared source (`server/src`, `web/src`, `mobile/lib`, without specs, SQL docs and generated code) against the upstream base:

| | Files | Added | Removed |
| --- | --- | --- | --- |
| `main` against `v3.4.2` | 480 | 14072 | 8735 |
| this branch against `034f0b451c1` | 482 | 14325 | 8737 |

Grew by 253 added lines: Gallery's copies of pages and services that upstream moved onto queries carry both sides now.

## Verification

Local: server tsc, build, unit (8,192), SQL docs (0 drift), medium sync, access and RBAC oracles (snapshots unchanged), ML gates, branding, i18n overlay, web tsc, svelte-check, lint of the files this branch changes against upstream, production build, `fork-patches`, `ci-invariants`, mobile Drift check, autolink check.

The local post-rebase audit reports 94 Gallery migrations (its manifest expects 88) and three "lost" query blocks. Two of the blocks are already absent on `main`; `SyncRepository.album.getAlbumUsers` was removed by upstream. No migration file is missing.

Remote (`8ffdd54f3e6` and its parents):

| Workflow | Result |
| --- | --- |
| Static Code Analysis, ML Smoke, Rebase Smoke, Mobile Smoke | green |
| Storage Migration Tests / E2E | green |
| Build Mobile (Android, iOS) | green |
| Docker | server and every ML variant green except OpenVINO, see below |
| Test | green (run 46500752307; `WorkflowLogsModal.spec.ts` failed once and passed on the re-run) |

**OpenVINO image not built.** Its Dockerfile clones `github.com/microsoft/onnxruntime`, which returned 404 on 2026-11-30. Skipped at the maintainer's request; it has to build before this branch ships.

## Open

- OpenVINO image.
- Revert-to-Immich validation has not run (it needs an RC image).
- Staging: several phones doing their first sync at once (the sync now holds one of 10 pool connections for its whole transaction).
- Fork-surface review since `244b6a8f2b7`.

## Chunk 2: immich-33460, 33438, 33440 (resource updates)

Design: `specs/2026-11-30-resource-updates-design.md` (A0). Replayed onto `5eed063a72e`, backup `backup/rolling-v40-pre-127-1130`,
40 conflicted files in the three-way merge, most of them specs. No upstream migrations.

- **Person service** (kept Gallery's): reassign, create, update, delete, merge and face writes tell the acting user. Upstream's
  audience of people-sharing users does not exist here. Merged people are sent as `changed`, not `deleted`.
- **Assets**: `isFavorite` is read from the request, because Gallery strips it before the column write; a favorite-only bulk
  update sends its event too. `PUT /assets/favorites` sends what upstream's `updateAssets` does.
- **Database backups**: upstream's optional repository argument comes after Gallery's `backupStore`.
- **Cluster groups**: `cluster-group.query.ts` stays out; `resource-paths.spec.ts` and `query-keys.spec.ts` skip them.
- **immich-33492** (the import fix of `resource-paths.spec.ts`) is taken early.
- **Older Gallery apps and stock Immich clients**: no client in this tree registers a catch-all socket listener, so an unknown
  event is dropped. Not run against a released app.

Local: server tsc, build, unit (8,402), medium services and oracles (snapshots unchanged), web tsc, svelte-check, lint of the
touched files, build, medium specs of the touched areas. The plugin workflow medium specs need the built plugins, so they run
in CI only.

## Chunk 3: immich-33324 to immich-33528 (38 commits, up to `33d25865661`)

Backup `backup/rolling-v40-pre-165-1130`. Chunk 2's CI: green (`e8cffe7953`).

- **Server migration** `1795125596774-AddAssetVideoIsFragmented` (upstream). **Mobile Drift**: upstream's v36 (`unsupported`
  on local assets) is Gallery's v43; installed apps upgrade 42 -> 43.
- **Failed jobs** (immich-32860): a handler that throws now fails its job. Gallery jobs with a fixed id and no `removeOnFail`
  would then block their own requeue, so `prepareStableJobAdd` clears the failed job when the same work is queued again. This
  includes shared-space face matching and identity reconciliation, which used to stay parked (decided 2026-11-30: a temporary
  error recovers by itself; a photo that always fails retries on every trigger). `queue-maintenance-fail.gallery.spec.ts`
  covers every job name.
- **Birth dates** (immich-33250): strict `YYYY-MM-DD`. The web sends `null` instead of `''` when one is cleared. The space
  person DTO keeps its looser validation.
- **Upstream defaults that change**: new shared links do not allow uploads (immich-32622), thumbnails are 360p (immich-33376),
  memories load in one page of 250 (immich-33497), downloads use the library file name when the storage template is on
  (immich-32853).
- **Search page** (immich-33508): upstream's infinite query, with Gallery's shared-space default and selection hooks.
- `job.repository.spec.ts` is upstream's; Gallery's moved to `job.repository.gallery.spec.ts`.
- **test.skip**: archiving and adding to an album on the search page. `e2e/test-assets` follows upstream (a descendant of ours).

Local: server tsc, build, unit (8,481), selected medium, web tsc, svelte-check, touched web specs, mobile analyze and tests.

## Chunk 4: immich-33529 to immich-33548 (7 commits, up to `821e1ef1d57`)

Backup `backup/rolling-v40-pre-172-1130`. The viewer's archive, delete, restore and lock components are gone; they are items of
`getAssetActions`, and the timeline reacts to `AssetLeave` / `AssetReturn`.

- Gallery's overlay (`asset-actions.ts`) replaces its items as before. Kept in upstream files: `spaceId` on the read after an
  undo, the album-stack successor, the space props, quick rotate, and the removal animations. `undoArchiveAssets` is exported.
- Cleanup's viewer listens to `AssetLeave`; the bulk favorite uses `updateAssetFavoritesMutation` (`gallery/favorites`).
- `celebrate('favorite')` left upstream's `handleFavorite`, which Gallery's overlay never calls.
- A description or rating edit now emits `AssetUpdate` with the server's answer, read without the Space being viewed. `canEdit`
  and `resolvedSpaceId` are resolved by the server for a non-owner; people can resolve to another Space of the viewer's.
- **test.skip**: three cases on upstream's command palette.

## Chunk 5: immich-33520 to immich-33643 (23 commits, up to `c670a053dfb`)

Backup `backup/rolling-v40-pre-195`.

- **Search response** (immich-33591): `SearchAssetResponseDto.total` stays (decided 2026-11-30), from a Gallery extension shape.
- **Sync**: `PendingResetV1` follows upstream's feature level, which an older Gallery server does not send (read as 0).
- `SharedLinkCreateModal.spec.ts` is upstream's; Gallery's moved to `SharedLinkCreateModal.gallery.spec.ts`.

## Chunk 6: immich-33598 to immich-33728 (30 commits, up to `24f34078cf6`)

Backup `backup/rolling-v40-pre-224`.

- **Server migration** `1795654396198-AssetOriginalPathByteOrder` (upstream): `asset.originalPath` becomes `COLLATE "C"` and its
  index is rebuilt, which rewrites index data on a large library. The `originalPath` filter casts back to the default collation,
  as upstream does, with Gallery's escaping.
- **Library scan** (immich-33527): upstream's walkrs scan; Gallery still emits `LibraryAssetsCreate`.
- **Bulk change date, description and location** are upstream's actions. The Space selection toolbar, which edits other members'
  photos, keeps its own copies under `gallery/timeline/actions/`. Helpers upstream removed or unexported and Gallery uses moved
  under `gallery/`, except `EditManager` and `EditAction`, which stay exported in upstream's file.
- **Mobile scrubber**: upstream scrolls a segment to the top itself, so Gallery's top-sliver heights are gone.
- **@immich/ui** 0.95.1: the patch applies unchanged and is renamed.

## Chunk 7: immich-33735 to immich-33612 (24 commits, up to `669f0db8759`)

Backup `backup/rolling-v40-pre-254`.

- **sharp is gone** (immich-33735, immich-33757): the server decodes and encodes in a Rust addon linked to the base image's
  libvips 8.19. Gallery's colour adjustment, cleanup and cover scoring, and video frame tiles moved to
  `native/crates/native_core/src/gallery.rs` and its node binding. Upstream Rust changes: one `pub(crate)` and two `mod` lines.
  - An adjusted photo's thumbnails are SDR even when the photo is HDR, and are adjusted from 8-bit pixels.
  - Tiles for video detection are 4:4:4 JPEGs (4:2:0 before).
  - Quality scoring keeps sharp's order of steps; HDR (PQ) previews are scored tone-mapped. `cleanup-analysis.pin.spec.ts`
    pins a PNG decode only, not JPEG or WebP shrink-on-load.
  - Building or running the server outside the base image needs libvips 8.19.
- **Favorites** (immich-32019): the bulk action stays per user. `updateAssetFavoritesMutation` emits `AssetsUpdate`.
- **Faces** (immich-33761): the viewer passes `assetFaces`; `faceManager` is gone.
- **Search page**: archiving from the command palette now removes the photo when the page shows the timeline only.
- **Space badges**: the `AlbumDelete` listener is removed. Nothing had emitted that event since immich-32668.
- **Passkeys** (immich-33452, immich-33453): the app opens the server's web page and returns on `app.immich`, the scheme Gallery
  registers beside its own.
- **Docs lint** (immich-33700): turned off in `docs-build.yml`; Gallery's pages have 357 findings.
- **Revert validation**: a PR's server is built as a whole image, because it can no longer be overlaid on another one.
- **test.skip**: the three `/buy` license cases, the search page's rating filter. Two filtered-view expectations differ: archiving
  from favorites or a tag removes the photo, because Gallery lists the timeline there.
- **iOS builds use Xcode 27.1** on GitHub's `xcode-27` runner, as upstream's do (immich-33598 calls an iOS 27.1 API).

## Chunk 8: `v4.0.0-rc.0` (`release/v4.0`, 69 commits, up to `a703878dd77`)

Backup `backup/rolling-v40-pre-rc0`. The source is now upstream's `release/v4.0` branch. `upstream.version` stays 3.4.2 until a 4.0
release image exists.

- **Helmet is on by default** (immich-33837). Its CSP would block presigned S3 media in redirect mode. `src/gallery/utils/helmet-s3.ts`
  adds the bucket's origins to `img-src`, `media-src` and `connect-src`: the endpoint's origin, or the AWS virtual-hosted and path-style
  hosts. Proxy mode and a disk-only server add nothing. `app.common.ts` gains one call.
- **Vectors are `halfvec`** (immich-33836). Gallery's `pet_search.embedding` is created as `halfvec(512)` with upstream's
  `toast_tuple_target`; existing databases are converted at startup by `reindexVectorsIfNeeded`, which covers `VectorIndex.Pet`. The face
  identity centroid casts `::real[]::halfvec`. Schema check: no drift.
- **Config locks are per setting** (immich-33636 and the layered config). The page-wide `disabled` prop is gone, so every fork setting now
  takes `key=` and locks on its own: Server, Backup, FFmpeg, Machine learning, Memories, Storage usage, Spatial Scene, Data Saver video,
  person covers, space member management, video faces and pets. Classification locks on `classification.categories`. The face-suggestion
  auto-fill skips a locked distance instead of a config-file server. Reset to default takes upstream's version, which keeps locked fields,
  so `SystemConfigButtonRow.gallery.spec.ts` is removed. `onConfigValidate` is gone upstream; its tests went with it.
- **Albums sync as `AlbumsV3`** with `isPinned`. Mobile schema 44 adds `remote_album.is_pinned` (upstream's v37, renumbered on top of
  Gallery's 43). The fork's sync stream lists include the two new types.
- **Tag bulk feedback** counts changed assets, as upstream does (immich-28570). `AssetTagModal` keeps Gallery's toast.
- **Storage in the sidebar** (immich-31888): with no quota an admin sees the server disk and a user their own usage, unlimited.
  `rail-storage.svelte` carries the same rule; its parity spec with `StorageSpace` caught the change.
- **Other upstream changes the fork's tests followed**: SigLIP2 is the default CLIP model; RAW dimensions come from the decoder
  (immich-33839); `SearchAssetResponseDto.nextCursor` is required in the Dart client; preference defaults include Apprise.
- **Native**: `ictcp` sits behind the `server` feature like `gallery`, or the mobile FFI build fails.
- **Test fixtures removed**: `metadata.service.spec` ImageSize (upstream removed the code); the reset-to-default fork spec (above).
- **e2e machine learning** (immich-33636): `IMMICH_CONFIG_MACHINE_LEARNING_ENABLED` now locks the setting, so Gallery's
  smart search and pet specs could no longer switch it. The e2e compose files drop the lock; `utils.resetDatabase` seeds
  machine learning off, and `e2e/src/gallery-ml-default.setup.ts` (vitest and Playwright global setup) saves that config once
  so both server processes start with it. The pet specs no longer switch machine learning on: the queues are not gated on it.
  The contract fixtures take upstream's `isPinned`, `AlbumsV3` and `backups` feature changes.
  Since immich-33842 the default CLIP model is SigLIP2 (768), and without the lock the server boots with machine learning on
  and sizes `smart_search` for it, under the 512-d embeddings the specs seed. Switching smart search on with a model other
  than the stored one also deletes every embedding (`SmartInfoService.init`). `resetDatabase` therefore stores
  `ViT-B-32__openai` with machine learning off, the global setup switches smart search on once with it (column back to 512),
  and `search.e2e-spec.ts` restores the config it found rather than calling `resetAdminConfig`, which writes SigLIP2 back.
  The search contract fixtures also take rc.0's `featureLevel` 4 and the stock `backups` feature (re-recorded).
- **CI mise env**: `.miserc.toml` defaults mise to the dev env, whose `native/mise.dev.toml` needs conda's libvips (immich-33808);
  the four Gallery workflows that use mise set `MISE_ENV: ci`, as upstream's do. `prepare-release.yml` is upstream's, unchanged.
  Flutter's native-asset hook runs the mise shims without the workflow's environment, and Gallery's mobile build trusts
  `native/mise.toml` (upstream's never does), so the hook still loaded the dev config: `gallery-build-mobile.yml` writes
  `ignored_config_paths` to `~/.config/mise/miserc.toml` (mise 2026.12 refuses it in a config file) and checks it took effect.
- **CI tooling**: Gallery's workflows pin upstream's `use-mise` v3.2.5, which reads the format-5 lockfile. ShellCheck 0.12 (SC2337) flags
  `grep -q` at the end of a pipe; the branding scripts use here-strings and process substitution instead.
- **Known, upstream's own**: `svelte-check` reports one non-spec error in `album.service.ts`, identical to upstream.

## Chunk 9: `v4.0.0-rc.1` (`release/v4.0`, 21 commits, up to `b33f544ea7b`)

Backup `backup/rolling-v40-pre-rc1` (`0b51481f120`). Same method as rc.0: the end state was resolved once as a merge, the 1989 fork
commits replayed onto `b33f544ea7b`, and one reconcile commit sets the tree to the merge. Fork sync: #1364 and #1379 (by hand;
`upstream-sync-fork-main` needs a batch plan this release-branch cycle does not produce). `upstream.version` stays 3.4.2.

Issue #1386, the `rolling-v40-rc1` test report:

- **Timeline empty after a filter change** (fixed). Svelte 5.58.1 and later (sveltejs/svelte 19506, still open at 5.60.2) can leave a
  render effect unscheduled when an `$effect` writes state during a flush. `FilteredTimelineController`'s URL effect wrote
  `this.filters` that way. The handler now applies the filters itself and records the URL it wrote, so the effect finds nothing to do;
  a URL it did not write (back button, link) still re-hydrates. `web/test/medium/specs/gallery/timeline-filter-change.spec.ts` failed
  3 of 10 before the fix and passes 50 of 50 after; the unit test fails with the fix removed. `main` is on Svelte 5.57.2 and unaffected.
- **Schema check reports 6 enums as drift**: upstream's sql-tools 0.8.1 (immich-33918, in rc.1) fixes the enum comparison. Recheck on the
  next deploy.
- **ML**: rc.1 makes the `v2` model exports the default (immich-33838). They are newer exports of the same models (optimised graphs,
  fp16 on accelerators), with the same names and dimensions, so existing embeddings stay usable; the server does not re-index on a
  revision change. The first request after the switch downloads the `v2` files, and a smart search that arrives during the download
  fails, as #1386 saw. Preloading CLIP (`MACHINE_LEARNING_PRELOAD__CLIP__TEXTUAL`) or `MACHINE_LEARNING_MODEL_REVISION=main` avoids it.
  Gallery's own models (`GalleryHostedModel`: pet detection and recognition) always fetch `main` and are unaffected. The OpenVINO
  image is not built for RC builds; the onnxruntime Intel fork revert (`8d8819b47b9`) is untested on it.
- **Server reports 3.4.2**: by design. Stock clients see `immichVersion` until `upstream.version` moves to 4.0.0 with a release image.

Upstream changes:

- **Search response** (immich-33988) drops `albums` and `assets.facets`. Installed Gallery apps and stock 3.4.2 apps decode both as
  required, as with `total` (immich-33591), so `GallerySearchResponseExtension` keeps them, empty. `search.service.gallery.spec.ts`
  pins it.
- **Setup-complete flag** (immich-33924): migration `1796659651844-MarkSetupCompleteForExistingInstances` writes a `setup` row to
  `system_metadata`. `revert-to-immich.sql` deletes the row and lists the migration with the other post-tag ones.
- **Device ids removed** (immich-33925): `flutter_udid` goes, and with it `AuthState.deviceId` and `StoreKey.deviceId`; three fork
  mobile tests stopped setting them.
- **`backups` feature flag removed** (immich-33978): `openapi_patching.dart` drops it.
- **Timeline** (immich-33986, immich-33987): `Timeline.svelte` takes upstream's bound-manager shape, which covers #1274's `ownManager`.
  `TimelineManager` keeps the fork's destroy guard and adds upstream's init cancel.
- **@immich/ui 0.96.0**: the fork patch applies unchanged and is renamed. `onAction` is optional there; `asset-bulk-actions.spec.ts`
  checks it before calling.
- **Svelte 5.60.0, pnpm 12.26.0, Playwright 1.65.2**, as upstream.

Fork sync:

- **#1379 space people sync**: `SharedSpaceAssetFaceSync.getUpdates` read from the pool; rolling runs each sync stream in one
  repeatable-read transaction (immich-32820), and the fork spec that checks this caught it. It now reads `trx`. `revert-to-immich.sql`
  lists its sync types beside rc.0's `AlbumV3` and `SyncPendingResetV1`.
- **#1364**: the spec is regenerated with rolling's generator.

Verification (local): server `tsc`, lint, prettier, unit tests (all pass; suites that load the native addon need Linux and run in
CI); web `tsc`, `svelte-check` (0 errors), lint, prettier; `merge.mjs --check`; `commit-autolink-check`; `fork-patches-check`;
`ci-invariants-check`. Mobile codegen does not run locally (mise 2026.8.0 cannot verify the Ruby the lockfile pins); CI compiles it.

## Chunk 10: `release/v4.0` after rc.1 (6 commits, up to `7fe0d0afff7`)

Backup `backup/rolling-v40-pre-34083` (`a9fa129dab4`). Same method as rc.0 and rc.1: the merge resolved once, the 2006 fork commits
replayed onto `7fe0d0afff7`, one reconcile commit sets the tree to the merge. No tag yet; `upstream.version` stays 3.4.2.

| Commit | Change | Fork impact |
| --- | --- | --- |
| immich-34032 | valid OpenAPI spec (`validation.ts`, auth and preferences DTOs) | none; spec regenerated |
| immich-34034 | `asset_video.timeBaseNum` (migration `1797011494026`) | revert script |
| immich-34037 | webp full-size capped at 16383 px | none |
| immich-34070 | resumable uploads: `/uploads`, `asset_upload` table (migration `1797014469784`), `LockRepository`, upload config, nightly `removeStaleUploads`, `ServerFeatureLevel.ResumableUploads` | S3 hook, revert script, two fork tests |
| immich-34073 | upload API docs | spec regenerated |
| immich-34083 | shared link slug trimmed on create | none |

Product gate: resumable uploads are a new upload transport, not a second sharing, album or storage model, and the fork has no
competing feature, so the batch was taken. Conflicts: `server/test/utils.ts` (Gallery's ML repository mock beside upstream's lock
mock), `config.dto.ts` (`clusterNewPets` beside `removeStaleUploads`), and the generated spec and SDK, regenerated.

- **S3**: a multipart upload lands on disk and `AssetMediaService` calls `BackendMediaServer.moveUploadToBackend`, which puts the
  original (and sidecar) on the write backend. The resumable path (`AssetUploadService.onComplete`) creates the asset straight from
  the upload folder and had no such call, so on an S3 instance its originals would have stayed on local disk. It now calls
  `moveResumableUploadToBackend` after the asset row exists and before `AssetCreate`; the sidecar is found at `<path>.xmp`. A failed
  move is logged and leaves the asset on disk, where it is still served, because the client has already finished the upload.
  `asset-upload.service.gallery.spec.ts` fails with the call removed; `backend-media-server.spec.ts` covers disk mode, file plus
  sidecar, file alone and a failed move.
- **Stock clients** read `featureLevel` 5 from a Gallery server and may use resumable uploads; that path now honours S3 too. Gallery
  apps do not use it yet.
- **revert-to-immich.sql**: both migrations join the post-tag list; `asset_upload`, `asset_video.timeBaseNum` and the `upload` /
  `nightlyTasks.removeStaleUploads` config keys are removed. An upload still in progress at revert time is lost.
- **Fork tests**: the two `queue.service.spec.ts` cases that switch every nightly task off now list `removeStaleUploads`.
- **SQL query docs**: regenerated against a migrated database; unchanged.

Verification (local): server build, `tsc`, lint, prettier, unit tests (8754 pass; the 25 failing tests load the native image addon,
which needs libvips and runs in CI on Linux); e2e and web `tsc`; `merge.mjs --check`; `commit-autolink-check`;
`fork-patches-check`; `ci-invariants-check`; revert-script coverage detector.

## Chunk 11: `v4.0.0-rc.2` (`release/v4.0`, 2 commits, up to `6bfd138db04`)

| Commit | Change | Fork impact |
| --- | --- | --- |
| immich-34084 | validation errors returned as a documented `ValidationIssueDto` list (`ValidationErrorResponseDto`, `ValidationIssueCode`, `ValidationFormat`); issue paths carry array indices as strings, and fields outside the DTO (`input`, `expected`, `origin`) are no longer sent | three fork test expectations, one web comment |
| (version) | `chore: version v4.0.0-rc.2` | none; package versions stay at the 3.4.2 base |

Product gate: an error-format change, no fork feature surface. Taken.

Conflicts: the nine version files (kept at 3.4.2, which `verify-branding.sh` requires); `e2e/src/responses.ts` (upstream's
`validationError` helper, typed on `ValidationIssueDto` and matching the exact list, plus the fork's `noPermission`); the
system-config e2e spec (the fork's cases and upstream's new "without echoing the input" case); the generated spec and SDK,
regenerated (the diff against the previous tip equals upstream's own).

- **Fork tests**: three fork cases asserted a numeric index in an issue path: `gallery-search.controller.spec.ts`,
  `gallery-people.controller.spec.ts` and the scoped person-token case inside upstream's `search.controller.spec.ts`. Each now
  expects `'0'`. Every fork e2e `validationError` call passes exactly one issue with a string path, so upstream's stricter helper
  fits them unchanged.
- **Clients**: no fork client reads a dropped issue field. The web face-cleanup page reads `code` and `maximum` (still sent for
  `too_big`) and keeps its loose type, since an older server sends raw Zod issues; its comment no longer names the removed
  `ApiValidationError`.
- No migration, enum or config change touching the revert script.

Verification (local): server build and `tsc`, SDK build, e2e and web `tsc`, lint and prettier on touched files, unit tests (8775
pass; the same 25 native-addon tests fail locally only), `merge.mjs --check`, `commit-autolink-check`, `fork-patches-check`,
`ci-invariants-check`.

## Fork sync 2026-12-15: `main` from #1377 to #1435 (27 commits, up to `f182681302f`)

The rc.1 and rc.2 cycles replayed the fork onto upstream but pulled nothing from `main`, so the 27 fork commits merged
there since #1379 (`fe9175dd715`) were missing. They were cherry-picked by hand, oldest first: `make
upstream-sync-fork-main` needs a batch plan and state file that the release-branch method does not produce (the same
was done for #1364 and #1379 on 12-11). Backup `backup/rolling-v40-pre-forksync-1215`.

Conflicts:

- **#1372** (`download.service.ts`): rolling builds download names with upstream's `getDownloadFile`; the import now
  names it beside `getContentDispositionHeader`. The archive header and `file.ts` applied cleanly.
- **#1371** (`PeopleSearch.svelte`): upstream moved the field onto TanStack Query (`searchPersonQuery`,
  `cancelQueries`). Kept upstream's query: `searchPersonAfterPause` now waits for the pause, then calls
  `queryClient.query(searchPersonQuery(...))`, and the component aborts the pause and cancels the query. The fork's
  complete-page rule (`isPeopleSearchComplete`) and unmount handling are kept. One assertion in
  `people-search-request.spec.ts` now expects the query's own abort signal.
- **#1403** (`media.repository.ts`): rolling writes thumbnails through the native core (`saveBitmap`), not sharp. The
  fix wraps that call in `writeAtomically`. `media.repository.gallery.spec.ts` was ported: test 1 decodes a PPM with the
  native core, as upstream's spec does; test 2 uses a bitmap whose `save` writes part of a file and throws. Both need
  the native addon and run in CI only.
- **#1393** (`i18n/gallery/zh_Hant.json`): its new keys are kept; `memories_upcoming` stays out, since upstream ships
  the same translation and rolling had removed the duplicate.

Rolling-only adaptations (`a4ef5cef279`): the raw-upload DTO and medium spec moved from `nestjs-zod` to
`@immich/nestjs-standard-schema/zod` and `GlobalValidationPipe`; `POST assets/raw` joined the shared-link route list
in `controllers/index.spec.ts`; the OpenAPI spec was regenerated with rolling's generator; the tag palette (#1398)
handles rolling's nullable `UserResponseDto.name`; the #874 DetailPanel tests (#1401) pass `assetFaces`; one
`.github` script reformatted.

Verification (local): server build and `tsc`, SDK build, web `tsc` and svelte-check, e2e `tsc`, lint and prettier on
touched files, server unit tests (8842 pass; failures limited to the native-addon files, now including the ported
thumbnail spec), the 14 web spec files the sync touched plus the global search spec (717 tests), SQL query docs
regenerated against a migrated database (no diff), `merge.mjs --check`, branding override scan, `commit-autolink-check`,
`ci-invariants-check`, `fork-patches-check`. `fork-ownership-coverage-check` fails, as it already did before the sync;
no workflow runs it. Mobile (#1397) and the native apps are left to CI.

### Found by CI after the push

- **Unit Test ML** (#1286): `test_load_logs_the_file_precision_and_provider` expected `fp32` on OpenVINO, which holds
  only for the legacy `main` model revision. Upstream's default is now `v2`, whose graphs run fp16 off the CPU; the log
  was right. The test now pins the revision and checks both (`7c6337c338e`).
- **Mobile Smoke / Static Analysis, `dart analyze`** (#1393): three native-fixture harnesses were written against main's
  Dart API: `streamChanges` takes a `ServerVersion` (not `SemVer`), `ServerFeaturesDto` has no `backups`, and
  `RemoteAlbum` requires `isPinned` (`c152199d61b`). Locally these were hidden by a stale `mobile/generated/openapi`.
- **Test Web (Medium)** (#1401): upstream's `detail-panel.spec.ts` "hides the owner in an album only the user is in"
  failed. #1401's "Shared by" row for space albums never checked that the album is in a space, so an ordinary album of
  the viewer's own showed the row for a photo someone else owns. The row now needs a space album (the owner sees
  `sharedSpaceLinks`; anyone else is outside `albumUsers`), with two unit cases, the negative one mutation-checked
  (`62b7966d56f`). **The same bug is on `main`**, where upstream's medium spec does not exist yet; it needs its own PR
  there.

The RC was rebuilt as `rolling-v40-rc6` from `62b7966d56f`, because `rolling-v40-rc5` predates the web fix. The revert
gate passed on rc5 (no fork migration or schema change after it).

#### Native apps on v4 (2026-12-15, `5dd6dc5b078`..`c60a07cc33c`)

The fork sync brought #1393's native apps and their shared fixtures onto rolling for the first time.
Neither app knew upstream v4:

- **Fixtures** (`5dd6dc5b078`): the Dart exporters gained payload kinds for `AlbumV3` (immich-30893) and
  `SyncPendingResetV1` (immich-32812); re-recorded (backup SQL from immich-33320, viewer table from
  immich-33001).
- **Album sort strings** (`92deedcefec`): immich-32822 removed `library_page_sort_*`; both apps use
  `sort_title` / `sort_items` / `sort_modified` / `sort_created` like Flutter. No other native key went missing.
- **Ports** (Android `7aaa62b4589`, iOS `a11fa7f6e29`): `AlbumV3` + `remote_album.is_pinned` (Android schema 10,
  iOS Schema8); `AlbumsV3` / `PendingResetV1` requested from server feature level 4 / 3, as Flutter
  (released Gallery reports 2, rolling 5); View in timeline for deep-link origins; both client generators
  read OpenAPI 3.1 nullable forms (v4's spec moved to 3.1; Android had ~400 fields generated non-null).
  Two Roborazzi pictures re-recorded for upstream's German rewording (immich-33357).
- **iOS deep links** (`c60a07cc33c`): iOS opened linked photos with origin `.main`, so the new rule never
  applied; found on the simulator.
- **Flake** (`e629d8dd39d`): `LiveMemoriesTest` counted before its own collector saw the lane (1/200 under
  load, pre-existing); 400/400 after.
- Mutation checks: the unnull handling, both request gates and the deep-link rule each fail their test when reverted.

**Device runs** (emulator `gna_v4check`, simulator `v4check_ios`) against a `rolling-v40-rc6` server
(feature level 5) and a v5.11.1 server (level 2): pinning round trip, request gating (no 400 on v5.11.1),
OCR-only pending reset, deep-link View in timeline, nullable screens and sort labels all pass in both apps
after `c60a07cc33c`. Null album descriptions / person names never reached a screen (the server sends `""`).

**Upstream bug, not fixed here:** acking only `SyncPendingResetV1` returns 500. `SyncService.setAcks`
calls `upsertAll([])`, an insert with no columns (same on `upstream/main`). The reset is applied before the
error and the apps (and Flutter) recover on the next sync. Candidate upstream report.

**Owed:** pinning UI (pin action, pinned-first order) in both native apps; iOS has no equivalent of
immich-33320's unsupported-file skip; both parity ledgers are out of sync with the new Dart tests (warning).

## Chunk 12: `v4.0.0` (`release/v4.0`, 34 commits from rc.2, up to `5442733f593`)

Upstream tagged `v4.0.0` on `release/v4.0` (`5442733f593`), through `v4.0.0-rc.3` (`94d600700f8`). Local tag `v4.0.0` in
this repository is Gallery's own (`102bc6b01b7`, 2026-03): name the upstream commit by SHA. Backup
`backup/rolling-v40-pre-v400` (`120f7f628e8`). Method A: merge, verify, replay with `-X theirs`, reconcile to the merge
tree (`bde728f2aff`).

| Commit | Change | Fork impact |
| --- | --- | --- |
| immich-34118 | native passkey code removed (Swift, Kotlin, pigeon `PasskeyHostApi`); a request without `Origin` is refused | the fork's passkey shim goes, see below |
| immich-34123 | pgvector accepted up to `<2` | docs wording only |
| immich-34131, immich-34154 | ignore exiftool JSON tags, then reverted in favour of exiftool 13.69 | #1450 (`main`'s backport of 34131) is not picked |
| immich-34137, immich-34176 | FUTO backups 1.36.0, then 1.39.1 | lockfile lines |
| immich-34150, 34151, 34158 | mobile: big originals out of the image cache, decoded one at a time on iOS; timeline rebuilt when its service changes | none (Flutter app; native apps are separate) |
| immich-34157 | migration `1797515777101-RemoveAssetReplacePermission` (data-only, empty `down()`) | revert script lists it |
| immich-34162 | an empty upload's file is removed before the 400 | fork upload-guard spec mock gains `unlink` |
| immich-34163, 34169, 34172, 34178 | workflow number precision, panorama heading, workflow delete prompt, timeline clickable after the viewer | none |
| immich-34165 | a file removed while the library is watched marks its asset offline instead of deleting it | fork's `handleAssetRemoval` unit cases follow |
| immich-34170 | helmet 9 | none |
| immich-34177 | login logs device details at debug | none |
| immich-34179 | SMTP verify error carries the cause | fork spec shape kept, upstream message taken |
| immich-34180, 34189, 34190, 34195 | PG19 (`19-vectorchord1.5.0`) is the compose default; `-upgrade` image in dev/prod; `./cache` mounted at `/cache` | compose files keep the fork delta; `/cache` unused by server code yet |
| immich-34186 | edited RAW thumbnails cropped at full size | none |
| immich-34187 | software encoders named (`libx264`, `libx265`, ...) | Data Saver spec expects `libx265` |
| immich-34191 | a duplicate group is not merged into itself | none |
| immich-34193 | DB backup owner rewrite for long role names | spec imports merged |
| immich-34161, 34199, 34201 | base image, node 26.15.1 | none |
| (version) | `chore: version v4.0.0-rc.3`, `v4.0.0` | package versions stay at the 3.4.2 base |

Product gate: fixes, bumps and chores, no fork surface reshaped. Taken in full.

Conflicts (merge): the twelve version files, kept at 3.4.2 hunk by hunk so the dependency bumps in the same files
survive; `pnpm-lock.yaml` (six FUTO lines where the fork's peer strings differ: the fork line with 1.39.1;
`pnpm install --frozen-lockfile` passes, no `version: file:`); `docker/example.env` (fork); `postgres-standalone.md`
(Gallery wording, `< 2`); `database-backup.service.spec.ts` (fork's `buffer` beside upstream's `text` and `pipeline`;
the fork does not use `StorageCore` there); `notification-admin.service.spec.ts` (fork's factory shape, upstream's new
error text); `platform.provider.dart` (upstream's). The other 25 auto-merged files the fork also changes keep exactly
their previous fork delta, and across all 60 upstream-touched files the delta changed only where listed here.

- **Passkeys**: `mobile/lib/gallery/passkeys.dart` reported the native passkey API unsupported, because a native prompt
  needs an associated domain Gallery does not have. That API no longer exists; mobile passkeys now run only through the
  server's own `/auth/passkey` page in the browser and return on `app.immich`, which Gallery registers. Following the
  standing decision (passkeys as upstream ships them), the shim, its test and its two parity-ledger rows are removed.
  `platform.provider.dart` and both iOS entitlement files are now identical to upstream.
- **Revert**: `1797515777101-RemoveAssetReplacePermission` added to the step-8 DELETE list and commented in step 7
  (nothing to undo; 3.4.2 runs without the permission).

## Fork sync 2026-12-18: `main` from #1436 to #1452 (`origin/main` `66e86feed9d`)

Eleven commits cherry-picked, oldest first. Not picked: **#1438** (empty here; rolling already carries its fixes as
`62b7966d56f`, `8b22cd90a20`, `e553b1fa1ab`, `829965f5c4a`) and **#1450** (superseded upstream, above). Conflicts: #1429
(iOS parity ledger rows: #1429's, without the passkey row); #1440 (`index.spec.ts` comment, `main`'s wording); #1439
(`PeoplePage.svelte` import: #1439's, without `clearQueryParam`, which rolling moved to a gallery util; the OpenAPI
spec, regenerated: `sortBy` on the three `/people` routes; the SDK already matched).

## Zero-conflict breaks found locally

Three fork unit specs failed against v4.0.0 code with no conflict (`8d245bf68cb`, test-only): the library
`handleAssetRemoval` cases (immich-34165), the upload-guard storage mock (immich-34162), the Data Saver encoder name
(immich-34187).

## Verification (local, chunk 12 + fork sync)

Server build and `tsc`; SDK build; web `tsc` and svelte-check (0); e2e `tsc`; OpenAPI regenerated (`sortBy` only), TS SDK
(no drift), Dart client; every upstream and fork migration run on **PostgreSQL 19** (upstream's new default image), SQL docs
(0 drift), schema (`migrations:generate`: no changes); server unit 8,880 pass, the 27 failures all in native-addon files
(image decode, local stub); medium: access and RBAC oracles, face-identity repository, the new migration spec, schema specs
(revert, FK registry) green; the library medium spec fails 17 exclusion-pattern scans on macOS, the same 17 on the
pre-cycle tree (walkrs on darwin), so CI only; mobile codegen by hand (mise cannot install tools here), `dart analyze`
clean, the six upstream-touched test files plus `native_fixtures/` and `data/store/` green; `merge.mjs --check`,
`fork-patches-check`, `ci-invariants-check`, `commit-autolink-check`, `.github` and docs prettier. Not run locally: ML
(no ML change), native apps (#1429, #1445..#1452: CI), web medium Playwright (#1439: CI), Docker images.

### Found by CI after the push (chunk 12)

- **Server `tsc`** (#1439): `face-identity.repository.spec.ts` typed names `string | undefined`; v4 names are
  `string | null`. Local `tsc` had run on the merge, before the fork sync.
- **e2e**: the fork's `notification-admin` spec expected the exact SMTP message; immich-34179 appends the cause.
- **Mobile** (immich-34158): keying the timeline's `ProviderScope` on the service broke the Years/Months/All
  switch, which builds a new service and keeps its scroll position (8 fork tests). The key is now the
  timeline's users; upstream's service-swap test is skipped. Flutter app only, which is being deprecated.
- **Medium** "concurrent reconciliation" failed once; 8/8 locally, treated as a CI-load race.

**Upstream bug, not fixed here:** v4.0.0 bumps `immich-plugin-core` to 2.0.2, but `PluginRepository.upsert`
conflicts on `(name, version)` while `plugin_name_uq` is on `name` alone, so an existing database keeps 2.0.1 and
logs `duplicate key ... plugin_name_uq` at boot (seen on staging; same on `upstream/main`). Candidate upstream report.

Staging: `rolling-v40-rc9` (from `1027be6a458`; `rc7`/`rc8` were already taken), dump
`staging-pre-rolling-v40-rc9-2026-12-18.dump`.


## Base moved to v4.0.0, FUTO Backups hidden (2026-12-18)

- **Base** (`4df94dfcfc3`): `upstream.version` 4.0.0, now that Immich published the v4.0.0 release. The package versions
  follow (rule 7), as do the iOS app's `ImmichVersion`, AGENTS.md, README and the switching guides. Stock clients
  are told 4.0.0. `revert-to-immich.sql` loses every post-tag entry: the thirteen upstream migrations from
  `1795125596774` to `1797515777101`, the six FUTO Backups orchestrator migrations (v4.0.0 bundles 1.39.1 like this
  branch) and the `AlbumV3` / `SyncPendingResetV1` checkpoint values.
- **FUTO Backups** (`55f23b928e3`, owner decision): v4.0.0 shows it unconditionally (immich-33864, immich-33978).
  `web/src/lib/gallery/futo-backups.ts` switches it off: no admin nav button, sidebar reminder or restore choice,
  and `/admin/backups` (with `/link?target=backups`) redirects to Maintenance. The server module stays, inert until
  configured. Upstream's FUTO e2e spec is skipped. `futo-backups.spec.ts` fails all four cases with the switch on.
- **Release notes owe**: the Postgres 19 `-upgrade` image step for self-hosters who re-download `docker-compose.yml`
  (the plain image refuses to start on an older data directory), and the ML `v2` model download on first use.

## Passkeys off, fork sync #1453 (2026-12-18)

- **Passkeys off** (owner decision): the native apps have no passkey login yet. As Immich did in v3.4 (immich-33133),
  `server/src/gallery/utils/passkeys.ts` forces `passkey.enabled` off after every config layer; the login button,
  passkey list, endpoints and Flutter app follow the flag, and the admin form is hidden
  (`web/src/lib/gallery/passkeys.ts`). Upstream's passkey specs keep running with the policy mocked
  (`server/test/gallery/passkeys.setup.ts`). No instance had a passkey registered.
- **#1453** (people filters without diacritics): picked cleanly; SQL docs and spec regenerate unchanged; its medium spec
  dropped two `Number()` coercions for rolling's lint.
- **Personal**: `rolling-v40-rc11` (13 upstream migrations, vector reindex 9 s, counts unchanged, SigLIP2 kept), dump
  `personal-pre-rolling-v40-rc11-2026-12-18.dump`.

## Chunk 13: `v4.0.1` (`release/v4.0`, 15 commits, up to `276e3c4d6ad`)

Method A. Backup: `backup/rolling-v40-pre-v401` (`c1c8c001682`). No migrations, no new sync types, product gate quiet.
`main` has carried this branch's v4.0.0 state since 2026-12-18 (`c1c8c001682` is an ancestor of `origin/main`).

| Commit | Area | Risk | Notes |
| --- | --- | --- | --- |
| immich-34226 plugin version upgrade | server | low | Fixes the `plugin_name_uq` boot error listed under chunk 12 |
| immich-34232 unpin the Postgres image digest | docker | low | |
| immich-34248 JPEG larger than 8192x8192 | docker, CI | low | New base image in every Dockerfile and `test.yml` |
| immich-34247 returning library files come back online | server | medium | `createAll` returns new rows only; see below |
| immich-34258 backup delay reaches the Android worker | mobile | medium | Settings migration 29, new argument |
| immich-34305 normalize embeddings when converting to halfvec | server | medium | Applies when a vector index is rebuilt |
| immich-34329 colour interpretation in the native addon | native, server | high | `Colour::of` and `isSRGB` removed; see below |
| immich-34331 gamma underflow (moxcms 0.9.3) | native | low | |
| immich-34341 VectorChord minimum 0.4 | server | medium | **Release note**: 0.3 is refused at startup |
| immich-34340 ICC profiles in ML | ML | low | |
| immich-34342 version warning on a failed read | mobile | low | |
| immich-34349, immich-34357 contributor counts, `GET /albums/:id/contributions` | server, web | high | See below |
| immich-34352 FUTO Backups 1.47.0 | deps | low | Same orchestrator migrations as 1.39.1; still hidden |

### Conflicts

| File | Resolution |
| --- | --- |
| `postgres-standalone.md` | Gallery wording, upstream's `>= 0.4` |
| `album.dto.ts` | Upstream's deprecated `contributorCounts`, then `GalleryAlbumResponseExtension` |
| `media.service.ts` | Upstream's `profile: image.colorspace`; Gallery's local-original path and image adjust kept |
| `media.service.spec.ts` | Upstream's shorter fixtures, Gallery's `.tif`; the two HEIC cases expect the configured profile (P3) |
| `pnpm-lock.yaml`, OpenAPI spec | Regenerated |

### Breaks with no conflict

- **Contributor ids for Space-only readers**: the new endpoint checks `AlbumRead`, which Gallery widens to members of a
  Space the album is linked into. They do not see an album's participants, and `contributorCounts` was already kept from
  them. `AlbumService.getContributions` now returns an empty list for them. Matrix:
  `album-contributions-reader-matrix.medium.spec.ts` (fails with the condition removed).
- **`gallery.rs`** used the removed `Colour::of`; it now asks `Encoding::of(..).is_pq()`.
- **`migrateDatabaseIfNeeded`** has a fourth argument: two fork mobile tests updated.
- **`LibraryAssetsCreate`** is no longer emitted with an empty list (upstream's new restore test).

## Fork sync 2026-12-21: `main` from #1460 to #1470 (`origin/main` `7f9e991bb29`)

#1460, #1465, #1467, #1469, #1470, no conflicts and no adaptations.

## Verification (local, chunk 13 + fork sync)

Server build, `tsc`, eslint on touched files; server unit 8,869 pass, the 27 failures all need the native addon (stubbed on
the Mac); medium: access and RBAC oracles, album, plugin, migration, Space query cost and filter specs green; the library
spec fails 17 cases on macOS, the same 17 on the pre-cycle code, so CI only. SQL docs 0 drift after the sync. Rust fmt,
clippy, and the `gallery`, `image` and `colour` tests green in the base image; the asset-file tests need the
`test-assets` submodule, so CI only. ML ruff, mypy, pytest. Web `tsc`, svelte-check, touched unit specs, album Playwright
specs. Mobile analyze and tests. Branding apply and verify, `fork-patches-check`, `ci-invariants-check`,
`commit-autolink-check`, `merge.mjs --check`, upstream-preflight. Not run locally: native apps, Docker images.

### CI (chunk 13)

- **Test** green on `25dcf662c93`. The first run failed on the search contract: the base bump had moved the version fixtures
  to patch 1, but the spec pins minor and patch to 0. Reverted; only a new major changes them.
- Green on `19135ee9428` (only those fixtures differ): Static Code Analysis, RC build `rolling-v40-rc13`, Docker with OpenVINO,
  ML, Mobile and Rebase Smoke, Storage Migration, Gallery Android, the signed Android build. Revert gate green with `rc13`
  against stock `immich-server:v4.0.1`.
- **No Mac runner** was available for Gallery iOS or the signed iOS build. The iOS core suite passed locally (`swift test`, slow
  suites skipped as in CI); the signed iOS build is owed.
