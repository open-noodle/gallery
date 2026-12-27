import { createZodDto } from '@immich/nestjs-standard-schema/zod';
import z from 'zod';
import { stringToBool } from 'src/validation.js';

// AI stars (specs/2026-12-27-ai-stars-design.md). Leaf module: the time bucket, search, map and asset response DTOs all
// import it.
const description = 'Filter by AI star: true for the photos a model picked, false for the others';

export const isAiStarredQuery = stringToBool.optional().describe(description);

export const isAiStarredBody = z.boolean().optional().describe(description);

export const hasAiStarsResponse = z
  .boolean()
  .optional()
  .describe('Whether any filtered asset has an AI star, ignoring isAiStarred');

/** AssetResponseSchema */
export const AiStarAssetResponseExtension = {
  isAiStarred: z
    .boolean()
    .optional()
    .describe(
      'Whether a model picked this asset (AI star). Not a favorite: the same for everyone who may see the asset. Present only on single-asset reads and search results, never for a shared link',
    ),
};

/** TimeBucketAssetResponseDto */
export const AiStarTimeBucketExtension = {
  isAiStarred: z.array(z.boolean()).optional().describe('Array indicating whether each asset has an AI star'),
};

/** SyncAssetV1, SyncAssetV2. An app that does not know the field ignores it. */
export const AiStarSyncExtension = {
  isAiStarred: z.boolean().optional().describe('Whether the asset has an AI star. Absent on older servers.'),
};

export class AssetAiStarUpdateDto extends createZodDto(
  z
    .object({
      ids: z.array(z.uuidv4()).describe('Asset IDs to update'),
      isAiStarred: z.boolean().describe('True sets the AI star, false clears it'),
    })
    .meta({ id: 'AssetAiStarUpdateDto' }),
) {}
