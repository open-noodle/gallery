import { sql } from 'kysely';
import { columns } from 'src/database.js';
import { DummyValue, GenerateSql } from 'src/decorators.js';
import {
  hiddenSpacePersonCounts,
  spacePersonNotOnlyPrivate,
  spacePersonSyncFaceId,
  syncedSpacePersonCounts,
} from 'src/gallery/utils/person-private.js';
import { spaceSyncGate } from 'src/gallery/utils/private-sync.js';
import { notPrivateWhere } from 'src/gallery/utils/private-where.js';
import { BaseSync, type SyncBackfillOptions, type SyncQueryOptions } from 'src/repositories/sync.repository.js';
import type { SyncAck } from 'src/types.js';
import { accessibleSpaces } from 'src/utils/shared-space-album-scope.js';

// Space people for the native apps (specs/2026-12-04-space-people-sync-design.md). Each class copies the stream named
// beside it; GallerySyncRepository mounts them.

// Same dummy arguments as gallery-sync.repository.ts, so the SQL docs render identical queries.
const dummyBackfillOptions = {
  trx: DummyValue.TRANSACTION,
  nowId: DummyValue.UUID,
  beforeUpdateId: DummyValue.UUID,
  afterUpdateId: DummyValue.UUID,
};

const dummyQueryOptions = {
  trx: DummyValue.TRANSACTION,
  nowId: DummyValue.UUID,
  userId: DummyValue.UUID,
  ack: {
    updateId: DummyValue.UUID,
  },
};

const SHARED_SPACE_PERSON_SYNC_COLUMNS = [
  'shared_space_person.id',
  'shared_space_person.spaceId',
  'shared_space_person.name',
  'shared_space_person.birthDate',
  'shared_space_person.isHidden',
  'shared_space_person.type',
  'shared_space_person.identityId',
  'shared_space_person.createdAt',
  'shared_space_person.updatedAt',
  'shared_space_person.updateId',
] as const;

/** Space person rows, scoped to the viewer's spaces. Modeled on SharedSpaceMemberSync. */
export class SharedSpacePersonSync extends BaseSync {
  @GenerateSql({ params: [dummyBackfillOptions, DummyValue.UUID], stream: true })
  getBackfill(options: SyncBackfillOptions, spaceId: string) {
    return this.backfillQuery('shared_space_person', options)
      .leftJoin(
        (eb) => hiddenSpacePersonCounts(eb, undefined, { spaceId }).as('hidden'),
        (join) => join.onRef('hidden.personId', '=', 'shared_space_person.id'),
      )
      .select(SHARED_SPACE_PERSON_SYNC_COLUMNS)
      .select(syncedSpacePersonCounts)
      .select((eb) => spacePersonSyncFaceId(eb))
      .where('shared_space_person.spaceId', '=', spaceId)
      .where((eb) => spacePersonNotOnlyPrivate(eb, undefined))
      .stream();
  }

  @GenerateSql({ params: [dummyQueryOptions], stream: true })
  getDeletes(options: SyncQueryOptions) {
    return this.auditQuery('shared_space_person_audit', options)
      .select(['id', 'personId', 'spaceId'])
      .where('spaceId', 'in', (eb) => accessibleSpaces(eb, options.userId))
      .stream();
  }

  cleanupAuditTable(daysAgo: number) {
    return this.auditCleanup('shared_space_person_audit', daysAgo);
  }

  @GenerateSql({ params: [dummyQueryOptions], stream: true })
  getUpserts(options: SyncQueryOptions) {
    return (
      this.upsertQuery('shared_space_person', options)
        // Private mode: the counts leave out the faces and photos on private photos, as the REST answers do for a
        // member (`hiddenSpacePersonCounts`, computed once for the viewer's Spaces). Marking touches every person
        // pictured on the photos, so phones get the new counts.
        .leftJoin(
          (eb) => hiddenSpacePersonCounts(eb, undefined, { spacesOf: options.userId }).as('hidden'),
          (join) => join.onRef('hidden.personId', '=', 'shared_space_person.id'),
        )
        .select(SHARED_SPACE_PERSON_SYNC_COLUMNS)
        .select(syncedSpacePersonCounts)
        .select((eb) => spacePersonSyncFaceId(eb))
        .where('shared_space_person.spaceId', 'in', (eb) => accessibleSpaces(eb, options.userId))
        // Private mode (specs/2026-12-27-private-mode-design.md, "Counts and covers"): a person seen only in private
        // photos is not sent, and marking deletes it from the phones (PrivateModeRepository.markPrivate); its chosen
        // face, when private, is replaced by a stand-in the phone holds.
        .where((eb) => spacePersonNotOnlyPrivate(eb, undefined))
        .stream()
    );
  }
}

/**
The faces linked to a person of the viewer's spaces, as SyncAssetFaceV3 rows. Modeled on SharedSpaceAssetSync: creates
and backfill ride the link's updateId, updates the face's own. A face in several of the viewer's spaces is sent once
per space, as space photos are.
*/
export class SharedSpaceAssetFaceSync extends BaseSync {
  @GenerateSql({ params: [dummyBackfillOptions, DummyValue.UUID], stream: true })
  getBackfill(options: SyncBackfillOptions, spaceId: string) {
    return (
      this.backfillQuery('shared_space_person_face', options)
        .innerJoin('shared_space_person', 'shared_space_person.id', 'shared_space_person_face.personId')
        .innerJoin('asset_face', 'asset_face.id', 'shared_space_person_face.assetFaceId')
        .innerJoin('asset', 'asset.id', 'asset_face.assetId')
        .select(columns.syncAssetFace)
        .select('shared_space_person_face.updateId')
        .where('shared_space_person.spaceId', '=', spaceId)
        .where((eb) => spaceSyncGate(eb))
        // As space photos (M-2): never introduce a face on a trashed photo; getUpdates delivers it on restore.
        .where('asset.deletedAt', 'is', null)
        .stream()
    );
  }

  @GenerateSql({ params: [dummyQueryOptions], stream: true })
  getCreates(options: SyncQueryOptions) {
    return this.upsertQuery('shared_space_person_face', options)
      .innerJoin('shared_space_person', 'shared_space_person.id', 'shared_space_person_face.personId')
      .innerJoin('asset_face', 'asset_face.id', 'shared_space_person_face.assetFaceId')
      .innerJoin('asset', 'asset.id', 'asset_face.assetId')
      .select(columns.syncAssetFace)
      .select('shared_space_person_face.updateId')
      .where('shared_space_person.spaceId', 'in', (eb) => accessibleSpaces(eb, options.userId))
      .where((eb) => spaceSyncGate(eb))
      .where('asset.deletedAt', 'is', null)
      .stream();
  }

  /**
  Faces already on the phone whose face row or photo changed. Upstream's `asset_face_updatedAt` trigger leaves
  `asset_face.updateId` alone when only the photo's trash or visibility state changes, so a face held back from
  create (trashed or locked photo) would never arrive on restore or unlock. Each row is therefore read keyed on the
  face's updateId and on the photo's, and carries the greater of the two as its checkpoint. All the faces of one
  photo can share that checkpoint, so rows are ordered by (checkpoint, face id) and the ack's extraId (the face id)
  resumes inside a tie: a batch cut between two faces of one photo loses neither.
  */
  @GenerateSql({ params: [dummyQueryOptions, { updateId: DummyValue.UUID }], stream: true })
  getUpdates({ trx, nowId, ack, userId }: SyncQueryOptions, createAck: SyncAck) {
    const checkpoint = sql<string>`greatest("asset_face"."updateId", "asset"."updateId")`;
    const scoped = () =>
      trx
        .unwrap()
        .selectFrom('asset_face')
        .innerJoin('shared_space_person_face', 'shared_space_person_face.assetFaceId', 'asset_face.id')
        .innerJoin('shared_space_person', 'shared_space_person.id', 'shared_space_person_face.personId')
        .innerJoin('asset', 'asset.id', 'asset_face.assetId')
        .select(columns.syncAssetFace)
        .select(checkpoint.as('updateId'))
        .where('asset_face.updateId', '<', nowId)
        .where('asset.updateId', '<', nowId)
        .where('shared_space_person_face.updateId', '<=', createAck.updateId)
        .where('shared_space_person.spaceId', 'in', (eb) => accessibleSpaces(eb, userId))
        .where((eb) => spaceSyncGate(eb));

    const changed = ack
      ? scoped()
          .where('asset_face.updateId', '>', ack.updateId)
          .union(scoped().where('asset.updateId', '>', ack.updateId))
          .$if(!!ack.extraId, (qb) =>
            qb.union(
              scoped()
                .where((eb) =>
                  eb.or([eb('asset.updateId', '=', ack.updateId), eb('asset_face.updateId', '=', ack.updateId)]),
                )
                .where(checkpoint, '=', ack.updateId)
                .where('asset_face.id', '>', ack.extraId!),
            ),
          )
      : scoped();

    return trx
      .unwrap()
      .selectFrom(changed.as('changed'))
      .selectAll()
      .orderBy('changed.updateId', 'asc')
      .orderBy('changed.id', 'asc')
      .stream();
  }
}

/** Which face belongs to which space person, scoped to the viewer's spaces. Modeled on SharedSpaceToAssetSync. */
export class SharedSpacePersonFaceSync extends BaseSync {
  @GenerateSql({ params: [dummyBackfillOptions, DummyValue.UUID], stream: true })
  getBackfill(options: SyncBackfillOptions, spaceId: string) {
    return (
      this.backfillQuery('shared_space_person_face', options)
        .innerJoin('shared_space_person', 'shared_space_person.id', 'shared_space_person_face.personId')
        // Private mode: no link to a face on a private photo, as no such face is sent (SharedSpaceAssetFaceSync);
        // marking deletes the links from the phones and unmarking re-sends them (PrivateModeRepository).
        .innerJoin('asset_face', 'asset_face.id', 'shared_space_person_face.assetFaceId')
        .where(notPrivateWhere(undefined, 'asset_face.assetId'))
        .select([
          'shared_space_person.spaceId',
          'shared_space_person_face.personId',
          'shared_space_person_face.assetFaceId',
          'shared_space_person_face.updateId',
        ])
        .where('shared_space_person.spaceId', '=', spaceId)
        .stream()
    );
  }

  @GenerateSql({ params: [dummyQueryOptions], stream: true })
  getDeletes(options: SyncQueryOptions) {
    return this.auditQuery('shared_space_person_face_audit', options)
      .select(['id', 'personId', 'assetFaceId'])
      .where('spaceId', 'in', (eb) => accessibleSpaces(eb, options.userId))
      .stream();
  }

  cleanupAuditTable(daysAgo: number) {
    return this.auditCleanup('shared_space_person_face_audit', daysAgo);
  }

  @GenerateSql({ params: [dummyQueryOptions], stream: true })
  getUpserts(options: SyncQueryOptions) {
    return (
      this.upsertQuery('shared_space_person_face', options)
        .innerJoin('shared_space_person', 'shared_space_person.id', 'shared_space_person_face.personId')
        // Private mode: no link to a face on a private photo, as no such face is sent (SharedSpaceAssetFaceSync);
        // marking deletes the links from the phones and unmarking re-sends them (PrivateModeRepository).
        .innerJoin('asset_face', 'asset_face.id', 'shared_space_person_face.assetFaceId')
        .where(notPrivateWhere(undefined, 'asset_face.assetId'))
        .select([
          'shared_space_person.spaceId',
          'shared_space_person_face.personId',
          'shared_space_person_face.assetFaceId',
          'shared_space_person_face.updateId',
        ])
        .where('shared_space_person.spaceId', 'in', (eb) => accessibleSpaces(eb, options.userId))
        .stream()
    );
  }
}

/** The viewer's own names for space people. Modeled on AssetFavoriteSync: caller-scoped, no backfill. */
export class SharedSpacePersonAliasSync extends BaseSync {
  @GenerateSql({ params: [dummyQueryOptions], stream: true })
  getDeletes(options: SyncQueryOptions) {
    return this.auditQuery('shared_space_person_alias_audit', options)
      .select(['id', 'personId'])
      .where('userId', '=', options.userId)
      .stream();
  }

  cleanupAuditTable(daysAgo: number) {
    return this.auditCleanup('shared_space_person_alias_audit', daysAgo);
  }

  @GenerateSql({ params: [dummyQueryOptions], stream: true })
  getUpserts(options: SyncQueryOptions) {
    return this.upsertQuery('shared_space_person_alias', options)
      .select([
        'shared_space_person_alias.personId',
        'shared_space_person_alias.userId',
        'shared_space_person_alias.alias',
        'shared_space_person_alias.updateId',
      ])
      .where('shared_space_person_alias.userId', '=', options.userId)
      .stream();
  }
}

/** The viewer's fallback favorites on face identities. Modeled on AssetFavoriteSync. */
export class FaceIdentityFavoriteSync extends BaseSync {
  @GenerateSql({ params: [dummyQueryOptions], stream: true })
  getDeletes(options: SyncQueryOptions) {
    return this.auditQuery('face_identity_favorite_audit', options)
      .select(['id', 'identityId'])
      .where('userId', '=', options.userId)
      .stream();
  }

  cleanupAuditTable(daysAgo: number) {
    return this.auditCleanup('face_identity_favorite_audit', daysAgo);
  }

  @GenerateSql({ params: [dummyQueryOptions], stream: true })
  getUpserts(options: SyncQueryOptions) {
    return this.upsertQuery('face_identity_favorite', options)
      .select(['face_identity_favorite.identityId', 'face_identity_favorite.updateId'])
      .where('face_identity_favorite.userId', '=', options.userId)
      .stream();
  }
}

/** Which of the viewer's own people is linked to which face identity. Modeled on AssetFavoriteSync. */
export class PersonIdentitySync extends BaseSync {
  @GenerateSql({ params: [dummyQueryOptions], stream: true })
  getDeletes(options: SyncQueryOptions) {
    return this.auditQuery('person_identity_audit', options)
      .select(['id', 'personGroupId as personId', 'identityId'])
      .where('ownerId', '=', options.userId)
      .stream();
  }

  cleanupAuditTable(daysAgo: number) {
    return this.auditCleanup('person_identity_audit', daysAgo);
  }

  @GenerateSql({ params: [dummyQueryOptions], stream: true })
  getUpserts(options: SyncQueryOptions) {
    return this.upsertQuery('person_identity', options)
      .select(['person_identity.personGroupId as personId', 'person_identity.identityId', 'person_identity.updateId'])
      .where('person_identity.ownerId', '=', options.userId)
      .stream();
  }
}
