import z from 'zod';
import { ASPECT_CLASSES } from 'src/gallery/utils/aspect-class-sql.js';

// Wholly fork-defined enums. src/enum.ts re-exports this module, so import them from 'src/enum.js' as usual.
export enum SharedSpaceRole {
  Owner = 'owner',
  Editor = 'editor',
  Viewer = 'viewer',
}

export enum SharedSpaceActivityType {
  AssetAdd = 'asset_add',
  AssetRemove = 'asset_remove',
  AssetEdit = 'asset_edit',
  MemberJoin = 'member_join',
  MemberLeave = 'member_leave',
  MemberRemove = 'member_remove',
  MemberRoleChange = 'member_role_change',
  CoverChange = 'cover_change',
  SpaceRename = 'space_rename',
  SpaceColorChange = 'space_color_change',
  PersonUpdate = 'person_update',
  PersonDelete = 'person_delete',
  PersonMerge = 'person_merge',
  PersonFaceAssign = 'person_face_assign',
  PersonFaceDetach = 'person_face_detach',
  AlbumLink = 'album_link',
  AlbumUnlink = 'album_unlink',
  FamilyTreeLink = 'family_tree_link',
  FamilyTreeUnlink = 'family_tree_unlink',
}

// Family trees (specs/2026-11-29-family-trees-design.md)
export enum FamilyTreeRole {
  Owner = 'owner',
  Editor = 'editor',
  Viewer = 'viewer',
}

export enum FamilyPartnershipStatus {
  Married = 'married',
  Partnered = 'partnered',
  Separated = 'separated',
  Divorced = 'divorced',
  Widowed = 'widowed',
}

export enum FamilyParentKind {
  Birth = 'birth',
  Adoptive = 'adoptive',
  Foster = 'foster',
  Step = 'step',
  Guardian = 'guardian',
}

export enum FamilyOperationType {
  PersonAdd = 'person-add',
  PersonUpdate = 'person-update',
  PersonRemove = 'person-remove',
  PlaceholderTake = 'placeholder-take',
  PartnershipAdd = 'partnership-add',
  PartnershipUpdate = 'partnership-update',
  PartnershipRemove = 'partnership-remove',
  ParentAdd = 'parent-add',
  ParentUpdate = 'parent-update',
  ParentRemove = 'parent-remove',
  MainParentsSet = 'main-parents-set',
  OpeningSet = 'opening-set',
  PhotoLink = 'photo-link',
  PhotoUnlink = 'photo-unlink',
  Copy = 'copy',
  SyncRemove = 'sync-remove',
}

export enum TimeBucketSize {
  Year = 'year',
  Month = 'month',
  Day = 'day',
}

export const TimeBucketSizeSchema = z
  .enum(TimeBucketSize)
  .describe('Timeline bucket granularity')
  .meta({ id: 'TimeBucketSize' });

// Library Cleanup (specs/2026-09-23-library-cleanup-design.md)
export enum CleanupQueue {
  Rewind = 'rewind',
  SpaceHogs = 'space_hogs',
  Bursts = 'bursts',
  Screenshots = 'screenshots',
  Blurry = 'blurry',
}

export enum CleanupDecisionType {
  Keep = 'keep',
}

/** #1038: which photos the Photos timeline shows (unset: both). */
export enum LibraryView {
  Personal = 'personal',
  Spaces = 'spaces',
}

export const LibraryViewSchema = z
  .enum(LibraryView)
  .describe('Only your photos that are in no space, or only the photos of the spaces on your timeline (unset: both)')
  .meta({ id: 'LibraryView' });

/** The shape classes of the Aspect ratio filter (specs/2026-11-06-aspect-ratio-filter-design.md). */
export const AssetAspectClassSchema = z
  .enum(ASPECT_CLASSES)
  .describe('Picture shape: landscape, square, portrait, panorama-wide or panorama-tall')
  .meta({ id: 'AssetAspectClass' });

export type AssetAspectClass = z.infer<typeof AssetAspectClassSchema>;
