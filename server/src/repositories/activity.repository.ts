import { Injectable } from '@nestjs/common';
import { sql, type Insertable, type Kysely, type NotNull } from 'kysely';
import { jsonObjectFrom } from 'kysely/helpers/postgres';
import { InjectKysely } from 'nestjs-kysely';
import { columns } from 'src/database.js';
import { DummyValue, GenerateSql } from 'src/decorators.js';
import { AssetVisibility } from 'src/enum.js';
import type { PrivateViewer } from 'src/gallery/utils/asset-private.js';
import { notPrivateWhere } from 'src/gallery/utils/private-where.js';
import { DB } from 'src/schema/index.js';
import { ActivityTable } from 'src/schema/tables/activity.table.js';
import { asUuid, dummy } from 'src/utils/database.js';

/** Visibility values surfaced by withDefaultVisibility (Archive + Timeline). */
const DEFAULT_VISIBILITY = [sql.lit(AssetVisibility.Archive), sql.lit(AssetVisibility.Timeline)] as const;

export interface ActivitySearch {
  albumId?: string;
  assetId?: string | null;
  userId?: string;
  isLiked?: boolean;
  privateViewer?: PrivateViewer;
}

@Injectable()
export class ActivityRepository {
  constructor(@InjectKysely() private db: Kysely<DB>) {}

  @GenerateSql({ params: [{ albumId: DummyValue.UUID }] })
  search(options: ActivitySearch) {
    const { userId, assetId, albumId, isLiked } = options;

    return this.db
      .selectFrom('activity')
      .selectAll('activity')
      .innerJoin('user as user2', (join) =>
        join.onRef('user2.id', '=', 'activity.userId').on('user2.deletedAt', 'is', null),
      )
      .innerJoinLateral(
        (eb) => eb.selectFrom(dummy).select(columns.user2).as('user'),
        (join) => join.onTrue(),
      )
      .select((eb) => eb.fn.toJson('user').as('user'))
      .leftJoin('asset', 'asset.id', 'activity.assetId')
      .$if(!!userId, (qb) => qb.where('activity.userId', '=', userId!))
      .$if(assetId === null, (qb) => qb.where('assetId', 'is', null))
      .$if(!!assetId, (qb) => qb.where('activity.assetId', '=', assetId!))
      .$if(!!albumId, (qb) => qb.where('activity.albumId', '=', albumId!))
      .$if(isLiked !== undefined, (qb) => qb.where('activity.isLiked', '=', isLiked!))
      .where(({ or, and, eb }) =>
        or([
          and([eb('asset.deletedAt', 'is', null), eb('asset.visibility', 'in', DEFAULT_VISIBILITY)]),
          eb('asset.id', 'is', null),
        ]),
      )
      .where(notPrivateWhere(options.privateViewer, 'activity.assetId'))
      .orderBy('activity.createdAt', 'asc')
      .execute();
  }

  @GenerateSql({ params: [{ albumId: DummyValue.UUID, userId: DummyValue.UUID }] })
  async create(activity: Insertable<ActivityTable>) {
    return this.db
      .insertInto('activity')
      .values(activity)
      .returningAll()
      .returning((eb) =>
        jsonObjectFrom(eb.selectFrom('user').whereRef('user.id', '=', 'activity.userId').select(columns.user)).as(
          'user',
        ),
      )
      .$narrowType<{ user: NotNull }>()
      .executeTakeFirstOrThrow();
  }

  @GenerateSql({ params: [DummyValue.UUID] })
  delete(id: string) {
    return this.db.deleteFrom('activity').where('id', '=', asUuid(id)).returning('albumId').executeTakeFirst();
  }

  @GenerateSql(
    { params: [{ albumId: DummyValue.UUID, assetId: DummyValue.UUID }] },
    { params: [{ albumId: DummyValue.UUID, excludeAlbumLevel: true }] },
  )
  async getStatistics({
    albumId,
    assetId,
    excludeAlbumLevel,
    privateViewer,
  }: {
    albumId: string;
    assetId?: string;
    /** I2: when true, drop album-level (assetId IS NULL) rows from the counts — for space-only
    readers, who must not learn album-level comment/like totals. */
    excludeAlbumLevel?: boolean;
    privateViewer?: PrivateViewer;
  }): Promise<{ comments: number; likes: number }> {
    const result = await this.db
      .selectFrom('activity')
      .select((eb) => [
        eb.fn.countAll<number>().filterWhere('activity.isLiked', '=', false).as('comments'),
        eb.fn.countAll<number>().filterWhere('activity.isLiked', '=', true).as('likes'),
      ])
      .innerJoin('user', (join) => join.onRef('user.id', '=', 'activity.userId').on('user.deletedAt', 'is', null))
      .leftJoin('asset', 'asset.id', 'activity.assetId')
      .$if(!!assetId, (qb) => qb.where('activity.assetId', '=', assetId!))
      .where('activity.albumId', '=', albumId)
      .where(({ or, and, eb }) =>
        or([
          and([eb('asset.deletedAt', 'is', null), eb('asset.visibility', 'in', DEFAULT_VISIBILITY)]),
          ...(excludeAlbumLevel ? [] : [eb('asset.id', 'is', null)]),
        ]),
      )
      .where(notPrivateWhere(privateViewer, 'activity.assetId'))
      .executeTakeFirstOrThrow();

    return result;
  }
}
