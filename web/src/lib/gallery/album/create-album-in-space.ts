import { createAlbum } from '#lib/gallery/album/album-add.ts';
import { deleteAlbumMutation } from '#lib/queries/album.query.ts';
import { executeMutation } from '#lib/queries/client.ts';
import { handleError } from '#lib/utils/handle-error.ts';
import { getFormatter } from '#lib/utils/i18n.ts';
import { linkAlbum, type AlbumResponseDto } from '@immich/sdk';

/**
Create an album and link it to a space the caller can write to. If the link fails the new, still empty album is
deleted again, so a retry does not pile up copies. Resolves undefined after showing the error.
*/
export const createAlbumInSpace = async (spaceId: string, albumName: string): Promise<AlbumResponseDto | undefined> => {
  const album = await createAlbum(albumName);
  if (!album) {
    return;
  }
  try {
    await linkAlbum({ id: spaceId, albumId: album.id });
    return album;
  } catch (error) {
    const $t = await getFormatter();
    handleError(error, $t('spaces_linked_albums_error_link'));
    await executeMutation(deleteAlbumMutation, [{ id: album.id }]);
  }
};
