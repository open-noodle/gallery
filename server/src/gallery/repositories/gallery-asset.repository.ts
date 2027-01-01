import { Injectable } from '@nestjs/common';
import { Kysely, sql, type Expression, type SqlBool, type Transaction } from 'kysely';
import { InjectKysely } from 'nestjs-kysely';
import { DummyValue, GenerateSql } from 'src/decorators.js';
import { AssetFileType, AssetOrder, AssetOrderBy, AssetStatus, AssetType, TimeBucketSize } from 'src/enum.js';
import type { TimeBucketHighlightsResponseDto } from 'src/gallery/dtos/time-bucket.dto.js';
import { isStaleAssetForeignKeyConstraint } from 'src/gallery/utils/database.js';
import { addBucketInterval, withTimeBucketAssetFilters } from 'src/gallery/utils/time-bucket-filter.js';
import type { TimeBucketOptions } from 'src/repositories/asset.repository.js';
import { DB } from 'src/schema/index.js';
import { asUuid, truncatedDate } from 'src/utils/database.js';
import { albumMembership } from 'src/utils/shared-space-album-scope.js';

export interface TimeBucketCoverItem {
  timeBucket: string;
  representativeAssetId: string;
  representativeThumbhash: string | null;
  representativeRatio: number;
}

// Asset queries only Gallery features use, moved out of AssetRepository unchanged.
/** The most common places of a bucket are taken from about this many of its photos, or from all when it has fewer. */
const PLACE_SAMPLE = 3000;

@Injectable()
export class GalleryAssetRepository {
  constructor(@InjectKysely() private db: Kysely<DB>) {}

  @GenerateSql({ params: [DummyValue.UUID, 1000, DummyValue.UUID] })
  getOwnedManifestAssets(ownerId: string, limit: number, cursor?: string) {
    return this.db
      .selectFrom('asset')
      .leftJoin('asset_exif', 'asset_exif.assetId', 'asset.id')
      .select([
        'asset.id',
        'asset.originalPath',
        'asset.originalFileName',
        'asset.checksum',
        'asset.checksumAlgorithm',
        'asset.type',
        'asset.fileCreatedAt',
        'asset.fileModifiedAt',
      ])
      .select('asset_exif.fileSizeInByte as size')
      .where('asset.ownerId', '=', asUuid(ownerId))
      .where('asset.deletedAt', 'is', null)
      .where('asset.status', '=', AssetStatus.Active)
      .where('asset.libraryId', 'is', null)
      .where('asset.isExternal', '=', false)
      .$if(!!cursor, (qb) => qb.where('asset.id', '>', asUuid(cursor!)))
      .orderBy('asset.id')
      .limit(limit)
      .execute();
  }

  @GenerateSql({ params: [DummyValue.UUID, 1000, DummyValue.UUID] })
  getByLibraryIdWithFaces(libraryId: string, limit = 1000, afterAssetId?: string) {
    return this.db
      .selectFrom('asset')
      .select('asset.id')
      .where((eb) => eb.exists(eb.selectFrom('asset_face').whereRef('asset_face.assetId', '=', 'asset.id')))
      .$if(!!afterAssetId, (qb) => qb.where('asset.id', '>', afterAssetId!))
      .where('asset.libraryId', '=', libraryId)
      .where('asset.deletedAt', 'is', null)
      .where('asset.isOffline', '=', false)
      .orderBy('asset.id')
      .limit(limit)
      .execute();
  }

  @GenerateSql({ params: [DummyValue.UUID, DummyValue.UUID, 1000, DummyValue.UUID] })
  getByAlbumIdWithFaces(albumId: string, spaceId: string, limit = 1000, afterAssetId?: string) {
    // #752 P1-7 / D1-b: link-time face sync must also page retained contributions on re-link, and
    // only those made through the syncing space, so an S2 link-sync never pages an S1 contribution.
    return this.db
      .selectFrom('asset')
      .innerJoin(
        (eb) => albumMembership(eb, [albumId], { spaceId }).as('album_members'),
        (join) => join.onRef('album_members.assetId', '=', 'asset.id'),
      )
      .select('asset.id')
      .where((eb) => eb.exists(eb.selectFrom('asset_face').whereRef('asset_face.assetId', '=', 'asset.id')))
      .$if(!!afterAssetId, (qb) => qb.where('asset.id', '>', afterAssetId!))
      .where('asset.deletedAt', 'is', null)
      .where('asset.isOffline', '=', false)
      .orderBy('asset.id')
      .limit(limit)
      .execute();
  }

  @GenerateSql({ params: [[DummyValue.UUID]] })
  async getChecksumsByIds(ids: string[]): Promise<{ id: string; checksum: Buffer }[]> {
    if (ids.length === 0) {
      return [];
    }

    return this.db
      .selectFrom('asset')
      .select(['id', 'checksum'])
      .where(
        'id',
        'in',
        ids.map((id) => asUuid(id)),
      )
      .execute();
  }

  // #1041 slice 12: a plain COUNT variant of getTimeBuckets, reusing the exact same
  // `withTimeBucketAssetFilters` predicate (no separate counting logic to drift out of sync with the
  // real timeline). Used by the hide-preview endpoints, which run this twice — once with the caller's
  // current `hiddenScope`, once with a hypothetical scope that adds the switch being considered — and
  // diff the two totals. Cheaper than bucketing since there is no GROUP BY.
  // Optional trx handle so the #1041 slice 12 preview endpoints can re-run this INSIDE a
  // rolled-back transaction that has just performed the hypothetical hide — see
  // SharedSpaceRepository.previewInRolledBackTransaction. Every other caller omits it.
  @GenerateSql({ params: [{}] })
  async getTimelineAssetCount(options: TimeBucketOptions, db: Kysely<DB> | Transaction<DB> = this.db): Promise<number> {
    const result = await db
      .selectFrom('asset')
      .$call((qb) => withTimeBucketAssetFilters(qb, options))
      .select((eb) => eb.fn.countAll<number>().as('count'))
      .executeTakeFirstOrThrow();
    return result.count;
  }

  /**
  For each tag path with photos in `options`' scope: its tags, how many photos it has and the newest. A photo counts for
  every level above its tag, as opening the tag lists it, and once per path however many people's tags it carries.
  */
  @GenerateSql({
    params: [{ userIds: [DummyValue.UUID], withSharedSpaces: true, timelineSpaceIds: [DummyValue.UUID] }],
  })
  getTagStatistics(options: TimeBucketOptions) {
    return this.db
      .with('visible', (qb) =>
        withTimeBucketAssetFilters(qb.selectFrom('asset').select(['asset.id', 'asset.localDateTime']), options).where(
          (eb) => eb.exists(eb.selectFrom('tag_asset').whereRef('tag_asset.assetId', '=', 'asset.id')),
        ),
      )
      .with('tagged', (qb) =>
        qb
          .selectFrom('visible')
          .innerJoin('tag_asset', 'tag_asset.assetId', 'visible.id')
          .innerJoin('tag_closure', 'tag_closure.id_descendant', 'tag_asset.tagId')
          .innerJoin('tag', 'tag.id', 'tag_closure.id_ancestor')
          .select(['tag.id as tagId', 'tag.value', 'visible.id', 'visible.localDateTime']),
      )
      .selectFrom('tagged')
      .select('value')
      .select(sql<string[]>`array_agg(distinct "tagId")`.as('tagIds'))
      .select(sql<number>`count(distinct "id")`.as('assetCount'))
      .select(sql<string>`(array_agg("id" order by "localDateTime" desc, "id"))[1]`.as('coverAssetId'))
      .groupBy('value')
      .execute();
  }

  /**
  A bounded set of photos for each requested bucket, spread evenly over its days and over the photos of each day,
  with its most common cities. The filters are those of every other timeline read.
  */
  async getTimeBucketHighlights(
    options: TimeBucketOptions,
    { limit, withPlaces, viewerId }: { limit: number; withPlaces: boolean; viewerId?: string },
  ): Promise<TimeBucketHighlightsResponseDto[]> {
    const requestedBuckets = options.timeBuckets ?? [];
    if (requestedBuckets.length === 0) {
      return [];
    }

    const bucketSize = options.bucketSize ?? TimeBucketSize.Month;
    const sorted = requestedBuckets.toSorted();
    const bucketDateColumn = sql.ref(options.orderBy === AssetOrderBy.CreatedAt ? 'asset.createdAt' : 'localDateTime');
    const localDate = sql<string>`(${bucketDateColumn} AT TIME ZONE 'UTC')::date`;
    // Bound as text and cast in SQL for the reason given in getTimeBucketCovers.
    const bucketStarts = requestedBuckets.map((bucket) => sql<Date>`${`${bucket}T00:00:00Z`}::timestamptz`);
    // Position `index` of `total` is one of `wanted` evenly spaced ones.
    const isEvenPick = (index: string, total: string, wanted: Expression<unknown>) => {
      const [at, of] = [sql.ref(index), sql.ref(total)];
      return sql<SqlBool>`(${of} <= ${wanted} or ${at} = 0 or (${at} * ${wanted}) / ${of} <> ((${at} - 1) * ${wanted}) / ${of})`;
    };
    const days = sql`${limit}::bigint`;
    const perDay = sql`((${days} + "dayTotal" - 1) / "dayTotal")`;

    const rows = await this.db
      .with('matching', (qb) =>
        withTimeBucketAssetFilters(
          qb
            .selectFrom('asset')
            .select([
              truncatedDate<Date>(options.orderBy, bucketSize).as('timeBucket'),
              localDate.as('date'),
              'asset.id',
              'asset.fileCreatedAt',
            ])
            .where(localDate, '>=', sorted[0])
            .where(localDate, '<', addBucketInterval(sorted.at(-1)!, bucketSize)),
          options,
          viewerId,
        ),
      )
      .with('wanted', (qb) => qb.selectFrom('matching').selectAll().where('timeBucket', 'in', bucketStarts))
      // One row for each day, so that only the photos of the chosen days have to be put in order.
      .with('days', (qb) =>
        qb
          .selectFrom('wanted')
          .groupBy(['timeBucket', 'date'])
          .select([
            'timeBucket',
            'date',
            sql<number>`count(*)`.as('total'),
            sql<number>`row_number() over (partition by "timeBucket" order by "date") - 1`.as('day'),
            sql<number>`count(*) over (partition by "timeBucket")`.as('dayTotal'),
            sql<number>`(sum(count(*)) over (partition by "timeBucket"))::bigint`.as('bucketTotal'),
          ]),
      )
      .with('chosen', (qb) =>
        qb
          .selectFrom('days')
          .selectAll()
          .where(isEvenPick('day', 'dayTotal', days)),
      )
      // `is true` keeps this a lookup in a hash of the chosen days. As a plain join, Postgres compares every photo with
      // every day when it expects few photos: after an import, or with filters it misjudges.
      .with('ofChosen', (qb) =>
        qb
          .selectFrom('wanted')
          .selectAll()
          .where(sql<SqlBool>`("date" in (select "date" from chosen)) is true`),
      )
      .with('ranked', (qb) =>
        qb
          .selectFrom('ofChosen as wanted')
          .innerJoin('chosen as days', 'days.date', 'wanted.date')
          .select([
            'wanted.timeBucket',
            'wanted.date',
            'wanted.id',
            'days.total',
            'days.dayTotal',
            sql<number>`row_number() over (partition by wanted."timeBucket", wanted."date" order by "fileCreatedAt", "id") - 1`.as(
              'at',
            ),
          ]),
      )
      .with('photos', (qb) =>
        qb
          .selectFrom('ranked')
          .innerJoin('asset', 'asset.id', 'ranked.id')
          .where(isEvenPick('at', 'total', perDay))
          .groupBy('timeBucket')
          .select([
            'timeBucket',
            sql<TimeBucketHighlightsResponseDto['assets']>`json_agg(json_build_object(
              'id', asset."id",
              'date', "date"::text,
              'ratio', case when asset."width" > 0 and asset."height" > 0
                then round(asset."width"::numeric / asset."height"::numeric, 3)::float else 1 end,
              'thumbhash', encode(asset."thumbhash", 'base64'),
              'isVideo', asset."type" = ${AssetType.Video}
            ) order by "date", "at")`.as('assets'),
          ]),
      )
      // Looking up the place of every photo is most of the work for a large year, and a few thousand of them name the
      // same two places. The hash of the id picks them without sorting, and the same ones every time.
      .with('sizes', (qb) => qb.selectFrom('days').select(['timeBucket', 'bucketTotal']).distinct())
      .with('placed', (qb) =>
        qb
          .selectFrom('wanted')
          .innerJoin('sizes', 'sizes.timeBucket', 'wanted.timeBucket')
          .where(sql.lit(withPlaces))
          .where(sql<SqlBool>`uuid_hash(wanted."id") % (("bucketTotal" - 1) / ${PLACE_SAMPLE}::bigint + 1) = 0`)
          .select(['wanted.timeBucket', 'wanted.id']),
      )
      .with('cities', (qb) =>
        qb
          .selectFrom('placed')
          .innerJoin('asset_exif', 'asset_exif.assetId', 'placed.id')
          .where('asset_exif.city', 'is not', null)
          .where('asset_exif.city', '<>', '')
          .groupBy(['timeBucket', 'city'])
          .select([
            'timeBucket',
            'city',
            sql<number>`row_number() over (partition by "timeBucket" order by count(*) desc, "city")`.as('rank'),
          ]),
      )
      // Joined, not looked up for each bucket: that would read all of `wanted` again for every one of them.
      .with('named', (qb) =>
        qb
          .selectFrom('cities')
          .where('rank', '<=', 2)
          .groupBy('timeBucket')
          .select(['timeBucket', sql<string[]>`array_agg("city" order by "rank")`.as('places')]),
      )
      .selectFrom('photos')
      .leftJoin('named', 'named.timeBucket', 'photos.timeBucket')
      .select([
        sql<string>`(photos."timeBucket" AT TIME ZONE 'UTC')::date::text`.as('timeBucket'),
        'photos.assets',
        'named.places',
      ])
      .execute();

    return rows.map(({ timeBucket, assets, places }) => ({ timeBucket, assets, places: places ?? [] }));
  }

  async getTimeBucketCovers(options: TimeBucketOptions): Promise<TimeBucketCoverItem[]> {
    const requestedBuckets = options.timeBuckets ?? [];
    if (requestedBuckets.length === 0) {
      return [];
    }

    const bucketSize = options.bucketSize ?? TimeBucketSize.Month;
    const order = options.order === AssetOrder.Asc ? AssetOrder.Asc : AssetOrder.Desc;

    // Narrow the scan to the requested bucket range so this is an index-friendly
    // scan rather than a full-library sort.
    const sorted = requestedBuckets.toSorted();
    const minStart = sorted[0];
    const maxStart = sorted.at(-1)!;
    const maxEnd = addBucketInterval(maxStart, bucketSize);

    // The CTE `timeBucket` is the truncated timestamptz at UTC midnight; the requested YYYY-MM-DD
    // strings correspond to those exact values. Bound as text and cast in SQL, never as a `Date`: a bucket
    // past year 9999 is unparseable by `Date` in Postgres's unsigned spelling, and the signed
    // spelling `Date` does emit is rejected by Postgres as a timezone displacement — so the
    // round-trip is lossy in both directions. The explicit `Z` keeps the comparison pinned to UTC.
    const requestedBucketStarts = requestedBuckets.map((tb) => sql<Date>`${`${tb}T00:00:00Z`}::timestamptz`);

    // Narrow on the same column the buckets are derived from (createdAt for the
    // "date added" timeline, localDateTime otherwise) so createdAt-grouped covers
    // are not dropped by a localDateTime range filter.
    const bucketDateColumn =
      options.orderBy === AssetOrderBy.CreatedAt ? sql.ref('asset.createdAt') : sql.ref('localDateTime');

    return this.db
      .with('asset', (qb) =>
        withTimeBucketAssetFilters(
          qb
            .selectFrom('asset')
            .select((eb) => [
              truncatedDate<Date>(options.orderBy, bucketSize).as('timeBucket'),
              'asset.id',
              'asset.localDateTime', // projected for ORDER BY only
              'asset.fileCreatedAt', // projected for ORDER BY only
              sql<string | null>`encode("thumbhash", 'base64')`.as('representativeThumbhash'),
              eb.fn
                .coalesce(
                  eb
                    .case()
                    .when(
                      sql`asset."height" = 0 or asset."width" = 0 or asset."height" is null or asset."width" is null`,
                    )
                    .then(eb.lit(1))
                    .else(sql`round(asset."width"::numeric / asset."height"::numeric, 3)::float`)
                    .end(),
                  eb.lit(1),
                )
                .as('ratio'),
            ])
            .where(sql`(${bucketDateColumn} AT TIME ZONE 'UTC')::date`, '>=', minStart)
            .where(sql`(${bucketDateColumn} AT TIME ZONE 'UTC')::date`, '<', maxEnd),
          options,
        ),
      )
      .selectFrom('asset')
      .distinctOn('timeBucket')
      .where('timeBucket', 'in', requestedBucketStarts)
      .select([
        sql<string>`("timeBucket" AT TIME ZONE 'UTC')::date::text`.as('timeBucket'),
        'id as representativeAssetId',
        'representativeThumbhash',
        'ratio as representativeRatio',
      ])
      .orderBy('timeBucket', order)
      .orderBy(sql`("localDateTime" AT TIME ZONE 'UTC')::date`, order)
      .orderBy('fileCreatedAt', order)
      .execute() as any as Promise<TimeBucketCoverItem[]>;
  }

  // No @GenerateSql: undecorated repository methods are not documented; several already are.
  async getEditedEncodedVideo(assetId: string) {
    return this.db
      .selectFrom('asset_file')
      .select(['asset_file.id', 'asset_file.path'])
      .where('asset_file.assetId', '=', assetId)
      .where('asset_file.type', '=', AssetFileType.EncodedVideo)
      .where('asset_file.isEdited', '=', true)
      .executeTakeFirst();
  }

  /**
  The sidecar check's save: points the asset's sidecar row at `foundPath` (none when null) only while the row is still
  the one the check read (`readPath`, or no row when null). Another job may have saved a newer sidecar path since the
  check read the asset (an upload moved to S3, a storage-template move); that save is kept. Returns whether a row
  changed.
  */
  // No @GenerateSql: undecorated repository methods are not documented; several already are.
  async saveSidecarCheck({
    assetId,
    readPath,
    foundPath,
  }: {
    assetId: string;
    readPath: string | null;
    foundPath: string | null;
  }): Promise<boolean> {
    if (readPath === foundPath) {
      return false;
    }

    if (readPath === null) {
      try {
        const result = await this.db
          .insertInto('asset_file')
          .values({ assetId, type: AssetFileType.Sidecar, path: foundPath!, isEdited: false })
          .onConflict((oc) => oc.columns(['assetId', 'type', 'isEdited']).doNothing())
          .executeTakeFirst();
        return Number(result.numInsertedOrUpdatedRows ?? 0) > 0;
      } catch (error) {
        // the asset was deleted since the check read it
        if (isStaleAssetForeignKeyConstraint(error)) {
          return false;
        }
        throw error;
      }
    }

    const result = await (foundPath === null
      ? this.db
          .deleteFrom('asset_file')
          .where('assetId', '=', asUuid(assetId))
          .where('type', '=', AssetFileType.Sidecar)
          .where('isEdited', '=', false)
          .where('path', '=', readPath)
          .executeTakeFirst()
          .then(({ numDeletedRows }) => numDeletedRows)
      : this.db
          .updateTable('asset_file')
          .set({ path: foundPath })
          .where('assetId', '=', asUuid(assetId))
          .where('type', '=', AssetFileType.Sidecar)
          .where('isEdited', '=', false)
          .where('path', '=', readPath)
          .executeTakeFirst()
          .then(({ numUpdatedRows }) => numUpdatedRows));
    return Number(result) > 0;
  }

  // Gallery-fork: derivative files are stored by ownerId with no library dimension, so the
  // physical-usage walk needs the owner's external asset ids to exclude their thumbnails and
  // transcodes — upstream excludes external assets from quota entirely.
  @GenerateSql({ params: [DummyValue.UUID] })
  async getExternalAssetIds(ownerId: string): Promise<Set<string>> {
    const rows = await this.db
      .selectFrom('asset')
      .select('asset.id')
      .where('asset.ownerId', '=', asUuid(ownerId))
      .where('asset.libraryId', 'is not', null)
      .execute();

    return new Set(rows.map((row) => row.id));
  }

  /**
  The upload move's save, in one transaction: points the asset's `originalPath` at `asset.to` while it is still
  `asset.from`, then, with a sidecar, the asset's sidecar row (not an edited one) at `sidecar.to` while it is still
  `sidecar.from`, inserting the row when the asset has none. Saves nothing and returns false when the asset is gone,
  its path has changed, or its sidecar row names another path; every other error is thrown.
  */
  // No @GenerateSql: undecorated repository methods are not documented; several already are.
  async saveUploadMove(
    asset: { id: string; from: string; to: string },
    sidecar?: { from: string; to: string },
  ): Promise<boolean> {
    try {
      await this.db.transaction().execute(async (tx) => {
        const moved = await tx
          .updateTable('asset')
          .set({ originalPath: asset.to })
          .where('id', '=', asUuid(asset.id))
          .where('originalPath', '=', asset.from)
          .executeTakeFirst();
        if (Number(moved.numUpdatedRows) === 0) {
          throw new UploadMoveNotSaved();
        }
        if (!sidecar) {
          return;
        }

        const updated = await tx
          .updateTable('asset_file')
          .set({ path: sidecar.to })
          .where('assetId', '=', asUuid(asset.id))
          .where('type', '=', AssetFileType.Sidecar)
          .where('isEdited', '=', false)
          .where('path', '=', sidecar.from)
          .executeTakeFirst();
        if (Number(updated.numUpdatedRows) > 0) {
          return;
        }

        // the asset row is locked by the update above, so it cannot be deleted before this insert
        const inserted = await tx
          .insertInto('asset_file')
          .values({ assetId: asset.id, type: AssetFileType.Sidecar, path: sidecar.to, isEdited: false })
          .onConflict((oc) => oc.columns(['assetId', 'type', 'isEdited']).doNothing())
          .executeTakeFirst();
        if (Number(inserted.numInsertedOrUpdatedRows ?? 0) === 0) {
          throw new UploadMoveNotSaved();
        }
      });
      return true;
    } catch (error) {
      if (error instanceof UploadMoveNotSaved) {
        return false;
      }
      throw error;
    }
  }
}

/** Rolls back `saveUploadMove`'s transaction when a statement changes no row. */
class UploadMoveNotSaved extends Error {}
