import z from 'zod';

// Who added an asset (specs/2026-12-27-library-logins-design.md). Leaf module: the upload, time bucket, search and map
// DTOs all spread these.

/** Timeline, search, suggestion and map requests. */
export const AddedByFilterExtension = {
  addedById: z
    .uuidv4()
    .optional()
    .describe('Filter by the account that added the asset, within the library the caller works in'),
};

/** AssetMediaCreateSchema */
export const GalleryAssetMediaCreateExtension = {
  addedById: z
    .uuidv4()
    .optional()
    .describe('Record another account that works in the same library as the one that added the asset'),
};
