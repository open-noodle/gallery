// Private mode: a stored cover (an album's `albumThumbnailAssetId`, a Space's `thumbnailAssetId`) keeps what was
// chosen, a private photo included; a viewer who cannot see the chosen photo gets a stand-in, chosen when read: the
// newest photo of the album or Space they can see (`fileCreatedAt` descending, then id), or none
// (specs/2026-12-27-private-mode-design.md, "Counts and covers"). The stand-in subquery sits behind a CASE, so Postgres
// runs it only for a row whose stored cover is hidden.
import { Expression, ExpressionBuilder, sql } from 'kysely';
import type { AuthDto } from 'src/dtos/auth.dto.js';
import { AssetType } from 'src/enum.js';
import { notPrivateFor, privateViewer, type PrivateViewer } from 'src/gallery/utils/asset-private.js';
import type { AccessRepository } from 'src/repositories/access.repository.js';
import { DB } from 'src/schema/index.js';
import { spaceAssetPathBranches, spaceVisibilityGate } from 'src/utils/shared-space-album-scope.js';

type AnyEb = ExpressionBuilder<DB, keyof DB>;
// Callers hand in a builder scoped to their own tables (album, shared_space); the helpers reference them by name.
type CallerEb = ExpressionBuilder<any, any>;

/** True when the row's stored cover is a photo the viewer cannot see; false when it is visible or unset. */
export const coverHidden = (callerEb: CallerEb, storedRef: string, viewer: PrivateViewer | undefined) => {
  const eb = callerEb as AnyEb;
  return eb.exists(
    eb
      .selectFrom('asset as cover')
      .select(eb.lit(1).as('hidden'))
      .whereRef('cover.id', '=', sql.ref(storedRef))
      .where((w) => w.not(notPrivateFor(w as AnyEb, viewer, 'cover.id', 'cover.ownerId'))),
  );
};

const chosenOrStandIn = (
  eb: CallerEb,
  storedRef: string,
  viewer: PrivateViewer | undefined,
  standIn: Expression<unknown>,
) =>
  sql<string | null>`case when ${coverHidden(eb, storedRef, viewer)} then (${standIn}) else ${sql.ref(storedRef)} end`;

/** The album's newest photo the viewer can see, from its own `album_asset` rows (the ones Immich's picker reads). */
export const albumStandIn = (callerEb: CallerEb, albumIdRef: string, viewer: PrivateViewer | undefined) =>
  (callerEb as AnyEb)
    .selectFrom('album_asset')
    .innerJoin('asset', 'asset.id', 'album_asset.assetId')
    .select('asset.id')
    .whereRef('album_asset.albumId', '=', sql.ref(albumIdRef))
    .where('asset.deletedAt', 'is', null)
    .where((w) => notPrivateFor(w as AnyEb, viewer))
    .orderBy('asset.fileCreatedAt', 'desc')
    .orderBy('asset.id', 'asc')
    .limit(1);

/** An album row's cover for the viewer: the chosen one if they can see it, else the stand-in. */
export const albumCoverFor = (eb: CallerEb, viewer: PrivateViewer | undefined, albumRef = 'album') =>
  chosenOrStandIn(eb, `${albumRef}.albumThumbnailAssetId`, viewer, albumStandIn(eb, `${albumRef}.id`, viewer));

/**
A Space row's cover for the phone streams, in the strict form (no private photo for anyone): the chosen one, or the
Space's newest image with a thumbnail that is not private, as the Space card's mosaic picks.
*/
export const spaceCoverForSync = (eb: CallerEb) =>
  chosenOrStandIn(
    eb,
    'shared_space.thumbnailAssetId',
    undefined,
    (eb as AnyEb)
      .selectFrom('asset')
      .select('asset.id')
      .where((w) =>
        w.or(
          spaceAssetPathBranches(w as AnyEb, {
            correlateAssetId: 'asset.id',
            correlateLibraryId: 'asset.libraryId',
            scope: { spaceIdRef: sql.ref('shared_space.id') },
            albumTimelineGate: 'space-tab',
          }),
        ),
      )
      .where('asset.deletedAt', 'is', null)
      .where('asset.isOffline', '=', false)
      .where((w) => spaceVisibilityGate(w as AnyEb))
      .where('asset.type', '=', AssetType.Image)
      .where('asset.thumbhash', 'is not', null)
      .where((w) => notPrivateFor(w as AnyEb, undefined))
      .orderBy('asset.fileCreatedAt', 'desc')
      .orderBy('asset.id', 'asc')
      .limit(1),
  );

/** The crop belongs to the chosen cover: a stand-in is shown uncropped. */
export const spaceCropForSync = (eb: CallerEb) =>
  sql<
    number | null
  >`case when ${coverHidden(eb, 'shared_space.thumbnailAssetId', undefined)} then null else "shared_space"."thumbnailCropY" end`;

/**
Album responses with each cover the viewer cannot see replaced by its stand-in (`getStandIns` reads only the albums
whose cover is hidden, in one query). Returns the same objects when no cover is hidden.
*/
export const withAlbumCoverStandIns = async <T extends { id: string; albumThumbnailAssetId?: string | null }>(
  getStandIns: (albumIds: string[], viewer: PrivateViewer | undefined) => Promise<Map<string, string | null>>,
  viewer: PrivateViewer | undefined,
  albums: T[],
): Promise<T[]> => {
  const covered = albums.filter((album) => album.albumThumbnailAssetId).map((album) => album.id);
  if (covered.length === 0) {
    return albums;
  }
  const standIns = await getStandIns(covered, viewer);
  if (standIns.size === 0) {
    return albums;
  }
  return albums.map((album) =>
    standIns.has(album.id) ? { ...album, albumThumbnailAssetId: standIns.get(album.id) ?? null } : album,
  );
};

/**
A Space card's cover for the viewer: the chosen one if they can see it, else the newest image of `recentAssets` (the
viewer's own mosaic, already narrowed for them), uncropped; none if they see nothing.
*/
export const spaceCoverFor = (
  space: { thumbnailAssetId?: string | null; thumbnailCropY?: number | null },
  hidden: Set<string>,
  recentAssets: Array<{ id: string }>,
): { thumbnailAssetId: string | null; thumbnailCropY: number | null } =>
  space.thumbnailAssetId && hidden.has(space.thumbnailAssetId)
    ? { thumbnailAssetId: recentAssets[0]?.id ?? null, thumbnailCropY: null }
    : { thumbnailAssetId: space.thumbnailAssetId ?? null, thumbnailCropY: space.thumbnailCropY ?? null };

/** The stored covers among `coverIds` the caller cannot see, in one query. */
export const coversHiddenFor = async (
  access: Pick<AccessRepository, 'assetPrivate'>,
  auth: AuthDto,
  coverIds: Array<string | null | undefined>,
): Promise<Set<string>> => {
  const ids = new Set(coverIds.filter((id): id is string => !!id));
  return ids.size === 0 ? new Set() : access.assetPrivate.getDeniedIds(privateViewer(auth), 'asset', ids);
};
