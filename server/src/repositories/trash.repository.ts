import type { Kysely } from 'kysely';
import { InjectKysely } from 'nestjs-kysely';
import { DummyValue, GenerateSql } from 'src/decorators.js';
import { AssetStatus } from 'src/enum.js';
import type { PrivateViewer } from 'src/gallery/utils/asset-private.js';
import { notPrivateWhere } from 'src/gallery/utils/private-where.js';
import { DB } from 'src/schema/index.js';

export class TrashRepository {
  constructor(@InjectKysely() private db: Kysely<DB>) {}

  getDeletedIds(): AsyncIterableIterator<{ id: string }> {
    return this.db.selectFrom('asset').select(['id']).where('status', '=', AssetStatus.Deleted).stream();
  }

  // Private mode: restore and empty act only on what the trash shows; a locked owner's private photos stay.
  @GenerateSql(
    { params: [DummyValue.UUID] },
    { name: 'with privateViewer', params: [DummyValue.UUID, { userId: DummyValue.UUID, sessionId: DummyValue.UUID }] },
  )
  async restore(userId: string, privateViewer?: PrivateViewer): Promise<number> {
    const { numUpdatedRows } = await this.db
      .updateTable('asset')
      .where('ownerId', '=', userId)
      .where('status', '=', AssetStatus.Trashed)
      .where(notPrivateWhere(privateViewer))
      .set({ status: AssetStatus.Active, deletedAt: null })
      .executeTakeFirst();

    return Number(numUpdatedRows);
  }

  @GenerateSql(
    { params: [DummyValue.UUID] },
    { name: 'with privateViewer', params: [DummyValue.UUID, { userId: DummyValue.UUID, sessionId: DummyValue.UUID }] },
  )
  async empty(userId: string, privateViewer?: PrivateViewer): Promise<number> {
    const { numUpdatedRows } = await this.db
      .updateTable('asset')
      .where('ownerId', '=', userId)
      .where('status', '=', AssetStatus.Trashed)
      .where(notPrivateWhere(privateViewer))
      .set({ status: AssetStatus.Deleted })
      .executeTakeFirst();

    return Number(numUpdatedRows);
  }

  @GenerateSql({ params: [[DummyValue.UUID]] })
  async restoreAll(ids: string[]): Promise<number> {
    if (ids.length === 0) {
      return 0;
    }

    const { numUpdatedRows } = await this.db
      .updateTable('asset')
      .where('status', '=', AssetStatus.Trashed)
      .where('id', 'in', ids)
      .set({ status: AssetStatus.Active, deletedAt: null })
      .executeTakeFirst();

    return Number(numUpdatedRows);
  }
}
