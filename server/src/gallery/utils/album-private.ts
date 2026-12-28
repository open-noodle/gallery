// Private mode in album reads (specs/2026-12-27-private-mode-design.md, "Where it applies", Albums).
import type { AuthDto } from 'src/dtos/auth.dto.js';
import { mapSharedLink } from 'src/dtos/shared-link.dto.js';
import { SpaceAlbumRepository } from 'src/gallery/repositories/space-album.repository.js';
import { unhiddenAssetIds } from 'src/gallery/utils/access-private.js';
import { privateViewer } from 'src/gallery/utils/asset-private.js';
import { withAlbumCoverStandIns } from 'src/gallery/utils/cover-stand-in.js';
import { isPrivateForOthers } from 'src/gallery/utils/private-outbound.js';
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

/**
Who gets the "new photos" notification when `senderId` adds photos (ids, or `addAssets` results) to an album: the
album's other users (Immich's choice), unless every photo added is private, which none of them can see.
*/
export const albumUpdateRecipients = async (
  access: AccessRepository,
  results: Array<string | { id: string; success: boolean }>,
  userIds: string[],
  senderId: string,
): Promise<string[]> => {
  const recipientIds = userIds.filter((userId) => userId !== senderId);
  if (recipientIds.length === 0) {
    return recipientIds;
  }
  const added = results
    .filter((result) => typeof result === 'string' || result.success)
    .map((result) => (typeof result === 'string' ? result : result.id));
  const shown = await unhiddenAssetIds(access, added);
  return shown.length > 0 ? recipientIds : [];
};

/**
An album's cover for what goes out to people outside any session (an album email): the chosen one unless it is
private, else the album's newest photo no one is kept from (`getCoverStandIns`, strict), or none.
*/
export const albumCoverForEveryone = async (
  access: Pick<AccessRepository, 'assetPrivate'>,
  spaceAlbum: Pick<SpaceAlbumRepository, 'getCoverStandIns'>,
  album: { id: string; albumThumbnailAssetId: string | null },
): Promise<string | null> => {
  if (!album.albumThumbnailAssetId || !(await isPrivateForOthers(access, album.albumThumbnailAssetId))) {
    return album.albumThumbnailAssetId;
  }
  const standIns = await spaceAlbum.getCoverStandIns([album.id], undefined);
  return standIns.get(album.id) ?? null;
};

/**
A shared link as a write (create, update) returns it, without its private photos: every link read leaves them out (a
link visitor is never the owner, `sharedLinkAssetNotPrivate`), so the write's answer matches the next read.
*/
export const withoutPrivateLinkAssets = async <T extends { assets: Array<{ id: string }> }>(
  access: Pick<AccessRepository, 'assetPrivate'>,
  link: T,
): Promise<T> => {
  if (link.assets.length === 0) {
    return link;
  }
  const denied = await access.assetPrivate.getDeniedIds(undefined, 'asset', new Set(link.assets.map(({ id }) => id)));
  return denied.size === 0 ? link : { ...link, assets: link.assets.filter(({ id }) => !denied.has(id)) };
};

/**
The photos of an individual link an add finds already there: those the link shows, and the stored ones the caller may
see though the link leaves them out (their own private photos while unlocked). See `getLinkAssetIdsSeenBy`.
*/
export const linkAssetIdsSeenBy = async (
  access: Pick<AccessRepository, 'assetPrivate'>,
  auth: AuthDto,
  link: { id: string; assets: Array<{ id: string }> },
  ids: string[],
): Promise<Set<string>> => {
  const shown = new Set(link.assets.map(({ id }) => id));
  const stored = await access.assetPrivate.getLinkAssetIdsSeenBy(
    link.id,
    privateViewer(auth),
    ids.filter((id) => !shown.has(id)),
  );
  return shown.union(stored);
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
