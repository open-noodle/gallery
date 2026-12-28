// Static guard for private mode (specs/2026-12-27-private-mode-design.md, "Tests"): every function in server/src that
// reads a fact about a photo applies the private check, or is listed here with its reason. A new read fails until it
// is either given the check or added with a reason.
//
// "A fact about a photo" is a row of a table that names one: `asset` itself, and every table with a column pointing at
// a photo or a face (`assetId`, `faceId`, a cover's `faceAssetId`, ...), found in src/schema/tables, so a new table is
// in scope without an edit here. A read is a Kysely `selectFrom`, join, `updateTable` or `deleteFrom` on such a table,
// or raw SQL naming one after FROM or JOIN.
//
// "Applies the check" means the function reaches `notPrivateFor` or `isPrivate` (src/gallery/utils/asset-private.ts):
// directly, or through any function or method it calls that does, followed through the program with the TypeScript
// checker (a call resolves to the declaration it really names, so two methods sharing a name are not confused). It
// says the check is on the path, not that it is used right: the viewer gate (private-viewer-gate.spec.ts), the
// oracles and the canary sweep test that.
//
// Functions are named as the viewer gate names them: `Class.method`, a function, or the const an arrow is assigned to.
import { readFileSync, readdirSync } from 'node:fs';
import { join, relative } from 'node:path';
import ts from 'typescript';
import { describe, expect, it } from 'vitest';

const SERVER_ROOT = process.cwd();

/** The reasons, each a claim a reviewer can check against the function. */
export const REASON = {
  // Reads that never reach anyone but the server.
  processing: 'a job or the server itself: the result is processed or stored, never returned to a user',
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
for its reason is the comment above it. A new entry needs the same: a reason that is true for it, and the code that
shows it. When none is true, the read is a gap: apply the check instead.
*/
export const ALLOWED: Record<string, string> = {
  // src/gallery/repositories/access.repository.ts
  //   an arm of checkAccess for person ids; the person reads then apply requireShown / isSpacePersonHiddenFor (404 for
  //   a person seen only on hidden photos) and the stand-in picture (person-viewer-reads.ts:55, shared-
  //   space.service.ts:2809)
  'src/gallery/repositories/access.repository.ts::GalleryPersonAccess.checkOwnerAccess': REASON.fragment,
  //   an arm of checkAccess for person ids; the person reads then apply requireShown / isSpacePersonHiddenFor (404 for
  //   a person seen only on hidden photos) and the stand-in picture (person-viewer-reads.ts:55, shared-
  //   space.service.ts:2809)
  'src/gallery/repositories/access.repository.ts::GalleryPersonAccess.checkSharedSpaceAccess': REASON.fragment,
  //   an arm of checkAccess for person ids; the person reads then apply requireShown / isSpacePersonHiddenFor (404 for
  //   a person seen only on hidden photos) and the stand-in picture (person-viewer-reads.ts:55, shared-
  //   space.service.ts:2809)
  'src/gallery/repositories/access.repository.ts::GalleryPersonAccess.checkSharedSpaceEditAccess': REASON.fragment,
  //   an arm of checkAccess for person ids; the person reads then apply requireShown / isSpacePersonHiddenFor (404 for
  //   a person seen only on hidden photos) and the stand-in picture (person-viewer-reads.ts:55, shared-
  //   space.service.ts:2809)
  'src/gallery/repositories/access.repository.ts::GalleryPersonAccess.checkUnlockedThumbnailAccess': REASON.fragment,
  //   an arm of checkAccess for tag ids; tag contents and counts are narrowed where read
  'src/gallery/repositories/access.repository.ts::SharedSpaceAccess.checkTagAccess': REASON.fragment,
  //   an arm of checkAccess for album ids; the album contents, counts and cover are narrowed where read
  'src/gallery/repositories/access.repository.ts::SpaceAlbumAccess.checkSpaceLinkedAlbumAccess': REASON.fragment,
  //   an arm of checkAccess for album ids; the album contents, counts and cover are narrowed where read
  'src/gallery/repositories/access.repository.ts::SpaceAlbumAccess.checkSpaceLinkedAlbumReadAccess': REASON.fragment,
  //   an arm of checkAccess (asset ids): its result is narrowed by withPrivateNarrowing (access-private.ts:43) or
  //   withoutPrivateDenied (access-grants.ts:72, 127)
  'src/gallery/repositories/access.repository.ts::SpaceAssetAccess.checkSpaceAccess': REASON.fragment,
  //   an arm of checkAccess (asset ids): its result is narrowed by withPrivateNarrowing (access-private.ts:43) or
  //   withoutPrivateDenied (access-grants.ts:72, 127)
  'src/gallery/repositories/access.repository.ts::SpaceAssetAccess.checkSpaceAccessForSpace': REASON.fragment,
  //   an arm of checkAccess (asset ids): its result is narrowed by withPrivateNarrowing (access-private.ts:43) or
  //   withoutPrivateDenied (access-grants.ts:72, 127)
  'src/gallery/repositories/access.repository.ts::SpaceAssetAccess.checkSpaceEditAccess': REASON.fragment,
  //   an arm of checkAccess for stack ids; the stack contents are narrowed where read (stackShownBy, stack-stand-
  //   in.ts)
  'src/gallery/repositories/access.repository.ts::SpaceAssetAccess.checkSpaceStackAccess': REASON.fragment,

  // src/gallery/repositories/cleanup.repository.ts
  //   filter of the cleanup queue reads, which take privateViewer (cleanup.service.ts:106-182)
  'src/gallery/repositories/cleanup.repository.ts::applyHideFaces': REASON.fragment,
  //   column list of the cleanup queue reads, which take privateViewer
  'src/gallery/repositories/cleanup.repository.ts::cleanupAssetColumns': REASON.fragment,
  //   CleanupService.commit on rows already filtered by getDeniedIds(privateViewer) (cleanup.service.ts:409-414, 466)
  'src/gallery/repositories/cleanup.repository.ts::CleanupRepository.applyCommitDecisions': REASON.write,
  //   deletes the caller own cleanup decision rows (cleanup.service.ts:477), returns nothing
  'src/gallery/repositories/cleanup.repository.ts::CleanupRepository.deleteDecisions': REASON.write,
  //   CleanupService.getAssetsInSpaces (cleanup.service.ts:482): which of the caller own given ids are in a Space; no
  //   visibility filter, so Locked Folder ids answer the same; a private photo can be in a Space but only its owner is
  //   asked about
  'src/gallery/repositories/cleanup.repository.ts::CleanupRepository.getAssetIdsInSpaces': REASON.likeLocked,
  //   ids from fetchBurstWindow, which takes the viewer (cleanup.service.ts:320-333)
  'src/gallery/repositories/cleanup.repository.ts::CleanupRepository.getBurstClipDistances': REASON.checkedIds,
  //   CleanupService.commit filters the rows by getDeniedIds(privateViewer) before use (cleanup.service.ts:409-414)
  'src/gallery/repositories/cleanup.repository.ts::CleanupRepository.getCommitCandidates': REASON.checkedIds,
  //   CleanupService.getAssetsInSpaces (cleanup.service.ts:483): which of the caller own ids are external; no
  //   visibility filter, Locked Folder ids answer the same
  'src/gallery/repositories/cleanup.repository.ts::CleanupRepository.getExternalLibraryAssetIds': REASON.likeLocked,
  //   quality analysis job (cleanup.service.ts:561)
  'src/gallery/repositories/cleanup.repository.ts::CleanupRepository.getForQualityAnalysis': REASON.processing,
  //   quality analysis queue-all job (cleanup.service.ts:534)
  'src/gallery/repositories/cleanup.repository.ts::CleanupRepository.resetQualityAnalyzedAt': REASON.processing,
  //   quality analysis job write (cleanup.service.ts:581)
  'src/gallery/repositories/cleanup.repository.ts::CleanupRepository.updateQualityScreenshot': REASON.processing,
  //   filter of the cleanup queue reads, which take privateViewer
  'src/gallery/repositories/cleanup.repository.ts::keptForQueue': REASON.fragment,

  // src/gallery/repositories/data-saver-video.repository.ts
  //   DataSaverVideoService.playbackDataSaverVideo after requireAccess(AssetView, [id]) (data-saver-
  //   video.service.ts:211-218)
  'src/gallery/repositories/data-saver-video.repository.ts::DataSaverVideoRepository.get': REASON.checkedIds,
  //   Data Saver transcode job (data-saver-video.service.ts:143)
  'src/gallery/repositories/data-saver-video.repository.ts::DataSaverVideoRepository.getForJob': REASON.processing,
  //   IntegrityService file check (integrity.service.ts:319)
  'src/gallery/repositories/data-saver-video.repository.ts::DataSaverVideoRepository.getPathsByPaths':
    REASON.processing,
  //   Data Saver queue job (data-saver-video.service.ts:118)
  'src/gallery/repositories/data-saver-video.repository.ts::DataSaverVideoRepository.streamForQueue': REASON.processing,

  // src/gallery/repositories/face-search.repository.ts
  //   face jobs only: suggestion scan (face-suggestion.service.ts:249, 358), Space identity reconciliation (shared-
  //   space.service.ts:3499), face-repair scan (face-repair.service.ts:395); results are stored, and the reads of
  //   suggestions, people and repair findings apply the check (agent A)
  'src/gallery/repositories/face-search.repository.ts::FaceSearchRepository.searchFaces': REASON.processing,

  // src/gallery/repositories/filter-suggestion.repository.ts
  //   narrows the asset query it is handed; its callers build that query with
  //   .where(withNotPrivate(options.privateViewer)) (buildFilteredAssetIds, and the exif suggestion queries near line
  //   470)
  'src/gallery/repositories/filter-suggestion.repository.ts::FilterSuggestionRepository.applySuggestionScope':
    REASON.fragment,
  //   getFilteredPeople passes filteredIds = buildFilteredAssetIds, which applies
  //   withNotPrivate(options.privateViewer); a person appears only for a face on those photos
  'src/gallery/repositories/filter-suggestion.repository.ts::FilterSuggestionRepository.buildFilteredGlobalPeopleQuery':
    REASON.fragment,
  //   getFilteredPeople passes filteredIds = buildFilteredAssetIds (withNotPrivate(options.privateViewer))
  'src/gallery/repositories/filter-suggestion.repository.ts::FilterSuggestionRepository.buildFilteredSpacePeopleQuery':
    REASON.fragment,
  //   joins faces only to filtered_assets = the caller's id query: buildFilteredAssetIds (withNotPrivate) in
  //   getFilteredPeople, buildSmartFacetFilteredAssetIds (checked candidates) and searchOptionsScope (private-checked)
  //   in smart-facet
  'src/gallery/repositories/filter-suggestion.repository.ts::getFilteredIdentityPeopleRows': REASON.fragment,

  // src/gallery/repositories/gallery-asset.repository.ts
  //   only caller SharedSpaceService's linked-album face sync job (shared-space.service.ts ~3790); writes Space face
  //   rows, the people reads apply the check
  'src/gallery/repositories/gallery-asset.repository.ts::GalleryAssetRepository.getByAlbumIdWithFaces':
    REASON.processing,
  //   only caller SharedSpaceService's linked-library face sync job (shared-space.service.ts ~3740)
  'src/gallery/repositories/gallery-asset.repository.ts::GalleryAssetRepository.getByLibraryIdWithFaces':
    REASON.processing,
  //   afterDuplicateGroupResolve (duplicate-resolve.ts:106) on idsToTrash already checked by the duplicate resolve's
  //   requireAccess; writes checksum tombstones, returns nothing to the user
  'src/gallery/repositories/gallery-asset.repository.ts::GalleryAssetRepository.getChecksumsByIds': REASON.write,
  //   only caller VideoTrimService.removeTrimmedFiles, a thumbnail/trim job path
  'src/gallery/repositories/gallery-asset.repository.ts::GalleryAssetRepository.getEditedEncodedVideo':
    REASON.processing,
  //   computePhysicalUsage (storage-usage.ts:93): a set used only to leave external files out of the user's byte total
  'src/gallery/repositories/gallery-asset.repository.ts::GalleryAssetRepository.getExternalAssetIds':
    REASON.notAPhotoFact,
  //   admin takeout GET /admin/users/{id}/library-manifest (library-manifest.service.ts:22): lists the Locked Folder
  //   too, owner decision 2026-12-27, canary requires it
  'src/gallery/repositories/gallery-asset.repository.ts::GalleryAssetRepository.getOwnedManifestAssets':
    REASON.likeLocked,

  // src/gallery/repositories/gallery-duplicate.repository.ts
  //   TrashService.restoreAssets after requireAccess AssetDelete on the ids (private-narrowed); deletes the caller's
  //   own checksum tombstones
  'src/gallery/repositories/gallery-duplicate.repository.ts::GalleryDuplicateRepository.deleteConflictingTombstones':
    REASON.write,
  //   TrashService.restore: deletes the caller's own checksum tombstones that conflict with their active photos;
  //   returns nothing
  'src/gallery/repositories/gallery-duplicate.repository.ts::GalleryDuplicateRepository.deleteConflictingTombstonesForUser':
    REASON.write,
  //   asset-update-hooks beforeAssetUpdateAll: refuses joining a duplicate group holding another owner's photo; it
  //   sees trashed, hidden and Locked photos alike (its comment), so a private one answers as a Locked one does
  'src/gallery/repositories/gallery-duplicate.repository.ts::GalleryDuplicateRepository.hasOtherOwner':
    REASON.likeLocked,

  // src/gallery/repositories/gallery-person.repository.ts
  //   inner re-select of getOrCreateOwnerPersonForIdentity (gallery-person.repository.ts:408), identity merge
  //   propagation; returns a person id only
  'src/gallery/repositories/gallery-person.repository.ts::find': REASON.processing,
  //   FaceSuggestionService scan job (face-suggestion.service.ts:239); suggestion eligibility applies the viewer at
  //   read time (agent A)
  'src/gallery/repositories/gallery-person.repository.ts::GalleryPersonRepository.getAssignedFaceEmbeddings':
    REASON.processing,
  //   person-throwback memory rule (person-throwback.rule.ts:62) stores memories; memory reads apply the check
  'src/gallery/repositories/gallery-person.repository.ts::GalleryPersonRepository.getDormantPeople': REASON.processing,
  //   PersonViewerReads owner thumbnail (person-viewer-reads.ts:163): reads the stored face's photo only to ask
  //   getDeniedIds(viewer) whether to serve a stand-in
  'src/gallery/repositories/gallery-person.repository.ts::GalleryPersonRepository.getFaceAssetId': REASON.privateMode,
  //   FaceRepairService.getAdminFaceThumbnail (face-repair.service.ts:1312) then isPrivateForOthers, the strict form
  'src/gallery/repositories/gallery-person.repository.ts::GalleryPersonRepository.getFaceByIdIncludingTombstoned':
    REASON.checkedIds,
  //   VideoFaceService.getReadableFace then requireAccess([face.assetId]) (video-face.service.ts:506-511);
  //   FaceRepairService.getAdminFacePreview then isPrivateForOthers (face-repair.service.ts:1339)
  'src/gallery/repositories/gallery-person.repository.ts::GalleryPersonRepository.getFaceByIdOnLiveAsset':
    REASON.checkedIds,
  //   the caller's favourite flags for identities already listed (shared-space.service.ts:1896, 4915); no photo field
  //   read
  'src/gallery/repositories/gallery-person.repository.ts::GalleryPersonRepository.getFavoriteIdentityIds':
    REASON.notAPhotoFact,
  //   FaceSuggestionService nightly scan (face-suggestion.service.ts:316)
  'src/gallery/repositories/gallery-person.repository.ts::GalleryPersonRepository.getScannablePeopleWithUnassignedFaces':
    REASON.processing,
  //   identity merge propagation (gallery-person.repository.ts:313): whether the stored cover still belongs, the
  //   stored choice is kept
  'src/gallery/repositories/gallery-person.repository.ts::GalleryPersonRepository.isFeatureFaceValid':
    REASON.processing,
  //   row locks in identity merge propagation (identity-merge-propagation.service.ts:289, 481, 557)
  'src/gallery/repositories/gallery-person.repository.ts::GalleryPersonRepository.lockPeopleForMerge':
    REASON.processing,
  //   identity merge propagation write (identity-merge-propagation.service.ts:326)
  'src/gallery/repositories/gallery-person.repository.ts::GalleryPersonRepository.mergePersonProfile':
    REASON.processing,
  //   SharedSpaceService face assignment writes (shared-space.service.ts:2191, 2372) after the space role check
  'src/gallery/repositories/gallery-person.repository.ts::GalleryPersonRepository.setFaceOwnerPerson': REASON.write,
  //   GalleryPeopleService favourite toggle (gallery-people.service.ts:265), the caller's own flag
  'src/gallery/repositories/gallery-person.repository.ts::GalleryPersonRepository.setIdentityFavorite': REASON.write,
  //   selection helper for the two admin face reads above, which each apply isPrivateForOthers
  'src/gallery/repositories/gallery-person.repository.ts::withPersonAnyOwner': REASON.fragment,

  // src/gallery/repositories/gallery-sync.repository.ts
  //   tombstones only (library_asset_audit, shared_space_library_asset_audit): ids the device already holds; private-
  //   mode purgeSpaceEdges writes into shared_space_library_asset_audit so a marked photo leaves members' phones
  //   through this stream
  'src/gallery/repositories/gallery-sync.repository.ts::LibraryAssetSync.getDeletes': REASON.privateMode,
  //   the user's own album-hidden preference rows (spaceId, albumId, userId); joins album only for deletedAt; no photo
  //   column
  'src/gallery/repositories/gallery-sync.repository.ts::SharedSpaceAlbumHiddenSync.getBackfill': REASON.notAPhotoFact,
  //   the user's own album-hidden preference rows; joins album only for deletedAt
  'src/gallery/repositories/gallery-sync.repository.ts::SharedSpaceAlbumHiddenSync.getUpserts': REASON.notAPhotoFact,
  //   space-album link rows (SHARED_SPACE_ALBUM_SYNC_COLUMNS: spaceId, albumId, showInTimeline, folderId, addedById,
  //   dates); no cover or photo id
  'src/gallery/repositories/gallery-sync.repository.ts::SharedSpaceAlbumLinkSync.getBackfill': REASON.notAPhotoFact,
  //   space-album link rows (SHARED_SPACE_ALBUM_SYNC_COLUMNS); no cover or photo id
  'src/gallery/repositories/gallery-sync.repository.ts::SharedSpaceAlbumLinkSync.getUpserts': REASON.notAPhotoFact,
  //   tombstones only (album_asset_audit, shared_space_album_asset_audit, album_space_asset_audit); purgeSpaceEdges
  //   writes the last two when a photo is marked, so its album edges leave members' phones here
  'src/gallery/repositories/gallery-sync.repository.ts::SharedSpaceAlbumToAssetSync.getDeletes': REASON.privateMode,

  // src/gallery/repositories/image-adjust.repository.ts
  //   GalleryAssetService.removeAdjust after requireAccess(AssetEditDelete, [id]); returns a boolean about that id
  //   only
  'src/gallery/repositories/image-adjust.repository.ts::ImageAdjustRepository.delete': REASON.write,
  //   GalleryAssetService.getAdjust after requireAccess(AssetRead, [id]); also getForRender in MediaService edited-
  //   thumbnail job
  'src/gallery/repositories/image-adjust.repository.ts::ImageAdjustRepository.get': REASON.checkedIds,
  //   called only by getForRender inside MediaService.generateEditedThumbnails (job)
  'src/gallery/repositories/image-adjust.repository.ts::ImageAdjustRepository.markEdited': REASON.processing,
  //   GalleryAssetService.setAdjust after requireAccess(AssetEditCreate, [id]); returns nothing
  'src/gallery/repositories/image-adjust.repository.ts::ImageAdjustRepository.upsert': REASON.write,

  // src/gallery/repositories/memory-rule-asset.repository.ts
  //   memory generation: read only by RuleMemoryService (@OnJob MemoryRuleGenerate) and its rules; private photos are
  //   processed into memories like any other, and every memory read (searchAccessible, get, statisticsAccessible)
  //   applies withNotPrivate and memoryNotOnlyPrivate
  'src/gallery/repositories/memory-rule-asset.repository.ts::MemoryRuleAssetRepository.getForOverlapReconcile':
    REASON.processing,
  //   memory generation: read only by RuleMemoryService (@OnJob MemoryRuleGenerate) and its rules; private photos are
  //   processed into memories like any other, and every memory read (searchAccessible, get, statisticsAccessible)
  //   applies withNotPrivate and memoryNotOnlyPrivate
  'src/gallery/repositories/memory-rule-asset.repository.ts::MemoryRuleAssetRepository.getMemoryAssetsForLocation':
    REASON.processing,
  //   memory generation: read only by RuleMemoryService (@OnJob MemoryRuleGenerate) and its rules; private photos are
  //   processed into memories like any other, and every memory read (searchAccessible, get, statisticsAccessible)
  //   applies withNotPrivate and memoryNotOnlyPrivate
  'src/gallery/repositories/memory-rule-asset.repository.ts::MemoryRuleAssetRepository.getMemoryAssetsForPeriod':
    REASON.processing,
  //   memory generation: read only by RuleMemoryService (@OnJob MemoryRuleGenerate) and its rules; private photos are
  //   processed into memories like any other, and every memory read (searchAccessible, get, statisticsAccessible)
  //   applies withNotPrivate and memoryNotOnlyPrivate
  'src/gallery/repositories/memory-rule-asset.repository.ts::MemoryRuleAssetRepository.getMemoryAssetsForPersonWindow':
    REASON.processing,
  //   memory generation: read only by RuleMemoryService (@OnJob MemoryRuleGenerate) and its rules; private photos are
  //   processed into memories like any other, and every memory read (searchAccessible, get, statisticsAccessible)
  //   applies withNotPrivate and memoryNotOnlyPrivate
  'src/gallery/repositories/memory-rule-asset.repository.ts::MemoryRuleAssetRepository.getMemoryFacesForPeriod':
    REASON.processing,
  //   memory generation: read only by RuleMemoryService (@OnJob MemoryRuleGenerate) and its rules; private photos are
  //   processed into memories like any other, and every memory read (searchAccessible, get, statisticsAccessible)
  //   applies withNotPrivate and memoryNotOnlyPrivate
  'src/gallery/repositories/memory-rule-asset.repository.ts::MemoryRuleAssetRepository.getMemoryLocationClusters':
    REASON.processing,
  //   memory generation: read only by RuleMemoryService (@OnJob MemoryRuleGenerate) and its rules; private photos are
  //   processed into memories like any other, and every memory read (searchAccessible, get, statisticsAccessible)
  //   applies withNotPrivate and memoryNotOnlyPrivate
  'src/gallery/repositories/memory-rule-asset.repository.ts::MemoryRuleAssetRepository.getMemoryPersonDailyCounts':
    REASON.processing,

  // src/gallery/repositories/person-cover.repository.ts
  //   query helper of the cover picker below (processing)
  'src/gallery/repositories/person-cover.repository.ts::candidateFaces': REASON.fragment,
  //   query helper of the cover picker below (processing)
  'src/gallery/repositories/person-cover.repository.ts::onlyFaceOfPersonOnAsset': REASON.fragment,
  //   query helper of the cover picker below (processing)
  'src/gallery/repositories/person-cover.repository.ts::onlyFaceOfSpacePersonOnAsset': REASON.fragment,
  //   PersonCoverService cover picker (person-cover.service.ts:45-160): stores the chosen cover; the stored choice is
  //   kept and a viewer who may not see it gets a stand-in at read time (person-viewer-reads.ts thumbnail)
  'src/gallery/repositories/person-cover.repository.ts::PersonCoverRepository.applyPersonPick': REASON.processing,
  //   PersonCoverService cover picker (person-cover.service.ts:45-160): stores the chosen cover; the stored choice is
  //   kept and a viewer who may not see it gets a stand-in at read time (person-viewer-reads.ts thumbnail)
  'src/gallery/repositories/person-cover.repository.ts::PersonCoverRepository.applySpacePersonPick': REASON.processing,
  //   PersonCoverService cover picker (person-cover.service.ts:45-160): stores the chosen cover; the stored choice is
  //   kept and a viewer who may not see it gets a stand-in at read time (person-viewer-reads.ts thumbnail)
  'src/gallery/repositories/person-cover.repository.ts::PersonCoverRepository.getIdentityHandPickedCovers':
    REASON.processing,
  //   PersonCoverService cover picker (person-cover.service.ts:45-160): stores the chosen cover; the stored choice is
  //   kept and a viewer who may not see it gets a stand-in at read time (person-viewer-reads.ts thumbnail)
  'src/gallery/repositories/person-cover.repository.ts::PersonCoverRepository.getPersonCandidates': REASON.processing,
  //   PersonCoverService cover picker (person-cover.service.ts:45-160): stores the chosen cover; the stored choice is
  //   kept and a viewer who may not see it gets a stand-in at read time (person-viewer-reads.ts thumbnail)
  'src/gallery/repositories/person-cover.repository.ts::PersonCoverRepository.getPersonCover': REASON.processing,
  //   PersonCoverService cover picker (person-cover.service.ts:45-160): stores the chosen cover; the stored choice is
  //   kept and a viewer who may not see it gets a stand-in at read time (person-viewer-reads.ts thumbnail)
  'src/gallery/repositories/person-cover.repository.ts::PersonCoverRepository.getSpacePersonCandidates':
    REASON.processing,
  //   PersonCoverService cover picker (person-cover.service.ts:45-160): stores the chosen cover; the stored choice is
  //   kept and a viewer who may not see it gets a stand-in at read time (person-viewer-reads.ts thumbnail)
  'src/gallery/repositories/person-cover.repository.ts::PersonCoverRepository.getSpacePersonCover': REASON.processing,
  //   PersonCoverService cover picker (person-cover.service.ts:45-160): stores the chosen cover; the stored choice is
  //   kept and a viewer who may not see it gets a stand-in at read time (person-viewer-reads.ts thumbnail)
  'src/gallery/repositories/person-cover.repository.ts::PersonCoverRepository.streamPeopleToPick': REASON.processing,
  //   PersonCoverService cover picker (person-cover.service.ts:45-160): stores the chosen cover; the stored choice is
  //   kept and a viewer who may not see it gets a stand-in at read time (person-viewer-reads.ts thumbnail)
  'src/gallery/repositories/person-cover.repository.ts::PersonCoverRepository.streamSpacePeopleToPick':
    REASON.processing,
  //   query helper of the cover picker below (processing)
  'src/gallery/repositories/person-cover.repository.ts::spacePersonCandidates': REASON.fragment,

  // src/gallery/repositories/pet-face.repository.ts
  //   pet detection/recognition only: callers are PetDetectionService and PetRecognitionService @OnJob handlers,
  //   VideoPetDetector and pet-buckets (both used only by PetDetectionService), and
  //   SharedSpaceRepository.deleteAllPets in the recognition reset; returns nothing to a user
  'src/gallery/repositories/pet-face.repository.ts::deleteEmbeddedPetFaces': REASON.processing,
  //   pet detection/recognition only: callers are PetDetectionService and PetRecognitionService @OnJob handlers,
  //   VideoPetDetector and pet-buckets (both used only by PetDetectionService), and
  //   SharedSpaceRepository.deleteAllPets in the recognition reset; returns nothing to a user
  'src/gallery/repositories/pet-face.repository.ts::PetFaceRepository.applyVideoPets': REASON.processing,
  //   pet detection/recognition only: callers are PetDetectionService and PetRecognitionService @OnJob handlers,
  //   VideoPetDetector and pet-buckets (both used only by PetDetectionService), and
  //   SharedSpaceRepository.deleteAllPets in the recognition reset; returns nothing to a user
  'src/gallery/repositories/pet-face.repository.ts::PetFaceRepository.deleteAllPets': REASON.processing,
  //   pet detection/recognition only: callers are PetDetectionService and PetRecognitionService @OnJob handlers,
  //   VideoPetDetector and pet-buckets (both used only by PetDetectionService), and
  //   SharedSpaceRepository.deleteAllPets in the recognition reset; returns nothing to a user
  'src/gallery/repositories/pet-face.repository.ts::PetFaceRepository.getByOwnerAndSpecies': REASON.processing,
  //   pet detection/recognition only: callers are PetDetectionService and PetRecognitionService @OnJob handlers,
  //   VideoPetDetector and pet-buckets (both used only by PetDetectionService), and
  //   SharedSpaceRepository.deleteAllPets in the recognition reset; returns nothing to a user
  'src/gallery/repositories/pet-face.repository.ts::PetFaceRepository.getForPetDetection': REASON.processing,
  //   pet detection/recognition only: callers are PetDetectionService and PetRecognitionService @OnJob handlers,
  //   VideoPetDetector and pet-buckets (both used only by PetDetectionService), and
  //   SharedSpaceRepository.deleteAllPets in the recognition reset; returns nothing to a user
  'src/gallery/repositories/pet-face.repository.ts::PetFaceRepository.getForVideoPetDetect': REASON.processing,
  //   pet detection/recognition only: callers are PetDetectionService and PetRecognitionService @OnJob handlers,
  //   VideoPetDetector and pet-buckets (both used only by PetDetectionService), and
  //   SharedSpaceRepository.deleteAllPets in the recognition reset; returns nothing to a user
  'src/gallery/repositories/pet-face.repository.ts::PetFaceRepository.getLatestPetDate': REASON.processing,
  //   pet detection/recognition only: callers are PetDetectionService and PetRecognitionService @OnJob handlers,
  //   VideoPetDetector and pet-buckets (both used only by PetDetectionService), and
  //   SharedSpaceRepository.deleteAllPets in the recognition reset; returns nothing to a user
  'src/gallery/repositories/pet-face.repository.ts::PetFaceRepository.getPetFaceForRecognition': REASON.processing,
  //   pet detection/recognition only: callers are PetDetectionService and PetRecognitionService @OnJob handlers,
  //   VideoPetDetector and pet-buckets (both used only by PetDetectionService), and
  //   SharedSpaceRepository.deleteAllPets in the recognition reset; returns nothing to a user
  'src/gallery/repositories/pet-face.repository.ts::PetFaceRepository.getPetFramePaths': REASON.processing,
  //   pet detection/recognition only: callers are PetDetectionService and PetRecognitionService @OnJob handlers,
  //   VideoPetDetector and pet-buckets (both used only by PetDetectionService), and
  //   SharedSpaceRepository.deleteAllPets in the recognition reset; returns nothing to a user
  'src/gallery/repositories/pet-face.repository.ts::PetFaceRepository.getUnassignedPetFaces': REASON.processing,
  //   pet detection/recognition only: callers are PetDetectionService and PetRecognitionService @OnJob handlers,
  //   VideoPetDetector and pet-buckets (both used only by PetDetectionService), and
  //   SharedSpaceRepository.deleteAllPets in the recognition reset; returns nothing to a user
  'src/gallery/repositories/pet-face.repository.ts::PetFaceRepository.markVideoPetsSampled': REASON.processing,
  //   pet detection/recognition only: callers are PetDetectionService and PetRecognitionService @OnJob handlers,
  //   VideoPetDetector and pet-buckets (both used only by PetDetectionService), and
  //   SharedSpaceRepository.deleteAllPets in the recognition reset; returns nothing to a user
  'src/gallery/repositories/pet-face.repository.ts::PetFaceRepository.purgePetRecognitionArtifacts': REASON.processing,
  //   pet detection/recognition only: callers are PetDetectionService and PetRecognitionService @OnJob handlers,
  //   VideoPetDetector and pet-buckets (both used only by PetDetectionService), and
  //   SharedSpaceRepository.deleteAllPets in the recognition reset; returns nothing to a user
  'src/gallery/repositories/pet-face.repository.ts::PetFaceRepository.searchPets': REASON.processing,
  //   pet detection/recognition only: callers are PetDetectionService and PetRecognitionService @OnJob handlers,
  //   VideoPetDetector and pet-buckets (both used only by PetDetectionService), and
  //   SharedSpaceRepository.deleteAllPets in the recognition reset; returns nothing to a user
  'src/gallery/repositories/pet-face.repository.ts::PetFaceRepository.setPetsDetectedAt': REASON.processing,
  //   pet detection/recognition only: callers are PetDetectionService and PetRecognitionService @OnJob handlers,
  //   VideoPetDetector and pet-buckets (both used only by PetDetectionService), and
  //   SharedSpaceRepository.deleteAllPets in the recognition reset; returns nothing to a user
  'src/gallery/repositories/pet-face.repository.ts::PetFaceRepository.streamForPetDetectionJob': REASON.processing,
  //   pet detection/recognition only: callers are PetDetectionService and PetRecognitionService @OnJob handlers,
  //   VideoPetDetector and pet-buckets (both used only by PetDetectionService), and
  //   SharedSpaceRepository.deleteAllPets in the recognition reset; returns nothing to a user
  'src/gallery/repositories/pet-face.repository.ts::PetFaceRepository.streamVideosForPetSampling': REASON.processing,
  //   pet detection/recognition only: callers are PetDetectionService and PetRecognitionService @OnJob handlers,
  //   VideoPetDetector and pet-buckets (both used only by PetDetectionService), and
  //   SharedSpaceRepository.deleteAllPets in the recognition reset; returns nothing to a user
  'src/gallery/repositories/pet-face.repository.ts::withPetSearch': REASON.processing,

  // src/gallery/repositories/private-mode.repository.ts
  //   inner arrow of touchPeoplePicturedOn: selects the faces on the photos being marked/unmarked, to touch their
  //   people
  'src/gallery/repositories/private-mode.repository.ts::faces': REASON.privateMode,
  //   markPrivate: writes shared_space_person_face_audit rows for links on the photos being marked, so phones drop
  //   them
  'src/gallery/repositories/private-mode.repository.ts::PrivateModeRepository.deleteSpacePersonFaceLinksOn':
    REASON.privateMode,
  //   PrivateModeService.requireUnmarkAllowed/setPrivate: the Undo window check, reads the flags of the caller's own
  //   requested ids
  'src/gallery/repositories/private-mode.repository.ts::PrivateModeRepository.getMarkedSince': REASON.privateMode,
  //   PrivateModeService.setPrivate: returns which requested ids the caller owns (plus their video halves) to refuse
  //   others' photos
  'src/gallery/repositories/private-mode.repository.ts::PrivateModeRepository.getOwnedWithVideoHalves':
    REASON.privateMode,
  //   markPrivate: writes the #757 purge tombstones for the photos being marked
  'src/gallery/repositories/private-mode.repository.ts::PrivateModeRepository.purgeSpaceEdges': REASON.privateMode,
  //   markPrivate/unmarkPrivate: restamps the flags and touches the photos last (watermark race fix)
  'src/gallery/repositories/private-mode.repository.ts::PrivateModeRepository.stampLast': REASON.privateMode,
  //   mark/unmark: touches albums and Spaces covered by or holding the photos, so phones get the stand-in
  'src/gallery/repositories/private-mode.repository.ts::PrivateModeRepository.touchCoveredBy': REASON.privateMode,
  //   mark/unmark: touches the people pictured on the photos, so phones re-fetch their picture
  'src/gallery/repositories/private-mode.repository.ts::PrivateModeRepository.touchPeoplePicturedOn':
    REASON.privateMode,
  //   unmarkPrivate: no-op update of the face links on the photos so they are sent again
  'src/gallery/repositories/private-mode.repository.ts::PrivateModeRepository.touchSpacePersonFaceLinksOn':
    REASON.privateMode,
  //   mark/unmark: touches the stacks of the photos so phones get the stand-in
  'src/gallery/repositories/private-mode.repository.ts::PrivateModeRepository.touchStacksOf': REASON.privateMode,
  //   deletes the flags of the given ids (owner-checked in PrivateModeService.setPrivate / release)
  'src/gallery/repositories/private-mode.repository.ts::PrivateModeRepository.unmarkPrivate': REASON.privateMode,

  // src/gallery/repositories/smart-facet.repository.ts
  //   SQL fragment of searchOptionsPeopleProbe: tests a person profile for faces already joined from the scoped
  //   (private-checked) asset set; its own face EXISTS has no visibility filter, as for Locked
  'src/gallery/repositories/smart-facet.repository.ts::identityProfile': REASON.fragment,
  //   wraps an already-scoped asset set (searchOptionsScope: withTimeBucketAssetFilters applies
  //   withNotPrivate(privateViewer) in browse mode, the checked candidates table in query mode) in a CTE; adds no rows
  'src/gallery/repositories/smart-facet.repository.ts::materialized': REASON.fragment,
  //   inner arrow of getSmartFacetAlbumMembership: reads only ids from the temp table smart_search_facet_candidates,
  //   which createSmartFacetCandidates builds from buildSmartFacetCandidateQuery with
  //   .where(withNotPrivate(options.privateViewer)) (privateViewer from resolveViewerScope)
  'src/gallery/repositories/smart-facet.repository.ts::probe': REASON.fragment,
  //   reads only ids from the temp table smart_search_facet_candidates, which createSmartFacetCandidates builds from
  //   buildSmartFacetCandidateQuery with .where(withNotPrivate(options.privateViewer)) (privateViewer from
  //   resolveViewerScope)
  'src/gallery/repositories/smart-facet.repository.ts::SmartFacetRepository.buildSmartFacetFilteredAssetIds':
    REASON.checkedIds,
  //   computeSearchOptions passes scoped() = searchOptionsScope (browse: withTimeBucketAssetFilters →
  //   withNotPrivate(options.privateViewer); query: the checked candidates table); every row joins faces of that set
  'src/gallery/repositories/smart-facet.repository.ts::SmartFacetRepository.getSearchOptionsPeople': REASON.fragment,
  //   a global cache key of newest updateIds and pg_stat write counters, the same for every user; it says only that
  //   something changed somewhere
  'src/gallery/repositories/smart-facet.repository.ts::SmartFacetRepository.getSearchOptionsWatermark':
    REASON.notAPhotoFact,
  //   via buildSmartFacetFilteredAssetIds: reads only ids from the temp table smart_search_facet_candidates, which
  //   createSmartFacetCandidates builds from buildSmartFacetCandidateQuery with
  //   .where(withNotPrivate(options.privateViewer)) (privateViewer from resolveViewerScope)
  'src/gallery/repositories/smart-facet.repository.ts::SmartFacetRepository.getSmartFacetCameraMakes':
    REASON.checkedIds,
  //   via buildSmartFacetFilteredAssetIds: reads only ids from the temp table smart_search_facet_candidates, which
  //   createSmartFacetCandidates builds from buildSmartFacetCandidateQuery with
  //   .where(withNotPrivate(options.privateViewer)) (privateViewer from resolveViewerScope)
  'src/gallery/repositories/smart-facet.repository.ts::SmartFacetRepository.getSmartFacetCameraModels':
    REASON.checkedIds,
  //   via buildSmartFacetFilteredAssetIds: reads only ids from the temp table smart_search_facet_candidates, which
  //   createSmartFacetCandidates builds from buildSmartFacetCandidateQuery with
  //   .where(withNotPrivate(options.privateViewer)) (privateViewer from resolveViewerScope)
  'src/gallery/repositories/smart-facet.repository.ts::SmartFacetRepository.getSmartFacetCities': REASON.checkedIds,
  //   via buildSmartFacetFilteredAssetIds: reads only ids from the temp table smart_search_facet_candidates, which
  //   createSmartFacetCandidates builds from buildSmartFacetCandidateQuery with
  //   .where(withNotPrivate(options.privateViewer)) (privateViewer from resolveViewerScope)
  'src/gallery/repositories/smart-facet.repository.ts::SmartFacetRepository.getSmartFacetCountries': REASON.checkedIds,
  //   via buildSmartFacetFilteredAssetIds: reads only ids from the temp table smart_search_facet_candidates, which
  //   createSmartFacetCandidates builds from buildSmartFacetCandidateQuery with
  //   .where(withNotPrivate(options.privateViewer)) (privateViewer from resolveViewerScope)
  'src/gallery/repositories/smart-facet.repository.ts::SmartFacetRepository.getSmartFacetHasFavorites':
    REASON.checkedIds,
  //   via buildSmartFacetFilteredAssetIds: reads only ids from the temp table smart_search_facet_candidates, which
  //   createSmartFacetCandidates builds from buildSmartFacetCandidateQuery with
  //   .where(withNotPrivate(options.privateViewer)) (privateViewer from resolveViewerScope)
  'src/gallery/repositories/smart-facet.repository.ts::SmartFacetRepository.getSmartFacetMediaTypes': REASON.checkedIds,
  //   via buildSmartFacetFilteredAssetIds: reads only ids from the temp table smart_search_facet_candidates, which
  //   createSmartFacetCandidates builds from buildSmartFacetCandidateQuery with
  //   .where(withNotPrivate(options.privateViewer)) (privateViewer from resolveViewerScope)
  'src/gallery/repositories/smart-facet.repository.ts::SmartFacetRepository.getSmartFacetPeople': REASON.checkedIds,
  //   via buildSmartFacetFilteredAssetIds: reads only ids from the temp table smart_search_facet_candidates, which
  //   createSmartFacetCandidates builds from buildSmartFacetCandidateQuery with
  //   .where(withNotPrivate(options.privateViewer)) (privateViewer from resolveViewerScope)
  'src/gallery/repositories/smart-facet.repository.ts::SmartFacetRepository.getSmartFacetRatings': REASON.checkedIds,
  //   via buildSmartFacetFilteredAssetIds: reads only ids from the temp table smart_search_facet_candidates, which
  //   createSmartFacetCandidates builds from buildSmartFacetCandidateQuery with
  //   .where(withNotPrivate(options.privateViewer)) (privateViewer from resolveViewerScope)
  'src/gallery/repositories/smart-facet.repository.ts::SmartFacetRepository.getSmartFacetTags': REASON.checkedIds,
  //   via buildSmartFacetFilteredAssetIds: reads only ids from the temp table smart_search_facet_candidates, which
  //   createSmartFacetCandidates builds from buildSmartFacetCandidateQuery with
  //   .where(withNotPrivate(options.privateViewer)) (privateViewer from resolveViewerScope)
  'src/gallery/repositories/smart-facet.repository.ts::SmartFacetRepository.getSmartFacetTimeBuckets':
    REASON.checkedIds,
  //   getSearchOptionsAvailability passes scope() = searchOptionsScope (private-checked in both modes, see
  //   getSearchOptionsPeople)
  'src/gallery/repositories/smart-facet.repository.ts::SmartFacetRepository.searchOptionsPeopleProbe': REASON.fragment,

  // src/gallery/repositories/space-album.repository.ts
  //   LibraryManifestService.getManifest, the admin library manifest (GET /admin/users/{id}/library-manifest), which
  //   lists the Locked Folder and so private photos too (design: admin exceptions)
  'src/gallery/repositories/space-album.repository.ts::SpaceAlbumRepository.getOwnedAlbumIdsForAssets':
    REASON.likeLocked,
  //   deletes only the ids getContributedAssetIds returned for the caller (now viewer-checked); returns nothing
  'src/gallery/repositories/space-album.repository.ts::SpaceAlbumRepository.removeContributedAssetIds': REASON.write,

  // src/gallery/repositories/spatial-scene.repository.ts
  //   SpatialSceneService.getChoices (admin route): one server-wide count of per-photo choices, names no photo
  'src/gallery/repositories/spatial-scene.repository.ts::SpatialSceneRepository.countOffers': REASON.notAPhotoFact,
  //   SpatialSceneService.clearChoices (admin housekeeping): deletes every choice, returns a count
  'src/gallery/repositories/spatial-scene.repository.ts::SpatialSceneRepository.deleteOffers': REASON.write,
  //   SpatialSceneService.getDepthMap after requireAccess AssetView, setOffer after requireActionable
  //   (requireAssetEditAccess: checkAccess + withoutPrivateDenied); asset-response-overlay inside AssetService.get
  //   after requireAccess AssetRead
  'src/gallery/repositories/spatial-scene.repository.ts::SpatialSceneRepository.get': REASON.checkedIds,
  //   SpatialSceneService.handleSpatialScene (@OnJob SpatialScene); also requireActionable after
  //   requireAssetEditAccess (private-narrowed)
  'src/gallery/repositories/spatial-scene.repository.ts::SpatialSceneRepository.getForJob': REASON.processing,
  //   asset-response-overlay (AssetService.get → applyAssetResponseOverlay) after requireAccess AssetRead on the id,
  //   narrowed by withPrivateNarrowing
  'src/gallery/repositories/spatial-scene.repository.ts::SpatialSceneRepository.getOffer': REASON.checkedIds,
  //   GalleryBaseService.getGalleryThumbnailFolderPaths <- IntegrityService.handleUntrackedFiles (@OnJob
  //   IntegrityUntrackedFiles)
  'src/gallery/repositories/spatial-scene.repository.ts::SpatialSceneRepository.getPathsByPaths': REASON.processing,
  //   SpatialSceneService.setOffer after requireActionable (requireAssetEditAccess, private-narrowed)
  'src/gallery/repositories/spatial-scene.repository.ts::SpatialSceneRepository.setOffer': REASON.write,
  //   SpatialSceneService.handleQueueSpatialScene (@OnJob SpatialSceneQueueAll)
  'src/gallery/repositories/spatial-scene.repository.ts::SpatialSceneRepository.streamForQueue': REASON.processing,

  // src/gallery/repositories/switch-to-immich.repository.ts
  //   SwitchToImmichService (immich-admin switch-to-immich): server-wide row counts for the admin's switch check
  'src/gallery/repositories/switch-to-immich.repository.ts::SwitchToImmichRepository.countGalleryData':
    REASON.notAPhotoFact,
  //   SwitchToImmichService: server-wide count of S3 paths, to refuse the switch while files are on S3
  'src/gallery/repositories/switch-to-immich.repository.ts::SwitchToImmichRepository.countS3Files':
    REASON.notAPhotoFact,

  // src/gallery/repositories/video-face.repository.ts
  //   video-face-detector applyTracks, run from the AssetDetectFaces job (handleDetectFaces)
  'src/gallery/repositories/video-face.repository.ts::VideoFaceRepository.apply': REASON.processing,
  //   video-face-detector mayRecognize, in the face detection job
  'src/gallery/repositories/video-face.repository.ts::VideoFaceRepository.getBestSightingScore': REASON.processing,
  //   video-face-detector detect, in the face detection job
  'src/gallery/repositories/video-face.repository.ts::VideoFaceRepository.getForDetect': REASON.processing,
  //   path of one face's best frame; every caller picks the face first under the check:
  //   VideoFaceService.getFaceThumbnail / GalleryPeopleService.getFaceThumbnail (requireAccess on the face's asset),
  //   SharedSpaceService person thumbnails (isPrivateFaceFor → spacePersonStandIn with privateViewer), person-viewer-
  //   reads thumbnail (getRepresentativeFaces with privateViewer), face-repair admin (isPrivateForOthers)
  'src/gallery/repositories/video-face.repository.ts::VideoFaceRepository.getFramePath': REASON.fragment,
  //   GalleryBaseService.getGalleryThumbnailFolderPaths <- IntegrityService.handleUntrackedFiles (@OnJob
  //   IntegrityUntrackedFiles)
  'src/gallery/repositories/video-face.repository.ts::VideoFaceRepository.getPathsByPaths': REASON.processing,
  //   person ids whose cover is one of the given faces, to queue PersonGenerateThumbnail: video detectors (jobs) and
  //   VideoFaceService.refreshThumbnails/queuePersonThumbnails after split/move/merge/sighting changes on faces
  //   checked with requireAccess FaceDelete; returns no photo
  'src/gallery/repositories/video-face.repository.ts::VideoFaceRepository.getPeopleRepresentedBy': REASON.write,
  //   backend-media-server getPersonThumbnailSource <- MediaService.handleGeneratePersonThumbnail (@OnJob
  //   PersonGenerateThumbnail); covers are swapped for stand-ins at read time
  'src/gallery/repositories/video-face.repository.ts::VideoFaceRepository.getRepresentativeFramePath':
    REASON.processing,
  //   VideoFaceService.getFaceFrame/getSightings/getSightingThumbnail after getReadableFace (requireAccess on
  //   face.assetId, narrowed by withPrivateNarrowing); removeSighting/restoreSighting after requireAccess FaceDelete
  //   (face ids, narrowed)
  'src/gallery/repositories/video-face.repository.ts::VideoFaceRepository.getSightings': REASON.checkedIds,
  //   video-face-detector mayStartPerson, in the face detection/recognition jobs
  'src/gallery/repositories/video-face.repository.ts::VideoFaceRepository.isVideoFace': REASON.processing,
  //   VideoFaceService.moveSighting / mergeFaces after requireAccess FaceDelete on the face ids (narrowed for private
  //   faces)
  'src/gallery/repositories/video-face.repository.ts::VideoFaceRepository.moveSightings': REASON.write,
  //   video-face-detector queueMissing (a queue-all job)
  'src/gallery/repositories/video-face.repository.ts::VideoFaceRepository.streamUnsampled': REASON.processing,
  //   inner helper of setSightings (detector job), splitSighting and moveSightings (user actions after requireAccess
  //   FaceDelete)
  'src/gallery/repositories/video-face.repository.ts::writeSightings': REASON.write,

  // src/gallery/repositories/video-trim.repository.ts
  //   GalleryAssetService.removeTrim after requireAccess(AssetEditDelete, [id]) (gallery-asset.service.ts:174-177)
  'src/gallery/repositories/video-trim.repository.ts::VideoTrimRepository.delete': REASON.write,
  //   VideoTrimService thumbnail/trim job (video-trim.service.ts:38)
  'src/gallery/repositories/video-trim.repository.ts::VideoTrimRepository.get': REASON.processing,
  //   GalleryAssetService.getTrim / setTrim after requireAccess(AssetRead / AssetEditCreate, [id]) (gallery-
  //   asset.service.ts:96-109)
  'src/gallery/repositories/video-trim.repository.ts::VideoTrimRepository.getForTrim': REASON.checkedIds,
  //   VideoTrimService encode job (video-trim.service.ts:167)
  'src/gallery/repositories/video-trim.repository.ts::VideoTrimRepository.setDuration': REASON.processing,

  // src/gallery/utils/album-stack-collapse.ts
  //   used inside AssetRepository.getTimeBucket's stacked lateral, which already has
  //   .where(notPrivateWhere(options.privateViewer, 'stacked.id', 'stacked.ownerId')), and by withAlbumStackCollapse
  //   over withTimeBucketAssetFilters (withNotPrivate)
  'src/gallery/utils/album-stack-collapse.ts::albumStackBadge': REASON.fragment,

  // src/gallery/utils/asset-owner-tags.ts
  //   subquery used only by TagRepository.replaceAssetTags in MetadataService (metadata extraction job): the owner's
  //   tag ids on that asset
  'src/gallery/utils/asset-owner-tags.ts::assetOwnerTagIds': REASON.processing,

  // src/gallery/utils/asset-private.ts
  //   the private check itself: the asset_private rows notPrivateFor / isPrivate test (asset-private.ts:72-103)
  'src/gallery/utils/asset-private.ts::privateRows': REASON.privateMode,

  // src/gallery/utils/database.ts
  //   an EXISTS predicate over tag_asset for the outer asset row; composed into search/timeline queries that apply the
  //   check on asset
  'src/gallery/utils/database.ts::hasAnyTagOrChild': REASON.fragment,
  //   a WHERE predicate on asset_face (pet embedding or pet person); composed into the caller query, which applies or
  //   is classified for the check
  'src/gallery/utils/database.ts::petFacePredicate': REASON.fragment,

  // src/gallery/utils/identity-favorite.ts
  //   favourite flag helper of the person reads, which apply the check
  'src/gallery/utils/identity-favorite.ts::identityFavorite': REASON.fragment,
  //   identity merge and person sidecar import write (identity-favorite.ts:64, person-sidecar.ts:104)
  'src/gallery/utils/identity-favorite.ts::reconcileIdentityFavorites': REASON.processing,

  // src/gallery/utils/memory-access.ts
  //   used only by memoryNotOnlyPrivate, which wraps each use in notPrivateFor(eb, privateViewer)
  'src/gallery/utils/memory-access.ts::memoryAssets': REASON.fragment,

  // src/gallery/utils/person-private.ts
  //   private mode's own: the faces getSpacePersonViewerFields and the stand-in count and choose (person-
  //   private.ts:78-103)
  'src/gallery/utils/person-private.ts::spacePersonFaces': REASON.privateMode,

  // src/gallery/utils/person-sidecar.ts
  //   list rule (is a pet listed) used by PersonRepository.getAllForUser and getNumberOfPeople, both of which apply
  //   notPrivateSql(privateViewer)
  'src/gallery/utils/person-sidecar.ts::personIsListed': REASON.fragment,
  //   writes person_identity for a person id: ensurePersonIdentity, mergePersonProfile, updatePersonIdentity,
  //   detachScopedProfileIn — all person-level writes on checked person ids or jobs
  'src/gallery/utils/person-sidecar.ts::setPersonIdentity': REASON.write,

  // src/gallery/utils/person-type.ts
  //   updatePersonWithType <- person update after requireAccess PersonUpdate: changes person/pet type, person-level
  'src/gallery/utils/person-type.ts::updatePersonType': REASON.write,

  // src/gallery/utils/private-sync.ts
  //   sync delete arm that starts from asset_private itself to send deletes for photos just marked private (floors on
  //   the path and session, design "Marking deletes it from their phones")
  'src/gallery/utils/private-sync.ts::albumPrivateDeleteArm': REASON.privateMode,
  //   sync delete arm that starts from asset_private itself to send deletes for photos just marked private (floors on
  //   the path and session, design "Marking deletes it from their phones")
  'src/gallery/utils/private-sync.ts::partnerPrivateDeleteArm': REASON.privateMode,

  // src/gallery/utils/projected-duration.ts
  //   a column (the trim's duration) of the outer asset row, selected after asset.* by queries that apply the check on
  //   that row
  'src/gallery/utils/projected-duration.ts::projectedDuration': REASON.fragment,

  // src/gallery/utils/stack-stand-in.ts
  //   private mode's own: the stack members stackShownBy and standInId choose among (stack-stand-in.ts:38-63)
  'src/gallery/utils/stack-stand-in.ts::liveMembers': REASON.privateMode,
  //   StackRepository.search filter for primaryAssetId (stack.repository.ts:99); the search applies stackShownBy
  'src/gallery/utils/stack-stand-in.ts::stackHoldingAsset': REASON.fragment,

  // src/gallery/utils/video-face-search.ts
  //   fragment of SearchRepository.searchFaces, called only from jobs: handleRecognizeFaces (@OnJob
  //   FacialRecognition), PersonSuggestionScan / SpacePersonSuggestionScan, face-repair runRepair, shared-space
  //   reconciliation
  'src/gallery/utils/video-face-search.ts::notOtherFaceOfSameVideo': REASON.processing,
  //   used only by notOtherFaceOfSameVideo, the recognition-job face search
  'src/gallery/utils/video-face-search.ts::personsSeenWith': REASON.processing,

  // src/gallery/utils/viewer-albums.ts
  //   album membership predicate composed by reads that each apply the check
  'src/gallery/utils/viewer-albums.ts::inViewerAlbum': REASON.fragment,

  // src/repositories/access.repository.ts
  //   grants activity ids by album ownership; activity rows and their asset links are read by
  //   ActivityRepository.search with the private check
  'src/repositories/access.repository.ts::ActivityAccess.checkAlbumOwnerAccess': REASON.notAPhotoFact,
  //   grants album ids where the user may comment; an asset id on the new activity is checked separately by
  //   requireAssetNotPrivateFor(access, auth, dto.assetId) in ActivityService.create
  'src/repositories/access.repository.ts::ActivityAccess.checkCreateAccess': REASON.notAPhotoFact,
  //   grants the user's own activity ids; says nothing about a photo
  'src/repositories/access.repository.ts::ActivityAccess.checkOwnerAccess': REASON.notAPhotoFact,
  //   grants album ids the user owns; album contents are narrowed where read (time-bucket filter withNotPrivate,
  //   withAlbumCovers)
  'src/repositories/access.repository.ts::AlbumAccess.checkOwnerAccess': REASON.notAPhotoFact,
  //   grants album ids shared with the user; album contents are narrowed where read
  'src/repositories/access.repository.ts::AlbumAccess.checkSharedAlbumAccess': REASON.notAPhotoFact,
  //   a checkAccess grant query: checkAccess (utils/access.ts:130) runs every decision through withPrivateNarrowing
  //   (gallery/utils/access-private.ts), which removes getDeniedIds(privateViewer(auth), 'asset', ids) from what this
  //   grants
  'src/repositories/access.repository.ts::AssetAccess.checkAlbumAccess': REASON.checkedIds,
  //   a checkAccess grant query: checkAccess (utils/access.ts:130) runs every decision through withPrivateNarrowing
  //   (gallery/utils/access-private.ts), which removes getDeniedIds(privateViewer(auth), 'asset', ids) from what this
  //   grants
  'src/repositories/access.repository.ts::AssetAccess.checkOwnerAccess': REASON.checkedIds,
  //   a checkAccess grant query: checkAccess (utils/access.ts:130) runs every decision through withPrivateNarrowing
  //   (gallery/utils/access-private.ts), which removes getDeniedIds(privateViewer(auth), 'asset', ids) from what this
  //   grants
  'src/repositories/access.repository.ts::AssetAccess.checkPartnerAccess': REASON.checkedIds,
  //   a checkAccess grant query: checkAccess (utils/access.ts:130) runs every decision through withPrivateNarrowing
  //   (gallery/utils/access-private.ts), which removes getDeniedIds(privateViewer(auth), 'assetFile', ids) from what
  //   this grants
  'src/repositories/access.repository.ts::AssetFileAccess.checkOwnerAccess': REASON.checkedIds,
  //   grants duplicate group ids to the owner of their photos; the group's photos are narrowed where read
  //   (DuplicateService getAll/delete/deleteAll pass privateViewerArgs(auth))
  'src/repositories/access.repository.ts::DuplicateAccess.checkOwnerAccess': REASON.notAPhotoFact,
  //   grants person ids; a person's photos and covers are narrowed where read (person-private.ts stand-ins,
  //   privateViewerOptionArgs)
  'src/repositories/access.repository.ts::PersonAccess.checkAccess': REASON.notAPhotoFact,
  //   a checkAccess grant query: checkAccess (utils/access.ts:130) runs every decision through withPrivateNarrowing
  //   (gallery/utils/access-private.ts), which removes getDeniedIds(privateViewer(auth), 'face', ids) from what this
  //   grants for face.*, PersonCreate and PersonReassign
  'src/repositories/access.repository.ts::PersonAccess.checkFaceOwnerAccess': REASON.checkedIds,
  //   grants stack ids to their owner; stack reads use stand-ins and privateViewerArgs (StackService)
  'src/repositories/access.repository.ts::StackAccess.checkOwnerAccess': REASON.notAPhotoFact,

  // src/repositories/activity.repository.ts
  //   ActivityService.delete after requireAccess ActivityDelete (own activity, or album owner); the service uses only
  //   deleted.albumId to notify members, nothing about the photo is returned
  'src/repositories/activity.repository.ts::ActivityRepository.delete': REASON.write,

  // src/repositories/album.repository.ts
  //   inserts album_asset rows for ids checked by addAssets (checkAccess with AlbumAssetCreate etc., private-aware) or
  //   by addToSharedLink after upload; returns nothing
  'src/repositories/album.repository.ts::AlbumRepository.addAssetIds': REASON.write,
  //   AlbumService.addAssetsToAlbums / DuplicateService.resolveGroup: inserts rows for ids checkAccess allowed; the
  //   result is built with withoutPrivateHidden
  'src/repositories/album.repository.ts::AlbumRepository.addAssetIdsToAlbums': REASON.write,
  //   private builder of getAll/getAllIds; album rows only. AlbumService.getAll/getStatistics-style callers wrap
  //   covers with withAlbumCovers and counts with albumListMetadataScope(auth); user-admin and map callers use ids
  //   only
  'src/repositories/album.repository.ts::AlbumRepository.buildAlbumBaseQuery': REASON.fragment,
  //   AssetService.copy: after requireAccess on source and target ids (AssetCopy, private-aware); copies album
  //   membership, returns nothing
  'src/repositories/album.repository.ts::AlbumRepository.copyAlbums': REASON.write,
  //   AlbumService.create: albumAssets are checked with checkAccess (AssetShare) before; response via mapWithMetadata
  //   / withAlbumCovers
  'src/repositories/album.repository.ts::AlbumRepository.create': REASON.write,
  //   AlbumService.delete after requireAccess AlbumDelete; album-level
  'src/repositories/album.repository.ts::AlbumRepository.delete': REASON.write,
  //   UserService.handleUserDelete (@OnJob UserDelete)
  'src/repositories/album.repository.ts::AlbumRepository.deleteAll': REASON.processing,
  //   asset.util addAssets/removeAssets and AlbumService.addAssetsToAlbums wrap its result in
  //   withoutPrivateHidden(access, auth, ...) so a private id reads as absent
  'src/repositories/album.repository.ts::AlbumRepository.getAssetIds': REASON.checkedIds,
  //   AlbumService.getAll(assetId): returns [] first when privateAssetHidden(access, auth, assetId) (getDeniedIds with
  //   privateViewer(auth))
  'src/repositories/album.repository.ts::AlbumRepository.getByAssetId': REASON.checkedIds,
  //   DuplicateService.resolveGroup: after requireAccess on the group's asset ids (Duplicate/AssetUpdate, private-
  //   aware); album ids for the ids being merged
  'src/repositories/album.repository.ts::AlbumRepository.getByAssetIds': REASON.checkedIds,
  //   album row with users and shared link: AlbumService.findOrFail (get/update/addAssets, after requireAccess Album*;
  //   covers through getAlbumResponseOverlay/withAlbumCovers), notification jobs (cover via albumCoverForEveryone),
  //   linkAlbum/unlinkAlbum (album name only), addToSharedLink (user ids only)
  'src/repositories/album.repository.ts::AlbumRepository.getById': REASON.fragment,
  //   user ids of an album's members (album/shared-link/duplicate/activity services)
  'src/repositories/album.repository.ts::AlbumRepository.getUserIds': REASON.notAPhotoFact,
  //   asset.util removeAssets (ids checked by checkAccess AlbumAssetDelete) and
  //   RuleMemoryService.reconcileMemoryOverlap (job); returns nothing
  'src/repositories/album.repository.ts::AlbumRepository.removeAssetIds': REASON.write,
  //   AssetVisibilityTransitionService (asset moved to Locked/Hidden, ids already checked by the visibility update)
  //   and MetadataService.linkLivePhotos (job)
  'src/repositories/album.repository.ts::AlbumRepository.removeAssetsFromAll': REASON.write,
  //   UserAdminService.restore (admin): restores a user's own albums; album-level
  'src/repositories/album.repository.ts::AlbumRepository.restoreAll': REASON.write,
  //   UserAdminService.delete (admin): soft-deletes a user's own albums; album-level
  'src/repositories/album.repository.ts::AlbumRepository.softDeleteAll': REASON.write,
  //   AlbumService.update (the thumbnail id is checked with getAlbumAssetIdsForViewer and privateAssetHidden),
  //   addAssets/addAssetsToAlbums (cover set to an id checkAccess allowed); returns the album through
  //   mapWithMetadata/withAlbumCovers
  'src/repositories/album.repository.ts::AlbumRepository.update': REASON.write,
  //   builder of updateThumbnails: the stored automatic cover may be a private photo; every cover read swaps it for a
  //   stand-in (withAlbumCovers / getAlbumResponseOverlay / albumCoverForEveryone)
  'src/repositories/album.repository.ts::AlbumRepository.updateThumbnailBuilder': REASON.privateMode,
  //   AlbumService.getAll/get/removeAssets refresh the stored automatic cover; stored covers are kept and others get
  //   stand-ins at read time (withAlbumCovers)
  'src/repositories/album.repository.ts::AlbumRepository.updateThumbnails': REASON.privateMode,
  //   inner arrow of getByAssetId; its caller AlbumService.getAll applies privateAssetHidden first
  'src/repositories/album.repository.ts::isSpaceShareable': REASON.fragment,

  // src/repositories/app-metrics.repository.ts
  //   telemetry snapshot for AppMetricsService (Prometheus): counts and bytes per type and per owner, no photo ids;
  //   the admin's per-user counts include private photos by design (UserAdminService.getStatistics passes PROCESSING)
  'src/repositories/app-metrics.repository.ts::AppMetricsRepository.getAssetMetrics': REASON.notAPhotoFact,
  //   telemetry snapshot for AppMetricsService (Prometheus): counts and bytes per type and per owner, no photo ids;
  //   the admin's per-user counts include private photos by design (UserAdminService.getStatistics passes PROCESSING)
  'src/repositories/app-metrics.repository.ts::AppMetricsRepository.getPersonMetrics': REASON.notAPhotoFact,

  // src/repositories/asset-edit.repository.ts
  //   AssetService.getAssetEdits after requireAccess(AssetRead, [id]) (asset.service.ts:711-713)
  'src/repositories/asset-edit.repository.ts::AssetEditRepository.getAll': REASON.checkedIds,
  //   JobService edit/trim done (job.service.ts:150); the push goes through sendAssetEditReady, which uses
  //   clientSendAsset and checkAccess for the initiator (asset-edit-ready.ts:37-50)
  'src/repositories/asset-edit.repository.ts::AssetEditRepository.getWithSyncInfo': REASON.processing,
  //   AssetService.editAsset / removeAssetEdits after the edit access check (asset.service.ts:776, 801)
  'src/repositories/asset-edit.repository.ts::AssetEditRepository.replaceAll': REASON.write,

  // src/repositories/asset-favorite.repository.ts
  //   afterDuplicateGroupResolve on checked ids (duplicate-resolve.ts:92)
  'src/repositories/asset-favorite.repository.ts::AssetFavoriteRepository.mergeOnto': REASON.write,
  //   the caller own favourite rows after requireAccess(AssetRead, dto.ids) (gallery-asset.service.ts:50-54)
  'src/repositories/asset-favorite.repository.ts::AssetFavoriteRepository.removeAll': REASON.write,

  // src/repositories/asset-file.repository.ts
  //   AssetFileService.delete after requireAccess AssetFileDelete (narrowed by withPrivateNarrowing for assetFile ids)
  'src/repositories/asset-file.repository.ts::AssetFileRepository.delete': REASON.write,
  //   AssetFileService.get/download/delete after requireAccess AssetFileRead/Download/Delete (withPrivateNarrowing,
  //   'assetFile')
  'src/repositories/asset-file.repository.ts::AssetFileRepository.get': REASON.checkedIds,
  //   AssetFileService.search after requireAccess AssetRead on dto.assetId (withPrivateNarrowing, 'asset')
  'src/repositories/asset-file.repository.ts::AssetFileRepository.search': REASON.checkedIds,

  // src/repositories/asset-job.repository.ts
  //   private builder used only by streamForEncodeClip (@OnJob SmartSearchQueueAll) and streamForDetectFacesJob
  //   (@OnJob AssetDetectFacesQueueAll)
  'src/repositories/asset-job.repository.ts::AssetJobRepository.assetsWithPreviews': REASON.processing,
  //   NotificationService.getAlbumThumbnailAttachment: the id comes from albumCoverForEveryone (isPrivateForOthers,
  //   else a cover stand-in via getCoverStandIns(..., undefined)), so an email never carries a private cover
  'src/repositories/asset-job.repository.ts::AssetJobRepository.getAlbumThumbnailFiles': REASON.checkedIds,
  //   AssetService.handleAssetDeletion (@OnJob AssetDelete)
  'src/repositories/asset-job.repository.ts::AssetJobRepository.getForAssetDeletion': REASON.processing,
  //   AssetUploadService.removeStaleUpload (@OnJob AssetUploadCleanup)
  'src/repositories/asset-job.repository.ts::AssetJobRepository.getForAssetUploadCleanupJob': REASON.processing,
  //   SmartInfoService.handleEncodeClip (@OnJob SmartSearch)
  'src/repositories/asset-job.repository.ts::AssetJobRepository.getForClipEncoding': REASON.processing,
  //   PersonService.handleDetectFaces (@OnJob AssetDetectFaces)
  'src/repositories/asset-job.repository.ts::AssetJobRepository.getForDetectFacesJob': REASON.processing,
  //   MediaService.handleGenerateThumbnails / handleAssetEditThumbnailGeneration and
  //   VideoTrimService.handleVideoTrimGenerate (all @OnJob)
  'src/repositories/asset-job.repository.ts::AssetJobRepository.getForGenerateThumbnailJob': REASON.processing,
  //   MetadataService.handleMetadataExtraction (@OnJob AssetExtractMetadata)
  'src/repositories/asset-job.repository.ts::AssetJobRepository.getForMetadataExtraction': REASON.processing,
  //   MediaService.handleAssetMigration (@OnJob AssetFileMigration)
  'src/repositories/asset-job.repository.ts::AssetJobRepository.getForMigrationJob': REASON.processing,
  //   OcrService.handleOcr (@OnJob Ocr); AssetService.getOcr calls assetRepository.getForOcr, a different method
  'src/repositories/asset-job.repository.ts::AssetJobRepository.getForOcr': REASON.processing,
  //   DuplicateService.handleSearchDuplicates (@OnJob AssetDetectDuplicates)
  'src/repositories/asset-job.repository.ts::AssetJobRepository.getForSearchDuplicatesJob': REASON.processing,
  //   MetadataService.handleSidecarCheck (@OnJob SidecarCheck)
  'src/repositories/asset-job.repository.ts::AssetJobRepository.getForSidecarCheckJob': REASON.processing,
  //   MetadataService.handleSidecarWrite (@OnJob SidecarWrite)
  'src/repositories/asset-job.repository.ts::AssetJobRepository.getForSidecarWriteJob': REASON.processing,
  //   MediaService.handleVideoConversion (@OnJob AssetEncodeVideo) and DataSaverVideoService.handleDataSaverVideo
  //   (@OnJob AssetEncodeDataSaverVideo)
  'src/repositories/asset-job.repository.ts::AssetJobRepository.getForVideoConversion': REASON.processing,
  //   MetadataService.handleSidecarWrite (@OnJob SidecarWrite)
  'src/repositories/asset-job.repository.ts::AssetJobRepository.getLockedPropertiesForMetadataExtraction':
    REASON.processing,
  //   private builder used only by getForStorageTemplateJob / streamForStorageTemplateJob
  //   (StorageTemplateService.handleMigrationSingle / handleMigration, @OnJob)
  'src/repositories/asset-job.repository.ts::AssetJobRepository.storageTemplateAssetQuery': REASON.processing,
  //   AssetUploadService.removeStaleUploads (@OnJob AssetUploadCleanupQueueAll)
  'src/repositories/asset-job.repository.ts::AssetJobRepository.streamForAssetUploadCleanupJob': REASON.processing,
  //   AssetService.handleAssetDeletionCheck (@OnJob AssetDeleteCheck)
  'src/repositories/asset-job.repository.ts::AssetJobRepository.streamForDeletedJob': REASON.processing,
  //   SmartInfoService.handleQueueEncodeClip (@OnJob SmartSearchQueueAll)
  'src/repositories/asset-job.repository.ts::AssetJobRepository.streamForEncodeClip': REASON.processing,
  //   MetadataService.handleQueueMetadataExtraction (@OnJob AssetExtractMetadataQueueAll)
  'src/repositories/asset-job.repository.ts::AssetJobRepository.streamForMetadataExtraction': REASON.processing,
  //   MediaService.handleQueueMigration (@OnJob FileMigrationQueueAll)
  'src/repositories/asset-job.repository.ts::AssetJobRepository.streamForMigrationJob': REASON.processing,
  //   OcrService.handleQueueOcr (@OnJob OcrQueueAll)
  'src/repositories/asset-job.repository.ts::AssetJobRepository.streamForOcrJob': REASON.processing,
  //   DuplicateService.handleQueueSearchDuplicates (@OnJob AssetDetectDuplicatesQueueAll)
  'src/repositories/asset-job.repository.ts::AssetJobRepository.streamForSearchDuplicates': REASON.processing,
  //   MetadataService.handleQueueSidecar (@OnJob SidecarQueueAll)
  'src/repositories/asset-job.repository.ts::AssetJobRepository.streamForSidecar': REASON.processing,
  //   MediaService.handleQueueGenerateThumbnails (@OnJob AssetGenerateThumbnailsQueueAll)
  'src/repositories/asset-job.repository.ts::AssetJobRepository.streamForThumbnailJob': REASON.processing,
  //   MediaService.handleQueueVideoConversion (@OnJob AssetEncodeVideoQueueAll)
  'src/repositories/asset-job.repository.ts::AssetJobRepository.streamForVideoConversion': REASON.processing,

  // src/repositories/asset-upload.repository.ts
  //   resumable upload completion (asset-upload.service.ts:354) of the caller own new upload
  'src/repositories/asset-upload.repository.ts::AssetUploadRepository.complete': REASON.processing,
  //   upload cleanup (asset-upload.service.ts:386)
  'src/repositories/asset-upload.repository.ts::AssetUploadRepository.delete': REASON.processing,
  //   the caller own in-progress upload by id (asset-upload.service.ts:390); upload status answers the same for Locked
  //   Folder photos
  'src/repositories/asset-upload.repository.ts::AssetUploadRepository.get': REASON.likeLocked,
  //   upload duplicate check on the caller own photos (asset-upload.service.ts:311, 332); Locked Folder photos answer
  //   the same
  'src/repositories/asset-upload.repository.ts::AssetUploadRepository.getByChecksum': REASON.likeLocked,
  //   upload cleanup (asset-upload.service.ts:381)
  'src/repositories/asset-upload.repository.ts::AssetUploadRepository.getSidecarPath': REASON.processing,
  //   upload sidecar write (asset-upload.service.ts:235)
  'src/repositories/asset-upload.repository.ts::AssetUploadRepository.update': REASON.processing,

  // src/repositories/asset.repository.ts
  //   getByChecksums ← AssetMediaService.bulkUploadCheck (asset-media.service.ts:317): the caller's own photos by
  //   checksum, the DUPLICATE answer for upload; no visibility filter, so Locked Folder photos answer the same (design
  //   table: upload duplicate checks)
  'src/repositories/asset.repository.ts::AssetRepository._getByChecksumsWithTombstones': REASON.likeLocked,
  //   getForOriginal/getForOriginals ← AssetMediaService.downloadOriginal and DownloadService.downloadArchive, both
  //   after requireAccess(AssetDownload) on those ids
  'src/repositories/asset.repository.ts::AssetRepository.buildGetForOriginal': REASON.checkedIds,
  //   no caller in src (checked with grep): AssetService.deleteAll calls updateAll, user deletion goes through the
  //   asset delete jobs
  'src/repositories/asset.repository.ts::AssetRepository.deleteAll': REASON.unused,
  //   AssetService.deleteBulkMetadata after requireAssetEditAccess on every assetId (asset.service.ts ~624)
  'src/repositories/asset.repository.ts::AssetRepository.deleteBulkMetadata': REASON.write,
  //   MetadataService sidecar job (metadata.service.ts:504)
  'src/repositories/asset.repository.ts::AssetRepository.deleteFile': REASON.processing,
  //   file cleanup in jobs: MediaService (media.service.ts:661, 888), IntegrityService (integrity.service.ts:199,
  //   733), VideoTrimService (video-trim.service.ts:62)
  'src/repositories/asset.repository.ts::AssetRepository.deleteFiles': REASON.processing,
  //   AssetService.deleteMetadataByKey after requireAssetEditAccess([id]) (asset.service.ts:618)
  'src/repositories/asset.repository.ts::AssetRepository.deleteMetadataByKey': REASON.write,
  //   private retry inside upsertJobStatus/upsertFiles (asset.repository.ts:473, 1282), job writes after a stale-FK
  //   error
  'src/repositories/asset.repository.ts::AssetRepository.filterRowsForExistingAssets': REASON.processing,
  //   MetadataService live-photo linking job (metadata.service.ts:213), owner-scoped, stored not returned
  'src/repositories/asset.repository.ts::AssetRepository.findLivePhotoMatch': REASON.processing,
  //   MetadataService motion-photo extraction job (metadata.service.ts:764, 795)
  'src/repositories/asset.repository.ts::AssetRepository.getByChecksum': REASON.processing,
  //   MemoryService.createOnThisDayMemories job (memory.service.ts:83) stores memories; the memory reads apply the
  //   check
  'src/repositories/asset.repository.ts::AssetRepository.getByDayOfYear': REASON.processing,
  //   callers: asset-update-hooks.ts:84 (prior visibilities of ids the update checked), AssetService update push
  //   (asset.service.ts:296, ids checked, sent through clientSendAssets which applies the check),
  //   GalleryStackService.onAssetsTrash (event, processing), PrivateModeService.releaseBatch (private mode's own
  //   release)
  'src/repositories/asset.repository.ts::AssetRepository.getByIds': REASON.checkedIds,
  //   explore (search.service.ts:128,140) on ids from getAssetIdByCity/getRecentlyCreatedAssetIds, both with
  //   privateViewerArgs; job.service.ts:188 and notification.service.ts:224 push to the owner through clientSendAsset
  //   (private-outbound.ts), which applies the check
  'src/repositories/asset.repository.ts::AssetRepository.getByIdsWithAllRelationsButStacks': REASON.checkedIds,
  //   LibraryService scan job (library.service.ts:659)
  'src/repositories/asset.repository.ts::AssetRepository.getByLibraryIdAndOriginalPath': REASON.processing,
  //   user-methods.ts:17 for GET /users/me/heatmap and the admin's per-user heatmap: counts the user's Locked Folder
  //   photos, so private too (design: "the calendar heatmap counts them"; owner decision 2026-12-27)
  'src/repositories/asset.repository.ts::AssetRepository.getCalendarHeatmap': REASON.likeLocked,
  //   CliService and StorageService path checks (cli.service.ts:209, storage.service.ts:110)
  'src/repositories/asset.repository.ts::AssetRepository.getFileSamples': REASON.processing,
  //   AssetService.copy after requireAccess(AssetCopy, [sourceId, targetId]) (asset.service.ts:318)
  'src/repositories/asset.repository.ts::AssetRepository.getForCopy': REASON.checkedIds,
  //   AssetService.editAsset after requireAccess(AssetEditCreate) (asset.service.ts:721); GalleryAssetService adjust
  //   after the same edit access (gallery-asset.service.ts:203)
  'src/repositories/asset.repository.ts::AssetRepository.getForEdit': REASON.checkedIds,
  //   PersonService.getFacesById after requireAccess(AssetRead, [dto.id]) (person.service.ts:261)
  'src/repositories/asset.repository.ts::AssetRepository.getForFaces': REASON.checkedIds,
  //   MetadataService tag extraction job (metadata.service.ts:684)
  'src/repositories/asset.repository.ts::AssetRepository.getForMetadataExtractionTags': REASON.processing,
  //   AssetService.getOcr after requireAccess(AssetRead, [id]) (asset.service.ts:559)
  'src/repositories/asset.repository.ts::AssetRepository.getForOcr': REASON.checkedIds,
  //   AssetMediaService.viewThumbnail after requireAccess(AssetView) (asset-media.service.ts:268);
  //   BackendMediaServer.getFaceThumbnailSource, whose callers pick the face through reads with the viewer and then
  //   requireAccess / isPrivateFaceFor (gallery-people.service.ts:186, shared-space.service.ts:2866, 2914, stand-in
  //   2943)
  'src/repositories/asset.repository.ts::AssetRepository.getForThumbnail': REASON.checkedIds,
  //   TagService.updateTags, only for the caller's own assets after the tag access check (tag.service.ts:216), writes
  //   exif tags
  'src/repositories/asset.repository.ts::AssetRepository.getForUpdateTags': REASON.write,
  //   AssetMediaService.playbackVideo and DataSaverVideoService.playbackDataSaverVideo after requireAccess(AssetView)
  //   (asset-media.service.ts:295, data-saver-video.service.ts:211)
  'src/repositories/asset.repository.ts::AssetRepository.getForVideo': REASON.checkedIds,
  //   private pager of the library scan (asset.repository.ts:1338)
  'src/repositories/asset.repository.ts::AssetRepository.getLibraryScanPage': REASON.processing,
  //   AssetService delete job: whether the motion part is still used (asset.service.ts:506)
  'src/repositories/asset.repository.ts::AssetRepository.getLivePhotoCount': REASON.processing,
  //   AssetService.getMetadata after requireAccess(AssetRead, [id])
  'src/repositories/asset.repository.ts::AssetRepository.getMetadata': REASON.checkedIds,
  //   AssetService.getMetadataByKey after requireAccess(AssetRead, [id]) (asset.service.ts:607)
  'src/repositories/asset.repository.ts::AssetRepository.getMetadataByKey': REASON.checkedIds,
  //   the caller's own photo by checksum for upload dedupe (asset-media.service.ts:59, 220; asset-
  //   upload.service.ts:124; raw-upload.service.ts:48): Locked Folder photos answer the same
  'src/repositories/asset.repository.ts::AssetRepository.getUploadAssetIdByChecksum': REASON.likeLocked,
  //   AssetService delete job (asset.service.ts:485) and upload failure cleanup (asset-media.service.ts:209)
  'src/repositories/asset.repository.ts::AssetRepository.remove': REASON.processing,
  //   LibraryService scan job (library.service.ts:632, 661)
  'src/repositories/asset.repository.ts::AssetRepository.setOffline': REASON.processing,
  //   LibraryService scan job (library.service.ts:636)
  'src/repositories/asset.repository.ts::AssetRepository.setOnline': REASON.processing,
  //   MetadataService sidecar write job (metadata.service.ts:569)
  'src/repositories/asset.repository.ts::AssetRepository.unlockProperties': REASON.processing,
  //   updates on checked ids: AssetService.updateAll (asset.service.ts:276, 539), DuplicateService resolve,
  //   IntegrityService, CleanupService, ClassificationService job, PrivateModeService release
  'src/repositories/asset.repository.ts::AssetRepository.updateAll': REASON.write,
  //   AssetService.updateAll (asset.service.ts:260) and DuplicateService resolve (226, 235) on checked ids
  'src/repositories/asset.repository.ts::AssetRepository.updateAllExif': REASON.write,
  //   LibraryService library delete (library.service.ts:490)
  'src/repositories/asset.repository.ts::AssetRepository.updateByLibraryId': REASON.processing,
  //   AssetService.updateAll on checked ids (asset.service.ts:271)
  'src/repositories/asset.repository.ts::AssetRepository.updateDateTimeOriginal': REASON.write,

  // src/repositories/classification.repository.ts
  //   ClassificationService.getEligibleCategories <- handleClassify (@OnJob AssetClassify)
  'src/repositories/classification.repository.ts::ClassificationRepository.getFaceSummary': REASON.processing,
  //   ClassificationService.reconcileAutoTags <- onConfigInit/onConfigUpdate (microservices events)
  'src/repositories/classification.repository.ts::ClassificationRepository.removeAutoTagAssignments': REASON.processing,
  //   ClassificationService.handleClassifyQueueAll (@OnJob AssetClassifyQueueAll)
  'src/repositories/classification.repository.ts::ClassificationRepository.resetClassifiedAt': REASON.processing,
  //   ClassificationService.handleClassify (@OnJob AssetClassify)
  'src/repositories/classification.repository.ts::ClassificationRepository.setClassifiedAt': REASON.processing,
  //   ClassificationService.handleClassifyQueueAll (@OnJob AssetClassifyQueueAll)
  'src/repositories/classification.repository.ts::ClassificationRepository.streamUnclassifiedAssets': REASON.processing,

  // src/repositories/database.repository.ts
  //   storage-location migration from the media-location command, CliService and StorageService start-up; rewrites
  //   paths, returns nothing to a user
  'src/repositories/database.repository.ts::DatabaseRepository.migrateFilePaths': REASON.processing,

  // src/repositories/duplicate.repository.ts
  //   housekeeping on the caller's own photos before getDuplicates (which passes privateViewerArgs); must count
  //   private photos, or a group of one visible and one private photo would lose its duplicateId; returns nothing
  'src/repositories/duplicate.repository.ts::DuplicateRepository.cleanupSingletonGroups': REASON.write,
  //   DuplicateService.updateDuplicates inside the duplicate detection job
  'src/repositories/duplicate.repository.ts::DuplicateRepository.merge': REASON.processing,
  //   DuplicateService.handleSearchDuplicates (@OnJob AssetDetectDuplicates)
  'src/repositories/duplicate.repository.ts::DuplicateRepository.search': REASON.processing,

  // src/repositories/face-identity.repository.ts
  //   inner arrow of ensurePersonIdentity: creates/returns the identity row of a person (by personGroupId); callers
  //   are writes on ids already checked (assignFaces after Face/Person access, applyTaggedFaces in metadata job,
  //   backfill/merge jobs); returns the identity row, no photo
  'src/repositories/face-identity.repository.ts::ensure': REASON.write,
  //   resolveDetachRef <- GalleryPeopleService.detachScopedPerson (POST /people/detach): yes/no over all the profile's
  //   faces with no visibility filter, so Locked Folder faces count the same way; space-person links of private photos
  //   stay as with Locked
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.areProfileBackingFacesRepairable':
    REASON.likeLocked,
  //   FaceIdentityMaintenanceService.handleFaceIdentityBackfill (@OnJob FaceIdentityBackfill)
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.backfillPersonalIdentities': REASON.processing,
  //   FaceIdentityMaintenanceService.handleFaceIdentityBackfill (@OnJob FaceIdentityBackfill)
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.backfillSpacePersonIdentities':
    REASON.processing,
  //   inside mergeIdentities / mergeIdentitiesAfterProfileResolution / getMergeConflicts: identity-level conflict
  //   count during a merge (SharedSpacePersonDedup / reconciliation jobs, or a person merge the caller was checked
  //   for); returns no photo
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.countMergeConflicts': REASON.processing,
  //   getCrossOwnerRepairCandidates / detachCrossOwnerCandidate (@OnJob FaceIdentityCrossOwnerRepair) and
  //   hasCrossOwnerRepairWork (bootstrap queue check, @OnJob SharedSpaceIdentityReconciliationSweep)
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.crossOwnerRepairCandidates': REASON.processing,
  //   repairSpacePersonIdentityAssignments <- backfillSpacePersonIdentities <-
  //   FaceIdentityMaintenanceService.handleFaceIdentityBackfill (@OnJob FaceIdentityBackfill)
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.deleteOrphanedSpacePersons': REASON.processing,
  //   FaceIdentityMaintenanceService.handleFaceIdentityBackfill (@OnJob FaceIdentityBackfill)
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.deletePendingSharedSpaceFaceMatchBackfillTargets':
    REASON.processing,
  //   resetSharedSpacePeople <- PersonService.handleQueueRecognizeFaces (@OnJob FacialRecognitionQueueAll)
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.deleteUnreferencedIdentities':
    REASON.processing,
  //   FaceRepairService.unconfirmFaces (admin POST face-repair unconfirm): demotes manual links of face ids the admin
  //   got from the review lists, which leave out private faces (notPrivateWhere(undefined) in face-
  //   repair(-scan).repository); returns nothing; Locked faces take the same path
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.demoteManualFaceLinks': REASON.write,
  //   detachScopedProfile <- GalleryPeopleService.detachScopedPerson after resolveDetachRef checked the actor owns the
  //   person or repairs the space; a person-level write over all its faces, Locked faces included
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.detachScopedProfileIn': REASON.write,
  //   repairPersonalIdentityAssignments <- backfillPersonalIdentities <-
  //   FaceIdentityMaintenanceService.handleFaceIdentityBackfill (@OnJob FaceIdentityBackfill)
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.filterFacesResemblingPerson': REASON.processing,
  //   PersonService.getStatistics: only maps a space-person id the member can see to its identity (existence via any
  //   visible face, no visibility filter, so Locked faces count alike); the statistics themselves come from
  //   getAccessiblePersonStatistics with privateViewerOptionArgs(auth)
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.getAccessibleProfileIdentityId':
    REASON.likeLocked,
  //   FaceIdentityMaintenanceService.handleFaceIdentityBackfill (@OnJob FaceIdentityBackfill) and hasBackfillWork
  //   (AppBootstrap on microservices, queues that job)
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.getBackfillWork': REASON.processing,
  //   inside mergeIdentities (SharedSpacePersonDedup job / reconciliation job / space merge on checked person ids):
  //   identity ids only
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.getEmbeddingInconsistentSourceIdentityIds':
    REASON.processing,
  //   SharedSpaceService.createSpacePerson: after requireRole(Editor) and isFaceAssignableInSpace(spaceId, faceId);
  //   returns an identity id inside the create transaction. NOTE: isFaceAssignableInSpace (face-person-
  //   verdict.repository, another part) filters Locked via reviewableAssetVisibility but not private photos — see
  //   report
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.getIdentityIdForFace': REASON.checkedIds,
  //   FaceAssignmentService.getSettledFaceIds (@OnJob PersonSuggestionScan / SpacePersonSuggestionScan) and
  //   buildVerdictMaps (face-repair admin, whose face sets already leave out private faces); returns face ids that are
  //   filtered against those sets
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.getManualLinkedFaceIds': REASON.processing,
  //   IdentityMergePropagationService.buildPersonalMergePlan/buildPlanFromOrigins: plans a person merge the caller was
  //   checked for (PersonMerge access / space repair role); profile ids, no photo; Locked faces merge the same way
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.getMergePropagationProfiles': REASON.write,
  //   FaceIdentityMaintenanceService.handleFaceIdentityBackfill (@OnJob FaceIdentityBackfill) and hasBackfillWork
  //   (AppBootstrap)
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.getPendingSharedSpaceFaceMatchBackfillTargets':
    REASON.processing,
  //   repairPersonalIdentityAssignments <- FaceIdentityMaintenanceService.handleFaceIdentityBackfill (@OnJob
  //   FaceIdentityBackfill)
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.getPersonalBackfillAssetFaceIdsForIdentity':
    REASON.processing,
  //   repairRemainingPersonalIdentityFaceLinks <- backfillPersonalIdentities <-
  //   FaceIdentityMaintenanceService.handleFaceIdentityBackfill (@OnJob FaceIdentityBackfill)
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.getPersonalBackfillAssetFaceIdsForMismatch':
    REASON.processing,
  //   repairPersonalIdentityAssignments <- FaceIdentityMaintenanceService.handleFaceIdentityBackfill (@OnJob
  //   FaceIdentityBackfill)
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.getPersonalBackfillIdentityGroups':
    REASON.processing,
  //   repairPersonalIdentityAssignments <- FaceIdentityMaintenanceService.handleFaceIdentityBackfill (@OnJob
  //   FaceIdentityBackfill)
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.getPersonByIdentity': REASON.processing,
  //   FaceAssignmentService.buildVerdictMaps / FaceRepairService.resolveFaces: maps person ids to their verdict tokens
  //   (person:/space-person: ids); nothing about a photo
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.getPersonVerdictTokens': REASON.notAPhotoFact,
  //   detachScopedProfileIn <- detachScopedPerson after resolveDetachRef (actor owns / repairs); reads the profile's
  //   identity row
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.getProfileForDetach': REASON.write,
  //   detachScopedProfileIn and areProfileBackingFacesRepairable (detachScopedPerson): all faces of the actor's own
  //   person or a repairable space person, no visibility filter, so Locked faces are taken alike; ids are never
  //   returned
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.getScopedProfileFaceIds': REASON.likeLocked,
  //   FaceIdentityMaintenanceService.handleFaceIdentityBackfill (@OnJob FaceIdentityBackfill) and getBackfillWork
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.getSharedSpaceFaceMatchBackfillTargets':
    REASON.processing,
  //   addPendingSharedSpaceFaceMatchBackfillTargetsForAssetFaces <- backfill/repair methods of
  //   FaceIdentityMaintenanceService.handleFaceIdentityBackfill (@OnJob FaceIdentityBackfill)
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.getSharedSpaceFaceMatchTargetsForAssetFaces':
    REASON.processing,
  //   SharedSpaceService.collapseSameSpaceReconciliationConflicts <- applySharedSpaceIdentityReconciliationClaim <-
  //   reconcileSharedSpaceIdentities (@OnJob SharedSpaceIdentityReconciliation)
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.getSpaceMergeConflictPairs': REASON.processing,
  //   repairSpacePersonIdentityAssignments <- FaceIdentityMaintenanceService.handleFaceIdentityBackfill (@OnJob
  //   FaceIdentityBackfill)
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.getSpacePersonBackfillAssetFaceIdsForIdentity':
    REASON.processing,
  //   repairSpacePersonIdentityAssignments <- FaceIdentityMaintenanceService.handleFaceIdentityBackfill (@OnJob
  //   FaceIdentityBackfill)
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.getSpacePersonBackfillIdentityGroups':
    REASON.processing,
  //   repairSpacePersonIdentityAssignments (FaceIdentityMaintenanceService.handleFaceIdentityBackfill (@OnJob
  //   FaceIdentityBackfill)) and SharedSpaceService.findOrCreateCompatibleSpacePersonForIdentity <-
  //   processSpaceFaceMatch (@OnJob SharedSpaceFaceMatch / ...FromBackfill / LibraryFaceSync / AlbumFaceSync /
  //   FaceMatchPage)
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.getSpacePersonByIdentity': REASON.processing,
  //   repairRemainingPersonalIdentityFaceLinks (FaceIdentityMaintenanceService.handleFaceIdentityBackfill (@OnJob
  //   FaceIdentityBackfill)) and IdentityMergePropagationService.executePlanInTransaction (a merge on checked person
  //   ids): writes identity links, returns nothing
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.linkPersonFaces': REASON.write,
  //   SharedSpaceService.applySharedSpaceIdentityReconciliationClaim (@OnJob SharedSpaceIdentityReconciliation) and
  //   mergeIdentitiesForSpacePersonEvidence (@OnJob SharedSpacePersonDedup, processSpaceFaceMatch jobs): identity-
  //   level write
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.mergeIdentities': REASON.processing,
  //   IdentityMergePropagationService.executePlanInTransaction: a person merge on ids checked by the merge services
  //   (PersonMerge access / space repair role); identity-level
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.mergeIdentitiesAfterProfileResolution':
    REASON.write,
  //   repairSpacePersonIdentityAssignments <- FaceIdentityMaintenanceService.handleFaceIdentityBackfill (@OnJob
  //   FaceIdentityBackfill)
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.moveSpacePersonFacesForIdentity':
    REASON.processing,
  //   repairPersonalIdentityAssignments <- FaceIdentityMaintenanceService.handleFaceIdentityBackfill (@OnJob
  //   FaceIdentityBackfill)
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.realignFacesToPersonIdentity':
    REASON.processing,
  //   repairSpacePersonIdentityAssignments <- FaceIdentityMaintenanceService.handleFaceIdentityBackfill (@OnJob
  //   FaceIdentityBackfill): stores Timeline-only counts as recountPersonsLocked does; readers take
  //   hiddenSpacePersonCounts / viewerFaceCount off at read time (person-private.ts)
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.recountSpacePersons': REASON.processing,
  //   backfillPersonalIdentities <- FaceIdentityMaintenanceService.handleFaceIdentityBackfill (@OnJob
  //   FaceIdentityBackfill)
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.repairPersonalIdentityAssignments':
    REASON.processing,
  //   backfillSpacePersonIdentities <- FaceIdentityMaintenanceService.handleFaceIdentityBackfill (@OnJob
  //   FaceIdentityBackfill)
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.repairSpacePersonIdentityAssignments':
    REASON.processing,
  //   FaceAssignmentService.assignFaces: writes the identity links of faces already checked by its callers
  //   (PersonService.reassignFaces/reassignFacesById/createFace via checkAccess Face/Person permissions, which apply
  //   private mode; face-repair admin on its private-free sets; recognition jobs)
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.replaceFaceIdentities': REASON.write,
  //   resolveDetachRef (detachScopedPerson): checks the actor owns the person or repairs its space; returns the
  //   profile's identity, no photo
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.resolveRepairProfile': REASON.notAPhotoFact,
  //   IdentityMergePropagationService.buildScopedMergePlan <- mergeScopedProfiles (POST /people/same-person): resolves
  //   the scoped refs the planner RBAC-checks; profile/identity ids, Locked faces alike
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.resolveScopedMergeOrigins': REASON.write,
  //   viewer-scope.ts buildViewerScope: turns person filter tokens into identity/person ids for the search/timeline
  //   scope, which sets scope.privateViewer and filters each asset by it; no photo returned here
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.resolveScopedPersonTokens': REASON.fragment,
  //   recountSpacePersons <- FaceIdentityMaintenanceService.handleFaceIdentityBackfill (@OnJob FaceIdentityBackfill);
  //   stored count, read through viewerAssetCount minus hiddenSpacePersonCounts
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.spacePersonAssetCount': REASON.processing,
  //   recountSpacePersons <- FaceIdentityMaintenanceService.handleFaceIdentityBackfill (@OnJob FaceIdentityBackfill);
  //   stored count, read through viewerFaceCount minus hiddenSpacePersonCounts
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.spacePersonFaceCount': REASON.processing,
  //   SharedSpaceService.detachFaceFromSpacePerson: after requireRole(Editor), requireSpacePersonInSpace and
  //   isFaceAssignableInSpace; deletes one link, returns a boolean
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.unlinkFaceFromIdentity': REASON.write,
  //   deletes identity links of face ids: PersonService.handleDetectFaces (@OnJob AssetDetectFaces), video face/pet
  //   detectors (jobs), VideoFaceService.cleanUpFaces (moveSighting/mergeFaces after their checks),
  //   PersonService.deleteFace (requireAccess FaceDelete, private-mode aware)
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.unlinkFaces': REASON.write,
  //   PersonService.handleQueueRecognizeFaces (@OnJob FacialRecognitionQueueAll)
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.unlinkFacesBySourceType': REASON.processing,
  //   GalleryPeopleService.updateRepresentativeFace (face from getPersonRepresentativeFace... with
  //   privateViewer(auth), then requireAccess AssetRead) and SharedSpaceService.updateSpacePersonRepresentativeFace
  //   (getSpaceRepresentativeFaceForUpdate with privateViewer(auth)); returns nothing
  'src/repositories/face-identity.repository.ts::FaceIdentityRepository.updateRepresentativeFace': REASON.write,
  //   SQL fragment used only by queryAccessiblePeoplePage / queryAccessiblePeopleByName (both reach notPrivateFor, not
  //   on any unchecked list); it tells human from pet by embedded faces, not a photo fact
  'src/repositories/face-identity.repository.ts::humanEmbeddedIdentity': REASON.fragment,

  // src/repositories/face-person-verdict.repository.ts
  //   FaceAssignmentService.assignFaces and the Space attach path, on face ids the caller already gated; returns a
  //   count of its own deletes
  'src/repositories/face-person-verdict.repository.ts::FacePersonVerdictRepository.clearNegativeForTarget':
    REASON.write,
  //   FaceIdentityMaintenanceService.resetSharedSpacePeople and the recognition queue: deletes rows with no target;
  //   returns a count
  'src/repositories/face-person-verdict.repository.ts::FacePersonVerdictRepository.deleteOrphanedVerdicts':
    REASON.processing,
  //   drains pending rows for face ids the caller already gated (assignFaces, Space attach, face repair moves);
  //   returns a count
  'src/repositories/face-person-verdict.repository.ts::FacePersonVerdictRepository.drainPendingForFaces': REASON.write,
  //   private helper ANDing a negative-verdict anti-join; every caller composes it with applyPendingEligibility, which
  //   applies notPrivateWhere(opts.privateViewer)
  'src/repositories/face-person-verdict.repository.ts::FacePersonVerdictRepository.excludeNegativeVerdict':
    REASON.fragment,
  //   read in deleteSpaceAssetFace after isFaceReachableInSpace(…, viewer) refused a face the caller cannot see
  'src/repositories/face-person-verdict.repository.ts::FacePersonVerdictRepository.getFaceCreatedBy':
    REASON.callerChecks,
  //   read inside attach/detach after isFaceAssignableInSpace(…, viewer) refused a face the caller cannot see
  'src/repositories/face-person-verdict.repository.ts::FacePersonVerdictRepository.getFaceOwnerLink':
    REASON.callerChecks,
  //   FaceAssignmentService.getSettledFaceIds and buildVerdictMaps: a lookup keyed by face ids the caller already
  //   holds, used only to filter that list; never returned
  'src/repositories/face-person-verdict.repository.ts::FacePersonVerdictRepository.getNegativeVerdictTokens':
    REASON.callerChecks,
  //   SELECT … FOR UPDATE on a face id already gated by isFaceAssignableInSpace; returns nothing
  'src/repositories/face-person-verdict.repository.ts::FacePersonVerdictRepository.lockFaceForAssignment': REASON.write,
  //   admin resolutions page: removes verdicts by their own ids, as for Locked Folder faces; returns a count
  'src/repositories/face-person-verdict.repository.ts::FacePersonVerdictRepository.removeVerdicts': REASON.likeLocked,

  // src/repositories/face-repair-decline.repository.ts
  //   FaceRepairService.createDeclines (admin): stores person-level mutes (personGroupId, suspected owner ids)
  'src/repositories/face-repair-decline.repository.ts::FaceRepairDeclineRepository.createClusterMutes':
    REASON.notAPhotoFact,
  //   FaceAssignmentService.buildVerdictMaps: person id → muted suspected-owner ids
  'src/repositories/face-repair-decline.repository.ts::FaceRepairDeclineRepository.getClusterMuteMap':
    REASON.notAPhotoFact,
  //   FaceRepairService.removeDeclines/removeResolutions (admin): deletes mute rows by id, returns a count
  'src/repositories/face-repair-decline.repository.ts::FaceRepairDeclineRepository.removeClusterMutes':
    REASON.notAPhotoFact,

  // src/repositories/face-repair-scan.repository.ts
  //   runScan <- handleFaceRepairScan (@OnJob FaceRepairScan): stores the flagged faces the scan found among private-
  //   free faces
  'src/repositories/face-repair-scan.repository.ts::FaceRepairScanRepository.replaceScanFlaggedFaces':
    REASON.processing,

  // src/repositories/face-repair.repository.ts
  //   FaceRepairService.resolveFaces (admin): counts a cluster's faces only to decide whether to delete the now-empty
  //   person; the count is never returned
  'src/repositories/face-repair.repository.ts::FaceRepairRepository.countAllFaces': REASON.write,
  //   FaceRepairService.resolveFaces detach on bare face ids from the admin, person-scoped at the write; the design
  //   records it as kept like the Locked Folder (specs/2026-12-27-private-mode-design.md, 'Never stricter than the
  //   Locked Folder': the face-repair writes that take bare face ids)
  'src/repositories/face-repair.repository.ts::FaceRepairRepository.detachFaces': REASON.likeLocked,
  //   FaceAssignmentService.assignFaces: moves face ids its callers checked (checkAccess on Face/Person ids for users,
  //   the private-free review sets for the admin); returns those ids
  'src/repositories/face-repair.repository.ts::FaceRepairRepository.reattributeFaces': REASON.write,
  //   FaceRepairService.executeRepair/resolveFaces: re-picks a stored person cover after faces move; returns person
  //   ids; every cover read swaps a private one for a stand-in (person-private.ts)
  'src/repositories/face-repair.repository.ts::FaceRepairRepository.reconcileRepresentativeFaces': REASON.write,

  // src/repositories/integrity.repository.ts
  //   IntegrityService jobs (untracked/missing/checksum scans, report cleanup) and the admin-only report delete;
  //   returns nothing to a non-admin user
  'src/repositories/integrity.repository.ts::IntegrityRepository.deleteById': REASON.processing,
  //   IntegrityService jobs (untracked/missing/checksum scans, report cleanup) and the admin-only report delete;
  //   returns nothing to a non-admin user
  'src/repositories/integrity.repository.ts::IntegrityRepository.deleteByIds': REASON.processing,
  //   IntegrityService jobs (untracked/missing/checksum scans, report cleanup) and the admin-only report delete;
  //   returns nothing to a non-admin user
  'src/repositories/integrity.repository.ts::IntegrityRepository.getAssetCount': REASON.processing,
  //   IntegrityService jobs (untracked/missing/checksum scans, report cleanup) and the admin-only report delete;
  //   returns nothing to a non-admin user
  'src/repositories/integrity.repository.ts::IntegrityRepository.getAssetFilePathsByPaths': REASON.processing,
  //   IntegrityService jobs (untracked/missing/checksum scans, report cleanup) and the admin-only report delete;
  //   returns nothing to a non-admin user
  'src/repositories/integrity.repository.ts::IntegrityRepository.getAssetPathsByPaths': REASON.processing,
  //   served only by integrity-admin.controller.ts (admin: true, Permission.Maintenance); no visibility filter, so
  //   Locked Folder photos are reported to the admin the same way (design: integrity report file is an admin
  //   exception)
  'src/repositories/integrity.repository.ts::IntegrityRepository.getById': REASON.likeLocked,
  //   served only by integrity-admin.controller.ts (admin: true, Permission.Maintenance); no visibility filter, so
  //   Locked Folder photos are reported to the admin the same way (design: integrity report file is an admin
  //   exception)
  'src/repositories/integrity.repository.ts::IntegrityRepository.getIntegrityReport': REASON.likeLocked,
  //   served only by integrity-admin.controller.ts (admin: true, Permission.Maintenance); no visibility filter, so
  //   Locked Folder photos are reported to the admin the same way (design: integrity report file is an admin
  //   exception)
  'src/repositories/integrity.repository.ts::IntegrityRepository.getIntegrityReportSummary': REASON.likeLocked,
  //   IntegrityService jobs (untracked/missing/checksum scans, report cleanup) and the admin-only report delete;
  //   returns nothing to a non-admin user
  'src/repositories/integrity.repository.ts::IntegrityRepository.getPersonThumbnailPathsByPaths': REASON.processing,
  //   IntegrityService jobs (untracked/missing/checksum scans, report cleanup) and the admin-only report delete;
  //   returns nothing to a non-admin user
  'src/repositories/integrity.repository.ts::IntegrityRepository.getTrackedPaths': REASON.processing,
  //   IntegrityService jobs (untracked/missing/checksum scans, report cleanup) and the admin-only report delete;
  //   returns nothing to a non-admin user
  'src/repositories/integrity.repository.ts::IntegrityRepository.streamAllAssetFilePaths': REASON.processing,
  //   IntegrityService jobs (untracked/missing/checksum scans, report cleanup) and the admin-only report delete;
  //   returns nothing to a non-admin user
  'src/repositories/integrity.repository.ts::IntegrityRepository.streamAllAssetPaths': REASON.processing,
  //   IntegrityService jobs (untracked/missing/checksum scans, report cleanup) and the admin-only report delete;
  //   returns nothing to a non-admin user
  'src/repositories/integrity.repository.ts::IntegrityRepository.streamAssetChecksums': REASON.processing,
  //   IntegrityService jobs (untracked/missing/checksum scans, report cleanup) and the admin-only report delete;
  //   returns nothing to a non-admin user
  'src/repositories/integrity.repository.ts::IntegrityRepository.streamAssetPathsForMissingFiles': REASON.processing,
  //   IntegrityService jobs (untracked/missing/checksum scans, report cleanup) and the admin-only report delete;
  //   returns nothing to a non-admin user
  'src/repositories/integrity.repository.ts::IntegrityRepository.streamIntegrityReports': REASON.processing,
  //   IntegrityService jobs (untracked/missing/checksum scans, report cleanup) and the admin-only report delete;
  //   returns nothing to a non-admin user
  'src/repositories/integrity.repository.ts::IntegrityRepository.streamIntegrityReportsByProperty': REASON.processing,
  //   IntegrityService jobs (untracked/missing/checksum scans, report cleanup) and the admin-only report delete;
  //   returns nothing to a non-admin user
  'src/repositories/integrity.repository.ts::IntegrityRepository.streamIntegrityReportsWithAssetChecksum':
    REASON.processing,

  // src/repositories/library.repository.ts
  //   LibraryService.getStatistics (admin library route): photo/video counts leave out only Hidden, so Locked Folder
  //   photos count too; the design keeps admin per-user counts like Locked
  'src/repositories/library.repository.ts::LibraryRepository.getStatistics': REASON.likeLocked,
  //   LibraryService.handleDeleteLibrary (@OnJob LibraryDelete)
  'src/repositories/library.repository.ts::LibraryRepository.streamAssetIds': REASON.processing,

  // src/repositories/memory.repository.ts
  //   MemoryService.onMemoriesCleanup (@OnJob MemoryCleanup)
  'src/repositories/memory.repository.ts::MemoryRepository.cleanup': REASON.processing,
  //   addAssets/removeAssets (src/utils/asset.util.ts) pass the result through withoutPrivateHidden before using it,
  //   so a private photo of another user reads as absent; the ids are the caller's own input, the memory is checked by
  //   MemoryUpdate first
  'src/repositories/memory.repository.ts::MemoryRepository.getAssetIds': REASON.callerChecks,
  //   birthday memory generation (getPersonBirthdayYears, getPersonAssetsByDate from
  //   MemoryService.createBirthdayMemories in the memory job)
  'src/repositories/memory.repository.ts::MemoryRepository.personAssets': REASON.processing,
  //   removeAssets after withoutPrivateHidden and checkAccess; RuleMemoryService reconcile (job); returns nothing
  'src/repositories/memory.repository.ts::MemoryRepository.removeAssetIds': REASON.write,
  //   owner-scoped search used only at generation time for dedup (RuleMemoryService and recent-trip rule, both job-
  //   run); the user route is searchAccessible, which applies withNotPrivate
  'src/repositories/memory.repository.ts::MemoryRepository.search': REASON.processing,

  // src/repositories/move.repository.ts
  //   StorageTemplateService migration job (storage-template.service.ts:218)
  'src/repositories/move.repository.ts::MoveRepository.cleanMoveHistory': REASON.processing,

  // src/repositories/ocr.repository.ts
  //   AssetService.getOcr after requireAccess(AssetRead, [id]); also MediaService edited-thumbnail job
  'src/repositories/ocr.repository.ts::OcrRepository.getByAssetId': REASON.checkedIds,
  //   upstream method with no caller anywhere in src (grep for getById on the OCR repository finds none); kept as
  //   upstream text
  'src/repositories/ocr.repository.ts::OcrRepository.getById': REASON.unused,
  //   MediaService edit job, after re-rendering the edited image
  'src/repositories/ocr.repository.ts::OcrRepository.updateOcrVisibilities': REASON.processing,
  //   OcrService.handleOcr (@OnJob Ocr)
  'src/repositories/ocr.repository.ts::OcrRepository.upsert': REASON.processing,

  // src/repositories/person-user.repository.ts
  //   no caller in src (checked with grep); upstream v4.0.1 calls it from person.service.ts, the fork does not
  'src/repositories/person-user.repository.ts::PersonUserRepository.createAllForOwner': REASON.unused,

  // src/repositories/person.repository.ts
  //   person cleanup and face-repair writes (person.service.ts:537, face-repair.service.ts:1206-1236); returns nothing
  //   to a user
  'src/repositories/person.repository.ts::PersonRepository.delete': REASON.processing,
  //   PersonService.deleteFace after the face access check (person.service.ts:1144); Space face delete in a
  //   transaction (shared-space.service.ts:2669)
  'src/repositories/person.repository.ts::PersonRepository.deleteAssetFace': REASON.write,
  //   PersonService facial recognition reset job (person.service.ts:570)
  'src/repositories/person.repository.ts::PersonRepository.deleteFaces': REASON.processing,
  //   MemoryService birthday memories job (memory.service.ts:102) stores memories; memory reads apply the check
  'src/repositories/person.repository.ts::PersonRepository.forBirthdayMemories': REASON.processing,
  //   MediaService person thumbnail queue jobs (media.service.ts:102, 142)
  'src/repositories/person.repository.ts::PersonRepository.getAll': REASON.processing,
  //   PersonService facial recognition queue job (person.service.ts:799)
  'src/repositories/person.repository.ts::PersonRepository.getAllFaces': REASON.processing,
  //   PersonService.handlePersonCleanup job (person.service.ts:547)
  'src/repositories/person.repository.ts::PersonRepository.getAllWithoutFaces': REASON.processing,
  //   person.service.ts:143 search by closest person: the caller's own person's stored face, used only to order people
  //   by likeness, as a Locked Folder face is; 958 and 993 are recognition and file migration jobs (processing)
  'src/repositories/person.repository.ts::PersonRepository.getByGroupId': REASON.likeLocked,
  //   plain person row load after requireAccess (PersonRead/Update/Merge or requireThumbnailAccess) at every request
  //   caller (person.service.ts:393, 429, 1036, 1049, 1086; gallery-people.service.ts:135, 175, 205; person-
  //   cover.service.ts:81, 89); mapPerson carries no photo id and the thumbnail goes through
  //   personViewerReads.thumbnail's stand-in; jobs (pet-recognition 341, face-suggestion 234, pet-buckets 41) are
  //   processing
  'src/repositories/person.repository.ts::PersonRepository.getByGroupIdOnly': REASON.checkedIds,
  //   MediaService person thumbnail job (media.service.ts:446)
  'src/repositories/person.repository.ts::PersonRepository.getDataForThumbnailGenerationJob': REASON.processing,
  //   MetadataService face import from sidecar (metadata.service.ts:964), names only
  'src/repositories/person.repository.ts::PersonRepository.getDistinctNames': REASON.processing,
  //   PersonService.reassignFacesById after requireAccess(PersonCreate, [dto.id]) (person.service.ts:233);
  //   FaceSuggestionService confirm after the same check (face-suggestion.service.ts:127); SharedSpaceService
  //   thumbnail then isPrivateFaceFor stand-in (shared-space.service.ts:2906-2915)
  'src/repositories/person.repository.ts::PersonRepository.getFaceById': REASON.checkedIds,
  //   PersonService facial recognition job (person.service.ts:858)
  'src/repositories/person.repository.ts::PersonRepository.getFaceForFacialRecognitionJob': REASON.processing,
  //   PersonService.getFacesById after requireAccess(AssetRead, [dto.id]) (person.service.ts:260); MediaService face
  //   visibility job (media.service.ts:919)
  'src/repositories/person.repository.ts::PersonRepository.getFaces': REASON.checkedIds,
  //   PersonService.reassignFaces: each face then passes checkAccess(PersonCreate, [face.id]) before use
  //   (person.service.ts:190-196)
  'src/repositories/person.repository.ts::PersonRepository.getFacesByIds': REASON.checkedIds,
  //   CliService path check (cli.service.ts:210)
  'src/repositories/person.repository.ts::PersonRepository.getFileSamples': REASON.processing,
  //   PersonService.update after requireAccess(AssetRead, [assetId]) (person.service.ts:436-437), sets the owner's
  //   chosen face
  'src/repositories/person.repository.ts::PersonRepository.getForFeatureFaceUpdate': REASON.write,
  //   no caller in src (checked with grep)
  'src/repositories/person.repository.ts::PersonRepository.getForMergePerson': REASON.unused,
  //   PersonService nightly recognition check (person.service.ts:737): one timestamp over the whole server
  'src/repositories/person.repository.ts::PersonRepository.getLatestFaceDate': REASON.notAPhotoFact,
  //   stores a new chosen face (person.service.ts:302, face-suggestion.service.ts:53, identity-merge-
  //   propagation.service.ts:446, media.service.ts:107); stand-ins are picked at read time
  'src/repositories/person.repository.ts::PersonRepository.getRandomFace': REASON.processing,
  //   ClusterGroupService on the caller's own faces (cluster-group.service.ts:78, 132)
  'src/repositories/person.repository.ts::PersonRepository.reassignCluster': REASON.write,
  //   no caller in src (checked with grep)
  'src/repositories/person.repository.ts::PersonRepository.reassignFace': REASON.unused,
  //   face assignment writes on checked faces (face-assignment.service.ts:66, person.service.ts:971 job, pet-
  //   recognition.service.ts:231 job)
  'src/repositories/person.repository.ts::PersonRepository.reassignFaces': REASON.write,
  //   face detection and sidecar import jobs (person.service.ts:667, metadata.service.ts:1043)
  'src/repositories/person.repository.ts::PersonRepository.refreshFaces': REASON.processing,
  //   PersonService.deleteFace after the face access check (person.service.ts:1144)
  'src/repositories/person.repository.ts::PersonRepository.softDeleteAssetFaces': REASON.write,
  //   facial recognition reset job (person.service.ts:770)
  'src/repositories/person.repository.ts::PersonRepository.unassignFaces': REASON.processing,
  //   person writes (name, cover, thumbnail path) after the access checks, or from jobs; returns the person row, which
  //   carries no photo id in mapPerson
  'src/repositories/person.repository.ts::PersonRepository.update': REASON.write,
  //   no caller in src (checked with grep)
  'src/repositories/person.repository.ts::PersonRepository.updateForWritableOwners': REASON.unused,
  //   MediaService face visibility job (media.service.ts:923)
  'src/repositories/person.repository.ts::PersonRepository.updateVisibility': REASON.processing,
  //   face filter used by the person reads above
  'src/repositories/person.repository.ts::visibleFaceOnAsset': REASON.fragment,
  //   selection helper for the face reads above
  'src/repositories/person.repository.ts::withFaceSearch': REASON.fragment,
  //   selection helper for the face reads above
  'src/repositories/person.repository.ts::withPerson': REASON.fragment,

  // src/repositories/search.repository.ts
  //   SearchService and GallerySearchService similar-photo search after requireAccess(AssetRead, [queryAssetId]);
  //   ClassificationService job
  'src/repositories/search.repository.ts::SearchRepository.getEmbedding': REASON.checkedIds,
  //   builder for upstream getCountries/getStates/getCities/getCamera*; none has a caller in src: the fork routes
  //   search suggestions to filterSuggestionRepository
  'src/repositories/search.repository.ts::SearchRepository.getExifField': REASON.unused,
  //   PersonService.handleRecognizeFaces (@OnJob FacialRecognition) only; the Space, suggestion and repair callers use
  //   the fork faceSearchRepository.searchFaces, a different unit
  'src/repositories/search.repository.ts::SearchRepository.searchFaces': REASON.processing,
  //   SearchService is the only caller and always passes scope from searchScopeV3, whose ownershipPredicate and
  //   albumConfinedPredicate both AND notPrivateFor(viewer.privateViewer) (src/utils/viewer-scope.ts); a shared-link
  //   or API-key search has no viewer, so the strict form
  'src/repositories/search.repository.ts::SearchRepository.searchMetadataV3': REASON.callerChecks,
  //   SearchService is the only caller and always passes scope from searchScopeV3, whose ownershipPredicate and
  //   albumConfinedPredicate both AND notPrivateFor(viewer.privateViewer) (src/utils/viewer-scope.ts); a shared-link
  //   or API-key search has no viewer, so the strict form
  'src/repositories/search.repository.ts::SearchRepository.searchSmartV3': REASON.callerChecks,

  // src/repositories/shared-link-asset.repository.ts
  //   AssetService.copy after requireAccess(AssetCopy, [sourceId, targetId]); copies link rows from one checked photo
  //   to another, returns nothing; a private photo in a link is not served (withoutPrivateLinkAssets)
  'src/repositories/shared-link-asset.repository.ts::SharedLinkAssetRepository.copySharedLinks': REASON.write,
  //   SharedLinkService.removeAssets passes only withoutPrivateHidden ids; returns the removed ids among those
  'src/repositories/shared-link-asset.repository.ts::SharedLinkAssetRepository.remove': REASON.write,

  // src/repositories/shared-link.repository.ts
  //   shared link auth by key or slug (shared-link.repository.ts:176-200): the link and album row, no photo field
  //   returned
  'src/repositories/shared-link.repository.ts::SharedLinkRepository.authBuilder': REASON.notAPhotoFact,
  //   the create/update return value (shared-link.repository.ts:233, 251); SharedLinkService drops the private photos
  //   before responding (withoutPrivateLinkAssets, shared-link.service.ts:181, 222)
  'src/repositories/shared-link.repository.ts::SharedLinkRepository.getSharedLinks': REASON.checkedIds,
  //   exif lateral of the link reads, whose responses drop private photos (withoutPrivateLinkAssets,
  //   mapSharedLinksWithCovers)
  'src/repositories/shared-link.repository.ts::withExifInfo': REASON.fragment,
  //   album lateral of the link reads; the album cover goes through mapSharedLinksWithCovers' stand-in
  'src/repositories/shared-link.repository.ts::withSharedLinkAlbum': REASON.fragment,

  // src/repositories/shared-space.repository.ts
  //   local closure inside addPersonFaces (the transaction body), not a method; addPersonFaces is called from face
  //   matching and attach paths gated above
  'src/repositories/shared-space.repository.ts::insert': REASON.fragment,
  //   Space bookkeeping on removal, unlink, delete, merge and person edits: acts on every face/photo of the person or
  //   Space, private ones included (leaving them would orphan rows), and returns no photo to the caller; the user-
  //   facing entry points gate their ids first (removeAssets: withoutPrivateHidden; face ids: isFaceAssignableInSpace)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.addAlbum': REASON.write,
  //   Space bookkeeping on removal, unlink, delete, merge and person edits: acts on every face/photo of the person or
  //   Space, private ones included (leaving them would orphan rows), and returns no photo to the caller; the user-
  //   facing entry points gate their ids first (removeAssets: withoutPrivateHidden; face ids: isFaceAssignableInSpace)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.createOrGetPersonForIdentity': REASON.write,
  //   Space face matching, dedup, suggestion scans, identity reconciliation, metadata backfill, recounts and the admin
  //   people reset (SharedSpaceService/FaceSuggestionService/PersonService/FaceIdentityMaintenanceService
  //   @OnJob/@OnEvent handlers and helpers called only from them): private photos are processed like any other; every
  //   read of the result (Space people, faces, counts, covers) applies the check (spacePersonNotOnlyPrivate,
  //   hiddenSpacePersonCounts, stand-ins)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.deleteAllOrphanedPersons': REASON.processing,
  //   Space face matching, dedup, suggestion scans, identity reconciliation, metadata backfill, recounts and the admin
  //   people reset (SharedSpaceService/FaceSuggestionService/PersonService/FaceIdentityMaintenanceService
  //   @OnJob/@OnEvent handlers and helpers called only from them): private photos are processed like any other; every
  //   read of the result (Space people, faces, counts, covers) applies the check (spacePersonNotOnlyPrivate,
  //   hiddenSpacePersonCounts, stand-ins)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.deleteAllPersonFaces': REASON.processing,
  //   Space face matching, dedup, suggestion scans, identity reconciliation, metadata backfill, recounts and the admin
  //   people reset (SharedSpaceService/FaceSuggestionService/PersonService/FaceIdentityMaintenanceService
  //   @OnJob/@OnEvent handlers and helpers called only from them): private photos are processed like any other; every
  //   read of the result (Space people, faces, counts, covers) applies the check (spacePersonNotOnlyPrivate,
  //   hiddenSpacePersonCounts, stand-ins)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.deleteAllPersons': REASON.processing,
  //   Space face matching, dedup, suggestion scans, identity reconciliation, metadata backfill, recounts and the admin
  //   people reset (SharedSpaceService/FaceSuggestionService/PersonService/FaceIdentityMaintenanceService
  //   @OnJob/@OnEvent handlers and helpers called only from them): private photos are processed like any other; every
  //   read of the result (Space people, faces, counts, covers) applies the check (spacePersonNotOnlyPrivate,
  //   hiddenSpacePersonCounts, stand-ins)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.deleteAllPets': REASON.processing,
  //   Space bookkeeping on removal, unlink, delete, merge and person edits: acts on every face/photo of the person or
  //   Space, private ones included (leaving them would orphan rows), and returns no photo to the caller; the user-
  //   facing entry points gate their ids first (removeAssets: withoutPrivateHidden; face ids: isFaceAssignableInSpace)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.deleteOrphanedPersons': REASON.write,
  //   Space face matching, dedup, suggestion scans, identity reconciliation, metadata backfill, recounts and the admin
  //   people reset (SharedSpaceService/FaceSuggestionService/PersonService/FaceIdentityMaintenanceService
  //   @OnJob/@OnEvent handlers and helpers called only from them): private photos are processed like any other; every
  //   read of the result (Space people, faces, counts, covers) applies the check (spacePersonNotOnlyPrivate,
  //   hiddenSpacePersonCounts, stand-ins)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.deleteOrphanedPersonsByIds': REASON.processing,
  //   Space bookkeeping on removal, unlink, delete, merge and person edits: acts on every face/photo of the person or
  //   Space, private ones included (leaving them would orphan rows), and returns no photo to the caller; the user-
  //   facing entry points gate their ids first (removeAssets: withoutPrivateHidden; face ids: isFaceAssignableInSpace)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.deletePerson': REASON.write,
  //   AssetVisibilityTransitionService side effects of a visibility change (to or from Locked/Hidden): writes the sync
  //   tombstones/restores for that photo; returns nothing to a user
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.emitAlbumAssetVisibilityPurge': REASON.processing,
  //   AssetVisibilityTransitionService side effects of a visibility change (to or from Locked/Hidden): writes the sync
  //   tombstones/restores for that photo; returns nothing to a user
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.emitAlbumAssetVisibilityRestore':
    REASON.processing,
  //   AssetVisibilityTransitionService side effects of a visibility change (to or from Locked/Hidden): writes the sync
  //   tombstones/restores for that photo; returns nothing to a user
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.emitDirectAssetVisibilityPurge':
    REASON.processing,
  //   AssetVisibilityTransitionService side effects of a visibility change (to or from Locked/Hidden): writes the sync
  //   tombstones/restores for that photo; returns nothing to a user
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.emitDirectAssetVisibilityRestore':
    REASON.processing,
  //   AssetVisibilityTransitionService side effects of a visibility change (to or from Locked/Hidden): writes the sync
  //   tombstones/restores for that photo; returns nothing to a user
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.emitLibraryAssetVisibilityPurge':
    REASON.processing,
  //   AssetVisibilityTransitionService side effects of a visibility change (to or from Locked/Hidden): writes the sync
  //   tombstones/restores for that photo; returns nothing to a user
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.emitLibraryAssetVisibilityRestore':
    REASON.processing,
  //   Space face matching, dedup, suggestion scans, identity reconciliation, metadata backfill, recounts and the admin
  //   people reset (SharedSpaceService/FaceSuggestionService/PersonService/FaceIdentityMaintenanceService
  //   @OnJob/@OnEvent handlers and helpers called only from them): private photos are processed like any other; every
  //   read of the result (Space people, faces, counts, covers) applies the check (spacePersonNotOnlyPrivate,
  //   hiddenSpacePersonCounts, stand-ins)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.findClosestSpacePerson': REASON.processing,
  //   asset response overlay, person face reads and the cross-owner edit log, each after requireAccess on that asset
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.findSpaceForAssetAndUser': REASON.checkedIds,
  //   Space face matching, dedup, suggestion scans, identity reconciliation, metadata backfill, recounts and the admin
  //   people reset (SharedSpaceService/FaceSuggestionService/PersonService/FaceIdentityMaintenanceService
  //   @OnJob/@OnEvent handlers and helpers called only from them): private photos are processed like any other; every
  //   read of the result (Space people, faces, counts, covers) applies the check (spacePersonNotOnlyPrivate,
  //   hiddenSpacePersonCounts, stand-ins)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.findSpacePersonByLinkedPersonId':
    REASON.processing,
  //   resolves the Space people for the faces of an asset the caller passed AssetRead on (PersonService.getAssetFaces,
  //   the asset response overlay)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.findSpacePersonsByLinkedPersonIds':
    REASON.checkedIds,
  //   SharedSpaceService.getActivities wraps it in redactPrivateActivityAssets and redactPrivateActivityPeople, so an
  //   activity naming a photo marked private later is redacted at read
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getActivities': REASON.callerChecks,
  //   no caller in src (grep)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getAlbumAssetCount': REASON.unused,
  //   Space bookkeeping on removal, unlink, delete, merge and person edits: acts on every face/photo of the person or
  //   Space, private ones included (leaving them would orphan rows), and returns no photo to the caller; the user-
  //   facing entry points gate their ids first (removeAssets: withoutPrivateHidden; face ids: isFaceAssignableInSpace)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getAlbumAssetIdsWithoutOtherSpacePath':
    REASON.write,
  //   names, links, counts of albums and settings: no fact about a photo
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getAlbumNamesByIds': REASON.notAPhotoFact,
  //   names, links, counts of albums and settings: no fact about a photo
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getAlbumSpaceLinks': REASON.notAPhotoFact,
  //   names, links, counts of albums and settings: no fact about a photo
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getAliasesBySpaceAndUser': REASON.notAPhotoFact,
  //   the Space list: the stored cover (thumbnailAssetId) is swapped through coversHiddenFor/spaceCoverFor before any
  //   response
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getAllByUserId': REASON.callerChecks,
  //   Space face matching, dedup, suggestion scans, identity reconciliation, metadata backfill, recounts and the admin
  //   people reset (SharedSpaceService/FaceSuggestionService/PersonService/FaceIdentityMaintenanceService
  //   @OnJob/@OnEvent handlers and helpers called only from them): private photos are processed like any other; every
  //   read of the result (Space people, faces, counts, covers) applies the check (spacePersonNotOnlyPrivate,
  //   hiddenSpacePersonCounts, stand-ins)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getAssetFacesForMatching': REASON.processing,
  //   SharedSpaceService.getSpaceAssetFaces calls it after isAssetInSpace and requireAssetNotPrivateFor (same "Asset
  //   not found")
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getAssetFacesForSpace': REASON.callerChecks,
  //   used by updateSpacePerson, which tests the photo with isPrivateFaceFor right after (added in this pass)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getAssetIdForFace': REASON.callerChecks,
  //   no caller in src (grep)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getAssetIdsInSpace': REASON.unused,
  //   Space face matching, dedup, suggestion scans, identity reconciliation, metadata backfill, recounts and the admin
  //   people reset (SharedSpaceService/FaceSuggestionService/PersonService/FaceIdentityMaintenanceService
  //   @OnJob/@OnEvent handlers and helpers called only from them): private photos are processed like any other; every
  //   read of the result (Space people, faces, counts, covers) applies the check (spacePersonNotOnlyPrivate,
  //   hiddenSpacePersonCounts, stand-ins)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getAssetIdsInSpacePage': REASON.processing,
  //   Space bookkeeping on removal, unlink, delete, merge and person edits: acts on every face/photo of the person or
  //   Space, private ones included (leaving them would orphan rows), and returns no photo to the caller; the user-
  //   facing entry points gate their ids first (removeAssets: withoutPrivateHidden; face ids: isFaceAssignableInSpace)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getAssetIdsWithoutOtherSpacePath': REASON.write,
  //   Space face matching, dedup, suggestion scans, identity reconciliation, metadata backfill, recounts and the admin
  //   people reset (SharedSpaceService/FaceSuggestionService/PersonService/FaceIdentityMaintenanceService
  //   @OnJob/@OnEvent handlers and helpers called only from them): private photos are processed like any other; every
  //   read of the result (Space people, faces, counts, covers) applies the check (spacePersonNotOnlyPrivate,
  //   hiddenSpacePersonCounts, stand-ins)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getAssignedFaceIdsForSpace': REASON.processing,
  //   the Space row; every response with its cover goes through coversHiddenFor/spaceCoverFor; other callers read
  //   settings only
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getById': REASON.callerChecks,
  //   removeAssets expands these and passes the set through withoutPrivateHidden before removing or returning anything
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getDirectAssetIds': REASON.callerChecks,
  //   duplicate resolve hook, on the group's own photos after DuplicateService.resolve's checkAccess
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getEditableByAssetIds': REASON.checkedIds,
  //   Space bookkeeping on removal, unlink, delete, merge and person edits: acts on every face/photo of the person or
  //   Space, private ones included (leaving them would orphan rows), and returns no photo to the caller; the user-
  //   facing entry points gate their ids first (removeAssets: withoutPrivateHidden; face ids: isFaceAssignableInSpace)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getFaceIdsForPerson': REASON.write,
  //   Space face matching, dedup, suggestion scans, identity reconciliation, metadata backfill, recounts and the admin
  //   people reset (SharedSpaceService/FaceSuggestionService/PersonService/FaceIdentityMaintenanceService
  //   @OnJob/@OnEvent handlers and helpers called only from them): private photos are processed like any other; every
  //   read of the result (Space people, faces, counts, covers) applies the check (spacePersonNotOnlyPrivate,
  //   hiddenSpacePersonCounts, stand-ins)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getFaceRecognitionEnabledSpaceIds':
    REASON.processing,
  //   Space face matching, dedup, suggestion scans, identity reconciliation, metadata backfill, recounts and the admin
  //   people reset (SharedSpaceService/FaceSuggestionService/PersonService/FaceIdentityMaintenanceService
  //   @OnJob/@OnEvent handlers and helpers called only from them): private photos are processed like any other; every
  //   read of the result (Space people, faces, counts, covers) applies the check (spacePersonNotOnlyPrivate,
  //   hiddenSpacePersonCounts, stand-ins)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getFirstFaceIdForPerson': REASON.processing,
  //   picks a stored representative when a person goes back to automatic (and in the repair job); stored choices may
  //   hold a private face, served as a stand-in to those who cannot see it
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getFirstValidRepresentativeFaceForPerson':
    REASON.write,
  //   Space face matching, dedup, suggestion scans, identity reconciliation, metadata backfill, recounts and the admin
  //   people reset (SharedSpaceService/FaceSuggestionService/PersonService/FaceIdentityMaintenanceService
  //   @OnJob/@OnEvent handlers and helpers called only from them): private photos are processed like any other; every
  //   read of the result (Space people, faces, counts, covers) applies the check (spacePersonNotOnlyPrivate,
  //   hiddenSpacePersonCounts, stand-ins)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getIdentityEvidenceForSpacePerson':
    REASON.processing,
  //   names, links, counts of albums and settings: no fact about a photo
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getLinkedAlbumCount': REASON.notAPhotoFact,
  //   its one caller, SharedSpaceService.getAssetLinkedAlbums, first drops the ids hidden from the caller
  //   (withoutPrivateHidden); medium test private-mode-space-album-contributions
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getLinkedAlbumsContainingAssets':
    REASON.callerChecks,
  //   GalleryAssetService.getSpaces keeps only the rows whose asset passes checkAccess(AssetRead) (private narrowing)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getMemberSpaceIdsByAssetIds': REASON.callerChecks,
  //   names, links, counts of albums and settings: no fact about a photo
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getMemberSpaceIdsLinkingAlbum':
    REASON.notAPhotoFact,
  //   Space face matching, dedup, suggestion scans, identity reconciliation, metadata backfill, recounts and the admin
  //   people reset (SharedSpaceService/FaceSuggestionService/PersonService/FaceIdentityMaintenanceService
  //   @OnJob/@OnEvent handlers and helpers called only from them): private photos are processed like any other; every
  //   read of the result (Space people, faces, counts, covers) applies the check (spacePersonNotOnlyPrivate,
  //   hiddenSpacePersonCounts, stand-ins)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getMetadataInheritanceCandidates':
    REASON.processing,
  //   request paths map the row through spacePersonAsSeenBy / isSpacePersonHiddenFor (stored representative face
  //   swapped for a stand-in); the rest are jobs
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getPersonById': REASON.callerChecks,
  //   Space face matching, dedup, suggestion scans, identity reconciliation, metadata backfill, recounts and the admin
  //   people reset (SharedSpaceService/FaceSuggestionService/PersonService/FaceIdentityMaintenanceService
  //   @OnJob/@OnEvent handlers and helpers called only from them): private photos are processed like any other; every
  //   read of the result (Space people, faces, counts, covers) applies the check (spacePersonNotOnlyPrivate,
  //   hiddenSpacePersonCounts, stand-ins)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getPersonFaceAssignmentsForSpace':
    REASON.processing,
  //   attach/detach/delete-face paths, after isFaceAssignableInSpace / isFaceReachableInSpace now refuse a face the
  //   caller cannot see (fixed in this pass); also processSpaceFaceMatch (job)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getPersonIdsHoldingFace': REASON.callerChecks,
  //   Space face matching, dedup, suggestion scans, identity reconciliation, metadata backfill, recounts and the admin
  //   people reset (SharedSpaceService/FaceSuggestionService/PersonService/FaceIdentityMaintenanceService
  //   @OnJob/@OnEvent handlers and helpers called only from them): private photos are processed like any other; every
  //   read of the result (Space people, faces, counts, covers) applies the check (spacePersonNotOnlyPrivate,
  //   hiddenSpacePersonCounts, stand-ins)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getPetFacesForAsset': REASON.processing,
  //   Space face matching, dedup, suggestion scans, identity reconciliation, metadata backfill, recounts and the admin
  //   people reset (SharedSpaceService/FaceSuggestionService/PersonService/FaceIdentityMaintenanceService
  //   @OnJob/@OnEvent handlers and helpers called only from them): private photos are processed like any other; every
  //   read of the result (Space people, faces, counts, covers) applies the check (spacePersonNotOnlyPrivate,
  //   hiddenSpacePersonCounts, stand-ins)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getScannableSpacePeopleWithUnassignedFaces':
    REASON.processing,
  //   Space face matching, dedup, suggestion scans, identity reconciliation, metadata backfill, recounts and the admin
  //   people reset (SharedSpaceService/FaceSuggestionService/PersonService/FaceIdentityMaintenanceService
  //   @OnJob/@OnEvent handlers and helpers called only from them): private photos are processed like any other; every
  //   read of the result (Space people, faces, counts, covers) applies the check (spacePersonNotOnlyPrivate,
  //   hiddenSpacePersonCounts, stand-ins)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getSpaceAssetAdder': REASON.processing,
  //   Space face matching, dedup, suggestion scans, identity reconciliation, metadata backfill, recounts and the admin
  //   people reset (SharedSpaceService/FaceSuggestionService/PersonService/FaceIdentityMaintenanceService
  //   @OnJob/@OnEvent handlers and helpers called only from them): private photos are processed like any other; every
  //   read of the result (Space people, faces, counts, covers) applies the check (spacePersonNotOnlyPrivate,
  //   hiddenSpacePersonCounts, stand-ins)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getSpaceIdsForAsset': REASON.processing,
  //   Space face matching, dedup, suggestion scans, identity reconciliation, metadata backfill, recounts and the admin
  //   people reset (SharedSpaceService/FaceSuggestionService/PersonService/FaceIdentityMaintenanceService
  //   @OnJob/@OnEvent handlers and helpers called only from them): private photos are processed like any other; every
  //   read of the result (Space people, faces, counts, covers) applies the check (spacePersonNotOnlyPrivate,
  //   hiddenSpacePersonCounts, stand-ins)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getSpaceIdsWithFaceRecognitionEnabled':
    REASON.processing,
  //   Space face matching, dedup, suggestion scans, identity reconciliation, metadata backfill, recounts and the admin
  //   people reset (SharedSpaceService/FaceSuggestionService/PersonService/FaceIdentityMaintenanceService
  //   @OnJob/@OnEvent handlers and helpers called only from them): private photos are processed like any other; every
  //   read of the result (Space people, faces, counts, covers) applies the check (spacePersonNotOnlyPrivate,
  //   hiddenSpacePersonCounts, stand-ins)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getSpacePersonAssetAdderIds': REASON.processing,
  //   Space face matching, dedup, suggestion scans, identity reconciliation, metadata backfill, recounts and the admin
  //   people reset (SharedSpaceService/FaceSuggestionService/PersonService/FaceIdentityMaintenanceService
  //   @OnJob/@OnEvent handlers and helpers called only from them): private photos are processed like any other; every
  //   read of the result (Space people, faces, counts, covers) applies the check (spacePersonNotOnlyPrivate,
  //   hiddenSpacePersonCounts, stand-ins)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getSpacePersonAssignedFaceEmbeddings':
    REASON.processing,
  //   Space face matching, dedup, suggestion scans, identity reconciliation, metadata backfill, recounts and the admin
  //   people reset (SharedSpaceService/FaceSuggestionService/PersonService/FaceIdentityMaintenanceService
  //   @OnJob/@OnEvent handlers and helpers called only from them): private photos are processed like any other; every
  //   read of the result (Space people, faces, counts, covers) applies the check (spacePersonNotOnlyPrivate,
  //   hiddenSpacePersonCounts, stand-ins)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getSpacePersonByIdentity': REASON.processing,
  //   Space face matching, dedup, suggestion scans, identity reconciliation, metadata backfill, recounts and the admin
  //   people reset (SharedSpaceService/FaceSuggestionService/PersonService/FaceIdentityMaintenanceService
  //   @OnJob/@OnEvent handlers and helpers called only from them): private photos are processed like any other; every
  //   read of the result (Space people, faces, counts, covers) applies the check (spacePersonNotOnlyPrivate,
  //   hiddenSpacePersonCounts, stand-ins)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getSpacePersonFaceAssetIds': REASON.processing,
  //   Space face matching, dedup, suggestion scans, identity reconciliation, metadata backfill, recounts and the admin
  //   people reset (SharedSpaceService/FaceSuggestionService/PersonService/FaceIdentityMaintenanceService
  //   @OnJob/@OnEvent handlers and helpers called only from them): private photos are processed like any other; every
  //   read of the result (Space people, faces, counts, covers) applies the check (spacePersonNotOnlyPrivate,
  //   hiddenSpacePersonCounts, stand-ins)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getSpacePersonMetadataBackfillPage':
    REASON.processing,
  //   Space face matching, dedup, suggestion scans, identity reconciliation, metadata backfill, recounts and the admin
  //   people reset (SharedSpaceService/FaceSuggestionService/PersonService/FaceIdentityMaintenanceService
  //   @OnJob/@OnEvent handlers and helpers called only from them): private photos are processed like any other; every
  //   read of the result (Space people, faces, counts, covers) applies the check (spacePersonNotOnlyPrivate,
  //   hiddenSpacePersonCounts, stand-ins)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getSpacePersonsForAsset': REASON.processing,
  //   Space face matching, dedup, suggestion scans, identity reconciliation, metadata backfill, recounts and the admin
  //   people reset (SharedSpaceService/FaceSuggestionService/PersonService/FaceIdentityMaintenanceService
  //   @OnJob/@OnEvent handlers and helpers called only from them): private photos are processed like any other; every
  //   read of the result (Space people, faces, counts, covers) applies the check (spacePersonNotOnlyPrivate,
  //   hiddenSpacePersonCounts, stand-ins)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getSpacePersonsWithEmbeddings': REASON.processing,
  //   Space face matching, dedup, suggestion scans, identity reconciliation, metadata backfill, recounts and the admin
  //   people reset (SharedSpaceService/FaceSuggestionService/PersonService/FaceIdentityMaintenanceService
  //   @OnJob/@OnEvent handlers and helpers called only from them): private photos are processed like any other; every
  //   read of the result (Space people, faces, counts, covers) applies the check (spacePersonNotOnlyPrivate,
  //   hiddenSpacePersonCounts, stand-ins)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getSpacesLinkedToAlbum': REASON.processing,
  //   Space face matching, dedup, suggestion scans, identity reconciliation, metadata backfill, recounts and the admin
  //   people reset (SharedSpaceService/FaceSuggestionService/PersonService/FaceIdentityMaintenanceService
  //   @OnJob/@OnEvent handlers and helpers called only from them): private photos are processed like any other; every
  //   read of the result (Space people, faces, counts, covers) applies the check (spacePersonNotOnlyPrivate,
  //   hiddenSpacePersonCounts, stand-ins)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getSpacesLinkedToLibrary': REASON.processing,
  //   expandStackAssetIds: on add, requireSpaceShareAccess runs checkAccess (private narrowing) over the expanded set
  //   and omits siblings the caller cannot see; on remove, withoutPrivateHidden
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getStackedAssetIds': REASON.callerChecks,
  //   names, links, counts of albums and settings: no fact about a photo
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.getTimelineHiddenScope': REASON.notAPhotoFact,
  //   a yes/no over the Space's people of type pet (shows the Pets tab); the list itself leaves out people seen only
  //   on private photos. A pet seen only on private photos keeps the tab showing, empty
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.hasPetsBySpaceId': REASON.notAPhotoFact,
  //   the three request paths (Space update cover, getSpaceAssetFaces, createSpaceAssetFace) follow it with
  //   privateAssetHidden / requireAssetNotPrivateFor and the same answer; processSpaceFaceMatch (job) needs private
  //   photos
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.isAssetInSpace': REASON.callerChecks,
  //   every caller checks the face's photo: getSpacePersonThumbnail serves a stand-in after isPrivateFaceFor,
  //   updateSpacePerson refuses a private face (isPrivateFaceFor), and the merge cover pick is a stored choice whose
  //   stand-in is chosen at read time
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.isFaceInSpace': REASON.callerChecks,
  //   no caller in src (grep)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.isPersonFaceAssigned': REASON.unused,
  //   validity of the stored representative in the back-to-automatic edit, the cover job and the repair job; stored
  //   choices follow the stand-in rule
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.isSpacePersonRepresentativeFaceValid':
    REASON.write,
  //   names, links, counts of albums and settings: no fact about a photo
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.isUploaderWithholdingNames': REASON.notAPhotoFact,
  //   Space bookkeeping on removal, unlink, delete, merge and person edits: acts on every face/photo of the person or
  //   Space, private ones included (leaving them would orphan rows), and returns no photo to the caller; the user-
  //   facing entry points gate their ids first (removeAssets: withoutPrivateHidden; face ids: isFaceAssignableInSpace)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.lockSpacePeopleForMerge': REASON.write,
  //   Space bookkeeping on removal, unlink, delete, merge and person edits: acts on every face/photo of the person or
  //   Space, private ones included (leaving them would orphan rows), and returns no photo to the caller; the user-
  //   facing entry points gate their ids first (removeAssets: withoutPrivateHidden; face ids: isFaceAssignableInSpace)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.mergeSpacePersonProfile': REASON.write,
  //   no caller in src (grep)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.reassignPersonFaces': REASON.unused,
  //   Space bookkeeping on removal, unlink, delete, merge and person edits: acts on every face/photo of the person or
  //   Space, private ones included (leaving them would orphan rows), and returns no photo to the caller; the user-
  //   facing entry points gate their ids first (removeAssets: withoutPrivateHidden; face ids: isFaceAssignableInSpace)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.reassignPersonFacesSafe': REASON.write,
  //   Space face matching, dedup, suggestion scans, identity reconciliation, metadata backfill, recounts and the admin
  //   people reset (SharedSpaceService/FaceSuggestionService/PersonService/FaceIdentityMaintenanceService
  //   @OnJob/@OnEvent handlers and helpers called only from them): private photos are processed like any other; every
  //   read of the result (Space people, faces, counts, covers) applies the check (spacePersonNotOnlyPrivate,
  //   hiddenSpacePersonCounts, stand-ins)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.reconcileAlbumGrants': REASON.processing,
  //   Space face matching, dedup, suggestion scans, identity reconciliation, metadata backfill, recounts and the admin
  //   people reset (SharedSpaceService/FaceSuggestionService/PersonService/FaceIdentityMaintenanceService
  //   @OnJob/@OnEvent handlers and helpers called only from them): private photos are processed like any other; every
  //   read of the result (Space people, faces, counts, covers) applies the check (spacePersonNotOnlyPrivate,
  //   hiddenSpacePersonCounts, stand-ins)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.recountPersonsLocked': REASON.processing,
  //   Space bookkeeping on removal, unlink, delete, merge and person edits: acts on every face/photo of the person or
  //   Space, private ones included (leaving them would orphan rows), and returns no photo to the caller; the user-
  //   facing entry points gate their ids first (removeAssets: withoutPrivateHidden; face ids: isFaceAssignableInSpace)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.remove': REASON.write,
  //   SharedSpaceService.removeAssets passes only withoutPrivateHidden ids (the expanded stack included); returns the
  //   removed ids among those
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.removeAssets': REASON.write,
  //   attach/detach/delete-face paths, after isFaceAssignableInSpace / isFaceReachableInSpace now refuse a face the
  //   caller cannot see (fixed in this pass); also processSpaceFaceMatch (job)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.removePersonFace': REASON.callerChecks,
  //   attach/detach/delete-face paths, after isFaceAssignableInSpace / isFaceReachableInSpace now refuse a face the
  //   caller cannot see (fixed in this pass); also processSpaceFaceMatch (job)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.removePersonFaceAssignmentsForSpaceFace':
    REASON.callerChecks,
  //   Space bookkeeping on removal, unlink, delete, merge and person edits: acts on every face/photo of the person or
  //   Space, private ones included (leaving them would orphan rows), and returns no photo to the caller; the user-
  //   facing entry points gate their ids first (removeAssets: withoutPrivateHidden; face ids: isFaceAssignableInSpace)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.removePersonFacesByAssetIds': REASON.write,
  //   Space bookkeeping on removal, unlink, delete, merge and person edits: acts on every face/photo of the person or
  //   Space, private ones included (leaving them would orphan rows), and returns no photo to the caller; the user-
  //   facing entry points gate their ids first (removeAssets: withoutPrivateHidden; face ids: isFaceAssignableInSpace)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.removePersonFacesByLibrary': REASON.write,
  //   Space face matching, dedup, suggestion scans, identity reconciliation, metadata backfill, recounts and the admin
  //   people reset (SharedSpaceService/FaceSuggestionService/PersonService/FaceIdentityMaintenanceService
  //   @OnJob/@OnEvent handlers and helpers called only from them): private photos are processed like any other; every
  //   read of the result (Space people, faces, counts, covers) applies the check (spacePersonNotOnlyPrivate,
  //   hiddenSpacePersonCounts, stand-ins)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.repairInvalidRepresentativeFaces':
    REASON.processing,
  //   Space face matching, dedup, suggestion scans, identity reconciliation, metadata backfill, recounts and the admin
  //   people reset (SharedSpaceService/FaceSuggestionService/PersonService/FaceIdentityMaintenanceService
  //   @OnJob/@OnEvent handlers and helpers called only from them): private photos are processed like any other; every
  //   read of the result (Space people, faces, counts, covers) applies the check (spacePersonNotOnlyPrivate,
  //   hiddenSpacePersonCounts, stand-ins)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.repairOrphanedRepresentativeFaces':
    REASON.processing,
  //   Space bookkeeping on removal, unlink, delete, merge and person edits: acts on every face/photo of the person or
  //   Space, private ones included (leaving them would orphan rows), and returns no photo to the caller; the user-
  //   facing entry points gate their ids first (removeAssets: withoutPrivateHidden; face ids: isFaceAssignableInSpace)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.tombstoneContributionsForUnlink': REASON.write,
  //   Space bookkeeping on removal, unlink, delete, merge and person edits: acts on every face/photo of the person or
  //   Space, private ones included (leaving them would orphan rows), and returns no photo to the caller; the user-
  //   facing entry points gate their ids first (removeAssets: withoutPrivateHidden; face ids: isFaceAssignableInSpace)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.update': REASON.write,
  //   Space bookkeeping on removal, unlink, delete, merge and person edits: acts on every face/photo of the person or
  //   Space, private ones included (leaving them would orphan rows), and returns no photo to the caller; the user-
  //   facing entry points gate their ids first (removeAssets: withoutPrivateHidden; face ids: isFaceAssignableInSpace)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.updatePerson': REASON.write,
  //   Space bookkeeping on removal, unlink, delete, merge and person edits: acts on every face/photo of the person or
  //   Space, private ones included (leaving them would orphan rows), and returns no photo to the caller; the user-
  //   facing entry points gate their ids first (removeAssets: withoutPrivateHidden; face ids: isFaceAssignableInSpace)
  'src/repositories/shared-space.repository.ts::SharedSpaceRepository.updateSpacePersonIdentity': REASON.write,
  //   EXISTS builder; its callers (isSpacePersonHiddenFor) add notPrivateWhere where they need it
  'src/repositories/shared-space.repository.ts::spacePersonFaceOnLiveAsset': REASON.fragment,

  // src/repositories/stack.repository.ts
  //   StackService.delete after requireAccess(StackDelete) (stack.service.ts:82); AssetService copy/delete on checked
  //   ids (asset.service.ts:375, 466)
  'src/repositories/stack.repository.ts::StackRepository.delete': REASON.write,
  //   StackService.deleteAll on ids from checkAccess(StackDelete) (stack.service.ts:89)
  'src/repositories/stack.repository.ts::StackRepository.deleteAll': REASON.write,
  //   StackService.removeAsset: privateAssetHidden first, so a hidden photo is not in the stack
  //   (stack.service.ts:98-101); GalleryStackService.onAssetsTrash event (processing)
  'src/repositories/stack.repository.ts::StackRepository.getForAssetRemoval': REASON.checkedIds,
  //   AssetService.copy after requireAccess(AssetCopy) (asset.service.ts:374)
  'src/repositories/stack.repository.ts::StackRepository.merge': REASON.write,

  // src/repositories/storage-migration.repository.ts
  //   admin-only storage migration estimate (storage-migration.service.ts:53, 83; controller admin: true): file counts
  //   over the server
  'src/repositories/storage-migration.repository.ts::StorageMigrationRepository.getFileCounts': REASON.notAPhotoFact,
  //   admin-only storage migration estimate (storage-migration.service.ts:54): a byte total over the server
  'src/repositories/storage-migration.repository.ts::StorageMigrationRepository.getOriginalsSizeEstimate':
    REASON.notAPhotoFact,
  //   storage-usage.ts:66: a yes/no on whether a library prefix holds other owners files, for the byte total
  'src/repositories/storage-migration.repository.ts::StorageMigrationRepository.hasOtherOwnerFilesUnderPrefix':
    REASON.notAPhotoFact,
  //   storage-template-s3.service.ts:58: a yes/no over the server
  'src/repositories/storage-migration.repository.ts::StorageMigrationRepository.hasS3Originals': REASON.notAPhotoFact,
  //   storage migration job (storage-migration.service.ts): moves files between disk and S3, nothing returned to a
  //   user
  'src/repositories/storage-migration.repository.ts::StorageMigrationRepository.streamAssetFiles': REASON.processing,
  //   storage migration job (storage-migration.service.ts): moves files between disk and S3, nothing returned to a
  //   user
  'src/repositories/storage-migration.repository.ts::StorageMigrationRepository.streamDataSaverVideos':
    REASON.processing,
  //   storage migration job (storage-migration.service.ts): moves files between disk and S3, nothing returned to a
  //   user
  'src/repositories/storage-migration.repository.ts::StorageMigrationRepository.streamDepthMaps': REASON.processing,
  //   storage migration job (storage-migration.service.ts): moves files between disk and S3, nothing returned to a
  //   user
  'src/repositories/storage-migration.repository.ts::StorageMigrationRepository.streamEncodedVideos': REASON.processing,
  //   storage migration job (storage-migration.service.ts): moves files between disk and S3, nothing returned to a
  //   user
  'src/repositories/storage-migration.repository.ts::StorageMigrationRepository.streamOriginals': REASON.processing,
  //   storage migration job (storage-migration.service.ts): moves files between disk and S3, nothing returned to a
  //   user
  'src/repositories/storage-migration.repository.ts::StorageMigrationRepository.streamPersonThumbnails':
    REASON.processing,
  //   storage migration job (storage-migration.service.ts): moves files between disk and S3, nothing returned to a
  //   user
  'src/repositories/storage-migration.repository.ts::StorageMigrationRepository.streamVideoFaceFrames':
    REASON.processing,
  //   storage migration job (storage-migration.service.ts): moves files between disk and S3, nothing returned to a
  //   user
  'src/repositories/storage-migration.repository.ts::StorageMigrationRepository.updateAssetEncodedVideoPath':
    REASON.processing,
  //   storage migration job (storage-migration.service.ts): moves files between disk and S3, nothing returned to a
  //   user
  'src/repositories/storage-migration.repository.ts::StorageMigrationRepository.updateAssetFilePath': REASON.processing,
  //   storage migration job (storage-migration.service.ts): moves files between disk and S3, nothing returned to a
  //   user
  'src/repositories/storage-migration.repository.ts::StorageMigrationRepository.updateAssetOriginalPath':
    REASON.processing,
  //   storage migration job (storage-migration.service.ts): moves files between disk and S3, nothing returned to a
  //   user
  'src/repositories/storage-migration.repository.ts::StorageMigrationRepository.updateDataSaverVideoPath':
    REASON.processing,
  //   storage migration job (storage-migration.service.ts): moves files between disk and S3, nothing returned to a
  //   user
  'src/repositories/storage-migration.repository.ts::StorageMigrationRepository.updateDepthMapPath': REASON.processing,
  //   storage migration job (storage-migration.service.ts): moves files between disk and S3, nothing returned to a
  //   user
  'src/repositories/storage-migration.repository.ts::StorageMigrationRepository.updatePersonThumbnailPath':
    REASON.processing,
  //   storage migration job (storage-migration.service.ts): moves files between disk and S3, nothing returned to a
  //   user
  'src/repositories/storage-migration.repository.ts::StorageMigrationRepository.updateVideoFaceFramePath':
    REASON.processing,

  // src/repositories/sync.repository.ts
  //   owner-only stream (asset.ownerId = the syncing user): the owner's own phones get these rows for their Locked
  //   photos too; for a private photo the asset row itself goes as hidden (privateOwnerSyncAsset), so no app draws it
  'src/repositories/sync.repository.ts::AssetEditSync.getDeletes': REASON.likeLocked,
  //   owner-only stream (asset.ownerId = the syncing user): the owner's own phones get these rows for their Locked
  //   photos too; for a private photo the asset row itself goes as hidden (privateOwnerSyncAsset), so no app draws it
  'src/repositories/sync.repository.ts::AssetEditSync.getUpserts': REASON.likeLocked,
  //   owner-only stream (asset.ownerId = the syncing user): the owner's own phones get these rows for their Locked
  //   photos too; for a private photo the asset row itself goes as hidden (privateOwnerSyncAsset), so no app draws it
  'src/repositories/sync.repository.ts::AssetExifSync.getUpserts': REASON.likeLocked,
  //   owner-only stream (asset.ownerId = the syncing user): the owner's own phones get these rows for their Locked
  //   photos too; for a private photo the asset row itself goes as hidden (privateOwnerSyncAsset), so no app draws it
  'src/repositories/sync.repository.ts::AssetFaceSync.getDeletesV2': REASON.likeLocked,
  //   cluster-group face deletes, unfiltered by visibility upstream, so a face deleted on another owner's Locked photo
  //   goes the same way; a delete carries only the audit id and the face id. The upserts (getUpsertsV3) do filter:
  //   syncNotPrivateUnlessOwn
  'src/repositories/sync.repository.ts::AssetFaceSync.getDeletesV3': REASON.likeLocked,
  //   owner-only stream (asset.ownerId = the syncing user): the owner's own phones get these rows for their Locked
  //   photos too; for a private photo the asset row itself goes as hidden (privateOwnerSyncAsset), so no app draws it
  'src/repositories/sync.repository.ts::AssetFaceSync.getUpsertsV2': REASON.likeLocked,
  //   owner-only stream (asset.ownerId = the syncing user): the owner's own phones get these rows for their Locked
  //   photos too; for a private photo the asset row itself goes as hidden (privateOwnerSyncAsset), so no app draws it
  'src/repositories/sync.repository.ts::AssetMetadataSync.getDeletes': REASON.likeLocked,
  //   owner-only stream (asset.ownerId = the syncing user): the owner's own phones get these rows for their Locked
  //   photos too; for a private photo the asset row itself goes as hidden (privateOwnerSyncAsset), so no app draws it
  'src/repositories/sync.repository.ts::AssetMetadataSync.getUpserts': REASON.likeLocked,
  //   owner-only stream (asset.ownerId = the syncing user): the owner's own phones get these rows for their Locked
  //   photos too; for a private photo the asset row itself goes as hidden (privateOwnerSyncAsset), so no app draws it
  'src/repositories/sync.repository.ts::AssetOcrSync.getDeletes': REASON.likeLocked,
  //   owner-only stream (asset.ownerId = the syncing user): the owner's own phones get these rows for their Locked
  //   photos too; for a private photo the asset row itself goes as hidden (privateOwnerSyncAsset), so no app draws it
  'src/repositories/sync.repository.ts::AssetOcrSync.getUpserts': REASON.likeLocked,

  // src/repositories/tag.repository.ts
  //   TagService.bulkUntagAssets on ids from checkAccess(AssetUpdate), narrowed by private mode
  //   (tag.service.ts:132-138)
  'src/repositories/tag.repository.ts::TagRepository.deleteAssetIds': REASON.write,
  //   tag cleanup job (tag.service.ts:207)
  'src/repositories/tag.repository.ts::TagRepository.deleteEmptyTags': REASON.processing,
  //   the bulk helper behind TagService.addAssets/removeAssets (asset.util.ts:42, 85): its "already in it" answer is
  //   narrowed by withoutPrivateHidden, so a hidden photo answers as absent
  'src/repositories/tag.repository.ts::TagRepository.getAssetIds': REASON.checkedIds,
  //   TagService rename/remove (tag.service.ts:85, 105) after TagUpdate/TagDelete access: ids only queue sidecar re-
  //   sync of the tagged photos, nothing returned
  'src/repositories/tag.repository.ts::TagRepository.getAssetIdsByTagId': REASON.processing,
  //   TagService.getAllForAssets after requireAccess(AssetUpdate, assetIds) (tag.service.ts:41-43)
  'src/repositories/tag.repository.ts::TagRepository.getIdsForAssets': REASON.checkedIds,
  //   asset.util.ts:110 removeAssets on ids that passed the access check and withoutPrivateHidden; returns nothing
  'src/repositories/tag.repository.ts::TagRepository.removeAssetIds': REASON.write,
  //   DuplicateService resolve on checked ids (duplicate.service.ts:223) and the metadata tag job
  //   (metadata.service.ts:689)
  'src/repositories/tag.repository.ts::TagRepository.replaceAssetTags': REASON.write,

  // src/repositories/trash.repository.ts
  //   TrashService.handleEmptyTrash job (trash.service.ts:68)
  'src/repositories/trash.repository.ts::TrashRepository.getDeletedIds': REASON.processing,
  //   TrashService.restoreAssets after requireAccess(AssetDelete, ids), narrowed by private mode
  //   (trash.service.ts:21-22)
  'src/repositories/trash.repository.ts::TrashRepository.restoreAll': REASON.write,

  // src/repositories/user.repository.ts
  //   ServerService.getStatistics (admin server stats): per-user counts leave out only Hidden, so Locked photos count;
  //   design: 'the admin's per-user counts include them, as the admin can count the Locked Folder'
  'src/repositories/user.repository.ts::UserRepository.getUserStats': REASON.likeLocked,
  //   GalleryBaseService.syncUsage (user/admin usage sync job paths) and AuthService.syncOAuthClaims: sums file sizes
  //   into user.quotaUsageInBytes; private photos take storage like any other
  'src/repositories/user.repository.ts::UserRepository.syncUsage': REASON.notAPhotoFact,

  // src/repositories/video-stream.repository.ts
  //   TranscodingService microservice handlers (HlsSessionEnd, HlsHeartbeat, session start, expiry sweep); nothing
  //   returned to a user
  'src/repositories/video-stream.repository.ts::VideoStreamRepository.deleteSession': REASON.processing,
  //   TranscodingService microservice handlers (HlsSessionEnd, HlsHeartbeat, session start, expiry sweep); nothing
  //   returned to a user
  'src/repositories/video-stream.repository.ts::VideoStreamRepository.extendSession': REASON.processing,
  //   TranscodingService microservice handlers (HlsSessionEnd, HlsHeartbeat, session start, expiry sweep); nothing
  //   returned to a user
  'src/repositories/video-stream.repository.ts::VideoStreamRepository.getExpiredSessions': REASON.processing,
  //   HlsService (main playlist, media playlist, segment) after requireAccess(AssetView, [assetId]) on every request,
  //   so a stream stops at the next request once the photo is hidden
  'src/repositories/video-stream.repository.ts::VideoStreamRepository.getForMainPlaylist': REASON.checkedIds,
  //   HlsService (main playlist, media playlist, segment) after requireAccess(AssetView, [assetId]) on every request,
  //   so a stream stops at the next request once the photo is hidden
  'src/repositories/video-stream.repository.ts::VideoStreamRepository.getForMediaPlaylist': REASON.checkedIds,
  //   TranscodingService microservice handlers (HlsSessionEnd, HlsHeartbeat, session start, expiry sweep); nothing
  //   returned to a user
  'src/repositories/video-stream.repository.ts::VideoStreamRepository.getForTranscoding': REASON.processing,
  //   HlsService (main playlist, media playlist, segment) after requireAccess(AssetView, [assetId]) on every request,
  //   so a stream stops at the next request once the photo is hidden
  'src/repositories/video-stream.repository.ts::VideoStreamRepository.getSession': REASON.checkedIds,

  // src/repositories/workflow.repository.ts
  //   WorkflowExecutionService.onAssetTrigger (@OnJob WorkflowAssetTrigger) reads the photo that triggered its owner's
  //   workflow; the run's AuthDto carries only that id in workflowAssetIds, so anything further it asks for goes
  //   through the check
  'src/repositories/workflow.repository.ts::WorkflowRepository.getForAssetV1': REASON.processing,

  // src/schema/migrations-gallery/1775100000000-DropSpacePersonThumbnailPath.ts
  //   a migration: the server changing its own schema and data, nothing returned to a user
  'src/schema/migrations-gallery/1775100000000-DropSpacePersonThumbnailPath.ts::up': REASON.processing,

  // src/schema/migrations-gallery/1777000000000-AddSpacePersonCounts.ts
  //   a schema migration, run by the server's migrator at start; returns nothing to a user
  'src/schema/migrations-gallery/1777000000000-AddSpacePersonCounts.ts::up': REASON.processing,

  // src/schema/migrations-gallery/1778100000000-SharedSpaceAuditTables.ts
  //   a schema migration, run once by the migrator at start-up; nothing it reads is returned to a user
  'src/schema/migrations-gallery/1778100000000-SharedSpaceAuditTables.ts::up': REASON.processing,

  // src/schema/migrations-gallery/1778200000000-LibraryAuditTables.ts
  //   a migration: the server changing its own schema and data, nothing returned to a user
  'src/schema/migrations-gallery/1778200000000-LibraryAuditTables.ts::up': REASON.processing,

  // src/schema/migrations-gallery/1779100000000-AddSharedSpaceAlbumCreateSideTriggers.ts
  //   a schema migration, run by the server's migrator at start; returns nothing to a user
  'src/schema/migrations-gallery/1779100000000-AddSharedSpaceAlbumCreateSideTriggers.ts::up': REASON.processing,

  // src/schema/migrations-gallery/1779200000000-AddSharedSpaceAlbumDeleteSideTriggers.ts
  //   a schema migration, run once by the migrator at start-up; nothing it reads is returned to a user
  'src/schema/migrations-gallery/1779200000000-AddSharedSpaceAlbumDeleteSideTriggers.ts::up': REASON.processing,

  // src/schema/migrations-gallery/1779300000000-FixUserHasAlbumPathSoftDeleted.ts
  //   a schema migration, run once by the migrator at start-up; nothing it reads is returned to a user
  'src/schema/migrations-gallery/1779300000000-FixUserHasAlbumPathSoftDeleted.ts::down': REASON.processing,
  //   a schema migration, run once by the migrator at start-up; nothing it reads is returned to a user
  'src/schema/migrations-gallery/1779300000000-FixUserHasAlbumPathSoftDeleted.ts::up': REASON.processing,

  // src/schema/migrations-gallery/1790900000000-SplitSharedPersonGroups.ts
  //   a migration: the server changing its own schema and data, nothing returned to a user
  'src/schema/migrations-gallery/1790900000000-SplitSharedPersonGroups.ts::down': REASON.processing,

  // src/schema/migrations-gallery/1791000000000-RepointFaceReviewToPersonGroup.ts
  //   a schema migration, run by the server's migrator at start; returns nothing to a user
  'src/schema/migrations-gallery/1791000000000-RepointFaceReviewToPersonGroup.ts::up': REASON.processing,

  // src/schema/migrations-gallery/1794000000000-AddAssetFavoriteTables.ts
  //   a schema migration, run once by the migrator at start-up; nothing it reads is returned to a user
  'src/schema/migrations-gallery/1794000000000-AddAssetFavoriteTables.ts::up': REASON.processing,

  // src/schema/migrations-gallery/1794100000000-DropAssetIsFavoriteColumn.ts
  //   a migration: the server changing its own schema and data, nothing returned to a user
  'src/schema/migrations-gallery/1794100000000-DropAssetIsFavoriteColumn.ts::down': REASON.processing,

  // src/schema/migrations-gallery/1798100000000-AddAssetFaceCreatorTable.ts
  //   a migration: the server changing its own schema and data, nothing returned to a user
  'src/schema/migrations-gallery/1798100000000-AddAssetFaceCreatorTable.ts::down': REASON.processing,
  //   a migration: the server changing its own schema and data, nothing returned to a user
  'src/schema/migrations-gallery/1798100000000-AddAssetFaceCreatorTable.ts::up': REASON.processing,

  // src/schema/migrations-gallery/1798500000000-AddAssetJobStatusGalleryTable.ts
  //   a schema migration, run by the server's migrator at start; returns nothing to a user
  'src/schema/migrations-gallery/1798500000000-AddAssetJobStatusGalleryTable.ts::down': REASON.processing,
  //   a schema migration, run by the server's migrator at start; returns nothing to a user
  'src/schema/migrations-gallery/1798500000000-AddAssetJobStatusGalleryTable.ts::up': REASON.processing,

  // src/schema/migrations-gallery/1798600000000-AddPersonIdentityTable.ts
  //   a schema migration, run by the server's migrator at start; returns nothing to a user
  'src/schema/migrations-gallery/1798600000000-AddPersonIdentityTable.ts::up': REASON.processing,

  // src/schema/migrations-gallery/1798700000000-AddPersonPetTable.ts
  //   a schema migration, run once by the migrator at start-up; nothing it reads is returned to a user
  'src/schema/migrations-gallery/1798700000000-AddPersonPetTable.ts::up': REASON.processing,

  // src/schema/migrations-gallery/1798800000000-RestoreAssetIsFavoriteProjection.ts
  //   a migration: the server changing its own schema and data, nothing returned to a user
  'src/schema/migrations-gallery/1798800000000-RestoreAssetIsFavoriteProjection.ts::up': REASON.processing,

  // src/schema/migrations-gallery/1798900000000-MoveVideoTrimToSidecar.ts
  //   a schema migration, run once by the migrator at start-up; nothing it reads is returned to a user
  'src/schema/migrations-gallery/1798900000000-MoveVideoTrimToSidecar.ts::down': REASON.processing,
  //   a schema migration, run once by the migrator at start-up; nothing it reads is returned to a user
  'src/schema/migrations-gallery/1798900000000-MoveVideoTrimToSidecar.ts::up': REASON.processing,

  // src/schema/migrations-gallery/1799000000000-AddAssetImageAdjustTable.ts
  //   a migration: the server changing its own schema and data, nothing returned to a user
  'src/schema/migrations-gallery/1799000000000-AddAssetImageAdjustTable.ts::down': REASON.processing,
  //   a migration: the server changing its own schema and data, nothing returned to a user
  'src/schema/migrations-gallery/1799000000000-AddAssetImageAdjustTable.ts::up': REASON.processing,

  // src/schema/migrations-gallery/1801200000000-AddPersonCoverTables.ts
  //   a schema migration, run by the server's migrator at start; returns nothing to a user
  'src/schema/migrations-gallery/1801200000000-AddPersonCoverTables.ts::up': REASON.processing,

  // src/schema/migrations-gallery/1801500000000-AddSpacePeopleSync.ts
  //   a schema migration, run once by the migrator at start-up; nothing it reads is returned to a user
  'src/schema/migrations-gallery/1801500000000-AddSpacePeopleSync.ts::up': REASON.processing,

  // src/schema/migrations-gallery/1801650000000-RestoreSpacePersonMetadataAuthors.ts
  //   a migration: the server changing its own schema and data, nothing returned to a user
  'src/schema/migrations-gallery/1801650000000-RestoreSpacePersonMetadataAuthors.ts::up': REASON.processing,

  // src/schema/migrations-gallery/1802400000000-AddPrivateMode.ts
  //   a schema migration, run by the server's migrator at start; returns nothing to a user
  'src/schema/migrations-gallery/1802400000000-AddPrivateMode.ts::down': REASON.processing,
  //   a schema migration, run by the server's migrator at start; returns nothing to a user
  'src/schema/migrations-gallery/1802400000000-AddPrivateMode.ts::up': REASON.processing,

  // src/schema/migrations-gallery/1802410000000-AddPrivateStandInTouch.ts
  //   a schema migration, run by the server's migrator at start; returns nothing to a user
  'src/schema/migrations-gallery/1802410000000-AddPrivateStandInTouch.ts::up': REASON.processing,

  // src/schema/migrations/1752161055254-AddActivityAssetFk.ts
  //   a schema migration, run once by the migrator at start-up; nothing it reads is returned to a user
  'src/schema/migrations/1752161055254-AddActivityAssetFk.ts::up': REASON.processing,

  // src/schema/migrations/1752267649968-StandardizeNames.ts
  //   a migration: the server changing its own schema and data, nothing returned to a user
  'src/schema/migrations/1752267649968-StandardizeNames.ts::up': REASON.processing,

  // src/schema/migrations/1761755618862-FixColumnNames.ts
  //   a schema migration, run by the server's migrator at start; returns nothing to a user
  'src/schema/migrations/1761755618862-FixColumnNames.ts::up': REASON.processing,

  // src/schema/migrations/1764483051488-OCRBigramsForCJK.ts
  //   a schema migration, run once by the migrator at start-up; nothing it reads is returned to a user
  'src/schema/migrations/1764483051488-OCRBigramsForCJK.ts::up': REASON.processing,

  // src/schema/migrations/1764698859174-SidecarInAssetFile.ts
  //   a schema migration, run once by the migrator at start-up; nothing it reads is returned to a user
  'src/schema/migrations/1764698859174-SidecarInAssetFile.ts::down': REASON.processing,
  //   a schema migration, run once by the migrator at start-up; nothing it reads is returned to a user
  'src/schema/migrations/1764698859174-SidecarInAssetFile.ts::up': REASON.processing,

  // src/schema/migrations/1768336661963-AddAssetWidthHeight.ts
  //   a migration: the server changing its own schema and data, nothing returned to a user
  'src/schema/migrations/1768336661963-AddAssetWidthHeight.ts::up': REASON.processing,

  // src/schema/migrations/1768757482271-SwitchToIsEdited.ts
  //   a schema migration, run by the server's migrator at start; returns nothing to a user
  'src/schema/migrations/1768757482271-SwitchToIsEdited.ts::up': REASON.processing,

  // src/schema/migrations/1769105700133-AddAssetEditSequence.ts
  //   a schema migration, run once by the migrator at start-up; nothing it reads is returned to a user
  'src/schema/migrations/1769105700133-AddAssetEditSequence.ts::up': REASON.processing,

  // src/schema/migrations/1772129818245-FixStupidWhiteSpace.ts
  //   a migration: the server changing its own schema and data, nothing returned to a user
  'src/schema/migrations/1772129818245-FixStupidWhiteSpace.ts::down': REASON.processing,
  //   a migration: the server changing its own schema and data, nothing returned to a user
  'src/schema/migrations/1772129818245-FixStupidWhiteSpace.ts::up': REASON.processing,

  // src/schema/migrations/1773242919341-EncodedVideoAssetFiles.ts
  //   a schema migration, run by the server's migrator at start; returns nothing to a user
  'src/schema/migrations/1773242919341-EncodedVideoAssetFiles.ts::down': REASON.processing,
  //   a schema migration, run by the server's migrator at start; returns nothing to a user
  'src/schema/migrations/1773242919341-EncodedVideoAssetFiles.ts::up': REASON.processing,

  // src/schema/migrations/1773956345315-DuplicateSharedLinkAssets.ts
  //   a migration: the server changing its own schema and data, nothing returned to a user
  'src/schema/migrations/1773956345315-DuplicateSharedLinkAssets.ts::up': REASON.processing,

  // src/schema/migrations/1776848612954-MigrateAlbumOwnerIdToAlbumUser.ts
  //   a schema migration, run once by the migrator at start-up; nothing it reads is returned to a user
  'src/schema/migrations/1776848612954-MigrateAlbumOwnerIdToAlbumUser.ts::down': REASON.processing,
  //   a schema migration, run once by the migrator at start-up; nothing it reads is returned to a user
  'src/schema/migrations/1776848612954-MigrateAlbumOwnerIdToAlbumUser.ts::up': REASON.processing,

  // src/schema/migrations/1780435471692-DeleteMismatchedAssetFaces.ts
  //   a schema migration, run by the server's migrator at start; returns nothing to a user
  'src/schema/migrations/1780435471692-DeleteMismatchedAssetFaces.ts::up': REASON.processing,

  // src/schema/migrations/1780592071031-AssetOcrSync.ts
  //   a migration: the server changing its own schema and data, nothing returned to a user
  'src/schema/migrations/1780592071031-AssetOcrSync.ts::down': REASON.processing,
  //   a migration: the server changing its own schema and data, nothing returned to a user
  'src/schema/migrations/1780592071031-AssetOcrSync.ts::up': REASON.processing,

  // src/schema/migrations/1786385711807-AlbumOwnerDeleteTrigger.ts
  //   a schema migration, run once by the migrator at start-up; nothing it reads is returned to a user
  'src/schema/migrations/1786385711807-AlbumOwnerDeleteTrigger.ts::up': REASON.processing,

  // src/schema/migrations/1787148183729-ClusterGroups.ts
  //   a migration: the server changing its own schema and data, nothing returned to a user
  'src/schema/migrations/1787148183729-ClusterGroups.ts::down': REASON.processing,
  //   a migration: the server changing its own schema and data, nothing returned to a user
  'src/schema/migrations/1787148183729-ClusterGroups.ts::up': REASON.processing,

  // src/schema/migrations/1787148183730-DeleteMismatchedMemoryAssets.ts
  //   a migration: the server changing its own schema and data, nothing returned to a user
  'src/schema/migrations/1787148183730-DeleteMismatchedMemoryAssets.ts::up': REASON.processing,

  // src/schema/migrations/1790616293884-PersonSharing.ts
  //   a schema migration, run by the server's migrator at start; returns nothing to a user
  'src/schema/migrations/1790616293884-PersonSharing.ts::up': REASON.processing,

  // src/schema/migrations/1792213725597-AddAssetFaceAssetState.ts
  //   a schema migration, run once by the migrator at start-up; nothing it reads is returned to a user
  'src/schema/migrations/1792213725597-AddAssetFaceAssetState.ts::up': REASON.processing,

  // src/services/shared-space.service.ts
  //   AlbumAssetsRemove event handler (shared-space.service.ts:5060): Space face projection cleanup
  'src/services/shared-space.service.ts::SharedSpaceService.onAlbumAssetsRemove': REASON.processing,

  // src/utils/asset-filter.ts
  //   builds WHERE conditions for an asset query (date/type/etc.); used by withAssetFilter and shared-space.repository
  //   on queries that apply the private check; adds no rows
  'src/utils/asset-filter.ts::assetFilterConditions': REASON.fragment,

  // src/utils/database.ts
  //   upstream query helper in database.ts, composed into reads that each apply the check
  'src/utils/database.ts::albumAssets': REASON.fragment,
  //   upstream query helper in database.ts, composed into reads that each apply the check
  'src/utils/database.ts::branchPredicates': REASON.fragment,
  //   upstream query helper in database.ts, composed into reads that each apply the check
  'src/utils/database.ts::encodedVideoFiles': REASON.fragment,
  //   upstream query helper in database.ts, composed into reads that each apply the check
  'src/utils/database.ts::hasPeople': REASON.fragment,
  //   upstream query helper in database.ts, composed into reads that each apply the check
  'src/utils/database.ts::hasTags': REASON.fragment,
  //   upstream query helper in database.ts, composed into reads that each apply the check
  'src/utils/database.ts::inSharedAlbum': REASON.fragment,
  //   V3 search builder; its only callers (search.repository.ts:737-811) pass the scope from searchScopeV3, whose
  //   ownership predicate ANDs notPrivateFor (viewer-scope.ts:346)
  'src/utils/database.ts::searchAssetBuilder': REASON.fragment,
  //   legacy builder; each caller adds the check: asset-filter.ts:134-138 withNotPrivate, shared-
  //   space.repository.ts:2371 notPrivateWhere, smart-facet.repository.ts:941 candidate query with the check
  'src/utils/database.ts::searchAssetBuilderLegacy': REASON.fragment,
  //   upstream query helper in database.ts, composed into reads that each apply the check
  'src/utils/database.ts::selectReturnedExifInfo': REASON.fragment,
  //   upstream query helper in database.ts, composed into reads that each apply the check
  'src/utils/database.ts::tagAssets': REASON.fragment,
  //   upstream query helper in database.ts, composed into reads that each apply the check
  'src/utils/database.ts::visibleFaces': REASON.fragment,
  //   upstream query helper in database.ts, composed into reads that each apply the check
  'src/utils/database.ts::withCoordinatesFilter': REASON.fragment,
  //   upstream query helper in database.ts, composed into reads that each apply the check
  'src/utils/database.ts::withEdits': REASON.fragment,
  //   upstream query helper in database.ts, composed into reads that each apply the check
  'src/utils/database.ts::withExif': REASON.fragment,
  //   upstream query helper in database.ts, composed into reads that each apply the check
  'src/utils/database.ts::withExifInner': REASON.fragment,
  //   upstream query helper in database.ts, composed into reads that each apply the check
  'src/utils/database.ts::withFaces': REASON.fragment,
  //   upstream query helper in database.ts, composed into reads that each apply the check
  'src/utils/database.ts::withFacesAndPeople': REASON.fragment,
  //   upstream query helper in database.ts, composed into reads that each apply the check
  'src/utils/database.ts::withFilePath': REASON.fragment,
  //   upstream query helper in database.ts, composed into reads that each apply the check
  'src/utils/database.ts::withFiles': REASON.fragment,
  //   upstream query helper in database.ts, composed into reads that each apply the check
  'src/utils/database.ts::withSmartSearch': REASON.fragment,
  //   upstream query helper in database.ts, composed into reads that each apply the check
  'src/utils/database.ts::withTagId': REASON.fragment,
  //   upstream query helper in database.ts, composed into reads that each apply the check
  'src/utils/database.ts::withTags': REASON.fragment,

  // src/utils/face-decline-merge.ts
  //   merge bookkeeping: moves verdict/decline rows from the merged-away person or identity to the survivor, every
  //   face included (leaving private ones behind would orphan them); returns nothing
  'src/utils/face-decline-merge.ts::retargetDeclinePersonId': REASON.write,

  // src/utils/face-verdict-merge.ts
  //   merge bookkeeping: moves verdict/decline rows from the merged-away person or identity to the survivor, every
  //   face included (leaving private ones behind would orphan them); returns nothing
  'src/utils/face-verdict-merge.ts::rekeyVerdictIdentity': REASON.write,
  //   merge bookkeeping: moves verdict/decline rows from the merged-away person or identity to the survivor, every
  //   face included (leaving private ones behind would orphan them); returns nothing
  'src/utils/face-verdict-merge.ts::retargetVerdictPersonId': REASON.write,
  //   merge bookkeeping: moves verdict/decline rows from the merged-away person or identity to the survivor, every
  //   face included (leaving private ones behind would orphan them); returns nothing
  'src/utils/face-verdict-merge.ts::retargetVerdictSpacePersonId': REASON.write,

  // src/utils/favorite.ts
  //   favourite flag selection (smart-search.ts:36), composed into reads that apply the check
  'src/utils/favorite.ts::favoriteExistsFor': REASON.fragment,

  // src/utils/people-filter.ts
  //   narrows the asset query it is handed by a person/identity/space-person EXISTS; it only removes rows, and its
  //   callers' asset sets carry the check (time-bucket-filter withNotPrivate, smart-facet candidates, filter-
  //   suggestion buildFilteredAssetIds, search builder via scope.privateViewer)
  'src/utils/people-filter.ts::hasAnyFaceIdentity': REASON.fragment,
  //   narrows the asset query it is handed by a person/identity/space-person EXISTS; it only removes rows, and its
  //   callers' asset sets carry the check (time-bucket-filter withNotPrivate, smart-facet candidates, filter-
  //   suggestion buildFilteredAssetIds, search builder via scope.privateViewer)
  'src/utils/people-filter.ts::hasAnyPeople': REASON.fragment,
  //   narrows the asset query it is handed by a person/identity/space-person EXISTS; it only removes rows, and its
  //   callers' asset sets carry the check (time-bucket-filter withNotPrivate, smart-facet candidates, filter-
  //   suggestion buildFilteredAssetIds, search builder via scope.privateViewer)
  'src/utils/people-filter.ts::hasAnyPerson': REASON.fragment,
  //   narrows the asset query it is handed by a person/identity/space-person EXISTS; it only removes rows, and its
  //   callers' asset sets carry the check (time-bucket-filter withNotPrivate, smart-facet candidates, filter-
  //   suggestion buildFilteredAssetIds, search builder via scope.privateViewer)
  'src/utils/people-filter.ts::hasAnySpacePerson': REASON.fragment,
  //   narrows the asset query it is handed by a person/identity/space-person EXISTS; it only removes rows, and its
  //   callers' asset sets carry the check (time-bucket-filter withNotPrivate, smart-facet candidates, filter-
  //   suggestion buildFilteredAssetIds, search builder via scope.privateViewer)
  'src/utils/people-filter.ts::hasFaceIdentities': REASON.fragment,
  //   narrows the asset query it is handed by a person/identity/space-person EXISTS; it only removes rows, and its
  //   callers' asset sets carry the check (time-bucket-filter withNotPrivate, smart-facet candidates, filter-
  //   suggestion buildFilteredAssetIds, search builder via scope.privateViewer)
  'src/utils/people-filter.ts::hasSpacePeople': REASON.fragment,
  //   narrows the asset query it is handed by a person/identity/space-person EXISTS; it only removes rows, and its
  //   callers' asset sets carry the check (time-bucket-filter withNotPrivate, smart-facet candidates, filter-
  //   suggestion buildFilteredAssetIds, search builder via scope.privateViewer)
  'src/utils/people-filter.ts::hasSpacePerson': REASON.fragment,

  // src/utils/shared-space-album-scope.ts
  //   a shared scope predicate or id source (Space/album membership, viewer scope, own-timeline hide rule), composed
  //   into the caller's query; each caller is its own unit in this gate and reaches the check or is classified on its
  //   own (the Space visibility guard pins spaceVisibilityGate beside them)
  'src/utils/shared-space-album-scope.ts::accessibleSpaceAlbums': REASON.fragment,
  //   a shared scope predicate or id source (Space/album membership, viewer scope, own-timeline hide rule), composed
  //   into the caller's query; each caller is its own unit in this gate and reaches the check or is classified on its
  //   own (the Space visibility guard pins spaceVisibilityGate beside them)
  'src/utils/shared-space-album-scope.ts::accessibleSpaces': REASON.fragment,
  //   a shared scope predicate or id source (Space/album membership, viewer scope, own-timeline hide rule), composed
  //   into the caller's query; each caller is its own unit in this gate and reaches the check or is classified on its
  //   own (the Space visibility guard pins spaceVisibilityGate beside them)
  'src/utils/shared-space-album-scope.ts::accessibleTimelineAssetPredicate': REASON.fragment,
  //   a shared scope predicate or id source (Space/album membership, viewer scope, own-timeline hide rule), composed
  //   into the caller's query; each caller is its own unit in this gate and reaches the check or is classified on its
  //   own (the Space visibility guard pins spaceVisibilityGate beside them)
  'src/utils/shared-space-album-scope.ts::albumConfinedToViewer': REASON.fragment,
  //   a shared scope predicate or id source (Space/album membership, viewer scope, own-timeline hide rule), composed
  //   into the caller's query; each caller is its own unit in this gate and reaches the check or is classified on its
  //   own (the Space visibility guard pins spaceVisibilityGate beside them)
  'src/utils/shared-space-album-scope.ts::albumMembership': REASON.fragment,
  //   a shared scope predicate or id source (Space/album membership, viewer scope, own-timeline hide rule), composed
  //   into the caller's query; each caller is its own unit in this gate and reaches the check or is classified on its
  //   own (the Space visibility guard pins spaceVisibilityGate beside them)
  'src/utils/shared-space-album-scope.ts::hiddenFromOwnTimeline': REASON.fragment,
  //   a shared scope predicate or id source (Space/album membership, viewer scope, own-timeline hide rule), composed
  //   into the caller's query; each caller is its own unit in this gate and reaches the check or is classified on its
  //   own (the Space visibility guard pins spaceVisibilityGate beside them)
  'src/utils/shared-space-album-scope.ts::spaceAlbumArm': REASON.fragment,
  //   a shared scope predicate or id source (Space/album membership, viewer scope, own-timeline hide rule), composed
  //   into the caller's query; each caller is its own unit in this gate and reaches the check or is classified on its
  //   own (the Space visibility guard pins spaceVisibilityGate beside them)
  'src/utils/shared-space-album-scope.ts::spaceAlbumAssetExistsSql': REASON.fragment,
  //   a shared scope predicate or id source (Space/album membership, viewer scope, own-timeline hide rule), composed
  //   into the caller's query; each caller is its own unit in this gate and reaches the check or is classified on its
  //   own (the Space visibility guard pins spaceVisibilityGate beside them)
  'src/utils/shared-space-album-scope.ts::spaceAssetIdSource': REASON.fragment,
  //   a shared scope predicate or id source (Space/album membership, viewer scope, own-timeline hide rule), composed
  //   into the caller's query; each caller is its own unit in this gate and reaches the check or is classified on its
  //   own (the Space visibility guard pins spaceVisibilityGate beside them)
  'src/utils/shared-space-album-scope.ts::spaceDirectAssetExists': REASON.fragment,
  //   a shared scope predicate or id source (Space/album membership, viewer scope, own-timeline hide rule), composed
  //   into the caller's query; each caller is its own unit in this gate and reaches the check or is classified on its
  //   own (the Space visibility guard pins spaceVisibilityGate beside them)
  'src/utils/shared-space-album-scope.ts::spaceLinkedAlbumIds': REASON.fragment,
};

/** Columns that point at a photo or a face: a table with one is about a photo. */
const PHOTO_COLUMN =
  /\b(assetId|assetFaceId|faceId|primaryAssetId|livePhotoVideoId|faceAssetId|albumThumbnailAssetId|thumbnailAssetId|representativeFaceId)\b/;

/** Every table in src/schema/tables that names a photo, and `asset` itself. */
export const photoTables = (): Set<string> => {
  const dir = join(SERVER_ROOT, 'src/schema/tables');
  const tables = new Set(['asset']);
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
const CHECK_NAMES = new Set(['notPrivateFor', 'isPrivate', 'privatePhotosHiddenFrom']);
const CHECK_FILE = 'src/gallery/utils/asset-private.ts';

const isSource = (file: string) =>
  file.startsWith(join(SERVER_ROOT, 'src/')) && !file.endsWith('.spec.ts') && !file.includes('/src/queries/');

type FunctionUnit = ts.FunctionDeclaration | ts.MethodDeclaration | ts.ArrowFunction | ts.FunctionExpression;

/** The named function a node sits in, as the viewer gate names it. */
const enclosingUnit = (node: ts.Node): { unit: FunctionUnit; name: string } | undefined => {
  for (let parent: ts.Node | undefined = node.parent; parent; parent = parent.parent) {
    if ((ts.isFunctionDeclaration(parent) || ts.isMethodDeclaration(parent)) && parent.name) {
      const owner = ts.findAncestor(parent, ts.isClassDeclaration);
      return { unit: parent, name: (owner?.name ? `${owner.name.getText()}.` : '') + parent.name.getText() };
    }
    if (
      ts.isVariableDeclaration(parent) &&
      ts.isIdentifier(parent.name) &&
      parent.initializer &&
      (ts.isArrowFunction(parent.initializer) || ts.isFunctionExpression(parent.initializer))
    ) {
      return { unit: parent.initializer, name: parent.name.getText() };
    }
  }
  return undefined;
};

/** A table name as Kysely takes it: `'asset'`, `'asset as a'`. */
const tableOf = (literal: string) => literal.split(/\s+as\s+/i, 1)[0].trim();

export type GateResult = { reads: string[]; unchecked: string[] };

/** The core, on any program: which named functions read a photo table, and which of those never reach the check. */
export const analyse = (program: ts.Program, files: readonly ts.SourceFile[], tables: Set<string>): GateResult => {
  const checker = program.getTypeChecker();
  const rawSql = new RegExp(String.raw`\b(?:from|join)\s+"?(${[...tables].join('|')})"?(?![a-z_])`, 'i');

  const nameOf = new Map<FunctionUnit, string>();
  const reads = new Set<FunctionUnit>();
  const callees = new Map<FunctionUnit, Set<ts.Node>>();
  const isCheck = new Set<FunctionUnit>();

  const declarationUnit = (declaration: ts.Declaration | undefined): ts.Node | undefined => {
    if (!declaration) {
      return undefined;
    }
    if (ts.isVariableDeclaration(declaration) && declaration.initializer) {
      return declaration.initializer;
    }
    return declaration;
  };

  for (const source of files) {
    const file = relative(SERVER_ROOT, source.fileName);
    const visit = (node: ts.Node) => {
      const found = enclosingUnit(node);
      if (found) {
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
            reads.add(found.unit);
          }
        }
        if (
          (ts.isNoSubstitutionTemplateLiteral(node) ||
            ts.isTemplateHead(node) ||
            ts.isTemplateMiddle(node) ||
            ts.isTemplateTail(node)) &&
          rawSql.test(node.text)
        ) {
          reads.add(found.unit);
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
      }
      ts.forEachChild(node, visit);
    };
    visit(source);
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
  const covered = (unit: FunctionUnit) => {
    for (let node: ts.Node | undefined = unit; node; node = node.parent) {
      if (reaches.has(node)) {
        return true;
      }
    }
    return false;
  };

  const readNames = new Set<string>();
  const unchecked = new Set<string>();
  for (const unit of reads) {
    const name = nameOf.get(unit)!;
    readNames.add(name);
    if (!covered(unit)) {
      unchecked.add(name);
    }
  }
  // A name read in several places (overloads, two arrows of one const) counts as checked only if all are.
  return { reads: [...readNames].toSorted(), unchecked: [...unchecked].toSorted() };
};

const serverProgram = () => {
  const config = ts.getParsedCommandLineOfConfigFile(
    join(SERVER_ROOT, 'tsconfig.json'),
    {},
    { ...ts.sys, onUnRecoverableConfigFileDiagnostic: () => {} },
  );
  if (!config) {
    throw new Error('tsconfig.json not readable');
  }
  const program = ts.createProgram({
    rootNames: config.fileNames.filter((file) => isSource(file)),
    options: config.options,
  });
  return { program, files: program.getSourceFiles().filter((file) => isSource(file.fileName)) };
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
        '}',
      ].join('\n'),
    };
    const host = ts.createCompilerHost({ baseUrl: SERVER_ROOT, paths: { 'src/*': ['src/*'] } });
    const read = host.readFile;
    host.readFile = (name) => files[name] ?? read(name);
    host.fileExists = (name) => name in files || ts.sys.fileExists(name);
    const getSource = host.getSourceFile;
    host.getSourceFile = (name, version) =>
      name in files ? ts.createSourceFile(name, files[name], version, true) : getSource(name, version);
    const program = ts.createProgram({
      rootNames: Object.keys(files),
      options: { baseUrl: SERVER_ROOT, paths: { 'src/*': ['src/*'] }, noEmit: true },
      host,
    });
    const result = analyse(
      program,
      program.getSourceFiles().filter((file) => file.fileName in files),
      new Set(['asset', 'asset_face', 'album_asset']),
    );

    expect(result.unchecked).toEqual(['src/x.ts::Repo.ownLeak', 'src/x.ts::leaks', 'src/x.ts::rawLeak']);
    expect(result.reads).toContain('src/x.ts::viaHelper');
    expect(result.reads).not.toContain('src/x.ts::notAPhoto');
  });

  it('derives the photo tables from the schema', () => {
    const tables = photoTables();
    for (const table of ['asset', 'asset_face', 'album_asset', 'shared_space_asset', 'stack', 'album', 'person']) {
      expect(tables).toContain(table);
    }
    expect(tables).not.toContain('user');
  });

  it('lists every photo read that does not reach the check, each with its reason', { timeout: 180_000 }, () => {
    const { program, files } = serverProgram();
    const { unchecked } = analyse(program, files, photoTables());
    const unlisted = unchecked.filter((key) => !(key in ALLOWED));
    const stale = Object.keys(ALLOWED).filter((key) => !unchecked.includes(key));

    // An unlisted read: apply the check (`notPrivateWhere(viewer)`, `withNotPrivate`, a stand-in helper), or, if it
    // is right without one, add it above with the reason that holds. A stale entry: the read is gone or now checked.
    expect({ unlisted, stale }).toEqual({ unlisted: [], stale: [] });
  });
});
