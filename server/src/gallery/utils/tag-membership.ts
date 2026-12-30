import { Kysely, Selectable, sql, Transaction } from 'kysely';
import { DATABASE_PARAMETER_CHUNK_SIZE } from 'src/decorators.js';
import { assetOwnerTagIds } from 'src/gallery/utils/asset-owner-tags.js';
import { DB } from 'src/schema/index.js';
import { TagAssetTable } from 'src/schema/tables/tag-asset.table.js';
import { anyUuid } from 'src/utils/database.js';

// Publish membership changes through the native asset update cursor. Do not
// advance the cursor when an idempotent insert/delete changes no memberships.
export const touchTagAssets = async (db: Kysely<DB>, rows: { assetId: string }[]) => {
  const ids = [...new Set(rows.map(({ assetId }) => assetId))];
  if (ids.length > 0) {
    await db.updateTable('asset').set({ updatedAt: sql`clock_timestamp()` }).where('id', '=', anyUuid(ids)).execute();
  }
};

export const withTagMembershipChange = <T extends { assetId: string }>(
  db: Kysely<DB>,
  change: (tx: Transaction<DB>) => Promise<T[]>,
) =>
  db.transaction().execute(async (tx) => {
    const changed = await change(tx);
    await touchTagAssets(tx, changed);
    return changed;
  });

export const affectedTagAssets = (db: Kysely<DB>, tagId: string) =>
  db
    .selectFrom('tag_closure')
    .innerJoin('tag_asset', 'tag_asset.tagId', 'tag_closure.id_descendant')
    .select('tag_asset.assetId')
    .distinct()
    .where('tag_closure.id_ancestor', '=', tagId)
    .execute();

// Metadata extraction owns file keywords; the classifier owns Auto/*.
// Space editors' memberships are also independent of an owner's metadata.
// Apply the set difference in one transaction so repeated refreshes are no-ops.
export const replaceOwnerTagMemberships = (
  db: Kysely<DB>,
  assetId: string,
  tagIds: string[],
  preserveAuto = false,
) =>
  db.transaction().execute(async (tx) => {
    let obsolete = tx
      .deleteFrom('tag_asset')
      .where('assetId', '=', assetId)
      .where('tagId', 'in', assetOwnerTagIds(assetId));
    if (preserveAuto) {
      obsolete = obsolete.where('tagId', 'in', (eb) =>
        eb.selectFrom('tag').select('id').where('value', 'not like', 'Auto/%'),
      );
    }
    if (tagIds.length > 0) {
      obsolete = obsolete.where((eb) => eb.not(eb('tagId', '=', anyUuid(tagIds))));
    }
    const removed = await obsolete.returningAll().execute();
    const added: Selectable<TagAssetTable>[] = [];
    const unique = [...new Set(tagIds)];
    const chunkSize = Math.floor(DATABASE_PARAMETER_CHUNK_SIZE / 2);
    for (let i = 0; i < unique.length; i += chunkSize) {
      const rows = await tx
        .insertInto('tag_asset')
        .values(unique.slice(i, i + chunkSize).map((tagId) => ({ tagId, assetId })))
        .onConflict((oc) => oc.doNothing())
        .returningAll()
        .execute();
      for (const row of rows) {
        added.push(row);
      }
    }
    await touchTagAssets(tx, [...removed, ...added]);
    return added;
  });
