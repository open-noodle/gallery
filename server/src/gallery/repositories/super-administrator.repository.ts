import { BadRequestException, ForbiddenException, Injectable } from '@nestjs/common';
import { Kysely, sql, type Transaction } from 'kysely';
import { InjectKysely } from 'nestjs-kysely';
import { UserStatus } from 'src/enum.js';
import { notifyOwnersOfSuperAdministratorChange } from 'src/gallery/utils/super-administrator-notification.js';
import type { DB } from 'src/schema/index.js';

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
    await trx.insertInto('super_administrator_activity').values({ actorId, ownerId: userId, operation }).execute();
    await notifyOwnersOfSuperAdministratorChange(trx, actorId, operation, [userId]);
  }
  return !!inserted;
};

/** Returns false when the account did not hold the role. */
const revokeRole = async (trx: Transaction<DB>, userId: string, { actorId, operation }: RoleRemoval) => {
  const removed = await trx
    .deleteFrom('super_administrator')
    .where('userId', '=', userId)
    .returning('userId')
    .executeTakeFirst();
  if (removed) {
    await trx.insertInto('super_administrator_activity').values({ actorId, ownerId: userId, operation }).execute();
    await notifyOwnersOfSuperAdministratorChange(trx, actorId, operation, [userId]);
  }
  return !!removed;
};

// One page of log entries, newest first, with the names an entry refers to. Keyset paging on (createdAt, id), read from
// the cursor row itself: entries of one bulk change share a timestamp, and a client-side timestamp would lose Postgres'
// microseconds.
const activityPage = (db: Kysely<DB>, { before, limit }: { before?: string; limit: number }) => {
  const query = db
    .selectFrom('super_administrator_activity as audit')
    .leftJoin('user as actor', 'actor.id', 'audit.actorId')
    .leftJoin('user as owner', 'owner.id', 'audit.ownerId')
    .leftJoin('asset', 'asset.id', 'audit.targetId')
    .leftJoin('album', 'album.id', 'audit.targetId')
    .leftJoin('shared_space', 'shared_space.id', 'audit.targetId')
    .leftJoin('stack', 'stack.id', 'audit.targetId')
    .leftJoin('user as member', (join) => join.on(sql<boolean>`"member"."id" = ("audit"."details"->>'userId')::uuid`))
    .leftJoin('album as detailAlbum', (join) =>
      join.on(sql<boolean>`"detailAlbum"."id" = ("audit"."details"->>'albumId')::uuid`),
    )
    .leftJoin('shared_space_person as detailPerson', (join) =>
      join.on(sql<boolean>`"detailPerson"."id" = ("audit"."details"->>'personId')::uuid`),
    )
    .leftJoin('library as detailLibrary', (join) =>
      join.on(sql<boolean>`"detailLibrary"."id" = ("audit"."details"->>'libraryId')::uuid`),
    )
    .select((eb) => [
      'audit.id',
      'audit.operation',
      'audit.details',
      'audit.createdAt',
      'audit.actorId',
      'actor.name as actorName',
      'audit.ownerId',
      'owner.name as ownerName',
      'member.name as memberName',
      'detailAlbum.albumName',
      'detailPerson.name as personName',
      'detailLibrary.name as libraryName',
      'audit.targetId',
      eb
        .case()
        .when('asset.id', 'is not', null)
        .then(sql.lit('asset'))
        .when('album.id', 'is not', null)
        .then(sql.lit('album'))
        .when('shared_space.id', 'is not', null)
        .then(sql.lit('space'))
        .when('stack.id', 'is not', null)
        .then(sql.lit('stack'))
        .else(null)
        .end()
        .$castTo<'asset' | 'album' | 'space' | 'stack' | null>()
        .as('targetType'),
      eb.fn.coalesce('asset.originalFileName', 'album.albumName', 'shared_space.name').as('targetName'),
    ])
    .orderBy('audit.createdAt', 'desc')
    .orderBy('audit.id', 'desc')
    .limit(limit);
  if (!before) {
    return query;
  }
  return query.where((eb) =>
    eb(
      eb.refTuple('audit.createdAt', 'audit.id'),
      '<',
      eb
        .selectFrom('super_administrator_activity as cursor')
        .select(['cursor.createdAt', 'cursor.id'])
        .where('cursor.id', '=', before)
        .$asTuple('createdAt', 'id'),
    ),
  );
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

  listRoles(actorId: string) {
    return this.asSuperAdministrator(actorId, async (trx) => {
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
          'super_administrator.grantedById',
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
      return {
        holders: holders.map(({ grantedById, ...holder }) => ({
          ...holder,
          grantedByOperator: grantedById === null,
          canRevoke: grantedById === actorId,
        })),
        candidates,
      };
    });
  }

  /** Whether anyone holds the role. Administrators without it see how the operator grants the first one. */
  async hasAnyAssignment(): Promise<boolean> {
    return !!(await this.db.selectFrom('super_administrator').select('userId').limit(1).executeTakeFirst());
  }

  /** Every Space on the server, for the super-administration page. */
  listSpaces(actorId: string) {
    return this.asSuperAdministrator(actorId, (trx) =>
      trx
        .selectFrom('shared_space')
        .leftJoin('user as owner', 'owner.id', 'shared_space.createdById')
        .select((eb) => [
          'shared_space.id',
          'shared_space.name',
          'shared_space.createdAt',
          'owner.name as ownerName',
          eb
            .selectFrom('shared_space_member')
            .select((member) => member.fn.countAll<number>().as('count'))
            .whereRef('shared_space_member.spaceId', '=', 'shared_space.id')
            .as('memberCount'),
          eb
            .exists(
              eb
                .selectFrom('shared_space_member')
                .select('shared_space_member.userId')
                .whereRef('shared_space_member.spaceId', '=', 'shared_space.id')
                .where('shared_space_member.userId', '=', actorId),
            )
            .as('isMember'),
        ])
        .orderBy('shared_space.name')
        .orderBy('shared_space.id')
        .execute(),
    );
  }

  /**
  The newest audit entries, newest first, with the names they refer to. A target is labelled from whichever table holds
  its id; names of removed accounts and content come back null.
  */
  listActivity(actorId: string, page: { before?: string; limit: number }) {
    return this.asSuperAdministrator(actorId, (trx) => activityPage(trx, page).execute());
  }

  /** What super-administrators changed on one account's own photos, albums and Spaces, for that account. */
  listChangesForOwner(ownerId: string, page: { before?: string; limit: number }) {
    return activityPage(this.db, page).where('audit.ownerId', '=', ownerId).execute();
  }

  grant(actorId: string, userId: string) {
    return this.asSuperAdministrator(actorId, (trx) =>
      grantRole(trx, userId, { actorId, grantedById: actorId, operation: 'role.grant' }),
    );
  }

  /** Only the super-administrator who granted a role revokes it in the app; an operator grant needs the server CLI. */
  revoke(actorId: string, userId: string) {
    return this.asSuperAdministrator(actorId, async (trx) => {
      const assignment = await trx
        .selectFrom('super_administrator')
        .select('grantedById')
        .where('userId', '=', userId)
        .forUpdate()
        .executeTakeFirst();
      if (!assignment) {
        return false;
      }
      if (assignment.grantedById === null) {
        throw new ForbiddenException('The server operator granted this role. Revoke it with the server CLI.');
      }
      if (assignment.grantedById !== actorId) {
        throw new ForbiddenException('Only the super-administrator who granted this role can revoke it');
      }
      return revokeRole(trx, userId, { actorId, operation: 'role.revoke' });
    });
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

  // The caller must still hold the role when the change commits; the row lock makes a concurrent revocation wait.
  private asSuperAdministrator<T>(actorId: string, action: (trx: Transaction<DB>) => Promise<T>) {
    return this.db.transaction().execute(async (trx) => {
      if (!(await activeSuperAdministrator(trx, actorId).forShare().executeTakeFirst())) {
        throw new ForbiddenException('Only a super-administrator can manage this role');
      }
      return action(trx);
    });
  }
}
