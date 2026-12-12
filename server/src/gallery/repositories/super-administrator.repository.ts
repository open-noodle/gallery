import { BadRequestException, ForbiddenException, Injectable, NotFoundException } from '@nestjs/common';
import { Kysely, sql, type Transaction } from 'kysely';
import { DateTime } from 'luxon';
import { InjectKysely } from 'nestjs-kysely';
import { AssetFileType, AssetType, AssetVisibility, UserStatus } from 'src/enum.js';
import { AssetRepository } from 'src/repositories/asset.repository.js';
import type { DB } from 'src/schema/index.js';
import { updateLockedColumns } from 'src/utils/database.js';
import { asLocalTime, extractTimeZone } from 'src/utils/date.js';

export type SuperAdministratorSession = { sessionId: string; actorId: string };
export type SuperAdministratorContext = SuperAdministratorSession & { tokenHash: string };

const PAGE_SIZE = 24;

const activeAdministrators = (db: Kysely<DB>) =>
  db
    .selectFrom('user')
    .where('user.isAdmin', '=', true)
    .where('user.status', '=', UserStatus.Active)
    .where('user.deletedAt', 'is', null);

// The role grants authority only while its holder is also a live, active administrator.
const activeSuperAdministrator = (db: Kysely<DB>, actorId: string) =>
  activeAdministrators(db)
    .innerJoin('super_administrator', 'super_administrator.userId', 'user.id')
    .select('user.id')
    .where('user.id', '=', actorId);

const unrestrictedPhotos = (db: Kysely<DB>) =>
  db
    .selectFrom('asset')
    .innerJoin('user as owner', 'owner.id', 'asset.ownerId')
    .where('owner.deletedAt', 'is', null)
    .where('owner.status', '=', UserStatus.Active)
    .where('asset.deletedAt', 'is', null)
    .where('asset.type', '=', AssetType.Image)
    .where('asset.visibility', 'in', [AssetVisibility.Timeline, AssetVisibility.Archive, AssetVisibility.Hidden]);

type RoleChange = { actorId: string; operation: 'role.grant' | 'role.grant.operator' };
type RoleRemoval = { actorId: string; operation: 'role.revoke' | 'role.revoke.operator' };

/** Returns false when the account already holds the role. Only an active administrator can receive it. */
const grantRole = async (
  trx: Transaction<DB>,
  userId: string,
  { actorId, grantedById, operation }: RoleChange & { grantedById: string | null },
) => {
  const target = await activeAdministrators(trx)
    .select('user.id')
    .where('user.id', '=', userId)
    .forShare()
    .executeTakeFirst();
  if (!target) {
    throw new BadRequestException('Only an active administrator can hold super-administration');
  }
  const inserted = await trx
    .insertInto('super_administrator')
    .values({ userId, grantedById })
    .onConflict((oc) => oc.column('userId').doNothing())
    .returning('userId')
    .executeTakeFirst();
  if (inserted) {
    await trx.insertInto('super_administrator_audit').values({ actorId, ownerId: userId, operation }).execute();
  }
  return !!inserted;
};

/** Returns false when the account did not hold the role. Revocation also ends the account's open contexts. */
const revokeRole = async (trx: Transaction<DB>, userId: string, { actorId, operation }: RoleRemoval) => {
  const removed = await trx
    .deleteFrom('super_administrator')
    .where('userId', '=', userId)
    .returning('userId')
    .executeTakeFirst();
  await trx.deleteFrom('super_administrator_context').where('actorId', '=', userId).execute();
  if (removed) {
    await trx.insertInto('super_administrator_audit').values({ actorId, ownerId: userId, operation }).execute();
  }
  return !!removed;
};

@Injectable()
export class SuperAdministratorRepository {
  constructor(@InjectKysely() private db: Kysely<DB>) {}

  async isActiveSuperAdministrator(actorId: string): Promise<boolean> {
    return !!(await activeSuperAdministrator(this.db, actorId).executeTakeFirst());
  }

  /** Whether the account holds a role assignment, active or not. Account protection keys on the assignment. */
  async hasAssignment(userId: string): Promise<boolean> {
    return !!(await this.db
      .selectFrom('super_administrator')
      .select('userId')
      .where('userId', '=', userId)
      .executeTakeFirst());
  }

  async enter(context: SuperAdministratorContext, expiresAt: Date) {
    await this.db.transaction().execute(async (trx) => {
      if (!(await activeSuperAdministrator(trx, context.actorId).forShare().executeTakeFirst())) {
        throw new ForbiddenException('Super-administration is unavailable');
      }
      await trx
        .deleteFrom('super_administrator_context')
        .where('expiresAt', '<=', sql<Date>`now()`)
        .execute();
      await trx
        .insertInto('super_administrator_context')
        .values({ ...context, expiresAt })
        .onConflict((oc) => oc.column('sessionId').doUpdateSet({ ...context, expiresAt }))
        .execute();
      await trx
        .insertInto('super_administrator_audit')
        .values({ actorId: context.actorId, operation: 'context.enter' })
        .execute();
    });
  }

  async exit(context: SuperAdministratorContext) {
    await this.withContext(context, 'write', async (trx) => {
      await trx.deleteFrom('super_administrator_context').where('sessionId', '=', context.sessionId).execute();
      await trx
        .insertInto('super_administrator_audit')
        .values({ actorId: context.actorId, operation: 'context.exit' })
        .execute();
    });
  }

  list(context: SuperAdministratorContext, { search, page }: { search: string; page: number }) {
    return this.withContext(context, 'read', async (trx) => {
      const match = `%${search.replaceAll(/[\\%_]/g, String.raw`\$&`)}%`;
      const photos = await unrestrictedPhotos(trx)
        .leftJoin('asset_exif', 'asset_exif.assetId', 'asset.id')
        .select([
          'asset.id',
          'asset.ownerId',
          'owner.name as ownerName',
          'asset.originalFileName',
          'asset.visibility',
          'asset_exif.dateTimeOriginal',
          'asset_exif.timeZone',
          'asset.fileCreatedAt',
        ])
        .$if(search.length > 0, (qb) =>
          qb.where((eb) =>
            eb.or([
              eb('asset.originalFileName', 'ilike', match),
              eb('owner.name', 'ilike', match),
              eb(sql<string>`"asset"."id"::text`, '=', search.toLowerCase()),
            ]),
          ),
        )
        .orderBy('asset.fileCreatedAt', 'desc')
        .orderBy('asset.id', 'desc')
        .offset(page * PAGE_SIZE)
        .limit(PAGE_SIZE + 1)
        .execute();
      return { photos: photos.slice(0, PAGE_SIZE), hasMore: photos.length > PAGE_SIZE };
    });
  }

  thumbnail(context: SuperAdministratorContext, id: string) {
    return this.withContext(context, 'read', async (trx) => {
      const file = await unrestrictedPhotos(trx)
        .innerJoin('asset_file', 'asset_file.assetId', 'asset.id')
        .where('asset.id', '=', id)
        .where('asset_file.type', '=', AssetFileType.Thumbnail)
        .orderBy('asset_file.isEdited', 'desc')
        .select('asset_file.path')
        .executeTakeFirst();
      if (!file) {
        throw new NotFoundException('Photo thumbnail unavailable');
      }
      return file.path;
    });
  }

  updateDate(context: SuperAdministratorContext, id: string, date: string) {
    return this.withContext(context, 'write', async (trx) => {
      const asset = await unrestrictedPhotos(trx)
        .where('asset.id', '=', id)
        .select('asset.ownerId')
        .forUpdate('asset')
        .executeTakeFirst();
      if (!asset) {
        throw new NotFoundException('Photo unavailable');
      }

      const dateTime = DateTime.fromISO(date, { setZone: true });
      if (!dateTime.isValid) {
        throw new Error('Invalid photo date');
      }
      await new AssetRepository(trx).upsertExif({
        exif: updateLockedColumns({ assetId: id, dateTimeOriginal: date, timeZone: extractTimeZone(date)?.name }),
        lockedPropertiesBehavior: 'append',
      });
      await trx
        .updateTable('asset')
        .set({ fileCreatedAt: dateTime.toJSDate(), localDateTime: asLocalTime(dateTime) })
        .where('id', '=', id)
        .execute();
      await trx
        .insertInto('super_administrator_audit')
        .values({
          actorId: context.actorId,
          ownerId: asset.ownerId,
          assetId: id,
          operation: 'asset.date.update',
        })
        .execute();
    });
  }

  listRoles(context: SuperAdministratorContext) {
    return this.withContext(context, 'read', async (trx) => {
      const holders = await trx
        .selectFrom('super_administrator')
        .innerJoin('user', 'user.id', 'super_administrator.userId')
        .leftJoin('user as grantor', 'grantor.id', 'super_administrator.grantedById')
        .select([
          'user.id',
          'user.name',
          'user.email',
          'super_administrator.createdAt',
          'grantor.name as grantedByName',
          (eb) =>
            eb
              .and([
                eb('user.isAdmin', '=', true),
                eb('user.status', '=', UserStatus.Active),
                eb('user.deletedAt', 'is', null),
              ])
              .as('active'),
        ])
        .orderBy('user.name')
        .orderBy('user.id')
        .execute();
      const candidates = await activeAdministrators(trx)
        .leftJoin('super_administrator', 'super_administrator.userId', 'user.id')
        .where('super_administrator.userId', 'is', null)
        .select(['user.id', 'user.name', 'user.email'])
        .orderBy('user.name')
        .orderBy('user.id')
        .execute();
      return { holders, candidates };
    });
  }

  grant(context: SuperAdministratorContext, userId: string) {
    return this.withContext(context, 'write', (trx) =>
      grantRole(trx, userId, { actorId: context.actorId, grantedById: context.actorId, operation: 'role.grant' }),
    );
  }

  revoke(context: SuperAdministratorContext, userId: string) {
    return this.withContext(context, 'write', (trx) =>
      revokeRole(trx, userId, { actorId: context.actorId, operation: 'role.revoke' }),
    );
  }

  /** Server-local bootstrap and recovery. The installation operator has no Gallery identity, so the subject is recorded as the actor. */
  grantFromOperator(userId: string) {
    return this.db
      .transaction()
      .execute((trx) =>
        grantRole(trx, userId, { actorId: userId, grantedById: null, operation: 'role.grant.operator' }),
      );
  }

  revokeFromOperator(userId: string) {
    return this.db
      .transaction()
      .execute((trx) => revokeRole(trx, userId, { actorId: userId, operation: 'role.revoke.operator' }));
  }

  private withContext<T>(
    context: SuperAdministratorContext,
    mode: 'read' | 'write',
    action: (trx: Transaction<DB>) => Promise<T>,
  ) {
    return this.db.transaction().execute(async (trx) => {
      const administrator = await activeSuperAdministrator(trx, context.actorId).forShare().executeTakeFirst();
      if (!administrator) {
        throw new ForbiddenException('Enter super-administration to continue');
      }
      const query = trx
        .selectFrom('super_administrator_context')
        .select('sessionId')
        .where('sessionId', '=', context.sessionId)
        .where('actorId', '=', context.actorId)
        .where('tokenHash', '=', context.tokenHash)
        .where('expiresAt', '>', sql<Date>`now()`);
      const active = await (mode === 'write' ? query.forUpdate() : query.forShare()).executeTakeFirst();
      if (!active) {
        throw new ForbiddenException('Enter super-administration to continue');
      }
      return action(trx);
    });
  }
}
