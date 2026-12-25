import { Injectable } from '@nestjs/common';
import { Kysely } from 'kysely';
import { InjectKysely } from 'nestjs-kysely';
import { DummyValue, GenerateSql } from 'src/decorators.js';
import { FilmStatus } from 'src/enum.js';
import { DB } from 'src/schema/index.js';
import { asUuid } from 'src/utils/database.js';

@Injectable()
export class FilmRepository {
  constructor(@InjectKysely() private db: Kysely<DB>) {}

  @GenerateSql({ params: [DummyValue.UUID, DummyValue.STRING] })
  create(ownerId: string, title: string) {
    return this.db.insertInto('film').values({ ownerId, title }).returningAll().executeTakeFirstOrThrow();
  }

  @GenerateSql({ params: [DummyValue.UUID, DummyValue.DATE] })
  getAll(ownerId: string, since: Date) {
    return this.db
      .selectFrom('film')
      .selectAll()
      .where('ownerId', '=', asUuid(ownerId))
      .where('createdAt', '>=', since)
      .orderBy('createdAt', 'desc')
      .orderBy('id')
      .execute();
  }

  @GenerateSql({ params: [DummyValue.UUID] })
  get(id: string) {
    return this.db.selectFrom('film').selectAll().where('id', '=', asUuid(id)).executeTakeFirst();
  }

  @GenerateSql({ params: [DummyValue.UUID, { status: FilmStatus.Ready, assetId: DummyValue.UUID }] })
  async update(id: string, values: { status: FilmStatus; assetId?: string }) {
    await this.db.updateTable('film').set(values).where('id', '=', asUuid(id)).execute();
  }

  /** One that is there stays: it keeps the film out of what the rules suggest. */
  @GenerateSql({ params: [DummyValue.UUID, DummyValue.DATE] })
  deleteBefore(ownerId: string, date: Date) {
    return this.db
      .deleteFrom('film')
      .where('ownerId', '=', asUuid(ownerId))
      .where('createdAt', '<', date)
      .where('assetId', 'is', null)
      .returning('id')
      .execute();
  }
}
