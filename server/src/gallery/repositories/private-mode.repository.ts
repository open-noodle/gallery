import { Injectable } from '@nestjs/common';
import { Kysely, Transaction, sql } from 'kysely';
import { InjectKysely } from 'nestjs-kysely';
import { DummyValue, GenerateSql } from 'src/decorators.js';
import { AssetVisibility } from 'src/enum.js';
import { notPrivateFor } from 'src/gallery/utils/asset-private.js';
import { spacePersonNotOnlyPrivate } from 'src/gallery/utils/person-private.js';
import { DB } from 'src/schema/index.js';
import { asUuid } from 'src/utils/database.js';

export type PrivateModeSettings = { enabled: boolean; unlockMinutes: number | null };

const DEFAULT_SETTINGS: PrivateModeSettings = { enabled: false, unlockMinutes: 15 };

type Db = Kysely<DB> | Transaction<DB>;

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

  @GenerateSql({ params: [DummyValue.UUID] })
  async lock(sessionId: string): Promise<void> {
    await this.db.deleteFrom('session_private_unlock').where('sessionId', '=', asUuid(sessionId)).execute();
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

  /** Every unlocked session of a user, for websocket pushes of a private photo. */
  @GenerateSql({ params: [DummyValue.UUID] })
  async getUnlockedSessionIds(userId: string): Promise<string[]> {
    const rows = await this.db
      .selectFrom('session_private_unlock')
      .innerJoin('session', 'session.id', 'session_private_unlock.sessionId')
      .select('session_private_unlock.sessionId')
      .where('session.userId', '=', asUuid(userId))
      .where((eb) =>
        eb.or([
          eb('session_private_unlock.expiresAt', 'is', null),
          eb('session_private_unlock.expiresAt', '>', sql<Date>`now()`),
        ]),
      )
      .execute();
    return rows.map(({ sessionId }) => sessionId);
  }

  @GenerateSql({ params: [DummyValue.UUID] })
  async countPrivate(userId: string): Promise<number> {
    const { count } = await this.db
      .selectFrom('asset')
      .select((eb) => eb.fn.countAll<number>().as('count'))
      .where('asset.ownerId', '=', asUuid(userId))
      .where('asset.visibility', '!=', AssetVisibility.Hidden)
      .where((eb) => eb.not(notPrivateFor(eb, undefined)))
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
      .where((eb) => eb.not(notPrivateFor(eb, undefined)))
      .execute();
    return rows.map(({ id }) => id);
  }

  /** Users who have private photos, with how many (the photos, not their video halves). */
  @GenerateSql()
  async getOwnersWithPrivatePhotos(): Promise<Array<{ ownerId: string; count: number }>> {
    const rows = await this.db
      .selectFrom('asset')
      .select((eb) => ['asset.ownerId', eb.fn.countAll<number>().as('count')])
      .where('asset.visibility', '!=', AssetVisibility.Hidden)
      .where((eb) => eb.not(notPrivateFor(eb, undefined)))
      .groupBy('asset.ownerId')
      .execute();
    return rows.map(({ ownerId, count }) => ({ ownerId, count }));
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
    const rows = await this.db
      .selectFrom('asset')
      .select(['asset.id', 'asset.livePhotoVideoId'])
      .where('asset.id', 'in', ids)
      .where('asset.ownerId', '=', asUuid(userId))
      .execute();
    const owned = new Set<string>();
    for (const { id, livePhotoVideoId } of rows) {
      owned.add(id);
      if (livePhotoVideoId) {
        owned.add(livePhotoVideoId);
      }
    }
    // A video half is the owner's too; checked again so a foreign id can never ride along.
    const halves = [...owned].filter((id) => rows.every((row) => row.id !== id));
    if (halves.length > 0) {
      const ownedHalves = await this.db
        .selectFrom('asset')
        .select('asset.id')
        .where('asset.id', 'in', halves)
        .where('asset.ownerId', '=', asUuid(userId))
        .execute();
      const allowed = new Set(ownedHalves.map(({ id }) => id));
      for (const id of halves) {
        if (!allowed.has(id)) {
          owned.delete(id);
        }
      }
    }
    return [...owned];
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
      await this.touch(tx, 'asset', 'id', marked);
      await this.touchPeoplePicturedOn(tx, marked);
      await this.deleteSpacePeopleSeenOnlyOn(tx, marked);
      await this.touchStacksOf(tx, marked);
      await this.purgeSpaceEdges(tx, marked);
      await this.touchCoveredBy(tx, marked);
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
      await this.touch(tx, 'asset', 'id', unmarked);
      await this.touchPeoplePicturedOn(tx, unmarked);
      for (const table of [
        'asset_exif',
        'album_asset',
        'album_space_asset',
        'shared_space_asset',
        'asset_face',
        'memory_asset',
        'asset_edit',
        'asset_ocr',
        'asset_metadata',
      ] as const) {
        await this.touch(tx, table, 'assetId', unmarked);
      }
      await this.touchStacksOf(tx, unmarked);
      await this.touchCoveredBy(tx, unmarked);
      return unmarked;
    });
  }

  /**
  People and Space people whose chosen face is on one of `changed`. Private mode never changes that choice; a viewer
  who can't see it gets a stand-in picture of the same person, chosen when read (src/gallery/utils/person-viewer-reads.ts,
  `SharedSpaceService.getSpacePersonThumbnail`). Touching the rows re-sends them, so phones fetch the picture again.
  */
  private async touchPeoplePicturedOn(db: Db, changed: string[]) {
    if (changed.length === 0) {
      return;
    }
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
  private async deleteSpacePeopleSeenOnlyOn(db: Db, marked: string[]) {
    if (marked.length === 0) {
      return;
    }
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
  Private mode never changes a stored cover; a viewer who can't see it gets a stand-in, chosen when read
  (src/gallery/utils/cover-stand-in.ts). The phones learn of a new stand-in only when the row changes, so this touches
  the albums and Spaces whose cover is one of `changed`, and those whose cover is private and that hold one of
  `changed` (their stand-in may be it). The Space arm reads the Space's own photos (`shared_space_asset`), not the
  library and album paths: a stand-in from those is re-sent the next time the Space row changes.
  */
  private async touchCoveredBy(db: Db, changed: string[]) {
    const ids = changed.map((id) => asUuid(id));
    await sql`UPDATE "album" SET "updatedAt" = clock_timestamp()
      WHERE "albumThumbnailAssetId" IN (${sql.join(ids)})
        OR ("albumThumbnailAssetId" IN (SELECT "assetId" FROM "asset_private")
          AND "id" IN (SELECT "albumId" FROM "album_asset" WHERE "assetId" IN (${sql.join(ids)})))`.execute(db);
    await sql`UPDATE "shared_space" SET "updatedAt" = clock_timestamp()
      WHERE "thumbnailAssetId" IN (${sql.join(ids)})
        OR ("thumbnailAssetId" IN (SELECT "assetId" FROM "asset_private")
          AND "id" IN (SELECT "spaceId" FROM "shared_space_asset" WHERE "assetId" IN (${sql.join(ids)})))`.execute(db);
  }

  /**
  The stacks holding the photos, and their other members: a phone shows a stack through its primary, so it gets the
  stack again when its stand-in changes, and the members again when the stack folds to one photo or unfolds
  (src/gallery/utils/stack-stand-in.ts). The stored primary is never changed.
  */
  private async touchStacksOf(db: Db, ids: string[]) {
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
    await db
      .updateTable('asset')
      .set({ updatedAt: sql`clock_timestamp()` })
      .where('asset.stackId', 'in', stackIds)
      .where('asset.id', 'not in', ids)
      .execute();
  }

  /** Bumps `updateId` through each table's updated_at trigger, so the sync streams send the rows again. */
  private async touch(db: Db, table: TouchedTable, column: 'id' | 'assetId', ids: string[]) {
    await sql`UPDATE ${sql.table(table)} SET "updatedAt" = clock_timestamp() WHERE ${sql.ref(column)} IN (${sql.join(
      ids.map((id) => asUuid(id)),
    )})`.execute(db);
  }

  /**
The #757 purges (SharedSpaceRepository.emit*VisibilityPurge), written in the caller's transaction: one tombstone per
Space, Space album and Space-linked library edge, so members' phones drop the photo. Idempotent; the getDeletes arms
deliver them only to members who can see the edge.
*/
  private async purgeSpaceEdges(db: Db, assetIds: string[]) {
    await db
      .insertInto('shared_space_asset_audit')
      .columns(['spaceId', 'assetId'])
      .expression(
        db
          .selectFrom('shared_space_asset')
          .select(['shared_space_asset.spaceId', 'shared_space_asset.assetId'])
          .where('shared_space_asset.assetId', 'in', assetIds),
      )
      .execute();
    await db
      .insertInto('shared_space_album_asset_audit')
      .columns(['albumId', 'assetId'])
      .expression(
        db
          .selectFrom('album_asset')
          .select(['album_asset.albumId', 'album_asset.assetId'])
          .where('album_asset.assetId', 'in', assetIds)
          .where('album_asset.albumId', 'in', (eb) =>
            eb.selectFrom('shared_space_album').select('shared_space_album.albumId'),
          ),
      )
      .execute();
    await db
      .insertInto('album_space_asset_audit')
      .columns(['albumId', 'assetId'])
      .expression(
        db
          .selectFrom('album_space_asset')
          .select(['album_space_asset.albumId', 'album_space_asset.assetId'])
          .where('album_space_asset.assetId', 'in', assetIds),
      )
      .execute();
    await db
      .insertInto('shared_space_library_asset_audit')
      .columns(['libraryId', 'assetId'])
      .expression(
        db
          .selectFrom('asset')
          .select(['asset.libraryId as libraryId', 'asset.id as assetId'])
          .where('asset.id', 'in', assetIds)
          .where('asset.libraryId', 'is not', null)
          .where('asset.libraryId', 'in', (eb) =>
            eb.selectFrom('shared_space_library').select('shared_space_library.libraryId'),
          ),
      )
      .$narrowType<{ libraryId: string }>()
      .execute();
  }
}

type TouchedTable =
  | 'asset'
  | 'asset_exif'
  | 'album_asset'
  | 'album_space_asset'
  | 'shared_space_asset'
  | 'asset_face'
  | 'memory_asset'
  | 'asset_edit'
  | 'asset_ocr'
  | 'asset_metadata';
