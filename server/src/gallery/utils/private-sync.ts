// Private mode in the sync streams (specs/2026-12-27-private-mode-design.md, "Sync"). Until the phone apps learn
// private mode (PR 4), no phone shows a private photo:
//
// - the owner's own asset stream (AssetSync) sends the row as `hidden`, without thumbhash or stack, so the row and
//   its local file stay and nothing is deleted on the phone;
// - every other stream that carries an asset or a row tied to one (album, partner, Space, library, Space album,
//   favourites, faces of other people's photos) leaves the photo out, for every receiver, the owner too: those streams
//   send the real visibility, which would undo the hidden row;
// - marking deletes it where it went: the partner and album delete arms below read the flag's own `createId`, the
//   Space, Space album and library arms read the #757 tombstones `PrivateModeRepository.markPrivate` writes.
//
// With src/gallery/utils/asset-private.ts, the only files that read `asset_private` (the gate,
// src/gallery/utils/asset-private-gate.spec.ts): the delete arms need the flag's createId.
import { Expression, ExpressionBuilder, SqlBool, sql } from 'kysely';
import { TransactionHandle, columns } from 'src/database.js';
import { isPrivate, notPrivateFor } from 'src/gallery/utils/asset-private.js';
import { stackFolded } from 'src/gallery/utils/stack-stand-in.js';
import { DB } from 'src/schema/index.js';
import { asUuid } from 'src/utils/database.js';
import { spaceVisibilityGate } from 'src/utils/shared-space-album-scope.js';

type AnyEb = ExpressionBuilder<DB, keyof DB>;

/** A stream filter: the asset is not private. For every receiver; the owner's phones get the row from AssetSync. */
export const syncNotPrivate =
  (assetIdRef: string) =>
  <D, T extends keyof D>(eb: ExpressionBuilder<D, T>): Expression<SqlBool> =>
    notPrivateFor(eb as unknown as AnyEb, undefined, assetIdRef);

/**
`spaceVisibilityGate` for the Space, Space album and library streams, where the joined `asset` is the photo (a
stack's primary in the stack streams): Timeline or Archive, and not private.
*/
export const spaceSyncGate = (eb: AnyEb): Expression<SqlBool> =>
  eb.and([spaceVisibilityGate(eb), notPrivateFor(eb, undefined, 'asset.id')]);

/** A stream filter for rows that may be the receiver's own: their own private photos pass, nobody else's do. */
export const syncNotPrivateUnlessOwn =
  (userId: string, assetIdRef: string, ownerIdRef: string) =>
  <D, T extends keyof D>(eb: ExpressionBuilder<D, T>): Expression<SqlBool> => {
    const e = eb as unknown as AnyEb;
    return e.or([e(sql.ref(ownerIdRef), '=', asUuid(userId)), notPrivateFor(e, undefined, assetIdRef)]);
  };

/**
The owner's projection of `columns.syncAsset` for AssetSync: a private photo goes as `hidden` (a Locked one stays
`locked`), with no thumbhash and no stack, so every app leaves it out of every list it draws.
*/
export const privateOwnerSyncAsset = <D, T extends keyof D>(eb: ExpressionBuilder<D, T>) => {
  const e = eb as unknown as AnyEb;
  const marked = isPrivate(e, 'asset.id');
  return columns.syncAsset.map((column) => {
    switch (column) {
      case 'asset.visibility': {
        return sql<string>`case when ${marked} and "asset"."visibility" <> 'locked' then 'hidden'::asset_visibility_enum else "asset"."visibility" end`.as(
          'visibility',
        );
      }
      case 'asset.thumbhash': {
        return sql<Buffer | null>`case when ${marked} then null else "asset"."thumbhash" end`.as('thumbhash');
      }
      case 'asset.stackId': {
        // Nor a stack folded to this one photo on the phone (stack-stand-in.ts).
        return sql<
          string | null
        >`case when ${marked} or ${stackFolded(e, undefined, 'asset.stackId')} then null else "asset"."stackId" end`.as(
          'stackId',
        );
      }
      default: {
        return column;
      }
    }
  }) as unknown as typeof columns.syncAsset;
};

type DeleteArmOptions = { trx: TransactionHandle; userId: string; nowId: string; ack?: { updateId: string } };

/**
`PartnerAssetsSync.getDeletes`' second arm: a partner's photo marked private since the ack. The flag's `createId` is
its watermark (a v7 uuid, like an audit id), so one ORDER BY id runs over both arms. A photo marked, unmarked and
marked again gets a new createId, so it is deleted again.
*/
export const partnerPrivateDeleteArm = ({ trx, userId, nowId, ack }: DeleteArmOptions) =>
  trx
    .unwrap()
    .selectFrom('asset_private')
    .innerJoin('asset', 'asset.id', 'asset_private.assetId')
    .select(['asset_private.createId as id', 'asset_private.assetId as assetId'])
    .where('asset_private.createId', '<', nowId)
    .$if(!!ack, (qb) => qb.where('asset_private.createId', '>', ack!.updateId))
    .where('asset.ownerId', 'in', (eb) =>
      eb.selectFrom('partner').select(['sharedById']).where('sharedWithId', '=', userId),
    );

/**
`AlbumToAssetSync.getDeletes`' second arm: every album link of a photo marked private since the ack, to every member,
the owner included (album streams leave private photos out for everyone). Not rows in `album_asset_audit`: after a
switch back, a stock server would read them as real deletes while the links are still there.
*/
export const albumPrivateDeleteArm = ({ trx, userId, nowId, ack }: DeleteArmOptions) =>
  trx
    .unwrap()
    .selectFrom('asset_private')
    .innerJoin('album_asset', 'album_asset.assetId', 'asset_private.assetId')
    .select(['asset_private.createId as id', 'album_asset.assetId as assetId', 'album_asset.albumId as albumId'])
    .where('asset_private.createId', '<', nowId)
    .$if(!!ack, (qb) => qb.where('asset_private.createId', '>', ack!.updateId))
    .where('album_asset.albumId', 'in', (eb) =>
      eb.selectFrom('album_user').select(['album_user.albumId as id']).where('album_user.userId', '=', userId),
    );
