import { Injectable } from '@nestjs/common';
import { Kysely, sql } from 'kysely';
import { InjectKysely } from 'nestjs-kysely';
import { columns, type TransactionHandle } from 'src/database.js';
import { ChunkedArray, DummyValue, GenerateSql } from 'src/decorators.js';
import { AssetVisibility } from 'src/enum.js';
import { DB } from 'src/schema/index.js';
import { anyUuid, asUuid } from 'src/utils/database.js';

export type LibraryLoginRow = { userId: string; ownerId: string; createdAt: Date };
export type LibraryLoginProblem = 'has-photos' | 'has-logins' | 'owner-is-login' | 'taken';

/** Logins that work in another account's library, and who added each asset (specs/2026-12-27-library-logins-design.md). */
@Injectable()
export class LibraryLoginRepository {
  constructor(@InjectKysely() private db: Kysely<DB>) {}

  /** The owner of the library this login works in, or undefined for an account that works in its own. */
  @GenerateSql({ params: [DummyValue.UUID] })
  getOwner(userId: string) {
    return this.db
      .selectFrom('library_login')
      .innerJoin('user', (join) => join.onRef('user.id', '=', 'library_login.ownerId').on('user.deletedAt', 'is', null))
      .select(['user.id', 'user.quotaSizeInBytes', 'user.quotaUsageInBytes'])
      .where('library_login.userId', '=', userId)
      .executeTakeFirst();
  }

  /** Which of these accounts work in another account's library. */
  @GenerateSql({ params: [[DummyValue.UUID]] })
  @ChunkedArray()
  async getLogins(userIds: string[]): Promise<string[]> {
    const rows = await this.db
      .selectFrom('library_login')
      .select('userId')
      .where('userId', '=', anyUuid(userIds))
      .execute();
    return rows.map(({ userId }) => userId);
  }

  /** The owner first, then the other logins of the library; empty when nobody but the owner works in it. */
  @GenerateSql({ params: [DummyValue.UUID] })
  getPeople(ownerId: string) {
    return this.db
      .selectFrom('user')
      .select(columns.user)
      .where('user.deletedAt', 'is', null)
      .where((eb) =>
        eb.or([
          eb(
            'user.id',
            'in',
            eb.selectFrom('library_login').select('library_login.userId').where('library_login.ownerId', '=', ownerId),
          ),
          eb.and([
            eb('user.id', '=', ownerId),
            eb.exists(
              eb
                .selectFrom('library_login')
                .select('library_login.userId')
                .where('library_login.ownerId', '=', ownerId),
            ),
          ]),
        ]),
      )
      .orderBy((eb) => eb('user.id', '=', ownerId), 'desc')
      .orderBy('user.name')
      .execute();
  }

  @GenerateSql()
  getAll(): Promise<LibraryLoginRow[]> {
    return this.db
      .selectFrom('library_login')
      .select(['userId', 'ownerId', 'createdAt'])
      .orderBy('createdAt')
      .execute();
  }

  /**
  Lets `userId` work in `ownerId`'s library, or says why not. The rules are read under a table lock, so two requests at
  once cannot chain logins. The library's assets without an uploader were all added by its owner, the only login until
  now, and are recorded as such.
  */
  async create(userId: string, ownerId: string): Promise<LibraryLoginProblem | undefined> {
    return this.db.transaction().execute(async (tx) => {
      await sql`lock table "library_login" in share row exclusive mode`.execute(tx);
      const found = await tx
        .selectNoFrom((eb) => [
          eb.exists(eb.selectFrom('asset').select('id').where('ownerId', '=', userId)).as('hasPhotos'),
          eb.exists(eb.selectFrom('library_login').select('userId').where('ownerId', '=', userId)).as('hasLogins'),
          eb.exists(eb.selectFrom('library_login').select('userId').where('userId', '=', ownerId)).as('ownerIsLogin'),
          eb.exists(eb.selectFrom('library_login').select('userId').where('ownerId', '=', ownerId)).as('isShared'),
          eb.exists(eb.selectFrom('library_login').select('userId').where('userId', '=', userId)).as('isTaken'),
        ])
        .executeTakeFirstOrThrow();
      if (found.isTaken) {
        return 'taken';
      }
      if (found.hasLogins) {
        return 'has-logins';
      }
      if (found.ownerIsLogin) {
        return 'owner-is-login';
      }
      if (found.hasPhotos) {
        return 'has-photos';
      }

      await tx.insertInto('library_login').values({ userId, ownerId }).execute();
      if (!found.isShared) {
        await tx
          .insertInto('asset_added_by')
          .columns(['assetId', 'userId'])
          .expression((eb) =>
            eb
              .selectFrom('asset')
              .select(['asset.id', 'asset.ownerId'])
              .where('asset.ownerId', '=', ownerId)
              .where('asset.libraryId', 'is', null),
          )
          .onConflict((oc) => oc.column('assetId').doNothing())
          .execute();
      }
    });
  }

  @GenerateSql({ params: [DummyValue.UUID] })
  async delete(userId: string): Promise<boolean> {
    const result = await this.db.deleteFrom('library_login').where('userId', '=', userId).executeTakeFirst();
    return result.numDeletedRows > 0n;
  }

  @GenerateSql({ params: [DummyValue.UUID, DummyValue.UUID] })
  async setAddedBy(assetId: string, userId: string): Promise<void> {
    await this.db
      .insertInto('asset_added_by')
      .values({ assetId, userId })
      .onConflict((oc) => oc.column('assetId').doNothing())
      .execute();
  }

  @GenerateSql({ params: [DummyValue.UUID] })
  getAddedBy(assetId: string) {
    return this.db
      .selectFrom('asset_added_by')
      .innerJoin('user', 'user.id', 'asset_added_by.userId')
      .select(columns.user)
      .where('asset_added_by.assetId', '=', assetId)
      .executeTakeFirst();
  }

  /** The library's locked assets: their owner alone may see them. */
  @GenerateSql({ params: [DummyValue.UUID] })
  async getLockedAssetIds(ownerId: string, trx?: TransactionHandle): Promise<Set<string>> {
    const rows = await (trx?.unwrap() ?? this.db)
      .selectFrom('asset')
      .select('id')
      .where('ownerId', '=', asUuid(ownerId))
      .where('visibility', '=', AssetVisibility.Locked)
      .execute();
    return new Set(rows.map(({ id }) => id));
  }
}
