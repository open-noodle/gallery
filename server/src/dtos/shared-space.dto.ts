import { createZodDto } from '@immich/nestjs-standard-schema/zod';
import z from 'zod';
import { AlbumResponseSchema } from 'src/dtos/album.dto.js';
import { SharedSpaceRole, UserAvatarColor, UserAvatarColorSchema } from 'src/enum.js';
import { isoDatetimeToDate } from 'src/validation.js';

const SharedSpaceRoleSchema = z.enum(SharedSpaceRole).meta({ id: 'SharedSpaceRole' });

const SharedSpaceCreateSchema = z
  .object({
    name: z.string().trim().min(1).max(100).describe('Space name'),
    description: z.string().max(500).optional().describe('Space description'),
    color: UserAvatarColorSchema.default(UserAvatarColor.Primary).optional().describe('Space color'),
  })
  .meta({ id: 'SharedSpaceCreateDto' });

const SharedSpaceUpdateSchema = z
  .object({
    name: z.string().trim().min(1).max(100).optional().describe('Space name'),
    description: z.string().max(500).optional().describe('Space description'),
    thumbnailAssetId: z.uuidv4().nullable().optional().describe('Thumbnail asset ID'),
    thumbnailCropY: z
      .int()
      .min(0)
      .max(100)
      .nullable()
      .optional()
      .describe('Vertical crop position for cover photo (0-100)'),
    color: UserAvatarColorSchema.optional().describe('Space color'),
    faceRecognitionEnabled: z.boolean().optional().describe('Enable face recognition for this space'),
    petsEnabled: z.boolean().optional().describe('Show pets in space people list'),
    editorsCanAddMembers: z
      .boolean()
      .nullable()
      .optional()
      .describe('Let editors add members (null follows the server setting)'),
    editorsCanChangeRoles: z
      .boolean()
      .nullable()
      .optional()
      .describe('Let editors change viewer and editor roles (null follows the server setting)'),
  })
  .meta({ id: 'SharedSpaceUpdateDto' });

const SharedSpaceMemberCreateSchema = z
  .object({
    userId: z.uuidv4().describe('User ID'),
    role: SharedSpaceRoleSchema.default(SharedSpaceRole.Viewer).optional().describe('Member role'),
  })
  .meta({ id: 'SharedSpaceMemberCreateDto' });

const SharedSpaceMemberUpdateSchema = z
  .object({
    role: SharedSpaceRoleSchema.describe('Member role'),
  })
  .meta({ id: 'SharedSpaceMemberUpdateDto' });

const SharedSpaceMemberResponseSchema = z
  .object({
    userId: z.string().describe('User ID'),
    name: z.string().describe('User name'),
    email: z.string().describe('User email'),
    role: SharedSpaceRoleSchema.describe('Member role'),
    joinedAt: z.string().describe('Join date'),
    profileImagePath: z.string().optional().describe('Profile image path'),
    profileChangedAt: z.string().optional().describe('Profile change date'),
    avatarColor: z.string().optional().describe('Avatar color'),
    showInTimeline: z.boolean().describe('Show space assets in timeline'),
    sharePersonMetadata: z.boolean().describe('Share person names and birth dates with this space'),
    contributionCount: z.int().optional().describe('Number of photos contributed by this member'),
    lastActiveAt: z.string().nullable().optional().describe('Last time this member added a photo'),
    recentAssetId: z.string().nullable().optional().describe('Most recently added asset ID by this member'),
    notifyNewAssets: z
      .boolean()
      .optional()
      .describe('Whether this member is notified of new photos in the space. Present only on the caller’s own row.'),
    notifyMutedUntil: z
      .string()
      .meta({ format: 'date-time' })
      .nullable()
      .optional()
      .describe(
        'Until when this member’s notifications for the space are muted (null: not muted). Present only on the caller’s own row.',
      ),
  })
  .meta({ id: 'SharedSpaceMemberResponseDto' });

const SharedSpaceLinkedLibrarySchema = z
  .object({
    libraryId: z.string(),
    libraryName: z.string(),
    addedById: z.string().nullable(),
    createdAt: z.string().meta({ format: 'date-time' }).describe('Link creation timestamp'),
  })
  .meta({ id: 'SharedSpaceLinkedLibraryDto' });

const LastContributorSchema = z.object({
  id: z.string(),
  name: z.string(),
});

const SharedSpaceMemberManagementSchema = z
  .object({
    editorsCanAddMembers: z
      .boolean()
      .nullable()
      .describe('Space setting for editors adding members (null follows the server)'),
    editorsCanChangeRoles: z
      .boolean()
      .nullable()
      .describe('Space setting for editors changing roles (null follows the server)'),
    serverEditorsCanAddMembers: z.boolean().describe('Server default for editors adding members'),
    serverEditorsCanChangeRoles: z.boolean().describe('Server default for editors changing roles'),
    canAddMembers: z.boolean().describe('Whether the current user can add members'),
    canChangeRoles: z.boolean().describe('Whether the current user can change member roles'),
  })
  .meta({ id: 'SharedSpaceMemberManagementDto' });

const SharedSpaceResponseSchema = z
  .object({
    id: z.string().describe('Space ID'),
    name: z.string().describe('Space name'),
    description: z.string().nullable().optional().describe('Space description'),
    createdById: z.string().describe('Creator user ID'),
    createdAt: z.string().describe('Creation date'),
    updatedAt: z.string().describe('Last update date'),
    memberCount: z.int().optional().describe('Number of members'),
    assetCount: z.int().optional().describe('Number of assets'),
    albumCount: z.int().optional().describe('Number of linked albums'),
    thumbnailAssetId: z.string().nullable().optional().describe('Thumbnail asset ID'),
    thumbnailCropY: z.int().nullable().optional().describe('Vertical crop position for cover photo (0-100)'),
    color: UserAvatarColorSchema.nullable().optional().describe('Space color'),
    faceRecognitionEnabled: z.boolean().optional().describe('Whether face recognition is enabled for this space'),
    petsEnabled: z.boolean().optional().describe('Whether pets are shown in space people list'),
    hasPets: z.boolean().optional().describe('Whether any pet-type persons exist in this space'),
    lastActivityAt: z.string().nullable().optional().describe('Last activity timestamp (most recent asset add)'),
    recentAssetIds: z.array(z.string()).optional().describe('Recent asset IDs for collage display (up to 4)'),
    recentAssetThumbhashes: z.array(z.string()).optional().describe('Thumbhashes for recent assets (parallel array)'),
    members: z.array(SharedSpaceMemberResponseSchema).optional().describe('Space members (summary)'),
    linkedLibraries: z.array(SharedSpaceLinkedLibrarySchema).optional(),
    newAssetCount: z.int().optional().describe('Number of new assets since last viewed'),
    lastContributor: LastContributorSchema.nullable().optional().describe('Last contributor since last viewed'),
    lastViewedAt: z.string().nullable().optional().describe('When the current user last viewed this space'),
    memberManagement: SharedSpaceMemberManagementSchema.optional().describe(
      'Member management permissions for the current user',
    ),
  })
  .meta({ id: 'SharedSpaceResponseDto' });

const SharedSpaceMemberTimelineSchema = z
  .object({
    showInTimeline: z.boolean().describe('Show space assets in personal timeline'),
  })
  .meta({ id: 'SharedSpaceMemberTimelineDto' });

const SharedSpaceMemberPreferencesSchema = z
  .object({
    showInTimeline: z.boolean().optional().describe('Show space assets in personal timeline'),
    sharePersonMetadata: z.boolean().optional().describe('Share person names and birth dates with this space'),
    notifyNewAssets: z.boolean().optional().describe('Notify me of new photos in this space'),
    notifyMutedUntil: isoDatetimeToDate
      .nullable()
      .optional()
      .describe('Mute my notifications for this space until this time (null: unmute)'),
  })
  .meta({ id: 'SharedSpaceMemberPreferencesDto' });

const SharedSpaceMemberMetadataContributionSchema = z
  .object({
    // Deliberately z.boolean() and not z.literal(false): nestjs-zod >= 5.5.0 emits `const` for a
    // literal, which is a JSON-Schema 2020-12 keyword that is not valid in OpenAPI 3.0 (the version
    // this spec targets), and openapi-generator rejects it outright, breaking the Dart client build.
    // Nothing is lost — updateMemberMetadataContribution already rejects a `true` payload with a
    // clearer message than a schema violation would produce.
    sharePersonMetadata: z
      .boolean()
      .describe('Disable person metadata contribution for this member; only false is accepted'),
  })
  .meta({ id: 'SharedSpaceMemberMetadataContributionDto' });

const SharedSpaceLibraryLinkSchema = z
  .object({
    libraryId: z.uuidv4().describe('Library ID'),
  })
  .meta({ id: 'SharedSpaceLibraryLinkDto' });

const SharedSpaceAlbumLinkUpdateSchema = z
  .object({
    showInTimeline: z.boolean().describe('Include this album in the space timeline'),
  })
  .meta({ id: 'SharedSpaceAlbumLinkUpdateDto' });

// #1041: the per-member "hide this album from MY timeline" preference — distinct from
// SharedSpaceAlbumLinkUpdateSchema above, which is the shared, editor-only flag governing the
// space's own Photos tab. See specs/2026-08-31-space-hide-from-timeline-design.md §2.
const SharedSpaceAlbumMemberTimelineSchema = z
  .object({
    showInTimeline: z.boolean().describe("Show this album's assets in your own personal timeline"),
  })
  .meta({ id: 'SharedSpaceAlbumMemberTimelineDto' });

// #1041 slice 12: the caller's own preview count, for the confirm dialogs above. Always the
// caller's own number — never a cross-member count, which would be both expensive and meaningless
// since each member's other memberships differ. See specs/2026-08-31-space-hide-from-timeline-design.md §8.1.
const SharedSpaceTimelineHidePreviewSchema = z
  .object({
    hiddenAssetCount: z.number().int().min(0).describe("Photos that would leave the caller's own timeline"),
    // #1041 follow-up: the "another visible path wins" rule (§3) makes hiddenAssetCount arbitrarily
    // small when a photo also reaches the caller by a path they did not hide — a 58,977-photo space
    // reported "removes 3 photos" in real use, which reads as broken. This is the rest of the
    // explanation. BOTH preview endpoints compute it, and the rescuing path differs by endpoint:
    // for the space preview it is another SPACE the caller still shows; for the album preview it is
    // another way into the SAME space (a direct add, or a linked external library — the shape the
    // #1041 reporter hit). Still optional so an older client keeps working.
    retainedAssetCount: z
      .number()
      .int()
      .min(0)
      .optional()
      .describe("Photos in this scope that stay on the caller's timeline via a path they did not hide"),
  })
  .meta({ id: 'SharedSpaceTimelineHidePreviewDto' });
export const SHARED_SPACE_ALBUM_FOLDER_NAME_MAX = 128;

const SharedSpaceAlbumFolderSchema = z
  .object({
    id: z.string().describe('Folder ID'),
    spaceId: z.string().describe('Shared space ID'),
    parentId: z.string().nullable().describe('Parent folder ID, or null when at the space root'),
    name: z.string().describe('Folder name'),
    createdById: z.string().nullable().describe('User who created the folder'),
    createdAt: z.string().meta({ format: 'date-time' }),
    updatedAt: z.string().meta({ format: 'date-time' }),
  })
  .meta({ id: 'SharedSpaceAlbumFolderDto' });

// .trim() documents the constraint in the OpenAPI schema; the service re-validates so that
// the rules are testable at the service layer and enforced for any non-HTTP caller.
const SharedSpaceAlbumFolderCreateSchema = z
  .object({
    name: z.string().trim().min(1).max(SHARED_SPACE_ALBUM_FOLDER_NAME_MAX).describe('Folder name'),
    parentId: z.uuidv4().nullable().optional().describe('Parent folder ID; omit or null for the space root'),
  })
  .meta({ id: 'SharedSpaceAlbumFolderCreateDto' });

const SharedSpaceAlbumFolderUpdateSchema = z
  .object({
    name: z.string().trim().min(1).max(SHARED_SPACE_ALBUM_FOLDER_NAME_MAX).optional().describe('New folder name'),
    parentId: z
      .uuidv4()
      .nullable()
      .optional()
      .describe('New parent folder ID; null moves the folder to the space root'),
  })
  .refine((dto) => dto.name !== undefined || dto.parentId !== undefined, {
    message: 'Provide at least one of name or parentId',
  })
  .meta({ id: 'SharedSpaceAlbumFolderUpdateDto' });

const SharedSpaceAlbumFolderMoveAlbumSchema = z
  .object({
    folderId: z.uuidv4().nullable().describe('Destination folder ID; null moves the album to the space root'),
  })
  .meta({ id: 'SharedSpaceAlbumFolderMoveAlbumDto' });

const SharedSpaceAlbumParamSchema = z.object({
  id: z.uuidv4(),
  albumId: z.uuidv4(),
});

// A QUERY param, not a body. A NestJS `@Body() dto` emits `required: true` in the OpenAPI
// document even when every field is optional, which would change the generated Dart
// `linkAlbum` signature and break mobile's existing no-argument call.
const SharedSpaceAlbumLinkQuerySchema = z.object({
  folderId: z.uuidv4().optional().describe('Place the newly linked album in this folder'),
});

// security-9: every path param is a uuidv4, so a non-UUID segment becomes a 400 rather than a
// raw Postgres 22P02 -> 500.
const SharedSpaceAlbumFolderParamSchema = z.object({
  id: z.uuidv4(),
  folderId: z.uuidv4(),
});

// security-9: every one of these path params is a uuidv4 id in Immich (space.id, user.id,
// shared_space_person.id, asset_face.id for faceId, library.id) — validating them here turns a
// non-UUID path segment into a 400 instead of a raw Postgres 22P02 -> 500.
const SharedSpaceMemberParamSchema = z.object({
  id: z.uuidv4(),
  userId: z.uuidv4(),
});

const SharedSpacePersonParamSchema = z.object({
  id: z.uuidv4(),
  personId: z.uuidv4(),
});

const SharedSpacePersonFaceParamSchema = z.object({
  id: z.uuidv4(),
  personId: z.uuidv4(),
  faceId: z.uuidv4(),
});

const SharedSpaceLibraryParamSchema = z.object({
  id: z.uuidv4(),
  libraryId: z.uuidv4(),
});

const SharedSpaceLinkedAlbumSchema = AlbumResponseSchema.omit({ albumUsers: true })
  .extend({
    ownerId: z.string().describe('User ID of the album owner (non-PII UUID, for group-by-owner)'),
    showInTimeline: z.boolean().describe('Include this album in the space timeline'),
    addedById: z.string().nullable().describe('User who linked the album into the space'),
    linkedAt: z.string().meta({ format: 'date-time' }).describe('Link creation timestamp'),
    hiddenFromMyTimeline: z
      .boolean()
      .describe('Whether the caller has hidden this album from their own timeline (§2 personal switch)'),
    folderId: z.string().nullable().describe('Folder this album sits in within the space, or null for the root'),
  })
  .meta({ id: 'SharedSpaceLinkedAlbumDto' });

export const MAX_SPACE_ASSETS_PER_REQUEST = 50_000;

const SharedSpaceAssetAddSchema = z
  .object({
    assetIds: z.array(z.uuidv4()).max(MAX_SPACE_ASSETS_PER_REQUEST).describe('Asset IDs'),
  })
  .meta({ id: 'SharedSpaceAssetAddDto' });

const SharedSpaceAssetRemoveSchema = z
  .object({
    assetIds: z.array(z.uuidv4()).max(MAX_SPACE_ASSETS_PER_REQUEST).describe('Asset IDs'),
  })
  .meta({ id: 'SharedSpaceAssetRemoveDto' });

// A linked album that projects a given asset into the space. Used to explain to the client why an
// asset can't be removed from the space directly (it's present via a linked album — remove it there).
const SharedSpaceAssetLinkedAlbumSchema = z
  .object({
    albumId: z.string().describe('Album ID'),
    albumName: z.string().describe('Album name'),
  })
  .meta({ id: 'SharedSpaceAssetLinkedAlbumDto' });

const SharedSpaceActivityQuerySchema = z
  .object({
    limit: z.coerce.number().int().min(1).max(100).optional().describe('Number of items to return'),
    offset: z.coerce.number().int().min(0).optional().describe('Number of items to skip'),
  })
  .meta({ id: 'SharedSpaceActivityQueryDto' });

const SharedSpaceActivityResponseSchema = z
  .object({
    id: z.string().describe('Activity ID'),
    type: z.string().describe('Activity type'),
    data: z.record(z.string(), z.unknown()).describe('Event-specific data'),
    createdAt: z.string().describe('When the event occurred'),
    userId: z.string().nullable().optional().describe('User ID who performed the action'),
    userName: z.string().nullable().optional().describe('User name'),
    userEmail: z.string().nullable().optional().describe('User email'),
    userProfileImagePath: z.string().nullable().optional().describe('User profile image path'),
    userAvatarColor: z.string().nullable().optional().describe('User avatar color'),
  })
  .meta({ id: 'SharedSpaceActivityResponseDto' });

export class SharedSpaceCreateDto extends createZodDto(SharedSpaceCreateSchema) {}
export class SharedSpaceUpdateDto extends createZodDto(SharedSpaceUpdateSchema) {}
export class SharedSpaceMemberCreateDto extends createZodDto(SharedSpaceMemberCreateSchema) {}
export class SharedSpaceMemberUpdateDto extends createZodDto(SharedSpaceMemberUpdateSchema) {}
export class SharedSpaceMemberResponseDto extends createZodDto(SharedSpaceMemberResponseSchema) {}
export class SharedSpaceLinkedLibraryDto extends createZodDto(SharedSpaceLinkedLibrarySchema) {}
export class SharedSpaceMemberManagementDto extends createZodDto(SharedSpaceMemberManagementSchema) {}
export class SharedSpaceResponseDto extends createZodDto(SharedSpaceResponseSchema) {}
export class SharedSpaceMemberTimelineDto extends createZodDto(SharedSpaceMemberTimelineSchema) {}
export class SharedSpaceMemberPreferencesDto extends createZodDto(SharedSpaceMemberPreferencesSchema) {}
export class SharedSpaceMemberMetadataContributionDto extends createZodDto(
  SharedSpaceMemberMetadataContributionSchema,
) {}
export class SharedSpaceLibraryLinkDto extends createZodDto(SharedSpaceLibraryLinkSchema) {}
export class SharedSpaceAlbumLinkUpdateDto extends createZodDto(SharedSpaceAlbumLinkUpdateSchema) {}
export class SharedSpaceAlbumMemberTimelineDto extends createZodDto(SharedSpaceAlbumMemberTimelineSchema) {}
export class SharedSpaceTimelineHidePreviewDto extends createZodDto(SharedSpaceTimelineHidePreviewSchema) {}
export class SharedSpaceAlbumFolderDto extends createZodDto(SharedSpaceAlbumFolderSchema) {}
export class SharedSpaceAlbumFolderCreateDto extends createZodDto(SharedSpaceAlbumFolderCreateSchema) {}
export class SharedSpaceAlbumFolderUpdateDto extends createZodDto(SharedSpaceAlbumFolderUpdateSchema) {}
export class SharedSpaceAlbumFolderMoveAlbumDto extends createZodDto(SharedSpaceAlbumFolderMoveAlbumSchema) {}
export class SharedSpaceAlbumParamDto extends createZodDto(SharedSpaceAlbumParamSchema) {}
export class SharedSpaceAlbumLinkQueryDto extends createZodDto(SharedSpaceAlbumLinkQuerySchema) {}
export class SharedSpaceAlbumFolderParamDto extends createZodDto(SharedSpaceAlbumFolderParamSchema) {}
export class SharedSpaceMemberParamDto extends createZodDto(SharedSpaceMemberParamSchema) {}
export class SharedSpacePersonParamDto extends createZodDto(SharedSpacePersonParamSchema) {}
export class SharedSpacePersonFaceParamDto extends createZodDto(SharedSpacePersonFaceParamSchema) {}
export class SharedSpaceLibraryParamDto extends createZodDto(SharedSpaceLibraryParamSchema) {}
export class SharedSpaceLinkedAlbumDto extends createZodDto(SharedSpaceLinkedAlbumSchema) {}
export class SharedSpaceAssetAddDto extends createZodDto(SharedSpaceAssetAddSchema) {}
export class SharedSpaceAssetRemoveDto extends createZodDto(SharedSpaceAssetRemoveSchema) {}
export class SharedSpaceAssetLinkedAlbumDto extends createZodDto(SharedSpaceAssetLinkedAlbumSchema) {}
export class SharedSpaceActivityQueryDto extends createZodDto(SharedSpaceActivityQuerySchema) {}
export class SharedSpaceActivityResponseDto extends createZodDto(SharedSpaceActivityResponseSchema) {}
