import { Injectable } from '@nestjs/common';
import { Kysely, sql } from 'kysely';
import { InjectKysely } from 'nestjs-kysely';
import { DummyValue, GenerateSql } from 'src/decorators.js';
import { DB } from 'src/schema/index.js';
import { spaceVisibleAssetVisibilities } from 'src/utils/shared-space-album-scope.js';

export type SpaceUnseenAdditions = {
  /** Distinct assets others added since the member's watermark. */
  count: number;
  /** Just after the newest addition counted (to the millisecond): the member's next watermark. */
  lastAddedAt: Date | null;
  /** Who added them, newest first (only people whose account still exists). */
  actors: Array<{ id: string; name: string }>;
  actorCount: number;
};

/**
The space producers' reads and writes (specs/2026-12-14-mobile-notifications-design.md, "Producers"): the members a
space's new-photos pass goes through, what others added since a member's watermark, the watermark itself, and marking a
space's Gallery rows read.
*/
@Injectable()
export class SpaceNotificationRepository {
  constructor(@InjectKysely() private db: Kysely<DB>) {}

  /** The current members of the space, with their per-space switches and watermarks. */
  @GenerateSql({ params: [DummyValue.UUID] })
  getNewAssetsRecipients(spaceId: string) {
    return this.db
      .selectFrom('shared_space_member')
      .innerJoin('user', (join) =>
        join.onRef('user.id', '=', 'shared_space_member.userId').on('user.deletedAt', 'is', null),
      )
      .select([
        'shared_space_member.userId',
        'shared_space_member.joinedAt',
        'shared_space_member.lastViewedAt',
        'shared_space_member.notifiedUpTo',
        'shared_space_member.notifyNewAssets',
        'shared_space_member.notifyMutedUntil',
      ])
      .where('shared_space_member.spaceId', '=', spaceId)
      .execute();
  }

  /**
  Every asset that people other than `userId` brought into the space's timeline after `since`, as (asset, actor,
  time): adding it directly, linking an album that holds it, adding it to a linked album, or contributing it to a
  linked album. Like SharedSpaceRepository.getNewAssetCount but without the linked-library arm (a library scan has no
  human actor) and with each addition's own time and actor. Trashed, offline, hidden and locked assets do not count.
  */
  private additions(spaceId: string, userId: string, since: Date) {
    const db = this.db;
    const direct = db
      .selectFrom('shared_space_asset')
      .innerJoin('asset', 'asset.id', 'shared_space_asset.assetId')
      .select([
        'shared_space_asset.assetId as assetId',
        sql<string>`"shared_space_asset"."addedById"`.as('actorId'),
        sql<Date>`"shared_space_asset"."addedAt"`.as('at'),
      ])
      .where('shared_space_asset.spaceId', '=', spaceId)
      .where('shared_space_asset.addedAt', '>', since)
      .where('shared_space_asset.addedById', 'is not', null)
      .where('shared_space_asset.addedById', '!=', userId)
      .where('asset.deletedAt', 'is', null)
      .where('asset.isOffline', '=', false)
      .where('asset.visibility', 'in', spaceVisibleAssetVisibilities);

    // The linked-album arms: only albums on the space's timeline, as the space shows them.
    const albumLinked = db
      .selectFrom('shared_space_album')
      .innerJoin('album', (join) =>
        join.onRef('album.id', '=', 'shared_space_album.albumId').on('album.deletedAt', 'is', null),
      )
      .innerJoin('album_asset', 'album_asset.albumId', 'shared_space_album.albumId')
      .innerJoin('asset', 'asset.id', 'album_asset.assetId')
      .select([
        'album_asset.assetId as assetId',
        sql<string>`"shared_space_album"."addedById"`.as('actorId'),
        sql<Date>`"shared_space_album"."createdAt"`.as('at'),
      ])
      .where('shared_space_album.spaceId', '=', spaceId)
      .where('shared_space_album.showInTimeline', '=', true)
      .where('shared_space_album.createdAt', '>', since)
      .where('shared_space_album.addedById', 'is not', null)
      .where('shared_space_album.addedById', '!=', userId)
      .where('asset.deletedAt', 'is', null)
      .where('asset.isOffline', '=', false)
      .where('asset.visibility', 'in', spaceVisibleAssetVisibilities);

    // Added to an album after it was linked. album_asset records no actor; the asset's owner is the one who can add it.
    const albumAdded = db
      .selectFrom('shared_space_album')
      .innerJoin('album', (join) =>
        join.onRef('album.id', '=', 'shared_space_album.albumId').on('album.deletedAt', 'is', null),
      )
      .innerJoin('album_asset', 'album_asset.albumId', 'shared_space_album.albumId')
      .innerJoin('asset', 'asset.id', 'album_asset.assetId')
      .select([
        'album_asset.assetId as assetId',
        sql<string>`"asset"."ownerId"`.as('actorId'),
        sql<Date>`"album_asset"."createdAt"`.as('at'),
      ])
      .where('shared_space_album.spaceId', '=', spaceId)
      .where('shared_space_album.showInTimeline', '=', true)
      .where('album_asset.createdAt', '>', since)
      .whereRef('album_asset.createdAt', '>', 'shared_space_album.createdAt')
      .where('asset.ownerId', '!=', userId)
      .where('asset.deletedAt', 'is', null)
      .where('asset.isOffline', '=', false)
      .where('asset.visibility', 'in', spaceVisibleAssetVisibilities);

    const contributed = db
      .selectFrom('album_space_asset')
      .innerJoin('shared_space_album', (join) =>
        join
          .onRef('shared_space_album.albumId', '=', 'album_space_asset.albumId')
          .onRef('shared_space_album.spaceId', '=', 'album_space_asset.spaceId'),
      )
      .innerJoin('album', (join) =>
        join.onRef('album.id', '=', 'shared_space_album.albumId').on('album.deletedAt', 'is', null),
      )
      .innerJoin('asset', 'asset.id', 'album_space_asset.assetId')
      .select([
        'album_space_asset.assetId as assetId',
        sql<string>`"album_space_asset"."addedById"`.as('actorId'),
        sql<Date>`"album_space_asset"."addedAt"`.as('at'),
      ])
      .where('album_space_asset.spaceId', '=', spaceId)
      .where('shared_space_album.showInTimeline', '=', true)
      .where('album_space_asset.addedAt', '>', since)
      .where('album_space_asset.addedById', 'is not', null)
      .where('album_space_asset.addedById', '!=', userId)
      .where('asset.deletedAt', 'is', null)
      .where('asset.isOffline', '=', false)
      .where('asset.visibility', 'in', spaceVisibleAssetVisibilities);

    return direct.unionAll(albumLinked).unionAll(albumAdded).unionAll(contributed);
  }

  @GenerateSql({ params: [DummyValue.UUID, DummyValue.UUID, DummyValue.DATE] })
  async getUnseenAdditions(spaceId: string, userId: string, since: Date): Promise<SpaceUnseenAdditions> {
    const totals = await this.db
      .selectFrom(this.additions(spaceId, userId, since).as('addition'))
      .select((eb) => [
        eb.fn.count<string>('addition.assetId').distinct().as('count'),
        eb.fn.max('addition.at').as('lastAddedAt'),
      ])
      .executeTakeFirstOrThrow();

    const count = Number(totals.count);
    if (count === 0) {
      return { count: 0, lastAddedAt: null, actors: [], actorCount: 0 };
    }

    const actors = await this.db
      .selectFrom(this.additions(spaceId, userId, since).as('addition'))
      .innerJoin('user', (join) => join.onRef('user.id', '=', 'addition.actorId').on('user.deletedAt', 'is', null))
      .select(['user.id', 'user.name', 'user.email', (eb) => eb.fn.max('addition.at').as('lastAt')])
      .groupBy(['user.id', 'user.name', 'user.email'])
      .orderBy('lastAt', 'desc')
      .orderBy('user.id')
      .execute();

    return {
      count,
      // Postgres keeps microseconds and a Date only milliseconds: round up, or the newest addition counts again.
      lastAddedAt: totals.lastAddedAt ? new Date(new Date(totals.lastAddedAt).getTime() + 1) : null,
      actors: actors.map(({ id, name, email }) => ({ id, name: name || email })),
      actorCount: actors.length,
    };
  }

  /**
  Moves the member's watermark from `previous` to `to`, only if nobody moved it meanwhile; true when this call moved
  it. Two passes over the same space can then not both notify the same additions.
  */
  @GenerateSql({ params: [DummyValue.UUID, DummyValue.UUID, DummyValue.DATE, DummyValue.DATE] })
  async advanceNotifiedUpTo(spaceId: string, userId: string, previous: Date | null, to: Date): Promise<boolean> {
    const result = await this.db
      .updateTable('shared_space_member')
      .set({ notifiedUpTo: to })
      .where('spaceId', '=', spaceId)
      .where('userId', '=', userId)
      .where((eb) => (previous ? eb('notifiedUpTo', '=', previous) : eb('notifiedUpTo', 'is', null)))
      .executeTakeFirst();
    return Number(result.numUpdatedRows) > 0;
  }

  /**
  Marks the users' unread Gallery rows about the space read (only those of `kinds` when given). Rows are never
  deleted here, so the phones withdraw what they showed.
  */
  @GenerateSql({ params: [[DummyValue.UUID], DummyValue.UUID, ['spaceNewAssets']] })
  async markSpaceRowsRead(userIds: string[], spaceId: string, kinds?: string[]): Promise<void> {
    if (userIds.length === 0) {
      return;
    }
    let query = this.db
      .updateTable('notification')
      .set({ readAt: sql`now()` })
      .where('userId', 'in', userIds)
      .where('readAt', 'is', null)
      .where('deletedAt', 'is', null)
      .where(sql<string>`"data"->'gallery'->>'spaceId'`, '=', spaceId);
    if (kinds) {
      query = query.where(sql<string>`"data"->'gallery'->>'kind'`, 'in', kinds);
    }
    await query.execute();
  }
}
