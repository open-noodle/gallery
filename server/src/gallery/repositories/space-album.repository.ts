import { Injectable } from '@nestjs/common';
import { ExpressionBuilder, Kysely, sql } from 'kysely';
import { InjectKysely } from 'nestjs-kysely';
import { Chunked, ChunkedSet, DATABASE_PARAMETER_CHUNK_SIZE, DummyValue, GenerateSql } from 'src/decorators.js';
import { AlbumUserRole } from 'src/enum.js';
import { notPrivateFor, type PrivateViewer } from 'src/gallery/utils/asset-private.js';
import { albumCoverFor, albumStandIn, coverHidden } from 'src/gallery/utils/cover-stand-in.js';
import { WithoutParallelWorkers } from 'src/gallery/utils/database.js';
import { DB } from 'src/schema/index.js';
import { anyUuid } from 'src/utils/database.js';
import { albumMembership } from 'src/utils/shared-space-album-scope.js';

@Injectable()
export class SpaceAlbumRepository {
  constructor(@InjectKysely() private db: Kysely<DB>) {}

  /**
  Private mode: for each of `albumIds` whose stored cover the viewer cannot see, its stand-in (the album's newest photo
  they can see, or null). Albums whose cover they see are not returned (src/gallery/utils/cover-stand-in.ts).
  */
  @GenerateSql({ params: [[DummyValue.UUID]] })
  async getCoverStandIns(albumIds: string[], privateViewer?: PrivateViewer): Promise<Map<string, string | null>> {
    if (albumIds.length === 0) {
      return new Map();
    }
    const rows = await this.db
      .selectFrom('album')
      .select((eb) => ['album.id', albumStandIn(eb, 'album.id', privateViewer).as('standIn')])
      .where('album.id', '=', anyUuid(albumIds))
      .where((eb) => coverHidden(eb, 'album.albumThumbnailAssetId', privateViewer))
      .execute();
    return new Map(rows.map(({ id, standIn = null }) => [id, standIn]));
  }

  /**
  Lightweight projection for the command palette: returns only the fields
  needed to render an album entry (name, thumbnail, asset count, date range)
  without the full MapAlbumDto shape or the updateThumbnails write side-effect.
  
  Uses a single grouped LEFT JOIN (mirroring `getMetadataForIds`) so one
  subquery produces count + date range in a single plan, rather than three
  correlated subqueries per row. Empty albums still appear with
  `assetCount = 0` and null date range via COALESCE on the count.
  Private mode: the count, the dates and the cover are the viewer's (`privateViewer`; left out, the strict form).
  */
  @GenerateSql({ params: [DummyValue.UUID] })
  @WithoutParallelWorkers
  async getOwnedNames(ownerId: string, privateViewer?: PrivateViewer) {
    return this.db
      .selectFrom('album')
      .leftJoin(
        (eb) =>
          eb
            .selectFrom('album_asset')
            .innerJoin('asset', 'asset.id', 'album_asset.assetId')
            .where('asset.deletedAt', 'is', null)
            .where((w) => notPrivateFor(w as ExpressionBuilder<DB, keyof DB>, privateViewer))
            .select('album_asset.albumId as albumId')
            .select((eb) => sql<number>`${eb.fn.count('album_asset.assetId')}::int`.as('assetCount'))
            .select((eb) =>
              eb.fn.min(sql<Date>`("asset"."localDateTime" AT TIME ZONE 'UTC'::text)::date`).as('startDate'),
            )
            .select((eb) =>
              eb.fn.max(sql<Date>`("asset"."localDateTime" AT TIME ZONE 'UTC'::text)::date`).as('endDate'),
            )
            .groupBy('album_asset.albumId')
            .as('metadata'),
        (join) => join.onRef('metadata.albumId', '=', 'album.id'),
      )
      .select(['album.id', 'album.albumName'])
      .select((eb) => albumCoverFor(eb, privateViewer).as('albumThumbnailAssetId'))
      .select((eb) => sql<number>`coalesce(${eb.ref('metadata.assetCount')}, 0)::int`.as('assetCount'))
      .select('metadata.startDate as startDate')
      .select('metadata.endDate as endDate')
      .where((eb) =>
        eb.exists(
          eb
            .selectFrom('album_user')
            .whereRef('album_user.albumId', '=', 'album.id')
            .where('album_user.userId', '=', ownerId)
            .where('album_user.role', '=', AlbumUserRole.Owner),
        ),
      )
      .where('album.deletedAt', 'is', null)
      .execute();
  }

  @GenerateSql({ params: [DummyValue.UUID, [DummyValue.UUID]] })
  async getOwnedAlbumIdsForAssets(ownerId: string, assetIds: string[]) {
    if (assetIds.length === 0) {
      return [];
    }

    return this.db
      .selectFrom('album_asset')
      .innerJoin('album', 'album.id', 'album_asset.albumId')
      .where((eb) =>
        eb.exists(
          eb
            .selectFrom('album_user')
            .whereRef('album_user.albumId', '=', 'album.id')
            .where('album_user.role', '=', AlbumUserRole.Owner)
            .where('album_user.userId', '=', ownerId),
        ),
      )
      .where('album.deletedAt', 'is', null)
      .where('album_asset.assetId', 'in', assetIds)
      .select('album_asset.assetId as assetId')
      .select((eb) => eb.fn<string[]>('array_agg', ['album_asset.albumId']).as('albumIds'))
      .groupBy('album_asset.assetId')
      .execute();
  }

  /**
  Lightweight projection for the command palette: returns only the fields
  needed to render an album entry (name, thumbnail, asset count, date range)
  for albums shared with or shared by the user. Mirrors `getOwnedNames`
  (single grouped LEFT JOIN, date-only cast, coalesce'd count, no ORDER BY).
  
  Includes albums owned-and-shared-out by the user; dedup against
  `getOwnedNames` is a downstream responsibility.
  */
  @GenerateSql({ params: [DummyValue.UUID] })
  @WithoutParallelWorkers
  async getSharedNames(userId: string, privateViewer?: PrivateViewer) {
    return this.db
      .selectFrom('album')
      .leftJoin(
        (eb) =>
          eb
            .selectFrom('album_asset')
            .innerJoin('asset', 'asset.id', 'album_asset.assetId')
            .where('asset.deletedAt', 'is', null)
            .where((w) => notPrivateFor(w as ExpressionBuilder<DB, keyof DB>, privateViewer))
            .select('album_asset.albumId as albumId')
            .select((eb) => sql<number>`${eb.fn.count('album_asset.assetId')}::int`.as('assetCount'))
            .select((eb) =>
              eb.fn.min(sql<Date>`("asset"."localDateTime" AT TIME ZONE 'UTC'::text)::date`).as('startDate'),
            )
            .select((eb) =>
              eb.fn.max(sql<Date>`("asset"."localDateTime" AT TIME ZONE 'UTC'::text)::date`).as('endDate'),
            )
            .groupBy('album_asset.albumId')
            .as('metadata'),
        (join) => join.onRef('metadata.albumId', '=', 'album.id'),
      )
      .select(['album.id', 'album.albumName'])
      .select((eb) => albumCoverFor(eb, privateViewer).as('albumThumbnailAssetId'))
      .select((eb) => sql<number>`coalesce(${eb.ref('metadata.assetCount')}, 0)::int`.as('assetCount'))
      .select('metadata.startDate as startDate')
      .select('metadata.endDate as endDate')
      .where((eb) =>
        eb.or([
          eb.exists(
            eb
              .selectFrom('album_user')
              .whereRef('album_user.albumId', '=', 'album.id')
              .where('album_user.userId', '=', userId),
          ),
          eb.exists(
            eb
              .selectFrom('shared_link')
              .whereRef('shared_link.albumId', '=', 'album.id')
              .where('shared_link.userId', '=', userId),
          ),
        ]),
      )
      .where('album.deletedAt', 'is', null)
      .execute();
  }

  // --- Cross-owner contributions (album_space_asset) — #764 ---------------------------------------
  // A contribution is a bookmark of a space photo the contributor does not own; it lives OUTSIDE
  // `album_asset` so it can never become a permanent `checkAlbumAccess` grant for the album owner.

  /**
  Which of `assetIds` already exist as contributions in the album (for DUPLICATE detection, and the ones a remove
  takes out). A photo private mode hides from the viewer is not among them: it is answered as not there.
  */
  @GenerateSql({ params: [DummyValue.UUID, [DummyValue.UUID]] })
  @ChunkedSet({ paramIndex: 1 })
  async getContributedAssetIds(
    albumId: string,
    assetIds: string[],
    privateViewer?: PrivateViewer,
  ): Promise<Set<string>> {
    if (assetIds.length === 0) {
      return new Set();
    }

    return this.db
      .selectFrom('album_space_asset')
      .innerJoin('asset', 'asset.id', 'album_space_asset.assetId')
      .select('album_space_asset.assetId')
      .where('album_space_asset.albumId', '=', albumId)
      .where('album_space_asset.assetId', 'in', assetIds)
      .where((eb) => notPrivateFor(eb, privateViewer))
      .execute()
      .then((results) => new Set(results.map(({ assetId }) => assetId)));
  }

  /**
  The ids among `assetIds` that are in the album as `viewerId` sees it: its own rows plus the contributions
  made through a space the viewer is a member of. Used to accept a contributed photo as the album cover (#1153).
  */
  @GenerateSql({ params: [DummyValue.UUID, [DummyValue.UUID], DummyValue.UUID] })
  @ChunkedSet({ paramIndex: 1 })
  async getAlbumAssetIdsForViewer(albumId: string, assetIds: string[], viewerId: string): Promise<Set<string>> {
    if (assetIds.length === 0) {
      return new Set();
    }

    return this.db
      .selectFrom((eb) => albumMembership(eb, [albumId], { memberUserId: viewerId }).as('album_members'))
      .select('album_members.assetId')
      .where('album_members.assetId', 'in', assetIds)
      .execute()
      .then((results) => new Set(results.map(({ assetId }) => assetId)));
  }

  @GenerateSql({
    params: [
      [{ albumId: DummyValue.UUID, assetId: DummyValue.UUID, spaceId: DummyValue.UUID, addedById: DummyValue.UUID }],
    ],
  })
  @Chunked({ chunkSize: DATABASE_PARAMETER_CHUNK_SIZE / 5 })
  async addContributedAssets(
    values: { albumId: string; assetId: string; spaceId: string; addedById: string }[],
  ): Promise<void> {
    if (values.length === 0) {
      return;
    }

    await this.db
      .insertInto('album_space_asset')
      .values(values)
      .onConflict((oc) => oc.doNothing())
      .execute();
  }

  @Chunked({ paramIndex: 1 })
  async removeContributedAssetIds(albumId: string, assetIds: string[]): Promise<void> {
    if (assetIds.length === 0) {
      return;
    }

    await this.db
      .deleteFrom('album_space_asset')
      .where('album_space_asset.albumId', '=', albumId)
      .where('album_space_asset.assetId', 'in', assetIds)
      .execute();
  }

  /** #1018: the space a shared link was created from, which scopes its album's count. Null for a plain link. */
  @GenerateSql({ params: [DummyValue.UUID] })
  async getSharedLinkSpaceId(sharedLinkId: string): Promise<string | null> {
    const row = await this.db
      .selectFrom('shared_link_space')
      .select('shared_link_space.spaceId')
      .where('shared_link_space.sharedLinkId', '=', sharedLinkId)
      .executeTakeFirst();
    return row?.spaceId ?? null;
  }
}
