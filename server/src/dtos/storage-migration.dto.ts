import { createZodDto } from '@immich/nestjs-standard-schema/zod';
import z from 'zod';
import { stringToBool } from 'src/validation.js';

const StorageMigrationDirectionSchema = z.enum(['toS3', 'toDisk']).meta({ id: 'StorageMigrationDirection' });

const StorageMigrationFileTypesSchema = z
  .object({
    originals: z.boolean().default(true).describe('Include original files'),
    thumbnails: z.boolean().default(true).describe('Include thumbnail files'),
    previews: z.boolean().default(true).describe('Include preview files'),
    fullsize: z.boolean().default(true).describe('Include full-size files'),
    encodedVideos: z.boolean().default(true).describe('Include encoded video files'),
    sidecars: z.boolean().default(true).describe('Include sidecar files'),
    personThumbnails: z.boolean().default(true).describe('Include person thumbnail files'),
    profileImages: z.boolean().default(true).describe('Include profile image files'),
  })
  .meta({ id: 'StorageMigrationFileTypesDto' });

const StorageMigrationStartSchema = z
  .object({
    direction: StorageMigrationDirectionSchema.describe('Migration direction'),
    deleteSource: z.boolean().default(false).describe('Delete source files after migration'),
    fileTypes: StorageMigrationFileTypesSchema.describe('File types to migrate'),
    concurrency: z.int().min(1).max(20).default(5).describe('Concurrency level'),
    includeExternalLibraries: z
      .boolean()
      .default(false)
      .describe('Also move the originals and sidecars of external libraries to S3'),
  })
  .meta({ id: 'StorageMigrationStartDto' });

const StorageMigrationEstimateQuerySchema = z
  .object({
    direction: StorageMigrationDirectionSchema.describe('Migration direction'),
    includeExternalLibraries: stringToBool
      .optional()
      .describe('Count the originals and sidecars of external libraries for a migration to S3'),
  })
  .meta({ id: 'StorageMigrationEstimateQueryDto' });

const StorageMigrationBatchParamSchema = z
  .object({
    batchId: z.uuidv4().describe('Batch ID'),
  })
  .meta({ id: 'StorageMigrationBatchParamDto' });

const StorageMigrationFileCountsSchema = z
  .object({
    originals: z.int().describe('Number of original files'),
    thumbnails: z.int().describe('Number of thumbnail files'),
    previews: z.int().describe('Number of preview files and of the depth maps that move with them'),
    fullsize: z.int().describe('Number of full-size files'),
    sidecars: z.int().describe('Number of sidecar files'),
    encodedVideos: z.int().describe('Number of encoded video files and of the Data Saver copies that move with them'),
    personThumbnails: z.int().describe('Number of person thumbnail files and of the video frames that move with them'),
    profileImages: z.int().describe('Number of profile image files'),
    total: z.int().describe('Number of files of all types'),
  })
  .meta({ id: 'StorageMigrationFileCountsDto' });

const StorageMigrationEstimateResponseSchema = z
  .object({
    direction: StorageMigrationDirectionSchema.describe('Migration direction'),
    fileCounts: StorageMigrationFileCountsSchema.describe('Files that can be moved in this direction'),
    estimatedSizeBytes: z.int().describe('Size of the originals in bytes, the other file types are not measured'),
  })
  .meta({ id: 'StorageMigrationEstimateResponseDto' });

const StorageMigrationStartResponseSchema = z
  .object({
    batchId: z.uuidv4().describe('Batch ID, which a rollback asks for'),
  })
  .meta({ id: 'StorageMigrationStartResponseDto' });

const StorageMigrationStatusResponseSchema = z
  .object({
    isActive: z.boolean().describe('Whether a migration is in progress'),
    active: z.int().describe('Number of active jobs'),
    completed: z.int().describe('Number of completed jobs'),
    failed: z.int().describe('Number of failed jobs'),
    delayed: z.int().describe('Number of delayed jobs'),
    waiting: z.int().describe('Number of waiting jobs'),
  })
  .meta({ id: 'StorageMigrationStatusResponseDto' });

const StorageMigrationRollbackResponseSchema = z
  .object({
    rolledBack: z.int().describe('Number of files that are used from their old location again'),
    failed: z.int().describe('Number of files that were left as they are'),
    total: z.int().describe('Number of files the batch moved, 0 for an unknown batch ID'),
  })
  .meta({ id: 'StorageMigrationRollbackResponseDto' });

export class StorageMigrationFileTypesDto extends createZodDto(StorageMigrationFileTypesSchema) {}
export class StorageMigrationStartDto extends createZodDto(StorageMigrationStartSchema) {}
export class StorageMigrationEstimateQueryDto extends createZodDto(StorageMigrationEstimateQuerySchema) {}
export class StorageMigrationBatchParamDto extends createZodDto(StorageMigrationBatchParamSchema) {}
export class StorageMigrationEstimateResponseDto extends createZodDto(StorageMigrationEstimateResponseSchema) {}
export class StorageMigrationStartResponseDto extends createZodDto(StorageMigrationStartResponseSchema) {}
export class StorageMigrationStatusResponseDto extends createZodDto(StorageMigrationStatusResponseSchema) {}
export class StorageMigrationRollbackResponseDto extends createZodDto(StorageMigrationRollbackResponseSchema) {}
