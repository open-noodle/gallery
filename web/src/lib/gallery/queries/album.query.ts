import { executeOrThrow } from '#lib/gallery/queries/execute-or-throw.ts';
import { addAssetsToAlbumsMutation, createAlbumMutation, getAllAlbumsQuery } from '#lib/queries/album.query.ts';
import { queryClient } from '#lib/queries/client.ts';
import { BulkIdErrorReason, type AlbumResponseDto } from '@immich/sdk';

/** The user's own albums by name, read fresh. Of several with one name, the oldest. */
export async function getOwnAlbumsByName(): Promise<Map<string, AlbumResponseDto>> {
  const albums = await queryClient.query({ ...getAllAlbumsQuery({ isOwned: true }), staleTime: 0 });
  const newestFirst = [...albums].sort((a, b) => b.createdAt.localeCompare(a.createdAt));
  return new Map(newestFirst.map((album) => [album.albumName, album]));
}

export const createTakeoutAlbum = (albumName: string, assetIds: string[]) =>
  executeOrThrow(createAlbumMutation, [{ createAlbumDto: { albumName, assetIds } }]);

/** Resolves how many photos the server refused. One that is already in the album is not a refusal. */
export async function addToTakeoutAlbum(albumId: string, assetIds: string[]): Promise<number> {
  const results = await executeOrThrow(() => addAssetsToAlbumsMutation({ notify: false }), {
    albumIds: [albumId],
    assetIds,
  });
  return Array.isArray(results)
    ? results.filter(({ success, error }) => !success && error !== BulkIdErrorReason.Duplicate).length
    : 0;
}
