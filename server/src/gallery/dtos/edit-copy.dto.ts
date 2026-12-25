import { createZodDto } from '@immich/nestjs-standard-schema/zod';
import z from 'zod';
import { AssetEditsCreateDto } from 'src/dtos/editing.dto.js';
import { AssetImageAdjustDto } from 'src/gallery/dtos/image-adjust.dto.js';
import { AssetMarkupDto } from 'src/gallery/dtos/markup.dto.js';

const AssetEditCopySchema = z
  .object({
    edits: AssetEditsCreateDto.schema.shape.edits
      .optional()
      .describe('List of edit actions to apply (crop, rotate, or mirror); none when left out'),
    adjust: AssetImageAdjustDto.schema
      .optional()
      .describe('The colour, straighten and portrait values to apply; none when left out'),
    markup: AssetMarkupDto.schema.optional().describe('What to draw on the copy; nothing when left out'),
  })
  .meta({ id: 'AssetEditCopyDto' });

const AssetEditCopyResponseSchema = z
  .object({
    id: z.uuidv4().describe('Asset ID of the copy'),
    stackId: z.uuidv4().nullable().describe('The stack that holds the original and the copy, if there is one'),
  })
  .meta({ id: 'AssetEditCopyResponseDto' });

export class AssetEditCopyDto extends createZodDto(AssetEditCopySchema) {}
export class AssetEditCopyResponseDto extends createZodDto(AssetEditCopyResponseSchema) {}

// Spread into GalleryServerFeaturesExtension (src/gallery/dtos/server.dto.ts). The web always comes with its own server;
// the apps do not, and ask this before they offer the copy.
export const EditCopyServerFeatures = {
  editCopy: z
    .boolean()
    .optional()
    .describe(
      'Whether POST /assets/{id}/edits/copy exists, which saves edits as a new photo. Absent on older servers.',
    ),
};
