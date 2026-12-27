import { Injectable } from '@nestjs/common';
import type {
  ExpressionBuilder,
  InsertQueryBuilder,
  Insertable,
  Kysely,
  QueryCreator,
  Selectable,
  Updateable,
} from 'kysely';
import { InjectKysely } from 'nestjs-kysely';
import { columns } from 'src/database.js';
import {
  Chunked,
  ChunkedArray,
  ChunkedSet,
  DATABASE_PARAMETER_CHUNK_SIZE,
  DummyValue,
  GenerateSql,
} from 'src/decorators.js';
import { assetOwnerTagIds } from 'src/gallery/utils/asset-owner-tags.js';
import { changeAssetTags, getTagSnapshot, holdUnchangedTags } from 'src/gallery/utils/asset-tags.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { DB } from 'src/schema/index.js';
import { TagAssetTable } from 'src/schema/tables/tag-asset.table.js';
import { TagTable } from 'src/schema/tables/tag.table.js';
import { anyUuid, asUuid } from 'src/utils/database.js';
import { sharedWithViewer } from 'src/utils/shared-space-album-scope.js';

@Injectable()
export class TagRepository {
  constructor(
    @InjectKysely() private db: Kysely<DB>,
    private logger: LoggingRepository,
  ) {
    this.logger.setContext(TagRepository.name);
  }

  @GenerateSql({ params: [DummyValue.UUID] })
  get(id: string) {
    return this.db.selectFrom('tag').select(columns.tag).where('id', '=', id).executeTakeFirst();
  }

  @GenerateSql({ params: [DummyValue.UUID, DummyValue.STRING] })
  getByValue(userId: string, value: string) {
    return this.db
      .selectFrom('tag')
      .select(columns.tag)
      .where('userId', '=', userId)
      .where('value', '=', value)
      .executeTakeFirst();
  }

  @GenerateSql({ params: [DummyValue.UUID] })
  async getAssetIdsByTagId(tagId: string): Promise<string[]> {
    const rows = await this.db
      .selectFrom('tag_closure')
      .innerJoin('tag_asset', 'tag_asset.tagId', 'tag_closure.id_descendant')
      .select('tag_asset.assetId')
      .distinct()
      .where('tag_closure.id_ancestor', '=', tagId)
      .execute();

    return rows.map(({ assetId }) => assetId);
  }

  @GenerateSql({ params: [{ userId: DummyValue.UUID, value: DummyValue.STRING, parentId: DummyValue.UUID }] })
  async upsertValue({ userId, value, parentId: _parentId }: { userId: string; value: string; parentId?: string }) {
    const parentId = _parentId ?? null;
    return this.insertTagWithClosures((db) =>
      db
        .insertInto('tag')
        .values({ userId, value, parentId })
        .onConflict((oc) => oc.columns(['userId', 'value']).doUpdateSet({ parentId }))
        .returningAll(),
    );
  }

  @GenerateSql({ params: [DummyValue.UUID] })
  getAll(userId: string) {
    return this.db
      .selectFrom('tag')
      .select([...columns.tag, 'tag.userId'])
      .where((eb) => this.ownedOrSpaceAccessible(eb, userId))
      .orderBy('value')
      .execute();
  }

  // The tag explorer lists tags for assets a user can actually see: their own tags, plus tags on any
  // asset shared with them through a space they are a member of (issue #647).
  private ownedOrSpaceAccessible(eb: ExpressionBuilder<DB, 'tag'>, userId: string) {
    return eb.or([
      eb('tag.userId', '=', asUuid(userId)),
      eb.exists(
        eb
          .selectFrom('tag_asset')
          .innerJoin('asset', 'asset.id', 'tag_asset.assetId')
          .whereRef('tag_asset.tagId', '=', 'tag.id')
          .where((eb) => sharedWithViewer(eb, { scope: { memberUserId: userId }, albumTimelineGate: 'none' })),
      ),
    ]);
  }

  @GenerateSql({ params: [[DummyValue.UUID]] })
  getIdsForAssets(assetIds: string[]) {
    return this.db
      .selectFrom('tag_asset')
      .select('tagId')
      .select((eb) => eb.fn.agg<string[]>('array_agg', ['assetId']).as('assetIds'))
      .where('assetId', 'in', assetIds)
      .groupBy('tagId')
      .execute();
  }

  @GenerateSql({ params: [{ userId: DummyValue.UUID, color: DummyValue.STRING, value: DummyValue.STRING }] })
  create(tag: Insertable<TagTable>) {
    return this.insertTagWithClosures((db) => db.insertInto('tag').values(tag).returningAll());
  }

  @GenerateSql({ params: [DummyValue.UUID, { value: DummyValue.STRING, color: DummyValue.STRING }] })
  async update(id: string, dto: Updateable<TagTable>) {
    return this.db.transaction().execute(async (tx) => {
      // Get previous tag value for reference if the current update contains a new value
      const previousTag =
        dto.value === undefined
          ? undefined
          : await tx.selectFrom('tag').select('value').where('id', '=', id).executeTakeFirst();

      // Perform main tag update
      const updated = await tx
        .updateTable('tag')
        .set(dto)
        .where('id', '=', id)
        .returningAll()
        .executeTakeFirstOrThrow();

      // Check if value has changed, trigger value updates on all children if so
      if (previousTag && dto.value !== previousTag.value) {
        await tx
          // Use a recursive cte to get all levels of nested child tags that need to be updated
          .withRecursive('descendants(id, value)', (qb) => {
            const directChildren = qb
              .selectFrom('tag as child')
              .select((eb) => [
                'child.id as id',
                eb
                  .fn<string>('concat', [
                    eb.cast<string>(eb.val(updated.value), 'text'),
                    eb.cast<string>(eb.val('/'), 'text'),
                    eb.fn<string>('regexp_replace', ['child.value', eb.val('^.*/'), eb.val('')]),
                  ])
                  .as('value'),
              ])
              .where('child.parentId', '=', id);

            const nestedChildren = qb
              .selectFrom('tag as child')
              .innerJoin('descendants as parent', 'parent.id', 'child.parentId')
              .select((eb) => [
                'child.id as id',
                eb
                  .fn<string>('concat', [
                    'parent.value',
                    eb.cast<string>(eb.val('/'), 'text'),
                    eb.fn<string>('regexp_replace', ['child.value', eb.val('^.*/'), eb.val('')]),
                  ])
                  .as('value'),
              ]);

            return directChildren.unionAll(nestedChildren);
          })
          .updateTable('tag')
          .from('descendants')
          .set((eb) => ({
            value: eb.ref('descendants.value'),
          }))
          .whereRef('tag.id', '=', 'descendants.id')
          .execute();
      }
      return updated;
    });
  }

  @GenerateSql({ params: [DummyValue.UUID] })
  async delete(id: string) {
    await this.db.deleteFrom('tag').where('id', '=', id).execute();
  }

  @ChunkedSet({ paramIndex: 1 })
  @GenerateSql({ params: [DummyValue.UUID, [DummyValue.UUID]] })
  async getAssetIds(tagId: string, assetIds: string[]): Promise<Set<string>> {
    if (assetIds.length === 0) {
      return new Set();
    }

    const results = await this.db
      .selectFrom('tag_asset')
      .select(['assetId as assetId'])
      .where('tagId', '=', tagId)
      .where('assetId', 'in', assetIds)
      .execute();

    return new Set(results.map(({ assetId }) => assetId));
  }

  @GenerateSql({ params: [DummyValue.UUID, [DummyValue.UUID]] })
  @Chunked({ paramIndex: 1 })
  async addAssetIds(tagId: string, assetIds: string[]): Promise<void> {
    if (assetIds.length === 0) {
      return;
    }

    await changeAssetTags(this.db, { tagIds: [tagId], assetIds }, (tx) =>
      tx
        .insertInto('tag_asset')
        .values(assetIds.map((assetId) => ({ tagId, assetId })))
        .returning('assetId')
        .execute(),
    );
  }

  @GenerateSql({ params: [DummyValue.UUID, [DummyValue.UUID]] })
  @Chunked({ paramIndex: 1 })
  async removeAssetIds(tagId: string, assetIds: string[]): Promise<void> {
    if (assetIds.length === 0) {
      return;
    }

    await changeAssetTags(this.db, { tagIds: [tagId], assetIds }, (tx) =>
      tx
        .deleteFrom('tag_asset')
        .where('tagId', '=', tagId)
        .where('assetId', 'in', assetIds)
        .returning('assetId')
        .execute(),
    );
  }

  @GenerateSql({ params: [[{ assetId: DummyValue.UUID, tagId: DummyValue.UUID }]] })
  @ChunkedArray({ chunkSize: DATABASE_PARAMETER_CHUNK_SIZE / 2 })
  upsertAssetIds(items: Insertable<TagAssetTable>[]) {
    if (items.length === 0) {
      return Promise.resolve([]);
    }

    const tagIds = items.map(({ tagId }) => tagId);
    const assetIds = items.map(({ assetId }) => assetId);
    return changeAssetTags(this.db, { tagIds, assetIds }, (tx) =>
      tx
        .insertInto('tag_asset')
        .values(items)
        .onConflict((oc) => oc.doNothing())
        .returningAll()
        .execute(),
    );
  }

  @GenerateSql({ params: [[DummyValue.UUID], [DummyValue.UUID]] })
  deleteAssetIds(tagIds: string[], assetIds: string[]) {
    if (tagIds.length === 0 || assetIds.length === 0) {
      return Promise.resolve([]);
    }

    return changeAssetTags(this.db, { tagIds, assetIds }, (tx) =>
      tx
        .deleteFrom('tag_asset')
        .where('tagId', '=', anyUuid(tagIds))
        .where('assetId', '=', anyUuid(assetIds))
        .returningAll()
        .execute(),
    );
  }

  @GenerateSql({ params: [DummyValue.UUID, [DummyValue.UUID]] })
  @Chunked({ paramIndex: 1 })
  replaceAssetTags(assetId: string, tagIds: string[], readTags?: string[] | null) {
    return this.db.transaction().execute(async (tx) => {
      // Gallery (#1552): the tags changed after the caller read them, and that change has written its own rows
      if (readTags !== undefined && !(await holdUnchangedTags(tx, assetId, readTags))) {
        return;
      }

      // gallery-fork (#992): replace only the owner's tags; a space editor's tag on the asset stays
      await tx
        .deleteFrom('tag_asset')
        .where('assetId', '=', assetId)
        .where('tagId', 'in', assetOwnerTagIds(assetId))
        .execute();

      if (tagIds.length === 0) {
        return;
      }

      return tx
        .insertInto('tag_asset')
        .values(tagIds.map((tagId) => ({ tagId, assetId })))
        .onConflict((oc) => oc.doNothing())
        .returningAll()
        .execute();
    });
  }

  /** Gallery (#1552): see TagSnapshot */
  getSnapshot(assetId: string) {
    return getTagSnapshot(this.db, assetId);
  }

  async deleteEmptyTags() {
    const result = await this.db
      .deleteFrom('tag')
      .where(({ not, exists, selectFrom }) =>
        not(
          exists(
            selectFrom('tag_closure')
              .whereRef('tag.id', '=', 'tag_closure.id_ancestor')
              .innerJoin('tag_asset', 'tag_closure.id_descendant', 'tag_asset.tagId'),
          ),
        ),
      )
      .executeTakeFirst();

    const deletedRows = Number(result.numDeletedRows);
    if (deletedRows > 0) {
      this.logger.log(`Deleted ${deletedRows} empty tags`);
    }
  }

  insertTagWithClosures(insertTag: (db: QueryCreator<DB>) => InsertQueryBuilder<DB, 'tag', Selectable<TagTable>>) {
    return this.db
      .with('created_tag', insertTag)
      .with('created_tag_closures', (db) =>
        db
          .insertInto('tag_closure')
          .columns(['id_ancestor', 'id_descendant'])
          .expression((eb) =>
            eb
              .selectFrom('created_tag')
              .select(['created_tag.id as id_ancestor', 'created_tag.id as id_descendant'])
              .unionAll(
                eb
                  .selectFrom('created_tag')
                  .innerJoin('tag_closure', 'tag_closure.id_descendant', 'created_tag.parentId')
                  .select(['tag_closure.id_ancestor', 'created_tag.id as id_descendant']),
              ),
          )
          .onConflict((oc) => oc.doNothing()),
      )
      .selectFrom('created_tag')
      .selectAll()
      .executeTakeFirstOrThrow();
  }
}
