import { createZodDto } from 'nestjs-zod';
import z from 'zod';
import { AssetMetadataUpsertItemSchema } from 'src/dtos/asset.dto.js';
import { AssetVisibilitySchema } from 'src/enum.js';
import { JsonParsed, isoDatetimeToDate, stringToBool } from 'src/validation.js';

// POST /assets/raw (specs/2026-12-01-native-ios-app-design.md 4.5 and slice 9c). The iOS upload extension hands the system a
// request whose body is the bare file, so the fields of upstream's form (AssetMediaCreateDto) come as query parameters.
// The same fields with the same validation, except that `filename` is required: there is no file part to name it.
const AssetRawUploadSchema = z
  .object({
    fileCreatedAt: isoDatetimeToDate.describe('File creation date'),
    fileModifiedAt: isoDatetimeToDate.describe('File modification date'),
    duration: z.coerce.number().int().min(0).optional().describe('Duration in milliseconds (for videos)'),
    filename: z.string().min(1).describe('Filename, whose extension decides the file type'),
    isFavorite: stringToBool.optional().describe('Mark as favorite'),
    visibility: AssetVisibilitySchema.optional(),
    livePhotoVideoId: z.uuidv4().optional().describe('Live photo video ID'),
    // Sent as the text of a JSON array, as in the form.
    metadata: JsonParsed.pipe(z.array(AssetMetadataUpsertItemSchema))
      .optional()
      .describe('Asset metadata items, as a JSON array'),
  })
  .meta({ id: 'AssetRawUploadDto' });

export class AssetRawUploadDto extends createZodDto(AssetRawUploadSchema) {}

// The answer is also in headers: the system's upload extension can read nothing else of it.
export enum RawUploadHeader {
  AssetId = 'x-gallery-asset-id',
  Status = 'x-gallery-asset-status',
  Checksum = 'x-gallery-checksum',
  Error = 'x-gallery-upload-error',
}

// Spread into GalleryServerFeaturesExtension (src/gallery/dtos/server.dto.ts). Optional: absent on servers that predate
// it, which a client reads as "use the form upload".
export const RawUploadServerFeatures = {
  rawUpload: z
    .boolean()
    .optional()
    .describe(
      'Whether POST /assets/raw exists, which takes the bare file as the request body. Absent on older servers.',
    ),
};
