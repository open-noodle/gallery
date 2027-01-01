import type { Selectable } from 'kysely';
import { SharedSpaceActivityType } from 'src/enum.js';
import type { SpacePersonMatch, SpacePersonResult } from 'src/gallery/dtos/space-person-rule.dto.js';
import { lockMatch, type ActiveRule, type MatchSource } from 'src/gallery/repositories/space-person-matches.js';
import type { RuleTransaction } from 'src/gallery/repositories/space-person-rule.repository.js';
import type { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';
import type { DB } from 'src/schema/index.js';

type Decision = {
  rule: ActiveRule;
  source: MatchSource;
  item: SpacePersonMatch;
  action: 'approve' | 'reject' | 'evaluate';
  faceRecognitionEnabled: boolean;
};

export async function applySpacePersonDecision(
  trx: RuleTransaction,
  spaces: SharedSpaceRepository,
  { rule, source, item, action, faceRecognitionEnabled }: Decision,
): Promise<SpacePersonResult> {
  const { userId, spaceId, revision } = rule;
  const { assetId, faceId, faceUpdateId } = item;
  const key = { spaceId, userId, assetId };
  const match = await lockMatch(trx, rule, item, source);
  const old = await trx
    .selectFrom('space_person_decision')
    .select(['status', 'revision'])
    .where('spaceId', '=', spaceId)
    .where('userId', '=', userId)
    .where('assetId', '=', assetId)
    .forUpdate()
    .executeTakeFirst();
  if (old?.status === 'published' || old?.status === 'rejected') {
    return (old.status === 'rejected') === (action === 'reject') ? 'alreadyProcessed' : 'conflict';
  }
  if (!match) {
    return 'unavailable';
  }
  if (action === 'evaluate' && old?.status === 'covered') {
    return 'covered';
  }
  const record = async (
    status: Selectable<DB['space_person_decision']>['status'],
    createId: string | null = null,
  ): Promise<void> => {
    const values = {
      status,
      revision,
      createId,
      faceId: status === 'pending' ? faceId : null,
      faceUpdateId: status === 'pending' ? faceUpdateId : null,
      updatedAt: new Date(),
    };
    await trx
      .insertInto('space_person_decision')
      .values({ ...key, ...values })
      .onConflict((oc) => oc.columns(['spaceId', 'userId', 'assetId']).doUpdateSet(values))
      .execute();
  };
  if (action === 'reject') {
    await record('rejected');
    return 'rejected';
  }
  if (match.covered) {
    await record('covered');
    return 'covered';
  }
  if (action === 'evaluate' && rule.mode === 'review') {
    await record('pending');
    return 'alreadyProcessed';
  }
  const [link] = await spaces.addAssets([{ spaceId, assetId, addedById: userId }], trx);
  if (!link) {
    await record('covered');
    return 'covered';
  }
  await spaces.update(spaceId, { lastActivityAt: link.addedAt }, trx);
  await spaces.logActivity(
    { spaceId, userId, type: SharedSpaceActivityType.AssetAdd, data: { count: 1, assetIds: [assetId] } },
    trx,
  );
  await record('published', link.createId);
  if (faceRecognitionEnabled) {
    await trx
      .insertInto('space_person_outbox')
      .values({ ...key, kind: 'matchSpace', createId: link.createId })
      .execute();
  }
  return 'published';
}

export async function consumeEvaluation(trx: RuleTransaction, id: string) {
  return trx
    .deleteFrom('space_person_outbox')
    .where('id', '=', id)
    .where('kind', 'in', ['evaluate', 'backfill'])
    .returningAll()
    .executeTakeFirst();
}
