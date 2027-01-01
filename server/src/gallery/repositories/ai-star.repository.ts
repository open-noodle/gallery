import { Injectable } from '@nestjs/common';
import { Kysely, sql } from 'kysely';
import { InjectKysely } from 'nestjs-kysely';
import { Chunked, ChunkedSet, DummyValue, GenerateSql } from 'src/decorators.js';
import { DB } from 'src/schema/index.js';
import { anyUuid } from 'src/utils/database.js';

// AI stars (specs/2026-12-27-ai-stars-design.md): one row per asset with a star.
@Injectable()
export class AiStarRepository {
  constructor(@InjectKysely() private db: Kysely<DB>) {}

  /**
  Setting a star twice is a no-op. The assets that change are touched in the same statement, so they are synced to the
  apps again (`SyncAssetV2.isAiStarred`) on every way the asset reaches a viewer: own, partner, album, space, library.
  */
  @GenerateSql({ params: [[DummyValue.UUID]] })
  @Chunked()
  async addAll(assetIds: string[]): Promise<void> {
    if (assetIds.length === 0) {
      return;
    }

    await this.db
      .with('starred', (db) =>
        db
          .insertInto('asset_ai_star')
          .expression(db.selectFrom('asset').select('asset.id').where('asset.id', '=', anyUuid(assetIds)))
          .columns(['assetId'])
          .onConflict((oc) => oc.doNothing())
          .returning('asset_ai_star.assetId'),
      )
      .updateTable('asset')
      .set({ updatedAt: sql`clock_timestamp()` })
      .where('asset.id', 'in', (eb) => eb.selectFrom('starred').select('starred.assetId'))
      .execute();
  }

  @GenerateSql({ params: [[DummyValue.UUID]] })
  @Chunked()
  async removeAll(assetIds: string[]): Promise<void> {
    await this.db
      .with('cleared', (db) =>
        db
          .deleteFrom('asset_ai_star')
          .where('asset_ai_star.assetId', '=', anyUuid(assetIds))
          .returning('asset_ai_star.assetId'),
      )
      .updateTable('asset')
      .set({ updatedAt: sql`clock_timestamp()` })
      .where('asset.id', 'in', (eb) => eb.selectFrom('cleared').select('cleared.assetId'))
      .execute();
  }

  /** Those of `assetIds` that have a star. */
  @GenerateSql({ params: [[DummyValue.UUID]] })
  @ChunkedSet()
  async getStarred(assetIds: string[]): Promise<Set<string>> {
    const rows = await this.db
      .selectFrom('asset_ai_star')
      .select('assetId')
      .where('assetId', '=', anyUuid(assetIds))
      .execute();
    return new Set(rows.map(({ assetId }) => assetId));
  }
}
