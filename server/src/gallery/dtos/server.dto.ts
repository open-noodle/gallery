import { createZodDto } from '@immich/nestjs-standard-schema/zod';
import z from 'zod';
import { DataSaverVideoServerFeatures } from 'src/gallery/dtos/data-saver-video.dto.js';
import { RawUploadServerFeatures } from 'src/gallery/dtos/raw-upload.dto.js';
import { SpatialSceneServerFeatures } from 'src/gallery/dtos/spatial-scene.dto.js';

// Fork server config and feature fields and the fork-only ML health response, merged into src/dtos/server.dto.ts with
// one spread per schema and one re-export.

/** ServerConfigSchema */
export const GalleryServerConfigExtension = {
  availableMemoryTypes: z.array(z.string()).describe('Globally-available memory type keys'),
};

/** ServerFeaturesSchema */
export const GalleryServerFeaturesExtension = {
  smartSearchHasCutoff: z.boolean().describe('Whether smart search has an active relevance cutoff (clip.maxDistance)'),
  peopleStatistics: z.boolean().describe('Whether the people face statistics UI is enabled'),
  // Deliberately plain strings, not the SyncRequestType enum: a client must be able to
  // parse a newer server's list without choking on values its own enum doesn't know yet.
  syncRequestTypes: z
    .array(z.string())
    .optional()
    .describe(
      'Sync stream request types this server accepts. Absent on servers that predate capability signalling; clients fall back to version-based gating.',
    ),
  localTakenRange: z
    .boolean()
    .optional()
    .describe(
      'Whether takenAfter/takenBefore filters compare the local (wall-clock) taken time with an exclusive end. Absent on older servers, which compare the UTC instant with an inclusive end.',
    ),
  // the admin UI hides config that only applies on the S3 storage backend (database backups to S3),
  // and the client has no other signal for which backend the server is running on.
  s3Storage: z.boolean().describe('Whether the server is running on the S3 storage backend'),
  searchOptions: z.boolean().optional().describe('Whether POST /search/options exists. Absent on older servers.'),
  searchFavoritesAcrossSpaces: z
    .boolean()
    .optional()
    .describe(
      'Whether a favourites browse (isFavorite=true) may combine withSharedSpaces/withPartners with an unset visibility: own favourites incl. archived, plus partners and member spaces in timeline visibility. Absent on older servers.',
    ),
  galleryNotifications: z
    .boolean()
    .optional()
    .describe(
      'Whether the mobile notification endpoints under /gallery/notifications exist and the server writes Gallery notifications. Absent on older servers, which a client reads as no server notifications.',
    ),
  ...SpatialSceneServerFeatures,
  ...DataSaverVideoServerFeatures,
  ...RawUploadServerFeatures,
};

const ServerMlHealthResponseSchema = z
  .object({
    smartSearchHealthy: z
      .boolean()
      .describe('Whether the ML server is currently reachable and healthy for smart search'),
  })
  .meta({ id: 'ServerMlHealthResponseDto' });

export class ServerMlHealthResponseDto extends createZodDto(ServerMlHealthResponseSchema) {}
