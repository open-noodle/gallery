import { createZodDto } from '@immich/nestjs-standard-schema/zod';
import z from 'zod';

// Fork tag fields, merged into src/dtos/tag.dto.ts with one spread per schema
// (specs/2026-11-27-bulk-tag-feedback-design.md, "API").

/** TagResponseSchema */
export const GalleryTagResponseExtension = {
  ownerId: z
    .uuidv4()
    .optional()
    .describe(
      'ID of the user who owns the tag. Set by GET /tags, which also lists tags on assets shared with the caller through a space, so two tags can share a name (#915). Absent on other endpoints and on older servers.',
    ),
};

/** TagBulkAssetsResponseSchema */
export const GalleryTagBulkAssetsResponseExtension = {
  taggedAssetIds: z
    .array(z.uuidv4())
    .optional()
    .describe(
      'Requested assets the caller may tag that carry every permitted requested tag after the call, whether the link is new or already existed. Empty when no requested tag is permitted. Absent on older servers.',
    ),
  skippedAssetIds: z
    .array(z.uuidv4())
    .optional()
    .describe('Requested assets the caller may not tag; nothing was written for them. Absent on older servers.'),
  skippedTagIds: z
    .array(z.uuidv4())
    .optional()
    .describe('Requested tag IDs the caller may not use; nothing was written for them. Absent on older servers.'),
};

export class TagOverviewResponseDto extends createZodDto(
  z
    .object({
      value: z.string().describe('Tag value (full path)'),
      tagIds: z
        .array(z.uuidv4())
        .describe(
          "Tags with this path, the caller's own first. More than one when somebody in a shared space uses the same path.",
        ),
      assetCount: z.int().describe('Photos and videos with this tag or one below it'),
      coverAssetId: z.uuidv4().optional().describe('The newest of them'),
    })
    .meta({ id: 'TagOverviewResponseDto' }),
) {}
