import { Injectable } from '@nestjs/common';
import { sql, type Kysely } from 'kysely';
import { InjectKysely } from 'nestjs-kysely';
import { SourceType } from 'src/enum.js';
import { faceReassignment } from 'src/gallery/utils/face-reassignment.js';
import { eligibleSpacePhoto } from 'src/gallery/utils/space-person-auto-add.js';
import type { DB } from 'src/schema/index.js';

export type RecognizedFace = { id: string; updateId: string; ownerId: string; personGroupId: string };

@Injectable()
export class SpacePersonDeliveryRepository {
  constructor(@InjectKysely() private db: Kysely<DB>) {}

  assign({ id, updateId, ownerId, personGroupId }: RecognizedFace): Promise<string[] | undefined> {
    return this.db.transaction().execute(async (trx) => {
      const owner = await trx
        .selectFrom('user')
        .innerJoin('person_group', (join) => join.on('person_group.id', '=', personGroupId))
        .select('user.id')
        .where('user.id', '=', ownerId)
        .forShare('user')
        .forKeyShare('person_group')
        .executeTakeFirst();
      if (!owner) {
        return;
      }
      const face = await faceReassignment(trx, { faceIds: [id], ownerId, newPersonGroupId: personGroupId })
        .where('asset_face.updateId', '=', updateId)
        .where('asset_face.ownerId', '=', ownerId)
        .where('asset_face.personGroupId', 'is', null)
        .where('asset_face.sourceType', '=', SourceType.MachineLearning)
        .where('asset_face.deletedAt', 'is', null)
        .returning(['asset_face.assetId', 'asset_face.updateId', 'asset_face.isVisible'])
        .executeTakeFirst();
      if (!face) {
        return;
      }
      if (!face.isVisible) {
        return [];
      }

      const events = await trx
        .insertInto('space_person_outbox')
        .columns(['kind', 'userId', 'spaceId', 'revision', 'assetId', 'faceId', 'faceUpdateId'])
        .expression(
          trx
            .selectFrom('space_person_rule')
            .innerJoin('asset', (join) => join.on('asset.id', '=', face.assetId))
            .select((eb) => [
              eb.val('evaluate' as const).as('kind'),
              'space_person_rule.userId',
              'space_person_rule.spaceId',
              'space_person_rule.revision',
              'asset.id as assetId',
              eb.val(id).as('faceId'),
              eb.val(face.updateId).as('faceUpdateId'),
            ])
            .where('space_person_rule.userId', '=', ownerId)
            .where('space_person_rule.personGroupId', '=', personGroupId)
            .where('space_person_rule.state', '=', 'active')
            .whereRef('asset.createdAt', '>', 'space_person_rule.enabledAt')
            .where((eb) => eligibleSpacePhoto(eb, ownerId)),
        )
        .returning('id')
        .execute();
      return events.map((event) => event.id);
    });
  }

  claim(enabled: boolean, ids?: string[], limit = 100): Promise<{ id: string; attempts: number }[]> {
    const ready = this.db
      .selectFrom('space_person_outbox')
      .select('id')
      .where('nextAttemptAt', '<=', sql<Date>`now()`)
      .$if(!enabled, (qb) => qb.where('kind', '=', 'matchSpace'))
      .$if(!!ids, (qb) => qb.where('id', 'in', ids!))
      .orderBy('nextAttemptAt')
      .orderBy('id')
      .limit(limit)
      .forUpdate()
      .skipLocked();

    return this.db
      .updateTable('space_person_outbox')
      .set((eb) => ({
        attempts: eb('attempts', '+', 1),
        nextAttemptAt: sql<Date>`now() + interval '30 seconds' * power(2, least(attempts, 6))`,
      }))
      .where('id', 'in', ready)
      .returning(['id', 'attempts'])
      .execute();
  }

  get(id: string) {
    return this.db
      .selectFrom('space_person_outbox as event')
      .leftJoin('shared_space_asset as link', (join) =>
        join
          .onRef('link.assetId', '=', 'event.assetId')
          .onRef('link.spaceId', '=', 'event.spaceId')
          .onRef('link.createId', '=', 'event.createId'),
      )
      .select(['event.kind', 'event.assetId', 'event.spaceId', 'link.createId as currentLink'])
      .where('event.id', '=', id)
      .executeTakeFirst();
  }

  async finish(id: string): Promise<void> {
    await this.db.deleteFrom('space_person_outbox').where('id', '=', id).execute();
  }
}
