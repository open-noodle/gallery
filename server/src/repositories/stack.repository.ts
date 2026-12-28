import { Injectable } from '@nestjs/common';
import type { ExpressionBuilder, Insertable, Kysely, Updateable } from 'kysely';
import { jsonArrayFrom } from 'kysely/helpers/postgres';
import { InjectKysely } from 'nestjs-kysely';
import { columns } from 'src/database.js';
import { DummyValue, GenerateSql } from 'src/decorators.js';
import { notPrivateFor, type PrivateViewer } from 'src/gallery/utils/asset-private.js';
import { projectedDuration } from 'src/gallery/utils/projected-duration.js';
import {
  shownStack,
  shownStacks,
  stackHoldingAsset,
  stackPrivateFlags,
  stackShownBy,
} from 'src/gallery/utils/stack-stand-in.js';
import { DB } from 'src/schema/index.js';
import { StackTable } from 'src/schema/tables/stack.table.js';
import { asUuid, withDefaultVisibility } from 'src/utils/database.js';
import { favoriteExistsFor } from 'src/utils/favorite.js';

export interface StackSearch {
  ownerId: string;
  primaryAssetId?: string;
}

// #763: authUserId is the CALLER's id, threaded from stack.service.ts (search/create/update/
// getById are all owner-only — see AccessRepository's StackAccess.checkOwnerAccess — so the
// caller and the stack's ownerId are always the same user; still passed explicitly rather than
// read off the entity, per the slice 1 caller-id convention). Optional and only used to project
// `isFavoriteForUser` onto each stack asset for mapAsset (via stack.dto.ts's mapStack).
// Private mode: `privateViewer` (absent: nobody) leaves out the children the viewer may not see.
const withAssets = (
  eb: ExpressionBuilder<DB, 'stack'>,
  withTags = false,
  authUserId?: string,
  privateViewer?: PrivateViewer,
) => {
  return jsonArrayFrom(
    eb
      .selectFrom('asset')
      .selectAll('asset')
      .select(projectedDuration)
      .innerJoinLateral(
        (eb) =>
          eb
            .selectFrom('asset_exif')
            .select(columns.exif)
            .whereRef('asset_exif.assetId', '=', 'asset.id')
            .as('exifInfo'),
        (join) => join.onTrue(),
      )
      .$if(withTags, (eb) =>
        eb.select((eb) =>
          jsonArrayFrom(
            eb
              .selectFrom('tag')
              .select(columns.tag)
              .innerJoin('tag_asset', 'tag.id', 'tag_asset.tagId')
              .whereRef('tag_asset.assetId', '=', 'asset.id'),
          ).as('tags'),
        ),
      )
      .select((eb) => eb.fn.toJson('exifInfo').as('exifInfo'))
      // #763: the `eb` here is scoped to `DB & { exifInfo: ... }` (the innerJoinLateral above),
      // which Kysely's ExpressionBuilder generics don't consider assignable to the plain
      // `ExpressionBuilder<DB, keyof DB>` favoriteExistsFor expects, even though the
      // 'asset_favorite' table it queries is unaffected by the extra lateral join in scope. Safe
      // cast (same mechanism as asset.repository.ts's getTimeBucket).
      .$if(!!authUserId, (qb) =>
        qb.select((eb) =>
          favoriteExistsFor(eb as unknown as ExpressionBuilder<DB, keyof DB>, authUserId!).as('isFavoriteForUser'),
        ),
      )
      .where('asset.deletedAt', 'is', null)
      .whereRef('asset.stackId', '=', 'stack.id')
      .where((eb) => notPrivateFor(eb as unknown as ExpressionBuilder<DB, keyof DB>, privateViewer))
      .$call(withDefaultVisibility)
      .orderBy('asset.fileCreatedAt', 'asc'),
  ).as('assets');
};

@Injectable()
export class StackRepository {
  constructor(@InjectKysely() private db: Kysely<DB>) {}

  @GenerateSql(
    { params: [{ ownerId: DummyValue.UUID }] },
    { name: 'with authUserId', params: [{ ownerId: DummyValue.UUID }, DummyValue.UUID] },
  )
  search(query: StackSearch, authUserId?: string, privateViewer?: PrivateViewer) {
    return (
      this.db
        .selectFrom('stack')
        .selectAll('stack')
        .select((eb) => withAssets(eb, false, authUserId, privateViewer))
        .where('stack.ownerId', '=', query.ownerId)
        // Private mode: a stand-in primary for a viewer who can't see the stored one (stack-stand-in.ts).
        .select((eb) => stackPrivateFlags(eb, privateViewer))
        .$if(!!query.primaryAssetId, (qb) => qb.where((eb) => stackHoldingAsset(eb, query.primaryAssetId!)))
        .execute()
        .then((stacks) => shownStacks(stacks, query.primaryAssetId))
    );
  }

  async create(
    entity: Omit<Insertable<StackTable>, 'primaryAssetId'>,
    assetIds: string[],
    authUserId?: string,
    privateViewer?: PrivateViewer,
  ) {
    return this.db.transaction().execute(async (tx) => {
      const stacks = await tx
        .selectFrom('stack')
        .where('stack.ownerId', '=', entity.ownerId)
        // Private mode: a stack is picked by the primary the caller is shown, a stand-in when the stored one is hidden.
        .where((eb) => stackShownBy(eb, assetIds, privateViewer))
        .select('stack.id')
        .select((eb) =>
          jsonArrayFrom(
            eb
              .selectFrom('asset')
              .select('asset.id')
              .whereRef('asset.stackId', '=', 'stack.id')
              .where('asset.deletedAt', 'is', null),
          ).as('assets'),
        )
        .execute();

      const uniqueIds = new Set<string>(assetIds);

      // children
      for (const stack of stacks) {
        if (stack.assets && stack.assets.length > 0) {
          for (const asset of stack.assets) {
            uniqueIds.add(asset.id);
          }
        }
      }

      if (stacks.length > 0) {
        await tx
          .deleteFrom('stack')
          .where(
            'id',
            'in',
            stacks.map((stack) => stack.id),
          )
          .execute();
      }

      const newRecord = await tx
        .insertInto('stack')
        .values({ ...entity, primaryAssetId: assetIds[0] })
        .returning('id')
        .executeTakeFirstOrThrow();

      await tx
        .updateTable('asset')
        .set({
          stackId: newRecord.id,
          updatedAt: new Date(),
        })
        .where('id', 'in', [...uniqueIds])
        .execute();

      return tx
        .selectFrom('stack')
        .selectAll('stack')
        .select((eb) => withAssets(eb, false, authUserId, privateViewer))
        .where('id', '=', newRecord.id)
        .executeTakeFirstOrThrow();
    });
  }

  @GenerateSql({ params: [DummyValue.UUID] })
  async delete(id: string): Promise<void> {
    await this.db.deleteFrom('stack').where('id', '=', asUuid(id)).execute();
  }

  async deleteAll(ids: string[]): Promise<void> {
    await this.db.deleteFrom('stack').where('id', 'in', ids).execute();
  }

  update(id: string, entity: Updateable<StackTable>, authUserId?: string, privateViewer?: PrivateViewer) {
    return this.db
      .updateTable('stack')
      .set(entity)
      .where('id', '=', asUuid(id))
      .returningAll('stack')
      .returning((eb) => withAssets(eb, true, authUserId, privateViewer))
      .returning((eb) => stackPrivateFlags(eb, privateViewer))
      .executeTakeFirstOrThrow()
      .then((stack) => shownStack(stack) ?? stack);
  }

  @GenerateSql({ params: [DummyValue.UUID] }, { name: 'with authUserId', params: [DummyValue.UUID, DummyValue.UUID] })
  getById(id: string, authUserId?: string, privateViewer?: PrivateViewer) {
    return this.db
      .selectFrom('stack')
      .selectAll()
      .select((eb) => withAssets(eb, true, authUserId, privateViewer))
      .select((eb) => stackPrivateFlags(eb, privateViewer))
      .where('id', '=', asUuid(id))
      .executeTakeFirst()
      .then((stack) => shownStack(stack));
  }

  @GenerateSql({ params: [DummyValue.UUID, DummyValue.UUID] })
  getForAssetRemoval(assetId: string) {
    return this.db
      .selectFrom('asset')
      .leftJoin('stack', 'stack.id', 'asset.stackId')
      .select(['stackId as id', 'stack.primaryAssetId'])
      .where('asset.id', '=', assetId)
      .executeTakeFirst();
  }

  @GenerateSql({ params: [{ sourceId: DummyValue.UUID, targetId: DummyValue.UUID }] })
  merge({ sourceId, targetId }: { sourceId: string; targetId: string }) {
    return this.db.updateTable('asset').set({ stackId: targetId }).where('asset.stackId', '=', sourceId).execute();
  }
}
