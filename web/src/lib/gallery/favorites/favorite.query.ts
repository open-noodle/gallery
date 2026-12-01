import { eventManager } from '#lib/managers/event-manager.svelte.ts';
import { asMutation } from '#lib/queries/client.ts';
import { updateAssetFavorites } from '@immich/sdk';
import type { MutationMeta } from '@tanstack/svelte-query';

/** Per-user favorites (#763), in place of upstream's `updateAssetsMutation` with `isFavorite`. */
export const updateAssetFavoritesMutation = (meta?: MutationMeta) =>
  asMutation(updateAssetFavorites, {
    onSuccess: (_, [{ assetFavoriteUpdateDto }]) => eventManager.emit('AssetsUpdate', assetFavoriteUpdateDto),
    meta,
  });
