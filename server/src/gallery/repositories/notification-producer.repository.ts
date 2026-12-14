import { Injectable } from '@nestjs/common';
import { Kysely, sql } from 'kysely';
import { InjectKysely } from 'nestjs-kysely';
import { DummyValue, GenerateSql } from 'src/decorators.js';
import { AssetVisibility, MemoryType, NotificationDevicePermission } from 'src/enum.js';
import { DB } from 'src/schema/index.js';

export type NotificationState = { watermark: Date | null; data: Record<string, unknown> | null };

/** Gallery rows only: `data.gallery` is an object. Upstream rows keep their data as a JSON string. */
const isGalleryRow = sql<boolean>`jsonb_typeof("notification"."data"->'gallery') = 'object'`;

/** `data.gallery.expiresAt`, or null when it is absent or not an ISO-8601 time (a cast must never fail the job). */
const expiresAt = sql<Date | null>`case when "notification"."data"->'gallery'->>'expiresAt' ~ '^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(\\.\\d+)?(Z|[+-]\\d{2}:?\\d{2})$' then ("notification"."data"->'gallery'->>'expiresAt')::timestamptz end`;

/**
The reads and writes of the daily notification producers (specs/2026-12-14-mobile-notifications-design.md,
"Producers"): who may get rows, the memories a user sees on a day, where each producer left off for a user, and
retention of Gallery rows.
*/
@Injectable()
export class NotificationProducerRepository {
  constructor(@InjectKysely() private db: Kysely<DB>) {}

  /** Users with a phone that allows notifications and checked in since `since` (the eligibility rule). */
  @GenerateSql({ params: [DummyValue.DATE] })
  async getEligibleUserIds(since: Date): Promise<string[]> {
    const rows = await this.db
      .selectFrom('notification_device')
      .innerJoin('session', 'session.id', 'notification_device.sessionId')
      .innerJoin('user', (join) => join.onRef('user.id', '=', 'session.userId').on('user.deletedAt', 'is', null))
      .select('session.userId')
      .distinct()
      .where('notification_device.permission', 'in', [
        NotificationDevicePermission.Allowed,
        NotificationDevicePermission.Provisional,
      ])
      .where('notification_device.lastSeenAt', '>=', since)
      .orderBy('session.userId')
      .execute();
    return rows.map(({ userId }) => userId);
  }

  /**
  The user's own memories that show on the UTC day [dayStart, dayEnd]: shown by the end of the day and not hidden
  before it starts, with the number of their assets still on the timeline. Memories with no such asset, and memories
  that never show (no showAt), are left out.
  */
  @GenerateSql({ params: [DummyValue.UUID, DummyValue.DATE, DummyValue.DATE] })
  async getMemoriesShowingOn(ownerId: string, dayStart: Date, dayEnd: Date) {
    const rows = await this.db
      .selectFrom('memory')
      .innerJoin('memory_asset', 'memory_asset.memoriesId', 'memory.id')
      .innerJoin('asset', 'asset.id', 'memory_asset.assetId')
      .select((eb) => [
        'memory.id',
        'memory.type',
        'memory.data',
        'memory.isSaved',
        'memory.memoryAt',
        'memory.showAt',
        'memory.hideAt',
        eb.fn.count<string>('asset.id').distinct().as('assetCount'),
      ])
      .where('memory.ownerId', '=', ownerId)
      .where('memory.deletedAt', 'is', null)
      .where('memory.showAt', 'is not', null)
      .where('memory.showAt', '<=', dayEnd)
      .where((eb) => eb.or([eb('memory.hideAt', 'is', null), eb('memory.hideAt', '>=', dayStart)]))
      .where('asset.deletedAt', 'is', null)
      .where('asset.visibility', '=', sql.lit(AssetVisibility.Timeline))
      .groupBy('memory.id')
      .execute();

    return rows.map((row) => ({
      id: row.id,
      type: row.type as MemoryType,
      data: row.data as unknown,
      isSaved: row.isSaved,
      memoryAt: row.memoryAt ? new Date(row.memoryAt) : null,
      showAt: new Date(row.showAt!),
      hideAt: row.hideAt ? new Date(row.hideAt) : null,
      assetCount: Number(row.assetCount),
    }));
  }

  @GenerateSql({ params: [DummyValue.UUID, DummyValue.STRING] })
  async getState(userId: string, kind: string): Promise<NotificationState | undefined> {
    const row = await this.db
      .selectFrom('notification_state')
      .select(['watermark', 'data'])
      .where('userId', '=', userId)
      .where('kind', '=', kind)
      .executeTakeFirst();
    return row ? { watermark: row.watermark ? new Date(row.watermark) : null, data: row.data } : undefined;
  }

  /**
  Stores the user's state for `kind`, only if its watermark is still `expected` (absent counts as null); true when
  this call stored it. Two runs on the same day can then not both write a row.
  */
  @GenerateSql({ params: [DummyValue.UUID, DummyValue.STRING, null, { watermark: DummyValue.DATE, data: {} }] })
  async saveState(userId: string, kind: string, expected: Date | null, next: NotificationState): Promise<boolean> {
    const rows = await this.db
      .insertInto('notification_state')
      .values({ userId, kind, watermark: next.watermark, data: next.data })
      .onConflict((oc) =>
        oc
          .columns(['userId', 'kind'])
          .doUpdateSet({ watermark: next.watermark, data: next.data })
          .where(sql<boolean>`"notification_state"."watermark" is not distinct from ${expected}::timestamptz`),
      )
      .returning('userId')
      .execute();
    return rows.length > 0;
  }

  /** Marks the user's unread Gallery rows of `kind` read (a newer one replaces them). */
  @GenerateSql({ params: [DummyValue.UUID, DummyValue.STRING] })
  async markKindRead(userId: string, kind: string): Promise<void> {
    await this.db
      .updateTable('notification')
      .set({ readAt: sql`now()` })
      .where('userId', '=', userId)
      .where('readAt', 'is', null)
      .where('deletedAt', 'is', null)
      .where(isGalleryRow)
      .where(sql<string>`"notification"."data"->'gallery'->>'kind'`, '=', kind)
      .execute();
  }

  /**
  Retention of Gallery rows: read more than `readDays` ago, or unread and past `data.gallery.expiresAt` or created
  more than `unreadDays` ago. Upstream's rows are never touched. Returns how many went.
  */
  @GenerateSql({ params: [DummyValue.DATE, 7, 30] })
  async deleteExpiredGalleryRows(now: Date, readDays: number, unreadDays: number): Promise<number> {
    const readBefore = new Date(now.getTime() - readDays * 24 * 60 * 60 * 1000);
    const createdBefore = new Date(now.getTime() - unreadDays * 24 * 60 * 60 * 1000);
    const result = await this.db
      .deleteFrom('notification')
      .where(isGalleryRow)
      .where((eb) =>
        eb.or([
          eb.and([eb('readAt', 'is not', null), eb('readAt', '<', readBefore)]),
          eb.and([eb('readAt', 'is', null), eb.or([eb('createdAt', '<', createdBefore), eb(expiresAt, '<', now)])]),
        ]),
      )
      .executeTakeFirst();
    return Number(result.numDeletedRows);
  }
}
