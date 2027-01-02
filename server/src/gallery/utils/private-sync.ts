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
// One of the files src/gallery/utils/asset-private-gate.spec.ts lets name `asset_private`: the delete arms need the
// flag's createId, and the owner's stream joins the flag once.
import { Expression, ExpressionBuilder, SelectQueryBuilder, SqlBool, sql } from 'kysely';
import { TransactionHandle, columns } from 'src/database.js';
import { notPrivateFor, notPrivateUnlessOwn } from 'src/gallery/utils/asset-private.js';
import { stackFolded, syncFoldedStackIdColumns } from 'src/gallery/utils/stack-stand-in.js';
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
  <D, T extends keyof D>(eb: ExpressionBuilder<D, T>): Expression<SqlBool> =>
    notPrivateUnlessOwn(eb as unknown as AnyEb, userId, assetIdRef, ownerIdRef);

/**
`columns.syncAlbumAsset` for the album asset streams, with the folded-stack `stackId` the other streams send: the album
stream writes the same asset row on a phone as AssetSync, so a real `stackId` for a stack folded to one photo (whose
stack row is withheld) would drop the photo from the phone's timeline.
*/
export const syncAlbumAssetColumns = syncFoldedStackIdColumns(columns.syncAlbumAsset);

/**
The owner's projection of `columns.syncAsset` for AssetSync: a private photo goes as `hidden` (a Locked one stays
`locked`), with no thumbhash and no stack, so every app leaves it out of every list it draws. The flag is joined once
for the three columns.
*/
export const privateOwnerSyncAsset = <O>(qb: SelectQueryBuilder<DB, 'asset', O>) => {
  const marked = sql<boolean>`"asset_private"."assetId" is not null`;
  return qb.leftJoin('asset_private', 'asset_private.assetId', 'asset.id').select(
    (eb) =>
      columns.syncAsset.map((column) => {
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
            >`case when ${marked} or ${stackFolded(eb, undefined, 'asset.stackId')} then null else "asset"."stackId" end`.as(
              'stackId',
            );
          }
          default: {
            return column;
          }
        }
      }) as unknown as typeof columns.syncAsset,
  );
};

type DeleteArmOptions = {
  trx: TransactionHandle;
  userId: string;
  nowId: string;
  ack?: { updateId: string };
  sessionId?: string;
};

/**
Slack for the floors below, for the mark's commit: the flag's `createId` is stamped by the mark's last statement
(`PrivateModeRepository.stampLast`), so a phone could have read the photo as not private only before that stamp plus
the commit. A photo marked up to this long before a path existed still gets its delete.
*/
const FLOOR_SLACK = sql.raw("interval '1 second'");

/**
The phone could have had the photo only if the path it came by (a partnership, an album membership and the album
link) existed before the photo was marked, and only if this session did: a sync reads the photo as not private only
before the mark commits, and only through a path that is already there. Without these floors, a phone with no ack yet
(a new login, a reset) would be sent a delete for every private photo the owner has, each with its asset id and when
it was marked. The flag's `createId` is a v7 uuid, so it compares with one made from the path's `createdAt`. The
session floor applies only without an ack: with one, the ack is the floor; with neither, nothing is sent.
*/
const markedAfter = (eb: AnyEb, createdAtRef: string) =>
  eb(sql.ref('asset_private.createId'), '>', sql<string>`immich_uuid_v7(${sql.ref(createdAtRef)} - ${FLOOR_SLACK})`);

const markedAfterSession = (eb: AnyEb, { ack, sessionId }: DeleteArmOptions) => {
  if (ack) {
    return sql<boolean>`true`;
  }
  if (!sessionId) {
    return sql<boolean>`false`;
  }
  return eb(
    sql.ref('asset_private.createId'),
    '>',
    eb
      .selectFrom('session')
      .select(sql<string>`immich_uuid_v7("session"."createdAt" - ${FLOOR_SLACK})`.as('floor'))
      .where('session.id', '=', asUuid(sessionId)),
  );
};

/**
`PartnerAssetsSync.getDeletes`' second arm: a photo marked private since the ack, for a partner of its owner, and for
anyone else it reached through an album they are in. The flag's `createId` is its watermark (a v7 uuid, like an audit
id), so one ORDER BY id runs over both arms. A photo marked, unmarked and marked again gets a new createId, so it is
deleted again.

The album arm below only drops the album link, and Immich's app keeps a photo that loses its last link (its prune at
the end of a sync is commented out, mobile `sync_stream.service.dart`): the row, its EXIF and thumbhash would stay. So
an album member who is not the owner gets this asset delete too, which every app applies to the asset row itself. A
private photo reaches nobody but its owner by any stream, so no one who still sees it loses it.
*/
export const partnerPrivateDeleteArm = (options: DeleteArmOptions) => {
  const { trx, userId, nowId, ack } = options;
  return trx
    .unwrap()
    .selectFrom('asset_private')
    .innerJoin('asset', 'asset.id', 'asset_private.assetId')
    .select(['asset_private.createId as id', 'asset_private.assetId as assetId'])
    .where('asset_private.createId', '<', nowId)
    .$if(!!ack, (qb) => qb.where('asset_private.createId', '>', ack!.updateId))
    .where('asset.ownerId', '!=', asUuid(userId))
    .where((eb) => markedAfterSession(eb as unknown as AnyEb, options))
    .where((eb) =>
      eb.or([
        eb.exists(
          eb
            .selectFrom('partner')
            .select(sql.lit(1).as('one'))
            .whereRef('partner.sharedById', '=', 'asset.ownerId')
            .where('partner.sharedWithId', '=', asUuid(userId))
            .where((w) => markedAfter(w as unknown as AnyEb, 'partner.createdAt')),
        ),
        eb.exists(
          eb
            .selectFrom('album_asset')
            .innerJoin('album_user', 'album_user.albumId', 'album_asset.albumId')
            .select(sql.lit(1).as('one'))
            .whereRef('album_asset.assetId', '=', 'asset_private.assetId')
            .where('album_user.userId', '=', asUuid(userId))
            .where((w) => markedAfter(w as unknown as AnyEb, 'album_asset.createdAt'))
            .where((w) => markedAfter(w as unknown as AnyEb, 'album_user.createdAt')),
        ),
      ]),
    );
};

/**
The album arm's row id: the flag's `createId` with its last four bytes taken from the album. A photo in several albums
gives a row per link, and a phone may ack any row: with one id for all of them, a sync cut after the first would ack
past the rest. The mark's time and the flag's own random bits are kept, so the rows sort where the mark does.
*/
const linkMarkId = sql<string>`encode(overlay(uuid_send("asset_private"."createId") placing substring(uuid_send("album_asset"."albumId") from 13 for 4) from 13 for 4), 'hex')::uuid`;

/**
`AlbumToAssetSync.getDeletes`' second arm: every album link of a photo marked private since the ack, to every member,
the owner included (album streams leave private photos out for everyone), when the member and the link were there
before the mark. Not rows in `album_asset_audit`: after a switch back, a stock server would read them as real deletes
while the links are still there.
*/
export const albumPrivateDeleteArm = (options: DeleteArmOptions) => {
  const { trx, userId, nowId, ack } = options;
  return trx
    .unwrap()
    .selectFrom('asset_private')
    .innerJoin('album_asset', 'album_asset.assetId', 'asset_private.assetId')
    .innerJoin('album_user', (join) =>
      join.onRef('album_user.albumId', '=', 'album_asset.albumId').on('album_user.userId', '=', asUuid(userId)),
    )
    .select([linkMarkId.as('id'), 'album_asset.assetId as assetId', 'album_asset.albumId as albumId'])
    .where(linkMarkId, '<', nowId)
    .$if(!!ack, (qb) => qb.where(linkMarkId, '>', ack!.updateId))
    .where((eb) => markedAfterSession(eb as unknown as AnyEb, options))
    .where((eb) => markedAfter(eb as unknown as AnyEb, 'album_asset.createdAt'))
    .where((eb) => markedAfter(eb as unknown as AnyEb, 'album_user.createdAt'));
};
