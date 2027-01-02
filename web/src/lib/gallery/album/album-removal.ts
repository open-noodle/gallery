import { authManager } from '#lib/managers/auth-manager.svelte.ts';
import { isAlbumEditor } from '#lib/utils/album-utils.ts';
import {
  SharedSpaceRole,
  type AlbumResponseDto,
  type SharedSpaceLinkedAlbumDto,
  type SharedSpaceResponseDto,
} from '@immich/sdk';

type Space = Pick<SharedSpaceResponseDto, 'id' | 'members'>;
type LinkedAlbum = Pick<SharedSpaceLinkedAlbumDto, 'id'>;
const spaceEditor = Symbol('spaceEditor');
type Album = AlbumResponseDto & { [spaceEditor]?: string };

export const editsSpaceAlbums = (space: Space, userId: string): boolean => {
  const role = space.members?.find((member) => member.userId === userId)?.role;
  return role === SharedSpaceRole.Owner || role === SharedSpaceRole.Editor;
};

export const withAlbumSpaceAccess = (
  album: AlbumResponseDto,
  userId: string,
  spaces: Space[],
  albumsForSpace: (spaceId: string) => LinkedAlbum[] | undefined,
): Album => {
  const linked = spaces.some(
    (space) => editsSpaceAlbums(space, userId) && albumsForSpace(space.id)?.some(({ id }) => id === album.id),
  );
  return linked ? { ...album, [spaceEditor]: userId } : album;
};

export const canRemoveThroughSpace = (album: AlbumResponseDto, userId: string, allOwned: boolean): boolean =>
  allOwned || album.albumUsers.some(({ user }) => user.id === userId);

export const canRemoveAlbumPhotos = (album: Album | undefined, allOwned: boolean): boolean => {
  if (!album || !authManager.authenticated || authManager.isSharedLink) {
    return false;
  }
  const { id } = authManager.user;
  return isAlbumEditor(album, id) || (album[spaceEditor] === id && canRemoveThroughSpace(album, id, allOwned));
};
