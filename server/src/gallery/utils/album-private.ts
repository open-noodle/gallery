// Private mode in album reads (specs/2026-12-27-private-mode-design.md, "Where it applies", Albums).
import type { AuthDto } from 'src/dtos/auth.dto.js';
import { mapSharedLink } from 'src/dtos/shared-link.dto.js';
import { SpaceAlbumRepository } from 'src/gallery/repositories/space-album.repository.js';
import { privateViewer } from 'src/gallery/utils/asset-private.js';
import { withAlbumCoverStandIns } from 'src/gallery/utils/cover-stand-in.js';
import { AccessRepository } from 'src/repositories/access.repository.js';

/**
Whether the one photo `assetId` is hidden from the caller by private mode. For "Contained in" (`AlbumService.getAll`
with an asset id), which answers for an asset id its caller did not authorize: a private photo must not say which
albums it is in to anyone but its unlocked owner. Asked about the photo here, so `getByAssetId` stays Immich's query
and keeps Immich's meaning for its other caller, the storage template, which is processing.
*/
export const privateAssetHidden = async (
  access: AccessRepository,
  auth: AuthDto,
  assetId: string,
): Promise<boolean> => {
  const denied = await access.assetPrivate.getDeniedIds(privateViewer(auth), 'asset', new Set([assetId]));
  return denied.size > 0;
};

/**
Album responses with each cover the caller cannot see replaced by its stand-in, the album's newest photo they can see
(private mode never changes the stored cover: src/gallery/utils/cover-stand-in.ts).
*/
export const withAlbumCovers = <T extends { id: string; albumThumbnailAssetId?: string | null }>(
  spaceAlbum: Pick<SpaceAlbumRepository, 'getCoverStandIns'>,
  auth: AuthDto,
  albums: T[],
): Promise<T[]> =>
  withAlbumCoverStandIns((ids, viewer) => spaceAlbum.getCoverStandIns(ids, viewer), privateViewer(auth), albums);

/** `withAlbumCovers` for shared-link responses, whose album (when there is one) carries a cover. */
export const withSharedLinkAlbumCovers = async <
  T extends { album?: { id: string; albumThumbnailAssetId?: string | null } },
>(
  spaceAlbum: Pick<SpaceAlbumRepository, 'getCoverStandIns'>,
  auth: AuthDto,
  links: T[],
): Promise<T[]> => {
  const albums = await withAlbumCovers(
    spaceAlbum,
    auth,
    links.flatMap(({ album }) => (album ? [album] : [])),
  );
  const byId = new Map(albums.map((album) => [album.id, album]));
  return links.map((link) => (link.album ? { ...link, album: byId.get(link.album.id) ?? link.album } : link));
};

/** Immich's shared-link list mapping (`SharedLinkService.getAll`), with each album's cover for the viewer. */
export const mapSharedLinksWithCovers = (
  spaceAlbum: Pick<SpaceAlbumRepository, 'getCoverStandIns'>,
  auth: AuthDto,
  links: Array<Parameters<typeof mapSharedLink>[0]>,
) =>
  withSharedLinkAlbumCovers(
    spaceAlbum,
    auth,
    links.map((link) => mapSharedLink(link, { auth })),
  );
