import { Injectable } from '@nestjs/common';
import { ExpressionBuilder, Kysely, sql } from 'kysely';
import { InjectKysely } from 'nestjs-kysely';
import { DummyValue, GenerateSql } from 'src/decorators.js';
import { AssetVisibility } from 'src/enum.js';
import { isPrivate } from 'src/gallery/utils/asset-private.js';
import { spacePersonNotOnlyPrivate } from 'src/gallery/utils/person-private.js';
import {
  purgeSpaceAlbumAssetEdges,
  purgeSpaceAssetEdges,
  purgeSpaceLibraryAssetEdges,
} from 'src/repositories/shared-space.repository.js';
import { DB } from 'src/schema/index.js';
import { anyUuid, asUuid } from 'src/utils/database.js';
import { asBaseEb } from 'src/utils/shared-link-space-tether.js';

export type PrivateModeSettings = { enabled: boolean; unlockMinutes: number | null };

const DEFAULT_SETTINGS: PrivateModeSettings = { enabled: false, unlockMinutes: 15 };

/**
A private row the counts show: a photo, or a Live Photo's video half whose still is not private. Such a half's own
flag (left from before the two were linked) is all that keeps it private, so it is counted, and "Mark all as not
private" releases it; a half under a private still is the still's, counted once.
*/
const countedPrivate = (eb: ExpressionBuilder<DB, 'asset'>) =>
  eb.or([
    eb('asset.visibility', '!=', AssetVisibility.Hidden),
    eb.not(
      eb.exists(
        eb
          .selectFrom('asset as still')
          .select('still.id')
          .whereRef('still.livePhotoVideoId', '=', 'asset.id')
          .where((still) => isPrivate(asBaseEb(still), 'still.id')),
      ),
    ),
  ]);

/**
Private mode's writes (specs/2026-12-27-private-mode-design.md): the flag, the unlock, the setting, and what marking
and unmarking tell the phones. Reads that filter photos go through src/gallery/utils/asset-private.ts.
*/
@Injectable()
export class PrivateModeRepository {
  constructor(@InjectKysely() private db: Kysely<DB>) {}

  @GenerateSql({ params: [DummyValue.UUID] })
  async getSettings(userId: string): Promise<PrivateModeSettings> {
    const row = await this.db
      .selectFrom('user_private_mode')
      .select(['enabled', 'unlockMinutes'])
      .where('userId', '=', asUuid(userId))
      .executeTakeFirst();
    return row ?? { ...DEFAULT_SETTINGS };
  }

  @GenerateSql({ params: [DummyValue.UUID, { enabled: true }] })
  async upsertSettings(userId: string, patch: Partial<PrivateModeSettings>): Promise<void> {
    await this.db
      .insertInto('user_private_mode')
      .values({ userId, ...DEFAULT_SETTINGS, ...patch })
      .onConflict((oc) => oc.column('userId').doUpdateSet(patch))
      .execute();
  }

  /** The live unlock of a session: undefined while locked, `expiresAt` null when unlocked until locked. */
  @GenerateSql({ params: [DummyValue.UUID] })
  getUnlock(sessionId: string): Promise<{ expiresAt: Date | null } | undefined> {
    return this.db
      .selectFrom('session_private_unlock')
      .select('expiresAt')
      .where('sessionId', '=', asUuid(sessionId))
      .where((eb) => eb.or([eb('expiresAt', 'is', null), eb('expiresAt', '>', sql<Date>`now()`)]))
      .executeTakeFirst() as Promise<{ expiresAt: Date | null } | undefined>;
  }

  @GenerateSql({ params: [DummyValue.UUID, DummyValue.DATE] })
  async unlock(sessionId: string, expiresAt: Date | null): Promise<void> {
    await this.db
      .insertInto('session_private_unlock')
      .values({ sessionId, expiresAt })
      .onConflict((oc) => oc.column('sessionId').doUpdateSet({ expiresAt, createdAt: sql`now()` }))
      .execute();
  }

  /**
  Ends every unlock that outlasts `minutes` from when it began (`createdAt`, reset by each unlock), at that moment, or
  now if it has passed. Returns the users whose unlock changed, so their screens can follow.
  */
  @GenerateSql({ params: [15] })
  async capUnlocks(minutes: number): Promise<string[]> {
    const end = sql<Date>`greatest("session_private_unlock"."createdAt" + make_interval(mins => ${minutes}), now())`;
    const rows = await this.db
      .updateTable('session_private_unlock')
      .from('session')
      .set({ expiresAt: end })
      .whereRef('session.id', '=', 'session_private_unlock.sessionId')
      .where((eb) =>
        eb.or([eb('session_private_unlock.expiresAt', 'is', null), eb('session_private_unlock.expiresAt', '>', end)]),
      )
      .returning('session.userId')
      .execute();
    return [...new Set(rows.map(({ userId }) => userId))];
  }

  @GenerateSql({ params: [DummyValue.UUID] })
  async lock(sessionId: string): Promise<void> {
    await this.db.deleteFrom('session_private_unlock').where('sessionId', '=', asUuid(sessionId)).execute();
  }

  /** Locks every session of the user, as `SessionRepository.lockAll` does for the Locked Folder. */
  @GenerateSql({ params: [DummyValue.UUID] })
  async lockAll(userId: string): Promise<void> {
    await this.db
      .deleteFrom('session_private_unlock')
      .where('sessionId', 'in', (eb) =>
        eb.selectFrom('session').select('session.id').where('session.userId', '=', asUuid(userId)),
      )
      .execute();
  }

  /** Of these ids, the private ones marked in the last `seconds` seconds, for an Undo while locked. */
  @GenerateSql({ params: [[DummyValue.UUID], 120] })
  async getMarkedSince(ids: string[], seconds: number): Promise<Set<string>> {
    if (ids.length === 0) {
      return new Set();
    }
    const rows = await this.db
      .selectFrom('asset_private')
      .select('assetId')
      .where('assetId', 'in', ids)
      .where('createdAt', '>', sql<Date>`now() - make_interval(secs => ${seconds})`)
      .execute();
    return new Set(rows.map(({ assetId }) => assetId));
  }

  @GenerateSql({ params: [DummyValue.UUID] })
  async countPrivate(userId: string): Promise<number> {
    const { count } = await this.db
      .selectFrom('asset')
      .select((eb) => eb.fn.countAll<number>().as('count'))
      .where('asset.ownerId', '=', asUuid(userId))
      .where(countedPrivate)
      .where((eb) => isPrivate(eb))
      .executeTakeFirstOrThrow();
    return count;
  }

  /**
  How many of the user's own private photos are in an album, as its grid shows them (not trashed, not a Live Photo's
  video half): the count the share-link and share-with-users notices give. Others' photos are never counted, so the
  caller learns nothing about another member's private photos.
  */
  @GenerateSql({ params: [DummyValue.UUID, DummyValue.UUID] })
  async countPrivateInAlbum(userId: string, albumId: string): Promise<number> {
    const { count } = await this.db
      .selectFrom('album_asset')
      .innerJoin('asset', 'asset.id', 'album_asset.assetId')
      .select((eb) => eb.fn.countAll<number>().as('count'))
      .where('album_asset.albumId', '=', asUuid(albumId))
      .where('asset.ownerId', '=', asUuid(userId))
      .where('asset.deletedAt', 'is', null)
      .where('asset.visibility', 'in', [AssetVisibility.Timeline, AssetVisibility.Archive])
      .where((eb) => isPrivate(eb))
      .executeTakeFirstOrThrow();
    return count;
  }

  /** The user's private photos (Live Photo video halves included), for "mark all as not private" and the way back. */
  @GenerateSql({ params: [DummyValue.UUID] })
  async getPrivateIds(userId?: string): Promise<string[]> {
    const rows = await this.db
      .selectFrom('asset')
      .select('asset.id')
      .$if(!!userId, (qb) => qb.where('asset.ownerId', '=', asUuid(userId!)))
      .where((eb) => isPrivate(eb))
      .execute();
    return rows.map(({ id }) => id);
  }

  /** Users who have private photos, with how many (the photos, not their video halves). */
  @GenerateSql()
  async getOwnersWithPrivatePhotos(): Promise<Array<{ ownerId: string; count: number }>> {
    return this.db
      .selectFrom('asset')
      .select((eb) => ['asset.ownerId', eb.fn.countAll<number>().as('count')])
      .where(countedPrivate)
      .where((eb) => isPrivate(eb))
      .groupBy('asset.ownerId')
      .execute();
  }

  /**
  Of these ids, the ones the user owns, with the video half of each Live Photo among them. A Space editor may change
  many things on a member's photo, never this.
  */
  @GenerateSql({ params: [DummyValue.UUID, [DummyValue.UUID]] })
  async getOwnedWithVideoHalves(userId: string, ids: string[]): Promise<string[]> {
    if (ids.length === 0) {
      return [];
    }
    // A video half is the owner's too; joined on the owner so a foreign id can never ride along.
    const rows = await this.db
      .selectFrom('asset')
      .leftJoin('asset as video', (join) =>
        join.onRef('video.id', '=', 'asset.livePhotoVideoId').onRef('video.ownerId', '=', 'asset.ownerId'),
      )
      .select(['asset.id', 'video.id as videoId'])
      .where('asset.id', 'in', ids)
      .where('asset.ownerId', '=', asUuid(userId))
      .execute();
    return [...new Set(rows.flatMap(({ id, videoId }) => [id, videoId]).filter((id) => id !== null))];
  }

  /**
  Everyone who may see these photos, for the resource events of marking and releasing: the owners' partners, the
  albums' users (their owners included), and the members of every Space that holds them (directly, through a Space album, a
  contribution or a linked library). Read before a release to the Locked Folder takes the photos out of their albums.
  */
  @GenerateSql({ params: [[DummyValue.UUID]] })
  async getUsersWhoSee(assetIds: string[]): Promise<string[]> {
    if (assetIds.length === 0) {
      return [];
    }
    const ids = anyUuid(assetIds);
    const { rows } = await sql<{ userId: string }>`
      SELECT p."sharedWithId" AS "userId" FROM "partner" p INNER JOIN "asset" a ON a."ownerId" = p."sharedById"
        WHERE a."id" = ${ids}
      UNION SELECT au."userId" FROM "album_user" au INNER JOIN "album_asset" aa ON aa."albumId" = au."albumId"
        WHERE aa."assetId" = ${ids}
      UNION SELECT m."userId" FROM "shared_space_member" m WHERE m."spaceId" IN (
        SELECT "spaceId" FROM "shared_space_asset" WHERE "assetId" = ${ids}
        UNION SELECT "spaceId" FROM "album_space_asset" WHERE "assetId" = ${ids}
        UNION SELECT l."spaceId" FROM "shared_space_album" l
          INNER JOIN "album_asset" aa ON aa."albumId" = l."albumId" WHERE aa."assetId" = ${ids}
        UNION SELECT l."spaceId" FROM "shared_space_library" l
          INNER JOIN "asset" a ON a."libraryId" = l."libraryId" WHERE a."id" = ${ids})`.execute(this.db);
    return rows.map(({ userId }) => userId);
  }

  /** Takes the photos out of every individual shared link, as the switch script's move to the Locked Folder does. */
  @GenerateSql({ params: [[DummyValue.UUID]] })
  async removeFromSharedLinks(assetIds: string[]): Promise<void> {
    await this.db.deleteFrom('shared_link_asset').where('shared_link_asset.assetId', '=', anyUuid(assetIds)).execute();
  }

  /**
  Marks the photos private and tells the phones, in one transaction. Returns the ids that were not private before.
  The owner's phones keep the row, re-sent through the asset's new updateId in the hidden projection
  (src/gallery/utils/private-sync.ts); partners and plain-album members get their deletes from the union arms that
  read `asset_private.createId`; Space, Space album and library members from the #757 audit tables written here.
  Stored covers are kept: the albums and Spaces whose cover may now be a stand-in are touched (`touchCoveredBy`).
  */
  @GenerateSql({ params: [[DummyValue.UUID]] })
  markPrivate(ids: string[]): Promise<string[]> {
    if (ids.length === 0) {
      return Promise.resolve([]);
    }
    return this.db.transaction().execute(async (tx) => {
      const marked = await tx
        .insertInto('asset_private')
        .values(ids.map((assetId) => ({ assetId })))
        .onConflict((oc) => oc.column('assetId').doNothing())
        .returning('assetId')
        .execute()
        .then((rows) => rows.map(({ assetId }) => assetId));
      if (marked.length === 0) {
        return marked;
      }
      await this.touchPeoplePicturedOn(tx, marked);
      await this.deleteSpacePeopleSeenOnlyOn(tx, marked);
      await this.deleteSpacePersonFaceLinksOn(tx, marked);
      await this.touchStacksOf(tx, marked);
      await this.purgeSpaceEdges(tx, marked);
      await this.touchCoveredBy(tx, marked);
      await this.stampLast(tx, marked, true);
      return marked;
    });
  }

  /**
  Unmarks the photos and sends them back whole, in one transaction: a row a phone deleted comes back only when its
  watermark passes the phone's ack, so the asset and every row tied to it are touched (the "L4" note in
  asset-visibility-transition.service.ts). Returns the ids that were private.
  */
  @GenerateSql({ params: [[DummyValue.UUID]] })
  unmarkPrivate(ids: string[]): Promise<string[]> {
    if (ids.length === 0) {
      return Promise.resolve([]);
    }
    return this.db.transaction().execute(async (tx) => {
      const unmarked = await tx
        .deleteFrom('asset_private')
        .where('assetId', 'in', ids)
        .returning('assetId')
        .execute()
        .then((rows) => rows.map(({ assetId }) => assetId));
      if (unmarked.length === 0) {
        return unmarked;
      }
      await this.touchPeoplePicturedOn(tx, unmarked);
      await this.touchSpacePersonFaceLinksOn(tx, unmarked);
      for (const table of [
        'asset_exif',
        'album_asset',
        'album_space_asset',
        'shared_space_asset',
        'asset_face',
      ] as const) {
        await this.touch(tx, table, 'assetId', unmarked);
      }
      await this.touchStacksOf(tx, unmarked);
      await this.touchCoveredBy(tx, unmarked);
      await this.stampLast(tx, unmarked, false);
      return unmarked;
    });
  }

  /**
  People and Space people whose chosen face is on one of `changed`. Private mode never changes that choice; a viewer
  who can't see it gets a stand-in picture of the same person, chosen when read (src/gallery/utils/person-viewer-reads.ts,
  `SharedSpaceService.getSpacePersonThumbnail`). Touching the rows re-sends them, so phones fetch the picture again.
  */
  private async touchPeoplePicturedOn(db: Kysely<DB>, changed: string[]) {
    const faces = () => db.selectFrom('asset_face').select('asset_face.id').where('asset_face.assetId', 'in', changed);
    await db
      .updateTable('person')
      .set({ updatedAt: sql`clock_timestamp()` })
      .where('person.faceAssetId', 'in', faces())
      .execute();
    // Every space person seen on the photos: its stand-in face may change, and on unmarking one that marking deleted
    // from the phones comes back (deleteSpacePeopleSeenOnlyOn).
    await db
      .updateTable('shared_space_person')
      .set({ updatedAt: sql`clock_timestamp()` })
      .where('shared_space_person.id', 'in', (eb) =>
        eb
          .selectFrom('shared_space_person_face')
          .select('shared_space_person_face.personId')
          .where('shared_space_person_face.assetFaceId', 'in', faces()),
      )
      .execute();
  }

  /**
  Space people now seen only on private photos are deleted from the members' phones, through the space people delete
  stream (the stream no longer sends them: `spacePersonNotOnlyPrivate`). Unmarking sends them back
  (touchPeoplePicturedOn). Runs after the flag is written, in the same transaction.
  */
  private async deleteSpacePeopleSeenOnlyOn(db: Kysely<DB>, marked: string[]) {
    await db
      .insertInto('shared_space_person_audit')
      .columns(['spaceId', 'personId'])
      .expression((eb) =>
        eb
          .selectFrom('shared_space_person')
          .select(['shared_space_person.spaceId', 'shared_space_person.id as personId'])
          .where('shared_space_person.id', 'in', (inner) =>
            inner
              .selectFrom('shared_space_person_face')
              .innerJoin('asset_face', 'asset_face.id', 'shared_space_person_face.assetFaceId')
              .select('shared_space_person_face.personId')
              .where('asset_face.assetId', 'in', marked),
          )
          .where((person) => person.not(spacePersonNotOnlyPrivate(person, undefined))),
      )
      .execute();
  }

  /**
  The links between space people and the faces on the marked photos are deleted from the members' phones, through the
  space person face delete stream (the stream no longer sends them: `SharedSpacePersonFaceSync`). The links stay in
  the table; unmarking re-sends them (touchSpacePersonFaceLinksOn).
  */
  private async deleteSpacePersonFaceLinksOn(db: Kysely<DB>, marked: string[]) {
    await db
      .insertInto('shared_space_person_face_audit')
      .columns(['spaceId', 'personId', 'assetFaceId'])
      .expression((eb) =>
        eb
          .selectFrom('shared_space_person_face')
          .innerJoin('shared_space_person', 'shared_space_person.id', 'shared_space_person_face.personId')
          .innerJoin('asset_face', 'asset_face.id', 'shared_space_person_face.assetFaceId')
          .select([
            'shared_space_person.spaceId',
            'shared_space_person_face.personId',
            'shared_space_person_face.assetFaceId',
          ])
          .where('asset_face.assetId', 'in', marked),
      )
      .execute();
  }

  /** Re-sends the space person face links of the unmarked photos: the no-op update moves their updateId (trigger). */
  private async touchSpacePersonFaceLinksOn(db: Kysely<DB>, unmarked: string[]) {
    await db
      .updateTable('shared_space_person_face')
      .set((eb) => ({ personId: eb.ref('shared_space_person_face.personId') }))
      .where('shared_space_person_face.assetFaceId', 'in', (eb) =>
        eb.selectFrom('asset_face').select('asset_face.id').where('asset_face.assetId', 'in', unmarked),
      )
      .execute();
  }

  /**
  Private mode never changes a stored cover; a viewer who can't see it gets a stand-in, chosen when read
  (src/gallery/utils/cover-stand-in.ts). The phones learn of a new stand-in only when the row changes, so this touches
  the albums and Spaces whose cover is one of `changed`, and those whose cover is private and that hold one of
  `changed` (their stand-in may be it). The Space arm follows every path a Space's stand-in can come from: its own
  photos, its linked libraries, its Space albums and the album photos it holds, as the asset_private_stand_in_touch
  trigger does when a photo changes (src/schema/gallery-private-functions.ts).
  */
  private async touchCoveredBy(db: Kysely<DB>, changed: string[]) {
    const ids = anyUuid(changed);
    await sql`UPDATE "album" SET "updatedAt" = clock_timestamp()
      WHERE "albumThumbnailAssetId" = ${ids}
        OR ("albumThumbnailAssetId" IN (SELECT "assetId" FROM "asset_private")
          AND "id" IN (SELECT "albumId" FROM "album_asset" WHERE "assetId" = ${ids}))`.execute(db);
    // Every path a Space's stand-in comes from (spaceCoverForSync): direct, a linked library, a Space album.
    await sql`UPDATE "shared_space" SET "updatedAt" = clock_timestamp()
      WHERE "thumbnailAssetId" = ${ids}
        OR ("thumbnailAssetId" IN (SELECT "assetId" FROM "asset_private")
          AND "id" IN (
            SELECT "spaceId" FROM "shared_space_asset" WHERE "assetId" = ${ids}
            UNION SELECT l."spaceId" FROM "shared_space_library" l
              INNER JOIN "asset" a ON a."libraryId" = l."libraryId" WHERE a."id" = ${ids}
            UNION SELECT l."spaceId" FROM "shared_space_album" l
              INNER JOIN "album_asset" aa ON aa."albumId" = l."albumId" WHERE aa."assetId" = ${ids}
            UNION SELECT "spaceId" FROM "album_space_asset" WHERE "assetId" = ${ids}))`.execute(db);
  }

  /**
  The stacks holding the photos, and their other members: a phone shows a stack through its primary, so it gets the
  stack again when its stand-in changes, and the members again when the stack folds to one photo or unfolds
  (src/gallery/utils/stack-stand-in.ts). The stored primary is never changed.
  */
  private async touchStacksOf(db: Kysely<DB>, ids: string[]) {
    const stackIds = db
      .selectFrom('asset')
      .select('asset.stackId')
      .where('asset.id', 'in', ids)
      .where('asset.stackId', 'is not', null);
    await db
      .updateTable('stack')
      .set({ updatedAt: sql`clock_timestamp()` })
      .where('stack.id', 'in', stackIds)
      .execute();
    // A member another transaction is writing is skipped: its trigger waits for the stack touched above, and its own
    // write re-sends it.
    await db
      .updateTable('asset')
      .set({ updatedAt: sql`clock_timestamp()` })
      .where('asset.id', 'in', (eb) =>
        eb
          .selectFrom('asset as member')
          .select('member.id')
          .where('member.stackId', 'in', stackIds)
          .where('member.id', 'not in', ids)
          .forNoKeyUpdate()
          .skipLocked(),
      )
      .execute();
  }

  /**
  The watermarks phones read first (the asset's `updateId`, and on marking the flag's `createId`), stamped by the
  transaction's last statements. A sync that runs while the transaction is still open does not see its rows, but may
  ack a later row of another writer; a watermark stamped early would then sit below that ack and never be sent. Stamping
  last leaves only the commit itself, as for Immich's own one-statement writes.
  */
  private async stampLast(db: Kysely<DB>, ids: string[], marking: boolean) {
    await this.touch(db, 'asset', 'id', ids);
    if (marking) {
      await db
        .updateTable('asset_private')
        .set({ createId: sql`immich_uuid_v7()` })
        .where('assetId', 'in', ids)
        .execute();
    }
  }

  /** Bumps `updateId` through each table's updated_at trigger, so the sync streams send the rows again. */
  private async touch(db: Kysely<DB>, table: keyof DB, column: 'id' | 'assetId', ids: string[]) {
    await sql`UPDATE ${sql.table(table)} SET "updatedAt" = clock_timestamp() WHERE ${sql.ref(column)} = ${anyUuid(ids)}`.execute(
      db,
    );
  }

  /**
  The #757 purges (`purgeSpace*Edges`), written in the caller's transaction: one tombstone per Space, Space album
  and Space-linked library edge, so members' phones drop the photo. Idempotent; the getDeletes arms deliver them only
  to members who can see the edge.
  */
  private async purgeSpaceEdges(db: Kysely<DB>, assetIds: string[]) {
    for (const purge of [purgeSpaceAssetEdges, purgeSpaceAlbumAssetEdges, purgeSpaceLibraryAssetEdges]) {
      await purge(db, assetIds);
    }
  }
}
