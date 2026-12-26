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

// Films (specs/2026-12-25-films-design.md)
export enum FilmShape {
  Landscape = 'landscape',
  Square = 'square',
  Portrait = 'portrait',
}

export const FilmShapeSchema = z.enum(FilmShape).describe('Shape of a film').meta({ id: 'FilmShape' });

export enum FilmStatus {
  Making = 'making',
  Ready = 'ready',
  Failed = 'failed',
}

export const FilmStatusSchema = z.enum(FilmStatus).describe('How far a film is').meta({ id: 'FilmStatus' });

// Creations (specs/2026-12-24-creations-design.md). The values are stored.
export enum CreationWhen {
  Trip = 'trip',
  Person = 'person',
  Pet = 'pet',
  Favorite = 'favorite',
  Words = 'words',
  Burst = 'burst',
  Place = 'place',
}

export enum CreationMake {
  Collage = 'collage',
  Strip = 'strip',
  Styled = 'styled',
  ThenAndNow = 'then_and_now',
  Flipbook = 'flipbook',
  Film = 'film',
}

export enum CreationLook {
  None = 'none',
  Golden = 'golden',
  Film = 'film',
  Noir = 'noir',
  Lively = 'lively',
  Candy = 'candy',
}

export enum CreationOften {
  Day = 'day',
  Week = 'week',
  Month = 'month',
}

export enum CreationStatus {
  Open = 'open',
  Saved = 'saved',
  Dismissed = 'dismissed',
}
