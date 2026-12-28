import { createZodDto } from '@immich/nestjs-standard-schema/zod';
import z from 'zod';

export class FolderAssetIdsDto extends createZodDto(
  z.object({
    path: z.string().min(1).describe('Folder path, as listed by the folder view'),
  }),
) {}

export class FolderAssetIdResponseDto extends createZodDto(
  z
    .object({
      id: z.uuidv4().describe('Asset ID'),
      ownerId: z.uuidv4().describe('Owner user ID'),
    })
    .meta({ id: 'FolderAssetIdResponseDto' }),
) {}
