import z from 'zod';

// Fork S3 storage variables, merged into EnvSchema in src/dtos/env.dto.ts with one spread.

/** EnvSchema */
export const GalleryStorageEnvExtension = {
  IMMICH_STORAGE_BACKEND: z.enum(['disk', 's3']).optional(),
  IMMICH_S3_BUCKET: z.string().optional(),
  IMMICH_S3_REGION: z.string().optional(),
  IMMICH_S3_ENDPOINT: z.string().optional(),
  IMMICH_S3_ACCESS_KEY_ID: z.string().optional(),
  IMMICH_S3_SECRET_ACCESS_KEY: z.string().optional(),
  IMMICH_S3_PRESIGNED_URL_EXPIRY: z.coerce.number().int().optional(),
  IMMICH_S3_SERVE_MODE: z.enum(['redirect', 'proxy']).optional(),
  // Supporter programme (specs/2026-12-21-supporter-program-design.md, "Rollout"), read by src/gallery/utils/supporter-env.ts
  GALLERY_SUPPORTER_ENABLED: z.enum(['true', 'false']).optional(),
  GALLERY_SUPPORTER_URL: z.url().optional(),
  GALLERY_SUPPORTER_TEST_PUBLIC_KEYS: z.string().optional(),
};
