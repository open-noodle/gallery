// Static guard for private mode (specs/2026-12-27-private-mode-design.md, "Tests"): every function in server/src that
// reads a fact about a photo applies the private check, or is listed here with its reason. A new read fails until it
// is either given the check or added with a reason.
//
// "A fact about a photo" is a row of a table that names one: `asset` itself, every table with a column pointing at a
// photo or a face (`assetId`, `faceId`, a cover's `faceAssetId`, ...), found in src/schema/tables, and the tables that
// keep photo ids in a JSON column (`PHOTO_IDS_IN_DATA`). `PHOTO_TABLES` lists the result, so a table joining or leaving
// the set is seen. A read is a Kysely `selectFrom`, join, `updateTable` or `deleteFrom` on such a table, a call handing
// one to a helper that passes its parameter on to those (`upsertQuery('person', options)`), or raw SQL naming one after
// FROM or JOIN.
//
// "Applies the check" means the function reaches `notPrivateFor` or `isPrivate` (src/gallery/utils/asset-private.ts):
// directly, or through any function or method it calls that does, followed through the program with the TypeScript
// checker (a call resolves to the declaration it really names, so two methods sharing a name are not confused). It
// says the check is on the path, not that it is used right: the viewer gate (private-viewer-gate.spec.ts), the
// oracles and the canary sweep test that.
//
// Functions are named as the viewer gate names them: `Class.method`, a function, or the const or property an arrow is
// assigned to; what sits in no function (a module-level fragment, a trigger body) is the file's `<module>`. An entry
// names the photo tables the function reads, so a listed function that starts reading another one is asked again.
import { readFileSync, readdirSync } from 'node:fs';
import { join, relative } from 'node:path';
import ts from 'typescript';
import { describe, expect, it } from 'vitest';
import { serverProgram, syntheticProgram } from 'test/gallery/server-program.js';

const SERVER_ROOT = process.cwd();

/** The reasons, each a claim a reviewer can check against the function. */
export const REASON = {
  // Reads whose result the server keeps or acts on, in a job or in a request, and never answers with.
  processing: 'the server processes or stores the result (in a job or a request), never returning it to a user',
  // Reads after an access check that already applies private mode.
  checkedIds: 'reads only ids the caller has passed through checkAccess, which applies the check',
  // Writes keyed by ids already checked, returning nothing about other photos.
  write: 'a write on ids already checked; it returns nothing about photos the caller cannot see',
  // Pieces of a query.
  fragment: 'a piece of a query, composed by callers that each apply the check',
  // Never stricter than the Locked Folder (the design's rule).
  likeLocked: 'Locked Folder photos come through here too, so private ones do: never stricter than the Locked Folder',
  // Private mode's own bookkeeping.
  privateMode: "private mode's own bookkeeping: it reads the flags or acts on the private photos themselves",
  // The table is read for something that is not a photo fact.
  notAPhotoFact: 'reads the table for no fact about a photo (an aggregate over the whole server, a schema check)',
  // The caller applies the check, by a predicate it passes in or by filtering the ids or the result before use.
  callerChecks: 'the caller applies the check: it passes in the predicate, or filters the ids or the result first',
  // Dead code: if a caller appears, it must be classified again.
  unused: 'nothing in src calls it; a new caller needs this read classified again',
} as const;

/**
Every photo read that does not reach the check, with its reason. Each one was read with its callers and the evidence
for its reason is the nearest comment above it (one comment covers the entries under it that share it). A new entry
needs the same: a reason that is true for it, and the code that shows it. When none is true, the read is a gap: apply
the check instead.
*/
export const ALLOWED: Record<string, string> = {
  // src/gallery/repositories/access.repository.ts
  //   an arm of checkAccess for person ids; the person reads then apply requireShown / getSpacePeopleHiddenFor (404 for
  //   a person seen only on hidden photos) and the stand-in picture (person-viewer-reads.ts:55, shared-
  //   space.service.ts:2809)
  'src/gallery/repositories/access.repository.ts::GalleryPersonAccess.checkOwnerAccess (person)': REASON.fragment,
  'src/gallery/repositories/access.repository.ts::GalleryPersonAccess.checkSharedSpaceAccess (asset, asset_face, person)':
    REASON.fragment,
  'src/gallery/repositories/access.repository.ts::GalleryPersonAccess.checkSharedSpaceEditAccess (asset, asset_face, person)':
    REASON.fragment,
  'src/gallery/repositories/access.repository.ts::GalleryPersonAccess.checkUnlockedThumbnailAccess (asset, asset_face, person)':
    REASON.fragment,
  //   an arm of checkAccess for tag ids; tag contents and counts are narrowed where read
  'src/gallery/repositories/access.repository.ts::SharedSpaceAccess.checkTagAccess (asset, tag_asset)': REASON.fragment,
  //   an arm of checkAccess for album ids; the album contents, counts and cover are narrowed where read
  'src/gallery/repositories/access.repository.ts::SpaceAlbumAccess.checkSpaceLinkedAlbumAccess (album)':
    REASON.fragment,
  'src/gallery/repositories/access.repository.ts::SpaceAlbumAccess.checkSpaceLinkedAlbumReadAccess (album)':
    REASON.fragment,
  //   an arm of checkAccess (asset ids): its result is narrowed by withPrivateNarrowing (access-private.ts:43) or
  //   withoutPrivateDenied (access-grants.ts:72, 127)
  'src/gallery/repositories/access.repository.ts::SpaceAssetAccess.checkSpaceAccess (asset, shared_space_asset)':
    REASON.fragment,
  'src/gallery/repositories/access.repository.ts::SpaceAssetAccess.checkSpaceAccessForSpace (asset, shared_space_asset)':
    REASON.fragment,
  'src/gallery/repositories/access.repository.ts::SpaceAssetAccess.checkSpaceEditAccess (asset, shared_space_asset)':
    REASON.fragment,
  //   an arm of checkAccess for stack ids; the stack contents are narrowed where read (stackShownBy, stack-stand-
  //   in.ts)
  'src/gallery/repositories/access.repository.ts::SpaceAssetAccess.checkSpaceStackAccess (asset)': REASON.fragment,

  // src/gallery/repositories/cleanup.repository.ts
  //   cleanupFileSizeExpr, the Live Photo-inclusive size: a piece of the cleanup lists and queue counts
  //   (cleanupAssetColumns, countQueue), which apply the check
  'src/gallery/repositories/cleanup.repository.ts::<module> (asset_exif)': REASON.fragment,
  //   CleanupService.commit on rows already filtered by getDeniedIds(privateViewer) (cleanup.service.ts:409-414, 466)
  'src/gallery/repositories/cleanup.repository.ts::CleanupRepository.applyCommitDecisions (asset)': REASON.write,
  //   deletes the caller own cleanup decision rows (cleanup.service.ts:477), returns nothing
  'src/gallery/repositories/cleanup.repository.ts::CleanupRepository.deleteDecisions (cleanup_decision)': REASON.write,
  //   CleanupService.getAssetsInSpaces (cleanup.service.ts:482): which of the caller own given ids are in a Space; no
  //   visibility filter, so Locked Folder ids answer the same; a private photo can be in a Space but only its owner is
  //   asked about
  'src/gallery/repositories/cleanup.repository.ts::CleanupRepository.getAssetIdsInSpaces (album, album_asset, asset, shared_space_asset)':
    REASON.likeLocked,
  //   ids from fetchBurstWindow, which takes the viewer (cleanup.service.ts:320-333)
  'src/gallery/repositories/cleanup.repository.ts::CleanupRepository.getBurstClipDistances (smart_search)':
    REASON.checkedIds,
  //   CleanupService.commit filters the rows by getDeniedIds(privateViewer) before use (cleanup.service.ts:409-414)
  'src/gallery/repositories/cleanup.repository.ts::CleanupRepository.getCommitCandidates (asset)': REASON.checkedIds,
  //   CleanupService.getAssetsInSpaces (cleanup.service.ts:483): which of the caller own ids are external; no
  //   visibility filter, Locked Folder ids answer the same
  'src/gallery/repositories/cleanup.repository.ts::CleanupRepository.getExternalLibraryAssetIds (asset)':
    REASON.likeLocked,
  //   quality analysis job (cleanup.service.ts:561)
  'src/gallery/repositories/cleanup.repository.ts::CleanupRepository.getForQualityAnalysis (asset, asset_exif, asset_job_status_gallery, asset_quality)':
    REASON.processing,
  //   quality analysis queue-all job (cleanup.service.ts:534)
  'src/gallery/repositories/cleanup.repository.ts::CleanupRepository.resetQualityAnalyzedAt (asset_job_status_gallery)':
    REASON.processing,
  //   quality analysis job write (cleanup.service.ts:581)
  'src/gallery/repositories/cleanup.repository.ts::CleanupRepository.updateQualityScreenshot (asset_quality)':
    REASON.processing,
  //   filter of the cleanup queue reads, which take privateViewer (cleanup.service.ts:106-182)
  'src/gallery/repositories/cleanup.repository.ts::applyHideFaces (asset_face)': REASON.fragment,
  //   column list of the cleanup queue reads, which take privateViewer
  'src/gallery/repositories/cleanup.repository.ts::cleanupAssetColumns (album, album_asset)': REASON.fragment,
  //   filter of the cleanup queue reads, which take privateViewer
  'src/gallery/repositories/cleanup.repository.ts::keptForQueue (cleanup_decision)': REASON.fragment,

  // src/gallery/repositories/data-saver-video.repository.ts
  //   DataSaverVideoService.playbackDataSaverVideo after requireAccess(AssetView, [id]) (data-saver-
  //   video.service.ts:211-218)
  'src/gallery/repositories/data-saver-video.repository.ts::DataSaverVideoRepository.get (asset_data_saver_video)':
    REASON.checkedIds,
  //   Data Saver transcode job (data-saver-video.service.ts:143)
  'src/gallery/repositories/data-saver-video.repository.ts::DataSaverVideoRepository.getForJob (asset, asset_data_saver_video, asset_file)':
    REASON.processing,
  //   IntegrityService file check (integrity.service.ts:319)
  'src/gallery/repositories/data-saver-video.repository.ts::DataSaverVideoRepository.getPathsByPaths (asset_data_saver_video)':
    REASON.processing,
  //   Data Saver queue job (data-saver-video.service.ts:118)
  'src/gallery/repositories/data-saver-video.repository.ts::DataSaverVideoRepository.streamForQueue (asset, asset_data_saver_video)':
    REASON.processing,

  // src/gallery/repositories/face-search.repository.ts
  //   face jobs: suggestion scan (face-suggestion.service.ts:249, 358), Space identity reconciliation (shared-
  //   space.service.ts:3499), face-repair scan (face-repair.service.ts:395), and the admin's face-repair run, which
  //   answers with per-person counts only; results are stored, and the reads of suggestions, people and repair
  //   findings apply the check
  'src/gallery/repositories/face-search.repository.ts::FaceSearchRepository.searchFaces (asset, asset_face, face_search, person)':
    REASON.processing,

  // src/gallery/repositories/filter-suggestion.repository.ts
  //   narrows the asset query it is handed; its callers build that query with
  //   .where(notPrivateWhere(options.privateViewer)) (buildFilteredAssetIds, and the exif suggestion queries near line
  //   470)
  'src/gallery/repositories/filter-suggestion.repository.ts::FilterSuggestionRepository.applySuggestionScope (album_asset)':
    REASON.fragment,
  //   getFilteredPeople passes filteredIds = buildFilteredAssetIds, which applies
  //   notPrivateWhere(options.privateViewer); a person appears only for a face on those photos
  'src/gallery/repositories/filter-suggestion.repository.ts::FilterSuggestionRepository.buildFilteredGlobalPeopleQuery (asset_face, person)':
    REASON.fragment,
  //   getFilteredPeople passes filteredIds = buildFilteredAssetIds (notPrivateWhere(options.privateViewer))
  'src/gallery/repositories/filter-suggestion.repository.ts::FilterSuggestionRepository.buildFilteredSpacePeopleQuery (asset_face, shared_space_person, shared_space_person_face)':
    REASON.fragment,
  //   joins faces only to filtered_assets = the caller's id query: buildFilteredAssetIds (notPrivateWhere) in
  //   getFilteredPeople, buildSmartFacetFilteredAssetIds (checked candidates) and searchOptionsScope (private-checked)
  //   in smart-facet
  'src/gallery/repositories/filter-suggestion.repository.ts::getFilteredIdentityPeopleRows (asset_face, face_identity_face, person, shared_space_person, shared_space_person_face)':
    REASON.fragment,

  // src/gallery/repositories/gallery-asset.repository.ts
  //   only caller SharedSpaceService's linked-album face sync job (shared-space.service.ts ~3790); writes Space face
  //   rows, the people reads apply the check
  'src/gallery/repositories/gallery-asset.repository.ts::GalleryAssetRepository.getByAlbumIdWithFaces (asset, asset_face)':
    REASON.processing,
  //   only caller SharedSpaceService's linked-library face sync job (shared-space.service.ts ~3740)
  'src/gallery/repositories/gallery-asset.repository.ts::GalleryAssetRepository.getByLibraryIdWithFaces (asset, asset_face)':
    REASON.processing,
  //   afterDuplicateGroupResolve (duplicate-resolve.ts:106) on idsToTrash already checked by the duplicate resolve's
  //   requireAccess; writes checksum tombstones, returns nothing to the user
  'src/gallery/repositories/gallery-asset.repository.ts::GalleryAssetRepository.getChecksumsByIds (asset)':
    REASON.write,
  //   only caller VideoTrimService.removeTrimmedFiles, a thumbnail/trim job path
  'src/gallery/repositories/gallery-asset.repository.ts::GalleryAssetRepository.getEditedEncodedVideo (asset_file)':
    REASON.processing,
  //   computePhysicalUsage (storage-usage.ts:93): a set used only to leave external files out of the user's byte total
  'src/gallery/repositories/gallery-asset.repository.ts::GalleryAssetRepository.getExternalAssetIds (asset)':
    REASON.notAPhotoFact,
  //   admin takeout GET /admin/users/{id}/library-manifest (library-manifest.service.ts:22): lists the Locked Folder
  //   too, owner decision 2026-12-27, canary requires it
  'src/gallery/repositories/gallery-asset.repository.ts::GalleryAssetRepository.getOwnedManifestAssets (asset, asset_exif)':
    REASON.likeLocked,
  //   sidecar check job (metadata.service.ts:504): saves the sidecar path it found
  'src/gallery/repositories/gallery-asset.repository.ts::GalleryAssetRepository.saveSidecarCheck (asset_file)':
    REASON.processing,
  //   the upload's move to S3 (backend-media-server.ts:422, from asset-media.service.ts:195 and asset-
  //   upload.service.ts:363): saves the keys of the asset the request just created; the boolean decides only what to
  //   clean up
  'src/gallery/repositories/gallery-asset.repository.ts::GalleryAssetRepository.saveUploadMove (asset, asset_file)':
    REASON.processing,

  // src/gallery/repositories/gallery-duplicate.repository.ts
  //   TrashService.restoreAssets after requireAccess AssetDelete on the ids (private-narrowed); deletes the caller's
  //   own checksum tombstones
  'src/gallery/repositories/gallery-duplicate.repository.ts::GalleryDuplicateRepository.deleteConflictingTombstones (asset, asset_duplicate_checksum)':
    REASON.write,
  //   TrashService.restore: deletes the caller's own checksum tombstones that conflict with their active photos;
  //   returns nothing
  'src/gallery/repositories/gallery-duplicate.repository.ts::GalleryDuplicateRepository.deleteConflictingTombstonesForUser (asset, asset_duplicate_checksum)':
    REASON.write,
  //   asset-update-hooks beforeAssetUpdateAll: refuses joining a duplicate group holding another owner's photo; it
  //   sees trashed, hidden and Locked photos alike (its comment), so a private one answers as a Locked one does
  'src/gallery/repositories/gallery-duplicate.repository.ts::GalleryDuplicateRepository.hasOtherOwner (asset)':
    REASON.likeLocked,

  // src/gallery/repositories/gallery-person.repository.ts
  //   FaceSuggestionService scan job (face-suggestion.service.ts:239); suggestion eligibility applies the viewer at
  //   read time
  'src/gallery/repositories/gallery-person.repository.ts::GalleryPersonRepository.getAssignedFaceEmbeddings (asset_face, face_search)':
    REASON.processing,
  //   person-throwback memory rule (person-throwback.rule.ts:62) stores memories; memory reads apply the check
  'src/gallery/repositories/gallery-person.repository.ts::GalleryPersonRepository.getDormantPeople (asset, asset_face, asset_file, person)':
    REASON.processing,
  //   PersonViewerReads owner thumbnail (person-viewer-reads.ts:163): reads the stored face's photo only to ask
  //   getDeniedIds(viewer) whether to serve a stand-in
  'src/gallery/repositories/gallery-person.repository.ts::GalleryPersonRepository.getFaceAssetIdAnyState (asset_face)':
    REASON.privateMode,
  //   FaceRepairService.getAdminFaceThumbnail (face-repair.service.ts:1312) then isPrivateForOthers, the strict form
  'src/gallery/repositories/gallery-person.repository.ts::GalleryPersonRepository.getFaceByIdIncludingTombstoned (asset, asset_face)':
    REASON.checkedIds,
  //   VideoFaceService.getReadableFace then requireAccess([face.assetId]) (video-face.service.ts:506-511);
  //   FaceRepairService.getAdminFacePreview then isPrivateForOthers (face-repair.service.ts:1339)
  'src/gallery/repositories/gallery-person.repository.ts::GalleryPersonRepository.getFaceByIdOnLiveAsset (asset, asset_face)':
    REASON.checkedIds,
  //   the caller's favourite flags for identities already listed (shared-space.service.ts:1896, 4915); no photo field
  //   read
  'src/gallery/repositories/gallery-person.repository.ts::GalleryPersonRepository.getFavoriteIdentityIds (face_identity)':
    REASON.notAPhotoFact,
  //   FaceSuggestionService nightly scan (face-suggestion.service.ts:316)
  'src/gallery/repositories/gallery-person.repository.ts::GalleryPersonRepository.getScannablePeopleWithUnassignedFaces (asset, asset_face, face_search, person)':
    REASON.processing,
  //   identity merge propagation (gallery-person.repository.ts:313): whether the stored cover still belongs, the
  //   stored choice is kept
  'src/gallery/repositories/gallery-person.repository.ts::GalleryPersonRepository.isFeatureFaceValid (asset_face)':
    REASON.processing,
  //   row locks in identity merge propagation (identity-merge-propagation.service.ts:289, 481, 557)
  'src/gallery/repositories/gallery-person.repository.ts::GalleryPersonRepository.lockPeopleForMerge (person)':
    REASON.processing,
  //   identity merge propagation write (identity-merge-propagation.service.ts:326)
  'src/gallery/repositories/gallery-person.repository.ts::GalleryPersonRepository.mergePersonProfile (asset_face, person)':
    REASON.processing,
  //   SharedSpaceService face assignment writes (shared-space.service.ts:2191, 2372) after the space role check
  'src/gallery/repositories/gallery-person.repository.ts::GalleryPersonRepository.setFaceOwnerPerson (asset_face)':
    REASON.write,
  //   GalleryPeopleService favourite toggle (gallery-people.service.ts:265), the caller's own flag
  'src/gallery/repositories/gallery-person.repository.ts::GalleryPersonRepository.setIdentityFavorite (person)':
    REASON.write,
  //   inner re-select of getOrCreateOwnerPersonForIdentity (gallery-person.repository.ts:408), identity merge
  //   propagation; returns a person id only
  'src/gallery/repositories/gallery-person.repository.ts::find (person)': REASON.processing,
  //   selection helper for the two admin face reads above, which each apply isPrivateForOthers
  'src/gallery/repositories/gallery-person.repository.ts::withPersonAnyOwner (person)': REASON.fragment,

  // src/gallery/repositories/gallery-sync.repository.ts
  //   AuditTableCleanup job (gallery-sync.streams.ts:1490, cleanupAuditTables): prunes old tombstones, returns nothing
  'src/gallery/repositories/gallery-sync.repository.ts::AssetFavoriteSync.cleanupAuditTable (asset_favorite_audit)':
    REASON.processing,
  //   the user's own unfavourite tombstones (asset_favorite_audit.userId = the syncing user), an asset id only; an
  //   unfavourite of a Locked photo goes the same way. The upserts filter: syncNotPrivateUnlessOwn
  'src/gallery/repositories/gallery-sync.repository.ts::AssetFavoriteSync.getDeletes (asset_favorite_audit)':
    REASON.likeLocked,
  //   AuditTableCleanup job (gallery-sync.streams.ts:1490, cleanupAuditTables): prunes old tombstones, returns nothing
  'src/gallery/repositories/gallery-sync.repository.ts::AssetPrivateSync.cleanupAuditTable (asset_private_audit)':
    REASON.processing,
  'src/gallery/repositories/gallery-sync.repository.ts::LibraryAssetSync.cleanupAuditTable (library_asset_audit, shared_space_library_asset_audit)':
    REASON.processing,
  //   tombstones only (library_asset_audit, shared_space_library_asset_audit): ids the device already holds; private-
  //   mode purgeSpaceEdges writes into shared_space_library_asset_audit so a marked photo leaves members' phones
  //   through this stream
  'src/gallery/repositories/gallery-sync.repository.ts::LibraryAssetSync.getDeletes (asset, library_asset_audit, shared_space_library_asset_audit)':
    REASON.privateMode,
  //   the user's own album-hidden preference rows (spaceId, albumId, userId); joins album only for deletedAt; no photo
  //   column
  'src/gallery/repositories/gallery-sync.repository.ts::SharedSpaceAlbumHiddenSync.getBackfill (album)':
    REASON.notAPhotoFact,
  //   the user's own album-hidden preference rows; joins album only for deletedAt
  'src/gallery/repositories/gallery-sync.repository.ts::SharedSpaceAlbumHiddenSync.getUpserts (album)':
    REASON.notAPhotoFact,
  //   space-album link rows (SHARED_SPACE_ALBUM_SYNC_COLUMNS: spaceId, albumId, showInTimeline, folderId, addedById,
  //   dates); no cover or photo id
  'src/gallery/repositories/gallery-sync.repository.ts::SharedSpaceAlbumLinkSync.getBackfill (album)':
    REASON.notAPhotoFact,
  //   space-album link rows (SHARED_SPACE_ALBUM_SYNC_COLUMNS); no cover or photo id
  'src/gallery/repositories/gallery-sync.repository.ts::SharedSpaceAlbumLinkSync.getUpserts (album)':
    REASON.notAPhotoFact,
  //   AuditTableCleanup job (gallery-sync.streams.ts:1490, cleanupAuditTables): prunes old tombstones, returns nothing
  'src/gallery/repositories/gallery-sync.repository.ts::SharedSpaceAlbumToAssetSync.cleanupAuditTable (album_space_asset_audit, shared_space_album_asset_audit)':
    REASON.processing,
  //   tombstones only (album_asset_audit, shared_space_album_asset_audit, album_space_asset_audit); purgeSpaceEdges
  //   writes the last two when a photo is marked, so its album edges leave members' phones here
  'src/gallery/repositories/gallery-sync.repository.ts::SharedSpaceAlbumToAssetSync.getDeletes (album_asset_audit, album_space_asset_audit, asset, shared_space_album_asset_audit)':
    REASON.privateMode,
  //   AuditTableCleanup job (gallery-sync.streams.ts:1490, cleanupAuditTables): prunes old tombstones, returns nothing
  'src/gallery/repositories/gallery-sync.repository.ts::SharedSpaceToAssetSync.cleanupAuditTable (shared_space_asset_audit)':
    REASON.processing,
  //   tombstones only (shared_space_asset_audit, Spaces the user can open); purgeSpaceEdges writes one when a photo is
  //   marked, so it leaves members' phones through this stream
  'src/gallery/repositories/gallery-sync.repository.ts::SharedSpaceToAssetSync.getDeletes (shared_space_asset_audit)':
    REASON.privateMode,

  // src/gallery/repositories/image-adjust.repository.ts
  //   GalleryAssetService.removeAdjust after requireAccess(AssetEditDelete, [id]); returns a boolean about that id
  //   only
  'src/gallery/repositories/image-adjust.repository.ts::ImageAdjustRepository.delete (asset, asset_edit, asset_image_adjust, asset_video_trim)':
    REASON.write,
  //   GalleryAssetService.getAdjust after requireAccess(AssetRead, [id]); also getForRender in MediaService edited-
  //   thumbnail job
  'src/gallery/repositories/image-adjust.repository.ts::ImageAdjustRepository.get (asset_image_adjust)':
    REASON.checkedIds,
  //   called only by getForRender inside MediaService.generateEditedThumbnails (job)
  'src/gallery/repositories/image-adjust.repository.ts::ImageAdjustRepository.markEdited (asset)': REASON.processing,
  //   GalleryAssetService.setAdjust after requireAccess(AssetEditCreate, [id]); returns nothing
  'src/gallery/repositories/image-adjust.repository.ts::ImageAdjustRepository.upsert (asset)': REASON.write,

  // src/gallery/repositories/memory-rule-asset.repository.ts
  //   memory generation: read only by RuleMemoryService (@OnJob MemoryRuleGenerate) and its rules; private photos are
  //   processed into memories like any other, and every memory read (searchAccessible, get, statisticsAccessible)
  //   applies notPrivateWhere and memoryNotOnlyPrivate
  'src/gallery/repositories/memory-rule-asset.repository.ts::MemoryRuleAssetRepository.getForOverlapReconcile (asset, asset_face, memory_asset, person)':
    REASON.processing,
  'src/gallery/repositories/memory-rule-asset.repository.ts::MemoryRuleAssetRepository.getMemoryAssetsForLocation (asset, asset_exif, asset_file)':
    REASON.processing,
  'src/gallery/repositories/memory-rule-asset.repository.ts::MemoryRuleAssetRepository.getMemoryAssetsForPeriod (asset, asset_exif, asset_file)':
    REASON.processing,
  'src/gallery/repositories/memory-rule-asset.repository.ts::MemoryRuleAssetRepository.getMemoryAssetsForPersonWindow (asset, asset_face, asset_file)':
    REASON.processing,
  'src/gallery/repositories/memory-rule-asset.repository.ts::MemoryRuleAssetRepository.getMemoryFacesForPeriod (asset, asset_face, asset_file, person)':
    REASON.processing,
  'src/gallery/repositories/memory-rule-asset.repository.ts::MemoryRuleAssetRepository.getMemoryLocationClusters (asset, asset_exif, asset_file)':
    REASON.processing,
  'src/gallery/repositories/memory-rule-asset.repository.ts::MemoryRuleAssetRepository.getMemoryPersonDailyCounts (asset, asset_face, asset_file)':
    REASON.processing,

  // src/gallery/repositories/person-cover.repository.ts
  //   PersonCoverService cover picker (person-cover.service.ts:45-160): stores the chosen cover; the stored choice is
  //   kept and a viewer who may not see it gets a stand-in at read time (person-viewer-reads.ts thumbnail)
  'src/gallery/repositories/person-cover.repository.ts::PersonCoverRepository.applyPersonPick (asset_face, person, person_cover)':
    REASON.processing,
  'src/gallery/repositories/person-cover.repository.ts::PersonCoverRepository.applySpacePersonPick (shared_space_person, shared_space_person_face)':
    REASON.processing,
  'src/gallery/repositories/person-cover.repository.ts::PersonCoverRepository.getIdentityHandPickedCovers (asset_face, person, person_cover, shared_space_person)':
    REASON.processing,
  'src/gallery/repositories/person-cover.repository.ts::PersonCoverRepository.getPersonCandidates (asset_exif)':
    REASON.processing,
  'src/gallery/repositories/person-cover.repository.ts::PersonCoverRepository.getPersonCover (person_cover)':
    REASON.processing,
  'src/gallery/repositories/person-cover.repository.ts::PersonCoverRepository.getSpacePersonCandidates (asset_exif)':
    REASON.processing,
  'src/gallery/repositories/person-cover.repository.ts::PersonCoverRepository.getSpacePersonCover (shared_space_person_cover)':
    REASON.processing,
  'src/gallery/repositories/person-cover.repository.ts::PersonCoverRepository.streamPeopleToPick (asset_face, person, person_cover)':
    REASON.processing,
  'src/gallery/repositories/person-cover.repository.ts::PersonCoverRepository.streamSpacePeopleToPick (shared_space_person, shared_space_person_cover, shared_space_person_face)':
    REASON.processing,
  //   query helper of the cover picker below (processing)
  'src/gallery/repositories/person-cover.repository.ts::candidateFaces (asset, asset_face, asset_face_video_frame, face_search)':
    REASON.fragment,
  'src/gallery/repositories/person-cover.repository.ts::onlyFaceOfPersonOnAsset (asset_face)': REASON.fragment,
  'src/gallery/repositories/person-cover.repository.ts::onlyFaceOfSpacePersonOnAsset (asset_face, shared_space_person_face)':
    REASON.fragment,
  'src/gallery/repositories/person-cover.repository.ts::spacePersonCandidates (shared_space_person, shared_space_person_face)':
    REASON.fragment,

  // src/gallery/repositories/pet-face.repository.ts
  //   pet detection/recognition only: callers are PetDetectionService and PetRecognitionService @OnJob handlers,
  //   VideoPetDetector and pet-buckets (both used only by PetDetectionService), and
  //   SharedSpaceRepository.deleteAllPets in the recognition reset; returns nothing to a user
  'src/gallery/repositories/pet-face.repository.ts::PetFaceRepository.applyVideoPets (asset_face)': REASON.processing,
  'src/gallery/repositories/pet-face.repository.ts::PetFaceRepository.deleteAllPets (asset_face, person)':
    REASON.processing,
  'src/gallery/repositories/pet-face.repository.ts::PetFaceRepository.getByOwnerAndSpecies (person)': REASON.processing,
  'src/gallery/repositories/pet-face.repository.ts::PetFaceRepository.getForPetDetection (asset)': REASON.processing,
  'src/gallery/repositories/pet-face.repository.ts::PetFaceRepository.getForVideoPetDetect (asset, asset_face, asset_face_video_frame, asset_video_trim, pet_search)':
    REASON.processing,
  'src/gallery/repositories/pet-face.repository.ts::PetFaceRepository.getLatestPetDate (asset_job_status_gallery)':
    REASON.processing,
  'src/gallery/repositories/pet-face.repository.ts::PetFaceRepository.getPetFaceForRecognition (asset, asset_face)':
    REASON.processing,
  'src/gallery/repositories/pet-face.repository.ts::PetFaceRepository.getPetFramePaths (asset_face, asset_face_video_frame, pet_search)':
    REASON.processing,
  'src/gallery/repositories/pet-face.repository.ts::PetFaceRepository.getUnassignedPetFaces (asset_face, pet_search)':
    REASON.processing,
  'src/gallery/repositories/pet-face.repository.ts::PetFaceRepository.markVideoPetsSampled (asset)': REASON.processing,
  'src/gallery/repositories/pet-face.repository.ts::PetFaceRepository.purgePetRecognitionArtifacts (asset_face, person, shared_space_person)':
    REASON.processing,
  'src/gallery/repositories/pet-face.repository.ts::PetFaceRepository.searchPets (asset, asset_face, pet_search)':
    REASON.processing,
  'src/gallery/repositories/pet-face.repository.ts::PetFaceRepository.setPetsDetectedAt (asset)': REASON.processing,
  'src/gallery/repositories/pet-face.repository.ts::PetFaceRepository.streamForPetDetectionJob (asset, asset_job_status, asset_job_status_gallery)':
    REASON.processing,
  'src/gallery/repositories/pet-face.repository.ts::PetFaceRepository.streamVideosForPetSampling (asset, asset_face, asset_face_video_frame, asset_job_status_gallery)':
    REASON.processing,
  'src/gallery/repositories/pet-face.repository.ts::deleteEmbeddedPetFaces (asset_face, pet_search)': REASON.processing,
  'src/gallery/repositories/pet-face.repository.ts::withPetSearch (pet_search)': REASON.processing,

  // src/gallery/repositories/private-mode.repository.ts
  //   markPrivate: writes shared_space_person_face_audit rows for links on the photos being marked, so phones drop
  //   them
  'src/gallery/repositories/private-mode.repository.ts::PrivateModeRepository.deleteSpacePersonFaceLinksOn (asset_face, shared_space_person, shared_space_person_face)':
    REASON.privateMode,
  //   PrivateModeService.requireUnmarkAllowed/setPrivate: the Undo window check, reads the flags of the caller's own
  //   requested ids
  'src/gallery/repositories/private-mode.repository.ts::PrivateModeRepository.getMarkedSince (asset_private)':
    REASON.privateMode,
  //   PrivateModeService.setPrivate: returns which requested ids the caller owns (plus the other half of each Live
  //   Photo) to refuse others' photos
  'src/gallery/repositories/private-mode.repository.ts::PrivateModeRepository.getOwnedWithLivePhotoHalves (asset)':
    REASON.privateMode,
  //   PrivateModeService.setPrivate/releasePrivatePhotos: the user ids to send resource events to, for the caller's
  //   own photos (owner-checked first); returns no photo
  'src/gallery/repositories/private-mode.repository.ts::PrivateModeRepository.getUsersWhoSee (album_asset, album_space_asset, asset, shared_space_asset)':
    REASON.privateMode,
  //   PrivateModeService.releaseBatch: takes the private photos being moved to the Locked Folder off individual links
  'src/gallery/repositories/private-mode.repository.ts::PrivateModeRepository.removeFromSharedLinks (shared_link_asset)':
    REASON.privateMode,
  //   markPrivate/unmarkPrivate: restamps the flags and touches the photos last (watermark race fix)
  'src/gallery/repositories/private-mode.repository.ts::PrivateModeRepository.stampLast (asset_private)':
    REASON.privateMode,
  //   mark/unmark: touches albums and Spaces covered by or holding the photos, so phones get the stand-in
  'src/gallery/repositories/private-mode.repository.ts::PrivateModeRepository.touchCoveredBy (album_asset, album_space_asset, asset, asset_private, shared_space_asset)':
    REASON.privateMode,
  //   mark/unmark: touches the people pictured on the photos, so phones re-fetch their picture
  'src/gallery/repositories/private-mode.repository.ts::PrivateModeRepository.touchPeoplePicturedOn (person, shared_space_person, shared_space_person_face)':
    REASON.privateMode,
  //   unmarkPrivate: no-op update of the face links on the photos so they are sent again
  'src/gallery/repositories/private-mode.repository.ts::PrivateModeRepository.touchSpacePersonFaceLinksOn (asset_face, shared_space_person_face)':
    REASON.privateMode,
  //   mark/unmark: touches the stacks of the photos so phones get the stand-in
  'src/gallery/repositories/private-mode.repository.ts::PrivateModeRepository.touchStacksOf (asset, stack)':
    REASON.privateMode,
  //   deletes the flags of the given ids (owner-checked in PrivateModeService.setPrivate / release)
  'src/gallery/repositories/private-mode.repository.ts::PrivateModeRepository.unmarkPrivate (asset_private)':
    REASON.privateMode,
  //   inner arrow of touchPeoplePicturedOn: selects the faces on the photos being marked/unmarked, to touch their
  //   people
  'src/gallery/repositories/private-mode.repository.ts::faces (asset_face)': REASON.privateMode,

  // src/gallery/repositories/smart-facet.repository.ts
  //   computeSearchOptions passes scoped() = searchOptionsScope (browse: withTimeBucketAssetFilters →
  //   notPrivateWhere(options.privateViewer); query: the checked candidates table); every row joins faces of that set
  'src/gallery/repositories/smart-facet.repository.ts::SmartFacetRepository.getSearchOptionsPeople (asset_face, person, shared_space_person, shared_space_person_face)':
    REASON.fragment,
  //   a global cache key of newest updateIds and pg_stat write counters, the same for every user; it says only that
  //   something changed somewhere
  'src/gallery/repositories/smart-facet.repository.ts::SmartFacetRepository.getSearchOptionsWatermark (album, album_asset, album_asset_audit, album_space_asset, album_space_asset_audit, asset, asset_audit, asset_exif, asset_face_audit, asset_favorite, asset_favorite_audit, face_identity, face_identity_face, person, shared_space, shared_space_asset, shared_space_asset_audit, shared_space_person)':
    REASON.notAPhotoFact,
  //   getSearchOptionsAvailability passes scope() = searchOptionsScope (private-checked in both modes, see
  //   getSearchOptionsPeople)
  'src/gallery/repositories/smart-facet.repository.ts::SmartFacetRepository.searchOptionsPeopleProbe (asset_face, face_identity_face, person, shared_space_person, shared_space_person_face)':
    REASON.fragment,
  //   SQL fragment of searchOptionsPeopleProbe: tests a person profile for faces already joined from the scoped
  //   (private-checked) asset set; its own face EXISTS has no visibility filter, as for Locked
  'src/gallery/repositories/smart-facet.repository.ts::identityProfile (asset_face, person, shared_space_person, shared_space_person_face)':
    REASON.fragment,
  //   wraps an already-scoped asset set (searchOptionsScope: withTimeBucketAssetFilters applies
  //   notPrivateWhere(privateViewer) in browse mode, the checked candidates table in query mode) in a CTE; adds no rows
  'src/gallery/repositories/smart-facet.repository.ts::materialized (asset)': REASON.fragment,

  // src/gallery/repositories/space-album.repository.ts
  //   LibraryManifestService.getManifest, the admin library manifest (GET /admin/users/{id}/library-manifest), which
  //   lists the Locked Folder and so private photos too (design: admin exceptions)
  'src/gallery/repositories/space-album.repository.ts::SpaceAlbumRepository.getOwnedAlbumIdsForAssets (album, album_asset)':
    REASON.likeLocked,
  //   deletes only the ids getContributedAssetIds returned for the caller (now viewer-checked); returns nothing
  'src/gallery/repositories/space-album.repository.ts::SpaceAlbumRepository.removeContributedAssetIds (album_space_asset)':
    REASON.write,

  // src/gallery/repositories/space-people-sync.repository.ts
  //   AuditTableCleanup job (gallery-sync.streams.ts:1490, cleanupAuditTables): prunes old tombstones, returns nothing
  'src/gallery/repositories/space-people-sync.repository.ts::SharedSpacePersonFaceSync.cleanupAuditTable (shared_space_person_face_audit)':
    REASON.processing,
  //   tombstones only (shared_space_person_face_audit: person and face ids, Spaces the user can open); marking writes
  //   them so members' phones drop the face links on a private photo (design "Counts and covers")
  'src/gallery/repositories/space-people-sync.repository.ts::SharedSpacePersonFaceSync.getDeletes (shared_space_person_face_audit)':
    REASON.privateMode,

  // src/gallery/repositories/spatial-scene.repository.ts
  //   SpatialSceneService.getChoices (admin route): one server-wide count of per-photo choices, names no photo
  'src/gallery/repositories/spatial-scene.repository.ts::SpatialSceneRepository.countOffers (asset_spatial_scene_offer)':
    REASON.notAPhotoFact,
  //   SpatialSceneService.clearChoices (admin housekeeping): deletes every choice, returns a count
  'src/gallery/repositories/spatial-scene.repository.ts::SpatialSceneRepository.deleteOffers (asset_spatial_scene_offer)':
    REASON.write,
  //   SpatialSceneService.getDepthMap after requireAccess AssetView, setOffer after requireActionable
  //   (requireAssetEditAccess: checkAccess + withoutPrivateDenied); asset-response-overlay inside AssetService.get
  //   after requireAccess AssetRead
  'src/gallery/repositories/spatial-scene.repository.ts::SpatialSceneRepository.get (asset_spatial_scene, asset_spatial_scene_offer)':
    REASON.checkedIds,
  //   SpatialSceneService.handleSpatialScene (@OnJob SpatialScene); also requireActionable after
  //   requireAssetEditAccess (private-narrowed)
  'src/gallery/repositories/spatial-scene.repository.ts::SpatialSceneRepository.getForJob (asset, asset_exif, asset_file)':
    REASON.processing,
  //   asset-response-overlay (AssetService.get → applyAssetResponseOverlay) after requireAccess AssetRead on the id,
  //   narrowed by withPrivateNarrowing
  'src/gallery/repositories/spatial-scene.repository.ts::SpatialSceneRepository.getOffer (asset_spatial_scene_offer)':
    REASON.checkedIds,
  //   GalleryBaseService.getGalleryThumbnailFolderPaths <- IntegrityService.handleUntrackedFiles (@OnJob
  //   IntegrityUntrackedFiles)
  'src/gallery/repositories/spatial-scene.repository.ts::SpatialSceneRepository.getPathsByPaths (asset_spatial_scene)':
    REASON.processing,
  //   SpatialSceneService.setOffer after requireActionable (requireAssetEditAccess, private-narrowed)
  'src/gallery/repositories/spatial-scene.repository.ts::SpatialSceneRepository.setOffer (asset_spatial_scene_offer)':
    REASON.write,
  //   SpatialSceneService.handleQueueSpatialScene (@OnJob SpatialSceneQueueAll)
  'src/gallery/repositories/spatial-scene.repository.ts::SpatialSceneRepository.streamForQueue (asset, asset_spatial_scene)':
    REASON.processing,

  // src/gallery/repositories/switch-to-immich.repository.ts
  //   SwitchToImmichService (immich-admin switch-to-immich): server-wide row counts for the admin's switch check
  'src/gallery/repositories/switch-to-immich.repository.ts::SwitchToImmichRepository.countGalleryData (asset, asset_image_adjust, asset_private, asset_video_trim, shared_space)':
    REASON.notAPhotoFact,
  //   SwitchToImmichService: server-wide count of S3 paths, to refuse the switch while files are on S3
  'src/gallery/repositories/switch-to-immich.repository.ts::SwitchToImmichRepository.countS3Files (asset, asset_file, person)':
    REASON.notAPhotoFact,

  // src/gallery/repositories/video-face.repository.ts
  //   video-face-detector applyTracks, run from the AssetDetectFaces job (handleDetectFaces)
  'src/gallery/repositories/video-face.repository.ts::VideoFaceRepository.apply (asset_face)': REASON.processing,
  //   video-face-detector mayRecognize, in the face detection job
  'src/gallery/repositories/video-face.repository.ts::VideoFaceRepository.getBestSightingScore (asset_face_video_frame)':
    REASON.processing,
  //   video-face-detector detect, in the face detection job
  'src/gallery/repositories/video-face.repository.ts::VideoFaceRepository.getForDetect (asset, asset_face, asset_face_video_frame, asset_video_trim, face_search)':
    REASON.processing,
  //   path of one face's best frame; every caller picks the face first under the check:
  //   VideoFaceService.getFaceThumbnail / GalleryPeopleService.getFaceThumbnail (requireAccess on the face's asset),
  //   SharedSpaceService person thumbnails (privateAssetHidden → spacePersonFaceThumbnail with privateViewer),
  //   person-viewer-reads thumbnail (getRepresentativeFaces with privateViewer), face-repair admin (isPrivateForOthers)
  'src/gallery/repositories/video-face.repository.ts::VideoFaceRepository.getFramePath (asset_face_video_frame)':
    REASON.fragment,
  //   GalleryBaseService.getGalleryThumbnailFolderPaths <- IntegrityService.handleUntrackedFiles (@OnJob
  //   IntegrityUntrackedFiles)
  'src/gallery/repositories/video-face.repository.ts::VideoFaceRepository.getPathsByPaths (asset_face_video_frame)':
    REASON.processing,
  //   person ids whose cover is one of the given faces, to queue PersonGenerateThumbnail: video detectors (jobs) and
  //   VideoFaceService.refreshThumbnails/queuePersonThumbnails after split/move/merge/sighting changes on faces
  //   checked with requireAccess FaceDelete; returns no photo
  'src/gallery/repositories/video-face.repository.ts::VideoFaceRepository.getPeopleRepresentedBy (person)':
    REASON.write,
  //   backend-media-server getPersonThumbnailSource <- MediaService.handleGeneratePersonThumbnail (@OnJob
  //   PersonGenerateThumbnail); covers are swapped for stand-ins at read time
  'src/gallery/repositories/video-face.repository.ts::VideoFaceRepository.getRepresentativeFramePath (asset_face_video_frame, person)':
    REASON.processing,
  //   VideoFaceService.getFaceFrame/getSightings/getSightingThumbnail after getReadableFace (requireAccess on
  //   face.assetId, narrowed by withPrivateNarrowing); removeSighting/restoreSighting after requireAccess FaceDelete
  //   (face ids, narrowed)
  'src/gallery/repositories/video-face.repository.ts::VideoFaceRepository.getSightings (asset, asset_face, asset_face_video_frame, asset_video_trim, pet_search)':
    REASON.checkedIds,
  //   video-face-detector mayStartPerson, in the face detection/recognition jobs
  'src/gallery/repositories/video-face.repository.ts::VideoFaceRepository.isVideoFace (asset, asset_face)':
    REASON.processing,
  //   VideoFaceService.moveSighting / mergeFaces after requireAccess FaceDelete on the face ids (narrowed for private
  //   faces)
  'src/gallery/repositories/video-face.repository.ts::VideoFaceRepository.moveSightings (asset_face, person)':
    REASON.write,
  //   video-face-detector queueMissing (a queue-all job)
  'src/gallery/repositories/video-face.repository.ts::VideoFaceRepository.streamUnsampled (asset, asset_face, asset_face_video_frame, asset_job_status, asset_job_status_gallery)':
    REASON.processing,
  //   inner helper of setSightings (detector job), splitSighting and moveSightings (user actions after requireAccess
  //   FaceDelete)
  'src/gallery/repositories/video-face.repository.ts::writeSightings (asset_face, asset_face_video_frame)':
    REASON.write,

  // src/gallery/repositories/video-trim.repository.ts
  //   GalleryAssetService.removeTrim after requireAccess(AssetEditDelete, [id]) (gallery-asset.service.ts:174-177)
  'src/gallery/repositories/video-trim.repository.ts::VideoTrimRepository.delete (asset_video_trim)': REASON.write,
  //   VideoTrimService thumbnail/trim job (video-trim.service.ts:38)
  'src/gallery/repositories/video-trim.repository.ts::VideoTrimRepository.get (asset_video_trim)': REASON.processing,
  //   GalleryAssetService.getTrim / setTrim after requireAccess(AssetRead / AssetEditCreate, [id]) (gallery-
  //   asset.service.ts:96-109)
  'src/gallery/repositories/video-trim.repository.ts::VideoTrimRepository.getForTrim (asset, asset_video_trim)':
    REASON.checkedIds,
  //   VideoTrimService encode job (video-trim.service.ts:167)
  'src/gallery/repositories/video-trim.repository.ts::VideoTrimRepository.setDuration (asset, asset_video_trim)':
    REASON.processing,

  // src/gallery/utils/album-stack-collapse.ts
  //   used inside AssetRepository.getTimeBucket's stacked lateral, which already has
  //   .where(notPrivateWhere(options.privateViewer, 'stacked.id', 'stacked.ownerId')), and by withAlbumStackCollapse
  //   over withTimeBucketAssetFilters (notPrivateWhere)
  'src/gallery/utils/album-stack-collapse.ts::albumStackBadge (stack)': REASON.fragment,

  // src/gallery/utils/asset-owner-tags.ts
  //   subquery used only by TagRepository.replaceAssetTags, in MetadataService (metadata extraction job) and
  //   DuplicateService.resolve (the kept photo takes its duplicates' tags): the owner's tag ids on that asset, written
  //   back, never returned
  'src/gallery/utils/asset-owner-tags.ts::assetOwnerTagIds (asset)': REASON.processing,

  // src/gallery/utils/asset-private.ts
  //   the private check itself: the asset_private rows notPrivateFor / isPrivate test (asset-private.ts:72-103)
  'src/gallery/utils/asset-private.ts::privateRows (asset_private)': REASON.privateMode,

  // src/gallery/utils/database.ts
  //   an EXISTS predicate over tag_asset for the outer asset row; composed into search/timeline queries that apply the
  //   check on asset
  'src/gallery/utils/database.ts::hasAnyTagOrChild (tag_asset)': REASON.fragment,
  //   a WHERE predicate on asset_face (pet embedding or pet person); composed into the caller query, which applies or
  //   is classified for the check
  'src/gallery/utils/database.ts::petFacePredicate (person, pet_search)': REASON.fragment,

  // src/gallery/utils/identity-favorite.ts
  //   favourite flag helper of the person reads, which apply the check
  'src/gallery/utils/identity-favorite.ts::identityFavorite (person)': REASON.fragment,
  //   identity merge and person sidecar import write (identity-favorite.ts:64, person-sidecar.ts:104)
  'src/gallery/utils/identity-favorite.ts::reconcileIdentityFavorites (person)': REASON.processing,

  // src/gallery/utils/memory-access.ts
  //   used only by memoryNotOnlyPrivate, which wraps each use in notPrivateFor(eb, privateViewer)
  'src/gallery/utils/memory-access.ts::memoryAssets (asset, memory_asset)': REASON.fragment,

  // src/gallery/utils/person-group-split.ts
  //   the split and rejoin statements, run by the SplitSharedPersonGroups migration and the switch back to Immich;
  //   nothing returned to a user
  'src/gallery/utils/person-group-split.ts::<module> (asset, asset_face, person, person_group_split_person)':
    REASON.processing,

  // src/gallery/utils/person-private.ts
  //   private mode's own: the faces getSpacePersonViewerFields and the stand-in count and choose (person-
  //   private.ts:78-103)
  'src/gallery/utils/person-private.ts::spacePersonFaces (asset, asset_face, shared_space_person_face)':
    REASON.privateMode,

  // src/gallery/utils/person-sidecar.ts
  //   list rule (is a pet listed) used by PersonRepository.getAllForUser and getNumberOfPeople, both of which apply
  //   notPrivateSql(privateViewer)
  'src/gallery/utils/person-sidecar.ts::personIsListed (asset_face, face_search, pet_search)': REASON.fragment,
  //   writes person_identity for a person id: ensurePersonIdentity, mergePersonProfile, updatePersonIdentity,
  //   detachScopedProfileIn — all person-level writes on checked person ids or jobs
  'src/gallery/utils/person-sidecar.ts::setPersonIdentity (person)': REASON.write,

  // src/gallery/utils/person-type.ts
  //   updatePersonWithType <- person update after requireAccess PersonUpdate: changes person/pet type, person-level
  'src/gallery/utils/person-type.ts::updatePersonType (face_identity, person, shared_space_person)': REASON.write,

  // src/gallery/utils/private-sync.ts
  //   sync delete arm that starts from asset_private itself to send deletes for photos just marked private (floors on
  //   the path and session, design "Marking deletes it from their phones")
  'src/gallery/utils/private-sync.ts::albumPrivateDeleteArm (album_asset, asset_private)': REASON.privateMode,
  'src/gallery/utils/private-sync.ts::partnerPrivateDeleteArm (album_asset, asset, asset_private)': REASON.privateMode,

  // src/gallery/utils/projected-duration.ts
  //   a column (the trim's duration) of the outer asset row, selected after asset.* by queries that apply the check on
  //   that row
  'src/gallery/utils/projected-duration.ts::projectedDuration (asset_video_trim)': REASON.fragment,

  // src/gallery/utils/shared-favorites.ts
  //   the Favorites filter's EXISTS on a member's shared heart (favoriteFilterFor), composed into reads that apply the
  //   check; it only removes rows
  'src/gallery/utils/shared-favorites.ts::sharedFavoriteExistsFor (asset_favorite)': REASON.fragment,

  // src/gallery/utils/space-person-cover.ts
  //   the cover repair (#1684): repairInvalidRepresentativeFaces (@OnJob, a merge) and the recounts every removal ends
  //   with pick and store an automatic cover, private photos like any other; a viewer who may not see the stored cover
  //   gets a stand-in at read time (person-private.ts)
  'src/gallery/utils/space-person-cover.ts::<module> (face_identity_face, face_person_verdict, shared_space_person, shared_space_person_face)':
    REASON.processing,
  'src/gallery/utils/space-person-cover.ts::getWrongSpacePersonCovers (face_search, shared_space_person, shared_space_person_face)':
    REASON.processing,
  'src/gallery/utils/space-person-cover.ts::repairSpacePersonCovers (shared_space_person)': REASON.processing,
  'src/gallery/utils/space-person-cover.ts::spaceFaces (asset, asset_face)': REASON.processing,

  // src/gallery/utils/space-person-succession.ts
  //   recognition carrying a Space person over to the person it regrouped the same faces into (#1683):
  //   FaceIdentityRepository.carryOverRegroupedPerson <- the recognition and Space face-match jobs; it moves names and
  //   settings between Space people and returns no photo
  'src/gallery/utils/space-person-succession.ts::foldIntoRegroupedPeople (shared_space_person, shared_space_person_face)':
    REASON.processing,
  'src/gallery/utils/space-person-succession.ts::isRegroupedPerson (asset_face, face_identity, face_identity_face, person, shared_space_person, shared_space_person_face, shared_space_person_face_audit)':
    REASON.processing,

  // src/gallery/utils/stack-stand-in.ts
  //   private mode's own: the stack members stackShownBy and standInId choose among (stack-stand-in.ts:38-63)
  'src/gallery/utils/stack-stand-in.ts::liveMembers (asset)': REASON.privateMode,
  //   StackRepository.search filter for primaryAssetId (stack.repository.ts:99); the search applies stackShownBy
  'src/gallery/utils/stack-stand-in.ts::stackHoldingAsset (asset)': REASON.fragment,

  // src/gallery/utils/video-face-search.ts
  //   fragment of SearchRepository.searchFaces, called only from jobs: handleRecognizeFaces (@OnJob
  //   FacialRecognition), PersonSuggestionScan / SpacePersonSuggestionScan, face-repair runRepair, shared-space
  //   reconciliation
  'src/gallery/utils/video-face-search.ts::notOtherFaceOfSameVideo (asset_face)': REASON.processing,
  //   used only by notOtherFaceOfSameVideo, the recognition-job face search
  'src/gallery/utils/video-face-search.ts::personsSeenWith (asset_face, asset_face_video_frame)': REASON.processing,

  // src/gallery/utils/viewer-albums.ts
  //   album membership predicate composed by reads that each apply the check
  'src/gallery/utils/viewer-albums.ts::inViewerAlbum (album_asset)': REASON.fragment,

  // src/repositories/access.repository.ts
  //   grants activity ids by album ownership; activity rows and their asset links are read by
  //   ActivityRepository.search with the private check
  'src/repositories/access.repository.ts::ActivityAccess.checkAlbumOwnerAccess (activity, album)': REASON.notAPhotoFact,
  //   grants album ids where the user may comment; an asset id on the new activity is checked separately by
  //   requireAssetNotPrivateFor(access, auth, dto.assetId) in ActivityService.create
  'src/repositories/access.repository.ts::ActivityAccess.checkCreateAccess (album)': REASON.notAPhotoFact,
  //   grants the user's own activity ids; says nothing about a photo
  'src/repositories/access.repository.ts::ActivityAccess.checkOwnerAccess (activity)': REASON.notAPhotoFact,
  //   grants album ids the user owns; album contents are narrowed where read (time-bucket filter notPrivateWhere,
  //   withAlbumCovers)
  'src/repositories/access.repository.ts::AlbumAccess.checkOwnerAccess (album)': REASON.notAPhotoFact,
  //   grants album ids shared with the user; album contents are narrowed where read
  'src/repositories/access.repository.ts::AlbumAccess.checkSharedAlbumAccess (album)': REASON.notAPhotoFact,
  //   a checkAccess grant query: checkAccess (utils/access.ts:130) runs every decision through withPrivateNarrowing
  //   (gallery/utils/access-private.ts), which removes getDeniedIds(privateViewer(auth), 'asset', ids) from what this
  //   grants
  'src/repositories/access.repository.ts::AssetAccess.checkAlbumAccess (album, album_asset, asset)': REASON.checkedIds,
  'src/repositories/access.repository.ts::AssetAccess.checkOwnerAccess (asset)': REASON.checkedIds,
  'src/repositories/access.repository.ts::AssetAccess.checkPartnerAccess (asset)': REASON.checkedIds,
  //   a checkAccess grant query: checkAccess (utils/access.ts:130) runs every decision through withPrivateNarrowing
  //   (gallery/utils/access-private.ts), which removes getDeniedIds(privateViewer(auth), 'assetFile', ids) from what
  //   this grants
  'src/repositories/access.repository.ts::AssetFileAccess.checkOwnerAccess (asset, asset_file)': REASON.checkedIds,
  //   grants duplicate group ids to the owner of their photos; the group's photos are narrowed where read
  //   (DuplicateService getAll/delete/deleteAll pass privateViewerArgs(auth))
  'src/repositories/access.repository.ts::DuplicateAccess.checkOwnerAccess (asset)': REASON.notAPhotoFact,
  //   grants person ids; a person's photos and covers are narrowed where read (person-private.ts stand-ins,
  //   privateViewerOptionArgs)
  'src/repositories/access.repository.ts::PersonAccess.checkAccess (person)': REASON.notAPhotoFact,
  //   a checkAccess grant query: checkAccess (utils/access.ts:130) runs every decision through withPrivateNarrowing
  //   (gallery/utils/access-private.ts), which removes getDeniedIds(privateViewer(auth), 'face', ids) from what this
  //   grants for face.*, PersonCreate and PersonReassign
  'src/repositories/access.repository.ts::PersonAccess.checkFaceOwnerAccess (asset, asset_face)': REASON.checkedIds,
  //   grants stack ids to their owner; stack reads use stand-ins and privateViewerArgs (StackService)
  'src/repositories/access.repository.ts::StackAccess.checkOwnerAccess (stack)': REASON.notAPhotoFact,

  // src/repositories/activity.repository.ts
  //   ActivityService.delete after requireAccess ActivityDelete (own activity, or album owner); the service uses only
  //   deleted.albumId to notify members, nothing about the photo is returned
  'src/repositories/activity.repository.ts::ActivityRepository.delete (activity)': REASON.write,

  // src/repositories/album.repository.ts
  //   inserts album_asset rows for ids checked by addAssets (checkAccess with AlbumAssetCreate etc., private-aware) or
  //   by addToSharedLink after upload; returns nothing
  'src/repositories/album.repository.ts::AlbumRepository.addAssetIds (album_space_asset)': REASON.write,
  //   AlbumService.addAssetsToAlbums / DuplicateService.resolveGroup: inserts rows for ids checkAccess allowed; the
  //   result is built with withoutPrivateHidden
  'src/repositories/album.repository.ts::AlbumRepository.addAssetIdsToAlbums (album_space_asset)': REASON.write,
  //   private builder of getAll/getAllIds; album rows only. AlbumService.getAll/getStatistics-style callers wrap
  //   covers with withAlbumCovers and counts with albumListMetadataScope(auth); user-admin and map callers use ids
  //   only
  'src/repositories/album.repository.ts::AlbumRepository.buildAlbumBaseQuery (album)': REASON.fragment,
  //   AssetService.copy: after requireAccess on source and target ids (AssetCopy, private-aware); copies album
  //   membership, returns nothing
  'src/repositories/album.repository.ts::AlbumRepository.copyAlbums (album_asset)': REASON.write,
  //   AlbumService.create: albumAssets are checked with checkAccess (AssetShare) before; response via mapWithMetadata
  //   / withAlbumCovers
  'src/repositories/album.repository.ts::AlbumRepository.create (album)': REASON.write,
  //   AlbumService.delete after requireAccess AlbumDelete; album-level
  'src/repositories/album.repository.ts::AlbumRepository.delete (album)': REASON.write,
  //   UserService.handleUserDelete (@OnJob UserDelete)
  'src/repositories/album.repository.ts::AlbumRepository.deleteAll (album)': REASON.processing,
  //   asset.util addAssets/removeAssets and AlbumService.addAssetsToAlbums wrap its result in
  //   withoutPrivateHidden(access, auth, ...) so a private id reads as absent
  'src/repositories/album.repository.ts::AlbumRepository.getAssetIds (album_asset)': REASON.checkedIds,
  //   AlbumService.getAll(assetId) through albumsByAssetIdFor: returns [] first when privateAssetHidden(access, auth,
  //   assetId) (getDeniedIds with privateViewer(auth))
  'src/repositories/album.repository.ts::AlbumRepository.getByAssetId (album)': REASON.checkedIds,
  //   DuplicateService.resolveGroup: after requireAccess on the group's asset ids (Duplicate/AssetUpdate, private-
  //   aware); album ids for the ids being merged
  'src/repositories/album.repository.ts::AlbumRepository.getByAssetIds (album, album_asset)': REASON.checkedIds,
  //   album row with users and shared link: AlbumService.findOrFail (get/update/addAssets, after requireAccess Album*;
  //   covers through getAlbumResponseOverlay/withAlbumCovers), notification jobs (cover via albumCoverForEveryone),
  //   linkAlbum/unlinkAlbum (album name only), addToSharedLink (user ids only)
  'src/repositories/album.repository.ts::AlbumRepository.getById (album)': REASON.fragment,
  //   user ids of an album's members (album/shared-link/duplicate/activity services)
  'src/repositories/album.repository.ts::AlbumRepository.getUserIds (album)': REASON.notAPhotoFact,
  //   asset.util removeAssets (ids checked by checkAccess AlbumAssetDelete) and
  //   RuleMemoryService.reconcileMemoryOverlap (job); returns nothing
  'src/repositories/album.repository.ts::AlbumRepository.removeAssetIds (album_asset)': REASON.write,
  //   AssetVisibilityTransitionService (asset moved to Locked/Hidden, ids already checked by the visibility update)
  //   and MetadataService.linkLivePhotos (job)
  'src/repositories/album.repository.ts::AlbumRepository.removeAssetsFromAll (album_asset, album_space_asset)':
    REASON.write,
  //   UserAdminService.restore (admin): restores a user's own albums; album-level
  'src/repositories/album.repository.ts::AlbumRepository.restoreAll (album)': REASON.write,
  //   UserAdminService.delete (admin): soft-deletes a user's own albums; album-level
  'src/repositories/album.repository.ts::AlbumRepository.softDeleteAll (album)': REASON.write,
  //   AlbumService.update (the thumbnail id is checked with getAlbumAssetIdsForViewer and withoutPrivateHidden),
  //   addAssets/addAssetsToAlbums (cover set to an id checkAccess allowed); returns the album through
  //   mapWithMetadata/withAlbumCovers
  'src/repositories/album.repository.ts::AlbumRepository.update (album)': REASON.write,
  //   builder of updateThumbnails: the stored automatic cover may be a private photo; every cover read swaps it for a
  //   stand-in (withAlbumCovers / getAlbumResponseOverlay / albumCoverForEveryone)
  'src/repositories/album.repository.ts::AlbumRepository.updateThumbnailBuilder (album_asset, asset)':
    REASON.privateMode,
  //   AlbumService.getAll/get/removeAssets refresh the stored automatic cover; stored covers are kept and others get
  //   stand-ins at read time (withAlbumCovers)
  'src/repositories/album.repository.ts::AlbumRepository.updateThumbnails (album)': REASON.privateMode,
  //   inner arrow of getByAssetId; its caller albumsByAssetIdFor applies privateAssetHidden first
  'src/repositories/album.repository.ts::isSpaceShareable (asset)': REASON.fragment,

  // src/repositories/app-metrics.repository.ts
  //   telemetry snapshot for AppMetricsService (Prometheus): counts and bytes per type and per owner, no photo ids;
  //   the admin's per-user counts include private photos by design (UserAdminService.getStatistics passes PROCESSING)
  'src/repositories/app-metrics.repository.ts::AppMetricsRepository.getAssetMetrics (asset, asset_exif, smart_search)':
    REASON.notAPhotoFact,
  'src/repositories/app-metrics.repository.ts::AppMetricsRepository.getPersonMetrics (asset, asset_face)':
    REASON.notAPhotoFact,

  // src/repositories/asset-edit.repository.ts
  //   AssetService.getAssetEdits after requireAccess(AssetRead, [id]) (asset.service.ts:711-713)
  'src/repositories/asset-edit.repository.ts::AssetEditRepository.getAll (asset_edit)': REASON.checkedIds,
  //   JobService edit/trim done (job.service.ts:150); the push goes through sendAssetEditReady, which uses
  //   clientSendAsset and checkAccess for the initiator (asset-edit-ready.ts:37-50)
  'src/repositories/asset-edit.repository.ts::AssetEditRepository.getWithSyncInfo (asset_edit)': REASON.processing,
  //   AssetService.editAsset / removeAssetEdits after the edit access check (asset.service.ts:776, 801)
  'src/repositories/asset-edit.repository.ts::AssetEditRepository.replaceAll (asset_edit)': REASON.write,

  // src/repositories/asset-favorite.repository.ts
  //   afterDuplicateGroupResolve on checked ids (duplicate-resolve.ts:92)
  'src/repositories/asset-favorite.repository.ts::AssetFavoriteRepository.mergeOnto (asset_favorite)': REASON.write,
  //   the caller own favourite rows after requireAccess(AssetRead, dto.ids) (gallery-asset.service.ts:50-54)
  'src/repositories/asset-favorite.repository.ts::AssetFavoriteRepository.removeAll (asset_favorite)': REASON.write,

  // src/repositories/asset-file.repository.ts
  //   AssetFileService.delete after requireAccess AssetFileDelete (narrowed by withPrivateNarrowing for assetFile ids)
  'src/repositories/asset-file.repository.ts::AssetFileRepository.delete (asset_file)': REASON.write,
  //   AssetFileService.get/download/delete after requireAccess AssetFileRead/Download/Delete (withPrivateNarrowing,
  //   'assetFile')
  'src/repositories/asset-file.repository.ts::AssetFileRepository.get (asset_file)': REASON.checkedIds,
  //   AssetFileService.search after requireAccess AssetRead on dto.assetId (withPrivateNarrowing, 'asset')
  'src/repositories/asset-file.repository.ts::AssetFileRepository.search (asset_file)': REASON.checkedIds,

  // src/repositories/asset-job.repository.ts
  //   private builder used only by streamForEncodeClip (@OnJob SmartSearchQueueAll) and streamForDetectFacesJob
  //   (@OnJob AssetDetectFacesQueueAll)
  'src/repositories/asset-job.repository.ts::AssetJobRepository.assetsWithPreviews (asset, asset_file, asset_job_status)':
    REASON.processing,
  //   NotificationService.getAlbumThumbnailAttachment: the id comes from albumCoverForEveryone (isPrivateForOthers,
  //   else a cover stand-in via getCoverStandIns(..., undefined)), so an email never carries a private cover
  'src/repositories/asset-job.repository.ts::AssetJobRepository.getAlbumThumbnailFiles (asset_file)': REASON.checkedIds,
  //   AssetService.handleAssetDeletion (@OnJob AssetDelete)
  'src/repositories/asset-job.repository.ts::AssetJobRepository.getForAssetDeletion (asset, stack)': REASON.processing,
  //   AssetUploadService.removeStaleUpload (@OnJob AssetUploadCleanup)
  'src/repositories/asset-job.repository.ts::AssetJobRepository.getForAssetUploadCleanupJob (asset_upload)':
    REASON.processing,
  //   SmartInfoService.handleEncodeClip (@OnJob SmartSearch)
  'src/repositories/asset-job.repository.ts::AssetJobRepository.getForClipEncoding (asset)': REASON.processing,
  //   PersonService.handleDetectFaces (@OnJob AssetDetectFaces)
  'src/repositories/asset-job.repository.ts::AssetJobRepository.getForDetectFacesJob (asset, asset_face, asset_file)':
    REASON.processing,
  //   MediaService.handleGenerateThumbnails / handleAssetEditThumbnailGeneration and
  //   VideoTrimService.handleVideoTrimGenerate (all @OnJob)
  'src/repositories/asset-job.repository.ts::AssetJobRepository.getForGenerateThumbnailJob (asset, asset_file)':
    REASON.processing,
  //   MetadataService.handleMetadataExtraction (@OnJob AssetExtractMetadata)
  'src/repositories/asset-job.repository.ts::AssetJobRepository.getForMetadataExtraction (asset)': REASON.processing,
  //   MediaService.handleAssetMigration (@OnJob AssetFileMigration)
  'src/repositories/asset-job.repository.ts::AssetJobRepository.getForMigrationJob (asset)': REASON.processing,
  //   OcrService.handleOcr (@OnJob Ocr); AssetService.getOcr calls assetRepository.getForOcr, a different method
  'src/repositories/asset-job.repository.ts::AssetJobRepository.getForOcr (asset)': REASON.processing,
  //   DuplicateService.handleSearchDuplicates (@OnJob AssetDetectDuplicates)
  'src/repositories/asset-job.repository.ts::AssetJobRepository.getForSearchDuplicatesJob (asset, smart_search)':
    REASON.processing,
  //   MetadataService.handleSidecarCheck (@OnJob SidecarCheck)
  'src/repositories/asset-job.repository.ts::AssetJobRepository.getForSidecarCheckJob (asset)': REASON.processing,
  //   MetadataService.handleSidecarWrite (@OnJob SidecarWrite)
  'src/repositories/asset-job.repository.ts::AssetJobRepository.getForSidecarWriteJob (asset)': REASON.processing,
  //   MediaService.handleVideoConversion (@OnJob AssetEncodeVideo) and DataSaverVideoService.handleDataSaverVideo
  //   (@OnJob AssetEncodeDataSaverVideo)
  'src/repositories/asset-job.repository.ts::AssetJobRepository.getForVideoConversion (asset, asset_audio, asset_exif)':
    REASON.processing,
  //   MetadataService.handleSidecarWrite (@OnJob SidecarWrite)
  'src/repositories/asset-job.repository.ts::AssetJobRepository.getLockedPropertiesForMetadataExtraction (asset_exif)':
    REASON.processing,
  //   private builder used only by getForStorageTemplateJob / streamForStorageTemplateJob
  //   (StorageTemplateService.handleMigrationSingle / handleMigration, @OnJob)
  'src/repositories/asset-job.repository.ts::AssetJobRepository.storageTemplateAssetQuery (asset, asset_exif)':
    REASON.processing,
  //   AssetUploadService.removeStaleUploads (@OnJob AssetUploadCleanupQueueAll)
  'src/repositories/asset-job.repository.ts::AssetJobRepository.streamForAssetUploadCleanupJob (asset_upload)':
    REASON.processing,
  //   AssetService.handleAssetDeletionCheck (@OnJob AssetDeleteCheck)
  'src/repositories/asset-job.repository.ts::AssetJobRepository.streamForDeletedJob (asset)': REASON.processing,
  //   SmartInfoService.handleQueueEncodeClip (@OnJob SmartSearchQueueAll)
  'src/repositories/asset-job.repository.ts::AssetJobRepository.streamForEncodeClip (smart_search)': REASON.processing,
  //   MetadataService.handleQueueMetadataExtraction (@OnJob AssetExtractMetadataQueueAll)
  'src/repositories/asset-job.repository.ts::AssetJobRepository.streamForMetadataExtraction (asset, asset_job_status)':
    REASON.processing,
  //   MediaService.handleQueueMigration (@OnJob FileMigrationQueueAll)
  'src/repositories/asset-job.repository.ts::AssetJobRepository.streamForMigrationJob (asset)': REASON.processing,
  //   OcrService.handleQueueOcr (@OnJob OcrQueueAll)
  'src/repositories/asset-job.repository.ts::AssetJobRepository.streamForOcrJob (asset, asset_job_status)':
    REASON.processing,
  //   DuplicateService.handleQueueSearchDuplicates (@OnJob AssetDetectDuplicatesQueueAll)
  'src/repositories/asset-job.repository.ts::AssetJobRepository.streamForSearchDuplicates (asset, asset_job_status, smart_search)':
    REASON.processing,
  //   MetadataService.handleQueueSidecar (@OnJob SidecarQueueAll)
  'src/repositories/asset-job.repository.ts::AssetJobRepository.streamForSidecar (asset, asset_file)':
    REASON.processing,
  //   MediaService.handleQueueGenerateThumbnails (@OnJob AssetGenerateThumbnailsQueueAll)
  'src/repositories/asset-job.repository.ts::AssetJobRepository.streamForThumbnailJob (asset, asset_job_status)':
    REASON.processing,
  //   MediaService.handleQueueVideoConversion (@OnJob AssetEncodeVideoQueueAll)
  'src/repositories/asset-job.repository.ts::AssetJobRepository.streamForVideoConversion (asset, asset_file)':
    REASON.processing,

  // src/repositories/asset-upload.repository.ts
  //   resumable upload completion (asset-upload.service.ts:354) of the caller own new upload
  'src/repositories/asset-upload.repository.ts::AssetUploadRepository.complete (asset, asset_upload)':
    REASON.processing,
  //   upload cleanup (asset-upload.service.ts:386)
  'src/repositories/asset-upload.repository.ts::AssetUploadRepository.delete (asset_upload)': REASON.processing,
  //   the caller own in-progress upload by id (asset-upload.service.ts:390); upload status answers the same for Locked
  //   Folder photos
  'src/repositories/asset-upload.repository.ts::AssetUploadRepository.get (asset, asset_upload)': REASON.likeLocked,
  //   upload duplicate check on the caller own photos (asset-upload.service.ts:311, 332); Locked Folder photos answer
  //   the same
  'src/repositories/asset-upload.repository.ts::AssetUploadRepository.getByChecksum (asset_upload)': REASON.likeLocked,
  //   upload cleanup (asset-upload.service.ts:381)
  'src/repositories/asset-upload.repository.ts::AssetUploadRepository.getSidecarPath (asset_upload)': REASON.processing,
  //   upload sidecar write (asset-upload.service.ts:235)
  'src/repositories/asset-upload.repository.ts::AssetUploadRepository.update (asset_upload)': REASON.processing,

  // src/repositories/asset.repository.ts
  //   getByChecksums ← AssetMediaService.bulkUploadCheck (asset-media.service.ts:317): the caller's own photos by
  //   checksum, the DUPLICATE answer for upload; no visibility filter, so Locked Folder photos answer the same (design
  //   table: upload duplicate checks)
  'src/repositories/asset.repository.ts::AssetRepository._getByChecksumsWithTombstones (asset, asset_duplicate_checksum)':
    REASON.likeLocked,
  //   getForOriginal/getForOriginals ← AssetMediaService.downloadOriginal and DownloadService.downloadArchive, both
  //   after requireAccess(AssetDownload) on those ids
  'src/repositories/asset.repository.ts::AssetRepository.buildGetForOriginal (asset, asset_file)': REASON.checkedIds,
  //   no caller in src (checked with grep): AssetService.deleteAll calls updateAll, user deletion goes through the
  //   asset delete jobs
  'src/repositories/asset.repository.ts::AssetRepository.deleteAll (asset)': REASON.unused,
  //   AssetService.deleteBulkMetadata after requireAssetEditAccess on every assetId (asset.service.ts ~624)
  'src/repositories/asset.repository.ts::AssetRepository.deleteBulkMetadata (asset_metadata)': REASON.write,
  //   MetadataService sidecar job (metadata.service.ts:504)
  'src/repositories/asset.repository.ts::AssetRepository.deleteFile (asset_file)': REASON.processing,
  //   file cleanup: MediaService (media.service.ts:661, 888), IntegrityService (integrity.service.ts:199, 733, and
  //   the admin's report delete), VideoTrimService (video-trim.service.ts:62)
  'src/repositories/asset.repository.ts::AssetRepository.deleteFiles (asset_file)': REASON.processing,
  //   AssetService.deleteMetadataByKey after requireAssetEditAccess([id]) (asset.service.ts:618)
  'src/repositories/asset.repository.ts::AssetRepository.deleteMetadataByKey (asset_metadata)': REASON.write,
  //   private retry inside upsertJobStatus/upsertFiles (asset.repository.ts:473, 1282), job writes after a stale-FK
  //   error
  'src/repositories/asset.repository.ts::AssetRepository.filterRowsForExistingAssets (asset)': REASON.processing,
  //   MetadataService live-photo linking job (metadata.service.ts:213), owner-scoped, stored not returned
  'src/repositories/asset.repository.ts::AssetRepository.findLivePhotoMatch (asset, asset_exif)': REASON.processing,
  //   MetadataService motion-photo extraction job (metadata.service.ts:764, 795)
  'src/repositories/asset.repository.ts::AssetRepository.getByChecksum (asset)': REASON.processing,
  //   MemoryService.createOnThisDayMemories job (memory.service.ts:83) stores memories; the memory reads apply the
  //   check
  'src/repositories/asset.repository.ts::AssetRepository.getByDayOfYear (asset, asset_file, asset_job_status)':
    REASON.processing,
  //   callers: asset-update-hooks.ts:84 (prior visibilities of ids the update checked), AssetService update push
  //   (asset.service.ts:296, ids checked, sent through clientSendAssets which applies the check),
  //   GalleryStackService.onAssetsTrash (event, processing), PrivateModeService.releaseBatch (private mode's own
  //   release)
  'src/repositories/asset.repository.ts::AssetRepository.getByIds (asset)': REASON.checkedIds,
  //   explore (search.service.ts:128,140) on ids from getAssetIdByCity/getRecentlyCreatedAssetIds, both with
  //   privateViewerArgs; job.service.ts:188 and notification.service.ts:224 push to the owner through clientSendAsset
  //   (private-outbound.ts), which applies the check
  'src/repositories/asset.repository.ts::AssetRepository.getByIdsWithAllRelationsButStacks (asset)': REASON.checkedIds,
  //   LibraryService scan job (library.service.ts:659)
  'src/repositories/asset.repository.ts::AssetRepository.getByLibraryIdAndOriginalPath (asset)': REASON.processing,
  //   user-methods.ts:17 for GET /users/me/heatmap and the admin's per-user heatmap: counts the user's Locked Folder
  //   photos, so private too (design: "the calendar heatmap counts them"; owner decision 2026-12-27)
  'src/repositories/asset.repository.ts::AssetRepository.getCalendarHeatmap (asset)': REASON.likeLocked,
  //   CliService and StorageService path checks (cli.service.ts:209, storage.service.ts:110)
  'src/repositories/asset.repository.ts::AssetRepository.getFileSamples (asset_file)': REASON.processing,
  //   AssetService.copy after requireAccess(AssetCopy, [sourceId, targetId]) (asset.service.ts:318)
  'src/repositories/asset.repository.ts::AssetRepository.getForCopy (asset)': REASON.checkedIds,
  //   AssetService.editAsset after requireAccess(AssetEditCreate) (asset.service.ts:721); GalleryAssetService adjust
  //   after the same edit access (gallery-asset.service.ts:203)
  'src/repositories/asset.repository.ts::AssetRepository.getForEdit (asset, asset_exif)': REASON.checkedIds,
  //   PersonService.getFacesById after requireAccess(AssetRead, [dto.id]) (person.service.ts:261)
  'src/repositories/asset.repository.ts::AssetRepository.getForFaces (asset, asset_exif)': REASON.checkedIds,
  //   MetadataService tag extraction job (metadata.service.ts:684)
  'src/repositories/asset.repository.ts::AssetRepository.getForMetadataExtractionTags (asset_exif)': REASON.processing,
  //   AssetService.getOcr after requireAccess(AssetRead, [id]) (asset.service.ts:559)
  'src/repositories/asset.repository.ts::AssetRepository.getForOcr (asset, asset_exif)': REASON.checkedIds,
  //   AssetMediaService.viewThumbnail after requireAccess(AssetView) (asset-media.service.ts:268);
  //   BackendMediaServer.getFaceThumbnailSource, whose callers pick the face through reads with the viewer and then
  //   requireAccess / privateAssetHidden (gallery-people.service.ts:186, shared-space.service.ts:2866, 2914, stand-in
  //   2943)
  'src/repositories/asset.repository.ts::AssetRepository.getForThumbnail (asset, asset_file)': REASON.checkedIds,
  //   TagService.updateTags, only for the caller's own assets after the tag access check (tag.service.ts:216), writes
  //   exif tags
  'src/repositories/asset.repository.ts::AssetRepository.getForUpdateTags (asset, tag_asset)': REASON.write,
  //   AssetMediaService.playbackVideo and DataSaverVideoService.playbackDataSaverVideo after requireAccess(AssetView)
  //   (asset-media.service.ts:295, data-saver-video.service.ts:211)
  'src/repositories/asset.repository.ts::AssetRepository.getForVideo (asset, asset_file)': REASON.checkedIds,
  //   private pager of the library scan (asset.repository.ts:1338)
  'src/repositories/asset.repository.ts::AssetRepository.getLibraryScanPage (asset)': REASON.processing,
  //   AssetService delete job: whether the motion part is still used (asset.service.ts:506)
  'src/repositories/asset.repository.ts::AssetRepository.getLivePhotoCount (asset)': REASON.processing,
  //   AssetService.getMetadata after requireAccess(AssetRead, [id])
  'src/repositories/asset.repository.ts::AssetRepository.getMetadata (asset_metadata)': REASON.checkedIds,
  //   AssetService.getMetadataByKey after requireAccess(AssetRead, [id]) (asset.service.ts:607)
  'src/repositories/asset.repository.ts::AssetRepository.getMetadataByKey (asset_metadata)': REASON.checkedIds,
  //   the caller's own photo by checksum for upload dedupe (asset-media.service.ts:59, 220; asset-
  //   upload.service.ts:124; raw-upload.service.ts:48): Locked Folder photos answer the same
  'src/repositories/asset.repository.ts::AssetRepository.getUploadAssetIdByChecksum (asset, asset_duplicate_checksum)':
    REASON.likeLocked,
  //   AssetService delete job (asset.service.ts:485) and upload failure cleanup (asset-media.service.ts:209)
  'src/repositories/asset.repository.ts::AssetRepository.remove (asset)': REASON.processing,
  //   LibraryService scan job (library.service.ts:632, 661)
  'src/repositories/asset.repository.ts::AssetRepository.setOffline (asset)': REASON.processing,
  //   LibraryService scan job (library.service.ts:636)
  'src/repositories/asset.repository.ts::AssetRepository.setOnline (asset)': REASON.processing,
  //   MetadataService sidecar write job (metadata.service.ts:569)
  'src/repositories/asset.repository.ts::AssetRepository.unlockProperties (asset_exif)': REASON.processing,
  //   updates on checked ids: AssetService.updateAll (asset.service.ts:276, 539), DuplicateService resolve,
  //   IntegrityService, CleanupService, ClassificationService job, PrivateModeService release
  'src/repositories/asset.repository.ts::AssetRepository.updateAll (asset)': REASON.write,
  //   AssetService.updateAll (asset.service.ts:260) and DuplicateService resolve (226, 235) on checked ids
  'src/repositories/asset.repository.ts::AssetRepository.updateAllExif (asset_exif)': REASON.write,
  //   LibraryService library delete (library.service.ts:490)
  'src/repositories/asset.repository.ts::AssetRepository.updateByLibraryId (asset)': REASON.processing,
  //   AssetService.updateAll on checked ids (asset.service.ts:271)
  'src/repositories/asset.repository.ts::AssetRepository.updateDateTimeOriginal (asset_exif)': REASON.write,

  // src/repositories/classification.repository.ts
  //   ClassificationService.getEligibleCategories <- handleClassify (@OnJob AssetClassify)
  'src/repositories/classification.repository.ts::ClassificationRepository.getFaceSummary (asset_face, person)':
    REASON.processing,
  //   ClassificationService.reconcileAutoTags <- onConfigInit/onConfigUpdate (microservices events)
  'src/repositories/classification.repository.ts::ClassificationRepository.removeAutoTagAssignments (asset, tag_asset)':
    REASON.processing,
  //   ClassificationService.handleClassifyQueueAll (@OnJob AssetClassifyQueueAll)
  'src/repositories/classification.repository.ts::ClassificationRepository.resetClassifiedAt (asset_job_status_gallery)':
    REASON.processing,
  //   ClassificationService.handleClassify (@OnJob AssetClassify)
  'src/repositories/classification.repository.ts::ClassificationRepository.setClassifiedAt (asset)': REASON.processing,
  //   ClassificationService.handleClassifyQueueAll (@OnJob AssetClassifyQueueAll)
  'src/repositories/classification.repository.ts::ClassificationRepository.streamUnclassifiedAssets (asset, asset_job_status, asset_job_status_gallery, smart_search)':
    REASON.processing,

  // src/repositories/database.repository.ts
  //   storage-location migration from the media-location command, CliService and StorageService start-up; rewrites
  //   paths, returns nothing to a user
  'src/repositories/database.repository.ts::DatabaseRepository.migrateFilePaths (asset, asset_file, person)':
    REASON.processing,

  // src/repositories/duplicate.repository.ts
  //   housekeeping on the caller's own photos before getDuplicates (which passes privateViewerArgs); must count
  //   private photos, or a group of one visible and one private photo would lose its duplicateId; returns nothing
  'src/repositories/duplicate.repository.ts::DuplicateRepository.cleanupSingletonGroups (asset)': REASON.write,
  //   DuplicateService.updateDuplicates inside the duplicate detection job
  'src/repositories/duplicate.repository.ts::DuplicateRepository.merge (asset)': REASON.processing,
  //   DuplicateService.handleSearchDuplicates (@OnJob AssetDetectDuplicates)
  'src/repositories/duplicate.repository.ts::DuplicateRepository.search (asset, smart_search)': REASON.processing,

  // src/repositories/face-identity.repository.ts
  //   resolveDetachRef <- GalleryPeopleService.detachScopedPerson (POST /people/detach): yes/no over all the profile's
  //   faces with no visibility filter, so Locked Folder faces count the same way; space-person links of private photos
  //   stay as with Locked
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.areProfileBackingFacesRepairable (asset_face, person, shared_space_person, shared_space_person_face)':
    REASON.likeLocked,
  //   FaceIdentityMaintenanceService.handleFaceIdentityBackfill (@OnJob FaceIdentityBackfill)
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.backfillPersonalIdentities (asset, asset_face, face_identity_face, person)':
    REASON.processing,
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.backfillSpacePersonIdentities (shared_space_person)':
    REASON.processing,
  //   inside mergeIdentities / mergeIdentitiesAfterProfileResolution / getMergeConflicts: identity-level conflict
  //   count during a merge (SharedSpacePersonDedup / reconciliation jobs, or a person merge the caller was checked
  //   for); returns no photo
  //   recognition carrying a Space person over to the person it regrouped the same faces into (#1683):
  //   FaceIdentityRepository.carryOverRegroupedPerson <- the recognition and Space face-match jobs; it moves names and
  //   settings between Space people and returns no photo
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.carryOverRegroupedPerson (shared_space_person)':
    REASON.processing,
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.countMergeConflicts (person, shared_space_person)':
    REASON.processing,
  //   getCrossOwnerRepairCandidates / detachCrossOwnerCandidate (@OnJob FaceIdentityCrossOwnerRepair) and
  //   hasCrossOwnerRepairWork (bootstrap queue check, @OnJob SharedSpaceIdentityReconciliationSweep)
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.crossOwnerRepairCandidates (face_identity_face, shared_space_person)':
    REASON.processing,
  //   the faces part of crossOwnerRepairCandidates, the same job
  'src/repositories/face-identity.repository.ts::sharedFaces (asset, asset_face, shared_space_person)':
    REASON.processing,
  //   repairSpacePersonIdentityAssignments <- backfillSpacePersonIdentities <-
  //   FaceIdentityMaintenanceService.handleFaceIdentityBackfill (@OnJob FaceIdentityBackfill)
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.deleteOrphanedSpacePersons (shared_space_person, shared_space_person_face)':
    REASON.processing,
  //   FaceIdentityMaintenanceService.handleFaceIdentityBackfill (@OnJob FaceIdentityBackfill)
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.deletePendingSharedSpaceFaceMatchBackfillTargets (shared_space_face_match_backfill_target)':
    REASON.processing,
  //   resetSharedSpacePeople <- PersonService.handleQueueRecognizeFaces (@OnJob FacialRecognitionQueueAll)
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.deleteUnreferencedIdentities (face_identity)':
    REASON.processing,
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.deleteUnreferencedIn (face_identity, person)':
    REASON.processing,
  //   FaceRepairService.unconfirmFaces (admin POST face-repair unconfirm): demotes manual links of face ids the admin
  //   got from the review lists, which leave out private faces (notPrivateWhere(undefined) in face-
  //   repair(-scan).repository); returns nothing; Locked faces take the same path
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.demoteManualFaceLinks (face_identity_face)':
    REASON.write,
  //   detachScopedProfile <- GalleryPeopleService.detachScopedPerson after resolveDetachRef checked the actor owns the
  //   person or repairs the space; a person-level write over all its faces, Locked faces included
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.detachScopedProfileIn (face_identity, face_identity_face, shared_space_person)':
    REASON.write,
  //   repairPersonalIdentityAssignments <- backfillPersonalIdentities <-
  //   FaceIdentityMaintenanceService.handleFaceIdentityBackfill (@OnJob FaceIdentityBackfill)
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.filterFacesResemblingPerson (asset_face, face_search)':
    REASON.processing,
  //   PersonService.getStatistics: only maps a space-person id the member can see to its identity (existence via any
  //   visible face, no visibility filter, so Locked faces count alike); the statistics themselves come from
  //   getAccessiblePersonStatistics with privateViewerOptionArgs(auth)
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.getAccessibleProfileIdentityId (asset_face, shared_space_person, shared_space_person_face)':
    REASON.likeLocked,
  //   FaceIdentityMaintenanceService.handleFaceIdentityBackfill (@OnJob FaceIdentityBackfill) and hasBackfillWork
  //   (AppBootstrap on microservices, queues that job)
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.getBackfillWork (asset, asset_face, face_identity_face, person, shared_space, shared_space_person, shared_space_person_face)':
    REASON.processing,
  //   inside mergeIdentities (SharedSpacePersonDedup job / reconciliation job / space merge on checked person ids):
  //   identity ids only
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.getEmbeddingInconsistentSourceIdentityIds (face_identity_face, face_search)':
    REASON.processing,
  //   SharedSpaceService.createSpacePerson: after requireRole(Editor) and isFaceAssignableInSpace(spaceId, faceId);
  //   returns an identity id inside the create transaction. NOTE: isFaceAssignableInSpace (face-person-
  //   verdict.repository, another part) filters Locked via reviewableAssetVisibility but not private photos — see
  //   report
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.getIdentityIdForFace (face_identity_face)':
    REASON.checkedIds,
  //   FaceAssignmentService.getSettledFaceIds (@OnJob PersonSuggestionScan / SpacePersonSuggestionScan) and
  //   buildVerdictMaps (face-repair admin, whose face sets already leave out private faces); returns face ids that are
  //   filtered against those sets
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.getManualLinkedFaceIds (face_identity_face)':
    REASON.processing,
  //   IdentityMergePropagationService.buildPersonalMergePlan/buildPlanFromOrigins: plans a person merge the caller was
  //   checked for (PersonMerge access / space repair role); profile ids, no photo; Locked faces merge the same way
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.getMergePropagationProfiles (person, shared_space_person)':
    REASON.write,
  //   FaceIdentityMaintenanceService.handleFaceIdentityBackfill (@OnJob FaceIdentityBackfill) and hasBackfillWork
  //   (AppBootstrap)
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.getPendingSharedSpaceFaceMatchBackfillTargets (shared_space_face_match_backfill_target)':
    REASON.processing,
  //   repairPersonalIdentityAssignments <- FaceIdentityMaintenanceService.handleFaceIdentityBackfill (@OnJob
  //   FaceIdentityBackfill)
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.getPersonByIdentity (person)':
    REASON.processing,
  //   FaceAssignmentService.buildVerdictMaps / FaceRepairService.resolveFaces: maps person ids to their verdict tokens
  //   (person:/space-person: ids); nothing about a photo
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.getPersonVerdictTokens (person)':
    REASON.notAPhotoFact,
  //   repairPersonalIdentityAssignments <- FaceIdentityMaintenanceService.handleFaceIdentityBackfill (@OnJob
  //   FaceIdentityBackfill)
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.getPersonalBackfillAssetFaceIdsForIdentity (asset, asset_face, face_identity_face)':
    REASON.processing,
  //   repairRemainingPersonalIdentityFaceLinks <- backfillPersonalIdentities <-
  //   FaceIdentityMaintenanceService.handleFaceIdentityBackfill (@OnJob FaceIdentityBackfill)
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.getPersonalBackfillAssetFaceIdsForMismatch (asset, asset_face, face_identity_face)':
    REASON.processing,
  //   repairPersonalIdentityAssignments <- FaceIdentityMaintenanceService.handleFaceIdentityBackfill (@OnJob
  //   FaceIdentityBackfill)
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.getPersonalBackfillIdentityGroups (asset, asset_face, face_identity_face)':
    REASON.processing,
  //   detachScopedProfileIn <- detachScopedPerson after resolveDetachRef (actor owns / repairs); reads the profile's
  //   identity row
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.getProfileForDetach (face_identity, person, shared_space_person)':
    REASON.write,
  //   detachScopedProfileIn and areProfileBackingFacesRepairable (detachScopedPerson): all faces of the actor's own
  //   person or a repairable space person, no visibility filter, so Locked faces are taken alike; ids are never
  //   returned
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.getScopedProfileFaceIds (asset_face, shared_space_person_face)':
    REASON.likeLocked,
  //   FaceIdentityMaintenanceService.handleFaceIdentityBackfill (@OnJob FaceIdentityBackfill) and getBackfillWork
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.getSharedSpaceFaceMatchBackfillTargets (album, album_asset, album_space_asset, asset, asset_face, face_identity_face, person, shared_space, shared_space_asset, shared_space_person, shared_space_person_face)':
    REASON.processing,
  //   addPendingSharedSpaceFaceMatchBackfillTargetsForAssetFaces <- backfill/repair methods of
  //   FaceIdentityMaintenanceService.handleFaceIdentityBackfill (@OnJob FaceIdentityBackfill)
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.getSharedSpaceFaceMatchTargetsForAssetFaces (album, album_asset, album_space_asset, asset, asset_face, shared_space, shared_space_asset, shared_space_person, shared_space_person_face)':
    REASON.processing,
  //   SharedSpaceService.collapseSameSpaceReconciliationConflicts <- applySharedSpaceIdentityReconciliationClaim <-
  //   reconcileSharedSpaceIdentities (@OnJob SharedSpaceIdentityReconciliation)
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.getSpaceMergeConflictPairs (shared_space_person)':
    REASON.processing,
  //   repairSpacePersonIdentityAssignments <- FaceIdentityMaintenanceService.handleFaceIdentityBackfill (@OnJob
  //   FaceIdentityBackfill)
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.getSpacePersonBackfillAssetFaceIdsForIdentity (asset, asset_face, face_identity_face, shared_space_person_face)':
    REASON.processing,
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.getSpacePersonBackfillIdentityGroups (asset, asset_face, face_identity, face_identity_face, shared_space_person_face)':
    REASON.processing,
  //   repairSpacePersonIdentityAssignments (FaceIdentityMaintenanceService.handleFaceIdentityBackfill (@OnJob
  //   FaceIdentityBackfill)) and SharedSpaceService.findOrCreateCompatibleSpacePersonForIdentity <-
  //   processSpaceFaceMatch (@OnJob SharedSpaceFaceMatch / ...FromBackfill / LibraryFaceSync / AlbumFaceSync /
  //   FaceMatchPage)
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.getSpacePersonByIdentity (shared_space_person)':
    REASON.processing,
  //   the automatic-merge rules, asked by identity reconciliation and Space people dedup (SharedSpaceService, jobs):
  //   a yes or no, no photo returned
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.isAutomaticMergeRefused (face_identity, face_identity_face, person, shared_space_person, shared_space_person_face)':
    REASON.processing,
  //   repairRemainingPersonalIdentityFaceLinks (FaceIdentityMaintenanceService.handleFaceIdentityBackfill (@OnJob
  //   FaceIdentityBackfill)) and IdentityMergePropagationService.executePlanInTransaction (a merge on checked person
  //   ids): writes identity links, returns nothing
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.linkPersonFaces (asset, asset_face, face_identity_face)':
    REASON.write,
  //   the row locks a merge of people takes before it writes (#1691), in IdentityMergePropagationService and
  //   carryOverRegroupedPerson: they return locked ids, no photo
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.lockIdentitiesForMerge (face_identity)':
    REASON.processing,
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.lockProfileIdentitiesForMerge (shared_space_person)':
    REASON.processing,
  //   SharedSpaceService.applySharedSpaceIdentityReconciliationClaim (@OnJob SharedSpaceIdentityReconciliation) and
  //   mergeIdentitiesForSpacePersonEvidence (@OnJob SharedSpacePersonDedup, processSpaceFaceMatch jobs): identity-
  //   level write
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.mergeIdentities (face_identity, face_identity_face, person, shared_space_person)':
    REASON.processing,
  //   IdentityMergePropagationService.executePlanInTransaction: a person merge on ids checked by the merge services
  //   (PersonMerge access / space repair role); identity-level
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.mergeIdentitiesAfterProfileResolution (face_identity, face_identity_face, person, shared_space_person)':
    REASON.write,
  //   repairSpacePersonIdentityAssignments <- FaceIdentityMaintenanceService.handleFaceIdentityBackfill (@OnJob
  //   FaceIdentityBackfill)
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.moveSpacePersonFacesForIdentity (asset_face, face_identity_face, shared_space_person, shared_space_person_face)':
    REASON.processing,
  //   repairPersonalIdentityAssignments <- FaceIdentityMaintenanceService.handleFaceIdentityBackfill (@OnJob
  //   FaceIdentityBackfill)
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.realignFacesToPersonIdentity (face_identity_face)':
    REASON.processing,
  //   repairSpacePersonIdentityAssignments <- FaceIdentityMaintenanceService.handleFaceIdentityBackfill (@OnJob
  //   FaceIdentityBackfill): stores Timeline-only counts as recountPersonsLocked does; readers take
  //   hiddenSpacePersonCounts / viewerFaceCount off at read time (person-private.ts)
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.recountSpacePersons (shared_space_person)':
    REASON.processing,
  //   backfillPersonalIdentities <- FaceIdentityMaintenanceService.handleFaceIdentityBackfill (@OnJob
  //   FaceIdentityBackfill)
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.repairPersonalIdentityAssignments (asset_face)':
    REASON.processing,
  //   backfillSpacePersonIdentities <- FaceIdentityMaintenanceService.handleFaceIdentityBackfill (@OnJob
  //   FaceIdentityBackfill)
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.repairSpacePersonIdentityAssignments (shared_space_person)':
    REASON.processing,
  //   FaceAssignmentService.assignFaces: writes the identity links of faces already checked by its callers
  //   (PersonService.reassignFaces/reassignFacesById/createFace via checkAccess Face/Person permissions, which apply
  //   private mode; face-repair admin on its private-free sets; recognition jobs)
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.replaceFaceIdentities (asset_face)':
    REASON.write,
  //   resolveDetachRef (detachScopedPerson): checks the actor owns the person or repairs its space; returns the
  //   profile's identity, no photo
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.resolveRepairProfile (face_identity, person, shared_space_person)':
    REASON.notAPhotoFact,
  //   IdentityMergePropagationService.buildScopedMergePlan <- mergeScopedProfiles (POST /people/same-person): resolves
  //   the scoped refs the planner RBAC-checks; profile/identity ids, Locked faces alike
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.resolveScopedMergeOrigins (person, shared_space_person)':
    REASON.write,
  //   viewer-scope.ts buildViewerScope: turns person filter tokens into identity/person ids for the search/timeline
  //   scope, which sets scope.privateViewer and filters each asset by it; no photo returned here
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.resolveScopedPersonTokens (asset_face, person, shared_space_person, shared_space_person_face)':
    REASON.fragment,
  //   recountSpacePersons <- FaceIdentityMaintenanceService.handleFaceIdentityBackfill (@OnJob FaceIdentityBackfill);
  //   stored count, read through viewerAssetCount minus hiddenSpacePersonCounts
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.spacePersonAssetCount (asset, asset_face, shared_space_person_face)':
    REASON.processing,
  //   recountSpacePersons <- FaceIdentityMaintenanceService.handleFaceIdentityBackfill (@OnJob FaceIdentityBackfill);
  //   stored count, read through viewerFaceCount minus hiddenSpacePersonCounts
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.spacePersonFaceCount (asset, asset_face, shared_space_person_face)':
    REASON.processing,
  //   SharedSpaceService.detachFaceFromSpacePerson: after requireRole(Editor), requireSpacePersonInSpace and
  //   isFaceAssignableInSpace; deletes one link, returns a boolean
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.unlinkFaceFromIdentity (face_identity_face)':
    REASON.write,
  //   deletes identity links of face ids: PersonService.handleDetectFaces (@OnJob AssetDetectFaces), video face/pet
  //   detectors (jobs), VideoFaceService.cleanUpFaces (moveSighting/mergeFaces after their checks),
  //   PersonService.deleteFace (requireAccess FaceDelete, private-mode aware)
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.unlinkFaces (face_identity_face)': REASON.write,
  //   PersonService.handleQueueRecognizeFaces (@OnJob FacialRecognitionQueueAll)
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.unlinkFacesBySourceType (asset_face, face_identity_face)':
    REASON.processing,
  //   GalleryPeopleService.updateRepresentativeFace (face from getPersonRepresentativeFace... with
  //   privateViewer(auth), then requireAccess AssetRead) and SharedSpaceService.updateSpacePersonRepresentativeFace
  //   (getSpaceRepresentativeFaceForUpdate with privateViewer(auth)); returns nothing
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.updateRepresentativeFace (face_identity)':
    REASON.write,
  //   inner arrow of ensurePersonIdentity: creates/returns the identity row of a person (by personGroupId); callers
  //   are writes on ids already checked (assignFaces after Face/Person access, applyTaggedFaces in metadata job,
  //   backfill/merge jobs); returns the identity row, no photo
  'src/repositories/face-identity.repository.ts::ensure (face_identity, person, shared_space_person)': REASON.write,
  //   SQL fragment used only by queryAccessiblePeoplePage / queryAccessiblePeopleByName (both reach notPrivateFor, not
  //   on any unchecked list); it tells human from pet by embedded faces, not a photo fact
  'src/repositories/face-identity.repository.ts::humanEmbeddedIdentity (face_identity_face, face_search)':
    REASON.fragment,

  // src/repositories/face-person-verdict.repository.ts
  //   FaceAssignmentService.assignFaces and the Space attach path, on face ids the caller already gated; returns a
  //   count of its own deletes
  'src/repositories/face-person-verdict.repository.ts::FacePersonVerdictRepository.clearNegativeForTarget (face_person_verdict)':
    REASON.write,
  //   FaceIdentityMaintenanceService.resetSharedSpacePeople and the recognition queue: deletes rows with no target;
  //   returns a count
  'src/repositories/face-person-verdict.repository.ts::FacePersonVerdictRepository.deleteOrphanedVerdicts (face_person_verdict)':
    REASON.processing,
  //   drains pending rows for face ids the caller already gated (assignFaces, Space attach, face repair moves);
  //   returns a count
  'src/repositories/face-person-verdict.repository.ts::FacePersonVerdictRepository.drainPendingForFaces (face_person_verdict)':
    REASON.write,
  //   private helper ANDing a negative-verdict anti-join; every caller composes it with applyPendingEligibility, which
  //   applies notPrivateWhere(opts.privateViewer)
  'src/repositories/face-person-verdict.repository.ts::FacePersonVerdictRepository.excludeNegativeVerdict (face_person_verdict)':
    REASON.fragment,
  //   read in deleteSpaceAssetFace after isFaceReachableInSpace(…, viewer) refused a face the caller cannot see
  'src/repositories/face-person-verdict.repository.ts::FacePersonVerdictRepository.getFaceCreatedBy (asset_face, asset_face_creator)':
    REASON.callerChecks,
  //   read inside attach/detach after isFaceAssignableInSpace(…, viewer) refused a face the caller cannot see
  'src/repositories/face-person-verdict.repository.ts::FacePersonVerdictRepository.getFaceOwnerLink (asset, asset_face, person)':
    REASON.callerChecks,
  //   FaceAssignmentService.getSettledFaceIds and buildVerdictMaps: a lookup keyed by face ids the caller already
  //   holds, used only to filter that list; never returned
  'src/repositories/face-person-verdict.repository.ts::FacePersonVerdictRepository.getNegativeVerdictTokens (face_person_verdict)':
    REASON.callerChecks,
  //   SELECT … FOR UPDATE on a face id already gated by isFaceAssignableInSpace; returns nothing
  'src/repositories/face-person-verdict.repository.ts::FacePersonVerdictRepository.lockFaceForAssignment (asset_face)':
    REASON.write,
  //   admin resolutions page: removes verdicts by their own ids, as for Locked Folder faces; returns a count
  'src/repositories/face-person-verdict.repository.ts::FacePersonVerdictRepository.removeVerdicts (face_person_verdict)':
    REASON.likeLocked,

  // src/repositories/face-repair-decline.repository.ts
  //   FaceRepairService.createDeclines (admin): stores person-level mutes (personGroupId, suspected owner ids)
  'src/repositories/face-repair-decline.repository.ts::FaceRepairDeclineRepository.createClusterMutes (face_repair_decline)':
    REASON.notAPhotoFact,
  //   FaceAssignmentService.buildVerdictMaps: person id → muted suspected-owner ids
  'src/repositories/face-repair-decline.repository.ts::FaceRepairDeclineRepository.getClusterMuteMap (face_repair_decline)':
    REASON.notAPhotoFact,
  //   FaceRepairService.removeDeclines/removeResolutions (admin): deletes mute rows by id, returns a count
  'src/repositories/face-repair-decline.repository.ts::FaceRepairDeclineRepository.removeClusterMutes (face_repair_decline)':
    REASON.notAPhotoFact,

  // src/repositories/face-repair-scan.repository.ts
  //   runScan <- handleFaceRepairScan (@OnJob FaceRepairScan): stores the flagged faces the scan found among private-
  //   free faces
  'src/repositories/face-repair-scan.repository.ts::FaceRepairScanRepository.replaceScanFlaggedFaces (face_repair_scan_flagged_face)':
    REASON.processing,

  // src/repositories/face-repair.repository.ts
  //   FaceRepairService.resolveFaces (admin): counts a cluster's faces only to decide whether to delete the now-empty
  //   person; the count is never returned
  'src/repositories/face-repair.repository.ts::FaceRepairRepository.countAllFaces (asset_face)': REASON.write,
  //   FaceRepairService.resolveFaces detach on bare face ids from the admin, person-scoped at the write; the design
  //   records it as kept like the Locked Folder (specs/2026-12-27-private-mode-design.md, 'Never stricter than the
  //   Locked Folder': the face-repair writes that take bare face ids)
  'src/repositories/face-repair.repository.ts::FaceRepairRepository.detachFaces (asset_face, face_identity_face)':
    REASON.likeLocked,
  //   FaceAssignmentService.assignFaces: moves face ids its callers checked (checkAccess on Face/Person ids for users,
  //   the private-free review sets for the admin); returns those ids
  'src/repositories/face-repair.repository.ts::FaceRepairRepository.reattributeFaces (asset_face)': REASON.write,
  //   FaceRepairService.executeRepair/resolveFaces: re-picks a stored person cover after faces move; returns person
  //   ids; every cover read swaps a private one for a stand-in (person-private.ts)
  'src/repositories/face-repair.repository.ts::FaceRepairRepository.reconcileRepresentativeFaces (asset, asset_face, person)':
    REASON.write,

  // src/repositories/integrity.repository.ts
  //   IntegrityService jobs (untracked/missing/checksum scans, report cleanup) and the admin-only report delete;
  //   returns nothing to a non-admin user
  'src/repositories/integrity.repository.ts::IntegrityRepository.deleteById (integrity_report)': REASON.processing,
  'src/repositories/integrity.repository.ts::IntegrityRepository.deleteByIds (integrity_report)': REASON.processing,
  'src/repositories/integrity.repository.ts::IntegrityRepository.getAssetCount (asset)': REASON.processing,
  'src/repositories/integrity.repository.ts::IntegrityRepository.getAssetFilePathsByPaths (asset_file)':
    REASON.processing,
  'src/repositories/integrity.repository.ts::IntegrityRepository.getAssetPathsByPaths (asset, asset_file, asset_upload)':
    REASON.processing,
  //   served only by integrity-admin.controller.ts (admin: true, Permission.Maintenance); no visibility filter, so
  //   Locked Folder photos are reported to the admin the same way (design: integrity report file is an admin
  //   exception)
  'src/repositories/integrity.repository.ts::IntegrityRepository.getById (integrity_report)': REASON.likeLocked,
  'src/repositories/integrity.repository.ts::IntegrityRepository.getIntegrityReport (integrity_report)':
    REASON.likeLocked,
  'src/repositories/integrity.repository.ts::IntegrityRepository.getIntegrityReportSummary (integrity_report)':
    REASON.likeLocked,
  //   IntegrityService jobs (untracked/missing/checksum scans, report cleanup) and the admin-only report delete;
  //   returns nothing to a non-admin user
  'src/repositories/integrity.repository.ts::IntegrityRepository.getPersonThumbnailPathsByPaths (person)':
    REASON.processing,
  'src/repositories/integrity.repository.ts::IntegrityRepository.getTrackedPaths (asset, asset_data_saver_video, asset_face_video_frame, asset_file, asset_spatial_scene, person)':
    REASON.processing,
  'src/repositories/integrity.repository.ts::IntegrityRepository.streamAllAssetFilePaths (asset_file)':
    REASON.processing,
  'src/repositories/integrity.repository.ts::IntegrityRepository.streamAllAssetPaths (asset, asset_file)':
    REASON.processing,
  'src/repositories/integrity.repository.ts::IntegrityRepository.streamAssetChecksums (asset, integrity_report)':
    REASON.processing,
  'src/repositories/integrity.repository.ts::IntegrityRepository.streamAssetPathsForMissingFiles (asset, asset_file, integrity_report)':
    REASON.processing,
  //   the admin's integrity report CSV (IntegrityService.getIntegrityReportCsv): it lists the reported files of every
  //   photo, Locked Folder ones included
  'src/repositories/integrity.repository.ts::IntegrityRepository.streamIntegrityReports (integrity_report)':
    REASON.likeLocked,
  //   IntegrityService jobs (untracked/missing/checksum scans, report cleanup) and the admin-only report delete;
  //   returns nothing to a non-admin user
  'src/repositories/integrity.repository.ts::IntegrityRepository.streamIntegrityReportsByProperty (integrity_report)':
    REASON.processing,
  'src/repositories/integrity.repository.ts::IntegrityRepository.streamIntegrityReportsWithAssetChecksum (asset, integrity_report)':
    REASON.processing,

  // src/repositories/library.repository.ts
  //   LibraryService.getStatistics (admin library route): photo/video counts leave out only Hidden, so Locked Folder
  //   photos count too; the design keeps admin per-user counts like Locked
  'src/repositories/library.repository.ts::LibraryRepository.getStatistics (asset, asset_exif)': REASON.likeLocked,
  //   LibraryService.handleDeleteLibrary (@OnJob LibraryDelete)
  'src/repositories/library.repository.ts::LibraryRepository.streamAssetIds (asset)': REASON.processing,

  // src/repositories/memory.repository.ts
  //   MemoryService.onMemoriesCleanup (@OnJob MemoryCleanup)
  'src/repositories/memory.repository.ts::MemoryRepository.cleanup (memory_asset)': REASON.processing,
  //   addAssets/removeAssets (src/utils/asset.util.ts) pass the result through withoutPrivateHidden before using it,
  //   so a private photo of another user reads as absent; the ids are the caller's own input, the memory is checked by
  //   MemoryUpdate first
  'src/repositories/memory.repository.ts::MemoryRepository.getAssetIds (memory_asset)': REASON.callerChecks,
  //   birthday memory generation (getPersonBirthdayYears, getPersonAssetsByDate from
  //   MemoryService.createBirthdayMemories in the memory job)
  'src/repositories/memory.repository.ts::MemoryRepository.personAssets (asset, asset_face, asset_file)':
    REASON.processing,
  //   removeAssets after withoutPrivateHidden and checkAccess; RuleMemoryService reconcile (job); returns nothing
  'src/repositories/memory.repository.ts::MemoryRepository.removeAssetIds (memory_asset)': REASON.write,
  //   owner-scoped search used only at generation time for dedup (RuleMemoryService and recent-trip rule, both job-
  //   run); the user route is searchAccessible, which applies notPrivateWhere
  'src/repositories/memory.repository.ts::MemoryRepository.search (asset, asset_face, memory_asset, person)':
    REASON.processing,

  // src/repositories/move.repository.ts
  //   StorageTemplateService migration job (storage-template.service.ts:218)
  'src/repositories/move.repository.ts::MoveRepository.cleanMoveHistory (asset)': REASON.processing,

  // src/repositories/ocr.repository.ts
  //   AssetService.getOcr after requireAccess(AssetRead, [id]); also MediaService edited-thumbnail job
  'src/repositories/ocr.repository.ts::OcrRepository.getByAssetId (asset_ocr)': REASON.checkedIds,
  //   upstream method with no caller anywhere in src (grep for getById on the OCR repository finds none); kept as
  //   upstream text
  'src/repositories/ocr.repository.ts::OcrRepository.getById (asset_ocr)': REASON.unused,
  //   MediaService edit job, after re-rendering the edited image
  'src/repositories/ocr.repository.ts::OcrRepository.updateOcrVisibilities (asset_ocr, ocr_search)': REASON.processing,
  //   OcrService.handleOcr (@OnJob Ocr)
  'src/repositories/ocr.repository.ts::OcrRepository.upsert (asset_ocr, ocr_search)': REASON.processing,

  // src/repositories/person-user.repository.ts
  //   no caller in src (checked with grep); upstream v4.0.1 calls it from person.service.ts, the fork does not
  'src/repositories/person-user.repository.ts::PersonUserRepository.createAllForOwner (person)': REASON.unused,

  // src/repositories/person.repository.ts
  //   person cleanup and face-repair writes (person.service.ts:537, face-repair.service.ts:1206-1236); returns nothing
  //   to a user
  'src/repositories/person.repository.ts::PersonRepository.delete (person)': REASON.processing,
  //   PersonService.deleteFace after the face access check (person.service.ts:1144); Space face delete in a
  //   transaction (shared-space.service.ts:2669)
  'src/repositories/person.repository.ts::PersonRepository.deleteAssetFace (asset_face)': REASON.write,
  //   PersonService facial recognition reset job (person.service.ts:570)
  'src/repositories/person.repository.ts::PersonRepository.deleteFaces (asset_face)': REASON.processing,
  //   MemoryService birthday memories job (memory.service.ts:102) stores memories; memory reads apply the check
  'src/repositories/person.repository.ts::PersonRepository.forBirthdayMemories (person)': REASON.processing,
  //   MediaService person thumbnail queue jobs (media.service.ts:102, 142)
  'src/repositories/person.repository.ts::PersonRepository.getAll (person)': REASON.processing,
  //   PersonService facial recognition queue job (person.service.ts:799)
  'src/repositories/person.repository.ts::PersonRepository.getAllFaces (asset, asset_face, face_identity_face)':
    REASON.processing,
  //   PersonService.handlePersonCleanup job (person.service.ts:547)
  'src/repositories/person.repository.ts::PersonRepository.getAllWithoutFaces (asset_face, person)': REASON.processing,
  //   person.service.ts:143 search by closest person: the caller's own person's stored face, used only to order people
  //   by likeness, as a Locked Folder face is; 958 and 993 are recognition and file migration jobs (processing)
  'src/repositories/person.repository.ts::PersonRepository.getByGroupId (person)': REASON.likeLocked,
  //   plain person row load after requireAccess (PersonRead/Update/Merge or requireThumbnailAccess) at every request
  //   caller (person.service.ts:393, 429, 1036, 1049, 1086; gallery-people.service.ts:135, 175, 205; person-
  //   cover.service.ts:81, 89); mapPerson carries no photo id and the thumbnail goes through
  //   personViewerReads.thumbnail's stand-in; jobs (pet-recognition 341, face-suggestion 234, pet-buckets 41) are
  //   processing
  'src/repositories/person.repository.ts::PersonRepository.getByGroupIdOnly (person)': REASON.checkedIds,
  //   MediaService person thumbnail job (media.service.ts:446)
  'src/repositories/person.repository.ts::PersonRepository.getDataForThumbnailGenerationJob (asset, asset_exif, asset_face, person)':
    REASON.processing,
  //   MetadataService face import from sidecar (metadata.service.ts:964), names only
  'src/repositories/person.repository.ts::PersonRepository.getDistinctNames (person)': REASON.processing,
  //   PersonService.reassignFacesById after requireAccess(PersonCreate, [dto.id]) (person.service.ts:233);
  //   FaceSuggestionService confirm after the same check (face-suggestion.service.ts:127); SharedSpaceService
  //   thumbnail then privateAssetHidden stand-in (shared-space.service.ts:2906-2915)
  'src/repositories/person.repository.ts::PersonRepository.getFaceById (asset_face)': REASON.checkedIds,
  //   PersonService facial recognition job (person.service.ts:858)
  'src/repositories/person.repository.ts::PersonRepository.getFaceForFacialRecognitionJob (asset, asset_face)':
    REASON.processing,
  //   PersonService.getFacesById after requireAccess(AssetRead, [dto.id]) (person.service.ts:260); MediaService face
  //   visibility job (media.service.ts:919)
  'src/repositories/person.repository.ts::PersonRepository.getFaces (asset_face)': REASON.checkedIds,
  //   PersonService.reassignFaces: each face then passes checkAccess(PersonCreate, [face.id]) before use
  //   (person.service.ts:190-196)
  'src/repositories/person.repository.ts::PersonRepository.getFacesByIds (asset_face)': REASON.checkedIds,
  //   CliService path check (cli.service.ts:210)
  'src/repositories/person.repository.ts::PersonRepository.getFileSamples (person)': REASON.processing,
  //   PersonService.update after requireAccess(AssetRead, [assetId]) (person.service.ts:436-437), sets the owner's
  //   chosen face
  'src/repositories/person.repository.ts::PersonRepository.getForFeatureFaceUpdate (asset, asset_face)': REASON.write,
  //   no caller in src (checked with grep)
  'src/repositories/person.repository.ts::PersonRepository.getForMergePerson (person)': REASON.unused,
  //   PersonService nightly recognition check (person.service.ts:737): one timestamp over the whole server
  'src/repositories/person.repository.ts::PersonRepository.getLatestFaceDate (asset_job_status)': REASON.notAPhotoFact,
  //   stores a new chosen face (person.service.ts:302, face-suggestion.service.ts:53, identity-merge-
  //   propagation.service.ts:446, media.service.ts:107); stand-ins are picked at read time
  'src/repositories/person.repository.ts::PersonRepository.getRandomFace (asset_face)': REASON.processing,
  //   ClusterGroupService on the caller's own faces (cluster-group.service.ts:78, 132)
  'src/repositories/person.repository.ts::PersonRepository.reassignCluster (asset_face, person)': REASON.write,
  //   no caller in src (checked with grep)
  'src/repositories/person.repository.ts::PersonRepository.reassignFace (asset_face)': REASON.unused,
  //   face assignment writes on checked faces (face-assignment.service.ts:66, person.service.ts:971 job, pet-
  //   recognition.service.ts:231 job)
  'src/repositories/person.repository.ts::PersonRepository.reassignFaces (asset_face)': REASON.write,
  //   face detection and sidecar import jobs (person.service.ts:667, metadata.service.ts:1043)
  'src/repositories/person.repository.ts::PersonRepository.refreshFaces (asset_face)': REASON.processing,
  //   PersonService.deleteFace after the face access check (person.service.ts:1144)
  'src/repositories/person.repository.ts::PersonRepository.softDeleteAssetFaces (asset_face)': REASON.write,
  //   facial recognition reset job (person.service.ts:770)
  'src/repositories/person.repository.ts::PersonRepository.unassignFaces (asset_face, face_identity_face)':
    REASON.processing,
  //   person writes (name, cover, thumbnail path) after the access checks, or from jobs; returns the person row, which
  //   carries no photo id in mapPerson
  'src/repositories/person.repository.ts::PersonRepository.update (person)': REASON.write,
  //   no caller in src (checked with grep)
  'src/repositories/person.repository.ts::PersonRepository.updateForWritableOwners (person)': REASON.unused,
  //   MediaService face visibility job (media.service.ts:923)
  'src/repositories/person.repository.ts::PersonRepository.updateVisibility (asset_face)': REASON.processing,
  //   face filter used by the person reads above
  'src/repositories/person.repository.ts::visibleFaceOnAsset (asset, asset_face)': REASON.fragment,
  //   selection helper for the face reads above
  'src/repositories/person.repository.ts::withFaceSearch (face_search)': REASON.fragment,
  'src/repositories/person.repository.ts::withPerson (person)': REASON.fragment,

  // src/repositories/search.repository.ts
  //   SearchService and GallerySearchService similar-photo search after requireAccess(AssetRead, [queryAssetId]);
  //   ClassificationService job
  'src/repositories/search.repository.ts::SearchRepository.getEmbedding (smart_search)': REASON.checkedIds,
  //   builder for upstream getCountries/getStates/getCities/getCamera*; none has a caller in src: the fork routes
  //   search suggestions to filterSuggestionRepository
  'src/repositories/search.repository.ts::SearchRepository.getExifField (asset, asset_exif)': REASON.unused,
  //   PersonService.handleRecognizeFaces (@OnJob FacialRecognition) only; the Space, suggestion and repair callers use
  //   the fork faceSearchRepository.searchFaces, a different unit
  'src/repositories/search.repository.ts::SearchRepository.searchFaces (asset, asset_face, face_search, person)':
    REASON.processing,
  //   SearchService is the only caller and always passes scope from searchScopeV3, whose ownershipPredicate and
  //   albumConfinedPredicate both AND notPrivateFor(viewer.privateViewer) (src/utils/viewer-scope.ts); a shared-link
  //   or API-key search has no viewer, so the strict form
  'src/repositories/search.repository.ts::SearchRepository.searchMetadataV3 (asset_exif)': REASON.callerChecks,
  'src/repositories/search.repository.ts::SearchRepository.searchSmartV3 (smart_search)': REASON.callerChecks,

  // src/repositories/shared-link-asset.repository.ts
  //   AssetService.copy after requireAccess(AssetCopy, [sourceId, targetId]); copies link rows from one checked photo
  //   to another, returns nothing; a private photo in a link is not served (withoutPrivateLinkAssets)
  'src/repositories/shared-link-asset.repository.ts::SharedLinkAssetRepository.copySharedLinks (shared_link_asset)':
    REASON.write,
  //   SharedLinkService.removeAssets passes only withoutPrivateHidden ids; returns the removed ids among those
  'src/repositories/shared-link-asset.repository.ts::SharedLinkAssetRepository.remove (shared_link_asset)':
    REASON.write,

  // src/repositories/shared-link.repository.ts
  //   shared link auth by key or slug (shared-link.repository.ts:176-200): the link and album row, no photo field
  //   returned
  'src/repositories/shared-link.repository.ts::SharedLinkRepository.authBuilder (album)': REASON.notAPhotoFact,
  //   the create/update return value (shared-link.repository.ts:233, 251); SharedLinkService drops the private photos
  //   before responding (withoutPrivateLinkAssets, shared-link.service.ts:181, 222)
  'src/repositories/shared-link.repository.ts::SharedLinkRepository.getSharedLinks (asset, shared_link_asset)':
    REASON.checkedIds,
  //   exif lateral of the link reads, whose responses drop private photos (withoutPrivateLinkAssets,
  //   mapSharedLinksWithCovers)
  'src/repositories/shared-link.repository.ts::withExifInfo (asset_exif)': REASON.fragment,
  //   album lateral of the link reads; the album cover goes through mapSharedLinksWithCovers' stand-in
  'src/repositories/shared-link.repository.ts::withSharedLinkAlbum (album)': REASON.fragment,

  // src/repositories/shared-space.repository.ts
  //   Space bookkeeping on removal, unlink, delete, merge and person edits: acts on every face/photo of the person or
  //   Space, private ones included (leaving them would orphan rows), and returns no photo to the caller; the user-
  //   facing entry points gate their ids first (removeAssets: withoutPrivateHidden; face ids: isFaceAssignableInSpace)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.addAlbum (album_space_asset)': REASON.write,
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.createOrGetPersonForIdentity (shared_space_person)':
    REASON.write,
  //   Space face matching, dedup, suggestion scans, identity reconciliation, metadata backfill, recounts and the admin
  //   people reset (SharedSpaceService/FaceSuggestionService/PersonService/FaceIdentityMaintenanceService
  //   @OnJob/@OnEvent handlers and helpers called only from them): private photos are processed like any other; every
  //   read of the result (Space people, faces, counts, covers) applies the check (spacePersonNotOnlyPrivate,
  //   hiddenSpacePersonCounts, stand-ins)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.deleteAllOrphanedPersons (shared_space_person)':
    REASON.processing,
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.deleteAllPersonFaces (shared_space_person, shared_space_person_face)':
    REASON.processing,
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.deleteAllPersons (shared_space_person)':
    REASON.processing,
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.deleteAllPets (shared_space_person)':
    REASON.processing,
  //   Space bookkeeping on removal, unlink, delete, merge and person edits: acts on every face/photo of the person or
  //   Space, private ones included (leaving them would orphan rows), and returns no photo to the caller; the user-
  //   facing entry points gate their ids first (removeAssets: withoutPrivateHidden; face ids: isFaceAssignableInSpace)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.deleteOrphanedPersons (shared_space_person)':
    REASON.write,
  //   Space face matching, dedup, suggestion scans, identity reconciliation, metadata backfill, recounts and the admin
  //   people reset (SharedSpaceService/FaceSuggestionService/PersonService/FaceIdentityMaintenanceService
  //   @OnJob/@OnEvent handlers and helpers called only from them): private photos are processed like any other; every
  //   read of the result (Space people, faces, counts, covers) applies the check (spacePersonNotOnlyPrivate,
  //   hiddenSpacePersonCounts, stand-ins)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.deleteOrphanedPersonsByIds (shared_space_person)':
    REASON.processing,
  //   the "no face left" test of the deleteOrphanedPersons family, called only from them
  'src/repositories/shared-space.repository.ts::hasNoFaces (shared_space_person_face)': REASON.write,
  //   Space bookkeeping on removal, unlink, delete, merge and person edits: acts on every face/photo of the person or
  //   Space, private ones included (leaving them would orphan rows), and returns no photo to the caller; the user-
  //   facing entry points gate their ids first (removeAssets: withoutPrivateHidden; face ids: isFaceAssignableInSpace)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.deletePerson (shared_space_person)': REASON.write,
  //   AssetVisibilityTransitionService side effects of a visibility change (to or from Locked/Hidden): writes the sync
  //   tombstones/restores for that photo; returns nothing to a user
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.emitAlbumAssetVisibilityRestore (album_asset, album_space_asset)':
    REASON.processing,
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.emitDirectAssetVisibilityRestore (shared_space_asset)':
    REASON.processing,
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.emitLibraryAssetVisibilityRestore (asset, asset_exif)':
    REASON.processing,
  //   Space face matching, dedup, suggestion scans, identity reconciliation, metadata backfill, recounts and the admin
  //   people reset (SharedSpaceService/FaceSuggestionService/PersonService/FaceIdentityMaintenanceService
  //   @OnJob/@OnEvent handlers and helpers called only from them): private photos are processed like any other; every
  //   read of the result (Space people, faces, counts, covers) applies the check (spacePersonNotOnlyPrivate,
  //   hiddenSpacePersonCounts, stand-ins)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.findClosestSpacePerson (face_search, shared_space_person, shared_space_person_face)':
    REASON.processing,
  //   asset response overlay, person face reads and the cross-owner edit log, each after requireAccess on that asset
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.findSpaceForAssetAndUser (asset, shared_space_asset)':
    REASON.checkedIds,
  //   Space face matching, dedup, suggestion scans, identity reconciliation, metadata backfill, recounts and the admin
  //   people reset (SharedSpaceService/FaceSuggestionService/PersonService/FaceIdentityMaintenanceService
  //   @OnJob/@OnEvent handlers and helpers called only from them): private photos are processed like any other; every
  //   read of the result (Space people, faces, counts, covers) applies the check (spacePersonNotOnlyPrivate,
  //   hiddenSpacePersonCounts, stand-ins)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.findSpacePersonByLinkedPersonId (asset_face, shared_space_person, shared_space_person_face)':
    REASON.processing,
  //   resolves the Space people for the faces of an asset the caller passed AssetRead on (PersonService.getAssetFaces,
  //   the asset response overlay)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.findSpacePersonsByLinkedPersonIds (asset_face, shared_space_person, shared_space_person_face)':
    REASON.checkedIds,
  //   SharedSpaceService.getActivities wraps it in redactPrivateActivityAssets and redactPrivateActivityPeople, so an
  //   activity naming a photo marked private later is redacted at read
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getActivities (album, shared_space_activity)':
    REASON.callerChecks,
  //   no caller in src (grep)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getAlbumAssetCount (album_asset, asset)':
    REASON.unused,
  //   Space bookkeeping on removal, unlink, delete, merge and person edits: acts on every face/photo of the person or
  //   Space, private ones included (leaving them would orphan rows), and returns no photo to the caller; the user-
  //   facing entry points gate their ids first (removeAssets: withoutPrivateHidden; face ids: isFaceAssignableInSpace)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getAlbumAssetIdsWithoutOtherSpacePath (album, album_asset, album_space_asset, asset, shared_space_asset)':
    REASON.write,
  //   names, links, counts of albums and settings: no fact about a photo
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getAlbumNamesByIds (album)': REASON.notAPhotoFact,
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getAlbumSpaceLinks (shared_space)':
    REASON.notAPhotoFact,
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getAliasesBySpaceAndUser (shared_space_person)':
    REASON.notAPhotoFact,
  //   the Space list: the stored cover (thumbnailAssetId) is swapped through coversHiddenFor/spaceCoverFor before any
  //   response
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getAllByUserId (shared_space)':
    REASON.callerChecks,
  //   Space face matching, dedup, suggestion scans, identity reconciliation, metadata backfill, recounts and the admin
  //   people reset (SharedSpaceService/FaceSuggestionService/PersonService/FaceIdentityMaintenanceService
  //   @OnJob/@OnEvent handlers and helpers called only from them): private photos are processed like any other; every
  //   read of the result (Space people, faces, counts, covers) applies the check (spacePersonNotOnlyPrivate,
  //   hiddenSpacePersonCounts, stand-ins)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getAssetFacesForMatching (asset_face, face_identity_face, face_search, person)':
    REASON.processing,
  //   SharedSpaceService.getSpaceAssetFaces calls it after isAssetInSpace and requireAssetNotPrivateFor (same "Asset
  //   not found")
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getAssetFacesForSpace (asset, asset_face, asset_face_creator, person, shared_space_person, shared_space_person_face)':
    REASON.callerChecks,
  //   used by updateSpacePerson, which tests the photo with privateAssetHidden right after
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getAssetIdForFace (asset_face)':
    REASON.callerChecks,
  //   no caller in src (grep)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getAssetIdsInSpace (asset, shared_space_asset)':
    REASON.unused,
  //   Space face matching, dedup, suggestion scans, identity reconciliation, metadata backfill, recounts and the admin
  //   people reset (SharedSpaceService/FaceSuggestionService/PersonService/FaceIdentityMaintenanceService
  //   @OnJob/@OnEvent handlers and helpers called only from them): private photos are processed like any other; every
  //   read of the result (Space people, faces, counts, covers) applies the check (spacePersonNotOnlyPrivate,
  //   hiddenSpacePersonCounts, stand-ins)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getAssetIdsInSpacePage (asset, shared_space_asset)':
    REASON.processing,
  //   Space bookkeeping on removal, unlink, delete, merge and person edits: acts on every face/photo of the person or
  //   Space, private ones included (leaving them would orphan rows), and returns no photo to the caller; the user-
  //   facing entry points gate their ids first (removeAssets: withoutPrivateHidden; face ids: isFaceAssignableInSpace)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getAssetIdsWithoutOtherSpacePath (asset, shared_space_asset)':
    REASON.write,
  //   Space face matching, dedup, suggestion scans, identity reconciliation, metadata backfill, recounts and the admin
  //   people reset (SharedSpaceService/FaceSuggestionService/PersonService/FaceIdentityMaintenanceService
  //   @OnJob/@OnEvent handlers and helpers called only from them): private photos are processed like any other; every
  //   read of the result (Space people, faces, counts, covers) applies the check (spacePersonNotOnlyPrivate,
  //   hiddenSpacePersonCounts, stand-ins)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getAssignedFaceIdsForSpace (shared_space_person, shared_space_person_face)':
    REASON.processing,
  //   the Space row; every response with its cover goes through coversHiddenFor/spaceCoverFor; other callers read
  //   settings only
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getById (shared_space)': REASON.callerChecks,
  //   removeAssets expands these and passes the set through withoutPrivateHidden before removing or returning anything
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getDirectAssetIds (shared_space_asset)':
    REASON.callerChecks,
  //   duplicate resolve hook, on the group's own photos after DuplicateService.resolve's checkAccess
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getEditableByAssetIds (shared_space_asset)':
    REASON.checkedIds,
  //   Space bookkeeping on removal, unlink, delete, merge and person edits: acts on every face/photo of the person or
  //   Space, private ones included (leaving them would orphan rows), and returns no photo to the caller; the user-
  //   facing entry points gate their ids first (removeAssets: withoutPrivateHidden; face ids: isFaceAssignableInSpace)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getFaceIdsForPerson (shared_space_person_face)':
    REASON.write,
  //   FaceAssignmentService.queueSpaceFaceMatches, after faces move between people: queues one face-matching job per
  //   Space and photo, returns nothing
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getFaceMatchTargets (asset, asset_face, shared_space, shared_space_asset)':
    REASON.processing,
  //   Space face matching, dedup, suggestion scans, identity reconciliation, metadata backfill, recounts and the admin
  //   people reset (SharedSpaceService/FaceSuggestionService/PersonService/FaceIdentityMaintenanceService
  //   @OnJob/@OnEvent handlers and helpers called only from them): private photos are processed like any other; every
  //   read of the result (Space people, faces, counts, covers) applies the check (spacePersonNotOnlyPrivate,
  //   hiddenSpacePersonCounts, stand-ins)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getFaceRecognitionEnabledSpaceIds (shared_space)':
    REASON.processing,
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getFirstFaceIdForPerson (face_search, shared_space_person_face)':
    REASON.processing,
  //   picks a stored representative when a person goes back to automatic (and in the repair job); stored choices may
  //   hold a private face, served as a stand-in to those who cannot see it
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getFirstValidRepresentativeFaceForPerson (asset, asset_face, shared_space_asset, shared_space_person, shared_space_person_face)':
    REASON.write,
  //   Space face matching, dedup, suggestion scans, identity reconciliation, metadata backfill, recounts and the admin
  //   people reset (SharedSpaceService/FaceSuggestionService/PersonService/FaceIdentityMaintenanceService
  //   @OnJob/@OnEvent handlers and helpers called only from them): private photos are processed like any other; every
  //   read of the result (Space people, faces, counts, covers) applies the check (spacePersonNotOnlyPrivate,
  //   hiddenSpacePersonCounts, stand-ins)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getIdentityEvidenceForSpacePerson (asset, asset_face, person, shared_space_asset, shared_space_person_face)':
    REASON.processing,
  //   names, links, counts of albums and settings: no fact about a photo
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getLinkedAlbumCount (album)':
    REASON.notAPhotoFact,
  //   its one caller, SharedSpaceService.getAssetLinkedAlbums, first drops the ids hidden from the caller
  //   (withoutPrivateHidden); medium test private-mode-space-album-contributions
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getLinkedAlbumsContainingAssets (album)':
    REASON.callerChecks,
  //   GalleryAssetService.getSpaces keeps only the rows whose asset passes checkAccess(AssetRead) (private narrowing)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getMemberSpaceIdsByAssetIds (asset)':
    REASON.callerChecks,
  //   names, links, counts of albums and settings: no fact about a photo
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getMemberSpaceIdsLinkingAlbum (album)':
    REASON.notAPhotoFact,
  //   Space face matching, dedup, suggestion scans, identity reconciliation, metadata backfill, recounts and the admin
  //   people reset (SharedSpaceService/FaceSuggestionService/PersonService/FaceIdentityMaintenanceService
  //   @OnJob/@OnEvent handlers and helpers called only from them): private photos are processed like any other; every
  //   read of the result (Space people, faces, counts, covers) applies the check (spacePersonNotOnlyPrivate,
  //   hiddenSpacePersonCounts, stand-ins)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getMetadataInheritanceCandidates (asset_face, person, shared_space_person, shared_space_person_face)':
    REASON.processing,
  //   request paths map the row through spacePersonAsSeenBy / getSpacePeopleHiddenFor (stored representative face
  //   swapped for a stand-in); the rest are jobs
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getPersonById (shared_space_person)':
    REASON.callerChecks,
  //   Space face matching, dedup, suggestion scans, identity reconciliation, metadata backfill, recounts and the admin
  //   people reset (SharedSpaceService/FaceSuggestionService/PersonService/FaceIdentityMaintenanceService
  //   @OnJob/@OnEvent handlers and helpers called only from them): private photos are processed like any other; every
  //   read of the result (Space people, faces, counts, covers) applies the check (spacePersonNotOnlyPrivate,
  //   hiddenSpacePersonCounts, stand-ins)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getPersonFaceAssignmentsForSpace (shared_space_person, shared_space_person_face)':
    REASON.processing,
  //   the Space people to count again after faces are deleted (PersonService.deleteFace after FaceDelete, the Space
  //   face delete, recountSpacePeopleAfter in face jobs): it returns Space person ids for the recount, no photo
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getPersonIdsHoldingFaces (shared_space_person_face)':
    REASON.processing,
  //   Space face matching, dedup, suggestion scans, identity reconciliation, metadata backfill, recounts and the admin
  //   people reset (SharedSpaceService/FaceSuggestionService/PersonService/FaceIdentityMaintenanceService
  //   @OnJob/@OnEvent handlers and helpers called only from them): private photos are processed like any other; every
  //   read of the result (Space people, faces, counts, covers) applies the check (spacePersonNotOnlyPrivate,
  //   hiddenSpacePersonCounts, stand-ins)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getPetFacesForAsset (asset_face, person)':
    REASON.processing,
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getScannableSpacePeopleWithUnassignedFaces (asset, asset_face, face_search, shared_space, shared_space_person, shared_space_person_face)':
    REASON.processing,
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getSpaceAssetAdder (album, album_asset, asset, shared_space_asset)':
    REASON.processing,
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getSpaceIdsForAsset (album, album_asset, asset, shared_space, shared_space_asset)':
    REASON.processing,
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getSpaceIdsWithFaceRecognitionEnabled (shared_space)':
    REASON.processing,
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getSpacePersonAssetAdderIds (album, album_asset, asset, asset_face, shared_space_asset, shared_space_person_face)':
    REASON.processing,
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getSpacePersonAssignedFaceEmbeddings (asset_face, face_search, shared_space_person_face)':
    REASON.processing,
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getSpacePersonByIdentity (shared_space_person)':
    REASON.processing,
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getSpacePersonFaceAssetIds (asset_face, shared_space_person, shared_space_person_face)':
    REASON.processing,
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getSpacePersonMetadataBackfillPage (shared_space_person)':
    REASON.processing,
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getSpacePersonsForAsset (asset_face, shared_space_person, shared_space_person_face)':
    REASON.processing,
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getSpacePersonsWithEmbeddings (asset_face, face_search, shared_space_person, shared_space_person_face)':
    REASON.processing,
  //   Space face matching, dedup, suggestion scans, identity reconciliation, metadata backfill, recounts and the admin
  //   people reset (SharedSpaceService/FaceSuggestionService/PersonService/FaceIdentityMaintenanceService
  //   @OnJob/@OnEvent handlers and helpers called only from them): private photos are processed like any other; every
  //   read of the result (Space people, faces, counts, covers) applies the check (spacePersonNotOnlyPrivate,
  //   hiddenSpacePersonCounts, stand-ins)
  //   also on the admin's user restore (UserAdminService.restore), which only queues face matching for those Spaces
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getSpacesLinkedToAlbum (shared_space)':
    REASON.processing,
  //   Space face matching, dedup, suggestion scans, identity reconciliation, metadata backfill, recounts and the admin
  //   people reset (SharedSpaceService/FaceSuggestionService/PersonService/FaceIdentityMaintenanceService
  //   @OnJob/@OnEvent handlers and helpers called only from them): private photos are processed like any other; every
  //   read of the result (Space people, faces, counts, covers) applies the check (spacePersonNotOnlyPrivate,
  //   hiddenSpacePersonCounts, stand-ins)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getSpacesLinkedToLibrary (shared_space)':
    REASON.processing,
  //   expandStackAssetIds: on add, requireSpaceShareAccess runs checkAccess (private narrowing) over the expanded set
  //   and omits siblings the caller cannot see; on remove, withoutPrivateHidden
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getStackedAssetIds (asset)': REASON.callerChecks,
  //   names, links, counts of albums and settings: no fact about a photo
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getTimelineHiddenScope (album)':
    REASON.notAPhotoFact,
  //   the three request paths (Space update cover, getSpaceAssetFaces, createSpaceAssetFace) follow it with
  //   privateAssetHidden / requireAssetNotPrivateFor and the same answer; processSpaceFaceMatch (job) needs private
  //   photos
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.isAssetInSpace (album, album_asset, asset, shared_space_asset)':
    REASON.callerChecks,
  //   every caller checks the face's photo: getSpacePersonThumbnail serves a stand-in after privateAssetHidden,
  //   updateSpacePerson refuses a private face (privateAssetHidden), and the merge cover pick is a stored choice whose
  //   stand-in is chosen at read time
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.isFaceInSpace (album, album_asset, asset, asset_face, shared_space_asset)':
    REASON.callerChecks,
  //   no caller in src (grep)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.isPersonFaceAssigned (shared_space_person, shared_space_person_face)':
    REASON.unused,
  //   validity of the stored representative in the back-to-automatic edit, the cover job and the repair job; stored
  //   choices follow the stand-in rule
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.isSpacePersonRepresentativeFaceValid (asset, asset_face, shared_space_asset, shared_space_person, shared_space_person_face)':
    REASON.write,
  //   names, links, counts of albums and settings: no fact about a photo
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.isUploaderWithholdingNames (asset)':
    REASON.notAPhotoFact,
  //   Space bookkeeping on removal, unlink, delete, merge and person edits: acts on every face/photo of the person or
  //   Space, private ones included (leaving them would orphan rows), and returns no photo to the caller; the user-
  //   facing entry points gate their ids first (removeAssets: withoutPrivateHidden; face ids: isFaceAssignableInSpace)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.lockSpacePeopleForMerge (shared_space_person)':
    REASON.write,
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.mergeSpacePersonProfile (shared_space_person)':
    REASON.write,
  //   no caller in src (grep)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.reassignPersonFaces (shared_space_person_face)':
    REASON.unused,
  //   Space bookkeeping on removal, unlink, delete, merge and person edits: acts on every face/photo of the person or
  //   Space, private ones included (leaving them would orphan rows), and returns no photo to the caller; the user-
  //   facing entry points gate their ids first (removeAssets: withoutPrivateHidden; face ids: isFaceAssignableInSpace)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.reassignPersonFacesSafe (shared_space_person_face)':
    REASON.write,
  //   Space face matching, dedup, suggestion scans, identity reconciliation, metadata backfill, recounts and the admin
  //   people reset (SharedSpaceService/FaceSuggestionService/PersonService/FaceIdentityMaintenanceService
  //   @OnJob/@OnEvent handlers and helpers called only from them): private photos are processed like any other; every
  //   read of the result (Space people, faces, counts, covers) applies the check (spacePersonNotOnlyPrivate,
  //   hiddenSpacePersonCounts, stand-ins)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.reconcileAlbumGrants (album)': REASON.processing,
  //   Space face matching, dedup, suggestion scans, identity reconciliation, metadata backfill, recounts and the admin
  //   people reset (SharedSpaceService/FaceSuggestionService/PersonService/FaceIdentityMaintenanceService
  //   @OnJob/@OnEvent handlers and helpers called only from them): private photos are processed like any other; every
  //   read of the result (Space people, faces, counts, covers) applies the check (spacePersonNotOnlyPrivate,
  //   hiddenSpacePersonCounts, stand-ins)
  //   also on Space person edits through recountPersons (SharedSpaceService), which store the counts only
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.recountPersonsLocked (asset, asset_face, shared_space_person, shared_space_person_face)':
    REASON.processing,
  //   Space bookkeeping on removal, unlink, delete, merge and person edits: acts on every face/photo of the person or
  //   Space, private ones included (leaving them would orphan rows), and returns no photo to the caller; the user-
  //   facing entry points gate their ids first (removeAssets: withoutPrivateHidden; face ids: isFaceAssignableInSpace)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.remove (shared_space)': REASON.write,
  //   SharedSpaceService.removeAssets passes only withoutPrivateHidden ids (the expanded stack included); returns the
  //   removed ids among those
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.removeAssets (shared_space_asset)': REASON.write,
  //   attach/detach/delete-face paths, after isFaceAssignableInSpace / isFaceReachableInSpace refuse a face the caller
  //   cannot see; also processSpaceFaceMatch (job)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.removePersonFace (shared_space_person_face)':
    REASON.callerChecks,
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.removePersonFaceAssignmentsForSpaceFace (shared_space_person, shared_space_person_face)':
    REASON.callerChecks,
  //   Space bookkeeping on removal, unlink, delete, merge and person edits: acts on every face/photo of the person or
  //   Space, private ones included (leaving them would orphan rows), and returns no photo to the caller; the user-
  //   facing entry points gate their ids first (removeAssets: withoutPrivateHidden; face ids: isFaceAssignableInSpace)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.removePersonFacesByAssetIds (asset_face, shared_space_person, shared_space_person_face)':
    REASON.write,
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.removePersonFacesByLibrary (asset, asset_face, shared_space_asset, shared_space_person, shared_space_person_face)':
    REASON.write,
  //   Space face matching, dedup, suggestion scans, identity reconciliation, metadata backfill, recounts and the admin
  //   people reset (SharedSpaceService/FaceSuggestionService/PersonService/FaceIdentityMaintenanceService
  //   @OnJob/@OnEvent handlers and helpers called only from them): private photos are processed like any other; every
  //   read of the result (Space people, faces, counts, covers) applies the check (spacePersonNotOnlyPrivate,
  //   hiddenSpacePersonCounts, stand-ins)
  //   also on a person merge (IdentityMergePropagationService), which stores the repaired choice only
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.repairOrphanedRepresentativeFaces (face_search, shared_space_person, shared_space_person_face)':
    REASON.processing,
  //   Space bookkeeping on removal, unlink, delete, merge and person edits: acts on every face/photo of the person or
  //   Space, private ones included (leaving them would orphan rows), and returns no photo to the caller; the user-
  //   facing entry points gate their ids first (removeAssets: withoutPrivateHidden; face ids: isFaceAssignableInSpace)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.tombstoneContributionsForUnlink (album_space_asset)':
    REASON.write,
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.update (shared_space)': REASON.write,
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.updatePerson (shared_space_person)': REASON.write,
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.updateSpacePersonIdentity (shared_space_person)':
    REASON.write,
  //   local closure inside addPersonFaces (the transaction body), not a method; addPersonFaces is called from face
  //   matching and attach paths gated above
  'src/repositories/shared-space.repository.ts::insert (shared_space_person)': REASON.fragment,
  //   the bodies of emit*AssetVisibilityPurge (AssetVisibilityTransitionService side effects of a visibility change
  //   to Locked/Hidden) and of PrivateModeRepository.markPrivate: write the sync tombstones for those photos; return
  //   nothing to a user
  'src/repositories/shared-space.repository.ts::purgeSpaceAlbumAssetEdges (album_asset, album_space_asset)':
    REASON.processing,
  'src/repositories/shared-space.repository.ts::purgeSpaceAssetEdges (shared_space_asset)': REASON.processing,
  'src/repositories/shared-space.repository.ts::purgeSpaceLibraryAssetEdges (asset)': REASON.processing,

  // src/repositories/stack.repository.ts
  //   StackService.delete after requireAccess(StackDelete) (stack.service.ts:82); AssetService copy/delete on checked
  //   ids (asset.service.ts:375, 466)
  'src/repositories/stack.repository.ts::StackRepository.delete (stack)': REASON.write,
  //   StackService.deleteAll on ids from checkAccess(StackDelete) (stack.service.ts:89)
  'src/repositories/stack.repository.ts::StackRepository.deleteAll (stack)': REASON.write,
  //   StackService.removeAsset through stackForAssetRemoval: privateAssetHidden first, so a hidden photo is not in the
  //   stack; GalleryStackService.onAssetsTrash event (processing)
  'src/repositories/stack.repository.ts::StackRepository.getForAssetRemoval (asset, stack)': REASON.checkedIds,
  //   AssetService.copy after requireAccess(AssetCopy) (asset.service.ts:374)
  'src/repositories/stack.repository.ts::StackRepository.merge (asset)': REASON.write,

  // src/repositories/storage-migration.repository.ts
  //   admin-only storage migration estimate (storage-migration.service.ts:53, 83; controller admin: true): file counts
  //   over the server
  'src/repositories/storage-migration.repository.ts::StorageMigrationRepository.getFileCounts (asset, asset_data_saver_video, asset_face_video_frame, asset_file, asset_spatial_scene, person)':
    REASON.notAPhotoFact,
  //   admin-only storage migration estimate (storage-migration.service.ts:54): a byte total over the server
  'src/repositories/storage-migration.repository.ts::StorageMigrationRepository.getOriginalsSizeEstimate (asset, asset_exif)':
    REASON.notAPhotoFact,
  //   storage-usage.ts:66: a yes/no on whether a library prefix holds other owners files, for the byte total
  'src/repositories/storage-migration.repository.ts::StorageMigrationRepository.hasOtherOwnerFilesUnderPrefix (asset, asset_file)':
    REASON.notAPhotoFact,
  //   storage-template-s3.service.ts:58: a yes/no over the server
  'src/repositories/storage-migration.repository.ts::StorageMigrationRepository.hasS3Originals (asset)':
    REASON.notAPhotoFact,
  //   storage migration job (storage-migration.service.ts:317, 402): a file's external library, to choose its target,
  //   and whether another photo still names a library file before its source is deleted
  'src/repositories/storage-migration.repository.ts::StorageMigrationRepository.getExternalLibrary (asset, asset_file)':
    REASON.processing,
  'src/repositories/storage-migration.repository.ts::StorageMigrationRepository.isLibraryFileInUse (asset, asset_file)':
    REASON.processing,
  //   storage migration job (storage-migration.service.ts): moves files between disk and S3, nothing returned to a
  //   user
  'src/repositories/storage-migration.repository.ts::StorageMigrationRepository.streamAssetFiles (asset, asset_file)':
    REASON.processing,
  'src/repositories/storage-migration.repository.ts::StorageMigrationRepository.streamDataSaverVideos (asset_data_saver_video)':
    REASON.processing,
  'src/repositories/storage-migration.repository.ts::StorageMigrationRepository.streamDepthMaps (asset_spatial_scene)':
    REASON.processing,
  'src/repositories/storage-migration.repository.ts::StorageMigrationRepository.streamEncodedVideos (asset, asset_file)':
    REASON.processing,
  'src/repositories/storage-migration.repository.ts::StorageMigrationRepository.streamOriginals (asset)':
    REASON.processing,
  'src/repositories/storage-migration.repository.ts::StorageMigrationRepository.streamPersonThumbnails (person)':
    REASON.processing,
  'src/repositories/storage-migration.repository.ts::StorageMigrationRepository.streamVideoFaceFrames (asset_face_video_frame)':
    REASON.processing,
  //   storage migration job and its admin rollback (storage-migration.service.ts): moves files between disk and S3,
  //   nothing returned to a user
  'src/repositories/storage-migration.repository.ts::StorageMigrationRepository.updateAssetEncodedVideoPath (asset_file)':
    REASON.processing,
  'src/repositories/storage-migration.repository.ts::StorageMigrationRepository.updateAssetFilePath (asset_file)':
    REASON.processing,
  'src/repositories/storage-migration.repository.ts::StorageMigrationRepository.updateAssetOriginalPath (asset)':
    REASON.processing,
  'src/repositories/storage-migration.repository.ts::StorageMigrationRepository.updateDataSaverVideoPath (asset_data_saver_video)':
    REASON.processing,
  'src/repositories/storage-migration.repository.ts::StorageMigrationRepository.updateDepthMapPath (asset_spatial_scene)':
    REASON.processing,
  'src/repositories/storage-migration.repository.ts::StorageMigrationRepository.updatePersonThumbnailPath (person)':
    REASON.processing,
  'src/repositories/storage-migration.repository.ts::StorageMigrationRepository.updateVideoFaceFramePath (asset_face_video_frame)':
    REASON.processing,

  // src/repositories/sync.repository.ts
  //   AuditTableCleanup job (sync.service.ts:216-235): prunes old tombstones, returns nothing
  'src/repositories/sync.repository.ts::AlbumToAssetSync.cleanupAuditTable (album_asset_audit)': REASON.processing,
  //   link tombstones (album_asset_audit) of the user's albums, sent for a Locked photo's link the same way; the
  //   second arm, albumPrivateDeleteArm, is listed under private-sync.ts
  'src/repositories/sync.repository.ts::AlbumToAssetSync.getDeletes (album_asset_audit)': REASON.likeLocked,
  //   AuditTableCleanup job (sync.service.ts:216-235): prunes old tombstones, returns nothing
  'src/repositories/sync.repository.ts::AssetEditSync.cleanupAuditTable (asset_edit_audit)': REASON.processing,
  //   owner-only stream (asset.ownerId = the syncing user): the owner's own phones get these rows for their Locked
  //   photos too; for a private photo the asset row itself goes as hidden (privateOwnerSyncAsset), so no app draws it
  'src/repositories/sync.repository.ts::AssetEditSync.getDeletes (asset, asset_edit_audit)': REASON.likeLocked,
  'src/repositories/sync.repository.ts::AssetEditSync.getUpserts (asset, asset_edit)': REASON.likeLocked,
  'src/repositories/sync.repository.ts::AssetExifSync.getUpserts (asset, asset_exif)': REASON.likeLocked,
  //   AuditTableCleanup job (sync.service.ts:216-235): prunes old tombstones, returns nothing
  'src/repositories/sync.repository.ts::AssetFaceSync.cleanupAuditTable (asset_face_audit)': REASON.processing,
  //   owner-only stream (asset.ownerId = the syncing user): the owner's own phones get these rows for their Locked
  //   photos too; for a private photo the asset row itself goes as hidden (privateOwnerSyncAsset), so no app draws it
  'src/repositories/sync.repository.ts::AssetFaceSync.getDeletesV2 (asset, asset_face_audit)': REASON.likeLocked,
  //   cluster-group face deletes, unfiltered by visibility upstream, so a face deleted on another owner's Locked photo
  //   goes the same way; a delete carries only the audit id and the face id. The upserts (getUpsertsV3) do filter:
  //   syncNotPrivateUnlessOwn
  'src/repositories/sync.repository.ts::AssetFaceSync.getDeletesV3 (asset, asset_face_audit)': REASON.likeLocked,
  //   owner-only stream (asset.ownerId = the syncing user): the owner's own phones get these rows for their Locked
  //   photos too; for a private photo the asset row itself goes as hidden (privateOwnerSyncAsset), so no app draws it
  'src/repositories/sync.repository.ts::AssetFaceSync.getUpsertsV2 (asset, asset_face)': REASON.likeLocked,
  //   AuditTableCleanup job (sync.service.ts:216-235): prunes old tombstones, returns nothing
  'src/repositories/sync.repository.ts::AssetMetadataSync.cleanupAuditTable (asset_metadata_audit)': REASON.processing,
  //   owner-only stream (asset.ownerId = the syncing user): the owner's own phones get these rows for their Locked
  //   photos too; for a private photo the asset row itself goes as hidden (privateOwnerSyncAsset), so no app draws it
  'src/repositories/sync.repository.ts::AssetMetadataSync.getDeletes (asset, asset_metadata_audit)': REASON.likeLocked,
  'src/repositories/sync.repository.ts::AssetMetadataSync.getUpserts (asset, asset_metadata)': REASON.likeLocked,
  //   AuditTableCleanup job (sync.service.ts:216-235): prunes old tombstones, returns nothing
  'src/repositories/sync.repository.ts::AssetOcrSync.cleanupAuditTable (asset_ocr_audit)': REASON.processing,
  //   owner-only stream (asset.ownerId = the syncing user): the owner's own phones get these rows for their Locked
  //   photos too; for a private photo the asset row itself goes as hidden (privateOwnerSyncAsset), so no app draws it
  'src/repositories/sync.repository.ts::AssetOcrSync.getDeletes (asset, asset_ocr_audit)': REASON.likeLocked,
  'src/repositories/sync.repository.ts::AssetOcrSync.getUpserts (asset, asset_ocr)': REASON.likeLocked,
  //   AuditTableCleanup job (sync.service.ts:216-235): prunes old tombstones, returns nothing
  'src/repositories/sync.repository.ts::AssetSync.cleanupAuditTable (asset_audit)': REASON.processing,
  //   owner-only tombstones (asset_audit.ownerId = the syncing user): the ids of the owner's own deleted photos, Locked
  //   ones included
  'src/repositories/sync.repository.ts::AssetSync.getDeletes (asset_audit)': REASON.likeLocked,
  //   AuditTableCleanup job (sync.service.ts:216-235): prunes old tombstones, returns nothing
  'src/repositories/sync.repository.ts::MemoryToAssetSync.cleanupAuditTable (memory_asset_audit)': REASON.processing,
  //   owner-only (memories the syncing user owns): the design's owner streams send MemoryToAssetSync rows for a private
  //   photo unchanged, as for a Locked one; the asset row itself goes as hidden (privateOwnerSyncAsset)
  'src/repositories/sync.repository.ts::MemoryToAssetSync.getDeletes (memory_asset_audit)': REASON.likeLocked,
  //   upstream method; SyncService reads getUpsertsForTypes (sync.service.ts:784, 801)
  'src/repositories/sync.repository.ts::MemoryToAssetSync.getUpserts (memory_asset)': REASON.unused,
  //   owner-only (memories the syncing user owns): the design's owner streams send MemoryToAssetSync rows for a private
  //   photo unchanged, as for a Locked one; the asset row itself goes as hidden (privateOwnerSyncAsset)
  'src/repositories/sync.repository.ts::MemoryToAssetSync.getUpsertsForTypes (memory_asset)': REASON.likeLocked,
  //   upstream method; SyncService reads getUpsertsForTypes (sync.service.ts:784, 801)
  'src/repositories/sync.repository.ts::MemoryToAssetSync.getUpsertsV1 (memory_asset)': REASON.unused,
  //   partners' asset tombstones (asset_audit), sent for a deleted Locked photo the same way; the second arm,
  //   partnerPrivateDeleteArm, is listed under private-sync.ts
  'src/repositories/sync.repository.ts::PartnerAssetsSync.getDeletes (asset_audit)': REASON.likeLocked,
  //   owner-only (person.ownerId): the stored faceAssetId, kept as chosen; the design ("Counts and covers") has
  //   PeopleV1 keep it and the phone ask the server for the picture, which serves the stand-in, as for a Locked cover
  'src/repositories/sync.repository.ts::PersonSync.getUpserts (person)': REASON.likeLocked,

  // src/repositories/tag.repository.ts
  //   TagService.bulkUntagAssets on ids from checkAccess(AssetUpdate), narrowed by private mode
  //   (tag.service.ts:132-138)
  'src/repositories/tag.repository.ts::TagRepository.deleteAssetIds (tag_asset)': REASON.write,
  //   tag cleanup job (tag.service.ts:207)
  'src/repositories/tag.repository.ts::TagRepository.deleteEmptyTags (tag_asset)': REASON.processing,
  //   the bulk helper behind TagService.addAssets/removeAssets (asset.util.ts:42, 85): its "already in it" answer is
  //   narrowed by withoutPrivateHidden, so a hidden photo answers as absent
  'src/repositories/tag.repository.ts::TagRepository.getAssetIds (tag_asset)': REASON.checkedIds,
  //   TagService rename/remove (tag.service.ts:85, 105) after TagUpdate/TagDelete access: ids only queue sidecar re-
  //   sync of the tagged photos, nothing returned
  'src/repositories/tag.repository.ts::TagRepository.getAssetIdsByTagId (tag_asset)': REASON.processing,
  //   TagService.getAllForAssets after requireAccess(AssetUpdate, assetIds) (tag.service.ts:41-43)
  'src/repositories/tag.repository.ts::TagRepository.getIdsForAssets (tag_asset)': REASON.checkedIds,
  //   asset.util.ts:110 removeAssets on ids that passed the access check and withoutPrivateHidden; returns nothing
  'src/repositories/tag.repository.ts::TagRepository.removeAssetIds (tag_asset)': REASON.write,
  //   DuplicateService resolve on checked ids (duplicate.service.ts:223) and the metadata tag job
  //   (metadata.service.ts:689)
  'src/repositories/tag.repository.ts::TagRepository.replaceAssetTags (tag_asset)': REASON.write,

  // src/repositories/trash.repository.ts
  //   TrashService.handleEmptyTrash job (trash.service.ts:68)
  'src/repositories/trash.repository.ts::TrashRepository.getDeletedIds (asset)': REASON.processing,
  //   TrashService.restoreAssets after requireAccess(AssetDelete, ids), narrowed by private mode
  //   (trash.service.ts:21-22)
  'src/repositories/trash.repository.ts::TrashRepository.restoreAll (asset)': REASON.write,

  // src/repositories/user.repository.ts
  //   ServerService.getStatistics (admin server stats): per-user counts leave out only Hidden, so Locked photos count;
  //   design: 'the admin's per-user counts include them, as the admin can count the Locked Folder'
  'src/repositories/user.repository.ts::UserRepository.getUserStats (asset, asset_exif)': REASON.likeLocked,
  //   GalleryBaseService.syncUsage (user/admin usage sync job paths) and AuthService.syncOAuthClaims: sums file sizes
  //   into user.quotaUsageInBytes; private photos take storage like any other
  'src/repositories/user.repository.ts::UserRepository.syncUsage (asset, asset_exif, asset_upload)':
    REASON.notAPhotoFact,

  // src/repositories/video-stream.repository.ts
  //   TranscodingService microservice handlers (HlsSessionEnd, HlsHeartbeat, session start, expiry sweep); nothing
  //   returned to a user
  'src/repositories/video-stream.repository.ts::VideoStreamRepository.deleteSession (video_stream_session)':
    REASON.processing,
  'src/repositories/video-stream.repository.ts::VideoStreamRepository.extendSession (video_stream_session)':
    REASON.processing,
  'src/repositories/video-stream.repository.ts::VideoStreamRepository.getExpiredSessions (asset, video_stream_session)':
    REASON.processing,
  //   HlsService (main playlist, media playlist, segment) after requireAccess(AssetView, [assetId]) on every request,
  //   so a stream stops at the next request once the photo is hidden
  'src/repositories/video-stream.repository.ts::VideoStreamRepository.getForMainPlaylist (asset, asset_exif)':
    REASON.checkedIds,
  'src/repositories/video-stream.repository.ts::VideoStreamRepository.getForMediaPlaylist (asset, asset_exif, video_stream_session)':
    REASON.checkedIds,
  //   TranscodingService microservice handlers (HlsSessionEnd, HlsHeartbeat, session start, expiry sweep); nothing
  //   returned to a user
  'src/repositories/video-stream.repository.ts::VideoStreamRepository.getForTranscoding (asset, asset_audio, asset_exif)':
    REASON.processing,
  //   HlsService (main playlist, media playlist, segment) after requireAccess(AssetView, [assetId]) on every request,
  //   so a stream stops at the next request once the photo is hidden
  'src/repositories/video-stream.repository.ts::VideoStreamRepository.getSession (video_stream_session)':
    REASON.checkedIds,

  // src/repositories/workflow.repository.ts
  //   WorkflowExecutionService.onAssetTrigger (@OnJob WorkflowAssetTrigger) reads the photo that triggered its owner's
  //   workflow; the run's AuthDto carries only that id in workflowAssetIds, so anything further it asks for goes
  //   through the check
  'src/repositories/workflow.repository.ts::WorkflowRepository.getForAssetV1 (asset, asset_exif, asset_ocr)':
    REASON.processing,

  // src/schema/functions.ts
  //   trigger bodies: the database runs them on a write; nothing returned to a user
  'src/schema/functions.ts::<module> (album, asset, asset_edit, person)': REASON.processing,

  // src/schema/gallery-functions.ts
  //   trigger bodies: the database runs them on a write; nothing returned to a user
  'src/schema/gallery-functions.ts::<module> (album, asset_favorite, shared_space)': REASON.processing,

  // src/schema/gallery-private-functions.ts
  //   trigger bodies: the database runs them on a write; nothing returned to a user
  'src/schema/gallery-private-functions.ts::<module> (album_asset, album_space_asset, asset, asset_private, shared_space_asset)':
    REASON.processing,

  // src/schema/gallery-space-people-functions.ts
  //   trigger bodies: the database runs them on a write; nothing returned to a user
  'src/schema/gallery-space-people-functions.ts::<module> (shared_space, shared_space_person)': REASON.processing,

  // src/schema/migrations-gallery/1775100000000-DropSpacePersonThumbnailPath.ts
  //   a migration: the server changing its own schema and data, nothing returned to a user
  'src/schema/migrations-gallery/1775100000000-DropSpacePersonThumbnailPath.ts::up (shared_space_person)':
    REASON.processing,

  // src/schema/migrations-gallery/1777000000000-AddSpacePersonCounts.ts
  //   a migration: the server changing its own schema and data, nothing returned to a user
  'src/schema/migrations-gallery/1777000000000-AddSpacePersonCounts.ts::up (asset_face, shared_space_person_face)':
    REASON.processing,

  // src/schema/migrations-gallery/1778100000000-SharedSpaceAuditTables.ts
  //   a migration: the server changing its own schema and data, nothing returned to a user
  'src/schema/migrations-gallery/1778100000000-SharedSpaceAuditTables.ts::up (shared_space)': REASON.processing,

  // src/schema/migrations-gallery/1778200000000-LibraryAuditTables.ts
  //   a migration: the server changing its own schema and data, nothing returned to a user
  'src/schema/migrations-gallery/1778200000000-LibraryAuditTables.ts::up (shared_space)': REASON.processing,

  // src/schema/migrations-gallery/1779100000000-AddSharedSpaceAlbumCreateSideTriggers.ts
  //   a migration: the server changing its own schema and data, nothing returned to a user
  'src/schema/migrations-gallery/1779100000000-AddSharedSpaceAlbumCreateSideTriggers.ts::up (album, shared_space)':
    REASON.processing,

  // src/schema/migrations-gallery/1779200000000-AddSharedSpaceAlbumDeleteSideTriggers.ts
  //   a migration: the server changing its own schema and data, nothing returned to a user
  'src/schema/migrations-gallery/1779200000000-AddSharedSpaceAlbumDeleteSideTriggers.ts::up (shared_space)':
    REASON.processing,

  // src/schema/migrations-gallery/1779300000000-FixUserHasAlbumPathSoftDeleted.ts
  //   a migration: the server changing its own schema and data, nothing returned to a user
  'src/schema/migrations-gallery/1779300000000-FixUserHasAlbumPathSoftDeleted.ts::down (album, shared_space)':
    REASON.processing,
  'src/schema/migrations-gallery/1779300000000-FixUserHasAlbumPathSoftDeleted.ts::up (album, shared_space)':
    REASON.processing,

  // src/schema/migrations-gallery/1790900000000-SplitSharedPersonGroups.ts
  //   a migration: the server changing its own schema and data, nothing returned to a user
  'src/schema/migrations-gallery/1790900000000-SplitSharedPersonGroups.ts::<module> (asset, asset_face, person, person_group_split_person)':
    REASON.processing,
  'src/schema/migrations-gallery/1790900000000-SplitSharedPersonGroups.ts::down (person_group_split_person)':
    REASON.processing,

  // src/schema/migrations-gallery/1791000000000-RepointFaceReviewToPersonGroup.ts
  //   a migration: the server changing its own schema and data, nothing returned to a user
  'src/schema/migrations-gallery/1791000000000-RepointFaceReviewToPersonGroup.ts::up (person)': REASON.processing,

  // src/schema/migrations-gallery/1794000000000-AddAssetFavoriteTables.ts
  //   a migration: the server changing its own schema and data, nothing returned to a user
  'src/schema/migrations-gallery/1794000000000-AddAssetFavoriteTables.ts::up (asset)': REASON.processing,

  // src/schema/migrations-gallery/1794100000000-DropAssetIsFavoriteColumn.ts
  //   a migration: the server changing its own schema and data, nothing returned to a user
  'src/schema/migrations-gallery/1794100000000-DropAssetIsFavoriteColumn.ts::down (asset_favorite)': REASON.processing,

  // src/schema/migrations-gallery/1798100000000-AddAssetFaceCreatorTable.ts
  //   a migration: the server changing its own schema and data, nothing returned to a user
  'src/schema/migrations-gallery/1798100000000-AddAssetFaceCreatorTable.ts::down (asset_face_creator)':
    REASON.processing,
  'src/schema/migrations-gallery/1798100000000-AddAssetFaceCreatorTable.ts::up (asset_face)': REASON.processing,

  // src/schema/migrations-gallery/1798500000000-AddAssetJobStatusGalleryTable.ts
  //   a migration: the server changing its own schema and data, nothing returned to a user
  'src/schema/migrations-gallery/1798500000000-AddAssetJobStatusGalleryTable.ts::down (asset_job_status_gallery)':
    REASON.processing,
  'src/schema/migrations-gallery/1798500000000-AddAssetJobStatusGalleryTable.ts::up (asset_job_status)':
    REASON.processing,

  // src/schema/migrations-gallery/1798600000000-AddPersonIdentityTable.ts
  //   a migration: the server changing its own schema and data, nothing returned to a user
  'src/schema/migrations-gallery/1798600000000-AddPersonIdentityTable.ts::up (person)': REASON.processing,

  // src/schema/migrations-gallery/1798700000000-AddPersonPetTable.ts
  //   a migration: the server changing its own schema and data, nothing returned to a user
  'src/schema/migrations-gallery/1798700000000-AddPersonPetTable.ts::up (person)': REASON.processing,

  // src/schema/migrations-gallery/1798800000000-RestoreAssetIsFavoriteProjection.ts
  //   a migration: the server changing its own schema and data, nothing returned to a user
  'src/schema/migrations-gallery/1798800000000-RestoreAssetIsFavoriteProjection.ts::up (asset_favorite)':
    REASON.processing,

  // src/schema/migrations-gallery/1798900000000-MoveVideoTrimToSidecar.ts
  //   a migration: the server changing its own schema and data, nothing returned to a user
  'src/schema/migrations-gallery/1798900000000-MoveVideoTrimToSidecar.ts::down (asset, asset_video_trim)':
    REASON.processing,
  'src/schema/migrations-gallery/1798900000000-MoveVideoTrimToSidecar.ts::up (asset, asset_edit, asset_video_trim)':
    REASON.processing,

  // src/schema/migrations-gallery/1799000000000-AddAssetImageAdjustTable.ts
  //   a migration: the server changing its own schema and data, nothing returned to a user
  'src/schema/migrations-gallery/1799000000000-AddAssetImageAdjustTable.ts::down (asset_edit, asset_file, asset_image_adjust)':
    REASON.processing,
  'src/schema/migrations-gallery/1799000000000-AddAssetImageAdjustTable.ts::up (asset_edit, asset_image_adjust)':
    REASON.processing,

  // src/schema/migrations-gallery/1801200000000-AddPersonCoverTables.ts
  //   a migration: the server changing its own schema and data, nothing returned to a user
  'src/schema/migrations-gallery/1801200000000-AddPersonCoverTables.ts::up (person)': REASON.processing,

  // src/schema/migrations-gallery/1801400000000-AddSpacePersonMetadataAuthor.ts
  //   a migration: the server changing its own schema and data, nothing returned to a user
  'src/schema/migrations-gallery/1801400000000-AddSpacePersonMetadataAuthor.ts::up (shared_space_activity)':
    REASON.processing,

  // src/schema/migrations-gallery/1801500000000-AddSpacePeopleSync.ts
  //   a migration: the server changing its own schema and data, nothing returned to a user
  'src/schema/migrations-gallery/1801500000000-AddSpacePeopleSync.ts::up (shared_space, shared_space_person)':
    REASON.processing,

  // src/schema/migrations-gallery/1801650000000-RestoreSpacePersonMetadataAuthors.ts
  //   a migration: the server changing its own schema and data, nothing returned to a user
  'src/schema/migrations-gallery/1801650000000-RestoreSpacePersonMetadataAuthors.ts::up (person, shared_space_activity, shared_space_person)':
    REASON.processing,

  // src/schema/migrations-gallery/1802400000000-AddPrivateMode.ts
  //   a migration: the server changing its own schema and data, nothing returned to a user
  'src/schema/migrations-gallery/1802400000000-AddPrivateMode.ts::down (asset, asset_private)': REASON.processing,
  'src/schema/migrations-gallery/1802400000000-AddPrivateMode.ts::up (asset, asset_private)': REASON.processing,

  // src/schema/migrations-gallery/1802410000000-AddPrivateStandInTouch.ts
  //   a migration: the server changing its own schema and data, nothing returned to a user
  'src/schema/migrations-gallery/1802410000000-AddPrivateStandInTouch.ts::up (album_asset, album_space_asset, asset, asset_private, shared_space_asset)':
    REASON.processing,

  // src/schema/migrations-gallery/1802420000000-SkipLockedPrivateStandInMembers.ts
  //   a migration: the server changing its own schema and data, nothing returned to a user
  'src/schema/migrations-gallery/1802420000000-SkipLockedPrivateStandInMembers.ts::down (album_asset, album_space_asset, asset, asset_private, shared_space_asset)':
    REASON.processing,
  'src/schema/migrations-gallery/1802420000000-SkipLockedPrivateStandInMembers.ts::up (album_asset, album_space_asset, asset, asset_private, shared_space_asset)':
    REASON.processing,

  // src/schema/migrations/1752161055254-AddActivityAssetFk.ts
  //   a migration: the server changing its own schema and data, nothing returned to a user
  'src/schema/migrations/1752161055254-AddActivityAssetFk.ts::up (activity)': REASON.processing,

  // src/schema/migrations/1752267649968-StandardizeNames.ts
  //   a migration: the server changing its own schema and data, nothing returned to a user
  'src/schema/migrations/1752267649968-StandardizeNames.ts::up (album)': REASON.processing,

  // src/schema/migrations/1761755618862-FixColumnNames.ts
  //   a migration: the server changing its own schema and data, nothing returned to a user
  'src/schema/migrations/1761755618862-FixColumnNames.ts::up (album)': REASON.processing,

  // src/schema/migrations/1764483051488-OCRBigramsForCJK.ts
  //   a migration: the server changing its own schema and data, nothing returned to a user
  'src/schema/migrations/1764483051488-OCRBigramsForCJK.ts::up (asset_ocr)': REASON.processing,

  // src/schema/migrations/1764698859174-SidecarInAssetFile.ts
  //   a migration: the server changing its own schema and data, nothing returned to a user
  'src/schema/migrations/1764698859174-SidecarInAssetFile.ts::down (asset_file)': REASON.processing,
  'src/schema/migrations/1764698859174-SidecarInAssetFile.ts::up (asset)': REASON.processing,

  // src/schema/migrations/1768336661963-AddAssetWidthHeight.ts
  //   a migration: the server changing its own schema and data, nothing returned to a user
  'src/schema/migrations/1768336661963-AddAssetWidthHeight.ts::up (asset_exif)': REASON.processing,

  // src/schema/migrations/1768757482271-SwitchToIsEdited.ts
  //   a migration: the server changing its own schema and data, nothing returned to a user
  'src/schema/migrations/1768757482271-SwitchToIsEdited.ts::up (asset_edit)': REASON.processing,

  // src/schema/migrations/1769105700133-AddAssetEditSequence.ts
  //   a migration: the server changing its own schema and data, nothing returned to a user
  'src/schema/migrations/1769105700133-AddAssetEditSequence.ts::up (asset_edit)': REASON.processing,

  // src/schema/migrations/1772129818245-FixStupidWhiteSpace.ts
  //   a migration: the server changing its own schema and data, nothing returned to a user
  'src/schema/migrations/1772129818245-FixStupidWhiteSpace.ts::down (asset_edit)': REASON.processing,
  'src/schema/migrations/1772129818245-FixStupidWhiteSpace.ts::up (asset_edit)': REASON.processing,

  // src/schema/migrations/1773242919341-EncodedVideoAssetFiles.ts
  //   a migration: the server changing its own schema and data, nothing returned to a user
  'src/schema/migrations/1773242919341-EncodedVideoAssetFiles.ts::down (asset_file)': REASON.processing,
  'src/schema/migrations/1773242919341-EncodedVideoAssetFiles.ts::up (asset)': REASON.processing,

  // src/schema/migrations/1773956345315-DuplicateSharedLinkAssets.ts
  //   a migration: the server changing its own schema and data, nothing returned to a user
  'src/schema/migrations/1773956345315-DuplicateSharedLinkAssets.ts::up (shared_link_asset)': REASON.processing,

  // src/schema/migrations/1776848612954-MigrateAlbumOwnerIdToAlbumUser.ts
  //   a migration: the server changing its own schema and data, nothing returned to a user
  'src/schema/migrations/1776848612954-MigrateAlbumOwnerIdToAlbumUser.ts::down (album)': REASON.processing,
  'src/schema/migrations/1776848612954-MigrateAlbumOwnerIdToAlbumUser.ts::up (album)': REASON.processing,

  // src/schema/migrations/1780435471692-DeleteMismatchedAssetFaces.ts
  //   a migration: the server changing its own schema and data, nothing returned to a user
  'src/schema/migrations/1780435471692-DeleteMismatchedAssetFaces.ts::up (asset_face)': REASON.processing,

  // src/schema/migrations/1780592071031-AssetOcrSync.ts
  //   a migration: the server changing its own schema and data, nothing returned to a user
  'src/schema/migrations/1780592071031-AssetOcrSync.ts::down (asset_edit)': REASON.processing,
  'src/schema/migrations/1780592071031-AssetOcrSync.ts::up (asset_edit)': REASON.processing,

  // src/schema/migrations/1786385711807-AlbumOwnerDeleteTrigger.ts
  //   a migration: the server changing its own schema and data, nothing returned to a user
  'src/schema/migrations/1786385711807-AlbumOwnerDeleteTrigger.ts::up (album)': REASON.processing,

  // src/schema/migrations/1787148183729-ClusterGroups.ts
  //   a migration: the server changing its own schema and data, nothing returned to a user
  'src/schema/migrations/1787148183729-ClusterGroups.ts::down (person)': REASON.processing,
  'src/schema/migrations/1787148183729-ClusterGroups.ts::up (person)': REASON.processing,

  // src/schema/migrations/1787148183730-DeleteMismatchedMemoryAssets.ts
  //   a migration: the server changing its own schema and data, nothing returned to a user
  'src/schema/migrations/1787148183730-DeleteMismatchedMemoryAssets.ts::up (memory_asset)': REASON.processing,

  // src/schema/migrations/1790616293884-PersonSharing.ts
  //   a migration: the server changing its own schema and data, nothing returned to a user
  'src/schema/migrations/1790616293884-PersonSharing.ts::up (person)': REASON.processing,

  // src/schema/migrations/1792213725597-AddAssetFaceAssetState.ts
  //   a migration: the server changing its own schema and data, nothing returned to a user
  'src/schema/migrations/1792213725597-AddAssetFaceAssetState.ts::up (asset)': REASON.processing,

  // src/services/shared-space.service.ts
  //   AlbumAssetsRemove event handler (shared-space.service.ts:5060): Space face projection cleanup
  'src/services/shared-space.service.ts::SharedSpaceService.onAlbumAssetsRemove (album)': REASON.processing,

  // src/utils/database.ts
  //   upstream query helper in database.ts, composed into reads that each apply the check
  'src/utils/database.ts::albumAssets (album_asset)': REASON.fragment,
  'src/utils/database.ts::branchPredicates (ocr_search)': REASON.fragment,
  'src/utils/database.ts::encodedVideoFiles (asset_file)': REASON.fragment,
  'src/utils/database.ts::hasPeople (asset_face)': REASON.fragment,
  'src/utils/database.ts::hasTags (tag_asset)': REASON.fragment,
  'src/utils/database.ts::inSharedAlbum (album, album_asset)': REASON.fragment,
  //   V3 search builder; its only callers (search.repository.ts:737-811) pass the scope from searchScopeV3, whose
  //   ownership predicate ANDs notPrivateFor (viewer-scope.ts:346)
  'src/utils/database.ts::searchAssetBuilder (asset, asset_exif)': REASON.fragment,
  //   legacy builder; each caller adds the check: asset-filter.ts:134-138 notPrivateWhere, shared-
  //   space.repository.ts:2371 notPrivateWhere, smart-facet.repository.ts:941 candidate query with the check
  'src/utils/database.ts::searchAssetBuilderLegacy (asset, asset_exif, asset_file, ocr_search, tag_asset)':
    REASON.fragment,
  //   upstream query helper in database.ts, composed into reads that each apply the check
  'src/utils/database.ts::selectReturnedExifInfo (asset_exif)': REASON.fragment,
  'src/utils/database.ts::tagAssets (tag_asset)': REASON.fragment,
  'src/utils/database.ts::visibleFaces (asset_face)': REASON.fragment,
  'src/utils/database.ts::withCoordinatesFilter (asset_exif)': REASON.fragment,
  'src/utils/database.ts::withEdits (asset_edit)': REASON.fragment,
  'src/utils/database.ts::withExif (asset_exif)': REASON.fragment,
  'src/utils/database.ts::withExifInner (asset_exif)': REASON.fragment,
  'src/utils/database.ts::withFaces (asset_face)': REASON.fragment,
  'src/utils/database.ts::withFacesAndPeople (asset_face, person)': REASON.fragment,
  'src/utils/database.ts::withFilePath (asset_file)': REASON.fragment,
  'src/utils/database.ts::withFiles (asset_file)': REASON.fragment,
  'src/utils/database.ts::withSmartSearch (smart_search)': REASON.fragment,
  'src/utils/database.ts::withTagId (tag_asset)': REASON.fragment,
  'src/utils/database.ts::withTags (tag_asset)': REASON.fragment,

  // src/utils/face-decline-merge.ts
  //   merge bookkeeping: moves verdict/decline rows from the merged-away person or identity to the survivor, every
  //   face included (leaving private ones behind would orphan them); returns nothing
  'src/utils/face-decline-merge.ts::retargetDeclinePersonId (face_repair_decline)': REASON.write,

  // src/utils/face-verdict-merge.ts
  //   merge bookkeeping: moves verdict/decline rows from the merged-away person or identity to the survivor, every
  //   face included (leaving private ones behind would orphan them); returns nothing
  'src/utils/face-verdict-merge.ts::rekeyVerdictIdentity (face_person_verdict)': REASON.write,
  'src/utils/face-verdict-merge.ts::retargetVerdictPersonId (face_person_verdict)': REASON.write,
  'src/utils/face-verdict-merge.ts::retargetVerdictSpacePersonId (face_person_verdict)': REASON.write,

  // src/utils/favorite.ts
  //   favourite flag selection (smart-search.ts:36), composed into reads that apply the check
  'src/utils/favorite.ts::favoriteExistsFor (asset_favorite)': REASON.fragment,

  // src/utils/people-filter.ts
  //   narrows the asset query it is handed by a person/identity/space-person EXISTS; it only removes rows, and its
  //   callers' asset sets carry the check (time-bucket-filter notPrivateWhere, smart-facet candidates, filter-
  //   suggestion buildFilteredAssetIds, search builder via scope.privateViewer)
  'src/utils/people-filter.ts::hasAnyFaceIdentity (asset_face, face_identity_face)': REASON.fragment,
  'src/utils/people-filter.ts::hasAnyPeople (asset_face, face_identity_face, shared_space_person_face)':
    REASON.fragment,
  'src/utils/people-filter.ts::hasAnyPerson (asset_face)': REASON.fragment,
  'src/utils/people-filter.ts::hasAnySpacePerson (asset_face, shared_space_person_face)': REASON.fragment,
  'src/utils/people-filter.ts::hasFaceIdentities (asset_face, face_identity_face)': REASON.fragment,
  'src/utils/people-filter.ts::hasSpacePeople (asset_face, shared_space_person_face)': REASON.fragment,
  'src/utils/people-filter.ts::hasSpacePerson (asset_face, shared_space_person_face)': REASON.fragment,

  // src/utils/shared-space-album-scope.ts
  //   a shared scope predicate or id source (Space/album membership, viewer scope, own-timeline hide rule), composed
  //   into the caller's query; each caller is its own unit in this gate and reaches the check or is classified on its
  //   own (the Space visibility guard pins spaceVisibilityGate beside them)
  'src/utils/shared-space-album-scope.ts::accessibleSpaceAlbums (album)': REASON.fragment,
  'src/utils/shared-space-album-scope.ts::accessibleSpaces (shared_space)': REASON.fragment,
  'src/utils/shared-space-album-scope.ts::accessibleTimelineAssetPredicate (album, album_asset, album_space_asset, asset, shared_space_asset)':
    REASON.fragment,
  'src/utils/shared-space-album-scope.ts::albumConfinedToViewer (shared_space_asset)': REASON.fragment,
  'src/utils/shared-space-album-scope.ts::albumMembership (album_asset, asset)': REASON.fragment,
  'src/utils/shared-space-album-scope.ts::hiddenFromOwnTimeline (album_asset, album_space_asset, shared_space_asset)':
    REASON.fragment,
  'src/utils/shared-space-album-scope.ts::spaceAlbumArm (album, album_asset, album_space_asset)': REASON.fragment,
  'src/utils/shared-space-album-scope.ts::spaceAlbumAssetExistsSql (album, album_asset, album_space_asset)':
    REASON.fragment,
  'src/utils/shared-space-album-scope.ts::spaceAssetIdSource (asset, shared_space_asset)': REASON.fragment,
  'src/utils/shared-space-album-scope.ts::spaceDirectAssetExists (shared_space_asset)': REASON.fragment,
  'src/utils/shared-space-album-scope.ts::spaceLinkedAlbumIds (album)': REASON.fragment,
  'src/utils/shared-space-album-scope.ts::viewerAlbumAssetIds (album, album_asset)': REASON.fragment,
};

/** Columns that point at a photo or a face: a table with one is about a photo. */
const PHOTO_COLUMN =
  /\b(assetId|assetFaceId|faceId|primaryAssetId|livePhotoVideoId|faceAssetId|albumThumbnailAssetId|thumbnailAssetId|representativeFaceId)\b/;

/** Tables whose photo ids sit in a JSON column (an activity's `data`), which no column name gives away. */
const PHOTO_IDS_IN_DATA = ['shared_space_activity'];

/** What `photoTables()` finds today. */
const PHOTO_TABLES = [
  'activity',
  'album',
  'album_asset',
  'album_asset_audit',
  'album_space_asset',
  'album_space_asset_audit',
  'asset',
  'asset_audio',
  'asset_audit',
  'asset_data_saver_video',
  'asset_duplicate_checksum',
  'asset_edit',
  'asset_edit_audit',
  'asset_exif',
  'asset_face',
  'asset_face_audit',
  'asset_face_creator',
  'asset_face_video_frame',
  'asset_favorite',
  'asset_favorite_audit',
  'asset_file',
  'asset_image_adjust',
  'asset_job_status',
  'asset_job_status_gallery',
  'asset_metadata',
  'asset_metadata_audit',
  'asset_ocr',
  'asset_ocr_audit',
  'asset_private',
  'asset_private_audit',
  'asset_quality',
  'asset_spatial_scene',
  'asset_spatial_scene_offer',
  'asset_upload',
  'asset_video_trim',
  'cleanup_decision',
  'face_identity',
  'face_identity_face',
  'face_person_verdict',
  'face_repair_decline',
  'face_repair_scan_flagged_face',
  'face_search',
  'integrity_report',
  'library_asset_audit',
  'memory_asset',
  'memory_asset_audit',
  'ocr_search',
  'person',
  'person_cover',
  'person_group_split_person',
  'pet_search',
  'shared_link_asset',
  'shared_space',
  'shared_space_activity',
  'shared_space_album_asset_audit',
  'shared_space_asset',
  'shared_space_asset_audit',
  'shared_space_face_match_backfill_target',
  'shared_space_library_asset_audit',
  'shared_space_person',
  'shared_space_person_cover',
  'shared_space_person_face',
  'shared_space_person_face_audit',
  'smart_search',
  'stack',
  'tag_asset',
  'video_stream_session',
];

/** Every table in src/schema/tables that names a photo, `asset` itself, and `PHOTO_IDS_IN_DATA`. */
export const photoTables = (): Set<string> => {
  const dir = join(SERVER_ROOT, 'src/schema/tables');
  const tables = new Set(['asset', ...PHOTO_IDS_IN_DATA]);
  for (const file of readdirSync(dir)) {
    if (!file.endsWith('.ts')) {
      continue;
    }
    const text = readFileSync(join(dir, file), 'utf8');
    const name = /@Table\(\s*(?:\{\s*name:\s*)?'([a-z_]+)'/.exec(text)?.[1];
    if (name && PHOTO_COLUMN.test(text)) {
      tables.add(name);
    }
  }
  return tables;
};

const QUERY_METHODS = new Set([
  'selectFrom',
  'innerJoin',
  'leftJoin',
  'rightJoin',
  'fullJoin',
  'innerJoinLateral',
  'leftJoinLateral',
  'updateTable',
  'deleteFrom',
]);

/** The declarations whose use is the check itself. */
const CHECK_NAMES = new Set(['notPrivateFor', 'isPrivate', 'privatePhotosHiddenFrom', 'notPrivateUnlessOwn']);
const CHECK_FILE = 'src/gallery/utils/asset-private.ts';

type FunctionUnit = ts.FunctionDeclaration | ts.MethodDeclaration | ts.ArrowFunction | ts.FunctionExpression;
/** A named function, or a whole file for what sits in none (a module-level fragment or statement). */
type Unit = FunctionUnit | ts.SourceFile;

/** The named function a node sits in, as the viewer gate names it; `<module>` outside any. */
const enclosingUnit = (node: ts.Node): { unit: Unit; name: string } => {
  for (let parent: ts.Node | undefined = node.parent; parent; parent = parent.parent) {
    if ((ts.isFunctionDeclaration(parent) || ts.isMethodDeclaration(parent)) && parent.name) {
      const owner = ts.findAncestor(parent, ts.isClassDeclaration);
      return { unit: parent, name: (owner?.name ? `${owner.name.getText()}.` : '') + parent.name.getText() };
    }
    if (
      (ts.isVariableDeclaration(parent) || ts.isPropertyDeclaration(parent)) &&
      ts.isIdentifier(parent.name) &&
      parent.initializer &&
      (ts.isArrowFunction(parent.initializer) || ts.isFunctionExpression(parent.initializer))
    ) {
      const owner = ts.isPropertyDeclaration(parent) ? ts.findAncestor(parent, ts.isClassDeclaration) : undefined;
      return {
        unit: parent.initializer,
        name: (owner?.name ? `${owner.name.getText()}.` : '') + parent.name.getText(),
      };
    }
  }
  return { unit: node.getSourceFile(), name: '<module>' };
};

/** A table name as Kysely takes it: `'asset'`, `'asset as a'`. */
const tableOf = (literal: string) => literal.split(/\s+as\s+/i, 1)[0].trim();

/**
`reads`: the functions that read a photo table, each with the tables it reads; `unchecked`: those that never reach the
check; `callers`: for every function, the functions that name it.
*/
export type GateResult = { reads: Record<string, string[]>; unchecked: string[]; callers: Record<string, string[]> };

/** The core, on any program: which named functions read a photo table, and which of those never reach the check. */
export const analyse = (program: ts.Program, files: readonly ts.SourceFile[], tables: Set<string>): GateResult => {
  const checker = program.getTypeChecker();
  const rawSql = new RegExp(String.raw`\b(?:from|join)\s+"?(${[...tables].join('|')})"?(?![a-z_])`, 'gi');

  const nameOf = new Map<Unit, string>();
  const reads = new Map<Unit, Set<string>>();
  const read = (unit: Unit, table: string) => reads.set(unit, (reads.get(unit) ?? new Set()).add(table));
  // Helpers that take the table as a parameter (`upsertQuery('person', options)`): the parameter's index, and the
  // calls that hand one a photo table, which are reads in the caller.
  const tableParameters = new Map<ts.Node, Set<number>>();
  const tableCalls: Array<{ unit: Unit; call: ts.CallExpression; index: number; table: string }> = [];
  const callees = new Map<Unit, Set<ts.Node>>();
  const isCheck = new Set<Unit>();

  const declarationUnit = (declaration: ts.Declaration | undefined): ts.Node | undefined => {
    if (!declaration) {
      return undefined;
    }
    if ((ts.isVariableDeclaration(declaration) || ts.isPropertyDeclaration(declaration)) && declaration.initializer) {
      return declaration.initializer;
    }
    return declaration;
  };

  /** The unit's parameter that `expression` names, directly or inside it (`table(t).as(t)`). */
  const parameterIn = (unit: FunctionUnit, expression: ts.Node): ts.ParameterDeclaration | undefined => {
    if (ts.isIdentifier(expression)) {
      const declaration = checker.getSymbolAtLocation(expression)?.valueDeclaration;
      if (declaration && ts.isParameter(declaration) && declaration.parent === unit) {
        return declaration;
      }
    }
    return ts.forEachChild(expression, (child) => parameterIn(unit, child));
  };

  for (const source of files) {
    const file = relative(SERVER_ROOT, source.fileName);
    const visit = (node: ts.Node) => {
      if (ts.isImportDeclaration(node)) {
        return;
      }
      const found = enclosingUnit(node);
      nameOf.set(found.unit, `${file}::${found.name}`);
      if (file === CHECK_FILE && CHECK_NAMES.has(found.name)) {
        isCheck.add(found.unit);
      }
      if (
        ts.isCallExpression(node) &&
        ts.isPropertyAccessExpression(node.expression) &&
        QUERY_METHODS.has(node.expression.name.text)
      ) {
        const first = node.arguments[0];
        if (first && ts.isStringLiteralLike(first) && tables.has(tableOf(first.text))) {
          read(found.unit, tableOf(first.text));
        } else if (first && !ts.isSourceFile(found.unit)) {
          const parameter = parameterIn(found.unit, first);
          if (parameter) {
            const indexes = tableParameters.get(found.unit) ?? new Set();
            tableParameters.set(found.unit, indexes.add(found.unit.parameters.indexOf(parameter)));
          }
        }
      }
      if (ts.isCallExpression(node)) {
        for (const [index, argument] of node.arguments.entries()) {
          if (ts.isStringLiteralLike(argument) && tables.has(tableOf(argument.text))) {
            tableCalls.push({ unit: found.unit, call: node, index, table: tableOf(argument.text) });
          }
        }
      }
      if (
        ts.isNoSubstitutionTemplateLiteral(node) ||
        ts.isTemplateHead(node) ||
        ts.isTemplateMiddle(node) ||
        ts.isTemplateTail(node)
      ) {
        for (const [, table] of node.text.matchAll(rawSql)) {
          read(found.unit, table.toLowerCase());
        }
      }
      if (ts.isIdentifier(node)) {
        const symbol = checker.getSymbolAtLocation(node);
        const target = symbol && symbol.flags & ts.SymbolFlags.Alias ? checker.getAliasedSymbol(symbol) : symbol;
        for (const declaration of target?.declarations ?? []) {
          const unit = declarationUnit(declaration);
          if (!unit || unit === found.unit) {
            continue;
          }
          const set = callees.get(found.unit) ?? new Set();
          set.add(unit);
          callees.set(found.unit, set);
        }
      }
      ts.forEachChild(node, visit);
    };
    visit(source);
  }

  for (const { unit, call, index, table } of tableCalls) {
    const target = checker.getResolvedSignature(call)?.declaration;
    if (target && tableParameters.get(target)?.has(index)) {
      read(unit, table);
    }
  }

  // A unit reaches the check if it is the check, or names a unit that does, or sits in one that does (a nested arrow
  // inside a method that applies the check is part of that method's query).
  const reaches = new Set<ts.Node>(isCheck);
  let changed = true;
  while (changed) {
    changed = false;
    for (const [unit, targets] of callees) {
      if (reaches.has(unit) || targets.isDisjointFrom(reaches)) {
        continue;
      }
      reaches.add(unit);
      changed = true;
    }
  }
  // What sits in no function (a fragment, a type or a re-export may name the check there) is never counted as checked.
  const covered = (unit: Unit) => {
    for (let node: ts.Node = unit; !ts.isSourceFile(node); node = node.parent) {
      if (reaches.has(node)) {
        return true;
      }
    }
    return false;
  };

  const readTables: Record<string, Set<string>> = {};
  const unchecked = new Set<string>();
  for (const [unit, unitTables] of reads) {
    const name = nameOf.get(unit)!;
    readTables[name] = (readTables[name] ?? new Set()).union(unitTables);
    if (!covered(unit)) {
      unchecked.add(name);
    }
  }
  const callers: Record<string, Set<string>> = {};
  for (const [unit, targets] of callees) {
    for (const target of targets) {
      const name = nameOf.get(target as Unit);
      if (name && name !== nameOf.get(unit)) {
        (callers[name] ??= new Set()).add(nameOf.get(unit)!);
      }
    }
  }
  // A name read in several places (overloads, two arrows of one const) counts as checked only if all are.
  return {
    reads: Object.fromEntries(Object.entries(readTables).map(([name, set]) => [name, [...set].toSorted()])),
    unchecked: [...unchecked].toSorted(),
    callers: Object.fromEntries(Object.entries(callers).map(([name, set]) => [name, [...set].toSorted()])),
  };
};

describe('private read gate', () => {
  it('finds a read without the check, and follows the check through calls', () => {
    const files: Record<string, string> = {
      [join(SERVER_ROOT, CHECK_FILE)]: 'export const notPrivateFor = () => true;\nexport const isPrivate = () => true;',
      [join(SERVER_ROOT, 'src/x.ts')]: [
        "import { notPrivateFor } from 'src/gallery/utils/asset-private.js';",
        'declare const db: any;',
        'const gate = () => notPrivateFor();',
        "export const leaks = () => db.selectFrom('asset').selectAll();",
        "export const direct = () => db.selectFrom('asset').where(notPrivateFor());",
        "export const viaHelper = () => db.selectFrom('asset as a').where(gate());",
        'export const rawLeak = () => db.raw(`SELECT * FROM "asset_face" f`);',
        "export const notAPhoto = () => db.selectFrom('user').selectAll();",
        'export class Repo {',
        "  private base() { return db.selectFrom('asset').where(gate()); }",
        '  viaMethod() { return this.base(); }',
        "  ownLeak() { return db.selectFrom('album_asset').selectAll(); }",
        '  table(t: string) { return db.selectFrom(db.dynamic.table(t).as(t)); }',
        "  viaTableHelper() { return this.table('asset_face').selectAll(); }",
        "  notAPhotoViaHelper() { return this.table('user').selectAll(); }",
        "  private readonly propertyLeak = () => db.selectFrom('asset').selectAll();",
        '}',
        'export const fragment = db.raw(`(select 1 from asset_face f)`);',
      ].join('\n'),
    };
    const { program, files: sources } = syntheticProgram(files);
    const result = analyse(program, sources, new Set(['asset', 'asset_face', 'album_asset']));

    expect(result.unchecked).toEqual([
      'src/x.ts::<module>',
      'src/x.ts::Repo.ownLeak',
      'src/x.ts::Repo.propertyLeak',
      'src/x.ts::Repo.viaTableHelper',
      'src/x.ts::leaks',
      'src/x.ts::rawLeak',
    ]);
    expect(result.reads['src/x.ts::Repo.viaTableHelper']).toEqual(['asset_face']);
    expect(result.callers['src/x.ts::Repo.base']).toEqual(['src/x.ts::Repo.viaMethod']);
    expect(Object.keys(result.reads)).toContain('src/x.ts::viaHelper');
    expect(Object.keys(result.reads)).not.toContain('src/x.ts::notAPhoto');
    expect(Object.keys(result.reads)).not.toContain('src/x.ts::Repo.notAPhotoViaHelper');
  });

  it('derives the photo tables from the schema', () => {
    expect([...photoTables()].toSorted()).toEqual(PHOTO_TABLES);
  });

  it('lists every photo read that does not reach the check, each with its reason', { timeout: 300_000 }, () => {
    const { program, files } = serverProgram();
    const { reads, unchecked, callers } = analyse(program, files, photoTables());
    const keys = unchecked.map((name) => `${name} (${reads[name].join(', ')})`);
    const unlisted = keys.filter((key) => !(key in ALLOWED));
    const stale = Object.keys(ALLOWED).filter((key) => !keys.includes(key));
    // An `unused` function may be named only by functions nothing calls.
    const called = Object.keys(ALLOWED)
      .filter((key) => ALLOWED[key] === REASON.unused)
      .filter((key) => (callers[key.split(' ', 1)[0]] ?? []).some((caller) => callers[caller]?.length));

    // An unlisted read: apply the check (`notPrivateWhere(viewer)`, a stand-in helper), or, if it
    // is right without one, add it above with the reason that holds. A stale entry: the read is gone or now checked, or
    // reads other tables. A called `unused` entry: classify it again.
    expect({ unlisted, stale, called }).toEqual({ unlisted: [], stale: [], called: [] });
  });
});
