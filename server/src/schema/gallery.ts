import { AlbumSpaceAssetAuditTable } from 'src/schema/tables/album-space-asset-audit.table.js';
import { AlbumSpaceAssetTable } from 'src/schema/tables/album-space-asset.table.js';
import { AssetDataSaverVideoTable } from 'src/schema/tables/asset-data-saver-video.table.js';
import { AssetDuplicateChecksumTable } from 'src/schema/tables/asset-duplicate-checksum.table.js';
import { AssetFaceCreatorTable } from 'src/schema/tables/asset-face-creator.table.js';
import { AssetFaceVideoFrameTable } from 'src/schema/tables/asset-face-video-frame.table.js';
import { AssetFavoriteAuditTable } from 'src/schema/tables/asset-favorite-audit.table.js';
import { AssetFavoriteTable } from 'src/schema/tables/asset-favorite.table.js';
import { AssetImageAdjustTable } from 'src/schema/tables/asset-image-adjust.table.js';
import { AssetJobStatusGalleryTable } from 'src/schema/tables/asset-job-status-gallery.table.js';
import { AssetQualityTable } from 'src/schema/tables/asset-quality.table.js';
import { AssetSpatialSceneOfferTable } from 'src/schema/tables/asset-spatial-scene-offer.table.js';
import { AssetSpatialSceneTable } from 'src/schema/tables/asset-spatial-scene.table.js';
import { AssetVideoTrimTable } from 'src/schema/tables/asset-video-trim.table.js';
import { CleanupDayReviewTable } from 'src/schema/tables/cleanup-day-review.table.js';
import { CleanupDecisionTable } from 'src/schema/tables/cleanup-decision.table.js';
import { FaceIdentityFaceTable } from 'src/schema/tables/face-identity-face.table.js';
import { FaceIdentityFavoriteAuditTable } from 'src/schema/tables/face-identity-favorite-audit.table.js';
import { FaceIdentityFavoriteTable } from 'src/schema/tables/face-identity-favorite.table.js';
import { FaceIdentityTable } from 'src/schema/tables/face-identity.table.js';
import { FacePersonVerdictTable } from 'src/schema/tables/face-person-verdict.table.js';
import { FaceRepairDeclineTable } from 'src/schema/tables/face-repair-decline.table.js';
import { FaceRepairScanFlaggedFaceTable } from 'src/schema/tables/face-repair-scan-flagged-face.table.js';
import { FaceRepairScanTable } from 'src/schema/tables/face-repair-scan.table.js';
import { FamilyMemberPhotoTable } from 'src/schema/tables/family-member-photo.table.js';
import { FamilyMemberPortraitTable } from 'src/schema/tables/family-member-portrait.table.js';
import { FamilyMemberSyncTable } from 'src/schema/tables/family-member-sync.table.js';
import { FamilyMemberTable } from 'src/schema/tables/family-member.table.js';
import { FamilyParentTable } from 'src/schema/tables/family-parent.table.js';
import { FamilyPartnershipTable } from 'src/schema/tables/family-partnership.table.js';
import { FamilySelfTable } from 'src/schema/tables/family-self.table.js';
import { FamilyTreeChangePhotoTable } from 'src/schema/tables/family-tree-change-photo.table.js';
import { FamilyTreeChangePortraitTable } from 'src/schema/tables/family-tree-change-portrait.table.js';
import { FamilyTreeChangeTable } from 'src/schema/tables/family-tree-change.table.js';
import { FamilyTreeOpeningTable } from 'src/schema/tables/family-tree-opening.table.js';
import { FamilyTreeSpaceTable } from 'src/schema/tables/family-tree-space.table.js';
import { FamilyTreeUserTable } from 'src/schema/tables/family-tree-user.table.js';
import { FamilyTreeTable } from 'src/schema/tables/family-tree.table.js';
import { FamilyUsedIdTable } from 'src/schema/tables/family-used-id.table.js';
import { LibraryAssetAuditTable } from 'src/schema/tables/library-asset-audit.table.js';
import { LibraryAuditTable } from 'src/schema/tables/library-audit.table.js';
import { LibraryUserTable } from 'src/schema/tables/library-user.table.js';
import { PersonCoverTable } from 'src/schema/tables/person-cover.table.js';
import { PersonGroupSplitPersonTable } from 'src/schema/tables/person-group-split-person.table.js';
import { PersonGroupSplitShareTable } from 'src/schema/tables/person-group-split-share.table.js';
import { PersonGroupSplitTable } from 'src/schema/tables/person-group-split.table.js';
import { PersonIdentityAuditTable } from 'src/schema/tables/person-identity-audit.table.js';
import { PersonIdentityTable } from 'src/schema/tables/person-identity.table.js';
import { PersonPetTable } from 'src/schema/tables/person-pet.table.js';
import { PetSearchTable } from 'src/schema/tables/pet-search.table.js';
import { SharedLinkSpaceTable } from 'src/schema/tables/shared-link-space.table.js';
import { SharedSpaceActivityTable } from 'src/schema/tables/shared-space-activity.table.js';
import { SharedSpaceAlbumAssetAuditTable } from 'src/schema/tables/shared-space-album-asset-audit.table.js';
import { SharedSpaceAlbumAuditTable } from 'src/schema/tables/shared-space-album-audit.table.js';
import { SharedSpaceAlbumFolderAuditTable } from 'src/schema/tables/shared-space-album-folder-audit.table.js';
import { SharedSpaceAlbumFolderTable } from 'src/schema/tables/shared-space-album-folder.table.js';
import { SharedSpaceAlbumHiddenAuditTable } from 'src/schema/tables/shared-space-album-hidden-audit.table.js';
import { SharedSpaceAlbumHiddenTable } from 'src/schema/tables/shared-space-album-hidden.table.js';
import { SharedSpaceAlbumUserAuditTable } from 'src/schema/tables/shared-space-album-user-audit.table.js';
import { SharedSpaceAlbumUserTable } from 'src/schema/tables/shared-space-album-user.table.js';
import { SharedSpaceAlbumTable } from 'src/schema/tables/shared-space-album.table.js';
import { SharedSpaceAssetAuditTable } from 'src/schema/tables/shared-space-asset-audit.table.js';
import { SharedSpaceAssetTable } from 'src/schema/tables/shared-space-asset.table.js';
import { SharedSpaceAuditTable } from 'src/schema/tables/shared-space-audit.table.js';
import { SharedSpaceFaceMatchBackfillTargetTable } from 'src/schema/tables/shared-space-face-match-backfill-target.table.js';
import { SharedSpaceLibraryAssetAuditTable } from 'src/schema/tables/shared-space-library-asset-audit.table.js';
import { SharedSpaceLibraryAuditTable } from 'src/schema/tables/shared-space-library-audit.table.js';
import { SharedSpaceLibraryTable } from 'src/schema/tables/shared-space-library.table.js';
import { SharedSpaceMemberAuditTable } from 'src/schema/tables/shared-space-member-audit.table.js';
import { SharedSpaceMemberTable } from 'src/schema/tables/shared-space-member.table.js';
import { SharedSpacePersonAliasAuditTable } from 'src/schema/tables/shared-space-person-alias-audit.table.js';
import { SharedSpacePersonAliasTable } from 'src/schema/tables/shared-space-person-alias.table.js';
import { SharedSpacePersonAuditTable } from 'src/schema/tables/shared-space-person-audit.table.js';
import { SharedSpacePersonCoverTable } from 'src/schema/tables/shared-space-person-cover.table.js';
import { SharedSpacePersonFaceAuditTable } from 'src/schema/tables/shared-space-person-face-audit.table.js';
import { SharedSpacePersonFaceTable } from 'src/schema/tables/shared-space-person-face.table.js';
import { SharedSpacePersonTable } from 'src/schema/tables/shared-space-person.table.js';
import { SharedSpaceTable } from 'src/schema/tables/shared-space.table.js';
import { StorageMigrationLogTable } from 'src/schema/tables/storage-migration-log.table.js';
import { UserGroupMemberTable } from 'src/schema/tables/user-group-member.table.js';
import { UserGroupTable } from 'src/schema/tables/user-group.table.js';

// Gallery fork tables, spread into ImmichDatabase.tables and merged into DB by src/schema/index.ts.
export const galleryTables = [
  CleanupDayReviewTable,
  CleanupDecisionTable,
  AssetQualityTable,
  AlbumSpaceAssetTable,
  AlbumSpaceAssetAuditTable,
  AssetDataSaverVideoTable,
  AssetDuplicateChecksumTable,
  AssetFaceCreatorTable,
  AssetFavoriteTable,
  AssetFavoriteAuditTable,
  AssetImageAdjustTable,
  AssetSpatialSceneTable,
  AssetSpatialSceneOfferTable,
  AssetFaceVideoFrameTable,
  AssetJobStatusGalleryTable,
  AssetVideoTrimTable,
  FaceIdentityTable,
  FaceIdentityFaceTable,
  FaceIdentityFavoriteTable,
  FaceIdentityFavoriteAuditTable,
  FaceRepairDeclineTable,
  FaceRepairScanFlaggedFaceTable,
  FaceRepairScanTable,
  LibraryAuditTable,
  LibraryUserTable,
  LibraryAssetAuditTable,
  FamilyMemberTable,
  FamilyMemberPhotoTable,
  FamilyMemberPortraitTable,
  FamilyMemberSyncTable,
  FamilyParentTable,
  FamilyPartnershipTable,
  FamilySelfTable,
  FamilyTreeTable,
  FamilyTreeChangeTable,
  FamilyTreeChangePhotoTable,
  FamilyTreeChangePortraitTable,
  FamilyTreeOpeningTable,
  FamilyTreeSpaceTable,
  FamilyTreeUserTable,
  FamilyUsedIdTable,
  FacePersonVerdictTable,
  PersonGroupSplitTable,
  PersonGroupSplitShareTable,
  PersonGroupSplitPersonTable,
  PersonCoverTable,
  PersonIdentityTable,
  PersonIdentityAuditTable,
  PersonPetTable,
  PetSearchTable,
  SharedLinkSpaceTable,
  SharedSpaceTable,
  SharedSpaceAuditTable,
  SharedSpaceMemberTable,
  SharedSpaceMemberAuditTable,
  SharedSpaceAssetTable,
  SharedSpaceAssetAuditTable,
  SharedSpaceFaceMatchBackfillTargetTable,
  SharedSpaceAlbumTable,
  SharedSpaceAlbumAuditTable,
  SharedSpaceAlbumAssetAuditTable,
  SharedSpaceAlbumFolderTable,
  SharedSpaceAlbumFolderAuditTable,
  SharedSpaceAlbumUserTable,
  SharedSpaceAlbumUserAuditTable,
  SharedSpaceAlbumHiddenTable,
  SharedSpaceAlbumHiddenAuditTable,
  SharedSpaceLibraryTable,
  SharedSpaceLibraryAuditTable,
  SharedSpaceLibraryAssetAuditTable,
  SharedSpaceActivityTable,
  SharedSpacePersonTable,
  SharedSpacePersonCoverTable,
  SharedSpacePersonFaceTable,
  SharedSpacePersonAliasTable,
  SharedSpacePersonAliasAuditTable,
  SharedSpacePersonAuditTable,
  SharedSpacePersonFaceAuditTable,
  UserGroupTable,
  UserGroupMemberTable,
  StorageMigrationLogTable,
];

export interface GalleryDB {
  cleanup_day_review: CleanupDayReviewTable;
  cleanup_decision: CleanupDecisionTable;
  asset_quality: AssetQualityTable;
  album_space_asset: AlbumSpaceAssetTable;
  album_space_asset_audit: AlbumSpaceAssetAuditTable;
  asset_data_saver_video: AssetDataSaverVideoTable;
  asset_duplicate_checksum: AssetDuplicateChecksumTable;
  asset_face_creator: AssetFaceCreatorTable;
  asset_favorite: AssetFavoriteTable;
  asset_favorite_audit: AssetFavoriteAuditTable;
  asset_image_adjust: AssetImageAdjustTable;
  asset_spatial_scene: AssetSpatialSceneTable;
  asset_spatial_scene_offer: AssetSpatialSceneOfferTable;
  asset_face_video_frame: AssetFaceVideoFrameTable;
  asset_job_status_gallery: AssetJobStatusGalleryTable;
  asset_video_trim: AssetVideoTrimTable;
  face_identity: FaceIdentityTable;
  face_identity_face: FaceIdentityFaceTable;
  face_identity_favorite: FaceIdentityFavoriteTable;
  face_identity_favorite_audit: FaceIdentityFavoriteAuditTable;
  face_repair_decline: FaceRepairDeclineTable;
  face_repair_scan_flagged_face: FaceRepairScanFlaggedFaceTable;
  face_repair_scan: FaceRepairScanTable;
  family_member: FamilyMemberTable;
  family_member_photo: FamilyMemberPhotoTable;
  family_member_portrait: FamilyMemberPortraitTable;
  family_member_sync: FamilyMemberSyncTable;
  family_parent: FamilyParentTable;
  family_partnership: FamilyPartnershipTable;
  family_self: FamilySelfTable;
  family_tree: FamilyTreeTable;
  family_tree_change: FamilyTreeChangeTable;
  family_tree_change_photo: FamilyTreeChangePhotoTable;
  family_tree_change_portrait: FamilyTreeChangePortraitTable;
  family_tree_opening: FamilyTreeOpeningTable;
  family_tree_space: FamilyTreeSpaceTable;
  family_tree_user: FamilyTreeUserTable;
  family_used_id: FamilyUsedIdTable;
  library_audit: LibraryAuditTable;
  library_user: LibraryUserTable;
  library_asset_audit: LibraryAssetAuditTable;
  face_person_verdict: FacePersonVerdictTable;
  person_group_split: PersonGroupSplitTable;
  person_group_split_share: PersonGroupSplitShareTable;
  person_group_split_person: PersonGroupSplitPersonTable;
  person_cover: PersonCoverTable;
  person_identity: PersonIdentityTable;
  person_identity_audit: PersonIdentityAuditTable;
  person_pet: PersonPetTable;
  pet_search: PetSearchTable;
  shared_link_space: SharedLinkSpaceTable;
  shared_space: SharedSpaceTable;
  shared_space_audit: SharedSpaceAuditTable;
  shared_space_member: SharedSpaceMemberTable;
  shared_space_member_audit: SharedSpaceMemberAuditTable;
  shared_space_asset: SharedSpaceAssetTable;
  shared_space_asset_audit: SharedSpaceAssetAuditTable;
  shared_space_face_match_backfill_target: SharedSpaceFaceMatchBackfillTargetTable;
  shared_space_album: SharedSpaceAlbumTable;
  shared_space_album_audit: SharedSpaceAlbumAuditTable;
  shared_space_album_asset_audit: SharedSpaceAlbumAssetAuditTable;
  shared_space_album_folder: SharedSpaceAlbumFolderTable;
  shared_space_album_folder_audit: SharedSpaceAlbumFolderAuditTable;
  shared_space_album_user: SharedSpaceAlbumUserTable;
  shared_space_album_user_audit: SharedSpaceAlbumUserAuditTable;
  shared_space_album_hidden: SharedSpaceAlbumHiddenTable;
  shared_space_album_hidden_audit: SharedSpaceAlbumHiddenAuditTable;
  shared_space_library: SharedSpaceLibraryTable;
  shared_space_library_audit: SharedSpaceLibraryAuditTable;
  shared_space_library_asset_audit: SharedSpaceLibraryAssetAuditTable;
  shared_space_activity: SharedSpaceActivityTable;
  shared_space_person: SharedSpacePersonTable;
  shared_space_person_cover: SharedSpacePersonCoverTable;
  shared_space_person_face: SharedSpacePersonFaceTable;
  shared_space_person_alias: SharedSpacePersonAliasTable;
  shared_space_person_alias_audit: SharedSpacePersonAliasAuditTable;
  shared_space_person_audit: SharedSpacePersonAuditTable;
  shared_space_person_face_audit: SharedSpacePersonFaceAuditTable;
  user_group: UserGroupTable;
  user_group_member: UserGroupMemberTable;
  storage_migration_log: StorageMigrationLogTable;
}
