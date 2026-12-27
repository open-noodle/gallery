import { Kysely, sql, type Transaction } from 'kysely';
import { isEqual } from 'lodash-es';
import type { DB } from 'src/schema/index.js';
import { anyUuid } from 'src/utils/database.js';

/*
A tag on a photo is stored twice: as a `tag_asset` row, and in `asset_exif.tags`, which is what the XMP sidecar is
written from and what a metadata extraction reads the sidecar back into. An extraction then replaces the rows with that
list, so it drops any tag the list does not have yet (#1552). These helpers keep the two together while a sidecar write
or an extraction for an earlier change is still running.
*/

/** The tags of an asset when an extraction started, before it read any file. */
export type TagSnapshot = { tags: string[] | null; isLocked: boolean };

export const getTagSnapshot = async (db: Kysely<DB>, assetId: string): Promise<TagSnapshot> => {
  const row = await db
    .selectFrom('asset_exif')
    .select(['asset_exif.tags', 'asset_exif.lockedProperties'])
    .where('asset_exif.assetId', '=', assetId)
    .executeTakeFirst();
  return { tags: row?.tags ?? null, isLocked: row?.lockedProperties?.includes('tags') ?? false };
};

/**
Whether the tags may have changed since the files of an extraction were read, so that its list can be older than the
stored one: they were waiting to be written to the sidecar when it started, or they are no longer the same.
*/
export const tagsChangedSince = ({ tags, isLocked }: TagSnapshot) =>
  sql<boolean>`(${isLocked}::boolean or "asset_exif"."tags" is distinct from ${tags}::character varying[])`;

/**
Changes `tag_asset` rows and `asset_exif.tags` in one transaction, holding the exif row, so nobody sees one without the
other. `change` returns the rows it added or removed. Only those assets, and only assets of the tags' own user, get
the exif part: a photo that already had the tag must not be locked, as no sidecar write follows to unlock it, and another member's tag never reaches the owner's metadata
(specs/2026-12-11-tag-non-owner-owner-metadata-design.md).
*/
export const changeAssetTags = <T extends { assetId: string }>(
  db: Kysely<DB>,
  { tagIds, assetIds }: { tagIds: string[]; assetIds: string[] },
  change: (tx: Transaction<DB>) => Promise<T[]>,
): Promise<T[]> =>
  db.transaction().execute(async (tx) => {
    const rows = await tx
      .selectFrom('asset')
      .select('asset.id')
      .where('asset.id', '=', anyUuid(assetIds))
      .where('asset.ownerId', 'in', (eb) =>
        eb.selectFrom('tag').select('tag.userId').where('tag.id', '=', anyUuid(tagIds)),
      )
      .orderBy('asset.id')
      .execute();
    if (rows.length === 0) {
      return change(tx);
    }

    const ownIds = rows.map(({ id }) => id);
    await tx
      .insertInto('asset_exif')
      .columns(['assetId'])
      .expression((eb) => eb.selectFrom('asset').select('asset.id').where('asset.id', '=', anyUuid(ownIds)))
      .onConflict((oc) => oc.doNothing())
      .execute();
    // In one order, so two changes to the same assets wait for each other instead of deadlocking.
    await tx
      .selectFrom('asset_exif')
      .select('assetId')
      .where('assetId', '=', anyUuid(ownIds))
      .orderBy('assetId')
      .forUpdate()
      .execute();

    const result = await change(tx);
    const own = new Set(ownIds);
    const changedIds = result.map(({ assetId }) => assetId).filter((id) => own.has(id));
    if (changedIds.length === 0) {
      return result;
    }

    await tx
      .updateTable('asset_exif')
      .set({
        tags: sql<string[]>`array(
          select "tag"."value" from "tag_asset"
          inner join "tag" on "tag"."id" = "tag_asset"."tagId"
          inner join "asset" on "asset"."id" = "tag_asset"."assetId" and "asset"."ownerId" = "tag"."userId"
          where "tag_asset"."assetId" = "asset_exif"."assetId"
          order by "tag"."value"
        )`,
        lockedProperties: sql`array(select distinct unnest("asset_exif"."lockedProperties" || '{tags}'))`,
      })
      .where('assetId', '=', anyUuid(changedIds))
      .execute();

    return result;
  });

/** Holds the exif row and tells whether its tags are still the ones the caller read. */
export const holdUnchangedTags = async (tx: Transaction<DB>, assetId: string, tags: string[] | null) => {
  const row = await tx
    .selectFrom('asset_exif')
    .select('tags')
    .where('assetId', '=', assetId)
    .forUpdate()
    .executeTakeFirst();
  return isEqual(row?.tags ?? null, tags);
};
