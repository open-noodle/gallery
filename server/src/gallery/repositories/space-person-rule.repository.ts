import { Injectable } from '@nestjs/common';
import { Kysely, sql, type Selectable, type Transaction } from 'kysely';
import { InjectKysely } from 'nestjs-kysely';
import { randomUUID } from 'node:crypto';
import { SharedSpaceRole, UserStatus } from 'src/enum.js';
import type { SpacePersonRuleSetDto } from 'src/gallery/dtos/space-person-rule.dto.js';
import type { DB } from 'src/schema/index.js';
import { retryOnDeadlock } from 'src/utils/database.js';

export type Rule = Selectable<DB['space_person_rule']>;
export type RuleOwner = { spaceId: string; userId: string };
export type RuleTransaction = Transaction<DB>;
export type RuleAccess = RuleOwner & { memberCreateId: string; faceRecognitionEnabled: boolean; rule?: Rule };

@Injectable()
export class SpacePersonRuleRepository {
  constructor(@InjectKysely() private db: Kysely<DB>) {}

  async transaction<T>(callback: (trx: RuleTransaction) => Promise<T>): Promise<T> {
    return retryOnDeadlock(() => this.db.transaction().execute(callback));
  }

  async access(
    trx: RuleTransaction,
    { spaceId, userId }: RuleOwner,
    operation: 'read' | 'configure' | 'decide',
  ): Promise<RuleAccess | undefined> {
    const user = trx
      .selectFrom('user')
      .select('id')
      .where('id', '=', userId)
      .where('status', '=', UserStatus.Active)
      .where('deletedAt', 'is', null);
    if (!(await (operation === 'configure' ? user.forUpdate() : user.forShare()).executeTakeFirst())) {
      return;
    }
    const space = trx.selectFrom('shared_space').select('faceRecognitionEnabled').where('id', '=', spaceId);
    const target = await (operation === 'decide' ? space.forUpdate() : space.forShare()).executeTakeFirst();
    if (!target) {
      return;
    }
    const member = await trx
      .selectFrom('shared_space_member')
      .select(['role', 'createId'])
      .where('spaceId', '=', spaceId)
      .where('userId', '=', userId)
      .where('role', 'in', [SharedSpaceRole.Owner, SharedSpaceRole.Editor])
      .forShare()
      .executeTakeFirst();
    if (!member) {
      return;
    }
    const query = trx
      .selectFrom('space_person_rule')
      .selectAll()
      .where('spaceId', '=', spaceId)
      .where('userId', '=', userId);
    const rule = await (operation === 'read' ? query.forShare() : query.forUpdate()).executeTakeFirst();
    if (rule && rule.memberCreateId !== member.createId) {
      return;
    }
    return {
      spaceId,
      userId,
      memberCreateId: member.createId,
      faceRecognitionEnabled: target.faceRecognitionEnabled,
      rule,
    };
  }

  profiles(trx: RuleTransaction, userId: string) {
    return trx
      .selectFrom('person')
      .select(['person.personGroupId', 'person.name'])
      .where('person.ownerId', '=', userId)
      .where('person.isHidden', '=', false)
      .where((eb) =>
        eb.not(
          eb.exists(
            eb
              .selectFrom('person_pet')
              .select('personGroupId')
              .whereRef('person_pet.personGroupId', '=', 'person.personGroupId'),
          ),
        ),
      );
  }

  async lockProfile(trx: RuleTransaction, userId: string, personGroupId: string) {
    const group = await trx
      .selectFrom('person_group')
      .innerJoin('person', 'person.personGroupId', 'person_group.id')
      .select('person_group.id')
      .where('person.ownerId', '=', userId)
      .where('person_group.id', '=', personGroupId)
      .forUpdate('person_group')
      .forShare('person')
      .executeTakeFirst();
    if (!group) {
      return;
    }
    return this.profiles(trx, userId).where('person.personGroupId', '=', personGroupId).executeTakeFirst();
  }

  async configure(
    trx: RuleTransaction,
    { spaceId, userId, memberCreateId, rule }: RuleAccess,
    command: SpacePersonRuleSetDto | 'pause' | 'remove',
  ): Promise<Rule | undefined> {
    const key = { spaceId, userId };
    if (rule) {
      await trx
        .deleteFrom('space_person_outbox')
        .where('revision', '=', rule.revision)
        .where('kind', '=', 'backfill')
        .execute();
    }
    if (command === 'remove') {
      await trx.deleteFrom('space_person_rule').where('spaceId', '=', spaceId).where('userId', '=', userId).execute();
      return;
    }
    const version = { revision: randomUUID(), updatedAt: sql<Date>`clock_timestamp()` };
    if (command === 'pause') {
      return trx
        .updateTable('space_person_rule')
        .set({ ...version, state: 'paused' })
        .where('spaceId', '=', spaceId)
        .where('userId', '=', userId)
        .returningAll()
        .executeTakeFirstOrThrow();
    }
    const values = {
      ...version,
      mode: command.mode,
      personGroupId: command.personGroupId,
      memberCreateId,
      state: command.state,
      enabledAt: sql<Date>`clock_timestamp()`,
    };
    return trx
      .insertInto('space_person_rule')
      .values({ ...key, ...values })
      .onConflict((oc) => oc.columns(['spaceId', 'userId']).doUpdateSet(values))
      .returningAll()
      .executeTakeFirstOrThrow();
  }

  async pauseAll(): Promise<void> {
    await this.db
      .updateTable('space_person_rule')
      .set({ state: 'paused', revision: sql<string>`gen_random_uuid()`, updatedAt: sql<Date>`clock_timestamp()` })
      .where('state', '=', 'active')
      .execute();
    await this.db.deleteFrom('space_person_outbox').where('kind', 'in', ['evaluate', 'backfill']).execute();
  }
}
