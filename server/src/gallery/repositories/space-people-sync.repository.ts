import { DummyValue, GenerateSql } from 'src/decorators.js';
import { BaseSync, type SyncBackfillOptions, type SyncQueryOptions } from 'src/repositories/sync.repository.js';
import { accessibleSpaces } from 'src/utils/shared-space-album-scope.js';

// Space people for the native apps (specs/2026-12-04-space-people-sync-design.md). Each class copies the stream named
// beside it; GallerySyncRepository mounts them.

// Same dummy arguments as gallery-sync.repository.ts, so the SQL docs render identical queries.
const dummyBackfillOptions = {
  nowId: DummyValue.UUID,
  beforeUpdateId: DummyValue.UUID,
  afterUpdateId: DummyValue.UUID,
};

const dummyQueryOptions = {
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
  'shared_space_person.representativeFaceId',
  'shared_space_person.faceCount',
  'shared_space_person.assetCount',
  'shared_space_person.createdAt',
  'shared_space_person.updatedAt',
  'shared_space_person.updateId',
] as const;

/** Space person rows, scoped to the viewer's spaces. Modeled on SharedSpaceMemberSync. */
export class SharedSpacePersonSync extends BaseSync {
  @GenerateSql({ params: [dummyBackfillOptions, DummyValue.UUID], stream: true })
  getBackfill(options: SyncBackfillOptions, spaceId: string) {
    return this.backfillQuery('shared_space_person', options)
      .select(SHARED_SPACE_PERSON_SYNC_COLUMNS)
      .where('shared_space_person.spaceId', '=', spaceId)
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
    return this.upsertQuery('shared_space_person', options)
      .select(SHARED_SPACE_PERSON_SYNC_COLUMNS)
      .where('shared_space_person.spaceId', 'in', (eb) => accessibleSpaces(eb, options.userId))
      .stream();
  }
}
