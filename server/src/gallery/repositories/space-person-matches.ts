import { BadRequestException } from '@nestjs/common';
import { expressionBuilder, sql } from 'kysely';
import z from 'zod';
import { SourceType } from 'src/enum.js';
import type {
  SpacePersonMatch,
  SpacePersonMatchesDto,
  SpacePersonMatchesQueryDto,
} from 'src/gallery/dtos/space-person-rule.dto.js';
import type { Rule, RuleTransaction } from 'src/gallery/repositories/space-person-rule.repository.js';
import { eligibleSpacePhoto } from 'src/gallery/utils/space-person-auto-add.js';
import type { DB } from 'src/schema/index.js';
import { spaceAssetPathBranches } from 'src/utils/shared-space-album-scope.js';

export type ActiveRule = Rule & { personGroupId: string };
export type MatchSource = 'evaluate' | 'pending' | 'preview';

function visibleMatches(trx: RuleTransaction, rule: ActiveRule, source: MatchSource) {
  const { spaceId, userId, personGroupId, revision } = rule;
  return trx
    .selectFrom('asset')
    .innerJoin('asset_face as face', 'face.assetId', 'asset.id')
    .leftJoin('space_person_decision as d', (join) =>
      join.onRef('d.assetId', '=', 'asset.id').on('d.spaceId', '=', spaceId).on('d.userId', '=', userId),
    )
    .where((eb) => eligibleSpacePhoto(eb, userId))
    .where('face.personGroupId', '=', personGroupId)
    .where('face.ownerId', '=', userId)
    .where('face.deletedAt', 'is', null)
    .where('face.isVisible', '=', true)
    .$if(source === 'evaluate', (qb) =>
      qb
        .where('face.sourceType', '=', SourceType.MachineLearning)
        .where(
          'asset.createdAt',
          '>',
          trx
            .selectFrom('space_person_rule')
            .select('enabledAt')
            .where('spaceId', '=', spaceId)
            .where('userId', '=', userId)
            .where('revision', '=', revision),
        ),
    )
    .$if(source === 'pending', (qb) =>
      qb
        .where('d.status', '=', 'pending')
        .where('d.revision', '=', revision)
        .whereRef('d.faceId', '=', 'face.id')
        .whereRef('d.faceUpdateId', '=', 'face.updateId'),
    )
    .$if(source === 'preview', (qb) =>
      qb
        .where((eb) => eb.or([eb('d.status', 'is', null), eb('d.status', 'in', ['covered', 'pending'])]))
        .where((eb) =>
          eb.not(
            eb.exists(
              eb
                .selectFrom('asset_face as waiting')
                .select('waiting.id')
                .whereRef('waiting.id', '=', 'd.faceId')
                .whereRef('waiting.updateId', '=', 'd.faceUpdateId')
                .whereRef('waiting.assetId', '=', 'asset.id')
                .where('waiting.personGroupId', '=', personGroupId)
                .where('waiting.ownerId', '=', userId)
                .where('waiting.deletedAt', 'is', null)
                .where('waiting.isVisible', '=', true)
                .where('d.status', '=', 'pending')
                .where('d.revision', '=', revision),
            ),
          ),
        ),
    );
}

function available(trx: RuleTransaction, rule: ActiveRule, source: 'pending' | 'preview') {
  return visibleMatches(trx, rule, source).where((eb) =>
    eb.not(
      eb.or(
        spaceAssetPathBranches(expressionBuilder<DB, keyof DB>(), {
          scope: { spaceId: rule.spaceId },
          correlateAssetId: 'asset.id',
          correlateLibraryId: 'asset.libraryId',
          albumTimelineGate: 'none',
        }),
      ),
    ),
  );
}

export async function enqueueExistingPhotos(trx: RuleTransaction, rule: ActiveRule): Promise<void> {
  const { spaceId, userId, revision } = rule;
  const photos = available(trx, rule, 'preview')
    .innerJoin('space_person_rule as r', (join) =>
      join.on('r.spaceId', '=', spaceId).on('r.userId', '=', userId).on('r.revision', '=', revision),
    )
    .whereRef('asset.createdAt', '<=', 'r.enabledAt')
    .distinctOn('asset.id')
    .select((eb) => [
      eb.val('backfill' as const).as('kind'),
      'r.userId',
      'r.spaceId',
      'r.revision',
      'asset.id as assetId',
      'face.id as faceId',
      'face.updateId as faceUpdateId',
    ])
    .orderBy('asset.id')
    .orderBy('face.id');
  await trx
    .insertInto('space_person_outbox')
    .columns(['kind', 'userId', 'spaceId', 'revision', 'assetId', 'faceId', 'faceUpdateId'])
    .expression(photos)
    .execute();
}

export async function existingRemaining(trx: RuleTransaction, rule: ActiveRule): Promise<number> {
  const row = await trx
    .selectFrom('space_person_outbox')
    .where('revision', '=', rule.revision)
    .where('kind', '=', 'backfill')
    .select((eb) => eb.fn.countAll().as('count'))
    .executeTakeFirstOrThrow();
  return Number(row.count);
}

export async function pendingCount(trx: RuleTransaction, rule: ActiveRule): Promise<number> {
  const row = await available(trx, rule, 'pending')
    .select((eb) => eb.fn.countAll().as('count'))
    .executeTakeFirstOrThrow();
  return Number(row.count);
}

export async function matchPage(
  trx: RuleTransaction,
  rule: ActiveRule,
  { source, limit = 40, cursor }: SpacePersonMatchesQueryDto,
): Promise<SpacePersonMatchesDto> {
  let query = available(trx, rule, source);
  if (cursor) {
    const [revision, kind, time, id, ...extra] = Buffer.from(cursor, 'base64url').toString().split('|');
    if (
      extra.length > 0 ||
      revision !== rule.revision ||
      kind !== source ||
      !z.iso.datetime().safeParse(time).success ||
      !z.uuid().safeParse(id).success
    ) {
      throw new BadRequestException('Invalid match cursor');
    }
    query = query.where(sql<boolean>`(asset."createdAt",asset.id) < (${time}::timestamptz,${id}::uuid)`);
  }
  const rows = await query
    .distinctOn(['asset.createdAt', 'asset.id'])
    .select([
      'asset.id as assetId',
      'face.id as faceId',
      'face.updateId as faceUpdateId',
      sql<string>`to_char(asset."createdAt" AT TIME ZONE 'UTC','YYYY-MM-DD"T"HH24:MI:SS.US"Z"')`.as('stamp'),
    ])
    .orderBy('asset.createdAt', 'desc')
    .orderBy('asset.id', 'desc')
    .orderBy('face.id')
    .limit(limit + 1)
    .execute();
  const last = rows[limit - 1];
  return {
    revision: rule.revision,
    items: rows.slice(0, limit).map(({ assetId, faceId, faceUpdateId }) => ({ assetId, faceId, faceUpdateId })),
    nextCursor:
      rows.length > limit
        ? Buffer.from([rule.revision, source, last.stamp, last.assetId].join('|')).toString('base64url')
        : null,
  };
}

export async function lockMatch(trx: RuleTransaction, rule: ActiveRule, item: SpacePersonMatch, source: MatchSource) {
  const { assetId, faceId, faceUpdateId } = item;
  const asset = await trx
    .selectFrom('asset')
    .select('livePhotoVideoId')
    .where('id', '=', assetId)
    .where('ownerId', '=', rule.userId)
    .forUpdate()
    .executeTakeFirst();
  if (!asset) {
    return;
  }
  if (asset.livePhotoVideoId) {
    await trx.selectFrom('asset').select('id').where('id', '=', asset.livePhotoVideoId).forShare().execute();
  }
  await trx
    .selectFrom('asset_face')
    .select('id')
    .where('id', '=', faceId)
    .where('assetId', '=', assetId)
    .forShare()
    .execute();
  await trx
    .selectFrom('album')
    .innerJoin('shared_space_album as link', 'link.albumId', 'album.id')
    .where('link.spaceId', '=', rule.spaceId)
    .select('album.id')
    .orderBy('album.id')
    .forShare('album')
    .execute();
  return visibleMatches(trx, rule, source)
    .where('asset.id', '=', assetId)
    .where('face.id', '=', faceId)
    .where('face.updateId', '=', faceUpdateId)
    .select((eb) =>
      eb
        .or(
          spaceAssetPathBranches(expressionBuilder<DB, keyof DB>(), {
            scope: { spaceId: rule.spaceId },
            correlateAssetId: 'asset.id',
            correlateLibraryId: 'asset.libraryId',
            albumTimelineGate: 'none',
          }),
        )
        .as('covered'),
    )
    .executeTakeFirst();
}
