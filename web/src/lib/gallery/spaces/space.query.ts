import { eventManager } from '#lib/managers/event-manager.svelte.ts';
import { asMutation, queryClient } from '#lib/queries/client.ts';
import { QueryKeys } from '#lib/queries/query-keys.ts';
import { handleError } from '#lib/utils/handle-error.ts';
import { getFormatter } from '#lib/utils/i18n.ts';
import { getAllSpaces, getSharedSpaceAlbums, getSpaceMapMarkers, trashAssets } from '@immich/sdk';
import { queryOptions } from '@tanstack/svelte-query';

/**
The viewer's spaces list, shared by the sidebar's recent spaces and the People pages (which read the
viewer's role from `members`). Replaces the fork's `userInteraction.recentSpaces` store, the same move
upstream made for its recent albums (album.query.ts). While a refetch runs, the last list stays up.
*/
export const spacesQueryKey = ['shared-spaces'];

export const trashSpaceAssetsMutation = () =>
  asMutation(trashAssets, {
    onSuccess: (_, [{ sharedSpaceAssetTrashDto }]) =>
      eventManager.emit('AssetsDelete', sharedSpaceAssetTrashDto.assetIds),
    meta: { error: { toast: 'errors.unable_to_delete_assets' } },
  });

export const getAllSpacesQuery = () =>
  queryOptions({
    queryKey: spacesQueryKey,
    queryFn: async ({ signal }) => {
      try {
        return await getAllSpaces({ signal });
      } catch (error) {
        // Left unknown (space-person edits stay offered, see isSpaceEditor); the next read retries.
        const $t = await getFormatter();
        handleError(error, $t('failed_to_load_spaces'));
        throw error;
      }
    },
  });

/** A space's linked albums for the sidebar drill-down, newest link first. */
export const getSpaceAlbumsQuery = (spaceId: string) =>
  queryOptions({
    queryKey: [...spacesQueryKey, spaceId, 'albums'],
    queryFn: ({ signal }) => getSharedSpaceAlbums({ id: spaceId }, { signal }),
    select: (albums) => [...albums].sort((a, b) => b.linkedAt.localeCompare(a.linkedAt)),
  });

/** A space's map, under upstream's marker key: its cancellation covers it, and its marker events refetch it. */
export const getSpaceMapMarkersQuery = (spaceId: string) =>
  queryOptions({
    queryKey: [...QueryKeys.mapMarkers(), 'space', spaceId],
    queryFn: ({ signal }) => getSpaceMapMarkers({ id: spaceId }, { signal }),
    staleTime: 0,
  });

export const invalidateSpaces = () => queryClient.invalidateQueries({ queryKey: spacesQueryKey, exact: true });

const onSpaceAlbumsChange = (spaceId: string) =>
  Promise.all([invalidateSpaces(), queryClient.invalidateQueries({ queryKey: getSpaceAlbumsQuery(spaceId).queryKey })]);

// Asset and album-link changes move a space's activity and album counts. The query client already
// drops every cached query on logout.
eventManager.on({
  SpaceAddAssets: () => void invalidateSpaces(),
  SpaceRemoveAssets: () => void invalidateSpaces(),
  // A new colour or name, for the space badges and the sidebar.
  SpaceUpdate: () => void invalidateSpaces(),
  SpaceLinkAlbum: ({ spaceId }) => void onSpaceAlbumsChange(spaceId),
  SpaceUnlinkAlbum: ({ spaceId }) => void onSpaceAlbumsChange(spaceId),
});
