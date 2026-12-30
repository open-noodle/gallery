import { Injectable } from '@nestjs/common';
import type { Insertable, Kysely } from 'kysely';
import { InjectKysely } from 'nestjs-kysely';
import { ChunkedArray, DATABASE_PARAMETER_CHUNK_SIZE, DummyValue, GenerateSql } from 'src/decorators.js';
import { DB } from 'src/schema/index.js';
import { AlbumTagTable } from 'src/schema/tables/album-tag.table.js';
import { anyUuid, asUuid } from 'src/utils/database.js';

/** Tags on albums (specs/2026-12-30-album-tags-design.md). */
@Injectable()
export class AlbumTagRepository {
  constructor(@InjectKysely() private db: Kysely<DB>) {}

  /** Every tag of the user's that is on an album, with those albums. A parent is not listed for its children's. */
  @GenerateSql({ params: [DummyValue.UUID] })
  getAll(userId: string) {
    return this.db
      .selectFrom('album_tag')
      .innerJoin('tag', 'tag.id', 'album_tag.tagId')
      .select('album_tag.tagId')
      .select((eb) => eb.fn.agg<string[]>('array_agg', ['album_tag.albumId']).as('albumIds'))
      .where('tag.userId', '=', asUuid(userId))
      .groupBy('album_tag.tagId')
      .execute();
  }

  @GenerateSql({ params: [[{ albumId: DummyValue.UUID, tagId: DummyValue.UUID }]] })
  @ChunkedArray({ chunkSize: DATABASE_PARAMETER_CHUNK_SIZE / 2 })
  upsert(items: Insertable<AlbumTagTable>[]) {
    if (items.length === 0) {
      return Promise.resolve([]);
    }

    return this.db
      .insertInto('album_tag')
      .values(items)
      .onConflict((oc) => oc.doNothing())
      .returningAll()
      .execute();
  }

  @GenerateSql({ params: [[DummyValue.UUID], [DummyValue.UUID]] })
  delete(tagIds: string[], albumIds: string[]) {
    if (tagIds.length === 0 || albumIds.length === 0) {
      return Promise.resolve([]);
    }

    return this.db
      .deleteFrom('album_tag')
      .where('tagId', '=', anyUuid(tagIds))
      .where('albumId', '=', anyUuid(albumIds))
      .returningAll()
      .execute();
  }
}
