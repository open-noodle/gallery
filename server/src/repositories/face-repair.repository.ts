import { Kysely, Transaction, sql } from 'kysely';
import { InjectKysely } from 'nestjs-kysely';
import { AssetVisibility, SourceType } from 'src/enum.js';
import { personDisplayName, trimmedPersonDisplayName } from 'src/gallery/utils/person-display-name.js';
import { personType } from 'src/gallery/utils/person-sidecar.js';
// Private mode: wherever this console leaves out the Locked Folder (`reviewableAssetVisibility`), it leaves out
// private photos too (`notPrivateWhere(undefined)`): the admin never reads a face on one.
import { notPrivateWhere } from 'src/gallery/utils/private-where.js';
import { DB } from 'src/schema/index.js';
import { FaceWithPhotoContext, reviewableAssetVisibility } from 'src/utils/face-review.js';
import { accessibleTimelineAssetPredicate } from 'src/utils/shared-space-album-scope.js';

export interface EligibleFaceRow {
  assetFaceId: string;
  personGroupId: string;
  ownerId: string;
  embedding: string;
}

export interface OwnerPersonRow {
  id: string;
  name: string;
  faceCount: number;
  thumbnailFaceId: string | null;
}

export interface PersonMetadataRow {
  id: string;
  name: string;
  ownerId: string;
  faceCount: number;
  thumbnailFaceId: string | null;
}

export class FaceRepairRepository {
  constructor(@InjectKysely() private db: Kysely<DB>) {}

  // Admin, owner-scoped people search for the move-to-chosen-person picker (Slice 4). Deliberately NOT
  // `PersonRepository.getAllForUser`: that method's HAVING clause excludes unnamed clusters below the
  // per-user `minimumFaces` preference and joins Timeline-visibility assets only — exactly the small/
  // in-progress clusters this admin picker must still surface. Named AND unnamed people alike, any face
  // count, paginated by a simple offset (admin-scale, not a hot path).
  async searchOwnerPeople(
    ownerId: string,
    options: { query?: string; page: number; size: number },
    viewerId: string,
  ): Promise<{ people: OwnerPersonRow[]; total: number; hasMore: boolean }> {
    const trimmed = options.query?.trim();
    const escaped = trimmed
      ?.replaceAll('\\', String.raw`\\`)
      .replaceAll('%', String.raw`\%`)
      .replaceAll('_', String.raw`\_`);
    const namePattern = escaped ? `%${escaped}%` : undefined;

    // Start from the visibly named shared-space profiles and join them to the owner's people, once,
    // instead of running a correlated name subquery for every owner person. The picker is often the
    // owner's 20k+ unnamed clusters with only a handful of shared names; those sparse shared names
    // drive the CTE. The owner rows still have to be read for the list and face counts, but the
    // resolved-name expression is no longer evaluated per person by both the count and page queries.
    const resolvedBase = () =>
      this.db
        .with('timeline_spaces', (qb) =>
          qb
            .selectFrom('shared_space_member')
            .select('spaceId')
            .where('userId', '=', viewerId)
            .where('showInTimeline', '=', true),
        )
        .with(
          (cte) => cte('named_shared_people').materialized(),
          (qb) =>
            qb
              .selectFrom('shared_space_person as display_space_person')
              .innerJoin(
                'person_identity as display_person_identity',
                'display_person_identity.identityId',
                'display_space_person.identityId',
              )
              .innerJoin(
                'person as owned_person',
                'owned_person.personGroupId',
                'display_person_identity.personGroupId',
              )
              .innerJoin('shared_space_member as display_space_member', (join) =>
                join
                  .onRef('display_space_member.spaceId', '=', 'display_space_person.spaceId')
                  .on('display_space_member.userId', '=', viewerId)
                  .on('display_space_member.showInTimeline', '=', true),
              )
              .distinctOn('owned_person.personGroupId')
              .select([
                'owned_person.personGroupId as personGroupId',
                sql<string>`${trimmedPersonDisplayName('display_space_person.name')}`.as('sharedName'),
              ])
              .where('owned_person.ownerId', '=', ownerId)
              .where(sql<boolean>`NULLIF(${trimmedPersonDisplayName('owned_person.name')}, '') IS NULL`)
              .where('display_space_person.isHidden', '=', false)
              .where(sql<boolean>`"display_space_person"."type" = ${personType('owned_person')}`)
              .where(sql<boolean>`NULLIF(${trimmedPersonDisplayName('display_space_person.name')}, '') IS NOT NULL`)
              .where((eb) =>
                eb.exists(
                  eb
                    .selectFrom('shared_space_person_face as display_space_person_face')
                    .innerJoin(
                      'asset_face as display_profile_face',
                      'display_profile_face.id',
                      'display_space_person_face.assetFaceId',
                    )
                    .innerJoin('asset', 'asset.id', 'display_profile_face.assetId')
                    .select(sql`1`.as('one'))
                    .whereRef('display_space_person_face.personId', '=', 'display_space_person.id')
                    .where('display_profile_face.deletedAt', 'is', null)
                    .where('display_profile_face.isVisible', '=', true)
                    .where('asset.deletedAt', 'is', null)
                    .where('asset.isOffline', '=', false)
                    .where('asset.visibility', '=', AssetVisibility.Timeline)
                    .where(notPrivateWhere(undefined))
                    .where(
                      sql<boolean>`(${accessibleTimelineAssetPredicate({ userId: viewerId, hasTimelineSpaces: true })})`,
                    ),
                ),
              )
              .orderBy('owned_person.personGroupId')
              .orderBy(sql`lower(${trimmedPersonDisplayName('display_space_person.name')})`)
              .orderBy('display_space_person.updatedAt', 'desc')
              .orderBy('display_space_person.id', 'asc'),
        )
        .with(
          (cte) => cte('resolved_people').materialized(),
          (qb) =>
            qb
              .selectFrom('person')
              .leftJoin('named_shared_people', 'named_shared_people.personGroupId', 'person.personGroupId')
              .select([
                'person.ownerId',
                'person.personGroupId',
                'person.faceAssetId',
                sql<string | null>`COALESCE(
                  NULLIF(${trimmedPersonDisplayName('person.name')}, ''),
                  NULLIF(${trimmedPersonDisplayName('named_shared_people.sharedName')}, '')
                )`.as('resolvedName'),
              ])
              .where('person.ownerId', '=', ownerId),
        )
        .selectFrom('resolved_people')
        .$if(!!namePattern, (qb) =>
          qb.where(
            () =>
              sql`f_unaccent(${sql.ref('resolved_people.resolvedName')}) ILIKE f_unaccent(${namePattern}) ESCAPE '\\'`,
          ),
        );

    const rows = await resolvedBase()
      .leftJoin('asset_face', (join) =>
        join
          .onRef('asset_face.personGroupId', '=', 'resolved_people.personGroupId')
          .on('asset_face.deletedAt', 'is', null)
          .on('asset_face.isVisible', '=', true),
      )
      .select(['resolved_people.personGroupId as id', 'resolved_people.faceAssetId as thumbnailFaceId'])
      .select(sql<string>`COALESCE(${sql.ref('resolved_people.resolvedName')}, '')`.as('name'))
      .select((eb) => eb.fn.count('asset_face.id').as('faceCount'))
      .select(sql<string>`count(*) over ()`.as('total'))
      .groupBy([
        'resolved_people.ownerId',
        'resolved_people.personGroupId',
        'resolved_people.faceAssetId',
        'resolved_people.resolvedName',
      ])
      .orderBy(sql`${sql.ref('resolved_people.resolvedName')} IS NULL`, 'asc')
      .orderBy(sql`${sql.ref('resolved_people.resolvedName')}`, 'asc')
      .orderBy('resolved_people.personGroupId', 'asc')
      .limit(options.size + 1)
      .offset(options.page * options.size)
      .execute();

    let total = rows.length > 0 ? Number(rows[0].total) : 0;
    if (rows.length === 0 && options.page > 0) {
      const totalRow = await resolvedBase()
        .select((eb) => eb.fn.countAll<string>().as('count'))
        .executeTakeFirstOrThrow();
      total = Number(totalRow.count);
    }

    const hasMore = rows.length > options.size;
    const people = rows.slice(0, options.size).map((row) => ({
      id: row.id,
      name: row.name,
      faceCount: Number(row.faceCount),
      thumbnailFaceId: row.thumbnailFaceId,
    }));

    return { people, total, hasMore };
  }

  // Slice 3 (manual face review): the manual review page has no scan to read personName/ownerId off, and the
  // user-scoped GET /people/:id does not admin-bypass for a person the admin does not own. Reuses
  // searchOwnerPeople's exact join conditions (deletedAt is null, isVisible = true) so faceCount agrees between
  // the browser grid and this review-page header — a mismatch there would read as a bug. No `@GenerateSql`:
  // this repository has none.
  async getPersonMetadata(personGroupId: string, viewerId: string): Promise<PersonMetadataRow | undefined> {
    const row = await this.db
      .selectFrom('person')
      .leftJoin('asset_face', (join) =>
        join
          .onRef('asset_face.personGroupId', '=', 'person.personGroupId')
          .on('asset_face.deletedAt', 'is', null)
          .on('asset_face.isVisible', '=', true),
      )
      .select([
        'person.personGroupId as id',
        sql<string>`COALESCE(${personDisplayName('person', viewerId)}, '')`.as('name'),
        'person.ownerId as ownerId',
        'person.faceAssetId as thumbnailFaceId',
      ])
      .select((eb) => eb.fn.count('asset_face.id').as('faceCount'))
      .where('person.personGroupId', '=', personGroupId)
      // grouped by the composite PRIMARY KEY — see face-repair-scan.repository.ts
      .groupBy(['person.ownerId', 'person.personGroupId'])
      .executeTakeFirst();

    return row && { ...row, faceCount: Number(row.faceCount) };
  }

  // Non-Timeline faces (e.g. Archive) are intentionally eligible: they may be left unassigned
  // after repair if recognition cannot re-home them, which is the accepted outcome (blank > wrong).
  streamEligibleFaces(options: { ownerId?: string; personGroupId?: string; personGroupIds?: string[] }) {
    return this.db
      .selectFrom('asset_face')
      .innerJoin('asset', 'asset.id', 'asset_face.assetId')
      .innerJoin('face_search', 'face_search.faceId', 'asset_face.id')
      .select([
        'asset_face.id as assetFaceId',
        'asset_face.personGroupId as personGroupId',
        'asset.ownerId as ownerId',
        sql<string>`face_search.embedding`.as('embedding'),
      ])
      .where('asset_face.personGroupId', 'is not', null)
      .where('asset_face.sourceType', '=', sql.lit(SourceType.MachineLearning))
      .where('asset_face.deletedAt', 'is', null)
      .where('asset_face.isVisible', '=', true)
      .where('asset.deletedAt', 'is', null)
      .where((eb) => reviewableAssetVisibility(eb))
      .where(notPrivateWhere(undefined))
      .$if(!!options.ownerId, (qb) => qb.where('asset.ownerId', '=', options.ownerId!))
      .$if(!!options.personGroupId, (qb) => qb.where('asset_face.personGroupId', '=', options.personGroupId!))
      .$if(!!options.personGroupIds && options.personGroupIds.length > 0, (qb) =>
        qb.where('asset_face.personGroupId', 'in', options.personGroupIds!),
      )
      .$narrowType<{ personGroupId: string }>()
      .stream();
  }

  // Keyset-paginated page of eligible faces (id > afterId, ordered by id). Unlike streamEligibleFaces' cursor
  // this releases the pooled connection between pages, so a long full-library scan does not pin one of the pool's
  // connections — nor hold an open portal's MVCC snapshot on asset_face/asset/face_search — for its entire
  // multi-minute duration (B6: that snapshot blocks autovacuum from reclaiming dead tuples on three of the
  // hottest tables). Mirrors streamEligibleFaces' eligibility filter exactly.
  getEligibleFacePage(options: {
    ownerId?: string;
    personGroupId?: string;
    personGroupIds?: string[];
    afterId?: string;
    limit: number;
  }): Promise<EligibleFaceRow[]> {
    return this.db
      .selectFrom('asset_face')
      .innerJoin('asset', 'asset.id', 'asset_face.assetId')
      .innerJoin('face_search', 'face_search.faceId', 'asset_face.id')
      .select([
        'asset_face.id as assetFaceId',
        'asset_face.personGroupId as personGroupId',
        'asset.ownerId as ownerId',
        sql<string>`face_search.embedding`.as('embedding'),
      ])
      .where('asset_face.personGroupId', 'is not', null)
      .where('asset_face.sourceType', '=', sql.lit(SourceType.MachineLearning))
      .where('asset_face.deletedAt', 'is', null)
      .where('asset_face.isVisible', '=', true)
      .where('asset.deletedAt', 'is', null)
      .where((eb) => reviewableAssetVisibility(eb))
      .where(notPrivateWhere(undefined))
      .$if(!!options.ownerId, (qb) => qb.where('asset.ownerId', '=', options.ownerId!))
      .$if(!!options.personGroupId, (qb) => qb.where('asset_face.personGroupId', '=', options.personGroupId!))
      .$if(!!options.personGroupIds && options.personGroupIds.length > 0, (qb) =>
        qb.where('asset_face.personGroupId', 'in', options.personGroupIds!),
      )
      .$if(!!options.afterId, (qb) => qb.where('asset_face.id', '>', options.afterId!))
      .orderBy('asset_face.id')
      .limit(options.limit)
      .$narrowType<{ personGroupId: string }>()
      .execute();
  }

  async countEligibleFaces(options: { ownerId?: string; personGroupId?: string }): Promise<number> {
    const { count } = await this.db
      .selectFrom('asset_face')
      .innerJoin('asset', 'asset.id', 'asset_face.assetId')
      .innerJoin('face_search', 'face_search.faceId', 'asset_face.id')
      .select((eb) => eb.fn.countAll().as('count'))
      .where('asset_face.personGroupId', 'is not', null)
      .where('asset_face.sourceType', '=', sql.lit(SourceType.MachineLearning))
      .where('asset_face.deletedAt', 'is', null)
      .where('asset_face.isVisible', '=', true)
      .where('asset.deletedAt', 'is', null)
      .where((eb) => reviewableAssetVisibility(eb))
      .where(notPrivateWhere(undefined))
      .$if(!!options.ownerId, (qb) => qb.where('asset.ownerId', '=', options.ownerId!))
      .$if(!!options.personGroupId, (qb) => qb.where('asset_face.personGroupId', '=', options.personGroupId!))
      .executeTakeFirstOrThrow();
    return Number(count);
  }

  // Count ALL of a person's still-present faces — any source type, visible or hidden — not just the
  // ML+visible "eligible" set. Used as the delete gate for an emptied manual-move source (A2): countEligibleFaces
  // can read 0 while the person still holds hidden or Manual-sourced faces, and deleting it then orphans those
  // survivors (the FK's onDelete: SET NULL nulls their personGroupId). Only a person with zero remaining faces is safe
  // to delete.
  async countAllFaces(personGroupId: string): Promise<number> {
    const { count } = await this.db
      .selectFrom('asset_face')
      .select((eb) => eb.fn.countAll().as('count'))
      .where('personGroupId', '=', personGroupId)
      .where('deletedAt', 'is', null)
      .executeTakeFirstOrThrow();
    return Number(count);
  }

  // Paginated list of a person's eligible faces minus a caller-supplied exclude list (the already-shown
  // flagged ids). Mirrors streamEligibleFaces' filter exactly — including the face_search join — so `total`
  // and the returned page are precisely the set an entire-cluster move enumerates and moves. Ordered by
  // asset_face.id for a stable offset cursor.
  async getClusterFacePage(
    personGroupId: string,
    options: { excludeFaceIds: string[]; limit: number; offset: number },
  ): Promise<{ faces: FaceWithPhotoContext[]; total: number; hasMore: boolean }> {
    const base = this.db
      .selectFrom('asset_face')
      .innerJoin('asset', 'asset.id', 'asset_face.assetId')
      .innerJoin('face_search', 'face_search.faceId', 'asset_face.id')
      .where('asset_face.personGroupId', '=', personGroupId)
      .where('asset_face.sourceType', '=', sql.lit(SourceType.MachineLearning))
      .where('asset_face.deletedAt', 'is', null)
      .where('asset_face.isVisible', '=', true)
      .where('asset.deletedAt', 'is', null)
      .where((eb) => reviewableAssetVisibility(eb))
      .where(notPrivateWhere(undefined))
      .$if(options.excludeFaceIds.length > 0, (qb) => qb.where('asset_face.id', 'not in', options.excludeFaceIds));

    const { count } = await base.select((eb) => eb.fn.countAll().as('count')).executeTakeFirstOrThrow();
    const total = Number(count);

    const rows = await base
      .select([
        'asset_face.id as assetFaceId',
        // #1061: the console needs the capture date and the box to render a source-photo preview. `asset` is
        // already joined above, so these are free columns rather than a second query.
        'asset.localDateTime',
        'asset_face.boundingBoxX1',
        'asset_face.boundingBoxY1',
        'asset_face.boundingBoxX2',
        'asset_face.boundingBoxY2',
        'asset_face.imageWidth',
        'asset_face.imageHeight',
      ])
      .orderBy('asset_face.id')
      .limit(options.limit)
      .offset(options.offset)
      .execute();

    return {
      faces: rows,
      total,
      hasMore: options.offset + rows.length < total,
    };
  }

  // Which of `faceIds` are currently eligible ON `personGroupId`. Mirrors getClusterFacePage's predicate so
  // "lockable" is exactly "listed on the manual review page" — a third, subtly different eligibility
  // predicate would be a bug farm. Advisory only: the write-time guards in reattributeFaces/detachFaces
  // remain authoritative; this exists so a manual lock that cannot apply is an explicit 400 rather than
  // a silent no-op.
  async getEligibleFaceIdsForPerson(personGroupId: string, faceIds: string[]): Promise<Set<string>> {
    if (faceIds.length === 0) {
      return new Set();
    }
    const rows = await this.db
      .selectFrom('asset_face')
      .innerJoin('asset', 'asset.id', 'asset_face.assetId')
      .innerJoin('face_search', 'face_search.faceId', 'asset_face.id')
      .select(['asset_face.id as assetFaceId'])
      .where('asset_face.id', 'in', faceIds)
      .where('asset_face.personGroupId', '=', personGroupId)
      .where('asset_face.sourceType', '=', sql.lit(SourceType.MachineLearning))
      .where('asset_face.deletedAt', 'is', null)
      .where('asset_face.isVisible', '=', true)
      .where('asset.deletedAt', 'is', null)
      .where((eb) => reviewableAssetVisibility(eb))
      .where(notPrivateWhere(undefined))
      .execute();
    return new Set(rows.map((row) => row.assetFaceId));
  }

  // Re-attribute the given faces from `fromPersonId` to `toPersonId` ONLY if they are still assigned to
  // `fromPersonId` and machine-learning-sourced (eligibility re-check at write — a face moved by a concurrent
  // job since planning is skipped). Returns the ids actually moved (so the caller links identities for exactly
  // those). Writing the destination directly is what makes the move durable: recognition re-clusters an
  // unassigned face to its nearest neighbour, which for a contaminated cluster is the original wrong person.
  async reattributeFaces(
    fromPersonId: string,
    toPersonId: string,
    assetFaceIds: string[],
    db: Kysely<DB> | Transaction<DB> = this.db,
  ): Promise<string[]> {
    if (assetFaceIds.length === 0) {
      return [];
    }
    // Chunk the IN-list so an entire-cluster move of a person with more than the Postgres bind-parameter limit
    // (65,535) faces doesn't blow up as one oversized statement (L3). Each chunk re-checks still-on-source.
    const movedIds: string[] = [];
    for (let index = 0; index < assetFaceIds.length; index += 1000) {
      const chunk = assetFaceIds.slice(index, index + 1000);
      const rows = await db
        .updateTable('asset_face')
        .set({ personGroupId: toPersonId })
        .where('id', 'in', chunk)
        .where('personGroupId', '=', fromPersonId)
        .where('sourceType', '=', sql.lit(SourceType.MachineLearning))
        .where('deletedAt', 'is', null)
        .where('isVisible', '=', true)
        .returning('id')
        .execute();
      for (const row of rows) {
        movedIds.push(row.id);
      }
    }
    return movedIds;
  }

  // Detach ("Not a face", Slice 5): retire the given faces from `personGroupId` (same ML/visible/not-deleted
  // eligibility re-check as reattributeFaces, and the same still-on-source guard) AND strip their identity
  // link in the SAME chunk/transaction — never via FaceIdentityRepository.unlinkFaces, whose own `this.db`
  // would run outside a caller-supplied `trx` and break the pair's atomicity (a crash between the two writes
  // would leave a face still carrying `personGroupId`'s identity, which a later FaceIdentityBackfill pass could
  // resolve right back onto it — the exact regression this pairing (E4) guards against). Returns the ids
  // actually detached, so the caller can regenerate the person's representative thumbnail for exactly those
  // (E19/M21).
  //
  // The write is `personGroupId = NULL` AND `deletedAt = now()` — soft-delete, the same primitive the face editor's
  // own "delete face" uses (PersonRepository.softDeleteAssetFaces). Unassigning ALONE is not durable and was the
  // bug: PersonService.queueRecognizeFaces streams every `personGroupId IS NULL` visible ML face back into the
  // FacialRecognition queue, which re-matches it by embedding and re-assigns it to whichever neighbour has a
  // person — for a crop that was mis-clustered INTO this person, that neighbour is very often this person again.
  // So a merely-unassigned "not a face" would silently boomerang back onto the cluster and re-flag on the next
  // scan, contradicting the console's own promise that a detached crop "stops being proposed for anyone".
  // `deletedAt` is what makes that promise true: every recognition-candidate query filters `deletedAt IS NULL`.
  async detachFaces(
    personGroupId: string,
    assetFaceIds: string[],
    db: Kysely<DB> | Transaction<DB> = this.db,
  ): Promise<string[]> {
    if (assetFaceIds.length === 0) {
      return [];
    }
    const detachedIds: string[] = [];
    // Chunk the IN-list for the same reason as reattributeFaces (L3): stay comfortably under the Postgres
    // bind-parameter limit for a person with a very large number of faces.
    for (let index = 0; index < assetFaceIds.length; index += 1000) {
      const chunk = assetFaceIds.slice(index, index + 1000);
      const rows = await db
        .updateTable('asset_face')
        .set({ personGroupId: null, deletedAt: new Date() })
        .where('id', 'in', chunk)
        .where('personGroupId', '=', personGroupId)
        .where('sourceType', '=', sql.lit(SourceType.MachineLearning))
        .where('deletedAt', 'is', null)
        .where('isVisible', '=', true)
        .returning('id')
        .execute();
      const chunkDetachedIds = rows.map((row) => row.id);
      if (chunkDetachedIds.length > 0) {
        await db.deleteFrom('face_identity_face').where('assetFaceId', 'in', chunkDetachedIds).execute();
      }
      detachedIds.push(...chunkDetachedIds);
    }
    return detachedIds;
  }

  // Repoint any dangling representative face: if a person's faceAssetId no longer belongs to it (or is null),
  // reset it to any remaining assigned, visible, non-deleted face (or null if none remain). Returns the ids of
  // persons whose representative face actually changed so callers can regenerate their thumbnails — a fully
  // drained person whose faceAssetId was already NULL is excluded (the SET yields NULL again: a no-op that would
  // otherwise queue a wasted thumbnail regen for a faceless person — A3).
  async reconcileRepresentativeFaces(
    personGroupIds: string[],
  ): Promise<Array<{ personGroupId: string; ownerId: string }>> {
    if (personGroupIds.length === 0) {
      return [];
    }
    const updated = await this.db
      .updateTable('person')
      .set((eb) => ({
        faceAssetId: eb
          .selectFrom('asset_face as remaining')
          .innerJoin('asset', 'asset.id', 'remaining.assetId')
          .select('remaining.id')
          .whereRef('remaining.personGroupId', '=', 'person.personGroupId')
          .where('remaining.deletedAt', 'is', null)
          .where('remaining.isVisible', '=', true)
          .where('asset.deletedAt', 'is', null)
          .limit(1),
      }))
      .where('person.personGroupId', 'in', personGroupIds)
      .where((eb) =>
        eb.or([
          eb('person.faceAssetId', 'is', null),
          eb.not(
            eb.exists(
              eb
                .selectFrom('asset_face as current')
                .select(sql`1`.as('one'))
                .whereRef('current.id', '=', 'person.faceAssetId')
                .whereRef('current.personGroupId', '=', 'person.personGroupId'),
            ),
          ),
        ]),
      )
      // Skip the null→null no-op: an already-null faceAssetId with no remaining face doesn't change, so it
      // must not be returned (no thumbnail to regenerate). Keep it only if it has a stale (non-null) pointer to
      // clear, or a remaining face to repoint to.
      .where((eb) =>
        eb.or([
          eb('person.faceAssetId', 'is not', null),
          eb.exists(
            eb
              .selectFrom('asset_face as candidate')
              .innerJoin('asset', 'asset.id', 'candidate.assetId')
              .select(sql`1`.as('one'))
              .whereRef('candidate.personGroupId', '=', 'person.personGroupId')
              .where('candidate.deletedAt', 'is', null)
              .where('candidate.isVisible', '=', true)
              .where('asset.deletedAt', 'is', null),
          ),
        ]),
      )
      .returning(['person.personGroupId as id', 'person.ownerId as ownerId'])
      .execute();
    return updated.map((row) => ({ personGroupId: row.id, ownerId: row.ownerId }));
  }
}
