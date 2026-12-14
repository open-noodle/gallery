import { Injectable } from '@nestjs/common';
import { Kysely, sql } from 'kysely';
import { InjectKysely } from 'nestjs-kysely';
import { DummyValue, GenerateSql } from 'src/decorators.js';
import { NotificationDevicePermission, NotificationDevicePlatform } from 'src/enum.js';
import { DB } from 'src/schema/index.js';

// Mobile notification devices and per-user settings (specs/2026-12-14-mobile-notifications-design.md, "Server storage").
@Injectable()
export class NotificationSettingsRepository {
  constructor(@InjectKysely() private db: Kysely<DB>) {}

  /** Records the session's device, or refreshes its platform, permission and lastSeenAt. registeredAt stays. */
  @GenerateSql({ params: [DummyValue.UUID, NotificationDevicePlatform.Ios, NotificationDevicePermission.Allowed] })
  checkIn(sessionId: string, platform: NotificationDevicePlatform, permission: NotificationDevicePermission) {
    return this.db
      .insertInto('notification_device')
      .values({ sessionId, platform, permission })
      .onConflict((oc) => oc.column('sessionId').doUpdateSet({ platform, permission, lastSeenAt: sql`now()` }))
      .returning(['registeredAt'])
      .executeTakeFirstOrThrow();
  }

  /** Whether one of the user's sessions has a device that allows notifications and checked in since `since`. */
  @GenerateSql({ params: [DummyValue.UUID, DummyValue.DATE] })
  async hasEligibleDevice(userId: string, since: Date): Promise<boolean> {
    const row = await this.db
      .selectFrom('notification_device')
      .innerJoin('session', 'session.id', 'notification_device.sessionId')
      .select('notification_device.sessionId')
      .where('session.userId', '=', userId)
      .where('notification_device.permission', 'in', [
        NotificationDevicePermission.Allowed,
        NotificationDevicePermission.Provisional,
      ])
      .where('notification_device.lastSeenAt', '>=', since)
      .limit(1)
      .executeTakeFirst();
    return !!row;
  }

  @GenerateSql({ params: [DummyValue.UUID] })
  getPreferences(userId: string) {
    return this.db
      .selectFrom('notification_preference')
      .select(['kind', 'value'])
      .where('userId', '=', userId)
      .execute();
  }

  @GenerateSql({ params: [DummyValue.UUID, DummyValue.STRING] })
  async getPreference(userId: string, kind: string): Promise<string | undefined> {
    const row = await this.db
      .selectFrom('notification_preference')
      .select('value')
      .where('userId', '=', userId)
      .where('kind', '=', kind)
      .executeTakeFirst();
    return row?.value;
  }

  /** Stores `upserts` and removes the rows of `deletes` (kinds set back to their default) in one transaction. */
  async updatePreferences(
    userId: string,
    upserts: ReadonlyArray<{ kind: string; value: string }>,
    deletes: readonly string[],
  ): Promise<void> {
    await this.db.transaction().execute(async (trx) => {
      if (deletes.length > 0) {
        await trx
          .deleteFrom('notification_preference')
          .where('userId', '=', userId)
          .where('kind', 'in', deletes)
          .execute();
      }
      if (upserts.length > 0) {
        await trx
          .insertInto('notification_preference')
          .values(upserts.map(({ kind, value }) => ({ userId, kind, value })))
          .onConflict((oc) =>
            oc
              .columns(['userId', 'kind'])
              .doUpdateSet((eb) => ({ value: eb.ref('excluded.value'), updatedAt: sql`now()` })),
          )
          .execute();
      }
    });
  }
}
