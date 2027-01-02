// Private mode in album reads, the shared links that serve them and the album notification audience
// (specs/2026-12-27-private-mode-design.md, "Where it applies", Albums and shared links).
import type { AuthDto } from 'src/dtos/auth.dto.js';
import { mapSharedLink } from 'src/dtos/shared-link.dto.js';
import { SpaceAlbumRepository } from 'src/gallery/repositories/space-album.repository.js';
import { privateAssetHidden, unhiddenAssetIds } from 'src/gallery/utils/access-private.js';
import { privateViewer } from 'src/gallery/utils/asset-private.js';
import { withAlbumCoverStandIns } from 'src/gallery/utils/cover-stand-in.js';
import { isPrivateForOthers } from 'src/gallery/utils/private-outbound.js';
import { AccessRepository } from 'src/repositories/access.repository.js';
import type { AlbumRepository } from 'src/repositories/album.repository.js';

/**
The caller's albums that hold `assetId`, for "Contained in" (`AlbumService.getAll` with an asset id), which answers
for an asset id its caller did not authorize: a private photo must not say which albums it is in to anyone but its
unlocked owner, so for anyone else it is in none. Asked about the photo here, so `getByAssetId` stays Immich's query
and keeps Immich's meaning for its other caller, the storage template, which is processing.
*/
export const albumsByAssetIdFor = async (
  access: AccessRepository,
  album: Pick<AlbumRepository, 'getByAssetId'>,
  auth: AuthDto,
  assetId: string,
) => ((await privateAssetHidden(access, auth, assetId)) ? [] : album.getByAssetId(auth.user.id, assetId));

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

/** A shared link's cover (its metadata preview) as the caller is shown it: its album's cover, else its first photo. */
export const sharedLinkCoverFor = async (
  spaceAlbum: Pick<SpaceAlbumRepository, 'getCoverStandIns'>,
  auth: AuthDto,
  link: { album?: { id: string; albumThumbnailAssetId: string | null } | null; assets: Array<{ id: string }> },
) => {
  const [album] = link.album ? await withAlbumCovers(spaceAlbum, auth, [link.album]) : [];
  return album?.albumThumbnailAssetId || link.assets[0]?.id;
};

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
Who hears that the caller added photos (ids, or `addAssets` results) to an album: the album users told it changed
(`on_album_update` and the web's refresh) and the recipients of the "new photos" notification and email. Immich's
choice is every user and every user but the caller; when every photo added is private, which no one else can see,
only the caller is told and no one is notified.
*/
export const albumAddAudience = async (
  access: AccessRepository,
  auth: AuthDto,
  album: { albumUsers: Array<{ user: { id: string } }> },
  results: Array<string | { id: string; success: boolean }>,
): Promise<{ userIds: string[]; recipientIds: string[] }> => {
  const userIds = album.albumUsers.map(({ user }) => user.id);
  const recipientIds = userIds.filter((userId) => userId !== auth.user.id);
  if (recipientIds.length === 0) {
    return { userIds, recipientIds };
  }
  const added = results
    .filter((result) => typeof result === 'string' || result.success)
    .map((result) => (typeof result === 'string' ? result : result.id));
  const shown = await unhiddenAssetIds(access, added);
  return shown.length > 0
    ? { userIds, recipientIds }
    : { userIds: userIds.filter((userId) => userId === auth.user.id), recipientIds: [] };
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
