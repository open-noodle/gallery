import z from 'zod';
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
  removableTagIds: z
    .array(z.string())
    .optional()
    .describe(
      'IDs of the tags on this asset that the caller owns and so may remove from it. Present only on single-asset reads outside shared links; absent from list responses.',
    ),
  ...SpatialSceneAssetResponseExtension,
};
