import { canRemoveThroughSpace, editsSpaceAlbums, withAlbumSpaceAccess } from '#lib/gallery/album/album-removal.ts';
import { getAllSpacesQuery, getSpaceAlbumsQuery } from '#lib/gallery/spaces/space.query.ts';
import { assetMultiSelectManager } from '#lib/managers/asset-multi-select-manager.svelte.ts';
import { assetViewerManager } from '#lib/managers/asset-viewer-manager.svelte.ts';
import { authManager } from '#lib/managers/auth-manager.svelte.ts';
import { queryClient } from '#lib/queries/client.ts';
import { isAlbumEditor } from '#lib/utils/album-utils.ts';
import type { AlbumResponseDto, SharedSpaceLinkedAlbumDto } from '@immich/sdk';
import { createQueries, createQuery } from '@tanstack/svelte-query';

export const createAlbumWithSpaceAccess = (getAlbum: () => AlbumResponseDto): (() => AlbumResponseDto) => {
  const userId = $derived(authManager.authenticated && !authManager.isSharedLink ? authManager.user.id : undefined);
  const needsSpace = $derived.by(() => {
    if (!userId || isAlbumEditor(getAlbum(), userId)) {
      return false;
    }
    if (assetViewerManager.isViewing) {
      return canRemoveThroughSpace(getAlbum(), userId, assetViewerManager.asset?.ownerId === userId);
    }
    return (
      assetMultiSelectManager.selectionActive &&
      canRemoveThroughSpace(getAlbum(), userId, assetMultiSelectManager.isAllUserOwned)
    );
  });
  const spaces = createQuery(
    () => ({ ...getAllSpacesQuery(), enabled: needsSpace, staleTime: 0 }),
    () => queryClient,
  );
  const editable = $derived(
    needsSpace && userId && spaces.isSuccess && spaces.fetchStatus === 'idle'
      ? spaces.data.filter((space) => space.albumCount !== 0 && editsSpaceAlbums(space, userId))
      : [],
  );
  const links = createQueries(
    () => ({
      queries: editable.map(({ id }) => ({
        ...getSpaceAlbumsQuery(id),
        staleTime: 0,
        select: (albums: SharedSpaceLinkedAlbumDto[]) => ({ id, albums }),
      })),
    }),
    () => queryClient,
  );

  return () => {
    const album = getAlbum();
    if (!userId || editable.length === 0) {
      return album;
    }
    const confirmed: Record<string, SharedSpaceLinkedAlbumDto[]> = {};
    for (const link of links) {
      if (link.isSuccess && link.fetchStatus === 'idle') {
        confirmed[link.data.id] = link.data.albums;
      }
    }
    return withAlbumSpaceAccess(album, userId, editable, (id) => confirmed[id]);
  };
};
