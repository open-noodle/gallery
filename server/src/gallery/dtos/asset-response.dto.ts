import z from 'zod';
import { UserResponseSchema } from 'src/dtos/user.dto.js';
import { SpatialSceneAssetResponseExtension } from 'src/gallery/dtos/spatial-scene.dto.js';

// Fork asset response fields, merged into AssetResponseSchema in src/dtos/asset-response.dto.ts with one spread.

/** AssetResponseSchema */
export const GalleryAssetResponseExtension = {
  resolvedSpaceId: z.string().optional().describe('Resolved space ID (when server auto-detects space context)'),
  canEdit: z
    .boolean()
    .optional()
    .describe(
      'Whether the caller may edit this asset (owner, or Owner/Editor of a space whose member owns it). Present only on single-asset reads; absent from list responses, where resolving it per asset would be an N+1 access check.',
    ),
  addedBy: UserResponseSchema.optional().describe(
    'The account that added this asset. Present only on single-asset reads by an account that works in its library, and only when more than one does',
  ),
  ...SpatialSceneAssetResponseExtension,
};
