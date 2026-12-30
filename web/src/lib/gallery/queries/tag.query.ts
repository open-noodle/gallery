import { asMutation, queryClient } from '#lib/queries/client.ts';
import { QueryKeys } from '#lib/queries/query-keys.ts';
import { bulkTagAlbums, bulkUntagAlbums, getTagAlbums } from '@immich/sdk';
import { queryOptions } from '@tanstack/svelte-query';

/** Which albums each of the user's own tags is on. Under `/tags`, so whatever refreshes the tags refreshes it. */
export const getTagAlbumsQuery = () =>
  queryOptions({
    queryKey: [...QueryKeys.tags(), 'albums'],
    queryFn: ({ signal }) => getTagAlbums({ signal }),
  });

type AlbumTagChange = { albumIds: string[]; tagIds: string[]; untagIds: string[] };

const updateAlbumTags = async ({ albumIds, tagIds, untagIds }: AlbumTagChange) => {
  if (tagIds.length > 0) {
    await bulkTagAlbums({ tagBulkAlbumsDto: { albumIds, tagIds } });
  }
  if (untagIds.length > 0) {
    await bulkUntagAlbums({ tagBulkAlbumsDto: { albumIds, tagIds: untagIds } });
  }
};

export const updateAlbumTagsMutation = () =>
  asMutation(updateAlbumTags, {
    onSettled: () => queryClient.invalidateQueries({ queryKey: QueryKeys.tags() }),
  });
