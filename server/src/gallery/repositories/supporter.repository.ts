import { Injectable } from '@nestjs/common';
import { Kysely, sql, type Insertable, type Selectable, type Updateable } from 'kysely';
import { InjectKysely } from 'nestjs-kysely';
import { DummyValue, GenerateSql } from 'src/decorators.js';
import { DB } from 'src/schema/index.js';
import type { SupporterViewTable } from 'src/schema/tables/supporter-view.table.js';
import { asUuid } from 'src/utils/database.js';

export type SupporterView = Selectable<SupporterViewTable>;

// specs/2026-12-21-supporter-program-design.md, "Gallery data".
@Injectable()
export class SupporterRepository {
  constructor(@InjectKysely() private db: Kysely<DB>) {}

  @GenerateSql()
  getKeys() {
    return this.db.selectFrom('supporter_key').select(['keyId', 'key', 'userId']).orderBy('redeemedAt').execute();
  }

  /** Inserts a key once; returns false when this Gallery already has it. */
  @GenerateSql({ params: [{ keyId: 'ABC', key: 'GS1-', userId: DummyValue.UUID }] })
  async insertKey(value: { keyId: string; key: string; userId: string | null }): Promise<boolean> {
    const row = await this.db
      .insertInto('supporter_key')
      .values(value)
      .onConflict((oc) => oc.column('keyId').doNothing())
      .returning('keyId')
      .executeTakeFirst();
    return !!row;
  }

  @GenerateSql({ params: [DummyValue.UUID] })
  getView(userId: string): Promise<SupporterView | undefined> {
    // A `date` column comes back from the driver as a Date; the service compares it with today's 'YYYY-MM-DD'.
    return this.db
      .selectFrom('supporter_view')
      .select([
        'userId',
        'firstSeenAt',
        'notNowAt',
        'design',
        'flower',
        sql<string | null>`"lastOpenedDay"::text`.as('lastOpenedDay'),
        'lastNudgeAt',
        'gaveSmall',
      ])
      .where('userId', '=', asUuid(userId))
      .executeTakeFirst();
  }

  @GenerateSql({ params: [{ userId: DummyValue.UUID, firstSeenAt: DummyValue.DATE, design: 'A', flower: 0 }] })
  async createView(value: Insertable<SupporterViewTable>): Promise<SupporterView> {
    await this.db
      .insertInto('supporter_view')
      .values(value)
      .onConflict((oc) => oc.column('userId').doNothing())
      .execute();
    return (await this.getView(value.userId))!;
  }

  @GenerateSql({ params: [DummyValue.UUID, { notNowAt: DummyValue.DATE }] })
  async updateView(userId: string, patch: Updateable<SupporterViewTable>): Promise<void> {
    await this.db.updateTable('supporter_view').set(patch).where('userId', '=', asUuid(userId)).execute();
  }
}
