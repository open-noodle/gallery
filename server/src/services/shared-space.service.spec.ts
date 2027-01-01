import { BadRequestException, ConflictException, ForbiddenException, NotFoundException } from '@nestjs/common';
import { Reflector } from '@nestjs/core';
import { writeFile } from 'node:fs/promises';
import { FACE_THUMBNAIL_SIZE } from 'src/constants.js';
import { AssetEditAction } from 'src/dtos/editing.dto.js';
import { FilteredMapMarkerDto } from 'src/dtos/gallery-map.dto.js';
import { MapMarkerResponseDto } from 'src/dtos/map.dto.js';
import {
  AlbumUserRole,
  AssetFileType,
  AssetOrder,
  AssetType,
  AssetVisibility,
  CacheControl,
  ImageFormat,
  JobName,
  JobStatus,
  MetadataKey,
  NotificationLevel,
  NotificationType,
  QueueName,
  SharedSpaceActivityType,
  SharedSpaceRole,
  SystemMetadataKey,
  UserAvatarColor,
} from 'src/enum.js';
import {
  SHARED_SPACE_ALBUM_FOLDER_CAP_MESSAGE,
  SHARED_SPACE_ALBUM_FOLDER_MAX_PER_SPACE,
  SHARED_SPACE_ALBUM_FOLDER_NAME_CONFLICT_MESSAGE,
  SHARED_SPACE_DEDUP_MAX_PASSES,
  SharedSpaceService,
  sharedSpaceAlbumFolderDepthMessage,
} from 'src/services/shared-space.service.js';
import { ImmichFileResponse, ImmichStreamResponse } from 'src/utils/file.js';
import { CROSS_OWNER_MERGE_ERROR_CODE } from 'src/utils/merge-policy.js';
import { factory, newDate, newUuid } from 'test/small.factory.js';
import { ServiceMocks, newTestService } from 'test/utils.js';

const sharedSpaceFaceIdentityJobNames = new Set<JobName>([
  JobName.AssetDetectFacesQueueAll,
  JobName.FaceIdentityBackfill,
  JobName.FacialRecognitionQueueAll,
  JobName.PersonCleanup,
  JobName.SharedSpaceFaceMatchAll,
  JobName.SharedSpaceIdentityReconciliation,
  JobName.SharedSpacePersonMetadataBackfill,
]);

const expectNoSharedSpaceFaceIdentityRootJobs = (mocks: ServiceMocks) => {
  const queuedJobs = mocks.job.queue.mock.calls.map(([job]) => job);
  const queuedBulkJobs = mocks.job.queueAll.mock.calls.flatMap(([jobs]) => jobs);

  expect(queuedJobs.filter((job) => sharedSpaceFaceIdentityJobNames.has(job.name))).toEqual([]);
  expect(queuedBulkJobs.filter((job) => sharedSpaceFaceIdentityJobNames.has(job.name))).toEqual([]);
};

/** Helper to build a joined member result (member + user fields from the repo join). */
const mockServerConfig = (mocks: ServiceMocks, add: boolean, roles: boolean) =>
  mocks.systemMetadata.get.mockResolvedValue({
    server: { spaceEditorsCanAddMembers: add, spaceEditorsCanChangeRoles: roles },
  });

const makeMemberResult = (overrides: any = {}) => ({
  ...factory.sharedSpaceMember(),
  name: 'Test User',
  email: 'test@immich.cloud',
  profileImagePath: '',
  profileChangedAt: newDate(),
  avatarColor: null as UserAvatarColor | null,
  showInTimeline: true,
  sharePersonMetadata: true,
  ...overrides,
});

/** Helper to build an editor/viewer/owner space membership for the album folders tests below. */
const setupAlbumFolderEditor = (mocks: ServiceMocks, role: SharedSpaceRole = SharedSpaceRole.Editor) => {
  const auth = factory.auth({ user: { isAdmin: false } });
  const space = factory.sharedSpace({ faceRecognitionEnabled: false });
  mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ spaceId: space.id, userId: auth.user.id, role }));
  return { auth, space };
};

const albumFolderRow = (overrides: Partial<Record<string, unknown>> = {}) => ({
  id: newUuid(),
  spaceId: newUuid(),
  parentId: null,
  name: 'Trips',
  createdById: newUuid(),
  createdAt: newDate(),
  updatedAt: newDate(),
  createId: newUuid(),
  updateId: newUuid(),
  ...overrides,
});

/** Helper to build a space-owner + linkable-album fixture for the linkAlbum-with-a-folder tests below. */
const setupAlbumLink = (mocks: ServiceMocks) => {
  const auth = factory.auth({ user: { isAdmin: false } });
  const space = factory.sharedSpace({ faceRecognitionEnabled: false });
  const albumId = newUuid();
  mocks.sharedSpace.getMember.mockResolvedValue(
    makeMemberResult({ spaceId: space.id, userId: auth.user.id, role: SharedSpaceRole.Owner }),
  );
  mocks.access.album.checkOwnerAccess.mockResolvedValue(new Set([albumId]));
  mocks.access.album.checkSharedAlbumAccess.mockResolvedValue(new Set());
  mocks.sharedSpace.addAlbum.mockResolvedValue({ spaceId: space.id, albumId } as any);
  mocks.sharedSpace.getById.mockResolvedValue(space);
  mocks.sharedSpace.update.mockResolvedValue(space);
  mocks.album.getById.mockResolvedValue({ albumName: 'Rome' } as any);
  mocks.sharedSpace.logActivity.mockResolvedValue(void 0);
  return { auth, space, albumId };
};

/** Helper to build a move fixture (folder + destination target) for the updateAlbumFolder move tests below. */
const setupAlbumFolderMove = (
  mocks: ServiceMocks,
  folderOverrides: Partial<Record<string, unknown>> = {},
  // eslint-disable-next-line unicorn/no-unnecessary-parameters
  targetOverrides: Partial<Record<string, unknown>> = {},
) => {
  const { auth, space } = setupAlbumFolderEditor(mocks);
  const folder = albumFolderRow({ spaceId: space.id, name: 'Trips', ...folderOverrides });
  const target = albumFolderRow({ spaceId: space.id, name: 'Archive', ...targetOverrides });
  mocks.sharedSpace.getAlbumFolderById.mockImplementation((_s: string, id: string) =>
    Promise.resolve(id === folder.id ? folder : id === target.id ? target : undefined),
  );
  mocks.sharedSpace.getAlbumFolderAncestors.mockResolvedValue([{ id: target.id, parentId: null, name: 'Archive' }]);
  mocks.sharedSpace.getAlbumFolderSubtree.mockResolvedValue([{ id: folder.id, depth: 0 }]);
  mocks.sharedSpace.moveAlbumFolderChecked.mockResolvedValue('ok');
  return { auth, space, folder, target };
};

const makeRichRow = (over: Record<string, unknown> = {}) => {
  const albumId = newUuid();
  const ownerUser = factory.user({ name: 'Owner One' });
  return {
    id: albumId,
    albumName: 'My Album',
    description: '',
    albumThumbnailAssetId: null,
    createdAt: new Date('2024-06-01T00:00:00.000Z'),
    updatedAt: new Date('2024-06-02T00:00:00.000Z'),
    isActivityEnabled: true,
    order: AssetOrder.Desc,
    ownerId: ownerUser.id,
    albumUsers: [{ role: AlbumUserRole.Owner, user: ownerUser }],
    sharedLinks: [],
    addedById: newUuid(),
    showInTimeline: true,
    linkedAt: new Date('2025-01-01T00:00:00.000Z'),
    ...over,
  };
};

const arrange = (mocks: ServiceMocks, rows: Record<string, unknown>[], metadata: unknown[] = []) => {
  const auth = factory.auth({ user: { isAdmin: false } });
  const space = factory.sharedSpace();
  mocks.sharedSpace.getMember.mockResolvedValue(
    makeMemberResult({ spaceId: space.id, userId: auth.user.id, role: SharedSpaceRole.Viewer }),
  );
  mocks.sharedSpace.getLinkedAlbums.mockResolvedValue(rows as any);
  mocks.album.getMetadataForIds.mockResolvedValue(metadata as any);
  mocks.sharedSpace.getHiddenAlbumIdsForUser.mockResolvedValue([]);
  return { auth, space };
};

const getQueuedSpacePersonSuggestionScans = (mocks: ServiceMocks) =>
  mocks.job.queue.mock.calls.map(([job]) => job).filter((job) => job.name === JobName.SpacePersonSuggestionScan);

const makeSpacePersonMetadataBackfillScanCandidate = (id: string, spaceId: string) =>
  factory.sharedSpacePerson({
    id,
    spaceId,
    identityId: newUuid(),
    name: '',
    nameSource: 'none',
    isHidden: false,
    type: 'person',
  });

const setupStrictReconciliationFixture = (
  mocks: ServiceMocks,
  overrides: {
    localPerson?: Record<string, unknown>;
    spacePerson?: Record<string, unknown>;
    spacePeople?: Array<Record<string, unknown>>;
  } = {},
) => {
  mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: 'space-1', faceRecognitionEnabled: true }));
  mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ spaceId: 'space-1', userId: 'member-1' }));
  const spacePeople = overrides.spacePeople ?? [
    {
      id: 'space-person-1',
      name: '',
      type: 'person',
      identityId: 'space-identity',
      isHidden: false,
      faceCount: 1,
      representativeFaceId: 'space-face-1',
      representativeFaceSource: 'auto',
      embedding: '[1,2,3]',
      ...overrides.spacePerson,
    },
  ];
  mocks.sharedSpace.getSpacePersonsWithEmbeddings.mockResolvedValue(spacePeople as any);
  // The claim re-reads its space person before applying (stale-claim guard).
  mocks.sharedSpace.getPersonById.mockImplementation(
    (id: string) => Promise.resolve(spacePeople.find((person) => person.id === id)) as any,
  );
  mocks.faceSearch.searchFaces.mockResolvedValue([
    { id: 'local-face-1', personGroupId: 'local-person-1', distance: 0.2 },
  ]);
  mocks.person.getByGroupIdOnly.mockResolvedValue(
    factory.person({
      personGroupId: 'local-person-1',
      ownerId: 'member-1',
      type: 'person',
      isHidden: false,
      ...overrides.localPerson,
    }),
  );
  mocks.faceIdentity.ensurePersonIdentity.mockResolvedValue({ id: 'local-identity', type: 'person' } as any);
  mocks.faceIdentity.getMergeConflicts.mockResolvedValue({
    personalProfileConflictCount: 0,
    spaceProfileConflictCount: 0,
  });
};

const setupIdentityBackedDedupFixture = (
  mocks: ServiceMocks,
  input: {
    sourceHidden?: boolean;
    sourceIdentityId?: string | null;
    targetIdentityId?: string | null;
    includeThirdPerson?: boolean;
  } = {},
) => {
  const spaceId = 'space-1';
  const targetIdentityId = input.targetIdentityId === undefined ? 'target-identity' : input.targetIdentityId;
  const sourceIdentityId = input.sourceIdentityId === undefined ? 'source-identity' : input.sourceIdentityId;

  mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true }));
  mocks.sharedSpace.getSpacePersonsWithEmbeddings.mockResolvedValueOnce([
    {
      id: 'target-space-person',
      name: '',
      type: 'person',
      identityId: targetIdentityId,
      isHidden: false,
      faceCount: 2,
      representativeFaceId: 'face-target',
      representativeFaceSource: 'auto',
      embedding: '[1,2,3]',
    },
    {
      id: 'source-space-person',
      name: '',
      type: 'person',
      identityId: sourceIdentityId,
      isHidden: input.sourceHidden ?? false,
      faceCount: 1,
      representativeFaceId: 'face-source',
      representativeFaceSource: 'auto',
      embedding: '[1,2,4]',
    },
    ...(input.includeThirdPerson
      ? [
          {
            id: 'third-space-person',
            name: '',
            type: 'person',
            identityId: 'third-identity',
            isHidden: false,
            faceCount: 1,
            representativeFaceId: 'face-third',
            representativeFaceSource: 'auto',
            embedding: '[1,2,5]',
          },
        ]
      : []),
  ] as any);
  mocks.sharedSpace.getSpacePersonsWithEmbeddings.mockResolvedValueOnce([
    {
      id: 'target-space-person',
      name: '',
      type: 'person',
      identityId: targetIdentityId,
      isHidden: false,
      faceCount: 3,
      representativeFaceId: 'face-target',
      representativeFaceSource: 'auto',
      embedding: '[1,2,3]',
    },
  ] as any);
  mocks.sharedSpace.findClosestSpacePerson.mockResolvedValue([
    { personId: 'source-space-person', name: '', distance: 0.2, identityId: sourceIdentityId, type: 'person' },
  ]);
  mocks.sharedSpace.getPersonById.mockResolvedValue({
    id: 'target-space-person',
    spaceId,
    identityId: targetIdentityId,
  } as any);
  mocks.sharedSpace.getIdentityEvidenceForSpacePerson.mockResolvedValue(
    [targetIdentityId, sourceIdentityId]
      .filter((identityId): identityId is string => !!identityId)
      .map((identityId) => ({ identityId, type: 'person', supportingFaceCount: 1 })),
  );
  mocks.sharedSpace.reassignPersonFacesSafe.mockResolvedValue(void 0 as any);
  mocks.sharedSpace.migrateAliases.mockResolvedValue(void 0 as any);
  mocks.sharedSpace.migrateAliases.mockResolvedValue(void 0 as any);
  mocks.sharedSpace.deletePerson.mockResolvedValue(void 0 as any);
};

const useIdentityMergePropagation = (sut: SharedSpaceService) => {
  const identityMergePropagation = {
    mergeSpacePeople: vi.fn().mockResolvedValue(void 0),
  };
  (
    sut as unknown as { identityMergePropagationService: typeof identityMergePropagation }
  ).identityMergePropagationService = identityMergePropagation;

  return identityMergePropagation;
};

/** The cross-owner authorizer the in-space merge hands to the planner (src/utils/merge-policy.ts). */
type SpaceMergeAuthorizerFn = (plan: {
  collapsedOwnerIds: string[];
  repointedOwnerIds: string[];
  unrepairableSpaceCollapseIds: string[];
}) => Promise<void>;

type EditorSetupOptions = {
  callerRole?: SharedSpaceRole;
  targetRole?: SharedSpaceRole;
  add?: boolean | null;
  roles?: boolean | null;
  server?: [boolean, boolean];
};

const setupEditorManagement = (mocks: ServiceMocks, opts: EditorSetupOptions) => {
  const auth = factory.auth();
  const spaceId = newUuid();
  const targetId = newUuid();
  const space = factory.sharedSpace({
    id: spaceId,
    createdById: newUuid(),
    editorsCanAddMembers: opts.add ?? null,
    editorsCanChangeRoles: opts.roles ?? null,
  });
  mockServerConfig(mocks, ...(opts.server ?? [false, false]));
  mocks.sharedSpace.getById.mockResolvedValue(space);
  mocks.sharedSpace.getLinkedAlbumIds.mockResolvedValue([]);
  mocks.sharedSpace.logActivity.mockResolvedValue(void 0);
  const target = opts.targetRole ? makeMemberResult({ spaceId, userId: targetId, role: opts.targetRole }) : undefined;
  let added = false;
  mocks.sharedSpace.getMember.mockImplementation((_space: string, userId: string) => {
    if (userId === auth.user.id) {
      return Promise.resolve(makeMemberResult({ spaceId, userId, role: opts.callerRole ?? SharedSpaceRole.Editor }));
    }
    if (userId === targetId) {
      return Promise.resolve(
        target ?? (added ? makeMemberResult({ spaceId, userId, role: SharedSpaceRole.Viewer }) : undefined),
      );
    }
    return Promise.resolve(void 0);
  });
  mocks.sharedSpace.addMember.mockImplementation(() => {
    added = true;
    return Promise.resolve(factory.sharedSpaceMember());
  });
  mocks.sharedSpace.updateMember.mockResolvedValue(factory.sharedSpaceMember());
  return { auth, spaceId, targetId };
};

const inviterActivityRow = (type: string, invitedByName: string | null) => ({
  id: newUuid(),
  type,
  data: { role: 'viewer', invitedById: newUuid() },
  createdAt: new Date('2026-03-10T12:00:00Z'),
  userId: newUuid(),
  name: 'Ben',
  email: 'ben@example.com',
  profileImagePath: '',
  avatarColor: null,
  invitedByName,
});

describe(SharedSpaceService.name, () => {
  let sut: SharedSpaceService;
  let mocks: ServiceMocks;

  beforeEach(() => {
    ({ sut, mocks } = newTestService(SharedSpaceService));
    // Face suggestions ship enabled, so the rename / metadata-backfill paths now get past
    // `areSpacePersonSuggestionsEnabled` and ask whether the space has face recognition on. Default to off
    // so tests that aren't about suggestion queueing stay the no-op they were written as; the tests that do
    // care stub `getById` themselves.
    mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ faceRecognitionEnabled: false }));
    mocks.sharedSpace.hasPetsBySpaceId.mockResolvedValue(false);
    mocks.sharedSpace.getAlbumNamesByIds.mockResolvedValue([]);
    mocks.sharedSpace.recountPersons.mockResolvedValue(void 0);
    mocks.sharedSpace.isAssetInSpace.mockResolvedValue(true);
    mocks.sharedSpace.getPersonFaceAssignmentsForSpace.mockResolvedValue([]);
    mocks.sharedSpace.removePersonFaceAssignmentsForSpaceFace.mockResolvedValue([]);
    mocks.sharedSpace.deleteOrphanedPersonsByIds.mockResolvedValue(void 0);
    mocks.sharedSpace.isFaceInSpace.mockResolvedValue(true);
    mocks.sharedSpace.getAssetIdForFace.mockResolvedValue(newUuid());
    mocks.asset.getForThumbnail.mockResolvedValue({ path: '/path/to/asset/thumbnail.jpg' } as any);
    mocks.sharedSpace.getPersonById.mockResolvedValue(void 0 as any);
    mocks.sharedSpace.getSpacePersonByIdentity.mockResolvedValue(void 0 as any);
    mocks.sharedSpace.getMetadataInheritanceCandidates.mockResolvedValue([]);
    mocks.sharedSpace.getSpaceAssetAdder.mockResolvedValue({ addedById: null });
    mocks.sharedSpace.getSpacePersonAssetAdderIds.mockResolvedValue([]);
    mocks.sharedSpace.getSpacePersonMetadataBackfillPage.mockResolvedValue([]);
    mocks.sharedSpace.getIdentityEvidenceForSpacePerson.mockResolvedValue([]);
    mocks.sharedSpace.getLinkedAlbumCount.mockResolvedValue(0);
    mocks.sharedSpace.getFaceIdsForPerson.mockResolvedValue([]);
    (mocks.sharedSpace as any).getPeopleFaceStatisticsBySpaceId ??= vi.fn();
    mocks.faceIdentity.mergeIdentities.mockResolvedValue({
      personalProfileConflictCount: 0,
      spaceProfileConflictCount: 0,
    });
    // Default: no stacks — expansion is the identity. Individual tests override
    // this to exercise stack-atomic add/remove (#751).
    mocks.sharedSpace.getStackedAssetIds.mockImplementation((ids: string[]) => Promise.resolve(ids));
    // Default: treat every selected asset as a direct member and remove exactly what was asked (the
    // real repo filters to direct members and returns the deleted ids — see the medium S5 test).
    mocks.sharedSpace.getDirectAssetIds.mockImplementation((_spaceId: string, ids: string[]) => Promise.resolve(ids));
  });

  it('should work', () => {
    expect(sut).toBeDefined();
  });

  describe('create', () => {
    it('should create space and add creator as owner', async () => {
      const auth = factory.auth();
      const space = factory.sharedSpace({ createdById: auth.user.id });

      mocks.sharedSpace.create.mockResolvedValue(space);
      mocks.sharedSpace.addMember.mockResolvedValue(
        factory.sharedSpaceMember({
          spaceId: space.id,
          userId: auth.user.id,
          role: SharedSpaceRole.Owner,
        }),
      );

      const result = await sut.create(auth, { name: 'Test Space' });

      expect(result.id).toBe(space.id);
      expect(result.name).toBe('Test Space');
      expect(result.createdById).toBe(auth.user.id);
      expect(result.faceRecognitionEnabled).toBe(true);

      expect(mocks.sharedSpace.create).toHaveBeenCalledWith({
        name: 'Test Space',
        description: null,
        color: 'primary',
        createdById: auth.user.id,
      });

      expect(mocks.sharedSpace.addMember).toHaveBeenCalledWith({
        spaceId: space.id,
        userId: auth.user.id,
        role: SharedSpaceRole.Owner,
      });
    });

    it('should pass description when provided', async () => {
      const auth = factory.auth();
      const space = factory.sharedSpace({ createdById: auth.user.id, description: 'A cool space' });

      mocks.sharedSpace.create.mockResolvedValue(space);
      mocks.sharedSpace.addMember.mockResolvedValue(
        factory.sharedSpaceMember({
          spaceId: space.id,
          userId: auth.user.id,
          role: SharedSpaceRole.Owner,
        }),
      );

      const result = await sut.create(auth, { name: 'Test Space', description: 'A cool space' });

      expect(result.description).toBe('A cool space');
      expect(mocks.sharedSpace.create).toHaveBeenCalledWith({
        name: 'Test Space',
        description: 'A cool space',
        color: 'primary',
        createdById: auth.user.id,
      });
    });

    it('should pass color when provided', async () => {
      const auth = factory.auth();
      const space = factory.sharedSpace({ createdById: auth.user.id, color: 'blue' });

      mocks.sharedSpace.create.mockResolvedValue(space);
      mocks.sharedSpace.addMember.mockResolvedValue(
        factory.sharedSpaceMember({
          spaceId: space.id,
          userId: auth.user.id,
          role: SharedSpaceRole.Owner,
        }),
      );

      const result = await sut.create(auth, { name: 'Test Space', color: UserAvatarColor.Blue });

      expect(result.color).toBe('blue');
      expect(mocks.sharedSpace.create).toHaveBeenCalledWith({
        name: 'Test Space',
        description: null,
        color: UserAvatarColor.Blue,
        createdById: auth.user.id,
      });
    });

    it('should default color to primary when not provided', async () => {
      const auth = factory.auth();
      const space = factory.sharedSpace({ createdById: auth.user.id, color: 'primary' });

      mocks.sharedSpace.create.mockResolvedValue(space);
      mocks.sharedSpace.addMember.mockResolvedValue(
        factory.sharedSpaceMember({
          spaceId: space.id,
          userId: auth.user.id,
          role: SharedSpaceRole.Owner,
        }),
      );

      const result = await sut.create(auth, { name: 'Test Space' });

      expect(result.color).toBe('primary');
      expect(mocks.sharedSpace.create).toHaveBeenCalledWith({
        name: 'Test Space',
        description: null,
        color: 'primary',
        createdById: auth.user.id,
      });
    });
  });

  describe('getAll', () => {
    it('should return all spaces for user', async () => {
      const auth = factory.auth();
      const space1 = factory.sharedSpace({ name: 'Space 1' });
      const space2 = factory.sharedSpace({ name: 'Space 2' });

      mocks.sharedSpace.getAllByUserId.mockResolvedValue([space1, space2]);
      mocks.sharedSpace.getMembers.mockResolvedValue([]);
      mocks.sharedSpace.getAssetSummary.mockResolvedValue({ count: 0, recentAssets: [] });
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ lastViewedAt: null }));

      const result = await sut.getAll(auth);

      expect(result).toHaveLength(2);
      expect(result[0].name).toBe('Space 1');
      expect(result[0].faceRecognitionEnabled).toBe(true);
      expect(result[1].name).toBe('Space 2');
      expect(mocks.sharedSpace.getAllByUserId).toHaveBeenCalledWith(auth.user.id);
    });

    it('should include thumbnailAssetId in response', async () => {
      const auth = factory.auth();
      const thumbnailAssetId = newUuid();
      const space = factory.sharedSpace({ name: 'Space With Thumbnail', thumbnailAssetId });

      mocks.sharedSpace.getAllByUserId.mockResolvedValue([space]);
      mocks.sharedSpace.getMembers.mockResolvedValue([]);
      mocks.sharedSpace.getAssetSummary.mockResolvedValue({ count: 0, recentAssets: [] });
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ lastViewedAt: null }));

      const result = await sut.getAll(auth);

      expect(result).toHaveLength(1);
      expect(result[0].thumbnailAssetId).toBe(thumbnailAssetId);
    });

    it('should include member info and counts for each space', async () => {
      const auth = factory.auth();
      const space = factory.sharedSpace({ name: 'Space 1' });
      const member1 = makeMemberResult({ spaceId: space.id, name: 'User 1', role: SharedSpaceRole.Owner });
      const member2 = makeMemberResult({ spaceId: space.id, name: 'User 2', role: SharedSpaceRole.Viewer });

      mocks.sharedSpace.getAllByUserId.mockResolvedValue([space]);
      mocks.sharedSpace.getMembers.mockResolvedValue([member1, member2]);
      mocks.sharedSpace.getAssetSummary.mockResolvedValue({ count: 10, recentAssets: [] });
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ lastViewedAt: null }));

      const result = await sut.getAll(auth);

      expect(result).toHaveLength(1);
      expect(result[0].memberCount).toBe(2);
      expect(result[0].assetCount).toBe(10);
      expect(result[0].members).toHaveLength(2);
      expect(result[0].members![0].name).toBe('User 1');
      expect(result[0].members![1].name).toBe('User 2');
    });

    it('should include color in response', async () => {
      const auth = factory.auth();
      const space = factory.sharedSpace({ name: 'Blue Space', color: 'blue' });

      mocks.sharedSpace.getAllByUserId.mockResolvedValue([space]);
      mocks.sharedSpace.getMembers.mockResolvedValue([]);
      mocks.sharedSpace.getAssetSummary.mockResolvedValue({ count: 0, recentAssets: [] });
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ lastViewedAt: null }));

      const result = await sut.getAll(auth);

      expect(result[0].color).toBe('blue');
    });

    it('should return null color when space has no color set', async () => {
      const auth = factory.auth();
      const space = factory.sharedSpace({ color: null });

      mocks.sharedSpace.getAllByUserId.mockResolvedValue([space]);
      mocks.sharedSpace.getMembers.mockResolvedValue([]);
      mocks.sharedSpace.getAssetSummary.mockResolvedValue({ count: 0, recentAssets: [] });
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ lastViewedAt: null }));

      const result = await sut.getAll(auth);

      expect(result[0].color).toBeNull();
    });

    it('should include recentAssetIds and thumbhashes', async () => {
      const auth = factory.auth();
      const space = factory.sharedSpace();
      const recentAssets = [
        { id: newUuid(), thumbhash: Buffer.from('abc123') },
        { id: newUuid(), thumbhash: Buffer.from('def456') },
      ];

      mocks.sharedSpace.getAllByUserId.mockResolvedValue([space]);
      mocks.sharedSpace.getMembers.mockResolvedValue([]);
      mocks.sharedSpace.getAssetSummary.mockResolvedValue({ count: 5, recentAssets });
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ lastViewedAt: null }));

      const result = await sut.getAll(auth);

      expect(result[0].recentAssetIds).toEqual([recentAssets[0].id, recentAssets[1].id]);
      expect(result[0].recentAssetThumbhashes).toEqual(['YWJjMTIz', 'ZGVmNDU2']);
    });

    it('should drop both id and thumbhash when thumbhash is null (parallel-array contract)', async () => {
      const auth = factory.auth();
      const space = factory.sharedSpace();
      const recentAssets = [
        { id: newUuid(), thumbhash: Buffer.from('abc123') },
        { id: newUuid(), thumbhash: null },
        { id: newUuid(), thumbhash: Buffer.from('def456') },
      ];

      mocks.sharedSpace.getAllByUserId.mockResolvedValue([space]);
      mocks.sharedSpace.getMembers.mockResolvedValue([]);
      mocks.sharedSpace.getAssetSummary.mockResolvedValue({ count: 5, recentAssets });
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ lastViewedAt: null }));

      const result = await sut.getAll(auth);

      expect(result[0].recentAssetIds).toEqual([recentAssets[0].id, recentAssets[2].id]);
      expect(result[0].recentAssetThumbhashes).toEqual(['YWJjMTIz', 'ZGVmNDU2']);
    });

    it('should return empty arrays for spaces with no assets', async () => {
      const auth = factory.auth();
      const space = factory.sharedSpace();

      mocks.sharedSpace.getAllByUserId.mockResolvedValue([space]);
      mocks.sharedSpace.getMembers.mockResolvedValue([]);
      mocks.sharedSpace.getAssetSummary.mockResolvedValue({ count: 0, recentAssets: [] });
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ lastViewedAt: null }));

      const result = await sut.getAll(auth);

      expect(result[0].recentAssetIds).toEqual([]);
      expect(result[0].recentAssetThumbhashes).toEqual([]);
    });

    it('should include lastActivityAt in response', async () => {
      const auth = factory.auth();
      const lastActivity = new Date('2026-03-05T12:00:00.000Z');
      const space = factory.sharedSpace({ lastActivityAt: lastActivity });

      mocks.sharedSpace.getAllByUserId.mockResolvedValue([space]);
      mocks.sharedSpace.getMembers.mockResolvedValue([]);
      mocks.sharedSpace.getAssetSummary.mockResolvedValue({ count: 0, recentAssets: [] });
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ lastViewedAt: null }));

      const result = await sut.getAll(auth);

      expect(result[0].lastActivityAt).toBe(lastActivity.toISOString());
    });

    it('should return newAssetCount when member has lastViewedAt', async () => {
      const auth = factory.auth();
      const lastViewed = new Date('2024-01-01');
      const space = factory.sharedSpace();
      mocks.sharedSpace.getAllByUserId.mockResolvedValue([space]);
      mocks.sharedSpace.getMembers.mockResolvedValue([]);
      mocks.sharedSpace.getAssetSummary.mockResolvedValue({ count: 5, recentAssets: [] });
      mocks.sharedSpace.getMember.mockResolvedValue(
        makeMemberResult({ role: SharedSpaceRole.Owner, lastViewedAt: lastViewed }),
      );
      mocks.sharedSpace.getNewAssetCount.mockResolvedValue(3);
      mocks.sharedSpace.getLastContributor.mockResolvedValue({ id: 'user-2', name: 'Marie' });

      const result = await sut.getAll(auth);

      expect(result[0].newAssetCount).toBe(3);
      expect(result[0].lastContributor).toEqual({ id: 'user-2', name: 'Marie' });
    });

    it('should return newAssetCount equal to assetCount when lastViewedAt is null', async () => {
      const auth = factory.auth();
      const space = factory.sharedSpace();
      mocks.sharedSpace.getAllByUserId.mockResolvedValue([space]);
      mocks.sharedSpace.getMembers.mockResolvedValue([]);
      mocks.sharedSpace.getAssetSummary.mockResolvedValue({ count: 5, recentAssets: [] });
      mocks.sharedSpace.getMember.mockResolvedValue(
        makeMemberResult({ role: SharedSpaceRole.Owner, lastViewedAt: null }),
      );

      const result = await sut.getAll(auth);

      expect(result[0].newAssetCount).toBe(5);
      expect(result[0].lastContributor).toBeNull();
    });

    it('should return newAssetCount 0 when no new assets since lastViewedAt', async () => {
      const auth = factory.auth();
      const space = factory.sharedSpace();
      mocks.sharedSpace.getAllByUserId.mockResolvedValue([space]);
      mocks.sharedSpace.getMembers.mockResolvedValue([]);
      mocks.sharedSpace.getAssetSummary.mockResolvedValue({ count: 5, recentAssets: [] });
      mocks.sharedSpace.getMember.mockResolvedValue(
        makeMemberResult({ role: SharedSpaceRole.Owner, lastViewedAt: new Date() }),
      );
      mocks.sharedSpace.getNewAssetCount.mockResolvedValue(0);

      const result = await sut.getAll(auth);

      expect(result[0].newAssetCount).toBe(0);
      expect(result[0].lastContributor).toBeNull();
    });

    it('includes albumCount from getLinkedAlbumCount for each space', async () => {
      const auth = factory.auth();
      const space = factory.sharedSpace({ name: 'Space 1' });

      mocks.sharedSpace.getAllByUserId.mockResolvedValue([space]);
      mocks.sharedSpace.getMembers.mockResolvedValue([]);
      mocks.sharedSpace.getAssetSummary.mockResolvedValue({ count: 0, recentAssets: [] });
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ lastViewedAt: null }));
      mocks.sharedSpace.getLinkedAlbumCount.mockResolvedValue(3);

      const result = await sut.getAll(auth);

      expect(result[0].albumCount).toBe(3);
      expect(mocks.sharedSpace.getLinkedAlbumCount).toHaveBeenCalledWith(space.id);
    });

    it('reports albumCount per space independently', async () => {
      const auth = factory.auth();
      const spaceA = factory.sharedSpace({ name: 'A' });
      const spaceB = factory.sharedSpace({ name: 'B' });

      mocks.sharedSpace.getAllByUserId.mockResolvedValue([spaceA, spaceB]);
      mocks.sharedSpace.getMembers.mockResolvedValue([]);
      mocks.sharedSpace.getAssetSummary.mockResolvedValue({ count: 0, recentAssets: [] });
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ lastViewedAt: null }));
      mocks.sharedSpace.getLinkedAlbumCount.mockResolvedValueOnce(2).mockResolvedValueOnce(0);

      const result = await sut.getAll(auth);

      expect(result[0].albumCount).toBe(2);
      expect(result[1].albumCount).toBe(0);
    });
  });

  describe('get', () => {
    it('should return space with counts when user is member', async () => {
      const auth = factory.auth();
      const space = factory.sharedSpace();
      const member = makeMemberResult({
        spaceId: space.id,
        userId: auth.user.id,
        role: SharedSpaceRole.Viewer,
      });

      mocks.sharedSpace.getMember.mockResolvedValue(member);
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getMembers.mockResolvedValue([member, makeMemberResult()]);
      mocks.sharedSpace.getAssetSummary.mockResolvedValue({ count: 5, recentAssets: [] });

      const result = await sut.get(auth, space.id);

      expect(result.id).toBe(space.id);
      expect(result.memberCount).toBe(2);
      expect(result.assetCount).toBe(5);
      expect(result.faceRecognitionEnabled).toBe(true);
      expect(result.petsEnabled).toBe(true);
    });

    it('should return faceRecognitionEnabled=false when disabled', async () => {
      const auth = factory.auth();
      const space = factory.sharedSpace({ faceRecognitionEnabled: false });
      const member = makeMemberResult({
        spaceId: space.id,
        userId: auth.user.id,
        role: SharedSpaceRole.Viewer,
      });

      mocks.sharedSpace.getMember.mockResolvedValue(member);
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getMembers.mockResolvedValue([member]);
      mocks.sharedSpace.getAssetSummary.mockResolvedValue({ count: 0, recentAssets: [] });

      const result = await sut.get(auth, space.id);

      expect(result.faceRecognitionEnabled).toBe(false);
    });

    it('should return thumbnailAssetId when set', async () => {
      const auth = factory.auth();
      const thumbnailAssetId = newUuid();
      const space = factory.sharedSpace({ thumbnailAssetId });
      const member = makeMemberResult({
        spaceId: space.id,
        userId: auth.user.id,
        role: SharedSpaceRole.Viewer,
      });

      mocks.sharedSpace.getMember.mockResolvedValue(member);
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getMembers.mockResolvedValue([member]);
      mocks.sharedSpace.getAssetSummary.mockResolvedValue({ count: 3, recentAssets: [] });

      const result = await sut.get(auth, space.id);

      expect(result.thumbnailAssetId).toBe(thumbnailAssetId);
    });

    it('should return null thumbnailAssetId when not explicitly set', async () => {
      const auth = factory.auth();
      const space = factory.sharedSpace({ thumbnailAssetId: null });
      const member = makeMemberResult({
        spaceId: space.id,
        userId: auth.user.id,
        role: SharedSpaceRole.Viewer,
      });

      mocks.sharedSpace.getMember.mockResolvedValue(member);
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getMembers.mockResolvedValue([member]);
      mocks.sharedSpace.getAssetSummary.mockResolvedValue({ count: 5, recentAssets: [] });

      const result = await sut.get(auth, space.id);

      expect(result.thumbnailAssetId).toBeNull();
    });

    it('should clear thumbnailAssetId when the cover asset has been deleted', async () => {
      const auth = factory.auth();
      const deletedAssetId = newUuid();
      const space = factory.sharedSpace({ thumbnailAssetId: deletedAssetId });
      const member = makeMemberResult({
        spaceId: space.id,
        userId: auth.user.id,
        role: SharedSpaceRole.Viewer,
      });

      mocks.sharedSpace.getMember.mockResolvedValue(member);
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getMembers.mockResolvedValue([member]);
      mocks.sharedSpace.getAssetSummary.mockResolvedValue({ count: 0, recentAssets: [] });
      mocks.sharedSpace.update.mockResolvedValue(factory.sharedSpace({ id: space.id, thumbnailAssetId: null }));

      const result = await sut.get(auth, space.id);

      expect(result.thumbnailAssetId).toBeNull();
      expect(mocks.sharedSpace.update).toHaveBeenCalledWith(space.id, { thumbnailAssetId: null });
    });

    it('should clear thumbnailAssetId when the cover asset was deleted but other assets remain', async () => {
      const auth = factory.auth();
      const deletedAssetId = newUuid();
      const activeAssetId = newUuid();
      const space = factory.sharedSpace({ thumbnailAssetId: deletedAssetId });
      const member = makeMemberResult({
        spaceId: space.id,
        userId: auth.user.id,
        role: SharedSpaceRole.Viewer,
      });

      mocks.sharedSpace.getMember.mockResolvedValue(member);
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getMembers.mockResolvedValue([member]);
      mocks.sharedSpace.getAssetSummary.mockResolvedValue({
        count: 1,
        recentAssets: [{ id: activeAssetId, thumbhash: null }],
      });
      mocks.sharedSpace.update.mockResolvedValue(factory.sharedSpace({ id: space.id, thumbnailAssetId: null }));

      const result = await sut.get(auth, space.id);

      expect(result.thumbnailAssetId).toBeNull();
      expect(mocks.sharedSpace.update).toHaveBeenCalledWith(space.id, { thumbnailAssetId: null });
    });

    it('should keep thumbnailAssetId when it is still an active asset', async () => {
      const auth = factory.auth();
      const coverAssetId = newUuid();
      const space = factory.sharedSpace({ thumbnailAssetId: coverAssetId });
      const member = makeMemberResult({
        spaceId: space.id,
        userId: auth.user.id,
        role: SharedSpaceRole.Viewer,
      });

      mocks.sharedSpace.getMember.mockResolvedValue(member);
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getMembers.mockResolvedValue([member]);
      mocks.sharedSpace.getAssetSummary.mockResolvedValue({
        count: 3,
        recentAssets: [
          { id: coverAssetId, thumbhash: null },
          { id: newUuid(), thumbhash: null },
          { id: newUuid(), thumbhash: null },
        ],
      });

      const result = await sut.get(auth, space.id);

      expect(result.thumbnailAssetId).toBe(coverAssetId);
      expect(mocks.sharedSpace.update).not.toHaveBeenCalled();
    });

    it('should return assetCount of 0 when all assets are deleted', async () => {
      const auth = factory.auth();
      const space = factory.sharedSpace();
      const member = makeMemberResult({
        spaceId: space.id,
        userId: auth.user.id,
        role: SharedSpaceRole.Viewer,
      });

      mocks.sharedSpace.getMember.mockResolvedValue(member);
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getMembers.mockResolvedValue([member]);
      mocks.sharedSpace.getAssetSummary.mockResolvedValue({ count: 0, recentAssets: [] });

      const result = await sut.get(auth, space.id);

      expect(result.assetCount).toBe(0);
    });

    it('should return decremented assetCount after asset deletion', async () => {
      const auth = factory.auth();
      const space = factory.sharedSpace();
      const member = makeMemberResult({
        spaceId: space.id,
        userId: auth.user.id,
        role: SharedSpaceRole.Viewer,
      });

      mocks.sharedSpace.getMember.mockResolvedValue(member);
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getMembers.mockResolvedValue([member]);
      mocks.sharedSpace.getAssetSummary.mockResolvedValue({ count: 2, recentAssets: [] });

      const result = await sut.get(auth, space.id);
      expect(result.assetCount).toBe(2);

      // Simulate deleted asset — repository now returns lower count
      mocks.sharedSpace.getAssetSummary.mockResolvedValue({ count: 1, recentAssets: [] });
      const result2 = await sut.get(auth, space.id);
      expect(result2.assetCount).toBe(1);
    });

    it('should include recentAssetIds and thumbhashes', async () => {
      const auth = factory.auth();
      const space = factory.sharedSpace();
      const member = makeMemberResult({ spaceId: space.id, userId: auth.user.id, role: SharedSpaceRole.Viewer });
      const recentAssets = [
        { id: newUuid(), thumbhash: Buffer.from('thumb1') },
        { id: newUuid(), thumbhash: Buffer.from('thumb2') },
        { id: newUuid(), thumbhash: Buffer.from('thumb3') },
      ];

      mocks.sharedSpace.getMember.mockResolvedValue(member);
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getMembers.mockResolvedValue([member]);
      mocks.sharedSpace.getAssetSummary.mockResolvedValue({ count: 10, recentAssets });

      const result = await sut.get(auth, space.id);

      expect(result.recentAssetIds).toEqual([recentAssets[0].id, recentAssets[1].id, recentAssets[2].id]);
      expect(result.recentAssetThumbhashes).toEqual(['dGh1bWIx', 'dGh1bWIy', 'dGh1bWIz']);
    });

    it('should drop both id and thumbhash when thumbhash is null (parallel-array contract)', async () => {
      const auth = factory.auth();
      const space = factory.sharedSpace();
      const member = makeMemberResult({ spaceId: space.id, userId: auth.user.id, role: SharedSpaceRole.Viewer });
      const recentAssets = [
        { id: newUuid(), thumbhash: Buffer.from('thumb1') },
        { id: newUuid(), thumbhash: null },
        { id: newUuid(), thumbhash: Buffer.from('thumb3') },
      ];

      mocks.sharedSpace.getMember.mockResolvedValue(member);
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getMembers.mockResolvedValue([member]);
      mocks.sharedSpace.getAssetSummary.mockResolvedValue({ count: 10, recentAssets });

      const result = await sut.get(auth, space.id);

      expect(result.recentAssetIds).toEqual([recentAssets[0].id, recentAssets[2].id]);
      expect(result.recentAssetThumbhashes).toEqual(['dGh1bWIx', 'dGh1bWIz']);
    });

    it('should include lastActivityAt in response', async () => {
      const auth = factory.auth();
      const lastActivity = new Date('2026-03-01T00:00:00.000Z');
      const space = factory.sharedSpace({ lastActivityAt: lastActivity });
      const member = makeMemberResult({ spaceId: space.id, userId: auth.user.id, role: SharedSpaceRole.Viewer });

      mocks.sharedSpace.getMember.mockResolvedValue(member);
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getMembers.mockResolvedValue([member]);
      mocks.sharedSpace.getAssetSummary.mockResolvedValue({ count: 0, recentAssets: [] });

      const result = await sut.get(auth, space.id);

      expect(result.lastActivityAt).toBe(lastActivity.toISOString());
    });

    it('should throw when user is not member', async () => {
      const auth = factory.auth();

      mocks.sharedSpace.getMember.mockResolvedValue(void 0);

      await expect(sut.get(auth, newUuid())).rejects.toBeInstanceOf(ForbiddenException);
    });

    it('should include color in response', async () => {
      const auth = factory.auth();
      const space = factory.sharedSpace({ color: 'green' });
      const member = makeMemberResult({
        spaceId: space.id,
        userId: auth.user.id,
        role: SharedSpaceRole.Viewer,
      });

      mocks.sharedSpace.getMember.mockResolvedValue(member);
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getMembers.mockResolvedValue([member]);
      mocks.sharedSpace.getAssetSummary.mockResolvedValue({ count: 0, recentAssets: [] });

      const result = await sut.get(auth, space.id);

      expect(result.color).toBe('green');
    });

    it('should include hasPets=true when space has pet-type persons', async () => {
      const auth = factory.auth();
      const space = factory.sharedSpace({ faceRecognitionEnabled: true });
      const member = makeMemberResult({ spaceId: space.id, userId: auth.user.id, role: SharedSpaceRole.Viewer });

      mocks.sharedSpace.getMember.mockResolvedValue(member);
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getMembers.mockResolvedValue([member]);
      mocks.sharedSpace.getAssetSummary.mockResolvedValue({ count: 0, recentAssets: [] });
      mocks.sharedSpace.hasPetsBySpaceId.mockResolvedValue(true);

      const result = await sut.get(auth, space.id);

      expect(result.hasPets).toBe(true);
    });

    it('should include hasPets=false when space has no pet-type persons', async () => {
      const auth = factory.auth();
      const space = factory.sharedSpace({ faceRecognitionEnabled: true });
      const member = makeMemberResult({ spaceId: space.id, userId: auth.user.id, role: SharedSpaceRole.Viewer });

      mocks.sharedSpace.getMember.mockResolvedValue(member);
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getMembers.mockResolvedValue([member]);
      mocks.sharedSpace.getAssetSummary.mockResolvedValue({ count: 0, recentAssets: [] });
      mocks.sharedSpace.hasPetsBySpaceId.mockResolvedValue(false);

      const result = await sut.get(auth, space.id);

      expect(result.hasPets).toBe(false);
    });

    it('should not query hasPets when face recognition is disabled', async () => {
      const auth = factory.auth();
      const space = factory.sharedSpace({ faceRecognitionEnabled: false });
      const member = makeMemberResult({ spaceId: space.id, userId: auth.user.id, role: SharedSpaceRole.Viewer });

      mocks.sharedSpace.getMember.mockResolvedValue(member);
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getMembers.mockResolvedValue([member]);
      mocks.sharedSpace.getAssetSummary.mockResolvedValue({ count: 0, recentAssets: [] });

      const result = await sut.get(auth, space.id);

      expect(result.hasPets).toBeUndefined();
      expect(mocks.sharedSpace.hasPetsBySpaceId).not.toHaveBeenCalled();
    });

    it('should include lastViewedAt in response', async () => {
      const space = factory.sharedSpace();
      const viewedAt = new Date('2026-03-09T10:00:00Z');
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ lastViewedAt: viewedAt }));
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getMembers.mockResolvedValue([]);
      mocks.sharedSpace.getAssetSummary.mockResolvedValue({ count: 0, recentAssets: [] });
      mocks.sharedSpace.getNewAssetCount.mockResolvedValue(3);

      const result = await sut.get(factory.auth(), space.id);

      expect(result.lastViewedAt).toBe('2026-03-09T10:00:00.000Z');
      expect(result.newAssetCount).toBe(3);
    });
  });

  describe('update', () => {
    it('should no-op and return existing space when dto is empty', async () => {
      const auth = factory.auth();
      const space = factory.sharedSpace();
      const member = makeMemberResult({ spaceId: space.id, userId: auth.user.id, role: SharedSpaceRole.Editor });

      mocks.sharedSpace.getMember.mockResolvedValue(member);
      mocks.sharedSpace.getById.mockResolvedValue(space);

      const result = await sut.update(auth, space.id, {});

      expect(result.id).toBe(space.id);
      expect(mocks.sharedSpace.update).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.logActivity).not.toHaveBeenCalled();
    });

    it('should update when user is owner', async () => {
      const auth = factory.auth();
      const space = factory.sharedSpace();
      const member = makeMemberResult({ spaceId: space.id, userId: auth.user.id, role: SharedSpaceRole.Owner });
      const updatedSpace = { ...space, name: 'Updated Name' };

      mocks.sharedSpace.getMember.mockResolvedValue(member);
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.update.mockResolvedValue(updatedSpace);
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      const result = await sut.update(auth, space.id, { name: 'Updated Name' });

      expect(result.name).toBe('Updated Name');
      expect(mocks.sharedSpace.update).toHaveBeenCalledWith(space.id, {
        name: 'Updated Name',
        description: undefined,
        thumbnailAssetId: undefined,
        thumbnailCropY: undefined,
        color: undefined,
        faceRecognitionEnabled: undefined,
        petsEnabled: undefined,
      });
    });

    it('should update thumbnailAssetId when owner', async () => {
      const auth = factory.auth();
      const space = factory.sharedSpace();
      const thumbnailAssetId = newUuid();
      const member = makeMemberResult({ spaceId: space.id, userId: auth.user.id, role: SharedSpaceRole.Owner });
      const updatedSpace = { ...space, thumbnailAssetId };

      mocks.sharedSpace.getMember.mockResolvedValue(member);
      mocks.sharedSpace.isAssetInSpace.mockResolvedValue(true);
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.update.mockResolvedValue(updatedSpace);
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      const result = await sut.update(auth, space.id, { thumbnailAssetId });

      expect(result.thumbnailAssetId).toBe(thumbnailAssetId);
      expect(mocks.sharedSpace.update).toHaveBeenCalledWith(space.id, {
        name: undefined,
        description: undefined,
        thumbnailAssetId,
        thumbnailCropY: null,
        color: undefined,
        faceRecognitionEnabled: undefined,
        petsEnabled: undefined,
      });
    });

    it('should clear thumbnailAssetId when set to null', async () => {
      const auth = factory.auth();
      const space = factory.sharedSpace({ thumbnailAssetId: newUuid() });
      const member = makeMemberResult({ spaceId: space.id, userId: auth.user.id, role: SharedSpaceRole.Owner });
      const updatedSpace = { ...space, thumbnailAssetId: null };

      mocks.sharedSpace.getMember.mockResolvedValue(member);
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.update.mockResolvedValue(updatedSpace);
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      const result = await sut.update(auth, space.id, { thumbnailAssetId: null });

      expect(result.thumbnailAssetId).toBeNull();
      expect(mocks.sharedSpace.update).toHaveBeenCalledWith(space.id, {
        name: undefined,
        description: undefined,
        thumbnailAssetId: null,
        thumbnailCropY: null,
        color: undefined,
        faceRecognitionEnabled: undefined,
        petsEnabled: undefined,
      });
    });

    it('should allow editor to update thumbnailAssetId', async () => {
      const auth = factory.auth();
      const space = factory.sharedSpace();
      const thumbnailAssetId = newUuid();
      const member = makeMemberResult({ spaceId: space.id, userId: auth.user.id, role: SharedSpaceRole.Editor });

      mocks.sharedSpace.getMember.mockResolvedValue(member);
      mocks.sharedSpace.isAssetInSpace.mockResolvedValue(true);
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.update.mockResolvedValue({ ...space, thumbnailAssetId });
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      const result = await sut.update(auth, space.id, { thumbnailAssetId });

      expect(result.thumbnailAssetId).toBe(thumbnailAssetId);
    });

    it('should reject thumbnailAssetId that is not in the space', async () => {
      const auth = factory.auth();
      const space = factory.sharedSpace();
      const foreignAssetId = newUuid();
      const member = makeMemberResult({ spaceId: space.id, userId: auth.user.id, role: SharedSpaceRole.Editor });

      mocks.sharedSpace.getMember.mockResolvedValue(member);
      mocks.sharedSpace.isAssetInSpace.mockResolvedValue(false);

      await expect(sut.update(auth, space.id, { thumbnailAssetId: foreignAssetId })).rejects.toThrow(
        'Thumbnail asset must belong to the space',
      );

      expect(mocks.sharedSpace.update).not.toHaveBeenCalled();
    });

    it('should allow editor to update name', async () => {
      const auth = factory.auth();
      const space = factory.sharedSpace();
      const member = makeMemberResult({ spaceId: space.id, userId: auth.user.id, role: SharedSpaceRole.Editor });
      const updatedSpace = { ...space, name: 'New Name' };

      mocks.sharedSpace.getMember.mockResolvedValue(member);
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.update.mockResolvedValue(updatedSpace);
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      const result = await sut.update(auth, space.id, { name: 'New Name' });

      expect(result.name).toBe('New Name');
      expect(mocks.sharedSpace.update).toHaveBeenCalledWith(space.id, { name: 'New Name' });
    });

    it('should allow editor to update description', async () => {
      const auth = factory.auth();
      const space = factory.sharedSpace();
      const member = makeMemberResult({ spaceId: space.id, userId: auth.user.id, role: SharedSpaceRole.Editor });
      const updatedSpace = { ...space, description: 'New Description' };

      mocks.sharedSpace.getMember.mockResolvedValue(member);
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.update.mockResolvedValue(updatedSpace);
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      const result = await sut.update(auth, space.id, { description: 'New Description' });

      expect(result.description).toBe('New Description');
      expect(mocks.sharedSpace.update).toHaveBeenCalledWith(space.id, { description: 'New Description' });
    });

    it('should allow owner to update color', async () => {
      const auth = factory.auth();
      const space = factory.sharedSpace();
      const member = makeMemberResult({ spaceId: space.id, userId: auth.user.id, role: SharedSpaceRole.Owner });
      const updatedSpace = { ...space, color: 'blue' };

      mocks.sharedSpace.getMember.mockResolvedValue(member);
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.update.mockResolvedValue(updatedSpace);
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      const result = await sut.update(auth, space.id, { color: UserAvatarColor.Blue });

      expect(result.color).toBe('blue');
      expect(mocks.sharedSpace.update).toHaveBeenCalledWith(space.id, {
        name: undefined,
        description: undefined,
        thumbnailAssetId: undefined,
        thumbnailCropY: undefined,
        color: UserAvatarColor.Blue,
        faceRecognitionEnabled: undefined,
        petsEnabled: undefined,
      });
    });

    it('should allow editor to update color', async () => {
      const auth = factory.auth();
      const space = factory.sharedSpace();
      const member = makeMemberResult({ spaceId: space.id, userId: auth.user.id, role: SharedSpaceRole.Editor });
      const updatedSpace = { ...space, color: 'blue' };

      mocks.sharedSpace.getMember.mockResolvedValue(member);
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.update.mockResolvedValue(updatedSpace);
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      const result = await sut.update(auth, space.id, { color: UserAvatarColor.Blue });

      expect(result.color).toBe('blue');
      expect(mocks.sharedSpace.update).toHaveBeenCalledWith(space.id, { color: UserAvatarColor.Blue });
    });

    it('should not allow viewer to update color', async () => {
      const auth = factory.auth();
      const space = factory.sharedSpace();
      const viewer = makeMemberResult({ spaceId: space.id, userId: auth.user.id, role: SharedSpaceRole.Viewer });

      mocks.sharedSpace.getMember.mockResolvedValue(viewer);

      await expect(sut.update(auth, space.id, { color: UserAvatarColor.Red })).rejects.toBeInstanceOf(
        ForbiddenException,
      );
    });

    it('should not allow editor to update faceRecognitionEnabled', async () => {
      const auth = factory.auth();
      const space = factory.sharedSpace();
      const member = makeMemberResult({ spaceId: space.id, userId: auth.user.id, role: SharedSpaceRole.Editor });

      mocks.sharedSpace.getMember.mockResolvedValue(member);

      await expect(sut.update(auth, space.id, { faceRecognitionEnabled: true })).rejects.toBeInstanceOf(
        ForbiddenException,
      );
      expect(mocks.sharedSpace.update).not.toHaveBeenCalled();
      expect(mocks.job.queue).not.toHaveBeenCalled();
    });

    it('should not allow editor to update petsEnabled', async () => {
      const auth = factory.auth();
      const space = factory.sharedSpace();
      const member = makeMemberResult({ spaceId: space.id, userId: auth.user.id, role: SharedSpaceRole.Editor });

      mocks.sharedSpace.getMember.mockResolvedValue(member);

      await expect(sut.update(auth, space.id, { petsEnabled: true })).rejects.toBeInstanceOf(ForbiddenException);
      expect(mocks.sharedSpace.update).not.toHaveBeenCalled();
    });

    it('should reject an editor mixing naming and settings fields without writing anything', async () => {
      const auth = factory.auth();
      const space = factory.sharedSpace();
      const member = makeMemberResult({ spaceId: space.id, userId: auth.user.id, role: SharedSpaceRole.Editor });

      mocks.sharedSpace.getMember.mockResolvedValue(member);

      // The role check runs against the WHOLE dto before any write, so the permitted
      // `name` must NOT sneak through alongside the forbidden `petsEnabled`.
      await expect(sut.update(auth, space.id, { name: 'Sneaky', petsEnabled: true })).rejects.toBeInstanceOf(
        ForbiddenException,
      );
      expect(mocks.sharedSpace.update).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.logActivity).not.toHaveBeenCalled();
    });

    it('should not allow a viewer to update name', async () => {
      const auth = factory.auth();
      const space = factory.sharedSpace();
      const member = makeMemberResult({ spaceId: space.id, userId: auth.user.id, role: SharedSpaceRole.Viewer });

      mocks.sharedSpace.getMember.mockResolvedValue(member);

      await expect(sut.update(auth, space.id, { name: 'Nope' })).rejects.toBeInstanceOf(ForbiddenException);
      expect(mocks.sharedSpace.update).not.toHaveBeenCalled();
    });

    it('should attribute an editor rename to the editor in the activity feed', async () => {
      // The feed renders "<user> renamed the space" from this userId. Every existing
      // space_rename activity test uses an Owner, so editor attribution is a newly
      // reachable path with no coverage — an editor's rename must not be logged as
      // the owner's.
      const auth = factory.auth();
      const space = factory.sharedSpace({ name: 'Old Name' });
      const member = makeMemberResult({ spaceId: space.id, userId: auth.user.id, role: SharedSpaceRole.Editor });

      mocks.sharedSpace.getMember.mockResolvedValue(member);
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.update.mockResolvedValue({ ...space, name: 'New Name' });
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      await sut.update(auth, space.id, { name: 'New Name' });

      expect(mocks.sharedSpace.logActivity).toHaveBeenCalledWith({
        spaceId: space.id,
        userId: auth.user.id,
        type: SharedSpaceActivityType.SpaceRename,
        data: { oldName: 'Old Name', newName: 'New Name' },
      });
    });

    it('should not allow viewer to update thumbnailAssetId', async () => {
      const auth = factory.auth();
      const space = factory.sharedSpace();
      const member = makeMemberResult({ spaceId: space.id, userId: auth.user.id, role: SharedSpaceRole.Viewer });

      mocks.sharedSpace.getMember.mockResolvedValue(member);

      await expect(sut.update(auth, space.id, { thumbnailAssetId: newUuid() })).rejects.toBeInstanceOf(
        ForbiddenException,
      );
    });

    it('should throw when user is viewer', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const member = makeMemberResult({ spaceId, userId: auth.user.id, role: SharedSpaceRole.Viewer });

      mocks.sharedSpace.getMember.mockResolvedValue(member);

      await expect(sut.update(auth, spaceId, { name: 'New Name' })).rejects.toBeInstanceOf(ForbiddenException);
    });

    it('should pass thumbnailCropY to repository', async () => {
      const auth = factory.auth();
      const space = factory.sharedSpace();
      const member = makeMemberResult({ spaceId: space.id, userId: auth.user.id, role: SharedSpaceRole.Editor });

      mocks.sharedSpace.getMember.mockResolvedValue(member);
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.update.mockResolvedValue({ ...space, thumbnailCropY: 30 });

      await sut.update(auth, space.id, { thumbnailCropY: 30 });

      expect(mocks.sharedSpace.update).toHaveBeenCalledWith(space.id, expect.objectContaining({ thumbnailCropY: 30 }));
    });

    it('should return thumbnailCropY in response', async () => {
      const auth = factory.auth();
      const space = factory.sharedSpace();
      const member = makeMemberResult({ spaceId: space.id, userId: auth.user.id, role: SharedSpaceRole.Editor });

      mocks.sharedSpace.getMember.mockResolvedValue(member);
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.update.mockResolvedValue({ ...space, thumbnailCropY: 75 });

      const result = await sut.update(auth, space.id, { thumbnailCropY: 75 });

      expect(result.thumbnailCropY).toBe(75);
    });

    it('should clear thumbnailCropY when thumbnailAssetId changes', async () => {
      const auth = factory.auth();
      const space = factory.sharedSpace();
      const member = makeMemberResult({ spaceId: space.id, userId: auth.user.id, role: SharedSpaceRole.Editor });

      mocks.sharedSpace.getMember.mockResolvedValue(member);
      mocks.sharedSpace.isAssetInSpace.mockResolvedValue(true);
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.update.mockResolvedValue({ ...space, thumbnailAssetId: newUuid(), thumbnailCropY: null });
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      await sut.update(auth, space.id, { thumbnailAssetId: newUuid() });

      expect(mocks.sharedSpace.update).toHaveBeenCalledWith(
        space.id,
        expect.objectContaining({ thumbnailCropY: null }),
      );
    });

    it('should log space_rename when name changes', async () => {
      const space = factory.sharedSpace({ name: 'Old Name' });
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Owner }));
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.update.mockResolvedValue({ ...space, name: 'New Name' });
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      const auth = factory.auth();
      await sut.update(auth, space.id, { name: 'New Name' });

      expect(mocks.sharedSpace.logActivity).toHaveBeenCalledWith({
        spaceId: space.id,
        userId: auth.user.id,
        type: SharedSpaceActivityType.SpaceRename,
        data: { oldName: 'Old Name', newName: 'New Name' },
      });
    });

    it('should log space_color_change when color changes', async () => {
      const space = factory.sharedSpace({ color: 'primary' });
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Owner }));
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.update.mockResolvedValue({ ...space, color: 'blue' });
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      const auth = factory.auth();
      await sut.update(auth, space.id, { color: UserAvatarColor.Blue });

      expect(mocks.sharedSpace.logActivity).toHaveBeenCalledWith({
        spaceId: space.id,
        userId: auth.user.id,
        type: SharedSpaceActivityType.SpaceColorChange,
        data: { oldColor: 'primary', newColor: UserAvatarColor.Blue },
      });
    });

    it('should log cover_change when thumbnailAssetId changes', async () => {
      const space = factory.sharedSpace({ thumbnailAssetId: null });
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Editor }));
      mocks.sharedSpace.isAssetInSpace.mockResolvedValue(true);
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.update.mockResolvedValue({ ...space, thumbnailAssetId: 'asset-1' });
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      const auth = factory.auth();
      await sut.update(auth, space.id, { thumbnailAssetId: 'asset-1' });

      expect(mocks.sharedSpace.logActivity).toHaveBeenCalledWith({
        spaceId: space.id,
        userId: auth.user.id,
        type: SharedSpaceActivityType.CoverChange,
        data: { assetId: 'asset-1' },
      });
    });

    it('should not log activity when description changes (no specific event type)', async () => {
      const space = factory.sharedSpace({ description: null });
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Owner }));
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.update.mockResolvedValue(space);
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      await sut.update(factory.auth(), space.id, { description: 'New desc' });

      expect(mocks.sharedSpace.logActivity).not.toHaveBeenCalled();
    });

    it('should require owner role for faceRecognitionEnabled', async () => {
      const auth = factory.auth();
      const space = factory.sharedSpace();
      const member = makeMemberResult({ spaceId: space.id, userId: auth.user.id, role: SharedSpaceRole.Editor });

      mocks.sharedSpace.getMember.mockResolvedValue(member);

      await expect(sut.update(auth, space.id, { faceRecognitionEnabled: true })).rejects.toBeInstanceOf(
        ForbiddenException,
      );
    });

    it('should update faceRecognitionEnabled when owner', async () => {
      const auth = factory.auth();
      const space = factory.sharedSpace({ faceRecognitionEnabled: false });
      const member = makeMemberResult({ spaceId: space.id, userId: auth.user.id, role: SharedSpaceRole.Owner });
      const updatedSpace = { ...space, faceRecognitionEnabled: true };

      mocks.sharedSpace.getMember.mockResolvedValue(member);
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.update.mockResolvedValue(updatedSpace);
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      const result = await sut.update(auth, space.id, { faceRecognitionEnabled: true });

      expect(result.faceRecognitionEnabled).toBe(true);
      expect(mocks.sharedSpace.update).toHaveBeenCalledWith(
        space.id,
        expect.objectContaining({
          faceRecognitionEnabled: true,
        }),
      );
    });

    it('should queue SharedSpaceFaceMatchAll when toggling faceRecognitionEnabled from false to true', async () => {
      const auth = factory.auth();
      const space = factory.sharedSpace({ faceRecognitionEnabled: false });
      const member = makeMemberResult({ spaceId: space.id, userId: auth.user.id, role: SharedSpaceRole.Owner });

      mocks.sharedSpace.getMember.mockResolvedValue(member);
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.update.mockResolvedValue({ ...space, faceRecognitionEnabled: true });
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      await sut.update(auth, space.id, { faceRecognitionEnabled: true });

      expect(mocks.job.queue).toHaveBeenCalledTimes(1);
      expect(mocks.job.queue).toHaveBeenCalledWith({
        name: JobName.SharedSpaceFaceMatchAll,
        data: { spaceId: space.id },
      });
    });

    it('should not queue SharedSpaceFaceMatchAll when toggling from true to false', async () => {
      const auth = factory.auth();
      const space = factory.sharedSpace({ faceRecognitionEnabled: true });
      const member = makeMemberResult({ spaceId: space.id, userId: auth.user.id, role: SharedSpaceRole.Owner });

      mocks.sharedSpace.getMember.mockResolvedValue(member);
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.update.mockResolvedValue({ ...space, faceRecognitionEnabled: false });
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      await sut.update(auth, space.id, { faceRecognitionEnabled: false });

      expect(mocks.job.queue).not.toHaveBeenCalled();
      expect(mocks.job.queue).not.toHaveBeenCalledWith(
        expect.objectContaining({ name: JobName.SharedSpaceFaceMatchAll }),
      );
    });

    it('should not queue SharedSpaceFaceMatchAll when faceRecognitionEnabled is already true', async () => {
      const auth = factory.auth();
      const space = factory.sharedSpace({ faceRecognitionEnabled: true });
      const member = makeMemberResult({ spaceId: space.id, userId: auth.user.id, role: SharedSpaceRole.Owner });

      mocks.sharedSpace.getMember.mockResolvedValue(member);
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.update.mockResolvedValue(space);
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      await sut.update(auth, space.id, { faceRecognitionEnabled: true });

      expect(mocks.job.queue).not.toHaveBeenCalled();
      expect(mocks.job.queue).not.toHaveBeenCalledWith(
        expect.objectContaining({ name: JobName.SharedSpaceFaceMatchAll }),
      );
    });

    it('should require owner role when updating petsEnabled', async () => {
      const spaceId = newUuid();
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ spaceId, role: SharedSpaceRole.Editor }));

      await expect(sut.update(factory.auth(), spaceId, { petsEnabled: false })).rejects.toThrow('Insufficient role');
    });

    it('should pass petsEnabled to repository update', async () => {
      const spaceId = newUuid();
      const space = factory.sharedSpace({ id: spaceId });
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ spaceId, role: SharedSpaceRole.Owner }));
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.update.mockResolvedValue(space);

      await sut.update(factory.auth(), spaceId, { petsEnabled: false });

      expect(mocks.sharedSpace.update).toHaveBeenCalledWith(spaceId, expect.objectContaining({ petsEnabled: false }));
    });

    it('should reject editor updating petsEnabled (metadata requires owner)', async () => {
      const spaceId = newUuid();
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ spaceId, role: SharedSpaceRole.Editor }));

      await expect(
        sut.update(factory.auth(), spaceId, { faceRecognitionEnabled: true, petsEnabled: false }),
      ).rejects.toThrow('Insufficient role');
    });
  });

  describe('remove', () => {
    it('should remove when user is owner', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const member = makeMemberResult({ spaceId, userId: auth.user.id, role: SharedSpaceRole.Owner });

      mocks.sharedSpace.getMember.mockResolvedValue(member);
      mocks.sharedSpace.getLinkedAlbumIds.mockResolvedValue([]);
      mocks.sharedSpace.remove.mockResolvedValue(void 0);

      await sut.remove(auth, spaceId);

      expect(mocks.sharedSpace.remove).toHaveBeenCalledWith(spaceId);
    });

    it('should queue metadata backfill when a space is deleted', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const member = makeMemberResult({ spaceId, userId: auth.user.id, role: SharedSpaceRole.Owner });

      mocks.sharedSpace.getMember.mockResolvedValue(member);
      mocks.sharedSpace.getLinkedAlbumIds.mockResolvedValue([]);
      mocks.sharedSpace.remove.mockResolvedValue(void 0);

      await sut.remove(auth, spaceId);

      expect(mocks.job.queue).toHaveBeenCalledTimes(1);
      expect(mocks.job.queue).toHaveBeenCalledWith({
        name: JobName.SharedSpacePersonMetadataBackfill,
        data: {},
      });
    });

    it('enqueues album grant reconcile for the deleted space albums (correctness-4)', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const member = makeMemberResult({ spaceId, userId: auth.user.id, role: SharedSpaceRole.Owner });

      mocks.sharedSpace.getMember.mockResolvedValue(member);
      mocks.sharedSpace.getLinkedAlbumIds.mockResolvedValue(['album-a']);
      mocks.sharedSpace.remove.mockResolvedValue(void 0);

      await sut.remove(auth, spaceId);

      expect(mocks.job.queue).toHaveBeenCalledWith({
        name: JobName.SharedSpaceAlbumGrantReconcile,
        data: { albumIds: ['album-a'] },
      });
    });

    it('should throw when non-owner tries to delete', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const member = makeMemberResult({ spaceId, userId: auth.user.id, role: SharedSpaceRole.Editor });

      mocks.sharedSpace.getMember.mockResolvedValue(member);

      await expect(sut.remove(auth, spaceId)).rejects.toBeInstanceOf(ForbiddenException);
      expect(mocks.sharedSpace.remove).not.toHaveBeenCalled();
    });
  });

  describe('getMembers', () => {
    it('should return members with contribution counts', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const member = makeMemberResult({ spaceId, userId: auth.user.id, role: SharedSpaceRole.Owner });

      mocks.sharedSpace.getMember.mockResolvedValue(member);
      mocks.sharedSpace.getMembers.mockResolvedValue([member]);
      mocks.sharedSpace.getContributionCounts.mockResolvedValue([{ addedById: auth.user.id, count: 42n }]);
      mocks.sharedSpace.getMemberActivity.mockResolvedValue([
        { addedById: auth.user.id, lastAddedAt: newDate(), recentAssetId: 'asset-1' },
      ]);

      const result = await sut.getMembers(auth, spaceId);

      expect(result[0].contributionCount).toBe(42);
      expect(result[0].recentAssetId).toBe('asset-1');
      expect(result[0].lastActiveAt).toBeDefined();
    });

    it('should return 0 contribution count for members with no contributions', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const member = makeMemberResult({ spaceId, userId: auth.user.id, role: SharedSpaceRole.Viewer });

      mocks.sharedSpace.getMember.mockResolvedValue(member);
      mocks.sharedSpace.getMembers.mockResolvedValue([member]);
      mocks.sharedSpace.getContributionCounts.mockResolvedValue([]);
      mocks.sharedSpace.getMemberActivity.mockResolvedValue([]);

      const result = await sut.getMembers(auth, spaceId);

      expect(result[0].contributionCount).toBe(0);
      expect(result[0].recentAssetId).toBeNull();
      expect(result[0].lastActiveAt).toBeNull();
    });

    it('should sort members: owner first, then by contribution count desc', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const ownerId = auth.user.id;
      const editorId = newUuid();
      const viewerId = newUuid();
      const owner = makeMemberResult({ spaceId, userId: ownerId, role: SharedSpaceRole.Owner, name: 'Owner' });
      const editor = makeMemberResult({ spaceId, userId: editorId, role: SharedSpaceRole.Editor, name: 'Editor' });
      const viewer = makeMemberResult({ spaceId, userId: viewerId, role: SharedSpaceRole.Viewer, name: 'Viewer' });

      mocks.sharedSpace.getMember.mockResolvedValue(owner);
      mocks.sharedSpace.getMembers.mockResolvedValue([viewer, editor, owner]);
      mocks.sharedSpace.getContributionCounts.mockResolvedValue([
        { addedById: viewerId, count: 100n },
        { addedById: editorId, count: 50n },
        { addedById: ownerId, count: 10n },
      ]);
      mocks.sharedSpace.getMemberActivity.mockResolvedValue([]);

      const result = await sut.getMembers(auth, spaceId);

      expect(result[0].name).toBe('Owner');
      expect(result[1].name).toBe('Viewer');
      expect(result[2].name).toBe('Editor');
    });
  });

  describe('member management settings', () => {
    it('lets an owner set editorsCanAddMembers', async () => {
      const auth = factory.auth();
      const space = factory.sharedSpace();
      mocks.sharedSpace.getMember.mockResolvedValue(
        makeMemberResult({ spaceId: space.id, userId: auth.user.id, role: SharedSpaceRole.Owner }),
      );
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.update.mockResolvedValue({ ...space, editorsCanAddMembers: true });

      const result = await sut.update(auth, space.id, { editorsCanAddMembers: true });

      expect(mocks.sharedSpace.update).toHaveBeenCalledWith(
        space.id,
        expect.objectContaining({ editorsCanAddMembers: true }),
      );
      expect(result.memberManagement?.editorsCanAddMembers).toBe(true);
      expect(result.memberManagement?.canAddMembers).toBe(true);
    });

    it('lets an owner reset a setting to null', async () => {
      const auth = factory.auth();
      const space = factory.sharedSpace({ editorsCanChangeRoles: true });
      mocks.sharedSpace.getMember.mockResolvedValue(
        makeMemberResult({ spaceId: space.id, userId: auth.user.id, role: SharedSpaceRole.Owner }),
      );
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.update.mockResolvedValue({ ...space, editorsCanChangeRoles: null });

      await sut.update(auth, space.id, { editorsCanChangeRoles: null });

      expect(mocks.sharedSpace.update).toHaveBeenCalledWith(
        space.id,
        expect.objectContaining({ editorsCanChangeRoles: null }),
      );
    });

    describe.each([
      ['editorsCanAddMembers: null', { editorsCanAddMembers: null }],
      ['editorsCanAddMembers: true', { editorsCanAddMembers: true }],
      ['editorsCanChangeRoles: false', { editorsCanChangeRoles: false }],
      ['editorsCanChangeRoles: null', { editorsCanChangeRoles: null }],
      ['a name together with editorsCanAddMembers', { name: 'New', editorsCanAddMembers: false }],
    ])('rejects an editor sending %s', (_label, dto) => {
      it('throws Forbidden and writes nothing', async () => {
        const auth = factory.auth();
        const space = factory.sharedSpace();
        mocks.sharedSpace.getMember.mockResolvedValue(
          makeMemberResult({ spaceId: space.id, userId: auth.user.id, role: SharedSpaceRole.Editor }),
        );
        mocks.sharedSpace.getById.mockResolvedValue(space);

        await expect(sut.update(auth, space.id, dto)).rejects.toBeInstanceOf(ForbiddenException);
        expect(mocks.sharedSpace.update).not.toHaveBeenCalled();
      });
    });

    it('reports an editor permission inherited from the server on get', async () => {
      const auth = factory.auth();
      const space = factory.sharedSpace({ editorsCanAddMembers: null, editorsCanChangeRoles: null });
      mockServerConfig(mocks, true, false);
      mocks.sharedSpace.getMember.mockResolvedValue(
        makeMemberResult({ spaceId: space.id, userId: auth.user.id, role: SharedSpaceRole.Editor }),
      );
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getMembers.mockResolvedValue([]);
      mocks.sharedSpace.getAssetSummary.mockResolvedValue({ count: 0, recentAssets: [] });

      const result = await sut.get(auth, space.id);

      expect(result.memberManagement).toEqual({
        editorsCanAddMembers: null,
        editorsCanChangeRoles: null,
        serverEditorsCanAddMembers: true,
        serverEditorsCanChangeRoles: false,
        canAddMembers: true,
        canChangeRoles: false,
      });
    });

    it('reports no permissions to a viewer on get', async () => {
      const auth = factory.auth();
      const space = factory.sharedSpace({ editorsCanAddMembers: true, editorsCanChangeRoles: true });
      mockServerConfig(mocks, true, true);
      mocks.sharedSpace.getMember.mockResolvedValue(
        makeMemberResult({ spaceId: space.id, userId: auth.user.id, role: SharedSpaceRole.Viewer }),
      );
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getMembers.mockResolvedValue([]);
      mocks.sharedSpace.getAssetSummary.mockResolvedValue({ count: 0, recentAssets: [] });

      const result = await sut.get(auth, space.id);

      expect(result.memberManagement?.canAddMembers).toBe(false);
      expect(result.memberManagement?.canChangeRoles).toBe(false);
      expect(result.memberManagement?.serverEditorsCanAddMembers).toBe(true);
    });

    it('reports each space with the caller role in that space, reading config once', async () => {
      const auth = factory.auth();
      const asEditor = factory.sharedSpace({ editorsCanAddMembers: true });
      const asViewer = factory.sharedSpace({ editorsCanAddMembers: true });
      mockServerConfig(mocks, false, false);
      mocks.sharedSpace.getAllByUserId.mockResolvedValue([asEditor, asViewer]);
      mocks.sharedSpace.getMembers.mockResolvedValue([]);
      mocks.sharedSpace.getAssetSummary.mockResolvedValue({ count: 0, recentAssets: [] });
      mocks.sharedSpace.getMember.mockImplementation((spaceId: string) =>
        Promise.resolve(
          makeMemberResult({
            spaceId,
            userId: auth.user.id,
            role: spaceId === asEditor.id ? SharedSpaceRole.Editor : SharedSpaceRole.Viewer,
            lastViewedAt: null,
          }),
        ),
      );

      const result = await sut.getAll(auth);

      expect(result.map((s) => s.memberManagement?.canAddMembers)).toEqual([true, false]);
      expect(mocks.systemMetadata.get).toHaveBeenCalledTimes(1);
    });

    it('returns the owner block from create', async () => {
      const auth = factory.auth();
      const space = factory.sharedSpace({ createdById: auth.user.id });
      mocks.sharedSpace.create.mockResolvedValue(space);
      mocks.sharedSpace.addMember.mockResolvedValue(factory.sharedSpaceMember());

      const result = await sut.create(auth, { name: 'Test Space' });

      expect(result.memberManagement?.canAddMembers).toBe(true);
      expect(result.memberManagement?.canChangeRoles).toBe(true);
    });
  });

  describe('editor member management', () => {
    describe('addMember', () => {
      it('lets a permitted editor add a viewer when the role is omitted', async () => {
        const { auth, spaceId, targetId } = setupEditorManagement(mocks, { add: true });
        await sut.addMember(auth, spaceId, { userId: targetId });
        expect(mocks.sharedSpace.addMember).toHaveBeenCalledWith({
          spaceId,
          userId: targetId,
          role: SharedSpaceRole.Viewer,
        });
      });

      it('lets an editor add when only the server switch is on', async () => {
        const { auth, spaceId, targetId } = setupEditorManagement(mocks, { server: [true, false] });
        await expect(sut.addMember(auth, spaceId, { userId: targetId })).resolves.toBeDefined();
      });

      it('records the editor as the inviter', async () => {
        const { auth, spaceId, targetId } = setupEditorManagement(mocks, { add: true });
        await sut.addMember(auth, spaceId, { userId: targetId });
        expect(mocks.sharedSpace.logActivity).toHaveBeenCalledWith(
          expect.objectContaining({
            type: SharedSpaceActivityType.MemberJoin,
            data: expect.objectContaining({ invitedById: auth.user.id }),
          }),
        );
      });

      it('lets an editor add an editor only with both permissions', async () => {
        const both = setupEditorManagement(mocks, { add: true, roles: true });
        await expect(
          sut.addMember(both.auth, both.spaceId, { userId: both.targetId, role: SharedSpaceRole.Editor }),
        ).resolves.toBeDefined();

        const addOnly = setupEditorManagement(mocks, { add: true, roles: false });
        await expect(
          sut.addMember(addOnly.auth, addOnly.spaceId, { userId: addOnly.targetId, role: SharedSpaceRole.Editor }),
        ).rejects.toBeInstanceOf(ForbiddenException);
      });

      it('rejects an editor adding an owner even with both permissions', async () => {
        const { auth, spaceId, targetId } = setupEditorManagement(mocks, { add: true, roles: true });
        await expect(
          sut.addMember(auth, spaceId, { userId: targetId, role: SharedSpaceRole.Owner }),
        ).rejects.toBeInstanceOf(ForbiddenException);
        expect(mocks.sharedSpace.addMember).not.toHaveBeenCalled();
      });

      it('answers 403, not 400, when an editor without permission adds an existing member', async () => {
        const { auth, spaceId, targetId } = setupEditorManagement(mocks, {
          add: false,
          targetRole: SharedSpaceRole.Viewer,
        });
        await expect(sut.addMember(auth, spaceId, { userId: targetId })).rejects.toBeInstanceOf(ForbiddenException);
      });

      it('answers 400 when a permitted editor adds an existing member', async () => {
        const { auth, spaceId, targetId } = setupEditorManagement(mocks, {
          add: true,
          targetRole: SharedSpaceRole.Viewer,
        });
        await expect(sut.addMember(auth, spaceId, { userId: targetId })).rejects.toBeInstanceOf(BadRequestException);
      });

      it('rejects a viewer even when both switches are on', async () => {
        const { auth, spaceId, targetId } = setupEditorManagement(mocks, {
          callerRole: SharedSpaceRole.Viewer,
          add: true,
          roles: true,
        });
        await expect(sut.addMember(auth, spaceId, { userId: targetId })).rejects.toBeInstanceOf(ForbiddenException);
        expect(mocks.sharedSpace.addMember).not.toHaveBeenCalled();
      });

      it('reads the server switch fresh on every call', async () => {
        const { auth, spaceId, targetId } = setupEditorManagement(mocks, { server: [false, false] });
        await expect(sut.addMember(auth, spaceId, { userId: targetId })).rejects.toBeInstanceOf(ForbiddenException);
        mockServerConfig(mocks, true, false);
        await expect(sut.addMember(auth, spaceId, { userId: targetId })).resolves.toBeDefined();
      });
    });

    describe('updateMember', () => {
      it('lets a permitted editor change a viewer to an editor', async () => {
        const { auth, spaceId, targetId } = setupEditorManagement(mocks, {
          roles: true,
          targetRole: SharedSpaceRole.Viewer,
        });
        await sut.updateMember(auth, spaceId, targetId, { role: SharedSpaceRole.Editor });
        expect(mocks.sharedSpace.updateMember).toHaveBeenCalledWith(spaceId, targetId, {
          role: SharedSpaceRole.Editor,
        });
      });

      it('rejects an editor changing an owner', async () => {
        const { auth, spaceId, targetId } = setupEditorManagement(mocks, {
          roles: true,
          targetRole: SharedSpaceRole.Owner,
        });
        await expect(
          sut.updateMember(auth, spaceId, targetId, { role: SharedSpaceRole.Viewer }),
        ).rejects.toBeInstanceOf(ForbiddenException);
        expect(mocks.sharedSpace.updateMember).not.toHaveBeenCalled();
      });

      it('rejects an editor promoting someone to owner', async () => {
        const { auth, spaceId, targetId } = setupEditorManagement(mocks, {
          roles: true,
          targetRole: SharedSpaceRole.Editor,
        });
        await expect(sut.updateMember(auth, spaceId, targetId, { role: SharedSpaceRole.Owner })).rejects.toBeInstanceOf(
          ForbiddenException,
        );
        expect(mocks.sharedSpace.updateMember).not.toHaveBeenCalled();
      });

      it('answers 400 when a permitted editor changes their own role', async () => {
        const { auth, spaceId } = setupEditorManagement(mocks, { roles: true });
        await expect(
          sut.updateMember(auth, spaceId, auth.user.id, { role: SharedSpaceRole.Viewer }),
        ).rejects.toBeInstanceOf(BadRequestException);
      });

      it('answers 403 when an editor without permission changes their own role', async () => {
        const { auth, spaceId } = setupEditorManagement(mocks, { roles: false });
        await expect(
          sut.updateMember(auth, spaceId, auth.user.id, { role: SharedSpaceRole.Viewer }),
        ).rejects.toBeInstanceOf(ForbiddenException);
      });

      it('answers 403, not 400, when an editor without permission targets a non-member', async () => {
        const { auth, spaceId, targetId } = setupEditorManagement(mocks, { roles: false });
        await expect(
          sut.updateMember(auth, spaceId, targetId, { role: SharedSpaceRole.Viewer }),
        ).rejects.toBeInstanceOf(ForbiddenException);
      });

      it('rejects a viewer even when the switch is on', async () => {
        const { auth, spaceId, targetId } = setupEditorManagement(mocks, {
          callerRole: SharedSpaceRole.Viewer,
          roles: true,
          targetRole: SharedSpaceRole.Viewer,
        });
        await expect(
          sut.updateMember(auth, spaceId, targetId, { role: SharedSpaceRole.Editor }),
        ).rejects.toBeInstanceOf(ForbiddenException);
      });

      it('leaves the owner path unchanged: an owner can promote to owner', async () => {
        const { auth, spaceId, targetId } = setupEditorManagement(mocks, {
          callerRole: SharedSpaceRole.Owner,
          targetRole: SharedSpaceRole.Editor,
        });
        await sut.updateMember(auth, spaceId, targetId, { role: SharedSpaceRole.Owner });
        expect(mocks.sharedSpace.updateMember).toHaveBeenCalled();
      });
    });
  });

  describe('addMember', () => {
    beforeEach(() => {
      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ faceRecognitionEnabled: false }));
      // M7: addMember enqueues an album-grant reconcile over the space's currently-linked
      // albums (a member-join can race a concurrent album-link and miss the grant). Default
      // to no linked albums so pre-existing tests that don't care about this stay a no-op.
      mocks.sharedSpace.getLinkedAlbumIds.mockResolvedValue([]);
    });

    it('should add member with default viewer role', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const newUserId = newUuid();
      const ownerMember = makeMemberResult({ spaceId, userId: auth.user.id, role: SharedSpaceRole.Owner });
      const newMember = makeMemberResult({
        spaceId,
        userId: newUserId,
        role: SharedSpaceRole.Viewer,
        name: 'New User',
      });

      mocks.sharedSpace.getMember
        .mockResolvedValueOnce(ownerMember) // requireRole check
        .mockResolvedValueOnce(void 0) // duplicate check
        .mockResolvedValueOnce(newMember); // fetch after add
      mocks.sharedSpace.addMember.mockResolvedValue(
        factory.sharedSpaceMember({
          spaceId,
          userId: newUserId,
          role: SharedSpaceRole.Viewer,
        }),
      );
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      const result = await sut.addMember(auth, spaceId, { userId: newUserId });

      expect(result.userId).toBe(newUserId);
      expect(result.name).toBe('New User');
      expect(mocks.sharedSpace.addMember).toHaveBeenCalledWith({
        spaceId,
        userId: newUserId,
        role: SharedSpaceRole.Viewer,
      });
    });

    it('should throw if user is already a member', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const existingUserId = newUuid();
      const ownerMember = makeMemberResult({ spaceId, userId: auth.user.id, role: SharedSpaceRole.Owner });
      const existingMember = makeMemberResult({ spaceId, userId: existingUserId });

      mocks.sharedSpace.getMember
        .mockResolvedValueOnce(ownerMember) // requireRole check
        .mockResolvedValueOnce(existingMember); // duplicate check

      await expect(sut.addMember(auth, spaceId, { userId: existingUserId })).rejects.toBeInstanceOf(
        BadRequestException,
      );
      expect(mocks.sharedSpace.addMember).not.toHaveBeenCalled();
    });

    it('should throw if non-owner tries to add', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const editorMember = makeMemberResult({ spaceId, userId: auth.user.id, role: SharedSpaceRole.Editor });

      mocks.sharedSpace.getMember.mockResolvedValue(editorMember);

      await expect(sut.addMember(auth, spaceId, { userId: newUuid() })).rejects.toBeInstanceOf(ForbiddenException);
      expect(mocks.sharedSpace.addMember).not.toHaveBeenCalled();
    });

    it('should log activity when adding a member', async () => {
      const auth = factory.auth();
      mocks.sharedSpace.getMember.mockResolvedValueOnce(makeMemberResult({ role: SharedSpaceRole.Owner }));
      mocks.sharedSpace.getMember.mockResolvedValueOnce(void 0);
      mocks.sharedSpace.addMember.mockResolvedValue(factory.sharedSpaceMember());
      mocks.sharedSpace.getMember.mockResolvedValueOnce(
        makeMemberResult({ userId: 'new-user', role: SharedSpaceRole.Editor }),
      );
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      await sut.addMember(auth, 'space-1', { userId: 'new-user', role: SharedSpaceRole.Editor });

      expect(mocks.sharedSpace.logActivity).toHaveBeenCalledWith({
        spaceId: 'space-1',
        userId: 'new-user',
        type: SharedSpaceActivityType.MemberJoin,
        data: { role: SharedSpaceRole.Editor, invitedById: auth.user.id },
      });
    });

    it('should queue metadata backfill when a member joins or rejoins', async () => {
      const auth = factory.auth();
      mocks.sharedSpace.getMember.mockResolvedValueOnce(makeMemberResult({ role: SharedSpaceRole.Owner }));
      mocks.sharedSpace.getMember.mockResolvedValueOnce(void 0);
      mocks.sharedSpace.addMember.mockResolvedValue(factory.sharedSpaceMember());
      mocks.sharedSpace.getMember.mockResolvedValueOnce(makeMemberResult({ userId: 'new-user' }));
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      await sut.addMember(auth, 'space-1', { userId: 'new-user' });

      expect(mocks.job.queue).toHaveBeenCalledWith({
        name: JobName.SharedSpacePersonMetadataBackfill,
        data: {},
      });
    });

    it('should queue identity reconciliation for the joined member', async () => {
      const auth = factory.auth();
      const spaceId = 'space-1';
      const userId = 'new-user';

      mocks.sharedSpace.getMember.mockResolvedValueOnce(makeMemberResult({ role: SharedSpaceRole.Owner }));
      mocks.sharedSpace.getMember.mockResolvedValueOnce(void 0);
      mocks.sharedSpace.addMember.mockResolvedValue(factory.sharedSpaceMember({ spaceId, userId }));
      mocks.sharedSpace.getMember.mockResolvedValueOnce(makeMemberResult({ spaceId, userId }));
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      await sut.addMember(auth, spaceId, { userId });

      expect(mocks.job.queue).toHaveBeenCalledWith({
        name: JobName.SharedSpaceIdentityReconciliation,
        data: { spaceId, userId },
      });
    });

    it('should queue space face materialization before identity reconciliation when face recognition is enabled', async () => {
      const auth = factory.auth();
      const spaceId = 'space-1';
      const userId = 'new-user';

      mocks.sharedSpace.getMember.mockResolvedValueOnce(makeMemberResult({ spaceId, role: SharedSpaceRole.Owner }));
      mocks.sharedSpace.getMember.mockResolvedValueOnce(void 0);
      mocks.sharedSpace.addMember.mockResolvedValue(factory.sharedSpaceMember({ spaceId, userId }));
      mocks.sharedSpace.getMember.mockResolvedValueOnce(makeMemberResult({ spaceId, userId }));
      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true }));
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      await sut.addMember(auth, spaceId, { userId });

      const queuedJobs = mocks.job.queue.mock.calls.map(([job]) => job);
      const faceMatchAllIndex = queuedJobs.findIndex((job) => job.name === JobName.SharedSpaceFaceMatchAll);
      const reconciliationIndex = queuedJobs.findIndex((job) => job.name === JobName.SharedSpaceIdentityReconciliation);

      expect(faceMatchAllIndex).toBeGreaterThanOrEqual(0);
      expect(reconciliationIndex).toBeGreaterThanOrEqual(0);
      expect(faceMatchAllIndex).toBeLessThan(reconciliationIndex);
      expect(queuedJobs[faceMatchAllIndex]).toEqual({
        name: JobName.SharedSpaceFaceMatchAll,
        data: { spaceId },
      });
      expect(queuedJobs).toContainEqual({
        name: JobName.SharedSpacePersonMetadataBackfill,
        data: {},
      });
      expect(queuedJobs).toContainEqual({
        name: JobName.SharedSpaceIdentityReconciliation,
        data: { spaceId, userId },
      });
      expect(queuedJobs.filter((job) => sharedSpaceFaceIdentityJobNames.has(job.name))).toEqual([
        {
          name: JobName.SharedSpacePersonMetadataBackfill,
          data: {},
        },
        {
          name: JobName.SharedSpaceFaceMatchAll,
          data: { spaceId },
        },
        {
          name: JobName.SharedSpaceIdentityReconciliation,
          data: { spaceId, userId },
        },
      ]);
    });

    it('should not queue space face materialization when face recognition is disabled', async () => {
      const auth = factory.auth();
      const spaceId = 'space-1';
      const userId = 'new-user';

      mocks.sharedSpace.getMember.mockResolvedValueOnce(makeMemberResult({ spaceId, role: SharedSpaceRole.Owner }));
      mocks.sharedSpace.getMember.mockResolvedValueOnce(void 0);
      mocks.sharedSpace.addMember.mockResolvedValue(factory.sharedSpaceMember({ spaceId, userId }));
      mocks.sharedSpace.getMember.mockResolvedValueOnce(makeMemberResult({ spaceId, userId }));
      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: false }));
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      await sut.addMember(auth, spaceId, { userId });

      const queuedJobs = mocks.job.queue.mock.calls.map(([job]) => job);
      expect(queuedJobs.some((job) => job.name === JobName.SharedSpaceFaceMatchAll)).toBe(false);
      expect(queuedJobs).toContainEqual({
        name: JobName.SharedSpacePersonMetadataBackfill,
        data: {},
      });
      expect(queuedJobs).toContainEqual({
        name: JobName.SharedSpaceIdentityReconciliation,
        data: { spaceId, userId },
      });
      expect(queuedJobs.filter((job) => sharedSpaceFaceIdentityJobNames.has(job.name))).toEqual([
        {
          name: JobName.SharedSpacePersonMetadataBackfill,
          data: {},
        },
        {
          name: JobName.SharedSpaceIdentityReconciliation,
          data: { spaceId, userId },
        },
      ]);
    });

    it('enqueues album-grant reconcile for the space linked albums when a member joins (M7)', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const newUserId = newUuid();
      const ownerMember = makeMemberResult({ spaceId, userId: auth.user.id, role: SharedSpaceRole.Owner });
      const newMember = makeMemberResult({ spaceId, userId: newUserId, role: SharedSpaceRole.Viewer });

      mocks.sharedSpace.getMember
        .mockResolvedValueOnce(ownerMember)
        .mockResolvedValueOnce(void 0)
        .mockResolvedValueOnce(newMember);
      mocks.sharedSpace.addMember.mockResolvedValue(factory.sharedSpaceMember({ spaceId, userId: newUserId }));
      mocks.sharedSpace.getLinkedAlbumIds.mockResolvedValue(['album-a', 'album-b']);
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      await sut.addMember(auth, spaceId, { userId: newUserId });

      expect(mocks.job.queue).toHaveBeenCalledWith({
        name: JobName.SharedSpaceAlbumGrantReconcile,
        data: { albumIds: ['album-a', 'album-b'] },
      });
    });

    it('does NOT enqueue album-grant reconcile when the space has no linked albums (M7)', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const newUserId = newUuid();
      const ownerMember = makeMemberResult({ spaceId, userId: auth.user.id, role: SharedSpaceRole.Owner });
      const newMember = makeMemberResult({ spaceId, userId: newUserId, role: SharedSpaceRole.Viewer });

      mocks.sharedSpace.getMember
        .mockResolvedValueOnce(ownerMember)
        .mockResolvedValueOnce(void 0)
        .mockResolvedValueOnce(newMember);
      mocks.sharedSpace.addMember.mockResolvedValue(factory.sharedSpaceMember({ spaceId, userId: newUserId }));
      mocks.sharedSpace.getLinkedAlbumIds.mockResolvedValue([]);
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      await sut.addMember(auth, spaceId, { userId: newUserId });

      expect(mocks.job.queue).not.toHaveBeenCalledWith(
        expect.objectContaining({ name: JobName.SharedSpaceAlbumGrantReconcile }),
      );
    });
  });

  describe('updateMember', () => {
    it('should change role', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const targetUserId = newUuid();
      const ownerMember = makeMemberResult({ spaceId, userId: auth.user.id, role: SharedSpaceRole.Owner });
      const existingMember = makeMemberResult({ spaceId, userId: targetUserId, role: SharedSpaceRole.Viewer });
      const updatedMember = makeMemberResult({ spaceId, userId: targetUserId, role: SharedSpaceRole.Editor });

      mocks.sharedSpace.getMember
        .mockResolvedValueOnce(ownerMember) // requireRole check
        .mockResolvedValueOnce(existingMember) // pre-update fetch for oldRole
        .mockResolvedValueOnce(updatedMember); // fetch after update
      // testq-6: fail-closed — a real space whose creator is neither actor nor target (not the rbac-4 case).
      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: spaceId, createdById: newUuid() }));
      mocks.sharedSpace.updateMember.mockResolvedValue(
        factory.sharedSpaceMember({
          spaceId,
          userId: targetUserId,
          role: SharedSpaceRole.Editor,
        }),
      );
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      const result = await sut.updateMember(auth, spaceId, targetUserId, { role: SharedSpaceRole.Editor });

      expect(result.role).toBe(SharedSpaceRole.Editor);
      expect(mocks.sharedSpace.updateMember).toHaveBeenCalledWith(spaceId, targetUserId, {
        role: SharedSpaceRole.Editor,
      });
    });

    it('should throw when changing own role', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const ownerMember = makeMemberResult({ spaceId, userId: auth.user.id, role: SharedSpaceRole.Owner });

      mocks.sharedSpace.getMember.mockResolvedValue(ownerMember);

      await expect(
        sut.updateMember(auth, spaceId, auth.user.id, { role: SharedSpaceRole.Editor }),
      ).rejects.toBeInstanceOf(BadRequestException);
      expect(mocks.sharedSpace.updateMember).not.toHaveBeenCalled();
    });

    it('should throw if non-owner tries to change role', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const editorMember = makeMemberResult({ spaceId, userId: auth.user.id, role: SharedSpaceRole.Editor });

      mocks.sharedSpace.getMember.mockResolvedValue(editorMember);

      await expect(sut.updateMember(auth, spaceId, newUuid(), { role: SharedSpaceRole.Editor })).rejects.toBeInstanceOf(
        ForbiddenException,
      );
      expect(mocks.sharedSpace.updateMember).not.toHaveBeenCalled();
    });

    it('should log activity when changing a member role', async () => {
      const auth = factory.auth({ user: { id: 'owner-1' } });
      // requireRole check
      mocks.sharedSpace.getMember.mockResolvedValueOnce(
        makeMemberResult({ userId: 'owner-1', role: SharedSpaceRole.Owner }),
      );
      // pre-update fetch for oldRole
      mocks.sharedSpace.getMember.mockResolvedValueOnce(
        makeMemberResult({ userId: 'target-user', role: SharedSpaceRole.Viewer }),
      );
      // testq-6: fail-closed — a real space whose creator is neither actor nor target (not the rbac-4 case).
      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: 'space-1', createdById: newUuid() }));
      mocks.sharedSpace.updateMember.mockResolvedValue(factory.sharedSpaceMember());
      // post-update fetch
      mocks.sharedSpace.getMember.mockResolvedValueOnce(
        makeMemberResult({ userId: 'target-user', role: SharedSpaceRole.Editor }),
      );
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      await sut.updateMember(auth, 'space-1', 'target-user', { role: SharedSpaceRole.Editor });

      expect(mocks.sharedSpace.logActivity).toHaveBeenCalledWith({
        spaceId: 'space-1',
        userId: auth.user.id,
        type: SharedSpaceActivityType.MemberRoleChange,
        data: { targetUserId: 'target-user', oldRole: SharedSpaceRole.Viewer, newRole: SharedSpaceRole.Editor },
      });
    });

    it('should queue metadata backfill when a member role changes', async () => {
      const auth = factory.auth({ user: { id: 'owner-1' } });
      mocks.sharedSpace.getMember.mockResolvedValueOnce(
        makeMemberResult({ userId: 'owner-1', role: SharedSpaceRole.Owner }),
      );
      mocks.sharedSpace.getMember.mockResolvedValueOnce(
        makeMemberResult({ userId: 'target-user', role: SharedSpaceRole.Viewer }),
      );
      // testq-6: fail-closed — a real space whose creator is neither actor nor target (not the rbac-4 case).
      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: 'space-1', createdById: newUuid() }));
      mocks.sharedSpace.updateMember.mockResolvedValue(factory.sharedSpaceMember());
      mocks.sharedSpace.getMember.mockResolvedValueOnce(
        makeMemberResult({ userId: 'target-user', role: SharedSpaceRole.Editor }),
      );
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      await sut.updateMember(auth, 'space-1', 'target-user', { role: SharedSpaceRole.Editor });

      expect(mocks.job.queue).toHaveBeenCalledWith({
        name: JobName.SharedSpacePersonMetadataBackfill,
        data: {},
      });
    });

    it('should allow any member to toggle their own showInTimeline', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const viewerMember = makeMemberResult({
        spaceId,
        userId: auth.user.id,
        role: SharedSpaceRole.Viewer,
        showInTimeline: true,
      });
      const updatedMember = makeMemberResult({
        spaceId,
        userId: auth.user.id,
        role: SharedSpaceRole.Viewer,
        showInTimeline: false,
      });

      mocks.sharedSpace.getMember
        .mockResolvedValueOnce(viewerMember) // requireMembership check
        .mockResolvedValueOnce(updatedMember); // fetch after update
      mocks.sharedSpace.updateMember.mockResolvedValue(
        factory.sharedSpaceMember({
          spaceId,
          userId: auth.user.id,
          showInTimeline: false,
        }),
      );

      const result = await sut.updateMemberTimeline(auth, spaceId, { showInTimeline: false });

      expect(result.showInTimeline).toBe(false);
      expect(mocks.sharedSpace.updateMember).toHaveBeenCalledWith(spaceId, auth.user.id, {
        showInTimeline: false,
      });
    });

    it('should queue metadata backfill when timeline visibility changes', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const viewerMember = makeMemberResult({ spaceId, userId: auth.user.id, role: SharedSpaceRole.Viewer });
      const updatedMember = makeMemberResult({
        spaceId,
        userId: auth.user.id,
        role: SharedSpaceRole.Viewer,
        showInTimeline: false,
      });

      mocks.sharedSpace.getMember.mockResolvedValueOnce(viewerMember).mockResolvedValueOnce(updatedMember);
      mocks.sharedSpace.updateMember.mockResolvedValue(factory.sharedSpaceMember({ spaceId, userId: auth.user.id }));

      await sut.updateMemberTimeline(auth, spaceId, { showInTimeline: false });

      expect(mocks.job.queue).toHaveBeenCalledWith({
        name: JobName.SharedSpacePersonMetadataBackfill,
        data: {},
      });
    });

    it('should allow any member to toggle their own person metadata contribution', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const viewerMember = makeMemberResult({
        spaceId,
        userId: auth.user.id,
        role: SharedSpaceRole.Viewer,
        sharePersonMetadata: true,
      });
      const updatedMember = makeMemberResult({
        spaceId,
        userId: auth.user.id,
        role: SharedSpaceRole.Viewer,
        sharePersonMetadata: false,
      });

      mocks.sharedSpace.getMember.mockResolvedValueOnce(viewerMember).mockResolvedValueOnce(updatedMember);
      mocks.sharedSpace.updateMember.mockResolvedValue(
        factory.sharedSpaceMember({
          spaceId,
          userId: auth.user.id,
          sharePersonMetadata: false,
        }),
      );

      const result = await sut.updateMemberPreferences(auth, spaceId, { sharePersonMetadata: false });

      expect(result.sharePersonMetadata).toBe(false);
      expect(mocks.sharedSpace.updateMember).toHaveBeenCalledWith(spaceId, auth.user.id, {
        sharePersonMetadata: false,
      });
    });

    it('should queue metadata backfill when metadata contribution changes', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const viewerMember = makeMemberResult({ spaceId, userId: auth.user.id, sharePersonMetadata: true });
      const updatedMember = makeMemberResult({ spaceId, userId: auth.user.id, sharePersonMetadata: false });

      mocks.sharedSpace.getMember.mockResolvedValueOnce(viewerMember).mockResolvedValueOnce(updatedMember);
      mocks.sharedSpace.updateMember.mockResolvedValue(factory.sharedSpaceMember({ spaceId, userId: auth.user.id }));

      await sut.updateMemberPreferences(auth, spaceId, { sharePersonMetadata: false });

      expect(mocks.job.queue).toHaveBeenCalledWith({
        name: JobName.SharedSpacePersonMetadataBackfill,
        data: {},
      });
    });

    it('should allow owners to disable another member metadata contribution without enabling it', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const userId = newUuid();
      const ownerMember = makeMemberResult({ spaceId, userId: auth.user.id, role: SharedSpaceRole.Owner });
      const targetMember = makeMemberResult({ spaceId, userId, sharePersonMetadata: true });
      const updatedMember = makeMemberResult({ spaceId, userId, sharePersonMetadata: false });

      mocks.sharedSpace.getMember
        .mockResolvedValueOnce(ownerMember)
        .mockResolvedValueOnce(targetMember)
        .mockResolvedValueOnce(updatedMember);
      mocks.sharedSpace.updateMember.mockResolvedValue(factory.sharedSpaceMember({ spaceId, userId }));

      const result = await sut.updateMemberMetadataContribution(auth, spaceId, userId, {
        sharePersonMetadata: false,
      });

      expect(result.sharePersonMetadata).toBe(false);
      expect(mocks.sharedSpace.updateMember).toHaveBeenCalledWith(spaceId, userId, {
        sharePersonMetadata: false,
      });
    });

    it('should queue metadata backfill when an owner disables another member contribution', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const userId = newUuid();
      const ownerMember = makeMemberResult({ spaceId, userId: auth.user.id, role: SharedSpaceRole.Owner });
      const targetMember = makeMemberResult({ spaceId, userId, sharePersonMetadata: true });
      const updatedMember = makeMemberResult({ spaceId, userId, sharePersonMetadata: false });

      mocks.sharedSpace.getMember
        .mockResolvedValueOnce(ownerMember)
        .mockResolvedValueOnce(targetMember)
        .mockResolvedValueOnce(updatedMember);
      mocks.sharedSpace.updateMember.mockResolvedValue(factory.sharedSpaceMember({ spaceId, userId }));

      await sut.updateMemberMetadataContribution(auth, spaceId, userId, { sharePersonMetadata: false });

      expect(mocks.job.queue).toHaveBeenCalledWith({
        name: JobName.SharedSpacePersonMetadataBackfill,
        data: {},
      });
    });

    it('should reject owner attempts to enable another member metadata contribution', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const userId = newUuid();

      await expect(
        sut.updateMemberMetadataContribution(auth, spaceId, userId, { sharePersonMetadata: true } as any),
      ).rejects.toBeInstanceOf(BadRequestException);

      expect(mocks.sharedSpace.updateMember).not.toHaveBeenCalled();
    });

    it('should throw when non-member tries to toggle timeline', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();

      mocks.sharedSpace.getMember.mockResolvedValue(void 0);

      await expect(sut.updateMemberTimeline(auth, spaceId, { showInTimeline: false })).rejects.toBeInstanceOf(
        ForbiddenException,
      );
    });

    it('rejects demoting the space creator (rbac-4)', async () => {
      const auth = factory.auth({ user: { id: 'co-owner' } });
      const creatorId = 'creator-1';
      mocks.sharedSpace.getMember.mockResolvedValue(
        makeMemberResult({ userId: creatorId, role: SharedSpaceRole.Owner }),
      );
      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: 'space-1', createdById: creatorId }));

      await expect(
        sut.updateMember(auth, 'space-1', creatorId, { role: SharedSpaceRole.Viewer }),
      ).rejects.toBeInstanceOf(ForbiddenException);
      expect(mocks.sharedSpace.updateMember).not.toHaveBeenCalled();
    });

    it('allows a no-op role set on the creator (stays Owner)', async () => {
      const auth = factory.auth({ user: { id: 'co-owner' } });
      const creatorId = 'creator-1';
      mocks.sharedSpace.getMember.mockResolvedValue(
        makeMemberResult({ userId: creatorId, role: SharedSpaceRole.Owner }),
      );
      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: 'space-1', createdById: creatorId }));
      mocks.sharedSpace.updateMember.mockResolvedValue(void 0 as never);
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      await sut.updateMember(auth, 'space-1', creatorId, { role: SharedSpaceRole.Owner });

      expect(mocks.sharedSpace.updateMember).toHaveBeenCalledWith('space-1', creatorId, {
        role: SharedSpaceRole.Owner,
      });
    });

    // testq-6: the creator-demotion guard used to silently no-op when getById returned undefined
    // (`if (space && ...)`) — pin the fail-closed replacement directly, independent of the e2e negatives.
    it('fails closed (does not silently allow the demotion) when the space lookup returns nothing', async () => {
      const auth = factory.auth({ user: { id: 'co-owner' } });
      const targetUserId = 'target-1';
      mocks.sharedSpace.getMember
        .mockResolvedValueOnce(makeMemberResult({ userId: 'co-owner', role: SharedSpaceRole.Owner })) // requireRole check
        .mockResolvedValueOnce(makeMemberResult({ userId: targetUserId, role: SharedSpaceRole.Viewer })); // existingMember fetch
      mocks.sharedSpace.getById.mockResolvedValue(void 0);

      await expect(
        sut.updateMember(auth, 'space-1', targetUserId, { role: SharedSpaceRole.Editor }),
      ).rejects.toBeInstanceOf(NotFoundException);
      expect(mocks.sharedSpace.updateMember).not.toHaveBeenCalled();
    });
  });

  describe('removeMember', () => {
    it('should allow owner to remove others', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const targetUserId = newUuid();
      const ownerMember = makeMemberResult({ spaceId, userId: auth.user.id, role: SharedSpaceRole.Owner });

      mocks.sharedSpace.getMember.mockResolvedValue(ownerMember);
      // testq-6: fail-closed — a real space whose creator is neither actor nor target (not the rbac-4 case).
      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: spaceId, createdById: newUuid() }));
      mocks.sharedSpace.getLinkedAlbumIds.mockResolvedValue([]);
      mocks.sharedSpace.removeMember.mockResolvedValue(void 0);
      mocks.sharedSpace.removeOwnedAlbumLinksAddedBy.mockResolvedValue([]);
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      await sut.removeMember(auth, spaceId, targetUserId);

      expect(mocks.sharedSpace.removeMember).toHaveBeenCalledWith(spaceId, targetUserId, expect.anything());
    });

    it('should allow non-owner to leave (self-remove)', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const viewerMember = makeMemberResult({ spaceId, userId: auth.user.id, role: SharedSpaceRole.Viewer });

      mocks.sharedSpace.getMember.mockResolvedValue(viewerMember);
      mocks.sharedSpace.getById.mockResolvedValue(void 0);
      mocks.sharedSpace.getLinkedAlbumIds.mockResolvedValue([]);
      mocks.sharedSpace.removeMember.mockResolvedValue(void 0);
      mocks.sharedSpace.removeOwnedAlbumLinksAddedBy.mockResolvedValue([]);
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      await sut.removeMember(auth, spaceId, auth.user.id);

      expect(mocks.sharedSpace.removeMember).toHaveBeenCalledWith(spaceId, auth.user.id, expect.anything());
    });

    it('should throw if owner tries to leave', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const ownerMember = makeMemberResult({ spaceId, userId: auth.user.id, role: SharedSpaceRole.Owner });

      mocks.sharedSpace.getMember.mockResolvedValue(ownerMember);
      mocks.sharedSpace.getById.mockResolvedValue(void 0);
      mocks.sharedSpace.getLinkedAlbumIds.mockResolvedValue([]);

      await expect(sut.removeMember(auth, spaceId, auth.user.id)).rejects.toBeInstanceOf(BadRequestException);
      expect(mocks.sharedSpace.removeMember).not.toHaveBeenCalled();
    });

    it('should throw if non-owner tries to remove others', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const viewerMember = makeMemberResult({ spaceId, userId: auth.user.id, role: SharedSpaceRole.Viewer });

      mocks.sharedSpace.getMember.mockResolvedValue(viewerMember);
      mocks.sharedSpace.getById.mockResolvedValue(void 0);
      mocks.sharedSpace.getLinkedAlbumIds.mockResolvedValue([]);

      await expect(sut.removeMember(auth, spaceId, newUuid())).rejects.toBeInstanceOf(ForbiddenException);
      expect(mocks.sharedSpace.removeMember).not.toHaveBeenCalled();
    });

    it('should log member_leave when member leaves', async () => {
      const auth = factory.auth({ user: { id: 'user-1' } });
      mocks.sharedSpace.getMember.mockResolvedValue(
        makeMemberResult({ userId: 'user-1', role: SharedSpaceRole.Editor }),
      );
      mocks.sharedSpace.getById.mockResolvedValue(void 0);
      mocks.sharedSpace.getLinkedAlbumIds.mockResolvedValue([]);
      mocks.sharedSpace.removeMember.mockResolvedValue(void 0);
      mocks.sharedSpace.removeOwnedAlbumLinksAddedBy.mockResolvedValue([]);
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      await sut.removeMember(auth, 'space-1', 'user-1');

      expect(mocks.sharedSpace.logActivity).toHaveBeenCalledWith({
        spaceId: 'space-1',
        userId: 'user-1',
        type: SharedSpaceActivityType.MemberLeave,
        data: {},
      });
    });

    it('should log member_remove when owner removes a member', async () => {
      const auth = factory.auth({ user: { id: 'owner-1' } });
      mocks.sharedSpace.getMember.mockResolvedValue(
        makeMemberResult({ userId: 'owner-1', role: SharedSpaceRole.Owner }),
      );
      // testq-6: fail-closed — a real space whose creator is neither actor nor target (not the rbac-4 case).
      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: 'space-1', createdById: newUuid() }));
      mocks.sharedSpace.getLinkedAlbumIds.mockResolvedValue([]);
      mocks.sharedSpace.removeMember.mockResolvedValue(void 0);
      mocks.sharedSpace.removeOwnedAlbumLinksAddedBy.mockResolvedValue([]);
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      await sut.removeMember(auth, 'space-1', 'other-user');

      expect(mocks.sharedSpace.logActivity).toHaveBeenCalledWith({
        spaceId: 'space-1',
        userId: auth.user.id,
        type: SharedSpaceActivityType.MemberRemove,
        data: { removedUserId: 'other-user' },
      });
    });

    it('should queue metadata backfill when a member leaves', async () => {
      const auth = factory.auth({ user: { id: 'user-1' } });
      mocks.sharedSpace.getMember.mockResolvedValue(
        makeMemberResult({ userId: 'user-1', role: SharedSpaceRole.Editor }),
      );
      mocks.sharedSpace.getById.mockResolvedValue(void 0);
      mocks.sharedSpace.getLinkedAlbumIds.mockResolvedValue([]);
      mocks.sharedSpace.removeMember.mockResolvedValue(void 0);
      mocks.sharedSpace.removeOwnedAlbumLinksAddedBy.mockResolvedValue([]);
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      await sut.removeMember(auth, 'space-1', 'user-1');

      expect(mocks.job.queue).toHaveBeenCalledTimes(1);
      expect(mocks.job.queue).toHaveBeenCalledWith({
        name: JobName.SharedSpacePersonMetadataBackfill,
        data: {},
      });
      expect(mocks.job.queue).not.toHaveBeenCalledWith(
        expect.objectContaining({ name: JobName.SharedSpaceFaceMatchAll }),
      );
    });

    it('should queue metadata backfill when an owner removes a member', async () => {
      const auth = factory.auth({ user: { id: 'owner-1' } });
      mocks.sharedSpace.getMember.mockResolvedValue(
        makeMemberResult({ userId: 'owner-1', role: SharedSpaceRole.Owner }),
      );
      // testq-6: fail-closed — a real space whose creator is neither actor nor target (not the rbac-4 case).
      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: 'space-1', createdById: newUuid() }));
      mocks.sharedSpace.getLinkedAlbumIds.mockResolvedValue([]);
      mocks.sharedSpace.removeMember.mockResolvedValue(void 0);
      mocks.sharedSpace.removeOwnedAlbumLinksAddedBy.mockResolvedValue([]);
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      await sut.removeMember(auth, 'space-1', 'other-user');

      expect(mocks.job.queue).toHaveBeenCalledTimes(1);
      expect(mocks.job.queue).toHaveBeenCalledWith({
        name: JobName.SharedSpacePersonMetadataBackfill,
        data: {},
      });
      expect(mocks.job.queue).not.toHaveBeenCalledWith(
        expect.objectContaining({ name: JobName.SharedSpaceFaceMatchAll }),
      );
    });

    it('rejects removing the space creator (rbac-4)', async () => {
      const auth = factory.auth({ user: { id: 'co-owner' } });
      const creatorId = 'creator-1';
      mocks.sharedSpace.getMember.mockResolvedValue(
        makeMemberResult({ userId: 'co-owner', role: SharedSpaceRole.Owner }),
      );
      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: 'space-1', createdById: creatorId }));
      mocks.sharedSpace.getLinkedAlbumIds.mockResolvedValue([]);

      await expect(sut.removeMember(auth, 'space-1', creatorId)).rejects.toBeInstanceOf(ForbiddenException);
      expect(mocks.sharedSpace.removeMember).not.toHaveBeenCalled();
    });

    // testq-6: the creator-removal guard used to silently no-op when getById returned undefined
    // (`if (space && ...)`) — pin the fail-closed replacement directly, independent of the e2e negatives.
    it('fails closed (does not silently allow the removal) when the space lookup returns nothing', async () => {
      const auth = factory.auth({ user: { id: 'co-owner' } });
      mocks.sharedSpace.getMember.mockResolvedValue(
        makeMemberResult({ userId: 'co-owner', role: SharedSpaceRole.Owner }),
      );
      mocks.sharedSpace.getById.mockResolvedValue(void 0);
      mocks.sharedSpace.getLinkedAlbumIds.mockResolvedValue([]);

      await expect(sut.removeMember(auth, 'space-1', 'target-1')).rejects.toBeInstanceOf(NotFoundException);
      expect(mocks.sharedSpace.removeMember).not.toHaveBeenCalled();
    });

    it('still allows removing a non-creator member', async () => {
      const auth = factory.auth({ user: { id: 'owner-1' } });
      mocks.sharedSpace.getMember.mockResolvedValue(
        makeMemberResult({ userId: 'owner-1', role: SharedSpaceRole.Owner }),
      );
      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: 'space-1', createdById: 'owner-1' }));
      mocks.sharedSpace.getLinkedAlbumIds.mockResolvedValue([]);
      mocks.sharedSpace.removeMember.mockResolvedValue(void 0);
      mocks.sharedSpace.removeOwnedAlbumLinksAddedBy.mockResolvedValue([]);
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      await sut.removeMember(auth, 'space-1', 'other-user');

      expect(mocks.sharedSpace.removeMember).toHaveBeenCalledWith('space-1', 'other-user', expect.anything());
    });

    it("unlinks the departing member's OWNED albums on removal (albums-6)", async () => {
      const auth = factory.auth({ user: { id: 'owner-1' } });
      mocks.sharedSpace.getMember.mockResolvedValue(
        makeMemberResult({ userId: 'owner-1', role: SharedSpaceRole.Owner }),
      );
      mocks.sharedSpace.getById.mockResolvedValue(
        factory.sharedSpace({ id: 'space-1', createdById: 'owner-1', faceRecognitionEnabled: false }),
      );
      mocks.sharedSpace.getLinkedAlbumIds.mockResolvedValue([]);
      mocks.sharedSpace.removeMember.mockResolvedValue(void 0);
      mocks.sharedSpace.removeOwnedAlbumLinksAddedBy.mockResolvedValue(['album-a']);
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      await sut.removeMember(auth, 'space-1', 'member-2');

      expect(mocks.sharedSpace.removeOwnedAlbumLinksAddedBy).toHaveBeenCalledWith(
        'space-1',
        'member-2',
        expect.anything(),
      );
    });

    it("unlinks the leaver's OWNED albums on self-leave (albums-6)", async () => {
      const auth = factory.auth({ user: { id: 'member-2' } });
      mocks.sharedSpace.getMember.mockResolvedValue(
        makeMemberResult({ userId: 'member-2', role: SharedSpaceRole.Editor }),
      );
      mocks.sharedSpace.getById.mockResolvedValue(
        factory.sharedSpace({ id: 'space-1', createdById: 'owner-1', faceRecognitionEnabled: false }),
      );
      mocks.sharedSpace.getLinkedAlbumIds.mockResolvedValue([]);
      mocks.sharedSpace.removeMember.mockResolvedValue(void 0);
      mocks.sharedSpace.removeOwnedAlbumLinksAddedBy.mockResolvedValue([]);
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      await sut.removeMember(auth, 'space-1', 'member-2');

      expect(mocks.sharedSpace.removeOwnedAlbumLinksAddedBy).toHaveBeenCalledWith(
        'space-1',
        'member-2',
        expect.anything(),
      );
    });

    it('enqueues album grant reconcile for the space albums on member removal (correctness-4)', async () => {
      const auth = factory.auth({ user: { id: 'owner-1' } });
      mocks.sharedSpace.getMember.mockResolvedValue(
        makeMemberResult({ userId: 'owner-1', role: SharedSpaceRole.Owner }),
      );
      mocks.sharedSpace.getById.mockResolvedValue(
        factory.sharedSpace({ id: 'space-1', createdById: 'owner-1', faceRecognitionEnabled: false }),
      );
      mocks.sharedSpace.getLinkedAlbumIds.mockResolvedValue(['album-a', 'album-b']);
      mocks.sharedSpace.removeMember.mockResolvedValue(void 0);
      mocks.sharedSpace.removeOwnedAlbumLinksAddedBy.mockResolvedValue([]);
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      await sut.removeMember(auth, 'space-1', 'member-2');

      expect(mocks.job.queue).toHaveBeenCalledWith({
        name: JobName.SharedSpaceAlbumGrantReconcile,
        data: { albumIds: ['album-a', 'album-b'] },
      });
    });

    it('does NOT enqueue reconcile when the space has no linked albums', async () => {
      const auth = factory.auth({ user: { id: 'owner-1' } });
      mocks.sharedSpace.getMember.mockResolvedValue(
        makeMemberResult({ userId: 'owner-1', role: SharedSpaceRole.Owner }),
      );
      mocks.sharedSpace.getById.mockResolvedValue(
        factory.sharedSpace({ id: 'space-1', createdById: 'owner-1', faceRecognitionEnabled: false }),
      );
      mocks.sharedSpace.getLinkedAlbumIds.mockResolvedValue([]);
      mocks.sharedSpace.removeMember.mockResolvedValue(void 0);
      mocks.sharedSpace.removeOwnedAlbumLinksAddedBy.mockResolvedValue([]);
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      await sut.removeMember(auth, 'space-1', 'member-2');

      expect(mocks.job.queue).not.toHaveBeenCalledWith(
        expect.objectContaining({ name: JobName.SharedSpaceAlbumGrantReconcile }),
      );
    });

    // L16: cleanupDepartingMemberAlbums's auto-unlink was invisible in the activity feed —
    // remaining members had no record of which albums vanished or why. removeMember must log
    // one AlbumUnlink per auto-removed album (in addition to MemberRemove/MemberLeave).
    it('logs an AlbumUnlink activity for each auto-removed departing-member album on removal (L16)', async () => {
      const auth = factory.auth({ user: { id: 'owner-1' } });
      mocks.sharedSpace.getMember.mockResolvedValue(
        makeMemberResult({ userId: 'owner-1', role: SharedSpaceRole.Owner }),
      );
      mocks.sharedSpace.getById.mockResolvedValue(
        factory.sharedSpace({ id: 'space-1', createdById: 'owner-1', faceRecognitionEnabled: false }),
      );
      mocks.sharedSpace.getLinkedAlbumIds.mockResolvedValue([]);
      mocks.sharedSpace.removeMember.mockResolvedValue(void 0);
      mocks.sharedSpace.removeOwnedAlbumLinksAddedBy.mockResolvedValue(['album-a']);
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);
      mocks.album.getById.mockResolvedValue({ albumName: 'Trip' } as any);

      await sut.removeMember(auth, 'space-1', 'member-2');

      expect(mocks.sharedSpace.logActivity).toHaveBeenCalledWith({
        spaceId: 'space-1',
        userId: auth.user.id,
        type: SharedSpaceActivityType.AlbumUnlink,
        data: { albumId: 'album-a', albumName: 'Trip' },
      });
      // still logs MemberRemove too — AlbumUnlink is additional, not a replacement
      expect(mocks.sharedSpace.logActivity).toHaveBeenCalledWith(
        expect.objectContaining({ type: SharedSpaceActivityType.MemberRemove }),
      );
    });

    it('logs an AlbumUnlink activity for each auto-removed album on self-leave (L16)', async () => {
      const auth = factory.auth({ user: { id: 'member-2' } });
      mocks.sharedSpace.getMember.mockResolvedValue(
        makeMemberResult({ userId: 'member-2', role: SharedSpaceRole.Editor }),
      );
      mocks.sharedSpace.getById.mockResolvedValue(
        factory.sharedSpace({ id: 'space-1', createdById: 'owner-1', faceRecognitionEnabled: false }),
      );
      mocks.sharedSpace.getLinkedAlbumIds.mockResolvedValue([]);
      mocks.sharedSpace.removeMember.mockResolvedValue(void 0);
      mocks.sharedSpace.removeOwnedAlbumLinksAddedBy.mockResolvedValue(['album-b']);
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);
      mocks.album.getById.mockResolvedValue({ albumName: 'Beach' } as any);

      await sut.removeMember(auth, 'space-1', 'member-2');

      expect(mocks.sharedSpace.logActivity).toHaveBeenCalledWith({
        spaceId: 'space-1',
        userId: 'member-2',
        type: SharedSpaceActivityType.AlbumUnlink,
        data: { albumId: 'album-b', albumName: 'Beach' },
      });
    });

    it('does NOT log AlbumUnlink when no albums were auto-removed (L16)', async () => {
      const auth = factory.auth({ user: { id: 'owner-1' } });
      mocks.sharedSpace.getMember.mockResolvedValue(
        makeMemberResult({ userId: 'owner-1', role: SharedSpaceRole.Owner }),
      );
      mocks.sharedSpace.getById.mockResolvedValue(
        factory.sharedSpace({ id: 'space-1', createdById: 'owner-1', faceRecognitionEnabled: false }),
      );
      mocks.sharedSpace.getLinkedAlbumIds.mockResolvedValue([]);
      mocks.sharedSpace.removeMember.mockResolvedValue(void 0);
      mocks.sharedSpace.removeOwnedAlbumLinksAddedBy.mockResolvedValue([]);
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      await sut.removeMember(auth, 'space-1', 'member-2');

      expect(mocks.sharedSpace.logActivity).not.toHaveBeenCalledWith(
        expect.objectContaining({ type: SharedSpaceActivityType.AlbumUnlink }),
      );
      expect(mocks.album.getById).not.toHaveBeenCalled();
    });

    // fallback name for an album that's already gone (deleted) by the time we log — album.getById
    // filters deletedAt IS NULL, so a trashed own album (M9 now unlinks those too) resolves undefined.
    it('falls back to a generic name when the auto-removed album is deleted/gone (L16)', async () => {
      const auth = factory.auth({ user: { id: 'owner-1' } });
      mocks.sharedSpace.getMember.mockResolvedValue(
        makeMemberResult({ userId: 'owner-1', role: SharedSpaceRole.Owner }),
      );
      mocks.sharedSpace.getById.mockResolvedValue(
        factory.sharedSpace({ id: 'space-1', createdById: 'owner-1', faceRecognitionEnabled: false }),
      );
      mocks.sharedSpace.getLinkedAlbumIds.mockResolvedValue([]);
      mocks.sharedSpace.removeMember.mockResolvedValue(void 0);
      mocks.sharedSpace.removeOwnedAlbumLinksAddedBy.mockResolvedValue(['album-trashed']);
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);
      mocks.album.getById.mockResolvedValue(void 0);

      await sut.removeMember(auth, 'space-1', 'member-2');

      expect(mocks.sharedSpace.logActivity).toHaveBeenCalledWith({
        spaceId: 'space-1',
        userId: auth.user.id,
        type: SharedSpaceActivityType.AlbumUnlink,
        data: { albumId: 'album-trashed', albumName: 'Deleted album' },
      });
    });
  });

  describe('addAssets', () => {
    it('should add assets when editor', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const assetId1 = newUuid();
      const assetId2 = newUuid();
      const editorMember = makeMemberResult({ spaceId, userId: auth.user.id, role: SharedSpaceRole.Editor });
      const space = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: false });

      mocks.sharedSpace.getMember.mockResolvedValue(editorMember);
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([assetId1, assetId2]));
      mocks.sharedSpace.addAssets.mockResolvedValue([
        { spaceId, assetId: assetId1, addedById: auth.user.id },
        { spaceId, assetId: assetId2, addedById: auth.user.id },
      ] as any);
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.update.mockResolvedValue(space);
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      await sut.addAssets(auth, spaceId, { assetIds: [assetId1, assetId2] });

      expect(mocks.sharedSpace.addAssets).toHaveBeenCalledWith([
        { spaceId, assetId: assetId1, addedById: auth.user.id },
        { spaceId, assetId: assetId2, addedById: auth.user.id },
      ]);
    });

    it('should reject adding assets the user does not have access to', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const ownedAssetId = newUuid();
      const foreignAssetId = newUuid();
      const editorMember = makeMemberResult({ spaceId, userId: auth.user.id, role: SharedSpaceRole.Editor });

      mocks.sharedSpace.getMember.mockResolvedValue(editorMember);
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([ownedAssetId]));
      mocks.access.asset.checkAlbumAccess.mockResolvedValue(new Set());
      mocks.access.asset.checkPartnerAccess.mockResolvedValue(new Set());
      mocks.access.spaceAsset.checkSpaceAccess.mockResolvedValue(new Set());

      await expect(sut.addAssets(auth, spaceId, { assetIds: [ownedAssetId, foreignAssetId] })).rejects.toThrow();

      expect(mocks.sharedSpace.addAssets).not.toHaveBeenCalled();
    });

    it('rejects re-adding an asset the caller can only READ via a space-linked album (rbac-2)', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const albumOnlyAssetId = newUuid();
      const editorMember = makeMemberResult({ spaceId, userId: auth.user.id, role: SharedSpaceRole.Editor });

      mocks.sharedSpace.getMember.mockResolvedValue(editorMember);
      // Caller neither owns nor partners the asset — they only reach it through a space-linked album.
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set());
      mocks.access.asset.checkPartnerAccess.mockResolvedValue(new Set());
      mocks.access.asset.checkAlbumAccess.mockResolvedValue(new Set([albumOnlyAssetId]));
      mocks.access.spaceAsset.checkSpaceAccess.mockResolvedValue(new Set([albumOnlyAssetId]));

      await expect(sut.addAssets(auth, spaceId, { assetIds: [albumOnlyAssetId] })).rejects.toBeInstanceOf(
        BadRequestException,
      );

      expect(mocks.sharedSpace.addAssets).not.toHaveBeenCalled();
      // AssetShare must NOT consult the album/space READ arms — those are the escalation surface.
      expect(mocks.access.asset.checkAlbumAccess).not.toHaveBeenCalled();
      expect(mocks.access.spaceAsset.checkSpaceAccess).not.toHaveBeenCalled();
    });

    it('allows an editor to add a partner-shared asset (AssetShare includes partner) (rbac-2)', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const partnerAssetId = newUuid();
      const editorMember = makeMemberResult({ spaceId, userId: auth.user.id, role: SharedSpaceRole.Editor });
      const space = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: false });

      mocks.sharedSpace.getMember.mockResolvedValue(editorMember);
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set());
      mocks.access.asset.checkPartnerAccess.mockResolvedValue(new Set([partnerAssetId]));
      mocks.sharedSpace.addAssets.mockResolvedValue([
        { spaceId, assetId: partnerAssetId, addedById: auth.user.id },
      ] as any);
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.update.mockResolvedValue(space);
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      await sut.addAssets(auth, spaceId, { assetIds: [partnerAssetId] });

      expect(mocks.sharedSpace.addAssets).toHaveBeenCalledWith([
        { spaceId, assetId: partnerAssetId, addedById: auth.user.id },
      ]);
    });

    it('should NOT auto-set thumbnailAssetId when space has no thumbnail', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const assetId1 = newUuid();
      const editorMember = makeMemberResult({ spaceId, userId: auth.user.id, role: SharedSpaceRole.Editor });
      const space = factory.sharedSpace({ id: spaceId, thumbnailAssetId: null, faceRecognitionEnabled: false });

      mocks.sharedSpace.getMember.mockResolvedValue(editorMember);
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([assetId1]));
      mocks.sharedSpace.addAssets.mockResolvedValue([
        {
          spaceId,
          assetId: assetId1,
          addedById: auth.user.id,
          createId: newUuid(),
          updateId: newUuid(),
          createdAt: new Date(),
          addedAt: new Date(),
          updatedAt: new Date(),
        },
      ]);
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.update.mockResolvedValue(space);
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      await sut.addAssets(auth, spaceId, { assetIds: [assetId1] });

      expect(mocks.sharedSpace.update).toHaveBeenCalledWith(spaceId, { lastActivityAt: expect.any(Date) });
    });

    it('should update lastActivityAt when adding assets', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const assetId = newUuid();
      const editorMember = makeMemberResult({ spaceId, userId: auth.user.id, role: SharedSpaceRole.Editor });
      const space = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: false });

      mocks.sharedSpace.getMember.mockResolvedValue(editorMember);
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([assetId]));
      mocks.sharedSpace.addAssets.mockResolvedValue([
        {
          spaceId,
          assetId,
          addedById: auth.user.id,
          createId: newUuid(),
          updateId: newUuid(),
          createdAt: new Date(),
          addedAt: new Date(),
          updatedAt: new Date(),
        },
      ]);
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.update.mockResolvedValue(space);
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      await sut.addAssets(auth, spaceId, { assetIds: [assetId] });

      expect(mocks.sharedSpace.update).toHaveBeenCalledWith(
        spaceId,
        expect.objectContaining({ lastActivityAt: expect.any(Date) }),
      );
    });

    it('should throw when viewer tries to add', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const viewerMember = makeMemberResult({ spaceId, userId: auth.user.id, role: SharedSpaceRole.Viewer });

      mocks.sharedSpace.getMember.mockResolvedValue(viewerMember);

      await expect(sut.addAssets(auth, spaceId, { assetIds: [newUuid()] })).rejects.toBeInstanceOf(ForbiddenException);
      expect(mocks.sharedSpace.addAssets).not.toHaveBeenCalled();
    });

    it('should log activity when adding assets', async () => {
      const auth = factory.auth();
      const space = factory.sharedSpace({ faceRecognitionEnabled: false });
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Editor }));
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set(['a1', 'a2', 'a3']));
      mocks.sharedSpace.addAssets.mockResolvedValue([
        { spaceId: 'space-1', assetId: 'a1', addedById: auth.user.id },
        { spaceId: 'space-1', assetId: 'a2', addedById: auth.user.id },
        { spaceId: 'space-1', assetId: 'a3', addedById: auth.user.id },
      ] as any);
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.update.mockResolvedValue(space);
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      await sut.addAssets(auth, 'space-1', { assetIds: ['a1', 'a2', 'a3'] });

      expect(mocks.sharedSpace.logActivity).toHaveBeenCalledWith({
        spaceId: 'space-1',
        userId: auth.user.id,
        type: SharedSpaceActivityType.AssetAdd,
        data: { count: 3, assetIds: ['a1', 'a2', 'a3'] },
      });
    });

    it('should log actual inserted count, not requested count', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const space = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: false });
      const existingAssetId = newUuid();
      const newAssetId = newUuid();

      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Editor }));
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([existingAssetId, newAssetId]));
      // Only 1 row returned — the other was a duplicate (ON CONFLICT DO NOTHING)
      mocks.sharedSpace.addAssets.mockResolvedValue([{ spaceId, assetId: newAssetId, addedById: auth.user.id }] as any);
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.update.mockResolvedValue(space);
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      await sut.addAssets(auth, spaceId, { assetIds: [existingAssetId, newAssetId] });

      expect(mocks.sharedSpace.logActivity).toHaveBeenCalledWith(
        expect.objectContaining({
          data: expect.objectContaining({ count: 1 }),
        }),
      );
    });

    it('should queue SharedSpaceFaceMatch jobs when faceRecognitionEnabled is true', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const assetId1 = newUuid();
      const assetId2 = newUuid();
      const editorMember = makeMemberResult({ spaceId, userId: auth.user.id, role: SharedSpaceRole.Editor });
      const space = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true });

      mocks.sharedSpace.getMember.mockResolvedValue(editorMember);
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([assetId1, assetId2]));
      mocks.sharedSpace.addAssets.mockResolvedValue([
        { spaceId, assetId: assetId1, addedById: auth.user.id },
        { spaceId, assetId: assetId2, addedById: auth.user.id },
      ] as any);
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.update.mockResolvedValue(space);
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      await sut.addAssets(auth, spaceId, { assetIds: [assetId1, assetId2] });

      expect(mocks.job.queueAll).toHaveBeenCalledTimes(1);
      expect(mocks.job.queueAll).toHaveBeenCalledWith([
        { name: JobName.SharedSpaceFaceMatch, data: { spaceId, assetId: assetId1 } },
        { name: JobName.SharedSpaceFaceMatch, data: { spaceId, assetId: assetId2 } },
      ]);
      expectNoSharedSpaceFaceIdentityRootJobs(mocks);
    });

    it('should not queue SharedSpaceFaceMatch jobs when faceRecognitionEnabled is false', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const assetId = newUuid();
      const editorMember = makeMemberResult({ spaceId, userId: auth.user.id, role: SharedSpaceRole.Editor });
      const space = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: false });

      mocks.sharedSpace.getMember.mockResolvedValue(editorMember);
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([assetId]));
      mocks.sharedSpace.addAssets.mockResolvedValue([{ spaceId, assetId, addedById: auth.user.id }] as any);
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.update.mockResolvedValue(space);
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      await sut.addAssets(auth, spaceId, { assetIds: [assetId] });

      expect(mocks.job.queue).not.toHaveBeenCalledWith(expect.objectContaining({ name: JobName.SharedSpaceFaceMatch }));
      expect(mocks.job.queueAll).not.toHaveBeenCalledWith(
        expect.arrayContaining([expect.objectContaining({ name: JobName.SharedSpaceFaceMatch })]),
      );
      expectNoSharedSpaceFaceIdentityRootJobs(mocks);
    });

    // #751 — stacks in spaces must be atomic. Adding any stack member must
    // contribute the WHOLE stack, otherwise a child can be contributed while
    // its collapse-primary is not, and it counts but never renders.
    it('should expand a stacked asset to its whole stack before inserting', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const primaryId = newUuid();
      const childId = newUuid();
      const editorMember = makeMemberResult({ spaceId, userId: auth.user.id, role: SharedSpaceRole.Editor });
      const space = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: false });

      mocks.sharedSpace.getMember.mockResolvedValue(editorMember);
      // The client only selected the primary, but the stack has a child.
      mocks.sharedSpace.getStackedAssetIds.mockResolvedValue([primaryId, childId]);
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([primaryId, childId]));
      mocks.sharedSpace.addAssets.mockResolvedValue([
        { spaceId, assetId: primaryId, addedById: auth.user.id },
        { spaceId, assetId: childId, addedById: auth.user.id },
      ] as any);
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.update.mockResolvedValue(space);
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      await sut.addAssets(auth, spaceId, { assetIds: [primaryId] });

      // Add restricts auto-expanded siblings to space-eligible visibility.
      expect(mocks.sharedSpace.getStackedAssetIds).toHaveBeenCalledWith(
        [primaryId],
        [AssetVisibility.Archive, AssetVisibility.Timeline],
      );
      expect(mocks.sharedSpace.addAssets).toHaveBeenCalledWith([
        { spaceId, assetId: primaryId, addedById: auth.user.id },
        { spaceId, assetId: childId, addedById: auth.user.id },
      ]);
    });

    it('omits an inaccessible automatic sibling while adding the requested partner asset', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const childId = newUuid();
      const inaccessiblePrimaryId = newUuid();
      const editorMember = makeMemberResult({ spaceId, userId: auth.user.id, role: SharedSpaceRole.Editor });
      const space = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true });

      mocks.sharedSpace.getMember.mockResolvedValue(editorMember);
      // Selecting the child expands to a primary the user cannot read.
      mocks.sharedSpace.getStackedAssetIds.mockResolvedValue([childId, inaccessiblePrimaryId]);
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set());
      mocks.access.asset.checkAlbumAccess.mockResolvedValue(new Set());
      mocks.access.asset.checkPartnerAccess.mockResolvedValue(new Set([childId]));
      mocks.access.spaceAsset.checkSpaceAccess.mockResolvedValue(new Set());
      mocks.sharedSpace.addAssets.mockResolvedValue([{ spaceId, assetId: childId, addedById: auth.user.id }] as any);
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.update.mockResolvedValue(space);
      mocks.sharedSpace.logActivity.mockResolvedValue();

      await sut.addAssets(auth, spaceId, { assetIds: [childId] });

      expect(mocks.sharedSpace.addAssets).toHaveBeenCalledExactlyOnceWith([
        { spaceId, assetId: childId, addedById: auth.user.id },
      ]);
      expect(mocks.job.queueAll).toHaveBeenCalledExactlyOnceWith([
        { name: JobName.SharedSpaceFaceMatch, data: { spaceId, assetId: childId } },
      ]);
      expect(mocks.sharedSpace.logActivity).toHaveBeenCalledWith(
        expect.objectContaining({ data: { count: 1, assetIds: [childId] } }),
      );
    });

    it('should queue SharedSpaceFaceMatch jobs for every expanded stack member', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const primaryId = newUuid();
      const childId = newUuid();
      const editorMember = makeMemberResult({ spaceId, userId: auth.user.id, role: SharedSpaceRole.Editor });
      const space = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true });

      mocks.sharedSpace.getMember.mockResolvedValue(editorMember);
      mocks.sharedSpace.getStackedAssetIds.mockResolvedValue([primaryId, childId]);
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([primaryId, childId]));
      mocks.sharedSpace.addAssets.mockResolvedValue([
        { spaceId, assetId: primaryId, addedById: auth.user.id },
        { spaceId, assetId: childId, addedById: auth.user.id },
      ] as any);
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.update.mockResolvedValue(space);
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      await sut.addAssets(auth, spaceId, { assetIds: [primaryId] });

      expect(mocks.job.queueAll).toHaveBeenCalledWith([
        { name: JobName.SharedSpaceFaceMatch, data: { spaceId, assetId: primaryId } },
        { name: JobName.SharedSpaceFaceMatch, data: { spaceId, assetId: childId } },
      ]);
    });
  });

  describe('queueBulkAdd', () => {
    it('should queue SharedSpaceBulkAddAssets job when called by editor', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const editorMember = makeMemberResult({ spaceId, userId: auth.user.id, role: SharedSpaceRole.Editor });

      mocks.sharedSpace.getMember.mockResolvedValue(editorMember);

      await sut.queueBulkAdd(auth, spaceId);

      expect(mocks.job.queue).toHaveBeenCalledWith({
        name: JobName.SharedSpaceBulkAddAssets,
        data: { spaceId, userId: auth.user.id },
      });
    });

    it('should queue job when called by owner', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const ownerMember = makeMemberResult({ spaceId, userId: auth.user.id, role: SharedSpaceRole.Owner });

      mocks.sharedSpace.getMember.mockResolvedValue(ownerMember);

      await sut.queueBulkAdd(auth, spaceId);

      expect(mocks.job.queue).toHaveBeenCalledWith({
        name: JobName.SharedSpaceBulkAddAssets,
        data: { spaceId, userId: auth.user.id },
      });
    });

    it('should throw ForbiddenException when called by viewer', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const viewerMember = makeMemberResult({ spaceId, userId: auth.user.id, role: SharedSpaceRole.Viewer });

      mocks.sharedSpace.getMember.mockResolvedValue(viewerMember);

      await expect(sut.queueBulkAdd(auth, spaceId)).rejects.toBeInstanceOf(ForbiddenException);
      expect(mocks.job.queue).not.toHaveBeenCalled();
    });

    it('should throw ForbiddenException when called by non-member', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();

      mocks.sharedSpace.getMember.mockResolvedValue(void 0);

      await expect(sut.queueBulkAdd(auth, spaceId)).rejects.toBeInstanceOf(ForbiddenException);
      expect(mocks.job.queue).not.toHaveBeenCalled();
    });

    it('should return spaceId', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const editorMember = makeMemberResult({ spaceId, userId: auth.user.id, role: SharedSpaceRole.Editor });

      mocks.sharedSpace.getMember.mockResolvedValue(editorMember);

      const result = await sut.queueBulkAdd(auth, spaceId);

      expect(result).toEqual({ spaceId });
    });
  });

  describe('removeAssets', () => {
    beforeEach(() => {
      // removeAssets now gates face cleanup on assets with no other space path; echo the removed
      // ids back so the cleanup branch runs and the existing call-assertions still hold.
      mocks.sharedSpace.getAssetIdsWithoutOtherSpacePath.mockImplementation((_spaceId, ids) => Promise.resolve(ids));
      mocks.sharedSpace.removePersonFacesByAssetIds.mockResolvedValue(void 0);
      mocks.sharedSpace.deleteOrphanedPersons.mockResolvedValue(void 0);
    });

    it('should throw when space is not found after role check', async () => {
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Editor }));
      mocks.sharedSpace.getById.mockResolvedValue(void 0);

      await expect(sut.removeAssets(factory.auth(), newUuid(), { assetIds: [newUuid()] })).rejects.toThrow(
        'Space not found',
      );
    });

    it('should remove assets when editor', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const assetId1 = newUuid();
      const assetId2 = newUuid();
      const editorMember = makeMemberResult({ spaceId, userId: auth.user.id, role: SharedSpaceRole.Editor });

      mocks.sharedSpace.getMember.mockResolvedValue(editorMember);
      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: spaceId }));
      mocks.sharedSpace.removeAssets.mockImplementation((_spaceId: string, ids: string[]) => Promise.resolve(ids));
      mocks.sharedSpace.getLastAssetAddedAt.mockResolvedValue(new Date());
      mocks.sharedSpace.update.mockResolvedValue(factory.sharedSpace({ id: spaceId }));
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      await sut.removeAssets(auth, spaceId, { assetIds: [assetId1, assetId2] });

      expect(mocks.sharedSpace.removeAssets).toHaveBeenCalledWith(spaceId, [assetId1, assetId2]);
    });

    it('should recompute lastActivityAt after removing assets', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const lastDate = new Date('2026-03-01T00:00:00.000Z');
      const editorMember = makeMemberResult({ spaceId, userId: auth.user.id, role: SharedSpaceRole.Editor });

      mocks.sharedSpace.getMember.mockResolvedValue(editorMember);
      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: spaceId }));
      mocks.sharedSpace.removeAssets.mockImplementation((_spaceId: string, ids: string[]) => Promise.resolve(ids));
      mocks.sharedSpace.getLastAssetAddedAt.mockResolvedValue(lastDate);
      mocks.sharedSpace.update.mockResolvedValue(factory.sharedSpace({ id: spaceId, lastActivityAt: lastDate }));
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      await sut.removeAssets(auth, spaceId, { assetIds: [newUuid()] });

      expect(mocks.sharedSpace.getLastAssetAddedAt).toHaveBeenCalledWith(spaceId);
      expect(mocks.sharedSpace.update).toHaveBeenCalledWith(spaceId, { lastActivityAt: lastDate });
    });

    it('should set lastActivityAt to null when removing last assets', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const editorMember = makeMemberResult({ spaceId, userId: auth.user.id, role: SharedSpaceRole.Editor });

      mocks.sharedSpace.getMember.mockResolvedValue(editorMember);
      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: spaceId }));
      mocks.sharedSpace.removeAssets.mockImplementation((_spaceId: string, ids: string[]) => Promise.resolve(ids));
      mocks.sharedSpace.getLastAssetAddedAt.mockResolvedValue(void 0);
      mocks.sharedSpace.update.mockResolvedValue(factory.sharedSpace({ id: spaceId, lastActivityAt: null }));
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      await sut.removeAssets(auth, spaceId, { assetIds: [newUuid()] });

      expect(mocks.sharedSpace.update).toHaveBeenCalledWith(spaceId, { lastActivityAt: null });
    });

    it('should clear thumbnailAssetId when the cover photo is removed', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const coverAssetId = newUuid();
      const editorMember = makeMemberResult({ spaceId, userId: auth.user.id, role: SharedSpaceRole.Editor });
      const space = factory.sharedSpace({ id: spaceId, thumbnailAssetId: coverAssetId });

      mocks.sharedSpace.getMember.mockResolvedValue(editorMember);
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.removeAssets.mockImplementation((_spaceId: string, ids: string[]) => Promise.resolve(ids));
      mocks.sharedSpace.getLastAssetAddedAt.mockResolvedValue(void 0);
      mocks.sharedSpace.update.mockResolvedValue(factory.sharedSpace({ id: spaceId, thumbnailAssetId: null }));
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      await sut.removeAssets(auth, spaceId, { assetIds: [coverAssetId] });

      expect(mocks.sharedSpace.update).toHaveBeenCalledWith(spaceId, {
        lastActivityAt: null,
        thumbnailAssetId: null,
      });
    });

    it('should not clear thumbnailAssetId when a non-cover photo is removed', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const coverAssetId = newUuid();
      const otherAssetId = newUuid();
      const editorMember = makeMemberResult({ spaceId, userId: auth.user.id, role: SharedSpaceRole.Editor });
      const space = factory.sharedSpace({ id: spaceId, thumbnailAssetId: coverAssetId });

      mocks.sharedSpace.getMember.mockResolvedValue(editorMember);
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.removeAssets.mockImplementation((_spaceId: string, ids: string[]) => Promise.resolve(ids));
      mocks.sharedSpace.getLastAssetAddedAt.mockResolvedValue(new Date());
      mocks.sharedSpace.update.mockResolvedValue(factory.sharedSpace({ id: spaceId }));
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      await sut.removeAssets(auth, spaceId, { assetIds: [otherAssetId] });

      expect(mocks.sharedSpace.update).toHaveBeenCalledWith(spaceId, {
        lastActivityAt: expect.any(Date),
      });
    });

    it('should throw when viewer tries to remove', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const viewerMember = makeMemberResult({ spaceId, userId: auth.user.id, role: SharedSpaceRole.Viewer });

      mocks.sharedSpace.getMember.mockResolvedValue(viewerMember);

      await expect(sut.removeAssets(auth, spaceId, { assetIds: [newUuid()] })).rejects.toBeInstanceOf(
        ForbiddenException,
      );
      expect(mocks.sharedSpace.removeAssets).not.toHaveBeenCalled();
    });

    it('should log activity when removing assets', async () => {
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Editor }));
      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace());
      mocks.sharedSpace.removeAssets.mockImplementation((_spaceId: string, ids: string[]) => Promise.resolve(ids));
      mocks.sharedSpace.getLastAssetAddedAt.mockResolvedValue(void 0);
      mocks.sharedSpace.update.mockResolvedValue(factory.sharedSpace());
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      const auth = factory.auth();
      await sut.removeAssets(auth, 'space-1', { assetIds: ['a1', 'a2'] });

      expect(mocks.sharedSpace.logActivity).toHaveBeenCalledWith({
        spaceId: 'space-1',
        userId: auth.user.id,
        type: SharedSpaceActivityType.AssetRemove,
        data: { count: 2 },
      });
    });

    it('should remove person faces by asset IDs after removing assets', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const assetId = newUuid();
      const editorMember = makeMemberResult({ spaceId, userId: auth.user.id, role: SharedSpaceRole.Editor });

      mocks.sharedSpace.getMember.mockResolvedValue(editorMember);
      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: spaceId }));
      mocks.sharedSpace.removeAssets.mockImplementation((_spaceId: string, ids: string[]) => Promise.resolve(ids));
      mocks.sharedSpace.getLastAssetAddedAt.mockResolvedValue(new Date());
      mocks.sharedSpace.update.mockResolvedValue(factory.sharedSpace({ id: spaceId }));
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);
      mocks.sharedSpace.removePersonFacesByAssetIds.mockResolvedValue(void 0);
      mocks.sharedSpace.deleteOrphanedPersons.mockResolvedValue(void 0);

      await sut.removeAssets(auth, spaceId, { assetIds: [assetId] });

      expect(mocks.sharedSpace.removePersonFacesByAssetIds).toHaveBeenCalledWith(spaceId, [assetId]);
      expect(mocks.sharedSpace.deleteOrphanedPersons).toHaveBeenCalledWith(spaceId);
    });

    it('should queue metadata backfill after removing assets because source evidence can change', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const assetId = newUuid();

      mocks.sharedSpace.getMember.mockResolvedValue(
        makeMemberResult({ spaceId, userId: auth.user.id, role: SharedSpaceRole.Editor }),
      );
      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: spaceId }));
      mocks.sharedSpace.removeAssets.mockImplementation((_spaceId: string, ids: string[]) => Promise.resolve(ids));
      mocks.sharedSpace.getLastAssetAddedAt.mockResolvedValue(new Date());
      mocks.sharedSpace.update.mockResolvedValue(factory.sharedSpace({ id: spaceId }));
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);
      mocks.sharedSpace.removePersonFacesByAssetIds.mockResolvedValue(void 0);
      mocks.sharedSpace.deleteOrphanedPersons.mockResolvedValue(void 0);

      await sut.removeAssets(auth, spaceId, { assetIds: [assetId] });

      expect(mocks.sharedSpace.removePersonFacesByAssetIds).toHaveBeenCalledWith(spaceId, [assetId]);
      expect(mocks.sharedSpace.deleteOrphanedPersons).toHaveBeenCalledWith(spaceId);
      expect(mocks.job.queue).toHaveBeenCalledTimes(1);
      expect(mocks.job.queue).toHaveBeenCalledWith({
        name: JobName.SharedSpacePersonMetadataBackfill,
        data: {},
      });
      expect(mocks.job.queue).not.toHaveBeenCalledWith(
        expect.objectContaining({ name: JobName.SharedSpaceFaceMatchAll }),
      );
      expect(mocks.job.queue).not.toHaveBeenCalledWith(expect.objectContaining({ name: JobName.FaceIdentityBackfill }));
      expect(mocks.job.queue).not.toHaveBeenCalledWith(
        expect.objectContaining({ name: JobName.AssetDetectFacesQueueAll }),
      );
      expect(mocks.job.queue).not.toHaveBeenCalledWith(
        expect.objectContaining({ name: JobName.FacialRecognitionQueueAll }),
      );
    });

    // #751 — removal must be stack-atomic too, otherwise removing the visible
    // (primary) tile leaves an orphaned child contributed to the space: it
    // counts but never renders.
    it('should expand removal to the whole stack', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const primaryId = newUuid();
      const childId = newUuid();
      const editorMember = makeMemberResult({ spaceId, userId: auth.user.id, role: SharedSpaceRole.Editor });

      mocks.sharedSpace.getMember.mockResolvedValue(editorMember);
      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: spaceId }));
      mocks.sharedSpace.getStackedAssetIds.mockResolvedValue([primaryId, childId]);
      mocks.sharedSpace.removeAssets.mockImplementation((_spaceId: string, ids: string[]) => Promise.resolve(ids));
      mocks.sharedSpace.getLastAssetAddedAt.mockResolvedValue(void 0);
      mocks.sharedSpace.update.mockResolvedValue(factory.sharedSpace({ id: spaceId }));
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      await sut.removeAssets(auth, spaceId, { assetIds: [primaryId] });

      // Remove reaches every live member regardless of visibility (no whitelist).
      expect(mocks.sharedSpace.getStackedAssetIds).toHaveBeenCalledWith([primaryId], undefined);
      expect(mocks.sharedSpace.removeAssets).toHaveBeenCalledWith(spaceId, [primaryId, childId]);
      expect(mocks.sharedSpace.removePersonFacesByAssetIds).toHaveBeenCalledWith(spaceId, [primaryId, childId]);
    });

    it('should clear the cover when a removed stack sibling is the cover photo', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const primaryId = newUuid();
      const childId = newUuid();
      const editorMember = makeMemberResult({ spaceId, userId: auth.user.id, role: SharedSpaceRole.Editor });
      // The cover is the child; the user removes only the primary tile.
      const space = factory.sharedSpace({ id: spaceId, thumbnailAssetId: childId });

      mocks.sharedSpace.getMember.mockResolvedValue(editorMember);
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getStackedAssetIds.mockResolvedValue([primaryId, childId]);
      mocks.sharedSpace.removeAssets.mockImplementation((_spaceId: string, ids: string[]) => Promise.resolve(ids));
      mocks.sharedSpace.getLastAssetAddedAt.mockResolvedValue(void 0);
      mocks.sharedSpace.update.mockResolvedValue(factory.sharedSpace({ id: spaceId, thumbnailAssetId: null }));
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      await sut.removeAssets(auth, spaceId, { assetIds: [primaryId] });

      expect(mocks.sharedSpace.update).toHaveBeenCalledWith(spaceId, {
        lastActivityAt: null,
        thumbnailAssetId: null,
      });
    });

    it('should still remove an explicitly requested trashed asset even if the stack query omits it', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const trashedId = newUuid();
      const editorMember = makeMemberResult({ spaceId, userId: auth.user.id, role: SharedSpaceRole.Editor });

      mocks.sharedSpace.getMember.mockResolvedValue(editorMember);
      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: spaceId }));
      // getStackedAssetIds excludes soft-deleted assets, so a trashed input is
      // absent from its result — the service must still honor the explicit id.
      mocks.sharedSpace.getStackedAssetIds.mockResolvedValue([]);
      mocks.sharedSpace.removeAssets.mockImplementation((_spaceId: string, ids: string[]) => Promise.resolve(ids));
      mocks.sharedSpace.getLastAssetAddedAt.mockResolvedValue(void 0);
      mocks.sharedSpace.update.mockResolvedValue(factory.sharedSpace({ id: spaceId }));
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      await sut.removeAssets(auth, spaceId, { assetIds: [trashedId] });

      expect(mocks.sharedSpace.removeAssets).toHaveBeenCalledWith(spaceId, [trashedId]);
    });
  });

  describe('getMapMarkers', () => {
    it('should require shared space read access', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();

      mocks.access.sharedSpace.checkMemberAccess.mockResolvedValue(new Set());

      await expect(sut.getMapMarkers(auth, spaceId)).rejects.toThrow();
      expect(mocks.sharedSpace.getMapMarkers).not.toHaveBeenCalled();
    });

    it('should return map markers for space assets', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const assetId1 = newUuid();
      const assetId2 = newUuid();

      mocks.access.sharedSpace.checkMemberAccess.mockResolvedValue(new Set([spaceId]));
      mocks.sharedSpace.getMapMarkers.mockResolvedValue([
        { id: assetId1, latitude: 40.7128, longitude: -74.006, city: 'New York', state: 'New York', country: 'USA' },
        {
          id: assetId2,
          latitude: 34.0522,
          longitude: -118.2437,
          city: 'Los Angeles',
          state: 'California',
          country: 'USA',
        },
      ]);

      const result = await sut.getMapMarkers(auth, spaceId);

      expect(result).toHaveLength(2);
      expect(result[0]).toEqual<MapMarkerResponseDto>({
        id: assetId1,
        lat: 40.7128,
        lon: -74.006,
        city: 'New York',
        state: 'New York',
        country: 'USA',
      });
      expect(result[1]).toEqual<MapMarkerResponseDto>({
        id: assetId2,
        lat: 34.0522,
        lon: -118.2437,
        city: 'Los Angeles',
        state: 'California',
        country: 'USA',
      });
      expect(mocks.access.sharedSpace.checkMemberAccess).toHaveBeenCalledWith(auth.user.id, new Set([spaceId]));
    });

    it('should return empty array when space has no geotagged assets', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();

      mocks.access.sharedSpace.checkMemberAccess.mockResolvedValue(new Set([spaceId]));
      mocks.sharedSpace.getMapMarkers.mockResolvedValue([]);

      const result = await sut.getMapMarkers(auth, spaceId);

      expect(result).toEqual([]);
      expect(mocks.sharedSpace.getMapMarkers).toHaveBeenCalledWith(spaceId);
    });

    it('should map marker fields correctly with null city/state/country', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const assetId = newUuid();

      mocks.access.sharedSpace.checkMemberAccess.mockResolvedValue(new Set([spaceId]));
      mocks.sharedSpace.getMapMarkers.mockResolvedValue([
        { id: assetId, latitude: 51.5074, longitude: -0.1278, city: null, state: null, country: null },
      ]);

      const result = await sut.getMapMarkers(auth, spaceId);

      expect(result).toHaveLength(1);
      expect(result[0]).toEqual<MapMarkerResponseDto>({
        id: assetId,
        lat: 51.5074,
        lon: -0.1278,
        city: null,
        state: null,
        country: null,
      });
    });
  });

  describe('markSpaceViewed', () => {
    it('should update lastViewedAt for the calling user', async () => {
      const auth = factory.auth();
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Viewer }));
      mocks.sharedSpace.updateMemberLastViewed.mockResolvedValue(void 0);

      await sut.markSpaceViewed(auth, 'space-1');

      expect(mocks.sharedSpace.updateMemberLastViewed).toHaveBeenCalledWith('space-1', auth.user.id);
    });

    it('should throw for non-members', async () => {
      const auth = factory.auth();
      mocks.sharedSpace.getMember.mockResolvedValue(void 0);

      await expect(sut.markSpaceViewed(auth, 'space-1')).rejects.toThrow('Not a member of this space');
    });
  });

  describe('getActivities', () => {
    it('should require membership', async () => {
      mocks.sharedSpace.getMember.mockResolvedValue(void 0);
      await expect(sut.getActivities(factory.auth(), 'space-1', {})).rejects.toThrow('Not a member');
    });

    it('should return mapped activities', async () => {
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult());
      mocks.sharedSpace.getActivities.mockResolvedValue([
        {
          id: 'act-1',
          type: 'asset_add',
          data: { count: 5 },
          createdAt: new Date('2026-03-10T12:00:00Z'),
          userId: 'user-1',
          name: 'Pierre',
          email: 'pierre@test.com',
          profileImagePath: '/path/to/img',
          avatarColor: UserAvatarColor.Primary,
          invitedByName: null,
          memberName: null,
        },
      ]);

      const result = await sut.getActivities(factory.auth(), 'space-1', {});

      expect(result).toEqual([
        {
          id: 'act-1',
          type: 'asset_add',
          data: { count: 5 },
          createdAt: '2026-03-10T12:00:00.000Z',
          userId: 'user-1',
          userName: 'Pierre',
          userEmail: 'pierre@test.com',
          userProfileImagePath: '/path/to/img',
          userAvatarColor: 'primary',
        },
      ]);
    });

    it('resolves the CURRENT album name for link/unlink activities (create-then-rename)', async () => {
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult());
      mocks.sharedSpace.getActivities.mockResolvedValue([
        {
          id: 'act-link',
          type: 'album_link',
          data: { albumId: 'album-1', albumName: '' }, // empty name captured at create-then-link time
          createdAt: new Date('2026-03-10T12:00:00Z'),
          userId: 'user-1',
          name: 'Writer',
          email: 'w@test.com',
          profileImagePath: null,
          avatarColor: UserAvatarColor.Primary,
          invitedByName: null,
          memberName: null,
        },
      ]);
      mocks.sharedSpace.getAlbumNamesByIds.mockResolvedValue([{ id: 'album-1', albumName: 'USA Trip' }]);

      const result = await sut.getActivities(factory.auth(), 'space-1', {});

      expect(mocks.sharedSpace.getAlbumNamesByIds).toHaveBeenCalledWith(['album-1']);
      expect((result[0].data as Record<string, unknown>).albumName).toBe('USA Trip');
    });

    it('drops link/unlink activities whose album no longer exists (abandoned create → auto-deleted)', async () => {
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult());
      mocks.sharedSpace.getActivities.mockResolvedValue([
        {
          id: 'act-link',
          type: 'album_link',
          data: { albumId: 'gone-1', albumName: '' },
          createdAt: new Date('2026-03-10T12:00:00Z'),
          userId: 'user-1',
          name: 'Writer',
          email: 'w@test.com',
          profileImagePath: null,
          avatarColor: UserAvatarColor.Primary,
          invitedByName: null,
          memberName: null,
        },
      ]);
      mocks.sharedSpace.getAlbumNamesByIds.mockResolvedValue([]); // album no longer exists

      const result = await sut.getActivities(factory.auth(), 'space-1', {});

      expect(result).toEqual([]);
    });

    it('should pass limit and offset to repository', async () => {
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult());
      mocks.sharedSpace.getActivities.mockResolvedValue([]);

      await sut.getActivities(factory.auth(), 'space-1', { limit: 10, offset: 20 });

      expect(mocks.sharedSpace.getActivities).toHaveBeenCalledWith('space-1', 10, 20);
    });
  });

  describe('getActivities inviter name', () => {
    it('copies invitedByName into data for member_join', async () => {
      const auth = factory.auth();
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ userId: auth.user.id }));
      mocks.sharedSpace.getActivities.mockResolvedValue([
        inviterActivityRow(SharedSpaceActivityType.MemberJoin, 'Anna'),
      ] as any);

      const [activity] = await sut.getActivities(auth, newUuid(), {});

      expect(activity.data.invitedByName).toBe('Anna');
    });

    it('adds nothing when the name is null or the type is not member_join', async () => {
      const auth = factory.auth();
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ userId: auth.user.id }));
      mocks.sharedSpace.getActivities.mockResolvedValue([
        inviterActivityRow(SharedSpaceActivityType.MemberJoin, null),
        inviterActivityRow(SharedSpaceActivityType.MemberRoleChange, 'Anna'),
      ] as any);

      const result = await sut.getActivities(auth, newUuid(), {});

      expect(result[0].data).not.toHaveProperty('invitedByName');
      expect(result[1].data).not.toHaveProperty('invitedByName');
    });

    it('copies memberName into data for member_remove and member_role_change only', async () => {
      const auth = factory.auth();
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ userId: auth.user.id }));
      mocks.sharedSpace.getActivities.mockResolvedValue([
        { ...inviterActivityRow(SharedSpaceActivityType.MemberRemove, null), memberName: 'Anna' },
        { ...inviterActivityRow(SharedSpaceActivityType.MemberRoleChange, null), memberName: 'Anna' },
        { ...inviterActivityRow(SharedSpaceActivityType.MemberRemove, null), memberName: null },
        { ...inviterActivityRow(SharedSpaceActivityType.MemberLeave, null), memberName: 'Anna' },
      ] as any);

      const result = await sut.getActivities(auth, newUuid(), {});

      expect(result.map(({ data }) => data.memberName)).toEqual(['Anna', 'Anna', undefined, undefined]);
    });
  });

  describe('getActivities redaction', () => {
    it('strips cross-space and personal identity ids from PersonMerge activity data', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ spaceId, userId: auth.user.id }));
      mocks.sharedSpace.getActivities.mockResolvedValue([
        {
          id: newUuid(),
          type: SharedSpaceActivityType.PersonMerge,
          data: {
            personName: 'Alex',
            count: 2,
            activityRole: 'origin',
            affectedSpaceIds: [newUuid(), newUuid()],
            originatingSpaceId: newUuid(),
            targetProfileId: newUuid(),
            sourceProfileIds: [newUuid()],
            targetIdentityId: newUuid(),
            sourceIdentityIds: [newUuid()],
          },
          createdAt: new Date(),
          userId: auth.user.id,
          name: 'Owner',
          email: 'owner@example.com',
          profileImagePath: '',
          avatarColor: null,
        },
      ] as any);

      const [activity] = await sut.getActivities(auth, spaceId, {});

      expect(activity.data).toEqual({ personName: 'Alex', count: 2, activityRole: 'origin' });
      expect(activity.data).not.toHaveProperty('affectedSpaceIds');
      expect(activity.data).not.toHaveProperty('sourceProfileIds');
      expect(activity.data).not.toHaveProperty('targetIdentityId');
    });

    it('passes non-PersonMerge activity data through unchanged', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const albumId = newUuid();
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ spaceId, userId: auth.user.id }));
      mocks.sharedSpace.getAlbumNamesByIds.mockResolvedValue([{ id: albumId, albumName: 'Trip' }]);
      mocks.sharedSpace.getActivities.mockResolvedValue([
        {
          id: newUuid(),
          type: SharedSpaceActivityType.AlbumLink,
          data: { albumId, albumName: 'Trip' },
          createdAt: new Date(),
          userId: auth.user.id,
          name: 'Owner',
          email: 'owner@example.com',
          profileImagePath: '',
          avatarColor: null,
        },
      ] as any);

      const [activity] = await sut.getActivities(auth, spaceId, {});

      expect(activity.data).toHaveProperty('albumId');
      expect(activity.data).toHaveProperty('albumName');
    });
  });

  describe('handleSharedSpaceIdentityReconciliation', () => {
    it('should skip a claim whose space person moved to another identity during the run (#1317)', async () => {
      setupStrictReconciliationFixture(mocks);
      // An earlier claim in the same run merged the space person's identity away.
      mocks.sharedSpace.getPersonById.mockResolvedValue({ id: 'space-person-1', identityId: 'other-identity' } as any);

      await expect(
        sut.handleSharedSpaceIdentityReconciliation({ spaceId: 'space-1', userId: 'member-1' }),
      ).resolves.toBe(JobStatus.Success);

      expect(mocks.faceIdentity.mergeIdentities).not.toHaveBeenCalled();
    });

    it('should merge one strict local member match into an accessible space identity', async () => {
      const space = factory.sharedSpace({ id: 'space-1', faceRecognitionEnabled: true });

      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ spaceId: space.id, userId: 'member-1' }));
      mocks.sharedSpace.getSpacePersonsWithEmbeddings.mockResolvedValue([
        {
          id: 'space-person-1',
          name: '',
          type: 'person',
          identityId: 'space-identity',
          isHidden: false,
          faceCount: 1,
          representativeFaceId: 'space-face-1',
          representativeFaceSource: 'auto',
          embedding: '[1,2,3]',
        },
      ]);
      mocks.sharedSpace.getPersonById.mockResolvedValue({ id: 'space-person-1', identityId: 'space-identity' } as any);
      mocks.faceSearch.searchFaces.mockResolvedValue([
        { id: 'local-face-1', personGroupId: 'local-person-1', distance: 0.2 },
      ]);
      mocks.person.getByGroupIdOnly.mockResolvedValue(
        factory.person({ personGroupId: 'local-person-1', ownerId: 'member-1', type: 'person', isHidden: false }),
      );
      mocks.faceIdentity.ensurePersonIdentity.mockResolvedValue({ id: 'local-identity', type: 'person' } as any);
      mocks.faceIdentity.getMergeConflicts.mockResolvedValue({
        personalProfileConflictCount: 0,
        spaceProfileConflictCount: 0,
      });

      await expect(
        sut.handleSharedSpaceIdentityReconciliation({ spaceId: space.id, userId: 'member-1' }),
      ).resolves.toBe(JobStatus.Success);

      // #1317: the claim must only see the member's faces the space can see, never their private library.
      expect(mocks.faceSearch.searchFaces).toHaveBeenCalledWith(
        expect.objectContaining({
          spaceId: space.id,
          spaceAssetOwnerId: 'member-1',
          embedding: '[1,2,3]',
          hasPerson: true,
          numResults: 2,
        }),
      );
      expect(mocks.faceSearch.searchFaces).not.toHaveBeenCalledWith(
        expect.objectContaining({ userIds: expect.anything() }),
      );
      expect(mocks.faceIdentity.mergeIdentities).toHaveBeenCalledWith({
        targetIdentityId: 'space-identity',
        sourceIdentityIds: ['local-identity'],
        source: 'shared-space-evidence',
      });
      expect(mocks.job.queue).toHaveBeenCalledWith({
        name: JobName.SharedSpacePersonMetadataBackfill,
        data: { identityId: 'space-identity' },
      });
    });

    it('should skip member-scoped reconciliation when membership disappeared before the job runs', async () => {
      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: 'space-1', faceRecognitionEnabled: true }));
      mocks.sharedSpace.getMember.mockResolvedValue(null as any);
      mocks.sharedSpace.getSpacePersonsWithEmbeddings.mockResolvedValue([
        {
          id: 'space-person-1',
          type: 'person',
          identityId: 'space-identity',
          isHidden: false,
          embedding: '[1,2,3]',
        },
      ] as any);

      await expect(
        sut.handleSharedSpaceIdentityReconciliation({ spaceId: 'space-1', userId: 'removed-member' }),
      ).resolves.toBe(JobStatus.Success);

      expect(mocks.faceSearch.searchFaces).not.toHaveBeenCalled();
      expect(mocks.faceIdentity.mergeIdentities).not.toHaveBeenCalled();
    });

    it('should skip automatic merge when two local candidates match within threshold', async () => {
      setupStrictReconciliationFixture(mocks);
      mocks.faceSearch.searchFaces.mockResolvedValue([
        { id: 'local-face-1', personGroupId: 'local-person-1', distance: 0.2 },
        { id: 'local-face-2', personGroupId: 'local-person-2', distance: 0.21 },
      ]);
      mocks.person.getByGroupIdOnly
        .mockResolvedValueOnce(factory.person({ personGroupId: 'local-person-1', ownerId: 'member-1', type: 'person' }))
        .mockResolvedValueOnce(
          factory.person({ personGroupId: 'local-person-2', ownerId: 'member-1', type: 'person' }),
        );
      mocks.faceIdentity.ensurePersonIdentity
        .mockResolvedValueOnce({ id: 'local-identity-1', type: 'person' } as any)
        .mockResolvedValueOnce({ id: 'local-identity-2', type: 'person' } as any);

      await sut.handleSharedSpaceIdentityReconciliation({ spaceId: 'space-1', userId: 'member-1' });

      expect(mocks.faceIdentity.mergeIdentities).not.toHaveBeenCalled();
    });

    it('should skip automatic merge for hidden local people', async () => {
      setupStrictReconciliationFixture(mocks, { localPerson: { isHidden: true } });

      await sut.handleSharedSpaceIdentityReconciliation({ spaceId: 'space-1', userId: 'member-1' });

      expect(mocks.faceIdentity.mergeIdentities).not.toHaveBeenCalled();
    });

    it('should skip automatic merge for hidden space people', async () => {
      setupStrictReconciliationFixture(mocks, { spacePerson: { isHidden: true } });

      await sut.handleSharedSpaceIdentityReconciliation({ spaceId: 'space-1', userId: 'member-1' });

      expect(mocks.faceSearch.searchFaces).not.toHaveBeenCalled();
      expect(mocks.faceIdentity.mergeIdentities).not.toHaveBeenCalled();
    });

    it('should skip automatic merge for type mismatches', async () => {
      setupStrictReconciliationFixture(mocks, { localPerson: { type: 'pet' } });

      await sut.handleSharedSpaceIdentityReconciliation({ spaceId: 'space-1', userId: 'member-1' });

      expect(mocks.faceIdentity.mergeIdentities).not.toHaveBeenCalled();
    });

    it('should skip automatic merge when identity conflict preflight reports a same-scope conflict', async () => {
      setupStrictReconciliationFixture(mocks);
      mocks.faceIdentity.getMergeConflicts.mockResolvedValue({
        personalProfileConflictCount: 1,
        spaceProfileConflictCount: 0,
      });

      await sut.handleSharedSpaceIdentityReconciliation({ spaceId: 'space-1', userId: 'member-1' });

      expect(mocks.faceIdentity.mergeIdentities).not.toHaveBeenCalled();
    });

    it('should collapse a same-space conflict into the higher-precedence survivor and proceed with the merge', async () => {
      setupStrictReconciliationFixture(mocks);
      mocks.sharedSpace.reassignPersonFacesSafe.mockResolvedValue(void 0 as any);
      mocks.sharedSpace.migrateAliases.mockResolvedValue(void 0 as any);
      mocks.sharedSpace.deletePerson.mockResolvedValue(void 0 as any);
      mocks.faceIdentity.getMergeConflicts.mockResolvedValue({
        personalProfileConflictCount: 0,
        spaceProfileConflictCount: 1,
      });
      // Two same-space space-persons hold the two sides of the merge. The source-identity row is
      // manually named; the target-identity row is auto-named, so the manual row must survive.
      mocks.faceIdentity.getSpaceMergeConflictPairs.mockResolvedValue([
        {
          spaceId: 'space-1',
          sourceId: 'space-person-dup',
          sourceName: 'Alice',
          sourceNameSource: 'manual',
          sourceFaceCount: 3,
          targetId: 'space-person-1',
          targetName: '',
          targetNameSource: 'auto',
          targetFaceCount: 1,
        },
      ]);

      await sut.handleSharedSpaceIdentityReconciliation({ spaceId: 'space-1', userId: 'member-1' });

      // The auto-named loser is folded into the manual-named survivor before the identity merge.
      expect(mocks.sharedSpace.reassignPersonFacesSafe).toHaveBeenCalledWith('space-person-1', 'space-person-dup');
      expect(mocks.sharedSpace.migrateAliases).toHaveBeenCalledWith('space-person-1', 'space-person-dup');
      expect(mocks.sharedSpace.deletePerson).toHaveBeenCalledWith('space-person-1');
      expect(mocks.sharedSpace.recountPersons).toHaveBeenCalledWith(['space-person-dup']);

      // With the colliding row gone, the merge now proceeds instead of being skipped.
      expect(mocks.faceIdentity.mergeIdentities).toHaveBeenCalledWith({
        targetIdentityId: 'space-identity',
        sourceIdentityIds: ['local-identity'],
        source: 'shared-space-evidence',
      });
    });

    it('should break a nameSource tie by face count, keeping the larger space-person', async () => {
      setupStrictReconciliationFixture(mocks);
      mocks.sharedSpace.reassignPersonFacesSafe.mockResolvedValue(void 0 as any);
      mocks.sharedSpace.migrateAliases.mockResolvedValue(void 0 as any);
      mocks.sharedSpace.deletePerson.mockResolvedValue(void 0 as any);
      mocks.faceIdentity.getMergeConflicts.mockResolvedValue({
        personalProfileConflictCount: 0,
        spaceProfileConflictCount: 1,
      });
      // Both rows are manually named, and alike, so the tie falls to face count: the target row (5 faces)
      // outweighs the source row (2 faces) and survives.
      mocks.faceIdentity.getSpaceMergeConflictPairs.mockResolvedValue([
        {
          spaceId: 'space-1',
          sourceId: 'space-person-dup',
          sourceName: 'Robert',
          sourceNameSource: 'manual',
          sourceFaceCount: 2,
          targetId: 'space-person-1',
          targetName: 'Robert',
          targetNameSource: 'manual',
          targetFaceCount: 5,
        },
      ]);

      await sut.handleSharedSpaceIdentityReconciliation({ spaceId: 'space-1', userId: 'member-1' });

      expect(mocks.sharedSpace.reassignPersonFacesSafe).toHaveBeenCalledWith('space-person-dup', 'space-person-1');
      expect(mocks.sharedSpace.deletePerson).toHaveBeenCalledWith('space-person-dup');
      expect(mocks.sharedSpace.recountPersons).toHaveBeenCalledWith(['space-person-1']);
      expect(mocks.faceIdentity.mergeIdentities).toHaveBeenCalled();
    });

    it('should not fold or join two people that editors named apart', async () => {
      setupStrictReconciliationFixture(mocks);
      mocks.faceIdentity.getMergeConflicts.mockResolvedValue({
        personalProfileConflictCount: 0,
        spaceProfileConflictCount: 1,
      });
      mocks.faceIdentity.getSpaceMergeConflictPairs.mockResolvedValue([
        {
          spaceId: 'space-1',
          sourceId: 'space-person-dup',
          sourceName: 'Bob',
          sourceNameSource: 'manual',
          sourceFaceCount: 2,
          targetId: 'space-person-1',
          targetName: 'Robert',
          targetNameSource: 'manual',
          targetFaceCount: 5,
        },
      ]);

      await sut.handleSharedSpaceIdentityReconciliation({ spaceId: 'space-1', userId: 'member-1' });

      expect(mocks.sharedSpace.reassignPersonFacesSafe).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.deletePerson).not.toHaveBeenCalled();
      expect(mocks.faceIdentity.mergeIdentities).not.toHaveBeenCalled();
    });

    it('should still skip without collapsing when the conflict is a personal-profile conflict', async () => {
      setupStrictReconciliationFixture(mocks);
      mocks.faceIdentity.getMergeConflicts.mockResolvedValue({
        personalProfileConflictCount: 1,
        spaceProfileConflictCount: 0,
      });

      await sut.handleSharedSpaceIdentityReconciliation({ spaceId: 'space-1', userId: 'member-1' });

      expect(mocks.faceIdentity.getSpaceMergeConflictPairs).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.reassignPersonFacesSafe).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.deletePerson).not.toHaveBeenCalled();
      expect(mocks.faceIdentity.mergeIdentities).not.toHaveBeenCalled();
    });

    it('should not collapse or merge when a personal-profile conflict accompanies a space conflict', async () => {
      setupStrictReconciliationFixture(mocks);
      mocks.faceIdentity.getMergeConflicts.mockResolvedValue({
        personalProfileConflictCount: 1,
        spaceProfileConflictCount: 1,
      });

      await sut.handleSharedSpaceIdentityReconciliation({ spaceId: 'space-1', userId: 'member-1' });

      expect(mocks.faceIdentity.getSpaceMergeConflictPairs).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.reassignPersonFacesSafe).not.toHaveBeenCalled();
      expect(mocks.faceIdentity.mergeIdentities).not.toHaveBeenCalled();
    });

    it('should no-op when a repeated reconciliation sees the local profile already on the target identity', async () => {
      setupStrictReconciliationFixture(mocks);
      mocks.faceIdentity.ensurePersonIdentity.mockResolvedValue({ id: 'space-identity', type: 'person' } as any);

      await sut.handleSharedSpaceIdentityReconciliation({ spaceId: 'space-1', userId: 'member-1' });

      expect(mocks.faceIdentity.getMergeConflicts).not.toHaveBeenCalled();
      expect(mocks.faceIdentity.mergeIdentities).not.toHaveBeenCalled();
    });

    it('should skip automatic merge when two space people claim the same local identity in one pass', async () => {
      setupStrictReconciliationFixture(mocks, {
        spacePeople: [
          {
            id: 'space-person-1',
            name: '',
            type: 'person',
            identityId: 'space-identity-1',
            isHidden: false,
            faceCount: 1,
            representativeFaceId: 'space-face-1',
            representativeFaceSource: 'auto',
            embedding: '[1,2,3]',
          },
          {
            id: 'space-person-2',
            name: '',
            type: 'person',
            identityId: 'space-identity-2',
            isHidden: false,
            faceCount: 1,
            representativeFaceId: 'space-face-2',
            representativeFaceSource: 'auto',
            embedding: '[1,2,4]',
          },
        ],
      });
      mocks.faceSearch.searchFaces.mockResolvedValue([
        { id: 'local-face-1', personGroupId: 'local-person-1', distance: 0.2 },
      ]);
      mocks.faceIdentity.ensurePersonIdentity.mockResolvedValue({ id: 'local-identity', type: 'person' } as any);

      await sut.handleSharedSpaceIdentityReconciliation({ spaceId: 'space-1', userId: 'member-1' });

      expect(mocks.faceIdentity.getMergeConflicts).not.toHaveBeenCalled();
      expect(mocks.faceIdentity.mergeIdentities).not.toHaveBeenCalled();
    });
  });

  function mockOneAffectedSpacePerson() {
    mocks.sharedSpace.isAssetInSpace.mockResolvedValue(true);
    mocks.sharedSpace.getAssetFacesForMatching.mockResolvedValue([
      {
        id: 'face-1',
        assetId: 'asset-1',
        personId: 'owner-person-1',
        identityId: 'identity-1',
        type: 'person',
        embedding: '[1,2,3]',
      },
    ] as any);
    mocks.sharedSpace.isPersonFaceAssigned.mockResolvedValue(false);
    mocks.sharedSpace.getSpacePersonByIdentity.mockResolvedValue({
      id: 'space-person-1',
      identityId: 'identity-1',
    } as any);
    mocks.sharedSpace.getSpaceAssetAdder.mockResolvedValue({ addedById: 'member-1' });
    mocks.sharedSpace.addPersonFaces.mockResolvedValue([]);
    mocks.sharedSpace.getPetFacesForAsset.mockResolvedValue([]);
  }

  describe('handleSharedSpaceFaceMatch', () => {
    it('should skip when space not found', async () => {
      mocks.sharedSpace.getById.mockResolvedValue(void 0);

      const result = await sut.handleSharedSpaceFaceMatch({ spaceId: 'space-1', assetId: 'asset-1' });

      expect(result).toBe(JobStatus.Skipped);
    });

    it('should skip when face recognition is disabled on the space', async () => {
      const space = factory.sharedSpace({ faceRecognitionEnabled: false });
      mocks.sharedSpace.getById.mockResolvedValue(space);

      const result = await sut.handleSharedSpaceFaceMatch({ spaceId: space.id, assetId: 'asset-1' });

      expect(result).toBe(JobStatus.Skipped);
    });

    it('skips safely when a targeted asset is no longer in the space before execution', async () => {
      const spaceId = newUuid();
      const assetId = newUuid();
      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true }));
      mocks.sharedSpace.isAssetInSpace.mockResolvedValue(false);

      const result = await sut.handleSharedSpaceFaceMatch({ spaceId, assetId, source: 'identity-backfill' });

      expect(result).toBe(JobStatus.Success);
      expect(mocks.sharedSpace.getAssetFacesForMatching).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.getPetFacesForAsset).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.removePersonFaceAssignmentsForSpaceFace).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.createPerson).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.updatePerson).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.addPersonFaces).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.recountPersons).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.deleteOrphanedPersonsByIds).not.toHaveBeenCalled();
      expect(mocks.job.queue).toHaveBeenCalledWith({ name: JobName.SharedSpacePersonDedup, data: { spaceId } });
    });

    it('skips safely when face recognition is disabled before targeted execution', async () => {
      const space = factory.sharedSpace({ faceRecognitionEnabled: false });
      mocks.sharedSpace.getById.mockResolvedValue(space);

      const result = await sut.handleSharedSpaceFaceMatch({
        spaceId: space.id,
        assetId: 'asset-1',
        source: 'identity-backfill',
      });

      expect(result).toBe(JobStatus.Skipped);
      expect(mocks.sharedSpace.isAssetInSpace).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.getAssetFacesForMatching).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.getPetFacesForAsset).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.removePersonFaceAssignmentsForSpaceFace).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.createPerson).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.updatePerson).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.addPersonFaces).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.recountPersons).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.deleteOrphanedPersonsByIds).not.toHaveBeenCalled();
    });

    it('should skip faces that are already assigned in the space', async () => {
      const spaceId = newUuid();
      const assetId = newUuid();
      const faceId = newUuid();
      const space = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true });
      const embedding = '[1,2,3]';

      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getAssetFacesForMatching.mockResolvedValue([
        { id: faceId, assetId, personId: null, embedding },
      ]);
      mocks.sharedSpace.isPersonFaceAssigned.mockResolvedValue(true);
      mocks.sharedSpace.getPetFacesForAsset.mockResolvedValue([]);

      const result = await sut.handleSharedSpaceFaceMatch({ spaceId, assetId });

      expect(result).toBe(JobStatus.Success);
      expect(mocks.sharedSpace.findClosestSpacePerson).not.toHaveBeenCalled();
    });

    it('should wait when a source face person has no identity yet', async () => {
      const spaceId = newUuid();
      const assetId = newUuid();
      const faceId = newUuid();
      const personalPersonId = newUuid();
      const space = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true });
      const embedding = '[1,2,3]';

      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.isAssetInSpace.mockResolvedValue(true);
      mocks.sharedSpace.getAssetFacesForMatching.mockResolvedValue([
        { id: faceId, assetId, personId: personalPersonId, identityId: null, type: 'person', embedding },
      ]);
      mocks.sharedSpace.isPersonFaceAssigned.mockResolvedValue(false);
      mocks.sharedSpace.getPetFacesForAsset.mockResolvedValue([]);

      const result = await sut.handleSharedSpaceFaceMatch({ spaceId, assetId });

      expect(result).toBe(JobStatus.Success);
      expect(mocks.sharedSpace.getSpacePersonByIdentity).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.createPerson).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.addPersonFaces).not.toHaveBeenCalled();
    });

    it('should attach a face to an existing space person by identity', async () => {
      const spaceId = newUuid();
      const assetId = newUuid();
      const faceId = newUuid();
      const personalPersonId = newUuid();
      const identityId = newUuid();
      const spacePersonId = newUuid();
      const space = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true });
      const embedding = '[1,2,3]';

      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.isAssetInSpace.mockResolvedValue(true);
      mocks.sharedSpace.getAssetFacesForMatching.mockResolvedValue([
        { id: faceId, assetId, personId: personalPersonId, identityId, type: 'person', embedding },
      ]);
      mocks.sharedSpace.isPersonFaceAssigned.mockResolvedValue(false);
      mocks.sharedSpace.getSpacePersonByIdentity.mockResolvedValue(
        factory.sharedSpacePerson({ id: spacePersonId, spaceId, identityId }),
      );
      mocks.sharedSpace.addPersonFaces.mockResolvedValue([]);
      mocks.sharedSpace.getPetFacesForAsset.mockResolvedValue([]);

      const result = await sut.handleSharedSpaceFaceMatch({ spaceId, assetId });

      expect(result).toBe(JobStatus.Success);
      expect(mocks.sharedSpace.getSpacePersonByIdentity).toHaveBeenCalledWith(spaceId, identityId);
      expect(mocks.sharedSpace.findClosestSpacePerson).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.createPerson).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.addPersonFaces).toHaveBeenCalledWith(
        [{ personId: spacePersonId, assetFaceId: faceId }],
        { skipRecount: true },
      );
    });

    it('should create a space person with the source identity when no match exists', async () => {
      const spaceId = newUuid();
      const assetId = newUuid();
      const faceId = newUuid();
      const personalPersonId = newUuid();
      const identityId = newUuid();
      const spacePersonId = newUuid();
      const space = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true });
      const embedding = '[1,2,3]';

      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.isAssetInSpace.mockResolvedValue(true);
      mocks.sharedSpace.getAssetFacesForMatching.mockResolvedValue([
        { id: faceId, assetId, personId: personalPersonId, identityId, type: 'person', embedding },
      ]);
      mocks.sharedSpace.isPersonFaceAssigned.mockResolvedValue(false);
      mocks.sharedSpace.getSpacePersonByIdentity.mockResolvedValue(void 0 as any);
      mocks.sharedSpace.findClosestSpacePerson.mockResolvedValue([]);
      mocks.sharedSpace.createOrGetPersonForIdentity.mockResolvedValue(
        factory.sharedSpacePerson({ id: spacePersonId, spaceId, identityId }),
      );
      mocks.sharedSpace.addPersonFaces.mockResolvedValue([]);
      mocks.sharedSpace.getPetFacesForAsset.mockResolvedValue([]);

      const result = await sut.handleSharedSpaceFaceMatch({ spaceId, assetId });

      expect(result).toBe(JobStatus.Success);
      expect(mocks.sharedSpace.createOrGetPersonForIdentity).toHaveBeenCalledWith({
        spaceId,
        identityId,
        name: '',
        representativeFaceId: faceId,
        type: 'person',
      });
      expect(mocks.sharedSpace.addPersonFaces).toHaveBeenCalledWith(
        [{ personId: spacePersonId, assetFaceId: faceId }],
        { skipRecount: true },
      );
    });

    it('should create a distinct identity-backed space person even when a nearby different identity exists', async () => {
      const spaceId = newUuid();
      const assetId = newUuid();
      const faceId = newUuid();
      const personalPersonId = newUuid();
      const sourceIdentityId = newUuid();
      const nearbyIdentityId = newUuid();
      const nearbySpacePersonId = newUuid();
      const createdSpacePersonId = newUuid();
      const space = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true });
      const embedding = '[1,2,3]';

      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.isAssetInSpace.mockResolvedValue(true);
      mocks.sharedSpace.getAssetFacesForMatching.mockResolvedValue([
        { id: faceId, assetId, personId: personalPersonId, identityId: sourceIdentityId, type: 'person', embedding },
      ]);
      mocks.sharedSpace.isPersonFaceAssigned.mockResolvedValue(false);
      mocks.sharedSpace.getSpacePersonByIdentity.mockResolvedValue(void 0 as any);
      mocks.sharedSpace.findClosestSpacePerson.mockResolvedValue([
        { personId: nearbySpacePersonId, name: '', distance: 0.1, identityId: nearbyIdentityId, type: 'person' },
      ]);
      mocks.sharedSpace.createOrGetPersonForIdentity.mockResolvedValue(
        factory.sharedSpacePerson({ id: createdSpacePersonId, spaceId, identityId: sourceIdentityId }),
      );
      mocks.sharedSpace.addPersonFaces.mockResolvedValue([]);
      mocks.sharedSpace.getPetFacesForAsset.mockResolvedValue([]);

      const result = await sut.handleSharedSpaceFaceMatch({ spaceId, assetId });

      expect(result).toBe(JobStatus.Success);
      expect(mocks.sharedSpace.createOrGetPersonForIdentity).toHaveBeenCalledWith({
        spaceId,
        identityId: sourceIdentityId,
        name: '',
        representativeFaceId: faceId,
        type: 'person',
      });
      expect(mocks.sharedSpace.addPersonFaces).toHaveBeenCalledWith(
        [{ personId: createdSpacePersonId, assetFaceId: faceId }],
        { skipRecount: true },
      );
      expect(mocks.faceIdentity.mergeIdentities).not.toHaveBeenCalled();
    });

    it('should use the source personal thumbnail face when creating a new identified space person', async () => {
      const spaceId = newUuid();
      const assetId = newUuid();
      const faceId = newUuid();
      const personalRepresentativeFaceId = newUuid();
      const personalPersonId = newUuid();
      const identityId = newUuid();
      const spacePersonId = newUuid();
      const space = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true });
      const embedding = '[1,2,3]';

      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.isAssetInSpace.mockResolvedValue(true);
      mocks.sharedSpace.getAssetFacesForMatching.mockResolvedValue([
        { id: faceId, assetId, personId: personalPersonId, identityId, type: 'person', embedding },
      ]);
      mocks.sharedSpace.isPersonFaceAssigned.mockResolvedValue(false);
      mocks.sharedSpace.getSpacePersonByIdentity.mockResolvedValue(void 0 as any);
      mocks.sharedSpace.findClosestSpacePerson.mockResolvedValue([]);
      mocks.person.getByGroupIdOnly.mockResolvedValue(
        factory.person({
          personGroupId: personalPersonId,
          faceAssetId: personalRepresentativeFaceId,
          thumbnailPath: '/personal-thumbnail.jpg',
        }),
      );
      mocks.sharedSpace.isFaceInSpace.mockResolvedValue(true);
      mocks.sharedSpace.createOrGetPersonForIdentity.mockResolvedValue(
        factory.sharedSpacePerson({
          id: spacePersonId,
          spaceId,
          identityId,
          representativeFaceId: personalRepresentativeFaceId,
        }),
      );
      mocks.sharedSpace.addPersonFaces.mockResolvedValue([]);
      mocks.sharedSpace.getPetFacesForAsset.mockResolvedValue([]);

      const result = await sut.handleSharedSpaceFaceMatch({ spaceId, assetId });

      expect(result).toBe(JobStatus.Success);
      expect(mocks.person.getByGroupIdOnly).toHaveBeenCalledWith(personalPersonId);
      expect(mocks.sharedSpace.isFaceInSpace).toHaveBeenCalledWith(spaceId, personalRepresentativeFaceId);
      expect(mocks.sharedSpace.createOrGetPersonForIdentity).toHaveBeenCalledWith({
        spaceId,
        identityId,
        name: '',
        representativeFaceId: personalRepresentativeFaceId,
        type: 'person',
      });
      expect(mocks.sharedSpace.addPersonFaces).toHaveBeenCalledWith(
        [{ personId: spacePersonId, assetFaceId: faceId }],
        { skipRecount: true },
      );
    });

    it('should leave metadata unchanged when same-priority candidates conflict', async () => {
      const spaceId = newUuid();
      const assetId = newUuid();
      const faceId = newUuid();
      const identityId = newUuid();
      const spacePersonId = newUuid();
      const userA = newUuid();
      const userB = newUuid();
      const space = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true });
      const spacePerson = factory.sharedSpacePerson({ id: spacePersonId, spaceId, identityId, nameSource: 'none' });

      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getAssetFacesForMatching.mockResolvedValue([
        { id: faceId, assetId, personId: newUuid(), identityId, type: 'person', embedding: '[1,2,3]' },
      ]);
      mocks.sharedSpace.isPersonFaceAssigned.mockResolvedValue(false);
      mocks.sharedSpace.getSpacePersonByIdentity.mockResolvedValue(spacePerson);
      mocks.sharedSpace.addPersonFaces.mockResolvedValue([]);
      mocks.sharedSpace.getPersonById.mockResolvedValue(spacePerson);
      mocks.sharedSpace.updatePerson.mockResolvedValue(spacePerson);
      mocks.sharedSpace.getMetadataInheritanceCandidates.mockResolvedValue([
        {
          personId: newUuid(),
          userId: userA,
          role: SharedSpaceRole.Viewer,
          name: 'Alice A',
          birthDate: null,
          type: 'person',
          species: null,
          updatedAt: newDate(),
          supportingFaceCount: 1,
          isAssetAdder: false,
        },
        {
          personId: newUuid(),
          userId: userB,
          role: SharedSpaceRole.Viewer,
          name: 'Alice B',
          birthDate: null,
          type: 'person',
          species: null,
          updatedAt: newDate(),
          supportingFaceCount: 1,
          isAssetAdder: false,
        },
      ]);
      mocks.sharedSpace.getPetFacesForAsset.mockResolvedValue([]);

      await sut.handleSharedSpaceFaceMatch({ spaceId, assetId });

      expect(mocks.sharedSpace.updatePerson).not.toHaveBeenCalledWith(
        spacePersonId,
        expect.objectContaining({ name: expect.any(String) }),
      );
    });

    it('should prefer metadata from the member who added the matched asset at the same priority', async () => {
      const spaceId = newUuid();
      const assetId = newUuid();
      const faceId = newUuid();
      const identityId = newUuid();
      const spacePersonId = newUuid();
      const assetAdderId = newUuid();
      const space = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true });
      const spacePerson = factory.sharedSpacePerson({ id: spacePersonId, spaceId, identityId, nameSource: 'none' });

      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getSpaceAssetAdder.mockResolvedValue({ addedById: assetAdderId });
      mocks.sharedSpace.getAssetFacesForMatching.mockResolvedValue([
        { id: faceId, assetId, personId: newUuid(), identityId, type: 'person', embedding: '[1,2,3]' },
      ]);
      mocks.sharedSpace.isPersonFaceAssigned.mockResolvedValue(false);
      mocks.sharedSpace.getSpacePersonByIdentity.mockResolvedValue(spacePerson);
      mocks.sharedSpace.addPersonFaces.mockResolvedValue([]);
      mocks.sharedSpace.getPersonById.mockResolvedValue(spacePerson);
      mocks.sharedSpace.updatePerson.mockResolvedValue(spacePerson);
      mocks.sharedSpace.getMetadataInheritanceCandidates.mockResolvedValue([
        {
          personId: newUuid(),
          userId: newUuid(),
          role: SharedSpaceRole.Viewer,
          name: 'Other Alice',
          birthDate: null,
          type: 'person',
          species: null,
          updatedAt: newDate(),
          supportingFaceCount: 1,
          isAssetAdder: false,
        },
        {
          personId: newUuid(),
          userId: assetAdderId,
          role: SharedSpaceRole.Viewer,
          name: 'Added Alice',
          birthDate: null,
          type: 'person',
          species: null,
          updatedAt: newDate(),
          supportingFaceCount: 1,
          isAssetAdder: true,
        },
      ]);
      mocks.sharedSpace.getPetFacesForAsset.mockResolvedValue([]);

      await sut.handleSharedSpaceFaceMatch({ spaceId, assetId });

      expect(mocks.sharedSpace.updatePerson).toHaveBeenCalledWith(
        spacePersonId,
        expect.objectContaining({ name: 'Added Alice' }),
      );
    });

    it('should refresh inherited metadata for an exact identity-backfill assignment', async () => {
      const spaceId = newUuid();
      const assetId = newUuid();
      const faceId = newUuid();
      const identityId = newUuid();
      const spacePersonId = newUuid();
      const sourcePersonId = newUuid();
      const space = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true });
      const spacePerson = factory.sharedSpacePerson({ id: spacePersonId, spaceId, identityId, nameSource: 'none' });

      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getAssetFacesForMatching.mockResolvedValue([
        { id: faceId, assetId, personId: newUuid(), identityId, type: 'person', embedding: '[1,2,3]' },
      ]);
      mocks.sharedSpace.getPersonFaceAssignmentsForSpace.mockResolvedValue([
        { personId: spacePersonId, identityId, type: 'person' },
      ]);
      mocks.sharedSpace.getSpacePersonByIdentity.mockResolvedValue(spacePerson);
      mocks.sharedSpace.getPersonById.mockResolvedValue(spacePerson);
      mocks.sharedSpace.updatePerson.mockResolvedValue(spacePerson);
      mocks.sharedSpace.getMetadataInheritanceCandidates.mockResolvedValue([
        {
          personId: sourcePersonId,
          sourceProfileType: 'user-person',
          sourceProfileId: sourcePersonId,
          userId: newUuid(),
          role: SharedSpaceRole.Owner,
          name: 'Inherited Alice',
          birthDate: null,
          type: 'person',
          species: null,
          updatedAt: newDate(),
          supportingFaceCount: 1,
          isAssetAdder: false,
        },
      ]);
      mocks.sharedSpace.getPetFacesForAsset.mockResolvedValue([]);

      const result = await sut.handleSharedSpaceFaceMatch({ spaceId, assetId, source: 'identity-backfill' });

      expect(result).toBe(JobStatus.Success);
      expect(mocks.sharedSpace.addPersonFaces).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.updatePerson).toHaveBeenCalledWith(
        spacePersonId,
        expect.objectContaining({
          name: 'Inherited Alice',
          nameSource: 'inherited',
          nameSourceProfileId: sourcePersonId,
        }),
      );
    });

    it('should refresh inherited metadata for an exact identity-backfill pet assignment', async () => {
      const spaceId = newUuid();
      const assetId = newUuid();
      const faceId = newUuid();
      const identityId = newUuid();
      const spacePersonId = newUuid();
      const sourcePersonId = newUuid();
      const space = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true });
      const spacePerson = factory.sharedSpacePerson({
        id: spacePersonId,
        spaceId,
        identityId,
        type: 'pet',
        nameSource: 'none',
      });

      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getAssetFacesForMatching.mockResolvedValue([]);
      mocks.sharedSpace.getPetFacesForAsset.mockResolvedValue([
        { id: faceId, assetId, personId: newUuid(), identityId, type: 'pet' },
      ]);
      mocks.sharedSpace.getPersonFaceAssignmentsForSpace.mockResolvedValue([
        { personId: spacePersonId, identityId, type: 'pet' },
      ]);
      mocks.sharedSpace.getSpacePersonByIdentity.mockResolvedValue(spacePerson);
      mocks.sharedSpace.getPersonById.mockResolvedValue(spacePerson);
      mocks.sharedSpace.updatePerson.mockResolvedValue(spacePerson);
      mocks.sharedSpace.getMetadataInheritanceCandidates.mockResolvedValue([
        {
          personId: sourcePersonId,
          sourceProfileType: 'user-person',
          sourceProfileId: sourcePersonId,
          userId: newUuid(),
          role: SharedSpaceRole.Owner,
          name: 'Inherited Rover',
          birthDate: null,
          type: 'pet',
          species: 'dog',
          updatedAt: newDate(),
          supportingFaceCount: 1,
          isAssetAdder: false,
        },
      ]);

      const result = await sut.handleSharedSpaceFaceMatch({ spaceId, assetId, source: 'identity-backfill' });

      expect(result).toBe(JobStatus.Success);
      expect(mocks.sharedSpace.addPersonFaces).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.updatePerson).toHaveBeenCalledWith(
        spacePersonId,
        expect.objectContaining({
          name: 'Inherited Rover',
          nameSource: 'inherited',
          nameSourceProfileId: sourcePersonId,
        }),
      );
    });

    it('should skip matching when the asset is not in the target space', async () => {
      const spaceId = newUuid();
      const assetId = newUuid();
      const space = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true });

      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.isAssetInSpace.mockResolvedValue(false);

      const result = await sut.handleSharedSpaceFaceMatch({ spaceId, assetId });

      expect(result).toBe(JobStatus.Success);
      expect(mocks.sharedSpace.getAssetFacesForMatching).not.toHaveBeenCalled();
    });

    it('should attach via Layer 1 when a space-person already exists for the personId', async () => {
      const spaceId = newUuid();
      const assetId = newUuid();
      const faceId = newUuid();
      const personalPersonId = newUuid();
      const existingSpacePersonId = newUuid();
      const space = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true });
      const embedding = '[1,2,3]';

      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getAssetFacesForMatching.mockResolvedValue([
        { id: faceId, assetId, personId: personalPersonId, embedding },
      ]);
      mocks.sharedSpace.isPersonFaceAssigned.mockResolvedValue(false);
      mocks.sharedSpace.findSpacePersonByLinkedPersonId.mockResolvedValue(
        factory.sharedSpacePerson({ id: existingSpacePersonId, spaceId }),
      );
      mocks.sharedSpace.addPersonFaces.mockResolvedValue([]);
      mocks.sharedSpace.getPetFacesForAsset.mockResolvedValue([]);

      const result = await sut.handleSharedSpaceFaceMatch({ spaceId, assetId });

      expect(result).toBe(JobStatus.Success);
      // Layer 1 hit → no embedding search, no person creation
      expect(mocks.sharedSpace.findClosestSpacePerson).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.createPerson).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.addPersonFaces).toHaveBeenCalledWith(
        [{ personId: existingSpacePersonId, assetFaceId: faceId }],
        { skipRecount: true },
      );
    });

    it('repairs identity-backed face assigned to stale selected-space person', async () => {
      const spaceId = newUuid();
      const assetId = newUuid();
      const faceId = newUuid();
      const personalPersonId = newUuid();
      const identityId = newUuid();
      const staleSpacePersonId = newUuid();
      const correctSpacePersonId = newUuid();
      const space = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true });
      const correctSpacePerson = factory.sharedSpacePerson({
        id: correctSpacePersonId,
        spaceId,
        identityId,
        type: 'person',
      });

      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getAssetFacesForMatching.mockResolvedValue([
        { id: faceId, assetId, personId: personalPersonId, identityId, type: 'person', embedding: '[1,2,3]' },
      ]);
      mocks.sharedSpace.getPersonFaceAssignmentsForSpace.mockResolvedValue([
        { personId: staleSpacePersonId, identityId: null, type: 'person' },
      ]);
      mocks.sharedSpace.getSpacePersonByIdentity.mockResolvedValue(correctSpacePerson);
      mocks.sharedSpace.removePersonFaceAssignmentsForSpaceFace.mockResolvedValue([staleSpacePersonId]);
      mocks.sharedSpace.addPersonFaces.mockResolvedValue([]);
      mocks.sharedSpace.getPetFacesForAsset.mockResolvedValue([]);

      const result = await sut.handleSharedSpaceFaceMatch({ spaceId, assetId });

      expect(result).toBe(JobStatus.Success);
      expect(mocks.sharedSpace.removePersonFaceAssignmentsForSpaceFace).toHaveBeenCalledWith(spaceId, faceId);
      expect(mocks.sharedSpace.addPersonFaces).toHaveBeenCalledWith(
        [{ personId: correctSpacePersonId, assetFaceId: faceId }],
        { skipRecount: true },
      );
      expect(mocks.sharedSpace.recountPersons).toHaveBeenCalledWith(
        expect.arrayContaining([staleSpacePersonId, correctSpacePersonId]),
      );
      expect(mocks.sharedSpace.deleteOrphanedPersonsByIds).toHaveBeenCalledWith(spaceId, [staleSpacePersonId]);
      expect(mocks.job.queue).toHaveBeenCalledWith({
        name: JobName.SharedSpaceIdentityReconciliation,
        data: { spaceId, spacePersonId: correctSpacePersonId },
      });
    });

    it('leaves already correct identity-backed selected-space assignment unchanged', async () => {
      const spaceId = newUuid();
      const assetId = newUuid();
      const faceId = newUuid();
      const personalPersonId = newUuid();
      const identityId = newUuid();
      const correctSpacePersonId = newUuid();
      const space = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true });

      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getAssetFacesForMatching.mockResolvedValue([
        { id: faceId, assetId, personId: personalPersonId, identityId, type: 'person', embedding: '[1,2,3]' },
      ]);
      mocks.sharedSpace.getPersonFaceAssignmentsForSpace.mockResolvedValue([
        { personId: correctSpacePersonId, identityId, type: 'person' },
      ]);
      mocks.sharedSpace.getSpacePersonByIdentity.mockResolvedValue(
        factory.sharedSpacePerson({ id: correctSpacePersonId, spaceId, identityId, type: 'person' }),
      );
      mocks.sharedSpace.getPetFacesForAsset.mockResolvedValue([]);

      const result = await sut.handleSharedSpaceFaceMatch({ spaceId, assetId });

      expect(result).toBe(JobStatus.Success);
      expect(mocks.sharedSpace.removePersonFaceAssignmentsForSpaceFace).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.addPersonFaces).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.recountPersons).not.toHaveBeenCalled();
    });

    it('attaches missing selected-space identity-backed link to the space person', async () => {
      const spaceId = newUuid();
      const assetId = newUuid();
      const faceId = newUuid();
      const personalPersonId = newUuid();
      const identityId = newUuid();
      const correctSpacePersonId = newUuid();
      const space = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true });

      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getAssetFacesForMatching.mockResolvedValue([
        { id: faceId, assetId, personId: personalPersonId, identityId, type: 'person', embedding: '[1,2,3]' },
      ]);
      mocks.sharedSpace.getPersonFaceAssignmentsForSpace.mockResolvedValue([]);
      mocks.sharedSpace.getSpacePersonByIdentity.mockResolvedValue(
        factory.sharedSpacePerson({ id: correctSpacePersonId, spaceId, identityId, type: 'person' }),
      );
      mocks.sharedSpace.addPersonFaces.mockResolvedValue([]);
      mocks.sharedSpace.getPetFacesForAsset.mockResolvedValue([]);

      const result = await sut.handleSharedSpaceFaceMatch({ spaceId, assetId });

      expect(result).toBe(JobStatus.Success);
      expect(mocks.sharedSpace.removePersonFaceAssignmentsForSpaceFace).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.addPersonFaces).toHaveBeenCalledWith(
        [{ personId: correctSpacePersonId, assetFaceId: faceId }],
        { skipRecount: true },
      );
      expect(mocks.sharedSpace.recountPersons).toHaveBeenCalledWith([correctSpacePersonId]);
    });

    it('replaces wrong identity selected-space assignment and deletes stale orphan', async () => {
      const spaceId = newUuid();
      const assetId = newUuid();
      const faceId = newUuid();
      const personalPersonId = newUuid();
      const identityId = newUuid();
      const staleSpacePersonId = newUuid();
      const correctSpacePersonId = newUuid();
      const space = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true });

      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getAssetFacesForMatching.mockResolvedValue([
        { id: faceId, assetId, personId: personalPersonId, identityId, type: 'person', embedding: '[1,2,3]' },
      ]);
      mocks.sharedSpace.getPersonFaceAssignmentsForSpace.mockResolvedValue([
        { personId: staleSpacePersonId, identityId: newUuid(), type: 'person' },
      ]);
      mocks.sharedSpace.getSpacePersonByIdentity.mockResolvedValue(
        factory.sharedSpacePerson({ id: correctSpacePersonId, spaceId, identityId, type: 'person' }),
      );
      mocks.sharedSpace.removePersonFaceAssignmentsForSpaceFace.mockResolvedValue([staleSpacePersonId]);
      mocks.sharedSpace.addPersonFaces.mockResolvedValue([]);
      mocks.sharedSpace.getPetFacesForAsset.mockResolvedValue([]);

      const result = await sut.handleSharedSpaceFaceMatch({ spaceId, assetId });

      expect(result).toBe(JobStatus.Success);
      expect(mocks.sharedSpace.removePersonFaceAssignmentsForSpaceFace).toHaveBeenCalledWith(spaceId, faceId);
      expect(mocks.sharedSpace.addPersonFaces).toHaveBeenCalledWith(
        [{ personId: correctSpacePersonId, assetFaceId: faceId }],
        { skipRecount: true },
      );
      expect(mocks.sharedSpace.recountPersons).toHaveBeenCalledWith(
        expect.arrayContaining([staleSpacePersonId, correctSpacePersonId]),
      );
      expect(mocks.sharedSpace.deleteOrphanedPersonsByIds).toHaveBeenCalledWith(spaceId, [staleSpacePersonId]);
    });

    it('removes type-incompatible identity assignment without attaching to the wrong type', async () => {
      const spaceId = newUuid();
      const assetId = newUuid();
      const faceId = newUuid();
      const personalPersonId = newUuid();
      const identityId = newUuid();
      const petSpacePersonId = newUuid();
      const space = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true });

      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getAssetFacesForMatching.mockResolvedValue([
        { id: faceId, assetId, personId: personalPersonId, identityId, type: 'person', embedding: '[1,2,3]' },
      ]);
      mocks.sharedSpace.getPersonFaceAssignmentsForSpace.mockResolvedValue([
        { personId: petSpacePersonId, identityId, type: 'pet' },
      ]);
      mocks.sharedSpace.getSpacePersonByIdentity.mockResolvedValue(
        factory.sharedSpacePerson({ id: petSpacePersonId, spaceId, identityId, type: 'pet' }),
      );
      mocks.sharedSpace.removePersonFaceAssignmentsForSpaceFace.mockResolvedValue([petSpacePersonId]);
      mocks.sharedSpace.getPetFacesForAsset.mockResolvedValue([]);

      const result = await sut.handleSharedSpaceFaceMatch({ spaceId, assetId });

      expect(result).toBe(JobStatus.Success);
      expect(mocks.sharedSpace.removePersonFaceAssignmentsForSpaceFace).toHaveBeenCalledWith(spaceId, faceId);
      expect(mocks.sharedSpace.addPersonFaces).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.createPerson).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.recountPersons).toHaveBeenCalledWith([petSpacePersonId]);
      expect(mocks.sharedSpace.deleteOrphanedPersonsByIds).toHaveBeenCalledWith(spaceId, [petSpacePersonId]);
    });

    it('does not attach an identity-backed pet face to an existing human space person for the same identity', async () => {
      const spaceId = newUuid();
      const assetId = newUuid();
      const petFaceId = newUuid();
      const petPersonId = newUuid();
      const identityId = newUuid();
      const humanSpacePersonId = newUuid();
      const space = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true });

      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getAssetFacesForMatching.mockResolvedValue([]);
      mocks.sharedSpace.getPetFacesForAsset.mockResolvedValue([
        { id: petFaceId, assetId, personId: petPersonId, identityId, type: 'pet' },
      ]);
      mocks.sharedSpace.getPersonFaceAssignmentsForSpace.mockResolvedValue([]);
      mocks.sharedSpace.getSpacePersonByIdentity.mockResolvedValue(
        factory.sharedSpacePerson({ id: humanSpacePersonId, spaceId, identityId, type: 'person' }),
      );

      const result = await sut.handleSharedSpaceFaceMatch({ spaceId, assetId });

      expect(result).toBe(JobStatus.Success);
      expect(mocks.sharedSpace.addPersonFaces).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.createPerson).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.recountPersons).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.deleteOrphanedPersonsByIds).not.toHaveBeenCalled();
    });

    it('removes a stale human selected-space assignment for an identity-backed pet face without cross-type reassignment', async () => {
      const spaceId = newUuid();
      const assetId = newUuid();
      const petFaceId = newUuid();
      const petPersonId = newUuid();
      const identityId = newUuid();
      const humanSpacePersonId = newUuid();
      const space = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true });

      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getAssetFacesForMatching.mockResolvedValue([]);
      mocks.sharedSpace.getPetFacesForAsset.mockResolvedValue([
        { id: petFaceId, assetId, personId: petPersonId, identityId, type: 'pet' },
      ]);
      mocks.sharedSpace.getPersonFaceAssignmentsForSpace.mockResolvedValue([
        { personId: humanSpacePersonId, identityId, type: 'person' },
      ]);
      mocks.sharedSpace.getSpacePersonByIdentity.mockResolvedValue(
        factory.sharedSpacePerson({ id: humanSpacePersonId, spaceId, identityId, type: 'person' }),
      );
      mocks.sharedSpace.removePersonFaceAssignmentsForSpaceFace.mockResolvedValue([humanSpacePersonId]);

      const result = await sut.handleSharedSpaceFaceMatch({ spaceId, assetId });

      expect(result).toBe(JobStatus.Success);
      expect(mocks.sharedSpace.removePersonFaceAssignmentsForSpaceFace).toHaveBeenCalledWith(spaceId, petFaceId);
      expect(mocks.sharedSpace.addPersonFaces).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.createPerson).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.recountPersons).toHaveBeenCalledWith([humanSpacePersonId]);
      expect(mocks.sharedSpace.deleteOrphanedPersonsByIds).toHaveBeenCalledWith(spaceId, [humanSpacePersonId]);
    });

    it('should not auto-repair or attach pre-existing stale rows for a face without source personId', async () => {
      const spaceId = newUuid();
      const assetId = newUuid();
      const faceId = newUuid();
      const staleSpacePersonId = newUuid();
      const space = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true });

      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getAssetFacesForMatching.mockResolvedValue([
        { id: faceId, assetId, personId: null, embedding: '[1,2,3]' },
      ]);
      mocks.sharedSpace.getPersonFaceAssignmentsForSpace.mockResolvedValue([
        { personId: staleSpacePersonId, identityId: null, type: 'person' },
      ]);
      mocks.sharedSpace.getPetFacesForAsset.mockResolvedValue([]);
      mocks.facePersonVerdict.getNegativeVerdictTokens.mockResolvedValue(new Map());

      const result = await sut.handleSharedSpaceFaceMatch({ spaceId, assetId });

      expect(result).toBe(JobStatus.Success);
      expect(mocks.sharedSpace.addPersonFaces).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.createPerson).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.removePersonFaceAssignmentsForSpaceFace).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.deleteOrphanedPersonsByIds).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.removePersonFacesByAssetIds).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.reassignPersonFaces).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.reassignPersonFacesSafe).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.deletePerson).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.deleteOrphanedPersons).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.deleteAllOrphanedPersons).not.toHaveBeenCalled();
    });

    it('should skip ML face without a personId (strict gate)', async () => {
      const spaceId = newUuid();
      const assetId = newUuid();
      const faceId = newUuid();
      const space = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true });
      const embedding = '[1,2,3]';

      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getAssetFacesForMatching.mockResolvedValue([
        { id: faceId, assetId, personId: null, embedding },
      ]);
      mocks.sharedSpace.isPersonFaceAssigned.mockResolvedValue(false);
      mocks.sharedSpace.getPetFacesForAsset.mockResolvedValue([]);

      const result = await sut.handleSharedSpaceFaceMatch({ spaceId, assetId });

      expect(result).toBe(JobStatus.Success);
      expect(mocks.sharedSpace.findClosestSpacePerson).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.findSpacePersonByLinkedPersonId).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.addPersonFaces).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.createPerson).not.toHaveBeenCalled();
    });

    it('should match face to existing space-person via Layer 2 when Layer 1 has no match', async () => {
      const spaceId = newUuid();
      const assetId = newUuid();
      const faceId = newUuid();
      const personalPersonId = newUuid();
      const spacePersonId = newUuid();
      const space = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true });
      const embedding = '[1,2,3]';

      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getAssetFacesForMatching.mockResolvedValue([
        { id: faceId, assetId, personId: personalPersonId, embedding },
      ]);
      mocks.sharedSpace.isPersonFaceAssigned.mockResolvedValue(false);
      mocks.sharedSpace.findSpacePersonByLinkedPersonId.mockResolvedValue(void 0 as any);
      mocks.sharedSpace.findClosestSpacePerson.mockResolvedValue([
        { personId: spacePersonId, name: 'Alice', distance: 0.3 },
      ]);
      mocks.sharedSpace.addPersonFaces.mockResolvedValue([]);
      mocks.sharedSpace.getPetFacesForAsset.mockResolvedValue([]);

      const result = await sut.handleSharedSpaceFaceMatch({ spaceId, assetId });

      expect(result).toBe(JobStatus.Success);
      expect(mocks.sharedSpace.findSpacePersonByLinkedPersonId).toHaveBeenCalledWith(spaceId, personalPersonId);
      expect(mocks.sharedSpace.findClosestSpacePerson).toHaveBeenCalled();
      expect(mocks.sharedSpace.addPersonFaces).toHaveBeenCalledWith(
        [{ personId: spacePersonId, assetFaceId: faceId }],
        {
          skipRecount: true,
        },
      );
    });

    it('should create new space-person when no Layer 1 or Layer 2 match', async () => {
      const spaceId = newUuid();
      const assetId = newUuid();
      const faceId = newUuid();
      const newPersonId = newUuid();
      const personalPersonId = newUuid();
      const space = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true });
      const embedding = '[1,2,3]';
      const newPerson = factory.sharedSpacePerson({ id: newPersonId, spaceId });

      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getAssetFacesForMatching.mockResolvedValue([
        { id: faceId, assetId, personId: personalPersonId, embedding },
      ]);
      mocks.sharedSpace.isPersonFaceAssigned.mockResolvedValue(false);
      mocks.sharedSpace.findSpacePersonByLinkedPersonId.mockResolvedValue(void 0 as any);
      mocks.sharedSpace.findClosestSpacePerson.mockResolvedValue([]);
      mocks.sharedSpace.createPerson.mockResolvedValue(newPerson);
      mocks.sharedSpace.addPersonFaces.mockResolvedValue([]);
      mocks.sharedSpace.getPetFacesForAsset.mockResolvedValue([]);

      const result = await sut.handleSharedSpaceFaceMatch({ spaceId, assetId });

      expect(result).toBe(JobStatus.Success);
      expect(mocks.sharedSpace.findSpacePersonByLinkedPersonId).toHaveBeenCalledWith(spaceId, personalPersonId);
      expect(mocks.sharedSpace.findClosestSpacePerson).toHaveBeenCalled();
      expect(mocks.sharedSpace.createPerson).toHaveBeenCalledWith({
        spaceId,
        name: '',
        representativeFaceId: faceId,
        type: 'person',
      });
      expect(mocks.sharedSpace.addPersonFaces).toHaveBeenCalledWith([{ personId: newPersonId, assetFaceId: faceId }], {
        skipRecount: true,
      });
    });

    it('should skip when no faces are found for the asset', async () => {
      const spaceId = newUuid();
      const assetId = newUuid();
      const space = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true });

      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getAssetFacesForMatching.mockResolvedValue([]);
      mocks.sharedSpace.getPetFacesForAsset.mockResolvedValue([]);

      const result = await sut.handleSharedSpaceFaceMatch({ spaceId, assetId });

      expect(result).toBe(JobStatus.Success);
    });

    it('should handle asset with no faces gracefully and call recountPersons with empty array', async () => {
      const spaceId = newUuid();
      const assetId = newUuid();
      const space = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true });

      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getAssetFacesForMatching.mockResolvedValue([]);
      mocks.sharedSpace.getPetFacesForAsset.mockResolvedValue([]);

      const result = await sut.handleSharedSpaceFaceMatch({ spaceId, assetId });

      expect(result).toBe(JobStatus.Success);
      expect(mocks.sharedSpace.recountPersons).not.toHaveBeenCalled();
    });

    it('should process multiple faces in a single asset', async () => {
      const spaceId = newUuid();
      const assetId = newUuid();
      const faceId1 = newUuid();
      const faceId2 = newUuid();
      const spacePersonId = newUuid();
      const newPersonId = newUuid();
      const personalPersonId1 = newUuid();
      const personalPersonId2 = newUuid();
      const space = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true });
      const newPerson = factory.sharedSpacePerson({ id: newPersonId, spaceId });
      const personalPerson = factory.person({ personGroupId: personalPersonId1, name: '' });

      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getAssetFacesForMatching.mockResolvedValue([
        { id: faceId1, assetId, personId: personalPersonId1, embedding: '[1,2,3]' },
        { id: faceId2, assetId, personId: personalPersonId2, embedding: '[4,5,6]' },
      ]);
      mocks.sharedSpace.isPersonFaceAssigned.mockResolvedValue(false);
      // First face: Layer 2 fallback finds an existing space-person.
      // Second face: Layer 1/2 both miss, creates new space-person.
      mocks.sharedSpace.findSpacePersonByLinkedPersonId.mockResolvedValue(void 0 as any);
      mocks.sharedSpace.findClosestSpacePerson
        .mockResolvedValueOnce([{ personId: spacePersonId, name: 'Alice', distance: 0.3 }])
        .mockResolvedValueOnce([]);
      mocks.sharedSpace.createPerson.mockResolvedValue(newPerson);
      mocks.sharedSpace.addPersonFaces.mockResolvedValue([]);
      mocks.person.getByGroupIdOnly.mockResolvedValue(personalPerson);
      mocks.sharedSpace.getPetFacesForAsset.mockResolvedValue([]);

      const result = await sut.handleSharedSpaceFaceMatch({ spaceId, assetId });

      expect(result).toBe(JobStatus.Success);
      expect(mocks.sharedSpace.addPersonFaces).toHaveBeenCalledTimes(2);
    });

    it('should create space person with empty name even when checking source personal thumbnail', async () => {
      const spaceId = newUuid();
      const assetId = newUuid();
      const faceId = newUuid();
      const newPersonId = newUuid();
      const personalPersonId = newUuid();
      const space = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true });
      const newPerson = factory.sharedSpacePerson({ id: newPersonId, spaceId });

      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getAssetFacesForMatching.mockResolvedValue([
        { id: faceId, assetId, personId: personalPersonId, embedding: '[1,2,3]' },
      ]);
      mocks.sharedSpace.isPersonFaceAssigned.mockResolvedValue(false);
      mocks.sharedSpace.findClosestSpacePerson.mockResolvedValue([]);
      mocks.sharedSpace.findSpacePersonByLinkedPersonId.mockResolvedValue(void 0 as any);
      mocks.sharedSpace.createPerson.mockResolvedValue(newPerson);
      mocks.sharedSpace.addPersonFaces.mockResolvedValue([]);
      mocks.person.getByGroupIdOnly.mockResolvedValue(
        factory.person({ personGroupId: personalPersonId, name: 'Private Name', faceAssetId: null }),
      );
      mocks.sharedSpace.getPetFacesForAsset.mockResolvedValue([]);

      const result = await sut.handleSharedSpaceFaceMatch({ spaceId, assetId });

      expect(result).toBe(JobStatus.Success);
      expect(mocks.person.getByGroupIdOnly).toHaveBeenCalledWith(personalPersonId);
      expect(mocks.sharedSpace.createPerson).toHaveBeenCalledWith({
        spaceId,
        name: '',
        representativeFaceId: faceId,
        type: 'person',
      });
    });

    it('should skip face without personId when creating new person', async () => {
      const spaceId = newUuid();
      const assetId = newUuid();
      const faceId = newUuid();
      const space = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true });

      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getAssetFacesForMatching.mockResolvedValue([
        { id: faceId, assetId, personId: null, embedding: '[1,2,3]' },
      ]);
      mocks.sharedSpace.isPersonFaceAssigned.mockResolvedValue(false);
      mocks.sharedSpace.findClosestSpacePerson.mockResolvedValue([]);
      mocks.sharedSpace.getPetFacesForAsset.mockResolvedValue([]);

      const result = await sut.handleSharedSpaceFaceMatch({ spaceId, assetId });

      expect(result).toBe(JobStatus.Success);
      expect(mocks.sharedSpace.createPerson).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.addPersonFaces).not.toHaveBeenCalled();
    });

    it('should use empty name when creating space person', async () => {
      const spaceId = newUuid();
      const assetId = newUuid();
      const faceId = newUuid();
      const newPersonId = newUuid();
      const personalPersonId = newUuid();
      const space = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true });
      const newPerson = factory.sharedSpacePerson({ id: newPersonId, spaceId });

      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getAssetFacesForMatching.mockResolvedValue([
        { id: faceId, assetId, personId: personalPersonId, embedding: '[1,2,3]' },
      ]);
      mocks.sharedSpace.isPersonFaceAssigned.mockResolvedValue(false);
      mocks.sharedSpace.findClosestSpacePerson.mockResolvedValue([]);
      mocks.sharedSpace.findSpacePersonByLinkedPersonId.mockResolvedValue(void 0 as any);
      mocks.sharedSpace.createPerson.mockResolvedValue(newPerson);
      mocks.sharedSpace.addPersonFaces.mockResolvedValue([]);
      mocks.sharedSpace.getPetFacesForAsset.mockResolvedValue([]);

      const result = await sut.handleSharedSpaceFaceMatch({ spaceId, assetId });

      expect(result).toBe(JobStatus.Success);
      expect(mocks.sharedSpace.createPerson).toHaveBeenCalledWith({
        spaceId,
        name: '',
        representativeFaceId: faceId,
        type: 'person',
      });
    });

    it('should set type to pet when creating space person from pet face', async () => {
      const spaceId = newUuid();
      const assetId = newUuid();
      const petFaceId = newUuid();
      const personalPersonId = newUuid();
      const newPersonId = newUuid();
      const space = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true });
      const newPerson = factory.sharedSpacePerson({ id: newPersonId, spaceId });

      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getAssetFacesForMatching.mockResolvedValue([]);
      mocks.sharedSpace.getPetFacesForAsset.mockResolvedValue([
        { id: petFaceId, assetId, personId: personalPersonId, identityId: null, type: 'pet' },
      ]);
      mocks.sharedSpace.isPersonFaceAssigned.mockResolvedValue(false);
      mocks.sharedSpace.findSpacePersonByLinkedPersonId.mockResolvedValue(void 0);
      mocks.sharedSpace.createPerson.mockResolvedValue(newPerson);
      mocks.sharedSpace.addPersonFaces.mockResolvedValue([]);

      await sut.handleSharedSpaceFaceMatch({ spaceId, assetId });

      expect(mocks.sharedSpace.createPerson).toHaveBeenCalledWith(expect.objectContaining({ type: 'pet' }));
    });

    it('should set type to person when creating space person from regular face', async () => {
      const spaceId = newUuid();
      const assetId = newUuid();
      const faceId = newUuid();
      const newPersonId = newUuid();
      const personalPersonId = newUuid();
      const space = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true });
      const newPerson = factory.sharedSpacePerson({ id: newPersonId, spaceId });

      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getAssetFacesForMatching.mockResolvedValue([
        { id: faceId, assetId, personId: personalPersonId, embedding: '[1,2,3]' },
      ]);
      mocks.sharedSpace.isPersonFaceAssigned.mockResolvedValue(false);
      mocks.sharedSpace.findClosestSpacePerson.mockResolvedValue([]);
      mocks.sharedSpace.findSpacePersonByLinkedPersonId.mockResolvedValue(void 0 as any);
      mocks.sharedSpace.createPerson.mockResolvedValue(newPerson);
      mocks.sharedSpace.addPersonFaces.mockResolvedValue([]);
      mocks.sharedSpace.getPetFacesForAsset.mockResolvedValue([]);

      await sut.handleSharedSpaceFaceMatch({ spaceId, assetId });

      expect(mocks.sharedSpace.createPerson).toHaveBeenCalledWith(expect.objectContaining({ type: 'person' }));
    });

    it('should queue dedup pass after successful face match', async () => {
      const spaceId = newUuid();
      const assetId = newUuid();
      const space = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true });

      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getAssetFacesForMatching.mockResolvedValue([]);
      mocks.sharedSpace.getPetFacesForAsset.mockResolvedValue([]);

      await sut.handleSharedSpaceFaceMatch({ spaceId, assetId });

      expect(mocks.job.queue).toHaveBeenCalledWith({
        name: JobName.SharedSpacePersonDedup,
        data: { spaceId },
      });
    });

    it('should queue identity reconciliation for affected space people after matching one asset', async () => {
      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: 'space-1', faceRecognitionEnabled: true }));
      mockOneAffectedSpacePerson();

      await sut.handleSharedSpaceFaceMatch({ spaceId: 'space-1', assetId: 'asset-1' });

      expect(mocks.job.queue).toHaveBeenCalledWith({
        name: JobName.SharedSpaceIdentityReconciliation,
        data: { spaceId: 'space-1', spacePersonId: 'space-person-1' },
      });
    });
  });

  describe('handleSharedSpaceFaceMatchFromBackfill', () => {
    it('runs on PeopleBackfill queue, not FacialRecognition', () => {
      const reflector = new Reflector();
      expect(reflector.get(MetadataKey.JobConfig, sut.handleSharedSpaceFaceMatchFromBackfill)).toEqual({
        name: JobName.SharedSpaceFaceMatchFromBackfill,
        queue: QueueName.PeopleBackfill,
      });
    });

    it('should skip when space not found', async () => {
      mocks.sharedSpace.getById.mockResolvedValue(void 0);

      const result = await sut.handleSharedSpaceFaceMatchFromBackfill({ spaceId: 'space-1', assetId: 'asset-1' });

      expect(result).toBe(JobStatus.Skipped);
      expect(mocks.sharedSpace.isAssetInSpace).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.getAssetFacesForMatching).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.getPetFacesForAsset).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.removePersonFaceAssignmentsForSpaceFace).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.createPerson).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.addPersonFaces).not.toHaveBeenCalled();
      expect(mocks.job.queue).not.toHaveBeenCalled();
    });

    it('should skip when face recognition is disabled on the space', async () => {
      const space = factory.sharedSpace({ faceRecognitionEnabled: false });
      mocks.sharedSpace.getById.mockResolvedValue(space);

      const result = await sut.handleSharedSpaceFaceMatchFromBackfill({ spaceId: space.id, assetId: 'asset-1' });

      expect(result).toBe(JobStatus.Skipped);
      expect(mocks.sharedSpace.isAssetInSpace).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.getAssetFacesForMatching).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.getPetFacesForAsset).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.removePersonFaceAssignmentsForSpaceFace).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.createPerson).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.addPersonFaces).not.toHaveBeenCalled();
      expect(mocks.job.queue).not.toHaveBeenCalled();
    });

    it('skips safely when a from-backfill asset is no longer in the space before execution', async () => {
      const spaceId = newUuid();
      const assetId = newUuid();

      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true }));
      mocks.sharedSpace.isAssetInSpace.mockResolvedValue(false);

      const result = await sut.handleSharedSpaceFaceMatchFromBackfill({ spaceId, assetId });

      expect(result).toBe(JobStatus.Success);
      expect(mocks.sharedSpace.getAssetFacesForMatching).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.getPetFacesForAsset).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.removePersonFaceAssignmentsForSpaceFace).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.createPerson).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.updatePerson).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.addPersonFaces).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.recountPersons).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.deleteOrphanedPersonsByIds).not.toHaveBeenCalled();
      expect(mocks.job.queue).toHaveBeenCalledWith({ name: JobName.SharedSpacePersonDedup, data: { spaceId } });
    });

    it('should queue dedup pass after successful face match', async () => {
      const spaceId = newUuid();
      const assetId = newUuid();
      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true }));
      mocks.sharedSpace.getAssetFacesForMatching.mockResolvedValue([]);
      mocks.sharedSpace.getPetFacesForAsset.mockResolvedValue([]);

      await sut.handleSharedSpaceFaceMatchFromBackfill({ spaceId, assetId });

      expect(mocks.job.queue).toHaveBeenCalledWith({ name: JobName.SharedSpacePersonDedup, data: { spaceId } });
    });

    it('should queue identity reconciliation for affected space people', async () => {
      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: 'space-1', faceRecognitionEnabled: true }));
      mockOneAffectedSpacePerson();

      await sut.handleSharedSpaceFaceMatchFromBackfill({ spaceId: 'space-1', assetId: 'asset-1' });

      expect(mocks.job.queue).toHaveBeenCalledWith({
        name: JobName.SharedSpaceIdentityReconciliation,
        data: { spaceId: 'space-1', spacePersonId: 'space-person-1' },
      });
    });

    it('always refreshes inherited metadata for exact assignments (refreshExactMetadata is unconditional)', async () => {
      const spaceId = newUuid();
      const assetId = newUuid();
      const faceId = newUuid();
      const identityId = newUuid();
      const spacePersonId = newUuid();
      const sourcePersonId = newUuid();
      const space = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true });
      const spacePerson = factory.sharedSpacePerson({ id: spacePersonId, spaceId, identityId, nameSource: 'none' });

      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getAssetFacesForMatching.mockResolvedValue([
        { id: faceId, assetId, personId: newUuid(), identityId, type: 'person', embedding: '[1,2,3]' },
      ]);
      mocks.sharedSpace.getPersonFaceAssignmentsForSpace.mockResolvedValue([
        { personId: spacePersonId, identityId, type: 'person' },
      ]);
      mocks.sharedSpace.getSpacePersonByIdentity.mockResolvedValue(spacePerson);
      mocks.sharedSpace.getPersonById.mockResolvedValue(spacePerson);
      mocks.sharedSpace.updatePerson.mockResolvedValue(spacePerson);
      mocks.sharedSpace.getMetadataInheritanceCandidates.mockResolvedValue([
        {
          personId: sourcePersonId,
          sourceProfileType: 'user-person',
          sourceProfileId: sourcePersonId,
          userId: newUuid(),
          role: SharedSpaceRole.Owner,
          name: 'Inherited Alice',
          birthDate: null,
          type: 'person',
          species: null,
          updatedAt: newDate(),
          supportingFaceCount: 1,
          isAssetAdder: false,
        },
      ]);
      mocks.sharedSpace.getPetFacesForAsset.mockResolvedValue([]);

      const result = await sut.handleSharedSpaceFaceMatchFromBackfill({ spaceId, assetId });

      expect(result).toBe(JobStatus.Success);
      expect(mocks.sharedSpace.addPersonFaces).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.updatePerson).toHaveBeenCalledWith(
        spacePersonId,
        expect.objectContaining({
          name: 'Inherited Alice',
          nameSource: 'inherited',
          nameSourceProfileId: sourcePersonId,
        }),
      );
    });
  });

  describe('handleSharedSpaceFaceMatchAll', () => {
    it('keeps shared-space face pipeline handlers on the facial-recognition queue', () => {
      const reflector = new Reflector();
      const cases = [
        [sut.handleSharedSpaceFaceMatch, JobName.SharedSpaceFaceMatch],
        [sut.handleSharedSpaceFaceMatchAll, JobName.SharedSpaceFaceMatchAll],
        [sut.handleSharedSpaceFaceMatchPage, JobName.SharedSpaceFaceMatchPage],
        [sut.handleSharedSpaceLibraryFaceSync, JobName.SharedSpaceLibraryFaceSync],
        [sut.handleSharedSpaceIdentityReconciliation, JobName.SharedSpaceIdentityReconciliation],
        [sut.handleSharedSpacePersonDedup, JobName.SharedSpacePersonDedup],
      ] as const;

      for (const [handler, name] of cases) {
        expect(reflector.get(MetadataKey.JobConfig, handler)).toEqual({ name, queue: QueueName.FacialRecognition });
      }
    });

    it('dispatches the first page without processing assets inline', async () => {
      const spaceId = newUuid();
      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true }));
      mocks.sharedSpace.getAssetIdsInSpacePage.mockResolvedValue([{ assetId: 'asset-1' }]);
      mocks.sharedSpace.getSpacePersonFaceAssetIds.mockResolvedValue([]);
      const processSpy = vi.spyOn(sut as any, 'processSpaceFaceMatch').mockResolvedValue([]);

      const result = await sut.handleSharedSpaceFaceMatchAll({ spaceId });

      expect(result).toBe(JobStatus.Success);
      expect(processSpy).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.getAssetIdsInSpacePage).not.toHaveBeenCalled();
      expect(mocks.job.queue).toHaveBeenCalledWith({
        name: JobName.SharedSpaceFaceMatchPage,
        data: { spaceId },
      });
      expect(mocks.job.queue).not.toHaveBeenCalledWith(
        expect.objectContaining({ name: JobName.SharedSpacePersonDedup }),
      );
    });

    it('sweeps stale space-person-faces before dispatching the first page (L6)', async () => {
      const spaceId = newUuid();
      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true }));
      mocks.sharedSpace.getSpacePersonFaceAssetIds.mockResolvedValue(['asset-1', 'asset-2']);
      mocks.sharedSpace.getAssetIdsWithoutOtherSpacePath.mockResolvedValue(['asset-1']);
      mocks.sharedSpace.removePersonFacesByAssetIds.mockResolvedValue(void 0);
      mocks.sharedSpace.deleteOrphanedPersons.mockResolvedValue(void 0);

      const result = await sut.handleSharedSpaceFaceMatchAll({ spaceId });

      expect(result).toBe(JobStatus.Success);
      expect(mocks.sharedSpace.getSpacePersonFaceAssetIds).toHaveBeenCalledWith(spaceId);
      expect(mocks.sharedSpace.getAssetIdsWithoutOtherSpacePath).toHaveBeenCalledWith(spaceId, ['asset-1', 'asset-2']);
      expect(mocks.sharedSpace.removePersonFacesByAssetIds).toHaveBeenCalledWith(spaceId, ['asset-1']);
      expect(mocks.sharedSpace.deleteOrphanedPersons).toHaveBeenCalledWith(spaceId);
    });

    it('does NOT sweep when there are no candidate space-person-faces (L6 no-op)', async () => {
      const spaceId = newUuid();
      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true }));
      mocks.sharedSpace.getSpacePersonFaceAssetIds.mockResolvedValue([]);

      await sut.handleSharedSpaceFaceMatchAll({ spaceId });

      expect(mocks.sharedSpace.getAssetIdsWithoutOtherSpacePath).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.removePersonFacesByAssetIds).not.toHaveBeenCalled();
    });

    it('does not dispatch pages when the space is missing or disabled', async () => {
      mocks.sharedSpace.getById.mockResolvedValueOnce(void 0);
      expect(await sut.handleSharedSpaceFaceMatchAll({ spaceId: 'missing-space' })).toBe(JobStatus.Skipped);

      mocks.sharedSpace.getById.mockResolvedValueOnce(factory.sharedSpace({ faceRecognitionEnabled: false }));
      expect(await sut.handleSharedSpaceFaceMatchAll({ spaceId: 'disabled-space' })).toBe(JobStatus.Skipped);

      expect(mocks.job.queue).not.toHaveBeenCalledWith(
        expect.objectContaining({ name: JobName.SharedSpaceFaceMatchPage }),
      );
    });
  });

  describe('handleSharedSpaceAlbumGrantReconcileSweep (L8)', () => {
    it('reconciles every album id present in the grant table', async () => {
      mocks.sharedSpace.getAllGrantedAlbumIds.mockResolvedValue(['album-a', 'album-b']);
      mocks.sharedSpace.reconcileAlbumGrants.mockResolvedValue(0);

      const result = await sut.handleSharedSpaceAlbumGrantReconcileSweep();

      expect(result).toBe(JobStatus.Success);
      expect(mocks.sharedSpace.getAllGrantedAlbumIds).toHaveBeenCalled();
      expect(mocks.sharedSpace.reconcileAlbumGrants).toHaveBeenCalledWith(['album-a', 'album-b']);
    });

    it('is a no-op call when there are no granted albums', async () => {
      mocks.sharedSpace.getAllGrantedAlbumIds.mockResolvedValue([]);
      mocks.sharedSpace.reconcileAlbumGrants.mockResolvedValue(0);

      const result = await sut.handleSharedSpaceAlbumGrantReconcileSweep();

      expect(result).toBe(JobStatus.Success);
      expect(mocks.sharedSpace.reconcileAlbumGrants).toHaveBeenCalledWith([]);
    });
  });

  describe('onBootstrap', () => {
    it('clears blocked failed face jobs from both pipeline queues and kicks identity maintenance', async () => {
      mocks.systemMetadata.get.mockResolvedValue(null);
      mocks.queueMaintenance.removeFailedJobsByJobIdPrefix.mockResolvedValueOnce(1).mockResolvedValueOnce(2);

      await sut.onBootstrap();

      expect(mocks.queueMaintenance.removeFailedJobsByJobIdPrefix).toHaveBeenCalledWith(QueueName.PeopleBackfill, [
        'shared-space-face-match',
        'space-identity-reconcile-',
      ]);
      expect(mocks.queueMaintenance.removeFailedJobsByJobIdPrefix).toHaveBeenCalledWith(QueueName.FacialRecognition, [
        'shared-space-face-match',
        'space-identity-reconcile-',
      ]);
      expect(mocks.job.queue).toHaveBeenCalledWith({ name: JobName.FaceIdentityBackfill, data: {} });
      expect(mocks.systemMetadata.set).toHaveBeenCalledWith(SystemMetadataKey.SharedSpaceFaceJobCleanupState, {
        cleanedAt: expect.any(String),
      });
    });

    it('does not kick identity maintenance when no blocked jobs were removed', async () => {
      mocks.systemMetadata.get.mockResolvedValue(null);
      mocks.queueMaintenance.removeFailedJobsByJobIdPrefix.mockResolvedValue(0);

      await sut.onBootstrap();

      expect(mocks.job.queue).not.toHaveBeenCalled();
      expect(mocks.systemMetadata.set).toHaveBeenCalledWith(SystemMetadataKey.SharedSpaceFaceJobCleanupState, {
        cleanedAt: expect.any(String),
      });
    });

    it('skips the cleanup entirely once it has already run', async () => {
      mocks.systemMetadata.get.mockResolvedValue({ cleanedAt: '2026-07-25T00:00:00.000Z' });

      await sut.onBootstrap();

      expect(mocks.queueMaintenance.removeFailedJobsByJobIdPrefix).not.toHaveBeenCalled();
      expect(mocks.job.queue).not.toHaveBeenCalled();
      expect(mocks.systemMetadata.set).not.toHaveBeenCalled();
    });

    // H8: PersonSuggestionScan/SpacePersonSuggestionScan jobs that failed before removeOnFail was set
    // permanently occupy their stable per-person dedup jobId — BullMQ silently drops every later add() for
    // that person, so their suggestion queue never refills. removeFailedJobsByJobIdPrefix's ONLY production
    // caller is this method, gated above by SharedSpaceFaceJobCleanupState — which is already true on every
    // instance that booted before this fix, making a naive "add the new prefixes to that sweep" a permanent
    // no-op exactly where it is needed. This sweep runs under its OWN state key so it actually executes.
    describe('person-suggestion-scan job cleanup (H8)', () => {
      // GIVEN the shared-space sweep above has already run (its flag is set) but this one has not
      // WHEN the server boots
      // THEN the person-suggestion-scan prefixes are still swept — a separate flag, not folded into the
      // already-completed shared-space gate.
      it('clears blocked person-suggestion-scan jobs even on an instance that already ran the shared-space sweep', async () => {
        mocks.systemMetadata.get.mockImplementation((key: SystemMetadataKey) =>
          Promise.resolve(
            key === SystemMetadataKey.SharedSpaceFaceJobCleanupState ? { cleanedAt: '2026-07-25T00:00:00.000Z' } : null,
          ),
        );
        mocks.queueMaintenance.removeFailedJobsByJobIdPrefix.mockResolvedValue(2);

        await sut.onBootstrap();

        expect(mocks.queueMaintenance.removeFailedJobsByJobIdPrefix).toHaveBeenCalledWith(QueueName.PeopleBackfill, [
          'person-suggestion-scan/',
          'space-person-suggestion-scan/',
        ]);
        expect(mocks.systemMetadata.set).toHaveBeenCalledWith(SystemMetadataKey.PersonSuggestionScanJobCleanupState, {
          cleanedAt: expect.any(String),
        });
      });

      // Positive control: without this, a sweep that ALWAYS skips (e.g. a typo'd key that never reads
      // truthy) would also make the test above pass by accident, since it asserts on a totally separate call.
      it('skips the person-suggestion-scan sweep once it has already run', async () => {
        mocks.systemMetadata.get.mockResolvedValue({ cleanedAt: '2026-07-25T00:00:00.000Z' });

        await sut.onBootstrap();

        expect(mocks.queueMaintenance.removeFailedJobsByJobIdPrefix).not.toHaveBeenCalledWith(
          QueueName.PeopleBackfill,
          ['person-suggestion-scan/', 'space-person-suggestion-scan/'],
        );
        expect(mocks.systemMetadata.set).not.toHaveBeenCalledWith(
          SystemMetadataKey.PersonSuggestionScanJobCleanupState,
          expect.anything(),
        );
      });
    });
  });

  describe('handleSharedSpaceFaceMatchPage', () => {
    it('processes a final partial page and queues final follow-up once', async () => {
      const spaceId = newUuid();
      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true }));
      mocks.sharedSpace.getAssetIdsInSpacePage.mockResolvedValueOnce([{ assetId: 'a1' }]);
      const processSpy = vi.spyOn(sut as any, 'processSpaceFaceMatch').mockResolvedValue(['space-person-1']);

      const result = await sut.handleSharedSpaceFaceMatchPage({ spaceId, batchSize: 2 });

      expect(result).toBe(JobStatus.Success);
      expect(mocks.sharedSpace.getAssetIdsInSpacePage).toHaveBeenCalledWith(spaceId, { limit: 3 });
      expect(processSpy).toHaveBeenCalledWith(spaceId, 'a1');
      expect(mocks.job.queue).toHaveBeenCalledWith({
        name: JobName.SharedSpacePersonDedup,
        data: { spaceId },
      });
      expect(mocks.job.queue).toHaveBeenCalledWith({
        name: JobName.SharedSpaceIdentityReconciliation,
        data: { spaceId },
      });
      expect(mocks.job.queue).not.toHaveBeenCalledWith(
        expect.objectContaining({ name: JobName.SharedSpaceFaceMatchPage }),
      );
    });

    it('uses lookahead to queue the next page without processing the lookahead asset', async () => {
      const spaceId = newUuid();
      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true }));
      mocks.sharedSpace.getAssetIdsInSpacePage.mockResolvedValueOnce([
        { assetId: 'a1' },
        { assetId: 'a2' },
        { assetId: 'a3' },
      ]);
      const processSpy = vi.spyOn(sut as any, 'processSpaceFaceMatch').mockResolvedValue([]);

      const result = await sut.handleSharedSpaceFaceMatchPage({ spaceId, batchSize: 2 });

      expect(result).toBe(JobStatus.Success);
      expect(processSpy).toHaveBeenCalledTimes(2);
      expect(processSpy).toHaveBeenNthCalledWith(1, spaceId, 'a1');
      expect(processSpy).toHaveBeenNthCalledWith(2, spaceId, 'a2');
      expect(mocks.job.queue).toHaveBeenCalledWith({
        name: JobName.SharedSpaceFaceMatchPage,
        data: { spaceId, afterAssetId: 'a2', batchSize: 2 },
      });
      expect(mocks.job.queue).not.toHaveBeenCalledWith(
        expect.objectContaining({ name: JobName.SharedSpacePersonDedup }),
      );
    });

    it('treats exactly batchSize assets as the final page', async () => {
      const spaceId = newUuid();
      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true }));
      mocks.sharedSpace.getAssetIdsInSpacePage.mockResolvedValueOnce([{ assetId: 'a1' }, { assetId: 'a2' }]);
      vi.spyOn(sut as any, 'processSpaceFaceMatch').mockResolvedValue([]);

      const result = await sut.handleSharedSpaceFaceMatchPage({ spaceId, batchSize: 2 });

      expect(result).toBe(JobStatus.Success);
      expect(mocks.job.queue).not.toHaveBeenCalledWith(
        expect.objectContaining({ name: JobName.SharedSpaceFaceMatchPage }),
      );
      expect(mocks.job.queue).toHaveBeenCalledWith({
        name: JobName.SharedSpacePersonDedup,
        data: { spaceId },
      });
      expect(mocks.job.queue).toHaveBeenCalledWith({
        name: JobName.SharedSpaceIdentityReconciliation,
        data: { spaceId },
      });
    });

    it('queues final follow-up once even when retry sees no newly affected people', async () => {
      const spaceId = newUuid();
      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true }));
      mocks.sharedSpace.getAssetIdsInSpacePage.mockResolvedValueOnce([{ assetId: 'a1' }]);
      vi.spyOn(sut as any, 'processSpaceFaceMatch').mockResolvedValue([]);

      const result = await sut.handleSharedSpaceFaceMatchPage({ spaceId, batchSize: 2 });

      expect(result).toBe(JobStatus.Success);
      expect(mocks.job.queue.mock.calls.filter(([job]) => job.name === JobName.SharedSpacePersonDedup)).toHaveLength(1);
      expect(
        mocks.job.queue.mock.calls.filter(([job]) => job.name === JobName.SharedSpaceIdentityReconciliation),
      ).toHaveLength(1);
    });

    it('clamps an invalid batch size so page jobs cannot loop without processing assets', async () => {
      const spaceId = newUuid();
      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true }));
      mocks.sharedSpace.getAssetIdsInSpacePage.mockResolvedValueOnce([{ assetId: 'a1' }, { assetId: 'a2' }]);
      const processSpy = vi.spyOn(sut as any, 'processSpaceFaceMatch').mockResolvedValue([]);

      const result = await sut.handleSharedSpaceFaceMatchPage({ spaceId, batchSize: 0 });

      expect(result).toBe(JobStatus.Success);
      expect(mocks.sharedSpace.getAssetIdsInSpacePage).toHaveBeenCalledWith(spaceId, { limit: 2 });
      expect(processSpy).toHaveBeenCalledTimes(1);
      expect(mocks.job.queue).toHaveBeenCalledWith({
        name: JobName.SharedSpaceFaceMatchPage,
        data: { spaceId, afterAssetId: 'a1' },
      });
    });

    it('does not queue final follow-up for empty, deleted, or disabled spaces', async () => {
      const spaceId = newUuid();
      mocks.sharedSpace.getById.mockResolvedValueOnce(
        factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true }),
      );
      mocks.sharedSpace.getAssetIdsInSpacePage.mockResolvedValueOnce([]);

      expect(await sut.handleSharedSpaceFaceMatchPage({ spaceId, batchSize: 2 })).toBe(JobStatus.Success);

      mocks.sharedSpace.getById.mockResolvedValueOnce(void 0);
      expect(await sut.handleSharedSpaceFaceMatchPage({ spaceId, batchSize: 2 })).toBe(JobStatus.Skipped);

      mocks.sharedSpace.getById.mockResolvedValueOnce(
        factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: false }),
      );
      expect(await sut.handleSharedSpaceFaceMatchPage({ spaceId, batchSize: 2 })).toBe(JobStatus.Skipped);

      expect(mocks.job.queue).not.toHaveBeenCalledWith(
        expect.objectContaining({ name: JobName.SharedSpacePersonDedup }),
      );
      expect(mocks.job.queue).not.toHaveBeenCalledWith(
        expect.objectContaining({ name: JobName.SharedSpaceIdentityReconciliation }),
      );
    });

    it('re-checks the space before final follow-up', async () => {
      const spaceId = newUuid();
      const enabled = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true });
      const disabled = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: false });
      mocks.sharedSpace.getById.mockResolvedValueOnce(enabled).mockResolvedValueOnce(disabled);
      mocks.sharedSpace.getAssetIdsInSpacePage.mockResolvedValueOnce([{ assetId: 'a1' }]);
      vi.spyOn(sut as any, 'processSpaceFaceMatch').mockResolvedValue(['space-person-1']);

      expect(await sut.handleSharedSpaceFaceMatchPage({ spaceId, batchSize: 2 })).toBe(JobStatus.Success);

      expect(mocks.job.queue).not.toHaveBeenCalledWith(
        expect.objectContaining({ name: JobName.SharedSpacePersonDedup }),
      );
      expect(mocks.job.queue).not.toHaveBeenCalledWith(
        expect.objectContaining({ name: JobName.SharedSpaceIdentityReconciliation }),
      );
    });

    it('allows an incremental match that ran early to be repaired by the later page rebuild', async () => {
      const spaceId = newUuid();
      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true }));
      mocks.sharedSpace.getAssetIdsInSpacePage.mockResolvedValueOnce([{ assetId: 'asset-early' }]);
      const processSpy = vi
        .spyOn(sut as any, 'processSpaceFaceMatch')
        .mockResolvedValueOnce([])
        .mockResolvedValueOnce(['space-person-1']);

      expect(await sut.handleSharedSpaceFaceMatch({ spaceId, assetId: 'asset-early' })).toBe(JobStatus.Success);
      expect(await sut.handleSharedSpaceFaceMatchPage({ spaceId, batchSize: 2 })).toBe(JobStatus.Success);

      expect(processSpy).toHaveBeenNthCalledWith(1, spaceId, 'asset-early', { refreshExactMetadata: false });
      expect(processSpy).toHaveBeenNthCalledWith(2, spaceId, 'asset-early');
      expect(mocks.job.queue).toHaveBeenCalledWith({
        name: JobName.SharedSpaceIdentityReconciliation,
        data: { spaceId },
      });
    });

    it('finalizes an empty continuation page', async () => {
      const spaceId = newUuid();
      const space = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true });
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getAssetIdsInSpacePage.mockResolvedValueOnce([]);

      const result = await sut.handleSharedSpaceFaceMatchPage({ spaceId, afterAssetId: 'a2', batchSize: 2 });

      expect(result).toBe(JobStatus.Success);
      expect(mocks.sharedSpace.getById).toHaveBeenCalledTimes(2);
      expect(mocks.sharedSpace.getAssetIdsInSpacePage).toHaveBeenCalledWith(spaceId, {
        limit: 3,
        afterAssetId: 'a2',
      });
      expect(mocks.job.queue).toHaveBeenCalledWith({
        name: JobName.SharedSpacePersonDedup,
        data: { spaceId },
      });
      expect(mocks.job.queue).toHaveBeenCalledWith({
        name: JobName.SharedSpaceIdentityReconciliation,
        data: { spaceId },
      });
      expect(mocks.job.queue).not.toHaveBeenCalledWith(
        expect.objectContaining({ name: JobName.SharedSpaceFaceMatchPage }),
      );
    });

    it('falls back to the default batch size for NaN', async () => {
      const spaceId = newUuid();
      (sut as any).sharedSpaceFaceMatchBatchSize = 2;
      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true }));
      mocks.sharedSpace.getAssetIdsInSpacePage.mockResolvedValueOnce([]);

      const result = await sut.handleSharedSpaceFaceMatchPage({ spaceId, batchSize: NaN });

      expect(result).toBe(JobStatus.Success);
      expect(mocks.sharedSpace.getAssetIdsInSpacePage).toHaveBeenCalledWith(spaceId, { limit: 3 });
    });

    it('floors fractional batch sizes and propagates the normalized override', async () => {
      const spaceId = newUuid();
      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true }));
      mocks.sharedSpace.getAssetIdsInSpacePage.mockResolvedValueOnce([{ assetId: 'a1' }, { assetId: 'a2' }]);
      const processSpy = vi.spyOn(sut as any, 'processSpaceFaceMatch').mockResolvedValue([]);

      const result = await sut.handleSharedSpaceFaceMatchPage({ spaceId, batchSize: 1.8 });

      expect(result).toBe(JobStatus.Success);
      expect(mocks.sharedSpace.getAssetIdsInSpacePage).toHaveBeenCalledWith(spaceId, { limit: 2 });
      expect(processSpy).toHaveBeenCalledTimes(1);
      expect(processSpy).toHaveBeenCalledWith(spaceId, 'a1');
      expect(mocks.job.queue).toHaveBeenCalledWith({
        name: JobName.SharedSpaceFaceMatchPage,
        data: { spaceId, afterAssetId: 'a1', batchSize: 1 },
      });
    });

    it('clamps negative batch sizes without propagating the invalid override', async () => {
      const spaceId = newUuid();
      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true }));
      mocks.sharedSpace.getAssetIdsInSpacePage.mockResolvedValueOnce([{ assetId: 'a1' }, { assetId: 'a2' }]);
      const processSpy = vi.spyOn(sut as any, 'processSpaceFaceMatch').mockResolvedValue([]);

      const result = await sut.handleSharedSpaceFaceMatchPage({ spaceId, batchSize: -5 });

      expect(result).toBe(JobStatus.Success);
      expect(mocks.sharedSpace.getAssetIdsInSpacePage).toHaveBeenCalledWith(spaceId, { limit: 2 });
      expect(processSpy).toHaveBeenCalledTimes(1);
      expect(processSpy).toHaveBeenCalledWith(spaceId, 'a1');
      expect(mocks.job.queue).toHaveBeenCalledWith({
        name: JobName.SharedSpaceFaceMatchPage,
        data: { spaceId, afterAssetId: 'a1' },
      });
    });

    it('falls back to the default batch size for Infinity', async () => {
      const spaceId = newUuid();
      (sut as any).sharedSpaceFaceMatchBatchSize = 2;
      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true }));
      mocks.sharedSpace.getAssetIdsInSpacePage.mockResolvedValueOnce([]);

      const result = await sut.handleSharedSpaceFaceMatchPage({ spaceId, batchSize: Infinity });

      expect(result).toBe(JobStatus.Success);
      expect(mocks.sharedSpace.getAssetIdsInSpacePage).toHaveBeenCalledWith(spaceId, { limit: 3 });
    });

    it('caps huge finite batch sizes at the default page size', async () => {
      const spaceId = newUuid();
      (sut as any).sharedSpaceFaceMatchBatchSize = 2;
      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true }));
      mocks.sharedSpace.getAssetIdsInSpacePage.mockResolvedValueOnce([]);

      const result = await sut.handleSharedSpaceFaceMatchPage({ spaceId, batchSize: 1e100 });

      expect(result).toBe(JobStatus.Success);
      expect(mocks.sharedSpace.getAssetIdsInSpacePage).toHaveBeenCalledWith(spaceId, { limit: 3 });
    });

    it('continues a multi-page chain without repeating or skipping assets', async () => {
      const spaceId = newUuid();
      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true }));
      mocks.sharedSpace.getAssetIdsInSpacePage
        .mockResolvedValueOnce([{ assetId: 'a1' }, { assetId: 'a2' }, { assetId: 'a3' }])
        .mockResolvedValueOnce([{ assetId: 'a3' }]);
      const processSpy = vi.spyOn(sut as any, 'processSpaceFaceMatch').mockResolvedValue([]);

      expect(await sut.handleSharedSpaceFaceMatchPage({ spaceId, batchSize: 2 })).toBe(JobStatus.Success);
      expect(await sut.handleSharedSpaceFaceMatchPage({ spaceId, afterAssetId: 'a2', batchSize: 2 })).toBe(
        JobStatus.Success,
      );

      expect(mocks.sharedSpace.getAssetIdsInSpacePage).toHaveBeenNthCalledWith(1, spaceId, { limit: 3 });
      expect(mocks.sharedSpace.getAssetIdsInSpacePage).toHaveBeenNthCalledWith(2, spaceId, {
        limit: 3,
        afterAssetId: 'a2',
      });
      expect(processSpy).toHaveBeenNthCalledWith(1, spaceId, 'a1');
      expect(processSpy).toHaveBeenNthCalledWith(2, spaceId, 'a2');
      expect(processSpy).toHaveBeenNthCalledWith(3, spaceId, 'a3');
      expect(processSpy).toHaveBeenCalledTimes(3);
      expect(mocks.job.queue).toHaveBeenCalledWith({
        name: JobName.SharedSpaceFaceMatchPage,
        data: { spaceId, afterAssetId: 'a2', batchSize: 2 },
      });
      expect(mocks.job.queue).toHaveBeenCalledWith({
        name: JobName.SharedSpacePersonDedup,
        data: { spaceId },
      });
      expect(mocks.job.queue).toHaveBeenCalledWith({
        name: JobName.SharedSpaceIdentityReconciliation,
        data: { spaceId },
      });
    });

    it('does not queue the next page when the space is disabled before queueing the next page', async () => {
      const spaceId = newUuid();
      const enabled = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true });
      const disabled = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: false });
      mocks.sharedSpace.getById.mockResolvedValueOnce(enabled).mockResolvedValueOnce(disabled);
      mocks.sharedSpace.getAssetIdsInSpacePage.mockResolvedValueOnce([
        { assetId: 'a1' },
        { assetId: 'a2' },
        { assetId: 'a3' },
      ]);
      const processSpy = vi.spyOn(sut as any, 'processSpaceFaceMatch').mockResolvedValue([]);

      const result = await sut.handleSharedSpaceFaceMatchPage({ spaceId, batchSize: 2 });

      expect(result).toBe(JobStatus.Success);
      expect(processSpy).toHaveBeenCalledTimes(2);
      expect(mocks.job.queue).not.toHaveBeenCalledWith(
        expect.objectContaining({ name: JobName.SharedSpaceFaceMatchPage }),
      );
      expect(mocks.job.queue).not.toHaveBeenCalledWith(
        expect.objectContaining({ name: JobName.SharedSpacePersonDedup }),
      );
      expect(mocks.job.queue).not.toHaveBeenCalledWith(
        expect.objectContaining({ name: JobName.SharedSpaceIdentityReconciliation }),
      );
    });

    it('does not queue the next page when the space is deleted before queueing the next page', async () => {
      const spaceId = newUuid();
      const enabled = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true });
      mocks.sharedSpace.getById.mockResolvedValueOnce(enabled).mockResolvedValueOnce(void 0);
      mocks.sharedSpace.getAssetIdsInSpacePage.mockResolvedValueOnce([
        { assetId: 'a1' },
        { assetId: 'a2' },
        { assetId: 'a3' },
      ]);
      const processSpy = vi.spyOn(sut as any, 'processSpaceFaceMatch').mockResolvedValue([]);

      const result = await sut.handleSharedSpaceFaceMatchPage({ spaceId, batchSize: 2 });

      expect(result).toBe(JobStatus.Success);
      expect(processSpy).toHaveBeenCalledTimes(2);
      expect(mocks.job.queue).not.toHaveBeenCalledWith(
        expect.objectContaining({ name: JobName.SharedSpaceFaceMatchPage }),
      );
      expect(mocks.job.queue).not.toHaveBeenCalledWith(
        expect.objectContaining({ name: JobName.SharedSpacePersonDedup }),
      );
      expect(mocks.job.queue).not.toHaveBeenCalledWith(
        expect.objectContaining({ name: JobName.SharedSpaceIdentityReconciliation }),
      );
    });
  });

  describe('getSpacePeople', () => {
    it('should require membership', async () => {
      mocks.sharedSpace.getMember.mockResolvedValue(void 0);

      await expect(sut.getSpacePeople(factory.auth(), 'space-1')).rejects.toThrow('Not a member');
    });

    it('should return empty array when faceRecognitionEnabled is false', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const space = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: false });

      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Viewer }));
      mocks.sharedSpace.getById.mockResolvedValue(space);

      const result = await sut.getSpacePeople(auth, spaceId);

      expect(result).toEqual([]);
    });

    it('should return enriched person list with face count, asset count, and alias', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const personId = newUuid();
      const space = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true });
      const person = factory.sharedSpacePerson({
        id: personId,
        spaceId,
        name: 'Alice',
      });

      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Viewer }));
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getPersonsBySpaceId.mockResolvedValue([{ ...person, faceCount: 5, assetCount: 3 }]);
      mocks.sharedSpace.getAliasesBySpaceAndUser.mockResolvedValue([
        factory.sharedSpacePersonAlias({ personId, userId: auth.user.id, alias: 'My Alice' }),
      ]);

      const result = await sut.getSpacePeople(auth, spaceId);

      expect(result).toHaveLength(1);
      expect(result[0].id).toBe(personId);
      expect(result[0].name).toBe('Alice');
      expect(result[0].faceCount).toBe(5);
      expect(result[0].assetCount).toBe(3);
      expect(result[0].alias).toBe('My Alice');
      expect(result[0].type).toBe('person');
    });

    it('should preserve repository order for named people and unnamed asset counts', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const person1 = factory.sharedSpacePerson({
        id: newUuid(),
        spaceId,
        name: 'Alice',
      });
      const person2 = factory.sharedSpacePerson({
        id: newUuid(),
        spaceId,
        name: '',
      });
      const person3 = factory.sharedSpacePerson({
        id: newUuid(),
        spaceId,
        name: '',
      });
      const space = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true });

      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Viewer }));
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getPersonsBySpaceId.mockResolvedValue([
        {
          ...person1,
          faceCount: 1,
          assetCount: 2,
        },
        {
          ...person2,
          faceCount: 1,
          assetCount: 10,
        },
        {
          ...person3,
          faceCount: 1,
          assetCount: 5,
        },
      ]);
      mocks.sharedSpace.getAliasesBySpaceAndUser.mockResolvedValue([]);

      const result = await sut.getSpacePeople(auth, spaceId);

      expect(result).toHaveLength(3);
      expect(result.map((person) => person.id)).toEqual([person1.id, person2.id, person3.id]);
      expect(result.map((person) => person.assetCount)).toEqual([2, 10, 5]);
    });

    it('should exclude people without thumbnails', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const space = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true });
      const personWithThumb = factory.sharedSpacePerson({
        id: newUuid(),
        spaceId,
        name: 'Has Thumb',
      });

      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Viewer }));
      mocks.sharedSpace.getById.mockResolvedValue(space);
      // SQL already filters out persons without thumbnails
      mocks.sharedSpace.getPersonsBySpaceId.mockResolvedValue([
        {
          ...personWithThumb,
          faceCount: 1,
          assetCount: 1,
        },
      ]);
      mocks.sharedSpace.getAliasesBySpaceAndUser.mockResolvedValue([]);

      const result = await sut.getSpacePeople(auth, spaceId);

      expect(result).toHaveLength(1);
      expect(result[0].name).toBe('Has Thumb');
      expect(mocks.sharedSpace.getPersonsBySpaceId).toHaveBeenCalledWith(spaceId, {
        viewerUserId: auth.user.id,
        withHidden: false,
        petsEnabled: true,
        minimumFaceCount: 3,
        limit: undefined,
        offset: undefined,
        named: undefined,
        takenAfter: undefined,
        takenBefore: undefined,
      });
    });

    it('should filter out pets when petsEnabled is false', async () => {
      const spaceId = newUuid();
      const space = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true, petsEnabled: false });
      const humanPerson = factory.sharedSpacePerson({ spaceId, type: 'person' });

      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Viewer }));
      mocks.sharedSpace.getById.mockResolvedValue(space);
      // SQL already filters out pets when petsEnabled is false
      mocks.sharedSpace.getPersonsBySpaceId.mockResolvedValue([{ ...humanPerson, faceCount: 1, assetCount: 1 }]);
      mocks.sharedSpace.getAliasesBySpaceAndUser.mockResolvedValue([]);

      const result = await sut.getSpacePeople(factory.auth(), spaceId);

      expect(result).toHaveLength(1);
      expect(result[0].type).toBe('person');
      expect(mocks.sharedSpace.getPersonsBySpaceId).toHaveBeenCalledWith(spaceId, {
        viewerUserId: expect.any(String),
        withHidden: false,
        petsEnabled: false,
        minimumFaceCount: 3,
        limit: undefined,
        offset: undefined,
        named: undefined,
        takenAfter: undefined,
        takenBefore: undefined,
      });
    });

    it('should exclude hidden persons', async () => {
      const spaceId = newUuid();
      const space = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true });
      const visiblePerson = factory.sharedSpacePerson({ spaceId, isHidden: false, name: 'Visible' });

      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Viewer }));
      mocks.sharedSpace.getById.mockResolvedValue(space);
      // SQL already filters out hidden persons
      mocks.sharedSpace.getPersonsBySpaceId.mockResolvedValue([{ ...visiblePerson, faceCount: 1, assetCount: 1 }]);
      mocks.sharedSpace.getAliasesBySpaceAndUser.mockResolvedValue([]);

      const result = await sut.getSpacePeople(factory.auth(), spaceId);

      expect(result).toHaveLength(1);
      expect(result[0].name).toBe('Visible');
      expect(mocks.sharedSpace.getPersonsBySpaceId).toHaveBeenCalledWith(spaceId, {
        viewerUserId: expect.any(String),
        withHidden: false,
        petsEnabled: true,
        minimumFaceCount: 3,
        limit: undefined,
        offset: undefined,
        named: undefined,
        takenAfter: undefined,
        takenBefore: undefined,
      });
    });

    it('should include pets when petsEnabled is true', async () => {
      const spaceId = newUuid();
      const space = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true, petsEnabled: true });
      const humanPerson = factory.sharedSpacePerson({ spaceId, type: 'person' });
      const petPerson = factory.sharedSpacePerson({ spaceId, type: 'pet' });

      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Viewer }));
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getPersonsBySpaceId.mockResolvedValue([
        { ...humanPerson, faceCount: 1, assetCount: 1 },
        { ...petPerson, faceCount: 1, assetCount: 1 },
      ]);
      mocks.sharedSpace.getAliasesBySpaceAndUser.mockResolvedValue([]);

      const result = await sut.getSpacePeople(factory.auth(), spaceId);

      expect(result).toHaveLength(2);
      expect(result.map((r) => r.type)).toEqual(expect.arrayContaining(['person', 'pet']));
      expect(mocks.sharedSpace.getPersonsBySpaceId).toHaveBeenCalledWith(spaceId, {
        viewerUserId: expect.any(String),
        withHidden: false,
        petsEnabled: true,
        minimumFaceCount: 3,
        limit: undefined,
        offset: undefined,
        named: undefined,
        takenAfter: undefined,
        takenBefore: undefined,
      });
    });

    it('should filter people by temporal range', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const space = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true });
      const person = factory.sharedSpacePerson({
        id: newUuid(),
        spaceId,
        name: 'Temporal Person',
      });
      const takenAfter = new Date('2025-01-01');
      const takenBefore = new Date('2025-12-31');

      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Viewer }));
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getPersonsBySpaceId.mockResolvedValue([
        {
          ...person,
          faceCount: 3,
          assetCount: 2,
        },
      ]);
      mocks.sharedSpace.getAliasesBySpaceAndUser.mockResolvedValue([]);

      const result = await sut.getSpacePeople(auth, spaceId, { takenAfter, takenBefore });

      expect(result).toHaveLength(1);
      expect(result[0].name).toBe('Temporal Person');
      expect(mocks.sharedSpace.getPersonsBySpaceId).toHaveBeenCalledWith(spaceId, {
        viewerUserId: auth.user.id,
        withHidden: false,
        petsEnabled: true,
        minimumFaceCount: 3,
        limit: undefined,
        offset: undefined,
        named: undefined,
        takenAfter,
        takenBefore,
      });
    });

    it('should return all people when no temporal params provided', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const space = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true });
      const person = factory.sharedSpacePerson({
        id: newUuid(),
        spaceId,
        name: 'All People',
      });

      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Viewer }));
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getPersonsBySpaceId.mockResolvedValue([
        {
          ...person,
          faceCount: 1,
          assetCount: 1,
        },
      ]);
      mocks.sharedSpace.getAliasesBySpaceAndUser.mockResolvedValue([]);

      const result = await sut.getSpacePeople(auth, spaceId);

      expect(result).toHaveLength(1);
      expect(mocks.sharedSpace.getPersonsBySpaceId).toHaveBeenCalledWith(spaceId, {
        viewerUserId: auth.user.id,
        withHidden: false,
        petsEnabled: true,
        minimumFaceCount: 3,
        limit: undefined,
        offset: undefined,
        named: undefined,
        takenAfter: undefined,
        takenBefore: undefined,
      });
    });

    it('should exclude person with zero face assets in date range', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const space = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true });
      const personInRange = factory.sharedSpacePerson({
        id: newUuid(),
        spaceId,
        name: 'In Range',
      });
      // The aggregated query naturally excludes persons with zero faces in range,
      // so only personInRange is returned by the repository
      const takenAfter = new Date('2025-06-01');

      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Viewer }));
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getPersonsBySpaceId.mockResolvedValue([
        {
          ...personInRange,
          faceCount: 1,
          assetCount: 1,
        },
      ]);
      mocks.sharedSpace.getAliasesBySpaceAndUser.mockResolvedValue([]);

      const result = await sut.getSpacePeople(auth, spaceId, { takenAfter });

      expect(result).toHaveLength(1);
      expect(result[0].name).toBe('In Range');
      expect(mocks.sharedSpace.getPersonsBySpaceId).toHaveBeenCalledWith(spaceId, {
        viewerUserId: auth.user.id,
        withHidden: false,
        petsEnabled: true,
        minimumFaceCount: 3,
        limit: undefined,
        offset: undefined,
        named: undefined,
        takenAfter,
        takenBefore: undefined,
      });
    });

    it('should not resolve private personal metadata when space person has no inherited name', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const personId = newUuid();
      const faceId = newUuid();
      const person = factory.sharedSpacePerson({
        id: personId,
        name: '',
        representativeFaceId: faceId,
      });
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Viewer }));
      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ faceRecognitionEnabled: true }));
      mocks.sharedSpace.getPersonsBySpaceId.mockResolvedValue([{ ...person, faceCount: 3, assetCount: 2 }]);
      mocks.sharedSpace.getAliasesBySpaceAndUser.mockResolvedValue([]);
      const result = await sut.getSpacePeople(auth, spaceId);
      expect(result).toHaveLength(1);
      expect(result[0].name).toBe('');
      expect(result[0].thumbnailPath).toBe('');
    });

    it('should use space person name as override when set', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const personId = newUuid();
      const faceId = newUuid();
      const person = factory.sharedSpacePerson({
        id: personId,
        name: 'Grandpa',
        representativeFaceId: faceId,
      });
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Viewer }));
      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ faceRecognitionEnabled: true }));
      mocks.sharedSpace.getPersonsBySpaceId.mockResolvedValue([{ ...person, faceCount: 3, assetCount: 2 }]);
      mocks.sharedSpace.getAliasesBySpaceAndUser.mockResolvedValue([]);
      const result = await sut.getSpacePeople(auth, spaceId);
      expect(result).toHaveLength(1);
      expect(result[0].name).toBe('Grandpa');
    });

    it('should exclude persons with no thumbnail from personal person', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const space = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true });

      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Viewer }));
      mocks.sharedSpace.getById.mockResolvedValue(space);
      // SQL already filters out persons without thumbnails
      mocks.sharedSpace.getPersonsBySpaceId.mockResolvedValue([]);
      mocks.sharedSpace.getAliasesBySpaceAndUser.mockResolvedValue([]);

      const result = await sut.getSpacePeople(auth, spaceId);

      expect(result).toHaveLength(0);
      expect(mocks.sharedSpace.getPersonsBySpaceId).toHaveBeenCalledWith(spaceId, {
        viewerUserId: auth.user.id,
        withHidden: false,
        petsEnabled: true,
        minimumFaceCount: 3,
        limit: undefined,
        offset: undefined,
        named: undefined,
        takenAfter: undefined,
        takenBefore: undefined,
      });
    });

    it('should exclude persons with null personal thumbnail (no linked personal person)', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const space = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true });

      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Viewer }));
      mocks.sharedSpace.getById.mockResolvedValue(space);
      // SQL already filters out persons with null thumbnails
      mocks.sharedSpace.getPersonsBySpaceId.mockResolvedValue([]);
      mocks.sharedSpace.getAliasesBySpaceAndUser.mockResolvedValue([]);

      const result = await sut.getSpacePeople(auth, spaceId);

      expect(result).toHaveLength(0);
      expect(mocks.sharedSpace.getPersonsBySpaceId).toHaveBeenCalledWith(spaceId, {
        viewerUserId: auth.user.id,
        withHidden: false,
        petsEnabled: true,
        minimumFaceCount: 3,
        limit: undefined,
        offset: undefined,
        named: undefined,
        takenAfter: undefined,
        takenBefore: undefined,
      });
    });

    it('should use space person name override even when personal person has no name', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const personId = newUuid();
      const faceId = newUuid();
      const person = factory.sharedSpacePerson({
        id: personId,
        name: 'Custom Name',
        representativeFaceId: faceId,
      });
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Viewer }));
      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ faceRecognitionEnabled: true }));
      mocks.sharedSpace.getPersonsBySpaceId.mockResolvedValue([{ ...person, faceCount: 1, assetCount: 1 }]);
      mocks.sharedSpace.getAliasesBySpaceAndUser.mockResolvedValue([]);
      const result = await sut.getSpacePeople(auth, spaceId);
      expect(result).toHaveLength(1);
      expect(result[0].name).toBe('Custom Name');
    });

    it('should include hidden persons when withHidden is true', async () => {
      const spaceId = newUuid();
      const space = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true });
      const hiddenPerson = factory.sharedSpacePerson({ spaceId, isHidden: true });

      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ spaceId }));
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getPersonsBySpaceId.mockResolvedValue([{ ...hiddenPerson, faceCount: 1, assetCount: 1 }]);
      mocks.sharedSpace.getAliasesBySpaceAndUser.mockResolvedValue([]);

      const result = await sut.getSpacePeople(factory.auth(), spaceId, { withHidden: true });

      expect(result).toHaveLength(1);
      expect(mocks.sharedSpace.getPersonsBySpaceId).toHaveBeenCalledWith(spaceId, {
        viewerUserId: expect.any(String),
        withHidden: true,
        petsEnabled: true,
        minimumFaceCount: 3,
        limit: undefined,
        offset: undefined,
        named: undefined,
        takenAfter: undefined,
        takenBefore: undefined,
      });
    });

    it('should exclude hidden persons by default', async () => {
      const spaceId = newUuid();
      const space = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true });

      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ spaceId }));
      mocks.sharedSpace.getById.mockResolvedValue(space);
      // SQL already filters out hidden persons with withHidden: false
      mocks.sharedSpace.getPersonsBySpaceId.mockResolvedValue([]);
      mocks.sharedSpace.getAliasesBySpaceAndUser.mockResolvedValue([]);

      const result = await sut.getSpacePeople(factory.auth(), spaceId);

      expect(result).toHaveLength(0);
      expect(mocks.sharedSpace.getPersonsBySpaceId).toHaveBeenCalledWith(spaceId, {
        viewerUserId: expect.any(String),
        withHidden: false,
        petsEnabled: true,
        minimumFaceCount: 3,
        limit: undefined,
        offset: undefined,
        named: undefined,
        takenAfter: undefined,
        takenBefore: undefined,
      });
    });

    it('should pass limit to repository', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const space = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true });

      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Viewer }));
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getPersonsBySpaceId.mockResolvedValue([]);
      mocks.sharedSpace.getAliasesBySpaceAndUser.mockResolvedValue([]);

      await sut.getSpacePeople(auth, spaceId, { limit: 10 });

      expect(mocks.sharedSpace.getPersonsBySpaceId).toHaveBeenCalledWith(spaceId, {
        viewerUserId: auth.user.id,
        withHidden: false,
        petsEnabled: true,
        minimumFaceCount: 3,
        limit: 10,
        offset: undefined,
        named: undefined,
        takenAfter: undefined,
        takenBefore: undefined,
      });
    });

    it('should pass name search to repository', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const space = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true });

      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Viewer }));
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getPersonsBySpaceId.mockResolvedValue([]);
      mocks.sharedSpace.getAliasesBySpaceAndUser.mockResolvedValue([]);

      await sut.getSpacePeople(auth, spaceId, { name: 'Ali', limit: 5 } as never);

      expect(mocks.sharedSpace.getPersonsBySpaceId).toHaveBeenCalledWith(spaceId, {
        viewerUserId: auth.user.id,
        withHidden: false,
        petsEnabled: true,
        minimumFaceCount: 3,
        limit: 5,
        offset: undefined,
        named: undefined,
        name: 'Ali',
        takenAfter: undefined,
        takenBefore: undefined,
      });
    });

    it('should return integer counts from denormalized columns', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const person = factory.sharedSpacePerson({ spaceId });
      const space = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true });

      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Viewer }));
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getPersonsBySpaceId.mockResolvedValue([{ ...person, faceCount: 5, assetCount: 3 }]);
      mocks.sharedSpace.getAliasesBySpaceAndUser.mockResolvedValue([]);

      const result = await sut.getSpacePeople(auth, spaceId);

      expect(result[0].faceCount).toBe(5);
      expect(result[0].assetCount).toBe(3);
      expect(typeof result[0].faceCount).toBe('number');
      expect(typeof result[0].assetCount).toBe('number');
    });

    it('should skip alias lookup when no persons returned', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const space = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true });

      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Viewer }));
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getPersonsBySpaceId.mockResolvedValue([]);

      const result = await sut.getSpacePeople(auth, spaceId);

      expect(result).toEqual([]);
      expect(mocks.sharedSpace.getAliasesBySpaceAndUser).not.toHaveBeenCalled();
    });

    it('should pass combined options for hidden, temporal, and limit', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const space = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true, petsEnabled: false });
      const takenAfter = new Date('2025-06-01');

      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Viewer }));
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getPersonsBySpaceId.mockResolvedValue([]);
      mocks.sharedSpace.getAliasesBySpaceAndUser.mockResolvedValue([]);

      await sut.getSpacePeople(auth, spaceId, { withHidden: true, takenAfter, limit: 5 });

      expect(mocks.sharedSpace.getPersonsBySpaceId).toHaveBeenCalledWith(spaceId, {
        viewerUserId: auth.user.id,
        withHidden: true,
        petsEnabled: false,
        minimumFaceCount: 3,
        limit: 5,
        offset: undefined,
        named: undefined,
        takenAfter,
        takenBefore: undefined,
      });
    });

    it('should pass limit and offset to repository', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const space = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true });

      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Viewer }));
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getPersonsBySpaceId.mockResolvedValue([]);
      mocks.sharedSpace.getAliasesBySpaceAndUser.mockResolvedValue([]);

      await sut.getSpacePeople(auth, spaceId, { limit: 50, offset: 10 });

      expect(mocks.sharedSpace.getPersonsBySpaceId).toHaveBeenCalledWith(spaceId, {
        viewerUserId: auth.user.id,
        withHidden: false,
        petsEnabled: true,
        minimumFaceCount: 3,
        limit: 50,
        offset: 10,
        named: undefined,
        takenAfter: undefined,
        takenBefore: undefined,
      });
    });

    it('should pass named: true to repository', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const space = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true });

      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Viewer }));
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getPersonsBySpaceId.mockResolvedValue([]);
      mocks.sharedSpace.getAliasesBySpaceAndUser.mockResolvedValue([]);

      await sut.getSpacePeople(auth, spaceId, { named: true });

      expect(mocks.sharedSpace.getPersonsBySpaceId).toHaveBeenCalledWith(spaceId, {
        viewerUserId: auth.user.id,
        withHidden: false,
        petsEnabled: true,
        minimumFaceCount: 3,
        limit: undefined,
        offset: undefined,
        named: true,
        takenAfter: undefined,
        takenBefore: undefined,
      });
    });

    it('should support named and withHidden combined', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const space = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true });

      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Viewer }));
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getPersonsBySpaceId.mockResolvedValue([]);
      mocks.sharedSpace.getAliasesBySpaceAndUser.mockResolvedValue([]);

      await sut.getSpacePeople(auth, spaceId, { named: true, withHidden: true });

      expect(mocks.sharedSpace.getPersonsBySpaceId).toHaveBeenCalledWith(spaceId, {
        viewerUserId: auth.user.id,
        withHidden: true,
        petsEnabled: true,
        minimumFaceCount: 3,
        limit: undefined,
        offset: undefined,
        named: true,
        takenAfter: undefined,
        takenBefore: undefined,
      });
    });

    it('should return empty array when offset exceeds total', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const space = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true });

      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Viewer }));
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getPersonsBySpaceId.mockResolvedValue([]);
      mocks.sharedSpace.getAliasesBySpaceAndUser.mockResolvedValue([]);

      const result = await sut.getSpacePeople(auth, spaceId, { offset: 9999 });

      expect(result).toEqual([]);
    });

    it('passes a non-empty type filter through to the repository (S26)', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const space = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true, petsEnabled: true });

      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Viewer }));
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getPersonsBySpaceId.mockResolvedValue([]);
      mocks.sharedSpace.getAliasesBySpaceAndUser.mockResolvedValue([]);

      await sut.getSpacePeople(auth, spaceId, { type: 'pet' });

      const [, options] = mocks.sharedSpace.getPersonsBySpaceId.mock.calls.at(-1)!;
      expect(options.type).toBe('pet');
      expect(mocks.sharedSpace.getPersonsBySpaceId).toHaveBeenCalledWith(spaceId, {
        viewerUserId: auth.user.id,
        withHidden: false,
        petsEnabled: true,
        minimumFaceCount: 3,
        limit: undefined,
        offset: undefined,
        named: undefined,
        takenAfter: undefined,
        takenBefore: undefined,
        type: 'pet',
      });
    });

    it('short-circuits to an empty list when face recognition is disabled, regardless of type (S28)', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const space = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: false });

      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Viewer }));
      mocks.sharedSpace.getById.mockResolvedValue(space);

      const result = await sut.getSpacePeople(auth, spaceId, { type: 'pet' });

      expect(result).toEqual([]);
      expect(mocks.sharedSpace.getPersonsBySpaceId).not.toHaveBeenCalled();
    });

    it('requires membership before applying a type filter (S29)', async () => {
      mocks.sharedSpace.getMember.mockResolvedValue(void 0);

      await expect(sut.getSpacePeople(factory.auth(), 'space-1', { type: 'pet' })).rejects.toThrow('Not a member');

      expect(mocks.sharedSpace.getById).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.getPersonsBySpaceId).not.toHaveBeenCalled();
    });
  });

  describe('getSpacePeopleStatistics', () => {
    it('should return exact totals and detected faces for space people', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const space = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true, petsEnabled: false });
      const takenAfter = new Date('2025-06-01');

      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Viewer }));
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.countPersonsBySpaceId.mockResolvedValue({
        total: 152,
        hidden: 3,
        detectedFaceCount: 1201,
      } as any);

      const result = await sut.getSpacePeopleStatistics(auth, spaceId, {
        name: 'Ali',
        takenAfter,
        limit: 10,
        offset: 20,
      } as never);

      expect(result).toEqual({ total: 152, hidden: 3, detectedFaceCount: 1201 });
      expect(mocks.sharedSpace.countPersonsBySpaceId).toHaveBeenCalledWith(spaceId, {
        petsEnabled: false,
        minimumFaceCount: 3,
        named: undefined,
        name: 'Ali',
        takenAfter,
        takenBefore: undefined,
      });
    });

    it('returns zero overview statistics when face recognition is disabled for the space', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();

      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Viewer }));
      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: false }));

      await expect(sut.getSpacePeopleStatistics(auth, spaceId)).resolves.toEqual({
        total: 0,
        hidden: 0,
        detectedFaceCount: 0,
      });

      expect(mocks.sharedSpace.countPersonsBySpaceId).not.toHaveBeenCalled();
    });

    it('rejects non-members before reading shared-space overview statistics', async () => {
      mocks.sharedSpace.getMember.mockResolvedValue(void 0);

      await expect(sut.getSpacePeopleStatistics(factory.auth(), 'space-1')).rejects.toThrow('Not a member');

      expect(mocks.sharedSpace.getById).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.countPersonsBySpaceId).not.toHaveBeenCalled();
    });

    it('passes a non-empty type filter through to the repository (S27)', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const space = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true, petsEnabled: true });

      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Viewer }));
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.countPersonsBySpaceId.mockResolvedValue({
        total: 1,
        hidden: 0,
        detectedFaceCount: 2,
      } as any);

      await sut.getSpacePeopleStatistics(auth, spaceId, { type: 'pet' });

      const [, options] = mocks.sharedSpace.countPersonsBySpaceId.mock.calls.at(-1)!;
      expect((options as { type?: string }).type).toBe('pet');
      expect(mocks.sharedSpace.countPersonsBySpaceId).toHaveBeenCalledWith(spaceId, {
        petsEnabled: true,
        minimumFaceCount: 3,
        named: undefined,
        name: undefined,
        takenAfter: undefined,
        takenBefore: undefined,
        type: 'pet',
      });
    });

    it('short-circuits to zero statistics when face recognition is disabled, regardless of type (S28)', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();

      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Viewer }));
      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: false }));

      await expect(sut.getSpacePeopleStatistics(auth, spaceId, { type: 'pet' })).resolves.toEqual({
        total: 0,
        hidden: 0,
        detectedFaceCount: 0,
      });

      expect(mocks.sharedSpace.countPersonsBySpaceId).not.toHaveBeenCalled();
    });

    it('requires membership before applying a type filter (S29)', async () => {
      mocks.sharedSpace.getMember.mockResolvedValue(void 0);

      await expect(sut.getSpacePeopleStatistics(factory.auth(), 'space-1', { type: 'pet' })).rejects.toThrow(
        'Not a member',
      );

      expect(mocks.sharedSpace.getById).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.countPersonsBySpaceId).not.toHaveBeenCalled();
    });
  });

  describe('getSpacePeopleFaceStatistics', () => {
    it('should return detailed face counts for space people', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const space = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true, petsEnabled: false });
      const takenAfter = new Date('2025-06-01');
      const takenBefore = new Date('2025-07-01');

      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Viewer }));
      mocks.sharedSpace.getById.mockResolvedValue(space);
      (mocks.sharedSpace as any).getPeopleFaceStatisticsBySpaceId.mockResolvedValue({
        detectedFaceCount: 1201,
        assignedVisibleFaceCount: 1100,
        namedVisiblePersonCount: 152,
        assignedHiddenFaceCount: 75,
        unassignedFaceCount: 26,
      });

      const result = await sut.getSpacePeopleFaceStatistics(auth, spaceId, {
        named: true,
        name: 'Ali',
        takenAfter,
        takenBefore,
        limit: 10,
        offset: 20,
      } as never);

      expect(result).toEqual({
        detectedFaceCount: 1201,
        assignedVisibleFaceCount: 1100,
        namedVisiblePersonCount: 152,
        assignedHiddenFaceCount: 75,
        unassignedFaceCount: 26,
      });
      expect((mocks.sharedSpace as any).getPeopleFaceStatisticsBySpaceId).toHaveBeenCalledWith(spaceId, {
        petsEnabled: false,
        minimumFaceCount: 3,
        named: true,
        name: 'Ali',
        takenAfter,
        takenBefore,
      });
    });

    it('returns zero detailed face statistics when face recognition is disabled for the space', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();

      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Viewer }));
      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: false }));

      await expect(sut.getSpacePeopleFaceStatistics(auth, spaceId)).resolves.toEqual({
        detectedFaceCount: 0,
        assignedVisibleFaceCount: 0,
        namedVisiblePersonCount: 0,
        assignedHiddenFaceCount: 0,
        unassignedFaceCount: 0,
      });

      expect((mocks.sharedSpace as any).getPeopleFaceStatisticsBySpaceId).not.toHaveBeenCalled();
    });

    it('rejects non-members before reading shared-space detailed face statistics', async () => {
      mocks.sharedSpace.getMember.mockResolvedValue(void 0);

      await expect(sut.getSpacePeopleFaceStatistics(factory.auth(), 'space-1')).rejects.toThrow('Not a member');

      expect(mocks.sharedSpace.getById).not.toHaveBeenCalled();
      expect((mocks.sharedSpace as any).getPeopleFaceStatisticsBySpaceId).not.toHaveBeenCalled();
    });

    it('leaves the space face statistics unchanged by the type filter (S32)', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const space = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true, petsEnabled: true });

      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Viewer }));
      mocks.sharedSpace.getById.mockResolvedValue(space);
      (mocks.sharedSpace as any).getPeopleFaceStatisticsBySpaceId.mockResolvedValue({
        detectedFaceCount: 1201,
        assignedVisibleFaceCount: 1100,
        namedVisiblePersonCount: 152,
        assignedHiddenFaceCount: 75,
        unassignedFaceCount: 26,
      });

      const unfiltered = await sut.getSpacePeopleFaceStatistics(auth, spaceId, {});
      const filtered = await sut.getSpacePeopleFaceStatistics(auth, spaceId, { type: 'pet' });

      expect(filtered).toEqual(unfiltered);

      const mockFn = (mocks.sharedSpace as any).getPeopleFaceStatisticsBySpaceId;
      const [, unfilteredOptions] = mockFn.mock.calls.at(-2)!;
      const [, filteredOptions] = mockFn.mock.calls.at(-1)!;
      // getPeopleFaceStatisticsBySpaceId takes no `type` option — the DTO's `type` field must not
      // leak into the call, and the two calls' options must be identical regardless of the filter.
      expect(filteredOptions).toEqual(unfilteredOptions);
      expect(filteredOptions.type).toBeUndefined();
    });
  });

  describe('getSpacePersonStatistics', () => {
    it('returns space person asset and face statistics for a member', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const personId = newUuid();
      const space = factory.sharedSpace({ id: spaceId, petsEnabled: true });
      const person = factory.sharedSpacePerson({ id: personId, spaceId, type: 'person' });

      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ spaceId }));
      mocks.sharedSpace.getPersonById.mockResolvedValue(person);
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getSpacePersonStatistics.mockResolvedValue({ assets: 5, faces: 8 });

      await expect(sut.getSpacePersonStatistics(auth, spaceId, personId)).resolves.toEqual({ assets: 5, faces: 8 });
      expect(mocks.sharedSpace.getSpacePersonStatistics).toHaveBeenCalledWith(spaceId, personId);
    });

    it('rejects non-members before reading statistics', async () => {
      mocks.sharedSpace.getMember.mockResolvedValue(void 0);

      await expect(sut.getSpacePersonStatistics(factory.auth(), 'space-1', 'person-1')).rejects.toThrow('Not a member');
      expect(mocks.sharedSpace.getSpacePersonStatistics).not.toHaveBeenCalled();
    });

    it('rejects a person from another space before reading statistics', async () => {
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ spaceId: 'space-1' }));
      mocks.sharedSpace.getPersonById.mockResolvedValue(
        factory.sharedSpacePerson({ id: 'person-1', spaceId: 'space-2' }),
      );

      await expect(sut.getSpacePersonStatistics(factory.auth(), 'space-1', 'person-1')).rejects.toThrow(
        'Person not found',
      );
      expect(mocks.sharedSpace.getSpacePersonStatistics).not.toHaveBeenCalled();
    });

    it('rejects pet statistics when pets are disabled for the space', async () => {
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ spaceId: 'space-1' }));
      mocks.sharedSpace.getPersonById.mockResolvedValue(
        factory.sharedSpacePerson({ id: 'pet-1', spaceId: 'space-1', type: 'pet' }),
      );
      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: 'space-1', petsEnabled: false }));

      await expect(sut.getSpacePersonStatistics(factory.auth(), 'space-1', 'pet-1')).rejects.toThrow(
        'Person not found',
      );
      expect(mocks.sharedSpace.getSpacePersonStatistics).not.toHaveBeenCalled();
    });
  });

  describe('getSpacePerson', () => {
    it('should require membership', async () => {
      mocks.sharedSpace.getMember.mockResolvedValue(void 0);

      await expect(sut.getSpacePerson(factory.auth(), 'space-1', 'person-1')).rejects.toThrow('Not a member');
    });

    it('should throw when person not found', async () => {
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Viewer }));
      mocks.sharedSpace.getPersonById.mockResolvedValue(void 0);

      await expect(sut.getSpacePerson(factory.auth(), 'space-1', 'person-1')).rejects.toThrow('Person not found');
    });

    it('should throw when person belongs to different space', async () => {
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Viewer }));
      mocks.sharedSpace.getPersonById.mockResolvedValue(factory.sharedSpacePerson({ spaceId: 'other-space' }));

      await expect(sut.getSpacePerson(factory.auth(), 'space-1', 'person-1')).rejects.toThrow('Person not found');
    });

    it('should return enriched person', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const personId = newUuid();
      const person = factory.sharedSpacePerson({ id: personId, spaceId, name: 'Bob' });
      const space = factory.sharedSpace({ id: spaceId });

      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Viewer }));
      mocks.sharedSpace.getPersonById.mockResolvedValue({
        ...person,
        faceCount: 10,
        assetCount: 7,
      });
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getAlias.mockResolvedValue(void 0);

      const result = await sut.getSpacePerson(auth, spaceId, personId);

      expect(result.id).toBe(personId);
      expect(result.name).toBe('Bob');
      expect(result.faceCount).toBe(10);
      expect(result.assetCount).toBe(7);
      expect(result.alias).toBeNull();
    });

    it('should not resolve private personal name when no space-scoped name exists', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const personId = newUuid();
      const person = factory.sharedSpacePerson({ id: personId, spaceId, name: '' });
      const space = factory.sharedSpace({ id: spaceId });
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Viewer }));
      mocks.sharedSpace.getPersonById.mockResolvedValue({
        ...person,
      });
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getAlias.mockResolvedValue(void 0);

      const result = await sut.getSpacePerson(auth, spaceId, personId);

      expect(result.name).toBe('');
    });

    it('should not return private personal birth date', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const personId = newUuid();
      const person = factory.sharedSpacePerson({ id: personId, spaceId, birthDate: null });
      const space = factory.sharedSpace({ id: spaceId });

      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Viewer }));
      mocks.sharedSpace.getPersonById.mockResolvedValue({
        ...person,
      });
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getAlias.mockResolvedValue(void 0);

      const result = await sut.getSpacePerson(auth, spaceId, personId);

      expect(result.birthDate).toBeNull();
    });

    it('should read counts from person row without separate queries', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const personId = newUuid();
      const person = factory.sharedSpacePerson({ id: personId, spaceId, name: 'Counted' });
      const space = factory.sharedSpace({ id: spaceId });

      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Viewer }));
      mocks.sharedSpace.getPersonById.mockResolvedValue({
        ...person,
        faceCount: 5,
        assetCount: 3,
      });
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getAlias.mockResolvedValue(void 0);

      const result = await sut.getSpacePerson(auth, spaceId, personId);

      expect(result.faceCount).toBe(5);
      expect(result.assetCount).toBe(3);
    });

    it('should reject access to pet person when petsEnabled is false', async () => {
      const spaceId = newUuid();
      const personId = newUuid();
      const space = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true, petsEnabled: false });
      const person = factory.sharedSpacePerson({ id: personId, spaceId, type: 'pet' });

      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ spaceId }));
      mocks.sharedSpace.getPersonById.mockResolvedValue({
        ...person,
      });
      mocks.sharedSpace.getById.mockResolvedValue(space);

      await expect(sut.getSpacePerson(factory.auth(), spaceId, personId)).rejects.toThrow('Person not found');
    });
  });

  describe('getSpacePersonThumbnail', () => {
    it('should require membership', async () => {
      mocks.sharedSpace.getMember.mockResolvedValue(void 0);

      await expect(sut.getSpacePersonThumbnail(factory.auth(), 'space-1', 'person-1')).rejects.toThrow('Not a member');
    });

    it('should throw NotFoundException when person not found', async () => {
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Viewer }));
      mocks.sharedSpace.getPersonById.mockResolvedValue(void 0);

      await expect(sut.getSpacePersonThumbnail(factory.auth(), 'space-1', 'person-1')).rejects.toThrow('Not Found');
    });

    it('should reuse an accessible linked personal thumbnail before cropping a space face', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const personId = newUuid();
      const identityId = newUuid();
      const representativeFaceId = newUuid();
      const person = factory.sharedSpacePerson({ id: personId, spaceId, identityId, representativeFaceId });

      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Viewer }));
      mocks.sharedSpace.getPersonById.mockResolvedValue(person);
      mocks.sharedSpace.getPersonalThumbnailForSpacePerson.mockResolvedValue({
        personId: newUuid(),
        thumbnailPath: '/path/to/global-person-thumbnail.jpeg',
      });

      await expect(sut.getSpacePersonThumbnail(auth, spaceId, personId)).resolves.toEqual(
        new ImmichFileResponse({
          path: '/path/to/global-person-thumbnail.jpeg',
          contentType: 'image/jpeg',
          cacheControl: CacheControl.PrivateWithoutCache,
        }),
      );
      expect(mocks.sharedSpace.getPersonalThumbnailForSpacePerson).toHaveBeenCalledWith({
        userId: auth.user.id,
        spaceId,
        identityId,
      });
      expect(mocks.sharedSpace.isFaceInSpace).not.toHaveBeenCalled();
      expect(mocks.person.getFaceById).not.toHaveBeenCalled();
      expect(mocks.media.generateThumbnail).not.toHaveBeenCalled();
    });

    it('should serve a manual space representative face before a personal thumbnail', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const personId = newUuid();
      const identityId = newUuid();
      const faceId = newUuid();
      const assetId = newUuid();
      const face = {
        id: faceId,
        assetId,
        boundingBoxX1: 100,
        boundingBoxY1: 100,
        boundingBoxX2: 200,
        boundingBoxY2: 200,
        imageWidth: 500,
        imageHeight: 500,
      } as any;
      const person = factory.sharedSpacePerson({
        id: personId,
        spaceId,
        identityId,
        representativeFaceId: faceId,
        representativeFaceSource: 'manual',
      });
      const cleanup = vi.fn();
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Viewer }));
      mocks.sharedSpace.getPersonById.mockResolvedValue(person);
      (mocks.sharedSpace as any).getSpaceRepresentativeFaceForUpdate = vi.fn().mockResolvedValue(face);
      mocks.asset.getForThumbnail.mockResolvedValue({ path: '/preview.jpg' } as any);
      mocks.sharedSpace.getPersonalThumbnailForSpacePerson.mockResolvedValue({
        personId: newUuid(),
        thumbnailPath: '/personal.jpg',
      });
      vi.spyOn((sut as any).backendMedia, 'ensureLocalFile').mockResolvedValue({ localPath: '/preview.jpg', cleanup });
      mocks.media.decodeImage.mockResolvedValue({ width: 250, height: 250, [Symbol.dispose]: () => {} } as any);
      mocks.media.generateThumbnail.mockImplementation(async (_input, _options, output) => {
        await writeFile(output, Buffer.from('cropped-face'));
      });

      const result = await sut.getSpacePersonThumbnail(auth, spaceId, personId);

      expect((mocks.sharedSpace as any).getSpaceRepresentativeFaceForUpdate).toHaveBeenCalledWith({
        spaceId,
        personId,
        assetFaceId: faceId,
      });
      expect(mocks.sharedSpace.getPersonalThumbnailForSpacePerson).not.toHaveBeenCalled();
      expect(mocks.person.getFaceById).not.toHaveBeenCalled();
      expect(mocks.media.generateThumbnail).toHaveBeenCalled();
      expect(cleanup).toHaveBeenCalled();
      if (result instanceof ImmichStreamResponse) {
        result.stream.destroy();
      }
    });

    it('should serve a cropped thumbnail from the representative face asset preview', async () => {
      const spaceId = newUuid();
      const personId = newUuid();
      const faceId = newUuid();
      const assetId = newUuid();
      const person = factory.sharedSpacePerson({ id: personId, spaceId, representativeFaceId: faceId });
      const cleanup = vi.fn();
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Viewer }));
      mocks.sharedSpace.getPersonById.mockResolvedValue({
        ...person,
      });
      mocks.person.getFaceById.mockResolvedValue({
        id: faceId,
        assetId,
        boundingBoxX1: 100,
        boundingBoxY1: 100,
        boundingBoxX2: 300,
        boundingBoxY2: 300,
        imageWidth: 1000,
        imageHeight: 800,
        type: AssetType.Image,
      } as any);
      mocks.asset.getForThumbnail.mockResolvedValue({
        path: '/path/to/asset/preview.jpg',
      } as any);
      vi.spyOn((sut as any).backendMedia, 'ensureLocalFile').mockResolvedValue({
        localPath: '/tmp/preview.jpg',
        cleanup,
      });
      mocks.media.decodeImage.mockResolvedValue({ width: 500, height: 400, [Symbol.dispose]: () => {} } as any);
      mocks.media.generateThumbnail.mockImplementation(async (_input, _options, output) => {
        await writeFile(output, Buffer.from('cropped-face'));
      });

      const auth = factory.auth();
      const result = await sut.getSpacePersonThumbnail(auth, spaceId, personId);

      expect(result).toBeInstanceOf(ImmichStreamResponse);
      expect(mocks.sharedSpace.isFaceInSpace).toHaveBeenCalledWith(spaceId, faceId);
      expect(mocks.person.getFaceById).toHaveBeenCalledWith(faceId, { viewingUserId: auth.user.id });
      expect(mocks.asset.getForThumbnail).toHaveBeenCalledWith(assetId, AssetFileType.Preview, false);
      expect(mocks.media.generateThumbnail).toHaveBeenCalledWith(
        expect.objectContaining({ width: 500, height: 400 }),
        expect.objectContaining({
          format: ImageFormat.Jpeg,
          quality: expect.any(Number),
          size: FACE_THUMBNAIL_SIZE,
          edits: [
            expect.objectContaining({
              action: AssetEditAction.Crop,
              parameters: expect.objectContaining({
                x: expect.any(Number),
                y: expect.any(Number),
                width: expect.any(Number),
                height: expect.any(Number),
              }),
            }),
          ],
        }),
        expect.stringMatching(/thumbnail\.jpeg$/),
      );
      expect(cleanup).toHaveBeenCalled();
      if (result instanceof ImmichStreamResponse) {
        result.stream.destroy();
      }
    });

    it('should fall back to a centered crop when representative face dimensions are missing', async () => {
      const spaceId = newUuid();
      const personId = newUuid();
      const faceId = newUuid();
      const assetId = newUuid();
      const person = factory.sharedSpacePerson({ id: personId, spaceId, representativeFaceId: faceId });
      const cleanup = vi.fn();
      let thumbnailOptions: any;
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Viewer }));
      mocks.sharedSpace.getPersonById.mockResolvedValue({
        ...person,
      });
      mocks.person.getFaceById.mockResolvedValue({
        id: faceId,
        assetId,
        boundingBoxX1: 0,
        boundingBoxY1: 0,
        boundingBoxX2: 0,
        boundingBoxY2: 0,
        imageWidth: 0,
        imageHeight: 0,
        type: AssetType.Image,
      } as any);
      mocks.asset.getForThumbnail.mockResolvedValue({
        path: '/path/to/asset/preview.jpg',
      } as any);
      vi.spyOn((sut as any).backendMedia, 'ensureLocalFile').mockResolvedValue({
        localPath: '/tmp/preview.jpg',
        cleanup,
      });
      mocks.media.decodeImage.mockResolvedValue({ width: 640, height: 480, [Symbol.dispose]: () => {} } as any);
      mocks.media.generateThumbnail.mockImplementation(async (_input, options, output) => {
        thumbnailOptions = options;
        await writeFile(output, Buffer.from('cropped-face'));
      });

      const result = await sut.getSpacePersonThumbnail(factory.auth(), spaceId, personId);

      expect(thumbnailOptions.edits).toEqual([
        {
          action: AssetEditAction.Crop,
          parameters: { x: 80, y: 0, width: 480, height: 480 },
        },
      ]);
      expect(cleanup).toHaveBeenCalled();
      if (result instanceof ImmichStreamResponse) {
        result.stream.destroy();
      }
    });

    it('should throw NotFoundException when representative asset has no thumbnail', async () => {
      const spaceId = newUuid();
      const personId = newUuid();
      const faceId = newUuid();
      const assetId = newUuid();
      const person = factory.sharedSpacePerson({ id: personId, spaceId, representativeFaceId: faceId });
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Viewer }));
      mocks.sharedSpace.getPersonById.mockResolvedValue({
        ...person,
      });
      mocks.person.getFaceById.mockResolvedValue({
        id: faceId,
        assetId,
        boundingBoxX1: 100,
        boundingBoxY1: 100,
        boundingBoxX2: 300,
        boundingBoxY2: 300,
        imageWidth: 1000,
        imageHeight: 800,
      } as any);
      mocks.asset.getForThumbnail.mockResolvedValue({ path: null } as any);

      await expect(sut.getSpacePersonThumbnail(factory.auth(), spaceId, personId)).rejects.toThrow('Not Found');
      expect(mocks.asset.getForThumbnail).toHaveBeenNthCalledWith(1, assetId, AssetFileType.Preview, false);
      expect(mocks.asset.getForThumbnail).toHaveBeenNthCalledWith(2, assetId, AssetFileType.Thumbnail, false);
    });

    it('should fall back to the asset thumbnail when the representative asset preview is missing', async () => {
      const spaceId = newUuid();
      const personId = newUuid();
      const faceId = newUuid();
      const assetId = newUuid();
      const cleanup = vi.fn();
      const person = factory.sharedSpacePerson({ id: personId, spaceId, representativeFaceId: faceId });
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Viewer }));
      mocks.sharedSpace.getPersonById.mockResolvedValue({
        ...person,
      });
      mocks.person.getFaceById.mockResolvedValue({
        id: faceId,
        assetId,
        boundingBoxX1: 100,
        boundingBoxY1: 100,
        boundingBoxX2: 300,
        boundingBoxY2: 300,
        imageWidth: 1000,
        imageHeight: 800,
      } as any);
      mocks.asset.getForThumbnail
        .mockResolvedValueOnce({ path: null } as any)
        .mockResolvedValueOnce({ path: '/path/to/asset/thumbnail.jpg' } as any);
      vi.spyOn((sut as any).backendMedia, 'ensureLocalFile').mockResolvedValue({
        localPath: '/tmp/thumbnail.jpg',
        cleanup,
      });
      mocks.media.decodeImage.mockResolvedValue({ width: 250, height: 200, [Symbol.dispose]: () => {} } as any);
      mocks.media.generateThumbnail.mockImplementation(async (_input, _options, output) => {
        await writeFile(output, Buffer.from('cropped-face'));
      });

      const result = await sut.getSpacePersonThumbnail(factory.auth(), spaceId, personId);

      expect(result).toBeInstanceOf(ImmichStreamResponse);
      expect(mocks.asset.getForThumbnail).toHaveBeenNthCalledWith(1, assetId, AssetFileType.Preview, false);
      expect(mocks.asset.getForThumbnail).toHaveBeenNthCalledWith(2, assetId, AssetFileType.Thumbnail, false);
      expect(cleanup).toHaveBeenCalled();
      if (result instanceof ImmichStreamResponse) {
        result.stream.destroy();
      }
    });

    it('should throw NotFoundException when the representative face is not in the space', async () => {
      const spaceId = newUuid();
      const personId = newUuid();
      const faceId = newUuid();
      const person = factory.sharedSpacePerson({ id: personId, spaceId, representativeFaceId: faceId });
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Viewer }));
      mocks.sharedSpace.getPersonById.mockResolvedValue({
        ...person,
      });
      mocks.sharedSpace.isFaceInSpace.mockResolvedValue(false);

      await expect(sut.getSpacePersonThumbnail(factory.auth(), spaceId, personId)).rejects.toThrow('Not Found');
      expect(mocks.person.getFaceById).not.toHaveBeenCalled();
      expect(mocks.asset.getForThumbnail).not.toHaveBeenCalled();
    });

    it('should throw NotFoundException when person has no thumbnail and no personal person', async () => {
      const spaceId = newUuid();
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Viewer }));
      mocks.sharedSpace.getPersonById.mockResolvedValue({
        ...factory.sharedSpacePerson({ spaceId, representativeFaceId: null }),
      });

      await expect(sut.getSpacePersonThumbnail(factory.auth(), spaceId, 'person-1')).rejects.toThrow('Not Found');
    });

    it('should throw NotFoundException when person belongs to different space', async () => {
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Viewer }));
      mocks.sharedSpace.getPersonById.mockResolvedValue({
        ...factory.sharedSpacePerson({ spaceId: 'other-space' }),
      });

      await expect(sut.getSpacePersonThumbnail(factory.auth(), 'space-1', 'person-1')).rejects.toThrow('Not Found');
    });
  });

  describe('representative face updates', () => {
    it('sets a manual representative face for a space person', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const personId = newUuid();
      const identityId = newUuid();
      const faceId = newUuid();
      const assetId = newUuid();
      const person = factory.sharedSpacePerson({ id: personId, spaceId, identityId });
      const updatedPerson = factory.sharedSpacePerson({
        id: personId,
        spaceId,
        identityId,
        representativeFaceId: faceId,
        representativeFaceSource: 'manual',
      });

      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Editor }));
      mocks.sharedSpace.getPersonById.mockResolvedValue(person);
      (mocks.sharedSpace as any).getSpaceRepresentativeFaceForUpdate = vi
        .fn()
        .mockResolvedValue({ id: faceId, assetId });
      mocks.sharedSpace.updatePerson.mockResolvedValue(updatedPerson);
      mocks.sharedSpace.getAlias.mockResolvedValue(void 0);

      const result = await sut.updateSpacePersonRepresentativeFace(auth, spaceId, personId, { assetFaceId: faceId });

      expect(result.representativeFaceId).toBe(faceId);
      expect(result.representativeFaceSource).toBe('manual');
      expect(mocks.sharedSpace.updatePerson).toHaveBeenCalledWith(personId, {
        representativeFaceId: faceId,
        representativeFaceSource: 'manual',
      });
      expect(mocks.faceIdentity.updateRepresentativeFace).toHaveBeenCalledWith({
        identityId,
        assetFaceId: faceId,
      });
      // Person covers: the hand pick gets its timestamp, for propagation through the identity later.
      expect(mocks.personCover.recordSpaceHandPick).toHaveBeenCalledWith(personId, faceId);
    });

    it('clears a manual representative face override for a space person', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const personId = newUuid();
      const faceId = newUuid();
      const person = factory.sharedSpacePerson({
        id: personId,
        spaceId,
        representativeFaceId: faceId,
        representativeFaceSource: 'manual',
      });
      const updatedPerson = factory.sharedSpacePerson({
        id: personId,
        spaceId,
        representativeFaceId: faceId,
        representativeFaceSource: 'auto',
      });

      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Editor }));
      mocks.sharedSpace.getPersonById.mockResolvedValue(person);
      (mocks.sharedSpace as any).isSpacePersonRepresentativeFaceValid = vi.fn().mockResolvedValue(true);
      mocks.sharedSpace.updatePerson.mockResolvedValue(updatedPerson);
      mocks.sharedSpace.getAlias.mockResolvedValue(void 0);

      const result = await sut.updateSpacePersonRepresentativeFace(auth, spaceId, personId, { assetFaceId: null });

      expect(result.representativeFaceSource).toBe('auto');
      expect(mocks.sharedSpace.updatePerson).toHaveBeenCalledWith(personId, {
        representativeFaceSource: 'auto',
        representativeFaceId: faceId,
      });
      // Person covers: back to automatic, so the cover job picks for it.
      expect(mocks.job.queue).toHaveBeenCalledWith({ name: JobName.SpacePersonCover, data: { id: personId } });
    });

    it('rejects a representative face that is not assigned to the requested space person', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const personId = newUuid();
      const person = factory.sharedSpacePerson({ id: personId, spaceId });

      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Editor }));
      mocks.sharedSpace.getPersonById.mockResolvedValue(person);
      (mocks.sharedSpace as any).getSpaceRepresentativeFaceForUpdate = vi.fn().mockResolvedValue(null);

      await expect(
        sut.updateSpacePersonRepresentativeFace(auth, spaceId, personId, { assetFaceId: newUuid() }),
      ).rejects.toThrow(BadRequestException);

      expect(mocks.sharedSpace.updatePerson).not.toHaveBeenCalled();
      expect(mocks.faceIdentity.updateRepresentativeFace).not.toHaveBeenCalled();
    });

    it('selects a new automatic fallback when clearing an invalid manual override', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const personId = newUuid();
      const missingFaceId = newUuid();
      const fallbackFaceId = newUuid();
      const person = factory.sharedSpacePerson({
        id: personId,
        spaceId,
        representativeFaceId: missingFaceId,
        representativeFaceSource: 'manual',
      });
      const updatedPerson = factory.sharedSpacePerson({
        id: personId,
        spaceId,
        representativeFaceId: fallbackFaceId,
        representativeFaceSource: 'auto',
      });

      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Editor }));
      mocks.sharedSpace.getPersonById.mockResolvedValue(person);
      (mocks.sharedSpace as any).isSpacePersonRepresentativeFaceValid = vi.fn().mockResolvedValue(false);
      (mocks.sharedSpace as any).getFirstValidRepresentativeFaceForPerson = vi.fn().mockResolvedValue(fallbackFaceId);
      mocks.sharedSpace.updatePerson.mockResolvedValue(updatedPerson);
      mocks.sharedSpace.getAlias.mockResolvedValue(void 0);

      await sut.updateSpacePersonRepresentativeFace(auth, spaceId, personId, { assetFaceId: null });

      expect(mocks.sharedSpace.updatePerson).toHaveBeenCalledWith(personId, {
        representativeFaceSource: 'auto',
        representativeFaceId: fallbackFaceId,
      });
    });

    it('lists exact space face crops for the picker', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const personId = newUuid();
      const representativeFaceId = newUuid();
      const nextFaceId = newUuid();
      const person = factory.sharedSpacePerson({ id: personId, spaceId, representativeFaceId });

      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Viewer }));
      mocks.sharedSpace.getPersonById.mockResolvedValue(person);
      (mocks.sharedSpace as any).getSpaceRepresentativeFaces = vi.fn().mockResolvedValue([
        { id: representativeFaceId, assetId: newUuid() },
        { id: nextFaceId, assetId: newUuid() },
      ]);

      await expect(sut.getSpacePersonFaces(auth, spaceId, personId, { page: 1, size: 1 })).resolves.toEqual({
        faces: [expect.objectContaining({ id: representativeFaceId, isRepresentative: true })],
        hasNextPage: true,
      });
    });
  });

  describe('getSpacePersonFaceSuggestions', () => {
    const enabled = {
      machineLearning: {
        enabled: true,
        facialRecognition: {
          enabled: true,
          maxDistance: 0.5,
          minFaces: 3,
          suggestions: { enabled: true, maxDistance: 0.8 },
        },
      },
    };

    it('returns an empty page for viewers and does not query suggestions', async () => {
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Viewer }));
      mocks.systemMetadata.get.mockResolvedValue(enabled);

      const result = await sut.getSpacePersonFaceSuggestions(factory.auth(), 'space-1', 'space-person-1', {
        page: 1,
        size: 50,
      });

      expect(result).toEqual({ total: 0, items: [] });
      expect(mocks.facePersonVerdict.getPendingForSpacePerson).not.toHaveBeenCalled();
    });

    it('throws for removed members before querying suggestions', async () => {
      mocks.sharedSpace.getMember.mockResolvedValue(void 0);

      await expect(
        sut.getSpacePersonFaceSuggestions(factory.auth(), 'space-1', 'space-person-1', { page: 1, size: 50 }),
      ).rejects.toBeInstanceOf(ForbiddenException);
      expect(mocks.facePersonVerdict.getPendingForSpacePerson).not.toHaveBeenCalled();
    });

    it('throws for missing or cross-space people before querying suggestions', async () => {
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Editor }));
      mocks.sharedSpace.getPersonById
        .mockResolvedValueOnce(void 0)
        .mockResolvedValueOnce({ spaceId: 'other-space' } as any);

      await expect(
        sut.getSpacePersonFaceSuggestions(factory.auth(), 'space-1', 'missing-person', { page: 1, size: 50 }),
      ).rejects.toThrow(new BadRequestException('Person not found'));
      await expect(
        sut.getSpacePersonFaceSuggestions(factory.auth(), 'space-1', 'other-person', { page: 1, size: 50 }),
      ).rejects.toThrow(new BadRequestException('Person not found'));
      expect(mocks.facePersonVerdict.getPendingForSpacePerson).not.toHaveBeenCalled();
    });

    it('returns mapped pending suggestions for editors', async () => {
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Editor }));
      mocks.sharedSpace.getPersonById.mockResolvedValue({ spaceId: 'space-1' } as any);
      mocks.systemMetadata.get.mockResolvedValue(enabled);
      mocks.facePersonVerdict.getPendingForSpacePerson.mockResolvedValue({
        total: 1,
        items: [
          {
            assetFaceId: 'face-1',
            distance: 0.62,
            assetId: 'asset-1',
            imageWidth: 4000,
            imageHeight: 3000,
            boundingBoxX1: 10,
            boundingBoxX2: 110,
            boundingBoxY1: 20,
            boundingBoxY2: 140,
            fileCreatedAt: new Date('2026-01-01T00:00:00.000Z'),
            frameTimeSeconds: 42,
            trimStart: 10,
            trimEnd: 60,
          },
        ],
      });

      const result = await sut.getSpacePersonFaceSuggestions(factory.auth(), 'space-1', 'space-person-1', {
        page: 2,
        size: 10,
      });

      expect(mocks.facePersonVerdict.getPendingForSpacePerson).toHaveBeenCalledWith('space-1', 'space-person-1', {
        maxDistance: 0.5,
        suggestionMaxDistance: 0.8,
        page: 2,
        size: 10,
      });
      expect(result).toEqual({
        total: 1,
        items: [
          {
            assetFaceId: 'face-1',
            assetId: 'asset-1',
            distance: 0.62,
            imageWidth: 4000,
            imageHeight: 3000,
            boundingBoxX1: 10,
            boundingBoxX2: 110,
            boundingBoxY1: 20,
            boundingBoxY2: 140,
            fileCreatedAt: '2026-01-01T00:00:00.000Z',
            videoFrameTime: 32,
          },
        ],
      });
    });

    it('returns an empty page without querying the repository when the band is inverted', async () => {
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Owner }));
      mocks.sharedSpace.getPersonById.mockResolvedValue({ spaceId: 'space-1' } as any);
      mocks.systemMetadata.get.mockResolvedValue({
        machineLearning: {
          enabled: true,
          facialRecognition: {
            enabled: true,
            maxDistance: 0.5,
            minFaces: 3,
            suggestions: { enabled: true, maxDistance: 0.5 },
          },
        },
      });

      await expect(
        sut.getSpacePersonFaceSuggestions(factory.auth(), 'space-1', 'space-person-1', { page: 1, size: 50 }),
      ).resolves.toEqual({ total: 0, items: [] });
      expect(mocks.facePersonVerdict.getPendingForSpacePerson).not.toHaveBeenCalled();
    });

    it('returns an empty page without querying when suggestions are disabled but the band is still valid', async () => {
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Editor }));
      mocks.sharedSpace.getPersonById.mockResolvedValue({ spaceId: 'space-1' } as any);
      mocks.systemMetadata.get.mockResolvedValue({
        machineLearning: {
          enabled: true,
          facialRecognition: { enabled: true, maxDistance: 0.5, suggestions: { enabled: false, maxDistance: 0.7 } },
        },
      });

      await expect(
        sut.getSpacePersonFaceSuggestions(factory.auth(), 'space-1', 'space-person-1', { page: 1, size: 10 }),
      ).resolves.toEqual({ total: 0, items: [] });

      expect(mocks.facePersonVerdict.getPendingForSpacePerson).not.toHaveBeenCalled();
    });
  });

  describe('confirmSpacePersonFaceSuggestion', () => {
    const enabled = {
      machineLearning: {
        enabled: true,
        facialRecognition: {
          enabled: true,
          maxDistance: 0.5,
          minFaces: 3,
          suggestions: { enabled: true, maxDistance: 0.8 },
        },
      },
    };

    beforeEach(() => {
      mocks.systemMetadata.get.mockResolvedValue(enabled);
      mocks.sharedSpace.getPersonById.mockResolvedValue(
        factory.sharedSpacePerson({ id: 'space-person-1', spaceId: 'space-1' }),
      );
      mocks.facePersonVerdict.hasPendingForSpacePerson.mockResolvedValue(true);
      mocks.faceIdentity.ensureSpacePersonIdentity.mockResolvedValue({ id: 'space-identity-1' } as any);
    });

    it('denies viewers with no state change', async () => {
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Viewer }));

      await expect(
        sut.confirmSpacePersonFaceSuggestion(factory.auth(), 'space-1', 'space-person-1', 'face-1'),
      ).rejects.toBeInstanceOf(ForbiddenException);
      expect(mocks.facePersonVerdict.hasPendingForSpacePerson).not.toHaveBeenCalled();
      expect(mocks.faceIdentity.ensureSpacePersonIdentity).not.toHaveBeenCalled();
      expect(mocks.facePersonVerdict.claimPendingForSpacePerson).not.toHaveBeenCalled();
      expect(mocks.faceIdentity.replaceFaceIdentity).not.toHaveBeenCalled();
      expect(mocks.facePersonVerdict.drainPendingForFaces).not.toHaveBeenCalled();
    });

    it('denies removed members with no state change', async () => {
      mocks.sharedSpace.getMember.mockResolvedValue(void 0);

      await expect(
        sut.confirmSpacePersonFaceSuggestion(factory.auth(), 'space-1', 'space-person-1', 'face-1'),
      ).rejects.toBeInstanceOf(ForbiddenException);
      expect(mocks.sharedSpace.getPersonById).not.toHaveBeenCalled();
      expect(mocks.facePersonVerdict.hasPendingForSpacePerson).not.toHaveBeenCalled();
      expect(mocks.faceIdentity.ensureSpacePersonIdentity).not.toHaveBeenCalled();
      expect(mocks.facePersonVerdict.claimPendingForSpacePerson).not.toHaveBeenCalled();
      expect(mocks.faceIdentity.replaceFaceIdentity).not.toHaveBeenCalled();
      expect(mocks.facePersonVerdict.drainPendingForFaces).not.toHaveBeenCalled();
    });

    it('rejects a person from another space before identity creation', async () => {
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Editor }));
      mocks.sharedSpace.getPersonById.mockResolvedValue(
        factory.sharedSpacePerson({ id: 'space-person-1', spaceId: 'other-space' }),
      );

      await expect(
        sut.confirmSpacePersonFaceSuggestion(factory.auth(), 'space-1', 'space-person-1', 'face-1'),
      ).rejects.toThrow(new BadRequestException('Person not found'));
      expect(mocks.facePersonVerdict.hasPendingForSpacePerson).not.toHaveBeenCalled();
      expect(mocks.faceIdentity.ensureSpacePersonIdentity).not.toHaveBeenCalled();
      expect(mocks.facePersonVerdict.claimPendingForSpacePerson).not.toHaveBeenCalled();
      expect(mocks.faceIdentity.replaceFaceIdentity).not.toHaveBeenCalled();
      expect(mocks.facePersonVerdict.drainPendingForFaces).not.toHaveBeenCalled();
    });

    it('no-ops stale or unreadable candidates with no identity creation', async () => {
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Editor }));
      mocks.facePersonVerdict.hasPendingForSpacePerson.mockResolvedValue(false);

      // S11.7: not pending -> false (204), the acted/no-op signal the controller maps to a status code.
      await expect(
        sut.confirmSpacePersonFaceSuggestion(factory.auth(), 'space-1', 'space-person-1', 'face-1'),
      ).resolves.toBe(false);
      expect(mocks.facePersonVerdict.hasPendingForSpacePerson).toHaveBeenCalledWith(
        'space-1',
        'space-person-1',
        'face-1',
        {
          maxDistance: 0.5,
          suggestionMaxDistance: 0.8,
        },
      );
      expect(mocks.faceIdentity.ensureSpacePersonIdentity).not.toHaveBeenCalled();
      expect(mocks.facePersonVerdict.claimPendingForSpacePerson).not.toHaveBeenCalled();
      expect(mocks.faceIdentity.replaceFaceIdentity).not.toHaveBeenCalled();
      expect(mocks.facePersonVerdict.drainPendingForFaces).not.toHaveBeenCalled();
    });

    it('ensures identity, marks confirmed, replaces identity link, then resolves other pending rows', async () => {
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Editor }));
      mocks.facePersonVerdict.claimPendingForSpacePerson.mockResolvedValue(1);
      mocks.sharedSpace.addPersonFaces.mockResolvedValue([]);

      // S11.7: acted -> true (200).
      await expect(
        sut.confirmSpacePersonFaceSuggestion(factory.auth(), 'space-1', 'space-person-1', 'face-1'),
      ).resolves.toBe(true);

      expect(mocks.facePersonVerdict.hasPendingForSpacePerson).toHaveBeenCalledWith(
        'space-1',
        'space-person-1',
        'face-1',
        {
          maxDistance: 0.5,
          suggestionMaxDistance: 0.8,
        },
      );
      expect(mocks.faceIdentity.ensureSpacePersonIdentity).toHaveBeenCalledWith('space-person-1', mocks.database);
      // Slice 3: the claim carries the band, so an ineligible row cannot be confirmed through it.
      expect(mocks.facePersonVerdict.claimPendingForSpacePerson).toHaveBeenCalledWith(
        'space-person-1',
        'face-1',
        {
          maxDistance: 0.5,
          suggestionMaxDistance: 0.8,
        },
        mocks.database,
      );
      expect(mocks.faceIdentity.replaceFaceIdentity).toHaveBeenCalledWith(
        {
          assetFaceId: 'face-1',
          identityId: 'space-identity-1',
          source: 'manual',
        },
        mocks.database,
      );
      expect(mocks.facePersonVerdict.drainPendingForFaces).toHaveBeenCalledWith(['face-1'], mocks.database);
      // S11 (slice 11d): the editor just stated a fact that contradicts any durable rejected/ignored row for
      // this same target — clear it. Target shape is spacePersonId, NOT personId — this is the space twin.
      expect(mocks.facePersonVerdict.clearNegativeForTarget).toHaveBeenCalledWith(
        { spacePersonId: 'space-person-1', identityId: 'space-identity-1' },
        ['face-1'],
        mocks.database,
      );
      // Slice 3 (D3): confirm writes the space projection row so the same space's next scan excludes the face.
      expect(mocks.sharedSpace.addPersonFaces).toHaveBeenCalledWith(
        [{ personId: 'space-person-1', assetFaceId: 'face-1' }],
        undefined,
        mocks.database,
      );

      expect(mocks.facePersonVerdict.claimPendingForSpacePerson.mock.invocationCallOrder[0]).toBeLessThan(
        mocks.faceIdentity.replaceFaceIdentity.mock.invocationCallOrder[0],
      );
      expect(mocks.faceIdentity.replaceFaceIdentity.mock.invocationCallOrder[0]).toBeLessThan(
        mocks.facePersonVerdict.drainPendingForFaces.mock.invocationCallOrder[0],
      );
    });

    it('is idempotent when the row vanishes between guard and mark', async () => {
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Owner }));
      mocks.facePersonVerdict.claimPendingForSpacePerson.mockResolvedValue(0);

      // S11.7: claimed === 0 -> false (204).
      await expect(
        sut.confirmSpacePersonFaceSuggestion(factory.auth(), 'space-1', 'space-person-1', 'face-1'),
      ).resolves.toBe(false);
      expect(mocks.faceIdentity.ensureSpacePersonIdentity).toHaveBeenCalledWith('space-person-1', mocks.database);
      // Slice 3: the claim carries the band, so an ineligible row cannot be confirmed through it.
      expect(mocks.facePersonVerdict.claimPendingForSpacePerson).toHaveBeenCalledWith(
        'space-person-1',
        'face-1',
        {
          maxDistance: 0.5,
          suggestionMaxDistance: 0.8,
        },
        mocks.database,
      );
      expect(mocks.faceIdentity.replaceFaceIdentity).not.toHaveBeenCalled();
      expect(mocks.facePersonVerdict.drainPendingForFaces).not.toHaveBeenCalled();
    });

    it('does not confirm a space suggestion when suggestions are disabled but the band is still valid', async () => {
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Editor }));
      mocks.systemMetadata.get.mockResolvedValue({
        machineLearning: {
          enabled: true,
          facialRecognition: { enabled: true, maxDistance: 0.5, suggestions: { enabled: false, maxDistance: 0.7 } },
        },
      });

      // S11.7: feature-disabled short-circuit -> false (204).
      await expect(
        sut.confirmSpacePersonFaceSuggestion(factory.auth(), 'space-1', 'space-person-1', 'face-1'),
      ).resolves.toBe(false);

      expect(mocks.facePersonVerdict.hasPendingForSpacePerson).not.toHaveBeenCalled();
    });
  });

  describe('attachFaceToSpacePerson', () => {
    beforeEach(() => {
      mocks.sharedSpace.getPersonById.mockResolvedValue(
        factory.sharedSpacePerson({ id: 'space-person-1', spaceId: 'space-1' }),
      );
      mocks.faceIdentity.ensureSpacePersonIdentity.mockResolvedValue({ id: 'space-identity-1' } as any);
      // §6.3.1 default: the face has no owner-side personId, so the ordinary (row 1) path applies unless a
      // test below overrides this to exercise row 2 or row 3. assetOwnerId is a fixed id distinct from
      // factory.auth()'s random actor, so the §6.7 attribution write below fires by default too.
      mocks.facePersonVerdict.getFaceOwnerLink.mockResolvedValue({
        ownerIsSpaceMember: true,
        ownerPersonName: null,
        personGroupId: null,
        identityId: null,
        assetOwnerId: 'default-asset-owner',
      });
      // §6.3.1 (revised): every attach now propagates into the owner's layer, so the owner-person
      // resolve is on the default path for all of these tests, not just the propagation ones.
      mocks.galleryPerson.getOrCreateOwnerPersonForIdentity.mockResolvedValue({ personGroupId: 'owner-person-1' });
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);
    });

    // F-4: a Viewer is refused. The fixture is otherwise identical to the F-5 grant below, so this can only
    // fail on the role gate.
    it('throws for a space Viewer (F-4)', async () => {
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Viewer }));

      await expect(
        sut.attachFaceToSpacePerson(factory.auth(), 'space-1', 'space-person-1', 'face-1'),
      ).rejects.toBeInstanceOf(ForbiddenException);
      expect(mocks.facePersonVerdict.isFaceAssignableInSpace).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.addPersonFaces).not.toHaveBeenCalled();
    });

    // F-5: a space Owner is granted — ROLE_HIERARCHY admits Owner as well as Editor, and only Editor is
    // otherwise exercised.
    it('permits a space Owner (F-5)', async () => {
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Owner }));
      mocks.facePersonVerdict.isFaceAssignableInSpace.mockResolvedValue(true);
      mocks.sharedSpace.addPersonFaces.mockResolvedValue([]);

      await expect(sut.attachFaceToSpacePerson(factory.auth(), 'space-1', 'space-person-1', 'face-1')).resolves.toBe(
        true,
      );
    });

    // F-9 at the service boundary: an unassignable face is refused before any write.
    it('throws when the face is not assignable in this space', async () => {
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Editor }));
      mocks.facePersonVerdict.isFaceAssignableInSpace.mockResolvedValue(false);

      await expect(sut.attachFaceToSpacePerson(factory.auth(), 'space-1', 'space-person-1', 'face-1')).rejects.toThrow(
        BadRequestException,
      );
      expect(mocks.sharedSpace.addPersonFaces).not.toHaveBeenCalled();
    });

    it('rejects a person from another space before checking face assignability', async () => {
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Editor }));
      mocks.sharedSpace.getPersonById.mockResolvedValue(
        factory.sharedSpacePerson({ id: 'space-person-1', spaceId: 'other-space' }),
      );

      await expect(sut.attachFaceToSpacePerson(factory.auth(), 'space-1', 'space-person-1', 'face-1')).rejects.toThrow(
        new BadRequestException('Person not found'),
      );
      expect(mocks.facePersonVerdict.isFaceAssignableInSpace).not.toHaveBeenCalled();
      expect(mocks.faceIdentity.ensureSpacePersonIdentity).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.addPersonFaces).not.toHaveBeenCalled();
    });

    it('links the face and writes the space projection row inside one transaction', async () => {
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Editor }));
      mocks.facePersonVerdict.isFaceAssignableInSpace.mockResolvedValue(true);
      mocks.sharedSpace.addPersonFaces.mockResolvedValue([]);

      await expect(sut.attachFaceToSpacePerson(factory.auth(), 'space-1', 'space-person-1', 'face-1')).resolves.toBe(
        true,
      );

      expect(mocks.facePersonVerdict.isFaceAssignableInSpace).toHaveBeenCalledWith('space-1', 'face-1');
      expect(mocks.faceIdentity.ensureSpacePersonIdentity).toHaveBeenCalledWith('space-person-1', mocks.database, {
        adoptIdentityId: null,
      });
      expect(mocks.faceIdentity.replaceFaceIdentity).toHaveBeenCalledWith(
        { assetFaceId: 'face-1', identityId: 'space-identity-1', source: 'manual' },
        mocks.database,
      );
      expect(mocks.facePersonVerdict.drainPendingForFaces).toHaveBeenCalledWith(['face-1'], mocks.database);
      expect(mocks.sharedSpace.addPersonFaces).toHaveBeenCalledWith(
        [{ personId: 'space-person-1', assetFaceId: 'face-1' }],
        undefined,
        mocks.database,
      );
    });

    // F-34 (§6.3.1 row 1): unrecognised face — ordinary path, identity IS written. Covered structurally by
    // the beforeEach default (getFaceOwnerLink -> personGroupId null), pinned explicitly here.
    it('writes the identity for an unassigned face (F-34)', async () => {
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Editor }));
      mocks.facePersonVerdict.isFaceAssignableInSpace.mockResolvedValue(true);
      mocks.facePersonVerdict.getFaceOwnerLink.mockResolvedValue({
        ownerIsSpaceMember: true,
        ownerPersonName: null,
        personGroupId: null,
        identityId: null,
        assetOwnerId: 'default-asset-owner',
      });
      mocks.sharedSpace.addPersonFaces.mockResolvedValue([]);

      await expect(sut.attachFaceToSpacePerson(factory.auth(), 'space-1', 'space-person-1', 'face-1')).resolves.toBe(
        true,
      );

      expect(mocks.faceIdentity.replaceFaceIdentity).toHaveBeenCalledWith(
        { assetFaceId: 'face-1', identityId: 'space-identity-1', source: 'manual' },
        mocks.database,
      );

      // §6.3.1 (revised): the ordinary path propagates too. The owner has never named this face
      // (personGroupId null), so the resolve must run against the ASSET OWNER -- not the acting
      // editor -- and create the person under the owner's id. Getting that wrong would file the new
      // person in the editor's own library, where the owner would never see it.
      expect(mocks.galleryPerson.getOrCreateOwnerPersonForIdentity).toHaveBeenCalledWith(
        expect.objectContaining({ ownerId: 'default-asset-owner', identityId: 'space-identity-1' }),
        mocks.database,
      );
      expect(mocks.galleryPerson.setFaceOwnerPerson).toHaveBeenCalledWith(
        { assetFaceId: 'face-1', personGroupId: 'owner-person-1' },
        mocks.database,
      );
    });

    // F-35 (§6.3.1 row 2): the face's owner person already carries the SAME identity as the target space
    // person. Granted, and the identity link is (harmlessly) written again — no rewrite is needed, but
    // nothing forbids it either, unlike row 3.
    it('succeeds without a rewrite when the identities already match (F-35)', async () => {
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Editor }));
      mocks.sharedSpace.getPersonById.mockResolvedValue(
        factory.sharedSpacePerson({ id: 'space-person-1', spaceId: 'space-1', identityId: 'shared-identity' }),
      );
      mocks.facePersonVerdict.isFaceAssignableInSpace.mockResolvedValue(true);
      mocks.facePersonVerdict.getFaceOwnerLink.mockResolvedValue({
        ownerIsSpaceMember: true,
        ownerPersonName: null,
        personGroupId: 'owner-person-1',
        identityId: 'shared-identity',
        assetOwnerId: 'default-asset-owner',
      });
      mocks.sharedSpace.addPersonFaces.mockResolvedValue([]);

      await expect(sut.attachFaceToSpacePerson(factory.auth(), 'space-1', 'space-person-1', 'face-1')).resolves.toBe(
        true,
      );

      expect(mocks.faceIdentity.replaceFaceIdentity).toHaveBeenCalledWith(
        { assetFaceId: 'face-1', identityId: 'space-identity-1', source: 'manual' },
        mocks.database,
      );
    });

    // F-36 (§6.3.1 REVISED): the owner already named this face under a DIFFERENT identity. The attach is
    // allowed and now propagates all the way into the owner's layer — both the identity AND
    // `asset_face.personGroupId` move to the space person's human.
    //
    // This inverts the original F-36, which asserted the identity was left alone. The insulated model was
    // dropped deliberately (an editor's edit must be visible on the owner's own copy of the photo); the
    // assertion that matters now is that the two owner-side layers move TOGETHER, since a split between
    // them is what applyResolvedPersonMetadata would resolve inconsistently.
    it('overrides an owner-named face and propagates to the owner layer (F-36)', async () => {
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Editor }));
      mocks.sharedSpace.getPersonById.mockResolvedValue(
        factory.sharedSpacePerson({ id: 'space-person-1', spaceId: 'space-1', identityId: 'space-identity' }),
      );
      mocks.facePersonVerdict.isFaceAssignableInSpace.mockResolvedValue(true);
      mocks.facePersonVerdict.getFaceOwnerLink.mockResolvedValue({
        ownerIsSpaceMember: true,
        ownerPersonName: null,
        personGroupId: 'owner-person-1',
        identityId: 'owner-identity',
        assetOwnerId: 'default-asset-owner',
      });
      mocks.sharedSpace.addPersonFaces.mockResolvedValue([]);

      await expect(sut.attachFaceToSpacePerson(factory.auth(), 'space-1', 'space-person-1', 'face-1')).resolves.toBe(
        true,
      );

      // the space sees the new name
      expect(mocks.sharedSpace.addPersonFaces).toHaveBeenCalledWith(
        [{ personId: 'space-person-1', assetFaceId: 'face-1' }],
        undefined,
        mocks.database,
      );
      // the owner's identity now MOVES to the space person's identity, rather than being pinned
      expect(mocks.faceIdentity.replaceFaceIdentity).toHaveBeenCalledWith(
        { assetFaceId: 'face-1', identityId: 'space-identity-1', source: 'manual' },
        mocks.database,
      );
      // and the owner's own person layer follows it, so the asset-detail People row agrees with the space
      expect(mocks.galleryPerson.getOrCreateOwnerPersonForIdentity).toHaveBeenCalledWith(
        expect.objectContaining({ ownerId: 'default-asset-owner', identityId: 'space-identity-1' }),
        mocks.database,
      );
      expect(mocks.galleryPerson.setFaceOwnerPerson).toHaveBeenCalledWith(
        { assetFaceId: 'face-1', personGroupId: 'owner-person-1' },
        mocks.database,
      );
    });

    // §6.3.1: an identity-less space person named like the owner's person on this face is the same
    // human, so it adopts that person's identity and the owner keeps one "Dad" rather than gaining a
    // second. A different name is a correction (F-36) and must not adopt; nor may a non-member's.
    it.each([
      { case: 'same name (case and spacing ignored)', spaceName: ' dad ', member: true, adopt: 'owner-identity' },
      { case: 'a different name (a correction)', spaceName: 'Uncle Tom', member: true, adopt: null },
      { case: 'same name, owner not a space member', spaceName: 'Dad', member: false, adopt: null },
    ])('adopts the owner identity only for $case', async ({ spaceName, member, adopt }) => {
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Editor }));
      mocks.sharedSpace.getPersonById.mockResolvedValue(
        factory.sharedSpacePerson({ id: 'space-person-1', spaceId: 'space-1', name: spaceName, identityId: null }),
      );
      mocks.facePersonVerdict.isFaceAssignableInSpace.mockResolvedValue(true);
      mocks.facePersonVerdict.getFaceOwnerLink.mockResolvedValue({
        ownerIsSpaceMember: member,
        ownerPersonName: 'Dad',
        personGroupId: 'owner-person-1',
        identityId: 'owner-identity',
        assetOwnerId: 'default-asset-owner',
      });
      mocks.sharedSpace.addPersonFaces.mockResolvedValue([]);

      await sut.attachFaceToSpacePerson(factory.auth(), 'space-1', 'space-person-1', 'face-1');

      expect(mocks.faceIdentity.ensureSpacePersonIdentity).toHaveBeenCalledWith('space-person-1', mocks.database, {
        adoptIdentityId: adopt,
      });
    });

    // §3: the owner-layer propagation above needs the asset owner to be a space member. Carol reached
    // the space only through a linked album, so Anna's edit stays in the space projection: Carol's
    // "Dad" keeps its identity and its face, and the space person records a negative verdict instead.
    it('does not touch the owner layer when the asset owner is not a space member (F-6, §3)', async () => {
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Editor }));
      mocks.sharedSpace.getPersonById.mockResolvedValue(
        factory.sharedSpacePerson({ id: 'space-person-1', spaceId: 'space-1', identityId: 'space-identity' }),
      );
      mocks.facePersonVerdict.isFaceAssignableInSpace.mockResolvedValue(true);
      mocks.facePersonVerdict.getFaceOwnerLink.mockResolvedValue({
        ownerIsSpaceMember: false,
        ownerPersonName: null,
        personGroupId: 'carol-person-1',
        identityId: 'carol-identity',
        assetOwnerId: 'carol',
      });
      mocks.sharedSpace.addPersonFaces.mockResolvedValue([]);

      await expect(sut.attachFaceToSpacePerson(factory.auth(), 'space-1', 'space-person-1', 'face-1')).resolves.toBe(
        true,
      );

      expect(mocks.facePersonVerdict.getFaceOwnerLink).toHaveBeenCalledWith('space-1', 'face-1', mocks.database);
      expect(mocks.sharedSpace.addPersonFaces).toHaveBeenCalledWith(
        [{ personId: 'space-person-1', assetFaceId: 'face-1' }],
        undefined,
        mocks.database,
      );
      expect(mocks.faceIdentity.replaceFaceIdentity).not.toHaveBeenCalled();
      expect(mocks.facePersonVerdict.markRejectedForSpacePerson).toHaveBeenCalledWith(
        'space-person-1',
        'face-1',
        { identityId: 'carol-identity', source: 'suggestion', actorId: expect.any(String) },
        mocks.database,
      );
      expect(mocks.galleryPerson.getOrCreateOwnerPersonForIdentity).not.toHaveBeenCalled();
      expect(mocks.galleryPerson.setFaceOwnerPerson).not.toHaveBeenCalled();
    });

    // §3, row 1: an unnamed face on a non-member's asset still gets the space person's identity (what
    // the ML pipeline already does for her), but no person is created in Carol's library.
    it('writes the identity of an unnamed face but creates no owner person for a non-member (F-6, §3)', async () => {
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Editor }));
      mocks.facePersonVerdict.isFaceAssignableInSpace.mockResolvedValue(true);
      mocks.facePersonVerdict.getFaceOwnerLink.mockResolvedValue({
        ownerIsSpaceMember: false,
        ownerPersonName: null,
        personGroupId: null,
        identityId: null,
        assetOwnerId: 'carol',
      });
      mocks.sharedSpace.addPersonFaces.mockResolvedValue([]);

      await expect(sut.attachFaceToSpacePerson(factory.auth(), 'space-1', 'space-person-1', 'face-1')).resolves.toBe(
        true,
      );

      expect(mocks.faceIdentity.replaceFaceIdentity).toHaveBeenCalledWith(
        { assetFaceId: 'face-1', identityId: 'space-identity-1', source: 'manual' },
        mocks.database,
      );
      expect(mocks.galleryPerson.getOrCreateOwnerPersonForIdentity).not.toHaveBeenCalled();
      expect(mocks.galleryPerson.setFaceOwnerPerson).not.toHaveBeenCalled();
    });

    // F-13: reassign between two space people in the SAME space. Attaching a face already held by another
    // space person moves it, and the old person must not be silently re-suggested the face it just lost.
    it('moves the face off the previous space person and records a negative verdict (F-13)', async () => {
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Editor }));
      mocks.facePersonVerdict.isFaceAssignableInSpace.mockResolvedValue(true);
      mocks.sharedSpace.removePersonFaceAssignmentsForSpaceFace.mockResolvedValue(['other-person-id']);
      mocks.sharedSpace.addPersonFaces.mockResolvedValue([]);

      await expect(sut.attachFaceToSpacePerson(factory.auth(), 'space-1', 'space-person-1', 'face-1')).resolves.toBe(
        true,
      );

      expect(mocks.sharedSpace.removePersonFaceAssignmentsForSpaceFace).toHaveBeenCalledWith(
        'space-1',
        'face-1',
        mocks.database,
      );
      // §6.4: removing the old row must go through the same recount as adding it.
      expect(mocks.sharedSpace.recountPersons).toHaveBeenCalledWith(['other-person-id'], mocks.database);
      expect(mocks.facePersonVerdict.markRejectedForSpacePerson).toHaveBeenCalledWith(
        'other-person-id',
        'face-1',
        expect.objectContaining({ source: 'suggestion' }),
        mocks.database,
      );
    });

    // F-24 (spec §6.7): an editor naming a face on someone ELSE's asset is attributed in the
    // space's activity feed. Written inside the same transaction as the attach itself.
    it('logs a person_face_assign activity attributed to the editor (F-24)', async () => {
      const auth = factory.auth({ user: { id: 'anna' } });
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Editor }));
      mocks.sharedSpace.getPersonById.mockResolvedValue(
        factory.sharedSpacePerson({ id: 'space-person-1', spaceId: 'space-1', name: 'Bob' }),
      );
      mocks.facePersonVerdict.isFaceAssignableInSpace.mockResolvedValue(true);
      mocks.facePersonVerdict.getFaceOwnerLink.mockResolvedValue({
        ownerIsSpaceMember: true,
        ownerPersonName: null,
        personGroupId: null,
        identityId: null,
        assetOwnerId: 'bob',
      });
      mocks.sharedSpace.addPersonFaces.mockResolvedValue([]);
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      await expect(sut.attachFaceToSpacePerson(auth, 'space-1', 'space-person-1', 'face-1')).resolves.toBe(true);

      expect(mocks.sharedSpace.logActivity).toHaveBeenCalledWith(
        {
          spaceId: 'space-1',
          userId: 'anna',
          type: SharedSpaceActivityType.PersonFaceAssign,
          data: { personId: 'space-person-1', personName: 'Bob', count: 1 },
        },
        mocks.database,
      );
    });

    // F-26 (spec §6.7): the owner-self rule. Bob attaching a face on his OWN asset must log
    // nothing -- this is the only one of F-24/F-25/F-26 that an implementation logging
    // unconditionally would fail. Ownership is read from the ASSET's owner, never space role.
    it('logs nothing when the actor owns the asset (F-26)', async () => {
      const auth = factory.auth({ user: { id: 'bob' } });
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Editor }));
      mocks.sharedSpace.getPersonById.mockResolvedValue(
        factory.sharedSpacePerson({ id: 'space-person-1', spaceId: 'space-1', name: 'Bob' }),
      );
      mocks.facePersonVerdict.isFaceAssignableInSpace.mockResolvedValue(true);
      mocks.facePersonVerdict.getFaceOwnerLink.mockResolvedValue({
        ownerIsSpaceMember: true,
        ownerPersonName: null,
        personGroupId: null,
        identityId: null,
        assetOwnerId: 'bob',
      });
      mocks.sharedSpace.addPersonFaces.mockResolvedValue([]);

      await expect(sut.attachFaceToSpacePerson(auth, 'space-1', 'space-person-1', 'face-1')).resolves.toBe(true);

      expect(mocks.sharedSpace.logActivity).not.toHaveBeenCalled();
    });
  });

  describe('detachFaceFromSpacePerson', () => {
    beforeEach(() => {
      mocks.sharedSpace.getPersonById.mockResolvedValue(
        factory.sharedSpacePerson({ id: 'space-person-1', spaceId: 'space-1', name: 'Bob' }),
      );
      mocks.facePersonVerdict.isFaceAssignableInSpace.mockResolvedValue(true);
      mocks.facePersonVerdict.getFaceOwnerLink.mockResolvedValue({
        ownerIsSpaceMember: true,
        ownerPersonName: null,
        personGroupId: null,
        identityId: null,
        assetOwnerId: 'bob',
      });
      mocks.sharedSpace.removePersonFace.mockResolvedValue(void 0);
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);
    });

    // §6.3.1 (revised): the detach must reach the OWNER's layer, not just the space projection.
    // Without this the asset-detail People row -- seeded from `asset_face.personGroupId` -- keeps
    // rendering the person the editor just removed, and no amount of reloading fixes it, because
    // the space-person link lookup is not scoped to the asset.
    it('clears the owner personId when the owner person is the same human', async () => {
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Editor }));
      mocks.sharedSpace.getPersonById.mockResolvedValue(
        factory.sharedSpacePerson({ id: 'space-person-1', spaceId: 'space-1', name: 'Bob', identityId: 'identity-1' }),
      );
      mocks.facePersonVerdict.getFaceOwnerLink.mockResolvedValue({
        ownerIsSpaceMember: true,
        ownerPersonName: null,
        personGroupId: 'owner-person-1',
        identityId: 'identity-1',
        assetOwnerId: 'bob',
      });

      await expect(sut.detachFaceFromSpacePerson(factory.auth(), 'space-1', 'space-person-1', 'face-1')).resolves.toBe(
        true,
      );

      expect(mocks.galleryPerson.setFaceOwnerPerson).toHaveBeenCalledWith(
        { assetFaceId: 'face-1', personGroupId: null, expectedPersonGroupId: 'owner-person-1' },
        mocks.database,
      );
      // Both owner layers move together: the person grids read the identity link, not the tag.
      expect(mocks.faceIdentity.unlinkFaceFromIdentity).toHaveBeenCalledWith(
        { assetFaceId: 'face-1', identityId: 'identity-1' },
        mocks.database,
      );
      expect(mocks.facePersonVerdict.markRejectedForSpacePerson).toHaveBeenCalledWith(
        'space-person-1',
        'face-1',
        expect.objectContaining({ identityId: 'identity-1' }),
        mocks.database,
      );
    });

    // The guard on the propagation above. An editor detaching space person "Uncle Tom" must never
    // null out the owner's UNRELATED "Dad" tag on the same face -- the identities differ, so the
    // owner's tag was never a statement about this space person at all. This is the assertion that
    // separates "propagate the edit" from "let an editor wipe arbitrary owner tags".
    it('leaves the owner personId alone when the owner named a different human', async () => {
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Editor }));
      mocks.sharedSpace.getPersonById.mockResolvedValue(
        factory.sharedSpacePerson({ id: 'space-person-1', spaceId: 'space-1', name: 'Bob', identityId: 'identity-1' }),
      );
      mocks.facePersonVerdict.getFaceOwnerLink.mockResolvedValue({
        ownerIsSpaceMember: true,
        ownerPersonName: null,
        personGroupId: 'owner-person-1',
        identityId: 'a-different-identity',
        assetOwnerId: 'bob',
      });

      await expect(sut.detachFaceFromSpacePerson(factory.auth(), 'space-1', 'space-person-1', 'face-1')).resolves.toBe(
        true,
      );

      expect(mocks.galleryPerson.setFaceOwnerPerson).not.toHaveBeenCalled();
    });

    // §3: the detach twin of the attach test above. Even when the identities match, the tag on a
    // non-member's own copy of the photo is hers, so only the space projection is removed.
    it('leaves the owner personId alone when the asset owner is not a space member (§3)', async () => {
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Editor }));
      mocks.sharedSpace.getPersonById.mockResolvedValue(
        factory.sharedSpacePerson({ id: 'space-person-1', spaceId: 'space-1', name: 'Bob', identityId: 'identity-1' }),
      );
      mocks.facePersonVerdict.getFaceOwnerLink.mockResolvedValue({
        ownerIsSpaceMember: false,
        ownerPersonName: null,
        personGroupId: 'carol-person-1',
        identityId: 'identity-1',
        assetOwnerId: 'carol',
      });

      await expect(sut.detachFaceFromSpacePerson(factory.auth(), 'space-1', 'space-person-1', 'face-1')).resolves.toBe(
        true,
      );

      expect(mocks.sharedSpace.removePersonFace).toHaveBeenCalledWith('space-person-1', 'face-1', mocks.database);
      expect(mocks.galleryPerson.setFaceOwnerPerson).not.toHaveBeenCalled();
      expect(mocks.faceIdentity.unlinkFaceFromIdentity).not.toHaveBeenCalled();
      expect(mocks.facePersonVerdict.markRejectedForSpacePerson).toHaveBeenCalledWith(
        'space-person-1',
        'face-1',
        expect.objectContaining({ identityId: undefined }),
        mocks.database,
      );
    });

    // F-25 (spec §6.7): the detach twin of F-24. An editor un-naming a face on someone ELSE's
    // asset is attributed too.
    it('logs a person_face_detach activity attributed to the editor (F-25)', async () => {
      const auth = factory.auth({ user: { id: 'anna' } });
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Editor }));

      await expect(sut.detachFaceFromSpacePerson(auth, 'space-1', 'space-person-1', 'face-1')).resolves.toBe(true);

      expect(mocks.sharedSpace.logActivity).toHaveBeenCalledWith(
        {
          spaceId: 'space-1',
          userId: 'anna',
          type: SharedSpaceActivityType.PersonFaceDetach,
          data: { personId: 'space-person-1', personName: 'Bob', count: 1 },
        },
        mocks.database,
      );
    });

    // Detach's own owner-self case, mirroring F-26 -- the attach implementation passing F-26
    // does not by itself constrain detach, since each method must independently apply the check.
    it('logs nothing when the actor owns the asset', async () => {
      const auth = factory.auth({ user: { id: 'bob' } });
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Editor }));

      await expect(sut.detachFaceFromSpacePerson(auth, 'space-1', 'space-person-1', 'face-1')).resolves.toBe(true);

      expect(mocks.sharedSpace.logActivity).not.toHaveBeenCalled();
    });
  });

  describe('rejectSpacePersonFaceSuggestion, ignoreSpacePersonFaceSuggestion, dismissSpacePersonFaceSuggestion', () => {
    const enabled = {
      machineLearning: {
        enabled: true,
        facialRecognition: {
          enabled: true,
          maxDistance: 0.5,
          minFaces: 3,
          suggestions: { enabled: true, maxDistance: 0.8 },
        },
      },
    };

    beforeEach(() => {
      mocks.systemMetadata.get.mockResolvedValue(enabled);
      mocks.sharedSpace.getPersonById.mockResolvedValue(
        factory.sharedSpacePerson({ id: 'space-person-1', spaceId: 'space-1' }),
      );
      mocks.facePersonVerdict.isFaceReachableInSpace.mockResolvedValue(true);
      mocks.faceIdentity.ensureSpacePersonIdentity.mockResolvedValue({ id: 'space-identity-1' } as any);
    });

    it('denies viewers with no state change', async () => {
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Viewer }));

      await expect(
        sut.rejectSpacePersonFaceSuggestion(factory.auth(), 'space-1', 'space-person-1', 'face-1'),
      ).rejects.toBeInstanceOf(ForbiddenException);
      expect(mocks.facePersonVerdict.isFaceReachableInSpace).not.toHaveBeenCalled();
      expect(mocks.facePersonVerdict.markRejectedForSpacePerson).not.toHaveBeenCalled();
      expect(mocks.facePersonVerdict.markIgnoredForSpacePerson).not.toHaveBeenCalled();
      expect(mocks.faceIdentity.ensureSpacePersonIdentity).not.toHaveBeenCalled();
      expect(mocks.faceIdentity.replaceFaceIdentity).not.toHaveBeenCalled();
      expect(mocks.facePersonVerdict.drainPendingForFaces).not.toHaveBeenCalled();
    });

    it('denies removed members with no state change', async () => {
      mocks.sharedSpace.getMember.mockResolvedValue(void 0);

      await expect(
        sut.rejectSpacePersonFaceSuggestion(factory.auth(), 'space-1', 'space-person-1', 'face-1'),
      ).rejects.toBeInstanceOf(ForbiddenException);
      expect(mocks.sharedSpace.getPersonById).not.toHaveBeenCalled();
      expect(mocks.facePersonVerdict.isFaceReachableInSpace).not.toHaveBeenCalled();
      expect(mocks.facePersonVerdict.markRejectedForSpacePerson).not.toHaveBeenCalled();
      expect(mocks.facePersonVerdict.markIgnoredForSpacePerson).not.toHaveBeenCalled();
      expect(mocks.faceIdentity.ensureSpacePersonIdentity).not.toHaveBeenCalled();
      expect(mocks.faceIdentity.replaceFaceIdentity).not.toHaveBeenCalled();
      expect(mocks.facePersonVerdict.drainPendingForFaces).not.toHaveBeenCalled();
    });

    it('rejects a person from another space before mutation', async () => {
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Editor }));
      mocks.sharedSpace.getPersonById.mockResolvedValue(
        factory.sharedSpacePerson({ id: 'space-person-1', spaceId: 'other-space' }),
      );

      await expect(
        sut.ignoreSpacePersonFaceSuggestion(factory.auth(), 'space-1', 'space-person-1', 'face-1'),
      ).rejects.toThrow(new BadRequestException('Person not found'));
      expect(mocks.facePersonVerdict.isFaceReachableInSpace).not.toHaveBeenCalled();
      expect(mocks.facePersonVerdict.markRejectedForSpacePerson).not.toHaveBeenCalled();
      expect(mocks.facePersonVerdict.markIgnoredForSpacePerson).not.toHaveBeenCalled();
      expect(mocks.faceIdentity.ensureSpacePersonIdentity).not.toHaveBeenCalled();
      expect(mocks.faceIdentity.replaceFaceIdentity).not.toHaveBeenCalled();
      expect(mocks.facePersonVerdict.drainPendingForFaces).not.toHaveBeenCalled();
    });

    it('no-ops a genuinely unreachable candidate (asset left the space) without touching identity links', async () => {
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Editor }));
      mocks.facePersonVerdict.isFaceReachableInSpace.mockResolvedValue(false);

      // S11.7: unreachable -> false (204).
      await expect(
        sut.rejectSpacePersonFaceSuggestion(factory.auth(), 'space-1', 'space-person-1', 'face-1'),
      ).resolves.toBe(false);
      expect(mocks.facePersonVerdict.isFaceReachableInSpace).toHaveBeenCalledWith('space-1', 'face-1');
      expect(mocks.facePersonVerdict.markRejectedForSpacePerson).not.toHaveBeenCalled();
      expect(mocks.facePersonVerdict.markIgnoredForSpacePerson).not.toHaveBeenCalled();
      expect(mocks.faceIdentity.ensureSpacePersonIdentity).not.toHaveBeenCalled();
      expect(mocks.faceIdentity.replaceFaceIdentity).not.toHaveBeenCalled();
      expect(mocks.facePersonVerdict.drainPendingForFaces).not.toHaveBeenCalled();
    });

    it('D9: reachable but drained (no pending row) still records the verdict', async () => {
      // Reachability (RBAC), not pendingness, gates the write — a drained-but-reachable target must not
      // silently no-op the way the old hasPendingForSpacePerson gate did.
      const authUser = factory.auth();
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Editor }));
      mocks.facePersonVerdict.isFaceReachableInSpace.mockResolvedValue(true);
      mocks.facePersonVerdict.markRejectedForSpacePerson.mockResolvedValue(1);

      // S11.7: reachable and a row was written -> true (200).
      await expect(sut.rejectSpacePersonFaceSuggestion(authUser, 'space-1', 'space-person-1', 'face-1')).resolves.toBe(
        true,
      );
      expect(mocks.facePersonVerdict.markRejectedForSpacePerson).toHaveBeenCalledWith('space-person-1', 'face-1', {
        identityId: 'space-identity-1',
        source: 'suggestion',
        actorId: authUser.user.id,
      });
    });

    // S11.7: symmetric with the personal path's "affecting no rows" case — reachable, but the upsert itself
    // reports nothing written.
    it('S11.7: reachable but markRejectedForSpacePerson/markIgnoredForSpacePerson affecting no rows -> false (204)', async () => {
      const authUser = factory.auth();
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Editor }));
      mocks.facePersonVerdict.isFaceReachableInSpace.mockResolvedValue(true);
      mocks.facePersonVerdict.markRejectedForSpacePerson.mockResolvedValue(0);
      mocks.facePersonVerdict.markIgnoredForSpacePerson.mockResolvedValue(0);

      await expect(sut.rejectSpacePersonFaceSuggestion(authUser, 'space-1', 'space-person-1', 'face-1')).resolves.toBe(
        false,
      );
      await expect(sut.ignoreSpacePersonFaceSuggestion(authUser, 'space-1', 'space-person-1', 'face-1')).resolves.toBe(
        false,
      );
    });

    it('reject marks only the target suggestion with identity + actor, without touching identity links or other suggestions', async () => {
      const authUser = factory.auth();
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Editor }));
      mocks.facePersonVerdict.markRejectedForSpacePerson.mockResolvedValue(1);

      await expect(sut.rejectSpacePersonFaceSuggestion(authUser, 'space-1', 'space-person-1', 'face-1')).resolves.toBe(
        true,
      );
      // S11 (slice 11c): identityId alone doesn't prove ensureSpacePersonIdentity was called with the RIGHT
      // person — the mock resolves the same value regardless of its argument. Pin the argument too, or a
      // caller that resolves the space's own identity instead of the space-PERSON's identity slips through.
      expect(mocks.faceIdentity.ensureSpacePersonIdentity).toHaveBeenCalledWith('space-person-1');
      expect(mocks.facePersonVerdict.markRejectedForSpacePerson).toHaveBeenCalledWith('space-person-1', 'face-1', {
        identityId: 'space-identity-1',
        source: 'suggestion',
        actorId: authUser.user.id,
      });
      expect(mocks.facePersonVerdict.markIgnoredForSpacePerson).not.toHaveBeenCalled();
      expect(mocks.faceIdentity.replaceFaceIdentity).not.toHaveBeenCalled();
      expect(mocks.facePersonVerdict.drainPendingForFaces).not.toHaveBeenCalled();
    });

    it('ignore marks only the target suggestion with identity + actor, without touching identity links or other suggestions', async () => {
      const authUser = factory.auth();
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Editor }));
      mocks.facePersonVerdict.markIgnoredForSpacePerson.mockResolvedValue(1);

      await expect(sut.ignoreSpacePersonFaceSuggestion(authUser, 'space-1', 'space-person-1', 'face-1')).resolves.toBe(
        true,
      );
      // S11 (slice 11c): same argument pin as reject — see the comment there.
      expect(mocks.faceIdentity.ensureSpacePersonIdentity).toHaveBeenCalledWith('space-person-1');
      expect(mocks.facePersonVerdict.markIgnoredForSpacePerson).toHaveBeenCalledWith('space-person-1', 'face-1', {
        identityId: 'space-identity-1',
        source: 'suggestion',
        actorId: authUser.user.id,
      });
      expect(mocks.facePersonVerdict.markRejectedForSpacePerson).not.toHaveBeenCalled();
      expect(mocks.faceIdentity.replaceFaceIdentity).not.toHaveBeenCalled();
      expect(mocks.facePersonVerdict.drainPendingForFaces).not.toHaveBeenCalled();
    });

    it('dismiss wraps reject for compatibility', async () => {
      const authUser = factory.auth();
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Editor }));
      mocks.facePersonVerdict.markRejectedForSpacePerson.mockResolvedValue(1);

      await expect(sut.dismissSpacePersonFaceSuggestion(authUser, 'space-1', 'space-person-1', 'face-1')).resolves.toBe(
        true,
      );
      expect(mocks.facePersonVerdict.markRejectedForSpacePerson).toHaveBeenCalledWith('space-person-1', 'face-1', {
        identityId: 'space-identity-1',
        source: 'suggestion',
        actorId: authUser.user.id,
      });
      expect(mocks.facePersonVerdict.markIgnoredForSpacePerson).not.toHaveBeenCalled();
      expect(mocks.faceIdentity.replaceFaceIdentity).not.toHaveBeenCalled();
      expect(mocks.facePersonVerdict.drainPendingForFaces).not.toHaveBeenCalled();
    });
  });

  describe('updateSpacePerson', () => {
    const suggestionsEnabled = {
      machineLearning: {
        enabled: true,
        facialRecognition: {
          enabled: true,
          maxDistance: 0.5,
          minFaces: 3,
          suggestions: { enabled: true, maxDistance: 0.8 },
        },
      },
    };

    it('should require editor role', async () => {
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Viewer }));

      await expect(sut.updateSpacePerson(factory.auth(), 'space-1', 'person-1', { name: 'New Name' })).rejects.toThrow(
        'Insufficient role',
      );
    });

    it('should throw when person not found', async () => {
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Editor }));
      mocks.sharedSpace.getPersonById.mockResolvedValue(void 0);

      await expect(sut.updateSpacePerson(factory.auth(), 'space-1', 'person-1', { name: 'New Name' })).rejects.toThrow(
        'Person not found',
      );
    });

    it('should update person name', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const personId = newUuid();
      const person = factory.sharedSpacePerson({ id: personId, spaceId, identityId: 'identity-1' });
      const updatedPerson = factory.sharedSpacePerson({
        id: personId,
        spaceId,
        identityId: 'identity-1',
        name: 'New Name',
      });

      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Editor }));
      mocks.sharedSpace.getPersonById.mockResolvedValueOnce(person).mockResolvedValueOnce({ ...updatedPerson });
      mocks.sharedSpace.updatePerson.mockResolvedValue(updatedPerson);

      mocks.sharedSpace.getAlias.mockResolvedValue(void 0);
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      const result = await sut.updateSpacePerson(auth, spaceId, personId, { name: 'New Name' });

      expect(result.name).toBe('New Name');
      expect(mocks.sharedSpace.updatePerson).toHaveBeenCalledWith(
        personId,
        expect.objectContaining({
          name: 'New Name',
          nameSource: 'manual',
          nameSourceProfileType: 'space-person',
          nameSourceProfileId: personId,
        }),
      );
      expect(mocks.job.queue).toHaveBeenCalledTimes(1);
      expect(mocks.job.queue).toHaveBeenCalledWith({
        name: JobName.SharedSpacePersonMetadataBackfill,
        data: { identityId: 'identity-1' },
      });
      expect(mocks.job.queue).not.toHaveBeenCalledWith({
        name: JobName.SharedSpacePersonMetadataBackfill,
        data: {},
      });
      expect(mocks.job.queueAll).not.toHaveBeenCalled();
    });

    it('should update space-scoped birth date and mark it manual', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const personId = newUuid();
      const birthDate = '1984-05-09';
      const person = factory.sharedSpacePerson({ id: personId, spaceId });
      const updatedPerson = factory.sharedSpacePerson({ id: personId, spaceId, birthDate });

      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Editor }));
      mocks.sharedSpace.getPersonById.mockResolvedValueOnce({ ...person }).mockResolvedValueOnce({
        ...updatedPerson,
        birthDate,
      });
      mocks.sharedSpace.updatePerson.mockResolvedValue(updatedPerson);
      mocks.sharedSpace.getAlias.mockResolvedValue(void 0);
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      const result = await sut.updateSpacePerson(auth, spaceId, personId, { birthDate });

      expect(result.birthDate).toBe(birthDate);
      expect(mocks.person.update).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.updatePerson).toHaveBeenCalledWith(
        personId,
        expect.objectContaining({
          birthDate,
          birthDateSource: 'manual',
          birthDateSourceProfileType: 'space-person',
          birthDateSourceProfileId: personId,
        }),
      );
    });

    it('should queue metadata backfill when an identity-backed space person is hidden', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const personId = newUuid();
      const person = factory.sharedSpacePerson({ id: personId, spaceId, identityId: 'identity-1' });
      const updatedPerson = factory.sharedSpacePerson({
        id: personId,
        spaceId,
        identityId: 'identity-1',
        isHidden: true,
      });

      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Editor }));
      mocks.sharedSpace.getPersonById.mockResolvedValueOnce(person).mockResolvedValueOnce({ ...updatedPerson });
      mocks.sharedSpace.updatePerson.mockResolvedValue(updatedPerson);
      mocks.sharedSpace.getAlias.mockResolvedValue(void 0);
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      await sut.updateSpacePerson(auth, spaceId, personId, { isHidden: true });

      expect(mocks.job.queue).toHaveBeenCalledTimes(1);
      expect(mocks.job.queue).toHaveBeenCalledWith({
        name: JobName.SharedSpacePersonMetadataBackfill,
        data: { identityId: 'identity-1' },
      });
      expect(mocks.job.queue).not.toHaveBeenCalledWith({
        name: JobName.SharedSpacePersonMetadataBackfill,
        data: {},
      });
      expect(mocks.job.queueAll).not.toHaveBeenCalled();
    });

    it('should reject representativeFaceId that does not belong to an asset in the space', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const personId = newUuid();
      const foreignFaceId = newUuid();
      const person = factory.sharedSpacePerson({ id: personId, spaceId });

      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Editor }));
      mocks.sharedSpace.getPersonById.mockResolvedValue(person);
      mocks.sharedSpace.isFaceInSpace.mockResolvedValue(false);

      await expect(
        sut.updateSpacePerson(auth, spaceId, personId, { representativeFaceId: foreignFaceId }),
      ).rejects.toThrow('Representative face must belong to an asset in the space');

      expect(mocks.sharedSpace.updatePerson).not.toHaveBeenCalled();
    });

    it('should allow representativeFaceId that belongs to an asset in the space', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const personId = newUuid();
      const faceId = newUuid();
      const person = factory.sharedSpacePerson({ id: personId, spaceId });
      const updatedPerson = factory.sharedSpacePerson({ id: personId, spaceId, representativeFaceId: faceId });

      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Editor }));
      mocks.sharedSpace.getPersonById.mockResolvedValueOnce(person).mockResolvedValueOnce({ ...updatedPerson });
      mocks.sharedSpace.isFaceInSpace.mockResolvedValue(true);
      mocks.sharedSpace.updatePerson.mockResolvedValue(updatedPerson);

      mocks.sharedSpace.getAlias.mockResolvedValue(void 0);
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      const result = await sut.updateSpacePerson(auth, spaceId, personId, { representativeFaceId: faceId });

      expect(result.representativeFaceId).toBe(faceId);
      expect(mocks.sharedSpace.isFaceInSpace).toHaveBeenCalledWith(spaceId, faceId);
      expect(mocks.job.queue).not.toHaveBeenCalledWith({
        name: JobName.SharedSpacePersonMetadataBackfill,
        data: expect.anything(),
      });
    });

    it('should log activity when updating a person', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const personId = newUuid();
      const person = factory.sharedSpacePerson({ id: personId, spaceId });

      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Editor }));
      mocks.sharedSpace.getPersonById.mockResolvedValueOnce(person).mockResolvedValueOnce({ ...person });
      mocks.sharedSpace.updatePerson.mockResolvedValue(person);

      mocks.sharedSpace.getAlias.mockResolvedValue(void 0);
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      await sut.updateSpacePerson(auth, spaceId, personId, { name: 'New Name' });

      expect(mocks.sharedSpace.logActivity).toHaveBeenCalledWith({
        spaceId,
        userId: auth.user.id,
        type: SharedSpaceActivityType.PersonUpdate,
        data: { personId, personName: '' },
      });
    });

    it('should return only space-scoped metadata after update', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const personId = newUuid();
      const person = factory.sharedSpacePerson({ id: personId, spaceId });
      const updatedPerson = factory.sharedSpacePerson({ id: personId, spaceId, isHidden: true });

      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Editor }));
      mocks.sharedSpace.getPersonById.mockResolvedValueOnce(person).mockResolvedValueOnce({ ...updatedPerson });
      mocks.sharedSpace.updatePerson.mockResolvedValue(updatedPerson);

      mocks.sharedSpace.getAlias.mockResolvedValue(void 0);
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      const result = await sut.updateSpacePerson(auth, spaceId, personId, { isHidden: true });

      expect(result.name).toBe('');
      expect(result.thumbnailPath).toBe('');
    });

    it('should queue one suggestion scan when an unnamed space person is named', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const personId = newUuid();
      const person = factory.sharedSpacePerson({ id: personId, spaceId, name: '', isHidden: false, type: 'person' });
      const updatedPerson = { ...person, name: 'Alice' };

      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Editor }));
      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true }));
      mocks.systemMetadata.get.mockResolvedValue(suggestionsEnabled);
      mocks.sharedSpace.getPersonById.mockResolvedValueOnce(person).mockResolvedValueOnce(updatedPerson);
      mocks.sharedSpace.updatePerson.mockResolvedValue(updatedPerson);
      mocks.sharedSpace.getAlias.mockResolvedValue(void 0);
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      await sut.updateSpacePerson(auth, spaceId, personId, { name: 'Alice' });

      expect(getQueuedSpacePersonSuggestionScans(mocks)).toEqual([
        { name: JobName.SpacePersonSuggestionScan, data: { id: personId } },
      ]);
      expect(mocks.job.queue).not.toHaveBeenCalledWith({ name: JobName.SpacePersonSuggestionScanQueueAll, data: {} });
      expect(mocks.job.queueAll).not.toHaveBeenCalled();
    });

    it('should queue one suggestion scan when a named space person is renamed', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const personId = newUuid();
      const person = factory.sharedSpacePerson({
        id: personId,
        spaceId,
        name: 'Alice',
        isHidden: false,
        type: 'person',
      });
      const updatedPerson = { ...person, name: 'Bob' };

      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Editor }));
      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true }));
      mocks.systemMetadata.get.mockResolvedValue(suggestionsEnabled);
      mocks.sharedSpace.getPersonById.mockResolvedValueOnce(person).mockResolvedValueOnce(updatedPerson);
      mocks.sharedSpace.updatePerson.mockResolvedValue(updatedPerson);
      mocks.sharedSpace.getAlias.mockResolvedValue(void 0);
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      await sut.updateSpacePerson(auth, spaceId, personId, { name: 'Bob' });

      expect(getQueuedSpacePersonSuggestionScans(mocks)).toEqual([
        { name: JobName.SpacePersonSuggestionScan, data: { id: personId } },
      ]);
    });

    const noSuggestionScanCases: Array<{
      name: string;
      prior: Partial<ReturnType<typeof factory.sharedSpacePerson>>;
      dto: Parameters<typeof sut.updateSpacePerson>[3];
      spaceFaceRecognitionEnabled?: boolean;
      suggestionMaxDistance?: number;
      suggestionsEnabled?: boolean;
    }> = [
      {
        name: 'birth date only',
        prior: { name: 'Alice', isHidden: false, type: 'person' },
        dto: { birthDate: '1980-01-01' },
      },
      {
        name: 'representative face only',
        prior: { name: 'Alice', isHidden: false, type: 'person' },
        dto: { representativeFaceId: newUuid() },
      },
      {
        name: 'cleared name',
        prior: { name: 'Alice', isHidden: false, type: 'person' },
        dto: { name: '' },
      },
      {
        name: 'hidden person',
        prior: { name: 'Alice', isHidden: false, type: 'person' },
        dto: { name: 'Bob', isHidden: true },
      },
      {
        name: 'pet',
        prior: { name: '', isHidden: false, type: 'pet' },
        dto: { name: 'Mochi' },
      },
      {
        name: 'disabled space',
        prior: { name: '', isHidden: false, type: 'person' },
        dto: { name: 'Alice' },
        spaceFaceRecognitionEnabled: false,
      },
      {
        name: 'disabled suggestion band',
        prior: { name: '', isHidden: false, type: 'person' },
        dto: { name: 'Alice' },
        suggestionMaxDistance: 0.5,
      },
      {
        name: 'suggestions toggled off (valid band)',
        prior: { name: '', isHidden: false, type: 'person' },
        dto: { name: 'Alice' },
        suggestionsEnabled: false,
      },
    ];

    // Was a single `it` looping over all 8 cases in one shared `sut`/`mocks` instance (see
    // git history for the loop form). Split into it.each so each scenario has its own name, its
    // own timeout, and its own failure attribution — the shared-loop form was slow enough in
    // aggregate to intermittently exceed the default 5s test timeout under full-suite parallelism.
    it.each(noSuggestionScanCases)('should not queue a suggestion scan ($name)', async (testCase) => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const personId = newUuid();
      const person = factory.sharedSpacePerson({ id: personId, spaceId, ...testCase.prior });
      const updatedPerson = factory.sharedSpacePerson({
        ...person,
        ...(testCase.dto.name !== undefined && { name: testCase.dto.name }),
        ...(testCase.dto.isHidden !== undefined && { isHidden: testCase.dto.isHidden }),
        ...(testCase.dto.representativeFaceId !== undefined && {
          representativeFaceId: testCase.dto.representativeFaceId,
        }),
        ...(testCase.dto.birthDate !== undefined && { birthDate: testCase.dto.birthDate }),
      });

      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Editor }));
      mocks.sharedSpace.getById.mockResolvedValue(
        factory.sharedSpace({
          id: spaceId,
          faceRecognitionEnabled: testCase.spaceFaceRecognitionEnabled ?? true,
        }),
      );
      mocks.systemMetadata.get.mockResolvedValue({
        machineLearning: {
          enabled: true,
          facialRecognition: {
            enabled: true,
            maxDistance: 0.5,
            minFaces: 3,
            suggestions: {
              enabled: testCase.suggestionsEnabled ?? true,
              maxDistance: testCase.suggestionMaxDistance ?? 0.8,
            },
          },
        },
      });
      mocks.sharedSpace.getPersonById.mockResolvedValueOnce(person).mockResolvedValueOnce(updatedPerson);
      mocks.sharedSpace.updatePerson.mockResolvedValue(updatedPerson);
      mocks.sharedSpace.getAlias.mockResolvedValue(void 0);
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      await sut.updateSpacePerson(auth, spaceId, personId, testCase.dto);

      expect(getQueuedSpacePersonSuggestionScans(mocks)).toEqual([]);
      expect(mocks.job.queue).not.toHaveBeenCalledWith({
        name: JobName.SpacePersonSuggestionScanQueueAll,
        data: {},
      });
      expect(mocks.job.queueAll).not.toHaveBeenCalled();
    });
  });

  describe('deleteSpacePerson', () => {
    it('should require editor role', async () => {
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Viewer }));

      await expect(sut.deleteSpacePerson(factory.auth(), 'space-1', 'person-1')).rejects.toThrow('Insufficient role');
    });

    it('should throw when person not found', async () => {
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Editor }));
      mocks.sharedSpace.getPersonById.mockResolvedValue(void 0);

      await expect(sut.deleteSpacePerson(factory.auth(), 'space-1', 'person-1')).rejects.toThrow('Person not found');
    });

    it('should delete person', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const personId = newUuid();
      const person = factory.sharedSpacePerson({ id: personId, spaceId, identityId: 'identity-1' });

      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Editor }));
      mocks.sharedSpace.getPersonById.mockResolvedValue({
        ...person,
      });
      mocks.sharedSpace.deletePerson.mockResolvedValue(void 0 as any);
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      await sut.deleteSpacePerson(auth, spaceId, personId);

      expect(mocks.sharedSpace.deletePerson).toHaveBeenCalledWith(personId);
      expect(mocks.job.queue).toHaveBeenCalledTimes(1);
      expect(mocks.job.queue).toHaveBeenCalledWith({
        name: JobName.SharedSpacePersonMetadataBackfill,
        data: { identityId: 'identity-1' },
      });
      expect(mocks.job.queue).not.toHaveBeenCalledWith({
        name: JobName.SharedSpacePersonMetadataBackfill,
        data: {},
      });
      expect(mocks.job.queueAll).not.toHaveBeenCalled();
    });

    it('should log activity when deleting a person', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const personId = newUuid();
      const person = factory.sharedSpacePerson({ id: personId, spaceId, name: 'Alice' });

      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Editor }));
      mocks.sharedSpace.getPersonById.mockResolvedValue({
        ...person,
      });
      mocks.sharedSpace.deletePerson.mockResolvedValue(void 0 as any);
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      await sut.deleteSpacePerson(auth, spaceId, personId);

      expect(mocks.sharedSpace.logActivity).toHaveBeenCalledWith({
        spaceId,
        userId: auth.user.id,
        type: SharedSpaceActivityType.PersonDelete,
        data: { personId, personName: 'Alice' },
      });
    });
  });

  describe('backfillSpacePersonMetadata', () => {
    const suggestionsEnabled = {
      machineLearning: {
        enabled: true,
        facialRecognition: {
          enabled: true,
          maxDistance: 0.5,
          minFaces: 3,
          suggestions: { enabled: true, maxDistance: 0.8 },
        },
      },
    };

    it('should run metadata backfill on the people backfill queue', () => {
      const config = new Reflector().get(MetadataKey.JobConfig, sut.handleSharedSpacePersonMetadataBackfill);

      expect(config).toEqual(expect.objectContaining({ queue: 'peopleBackfill' }));
    });

    it('should inherit unlocked fields and return a resumable cursor', async () => {
      const spaceId = newUuid();
      const personId = newUuid();
      const identityId = newUuid();
      const sourcePersonId = newUuid();
      const person = factory.sharedSpacePerson({
        id: personId,
        spaceId,
        identityId,
        name: 'Manual Name',
        nameSource: 'manual',
        birthDate: null,
        birthDateSource: 'none',
      });

      const assetAdderId = newUuid();
      mocks.sharedSpace.getSpacePersonMetadataBackfillPage.mockResolvedValue([person]);
      mocks.sharedSpace.getSpacePersonAssetAdderIds.mockResolvedValue([assetAdderId]);
      mocks.sharedSpace.getPersonById.mockResolvedValue(person);
      mocks.sharedSpace.getMetadataInheritanceCandidates.mockResolvedValue([
        {
          personId: sourcePersonId,
          userId: newUuid(),
          role: SharedSpaceRole.Owner,
          name: 'Private Name',
          birthDate: new Date('1990-01-01'),
          type: 'person',
          species: null,
          updatedAt: newDate(),
          supportingFaceCount: 3,
          isAssetAdder: false,
        },
      ]);
      mocks.sharedSpace.updatePerson.mockResolvedValue(person);

      const result = await sut.backfillSpacePersonMetadata({ limit: 1 });

      expect(result).toEqual({ processed: 1, inherited: 1, skipped: 0, nextCursor: personId });
      expect(mocks.sharedSpace.getSpacePersonAssetAdderIds).toHaveBeenCalledWith(spaceId, personId);
      expect(mocks.sharedSpace.getMetadataInheritanceCandidates).toHaveBeenCalledWith({
        spaceId,
        identityId,
        assetAdderIds: [assetAdderId],
      });
      expect(mocks.sharedSpace.updatePerson).toHaveBeenCalledWith(
        personId,
        expect.objectContaining({
          birthDate: '1990-01-01',
          birthDateSource: 'inherited',
          birthDateSourceProfileId: sourcePersonId,
        }),
      );
      expect(mocks.sharedSpace.updatePerson).not.toHaveBeenCalledWith(
        personId,
        expect.objectContaining({ name: 'Private Name' }),
      );
    });

    it('should skip existing space people when inherited candidates conflict', async () => {
      const spaceId = newUuid();
      const personId = newUuid();
      const identityId = newUuid();
      const person = factory.sharedSpacePerson({ id: personId, spaceId, identityId, nameSource: 'none' });

      mocks.sharedSpace.getSpacePersonMetadataBackfillPage.mockResolvedValue([person]);
      mocks.sharedSpace.getPersonById.mockResolvedValue(person);
      mocks.sharedSpace.getMetadataInheritanceCandidates.mockResolvedValue([
        {
          personId: newUuid(),
          userId: newUuid(),
          role: SharedSpaceRole.Editor,
          name: 'Alice One',
          birthDate: null,
          type: 'person',
          species: null,
          updatedAt: newDate(),
          supportingFaceCount: 1,
          isAssetAdder: false,
        },
        {
          personId: newUuid(),
          userId: newUuid(),
          role: SharedSpaceRole.Editor,
          name: 'Alice Two',
          birthDate: null,
          type: 'person',
          species: null,
          updatedAt: newDate(),
          supportingFaceCount: 1,
          isAssetAdder: false,
        },
      ]);

      const result = await sut.backfillSpacePersonMetadata({ limit: 50 });

      expect(result).toEqual({ processed: 1, inherited: 0, skipped: 1 });
      expect(mocks.sharedSpace.updatePerson).not.toHaveBeenCalled();
    });

    it('should prefer a personal profile name over a space-derived name at the same priority', async () => {
      const spaceId = newUuid();
      const personId = newUuid();
      const identityId = newUuid();
      const personalPersonId = newUuid();
      const otherSpacePersonId = newUuid();
      const person = factory.sharedSpacePerson({ id: personId, spaceId, identityId, nameSource: 'none' });

      mocks.sharedSpace.getSpacePersonMetadataBackfillPage.mockResolvedValue([person]);
      mocks.sharedSpace.getPersonById.mockResolvedValue(person);
      mocks.sharedSpace.getMetadataInheritanceCandidates.mockResolvedValue([
        {
          personId: otherSpacePersonId,
          sourceProfileType: 'space-person',
          sourceProfileId: otherSpacePersonId,
          userId: newUuid(),
          role: SharedSpaceRole.Owner,
          name: 'Space Name',
          birthDate: null,
          type: 'person',
          species: null,
          updatedAt: newDate(),
          supportingFaceCount: 1,
          isAssetAdder: true,
        },
        {
          personId: personalPersonId,
          sourceProfileType: 'user-person',
          sourceProfileId: personalPersonId,
          userId: newUuid(),
          role: SharedSpaceRole.Owner,
          name: 'Personal Name',
          birthDate: null,
          type: 'person',
          species: null,
          updatedAt: newDate(),
          supportingFaceCount: 1,
          isAssetAdder: true,
        },
      ]);
      mocks.sharedSpace.updatePerson.mockResolvedValue(person);

      const result = await sut.backfillSpacePersonMetadata({ limit: 50 });

      expect(result).toEqual({ processed: 1, inherited: 1, skipped: 0 });
      expect(mocks.sharedSpace.updatePerson).toHaveBeenCalledWith(
        personId,
        expect.objectContaining({
          name: 'Personal Name',
          nameSource: 'inherited',
          nameSourceProfileType: 'user-person',
          nameSourceProfileId: personalPersonId,
        }),
      );
    });

    it('should keep an inherited name when candidate names conflict', async () => {
      const spaceId = newUuid();
      const personId = newUuid();
      const identityId = newUuid();
      const person = factory.sharedSpacePerson({
        id: personId,
        spaceId,
        identityId,
        name: 'Existing Alice',
        nameSource: 'inherited',
      });

      mocks.sharedSpace.getSpacePersonMetadataBackfillPage.mockResolvedValue([person]);
      mocks.sharedSpace.getPersonById.mockResolvedValue(person);
      mocks.sharedSpace.getMetadataInheritanceCandidates.mockResolvedValue([
        {
          personId: newUuid(),
          userId: newUuid(),
          role: SharedSpaceRole.Editor,
          name: 'Alice One',
          birthDate: null,
          type: 'person',
          species: null,
          updatedAt: newDate(),
          supportingFaceCount: 1,
          isAssetAdder: false,
        },
        {
          personId: newUuid(),
          userId: newUuid(),
          role: SharedSpaceRole.Editor,
          name: 'Alice Two',
          birthDate: null,
          type: 'person',
          species: null,
          updatedAt: newDate(),
          supportingFaceCount: 1,
          isAssetAdder: false,
        },
      ]);

      const result = await sut.backfillSpacePersonMetadata({ limit: 50 });

      expect(result).toEqual({ processed: 1, inherited: 0, skipped: 1 });
      expect(mocks.sharedSpace.updatePerson).not.toHaveBeenCalled();
    });

    it('should not rewrite a person whose inherited metadata already matches the top candidate', async () => {
      const spaceId = newUuid();
      const personId = newUuid();
      const identityId = newUuid();
      const sourcePersonId = newUuid();
      const person = factory.sharedSpacePerson({
        id: personId,
        spaceId,
        identityId,
        name: 'Inherited Alice',
        nameSource: 'inherited',
        nameSourceProfileType: 'user-person',
        nameSourceProfileId: sourcePersonId,
        nameSourceUpdatedAt: newDate(),
        birthDate: '1990-01-01',
        birthDateSource: 'inherited',
        birthDateSourceProfileType: 'user-person',
        birthDateSourceProfileId: sourcePersonId,
        birthDateSourceUpdatedAt: newDate(),
      });

      mocks.sharedSpace.getSpacePersonMetadataBackfillPage.mockResolvedValue([person]);
      mocks.sharedSpace.getPersonById.mockResolvedValue(person);
      mocks.sharedSpace.getMetadataInheritanceCandidates.mockResolvedValue([
        {
          personId: sourcePersonId,
          sourceProfileType: 'user-person',
          sourceProfileId: sourcePersonId,
          userId: newUuid(),
          role: SharedSpaceRole.Owner,
          name: 'Inherited Alice',
          birthDate: new Date('1990-01-01'),
          type: 'person',
          species: null,
          updatedAt: newDate(),
          supportingFaceCount: 3,
          isAssetAdder: false,
        },
      ]);

      const result = await sut.backfillSpacePersonMetadata({ limit: 50 });

      expect(result).toEqual({ processed: 1, inherited: 0, skipped: 1 });
      expect(mocks.sharedSpace.updatePerson).not.toHaveBeenCalled();
    });

    it('should rewrite inherited metadata when the same value now comes from a different source profile', async () => {
      const spaceId = newUuid();
      const personId = newUuid();
      const identityId = newUuid();
      const oldSourcePersonId = newUuid();
      const newSourcePersonId = newUuid();
      const person = factory.sharedSpacePerson({
        id: personId,
        spaceId,
        identityId,
        name: 'Inherited Alice',
        nameSource: 'inherited',
        nameSourceProfileType: 'user-person',
        nameSourceProfileId: oldSourcePersonId,
        nameSourceUpdatedAt: newDate(),
      });

      mocks.sharedSpace.getSpacePersonMetadataBackfillPage.mockResolvedValue([person]);
      mocks.sharedSpace.getPersonById.mockResolvedValue(person);
      mocks.sharedSpace.getMetadataInheritanceCandidates.mockResolvedValue([
        {
          personId: newSourcePersonId,
          sourceProfileType: 'user-person',
          sourceProfileId: newSourcePersonId,
          userId: newUuid(),
          role: SharedSpaceRole.Owner,
          name: 'Inherited Alice',
          birthDate: null,
          type: 'person',
          species: null,
          updatedAt: newDate(),
          supportingFaceCount: 3,
          isAssetAdder: false,
        },
      ]);
      mocks.sharedSpace.updatePerson.mockResolvedValue(person);

      const result = await sut.backfillSpacePersonMetadata({ limit: 50 });

      expect(result).toEqual({ processed: 1, inherited: 1, skipped: 0 });
      expect(mocks.sharedSpace.updatePerson).toHaveBeenCalledWith(
        personId,
        expect.objectContaining({ nameSourceProfileId: newSourcePersonId }),
      );
    });

    it('should inherit only from type-compatible candidates during metadata backfill', async () => {
      const spaceId = newUuid();
      const personId = newUuid();
      const identityId = newUuid();
      const compatibleSourceId = newUuid();
      const person = factory.sharedSpacePerson({
        id: personId,
        spaceId,
        identityId,
        type: 'person',
        nameSource: 'none',
        birthDateSource: 'none',
      });

      mocks.sharedSpace.getSpacePersonMetadataBackfillPage.mockResolvedValue([person]);
      mocks.sharedSpace.getPersonById.mockResolvedValue(person);
      mocks.sharedSpace.getSpacePersonAssetAdderIds.mockResolvedValue([]);
      mocks.sharedSpace.getMetadataInheritanceCandidates.mockResolvedValue([
        {
          personId: newUuid(),
          userId: newUuid(),
          role: SharedSpaceRole.Owner,
          name: 'Pet Name',
          birthDate: null,
          type: 'pet',
          species: 'cat',
          updatedAt: newDate(),
          supportingFaceCount: 10,
          isAssetAdder: true,
        },
        {
          personId: compatibleSourceId,
          userId: newUuid(),
          role: SharedSpaceRole.Viewer,
          name: 'Person Name',
          birthDate: new Date('1992-02-03T00:00:00.000Z'),
          type: 'person',
          species: null,
          updatedAt: newDate(),
          supportingFaceCount: 1,
          isAssetAdder: false,
        },
      ]);
      mocks.sharedSpace.updatePerson.mockResolvedValue(person);

      const result = await sut.backfillSpacePersonMetadata({ limit: 50 });

      expect(result).toEqual({ processed: 1, inherited: 1, skipped: 0 });
      expect(mocks.sharedSpace.updatePerson).toHaveBeenCalledWith(
        personId,
        expect.objectContaining({
          name: 'Person Name',
          birthDate: '1992-02-03',
          nameSourceProfileId: compatibleSourceId,
          birthDateSourceProfileId: compatibleSourceId,
        }),
      );
      expect(mocks.sharedSpace.updatePerson).not.toHaveBeenCalledWith(
        personId,
        expect.objectContaining({ name: 'Pet Name' }),
      );
    });

    it('should preserve manual name and birth date during metadata backfill', async () => {
      const spaceId = newUuid();
      const personId = newUuid();
      const identityId = newUuid();
      const person = factory.sharedSpacePerson({
        id: personId,
        spaceId,
        identityId,
        name: 'Manual Alice',
        nameSource: 'manual',
        birthDate: '1988-08-08',
        birthDateSource: 'manual',
      });

      mocks.sharedSpace.getSpacePersonMetadataBackfillPage.mockResolvedValue([person]);
      mocks.sharedSpace.getPersonById.mockResolvedValue(person);
      mocks.sharedSpace.getSpacePersonAssetAdderIds.mockResolvedValue([]);
      mocks.sharedSpace.getMetadataInheritanceCandidates.mockResolvedValue([
        {
          personId: newUuid(),
          userId: newUuid(),
          role: SharedSpaceRole.Owner,
          name: 'Inherited Alice',
          birthDate: new Date('1999-09-09T00:00:00.000Z'),
          type: 'person',
          species: null,
          updatedAt: newDate(),
          supportingFaceCount: 10,
          isAssetAdder: true,
        },
      ]);

      const result = await sut.backfillSpacePersonMetadata({ limit: 50 });

      expect(result).toEqual({ processed: 1, inherited: 0, skipped: 1 });
      expect(mocks.sharedSpace.updatePerson).not.toHaveBeenCalled();
    });

    it('should clear stale inherited metadata when no candidates remain', async () => {
      const spaceId = newUuid();
      const personId = newUuid();
      const identityId = newUuid();
      const person = factory.sharedSpacePerson({
        id: personId,
        spaceId,
        identityId,
        name: 'Old Inherited',
        nameSource: 'inherited',
        nameSourceProfileId: newUuid(),
        birthDate: '1991-01-01',
        birthDateSource: 'inherited',
        birthDateSourceProfileId: newUuid(),
      });

      mocks.sharedSpace.getSpacePersonMetadataBackfillPage.mockResolvedValue([person]);
      mocks.sharedSpace.getPersonById.mockResolvedValue(person);
      mocks.sharedSpace.getSpacePersonAssetAdderIds.mockResolvedValue([]);
      mocks.sharedSpace.getMetadataInheritanceCandidates.mockResolvedValue([]);
      mocks.sharedSpace.updatePerson.mockResolvedValue(person);

      const result = await sut.backfillSpacePersonMetadata({ limit: 50 });

      expect(result).toEqual({ processed: 1, inherited: 1, skipped: 0 });
      expect(mocks.sharedSpace.updatePerson).toHaveBeenCalledWith(
        personId,
        expect.objectContaining({
          name: '',
          nameSource: 'none',
          nameSourceProfileId: null,
          birthDate: null,
          birthDateSource: 'none',
          birthDateSourceProfileId: null,
        }),
      );
    });

    it('should prefer asset-adder metadata at equal role face and source priority during metadata backfill', async () => {
      const spaceId = newUuid();
      const personId = newUuid();
      const identityId = newUuid();
      const assetAdderId = newUuid();
      const adderSourceId = newUuid();
      const person = factory.sharedSpacePerson({ id: personId, spaceId, identityId, nameSource: 'none' });

      mocks.sharedSpace.getSpacePersonMetadataBackfillPage.mockResolvedValue([person]);
      mocks.sharedSpace.getPersonById.mockResolvedValue(person);
      mocks.sharedSpace.getSpacePersonAssetAdderIds.mockResolvedValue([assetAdderId]);
      mocks.sharedSpace.getMetadataInheritanceCandidates.mockResolvedValue([
        {
          personId: newUuid(),
          userId: newUuid(),
          role: SharedSpaceRole.Viewer,
          name: 'Other Alice',
          birthDate: null,
          type: 'person',
          species: null,
          updatedAt: newDate(),
          supportingFaceCount: 1,
          isAssetAdder: false,
        },
        {
          personId: adderSourceId,
          userId: assetAdderId,
          role: SharedSpaceRole.Viewer,
          name: 'Adder Alice',
          birthDate: null,
          type: 'person',
          species: null,
          updatedAt: newDate(),
          supportingFaceCount: 1,
          isAssetAdder: true,
        },
      ]);
      mocks.sharedSpace.updatePerson.mockResolvedValue(person);

      await sut.backfillSpacePersonMetadata({ limit: 50 });

      expect(mocks.sharedSpace.getMetadataInheritanceCandidates).toHaveBeenCalledWith({
        spaceId,
        identityId,
        assetAdderIds: [assetAdderId],
      });
      expect(mocks.sharedSpace.updatePerson).toHaveBeenCalledWith(
        personId,
        expect.objectContaining({ name: 'Adder Alice', nameSourceProfileId: adderSourceId }),
      );
    });

    it('should queue the next chunk without starting the backfill automatically elsewhere', async () => {
      const person = factory.sharedSpacePerson({ identityId: newUuid() });
      mocks.sharedSpace.getSpacePersonMetadataBackfillPage.mockResolvedValue([person]);
      mocks.sharedSpace.getPersonById.mockResolvedValue(person);
      mocks.sharedSpace.getMetadataInheritanceCandidates.mockResolvedValue([]);

      const result = await sut.handleSharedSpacePersonMetadataBackfill({ limit: 1 });

      expect(result).toBe(JobStatus.Success);
      expect(mocks.job.queue).toHaveBeenCalledWith({
        name: JobName.SharedSpacePersonMetadataBackfill,
        data: { cursor: person.id, limit: 1 },
      });
    });

    it('should keep scoped identity metadata backfills scoped across chunks', async () => {
      const identityId = newUuid();
      const person = factory.sharedSpacePerson({ identityId });
      mocks.sharedSpace.getSpacePersonMetadataBackfillPage.mockResolvedValue([person]);
      mocks.sharedSpace.getPersonById.mockResolvedValue(person);
      mocks.sharedSpace.getMetadataInheritanceCandidates.mockResolvedValue([]);

      const result = await sut.handleSharedSpacePersonMetadataBackfill({ limit: 1, identityId } as never);

      expect(result).toBe(JobStatus.Success);
      expect(mocks.sharedSpace.getSpacePersonMetadataBackfillPage).toHaveBeenCalledWith({
        cursor: undefined,
        limit: 1,
        identityId,
      });
      expect(mocks.job.queue).toHaveBeenCalledWith({
        name: JobName.SharedSpacePersonMetadataBackfill,
        data: { cursor: person.id, limit: 1, identityId },
      });
    });

    it('should batch suggestion scans only for inherited name changes in the current page', async () => {
      const spaceId = newUuid();
      const scanPersonId = newUuid();
      const birthDateOnlyPersonId = newUuid();
      const hiddenPersonId = newUuid();
      const scanPerson = factory.sharedSpacePerson({
        id: scanPersonId,
        spaceId,
        identityId: 'identity-scan',
        name: '',
        nameSource: 'none',
        birthDateSource: 'none',
        isHidden: false,
        type: 'person',
      });
      const birthDateOnlyPerson = factory.sharedSpacePerson({
        id: birthDateOnlyPersonId,
        spaceId,
        identityId: 'identity-birth',
        name: 'Manual Name',
        nameSource: 'manual',
        birthDateSource: 'none',
        isHidden: false,
        type: 'person',
      });
      const hiddenPerson = factory.sharedSpacePerson({
        id: hiddenPersonId,
        spaceId,
        identityId: 'identity-hidden',
        name: '',
        nameSource: 'none',
        isHidden: true,
        type: 'person',
      });

      mocks.sharedSpace.getSpacePersonMetadataBackfillPage.mockResolvedValue([
        scanPerson,
        birthDateOnlyPerson,
        hiddenPerson,
      ]);
      mocks.sharedSpace.getPersonById.mockImplementation((id: string) => {
        return {
          [scanPersonId]: scanPerson,
          [birthDateOnlyPersonId]: birthDateOnlyPerson,
          [hiddenPersonId]: hiddenPerson,
        }[id] as any;
      });
      mocks.sharedSpace.getMetadataInheritanceCandidates
        .mockResolvedValueOnce([
          {
            personId: newUuid(),
            userId: newUuid(),
            role: SharedSpaceRole.Owner,
            name: 'Alice',
            birthDate: null,
            type: 'person',
            species: null,
            updatedAt: newDate(),
            supportingFaceCount: 2,
            isAssetAdder: false,
          },
        ])
        .mockResolvedValueOnce([
          {
            personId: newUuid(),
            userId: newUuid(),
            role: SharedSpaceRole.Owner,
            name: '',
            birthDate: new Date('1990-01-01'),
            type: 'person',
            species: null,
            updatedAt: newDate(),
            supportingFaceCount: 2,
            isAssetAdder: false,
          },
        ])
        .mockResolvedValueOnce([
          {
            personId: newUuid(),
            userId: newUuid(),
            role: SharedSpaceRole.Owner,
            name: 'Hidden Alice',
            birthDate: null,
            type: 'person',
            species: null,
            updatedAt: newDate(),
            supportingFaceCount: 2,
            isAssetAdder: false,
          },
        ]);
      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true }));
      mocks.systemMetadata.get.mockResolvedValue(suggestionsEnabled);
      mocks.sharedSpace.updatePerson.mockResolvedValue(scanPerson);

      const result = await sut.backfillSpacePersonMetadata({ limit: 50 });

      expect(result).toEqual({ processed: 3, inherited: 3, skipped: 0 });
      expect(mocks.job.queueAll).toHaveBeenCalledTimes(1);
      expect(mocks.job.queueAll).toHaveBeenCalledWith([
        { name: JobName.SpacePersonSuggestionScan, data: { id: scanPersonId } },
      ]);
      expect(mocks.job.queue).not.toHaveBeenCalledWith({ name: JobName.SpacePersonSuggestionScanQueueAll, data: {} });
    });

    it('should not queue repeated scans when inherited names are unchanged', async () => {
      const spaceId = newUuid();
      const personId = newUuid();
      const sourcePersonId = newUuid();
      const person = factory.sharedSpacePerson({
        id: personId,
        spaceId,
        identityId: 'identity-unchanged',
        name: 'Alice',
        nameSource: 'inherited',
        isHidden: false,
        type: 'person',
      });

      mocks.sharedSpace.getSpacePersonMetadataBackfillPage.mockResolvedValue([person]);
      mocks.sharedSpace.getPersonById.mockResolvedValue(person);
      mocks.sharedSpace.getMetadataInheritanceCandidates.mockResolvedValue([
        {
          personId: sourcePersonId,
          userId: newUuid(),
          role: SharedSpaceRole.Owner,
          name: 'Alice',
          birthDate: null,
          type: 'person',
          species: null,
          updatedAt: newDate(),
          supportingFaceCount: 3,
          isAssetAdder: false,
        },
      ]);
      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true }));
      mocks.systemMetadata.get.mockResolvedValue(suggestionsEnabled);
      mocks.sharedSpace.updatePerson.mockResolvedValue(person);

      await sut.backfillSpacePersonMetadata({ limit: 50 });

      expect(mocks.job.queueAll).not.toHaveBeenCalled();
      expect(mocks.job.queue).not.toHaveBeenCalledWith({ name: JobName.SpacePersonSuggestionScanQueueAll, data: {} });
    });

    const noInheritedScanCases: Array<{
      name: string;
      faceRecognitionEnabled: boolean;
      suggestionMaxDistance: number;
      suggestionsEnabled?: boolean;
    }> = [
      { name: 'disabled suggestion band', faceRecognitionEnabled: true, suggestionMaxDistance: 0.5 },
      { name: 'disabled space', faceRecognitionEnabled: false, suggestionMaxDistance: 0.8 },
      {
        name: 'suggestions toggled off (valid band)',
        faceRecognitionEnabled: true,
        suggestionMaxDistance: 0.8,
        suggestionsEnabled: false,
      },
    ];

    // Was a single `it` looping over all 3 cases (see git history for the loop form). Split into
    // it.each to match the sibling `updateSpacePerson` fix — each scenario gets its own name and
    // timeout instead of sharing one budget across the whole table.
    it.each(noInheritedScanCases)('should not queue a scan for inherited name changes ($name)', async (testCase) => {
      const spaceId = newUuid();
      const person = makeSpacePersonMetadataBackfillScanCandidate(newUuid(), spaceId);
      mocks.sharedSpace.getSpacePersonMetadataBackfillPage.mockResolvedValue([person]);
      mocks.sharedSpace.getPersonById.mockResolvedValue(person);
      mocks.sharedSpace.getMetadataInheritanceCandidates.mockResolvedValue([
        {
          personId: newUuid(),
          userId: newUuid(),
          role: SharedSpaceRole.Owner,
          name: 'Alice',
          birthDate: null,
          type: 'person',
          species: null,
          updatedAt: newDate(),
          supportingFaceCount: 3,
          isAssetAdder: false,
        },
      ]);
      mocks.sharedSpace.getById.mockResolvedValue(
        factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: testCase.faceRecognitionEnabled }),
      );
      mocks.systemMetadata.get.mockResolvedValue({
        machineLearning: {
          enabled: true,
          facialRecognition: {
            enabled: true,
            maxDistance: 0.5,
            minFaces: 3,
            suggestions: {
              enabled: testCase.suggestionsEnabled ?? true,
              maxDistance: testCase.suggestionMaxDistance,
            },
          },
        },
      });
      mocks.sharedSpace.updatePerson.mockResolvedValue(person);

      await sut.backfillSpacePersonMetadata({ limit: 50 });

      expect(mocks.job.queueAll).not.toHaveBeenCalled();
      expect(mocks.job.queue).not.toHaveBeenCalledWith({
        name: JobName.SpacePersonSuggestionScanQueueAll,
        data: {},
      });
    });
  });

  describe('mergeSpacePeople delegation', () => {
    beforeEach(() => {
      // A successful in-space merge records a PersonMerge activity; the strict auto-mock fails on any
      // unmocked repository call, so give logActivity an implementation for the delegating cases below.
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);
    });

    it('rejects viewer-initiated requests before delegation', async () => {
      const identityMergePropagation = useIdentityMergePropagation(sut);
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Viewer }));

      await expect(
        sut.mergeSpacePeople(factory.auth(), 'space-1', 'target-person', { ids: ['source-person'] }),
      ).rejects.toThrow('Insufficient role');

      expect(identityMergePropagation.mergeSpacePeople).not.toHaveBeenCalled();
    });

    it('rejects an empty source list before delegation', async () => {
      const identityMergePropagation = useIdentityMergePropagation(sut);
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Editor }));

      await expect(sut.mergeSpacePeople(factory.auth(), 'space-1', 'target-person', { ids: [] })).rejects.toThrow(
        BadRequestException,
      );

      expect(identityMergePropagation.mergeSpacePeople).not.toHaveBeenCalled();
    });

    it('rejects source ids equal to the target id before delegation', async () => {
      const identityMergePropagation = useIdentityMergePropagation(sut);
      const spaceId = newUuid();
      const personId = newUuid();
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Editor }));
      mocks.sharedSpace.getPersonById.mockResolvedValue(factory.sharedSpacePerson({ id: personId, spaceId }));

      await expect(sut.mergeSpacePeople(factory.auth(), spaceId, personId, { ids: [personId] })).rejects.toThrow(
        'Cannot merge a person into themselves',
      );

      expect(identityMergePropagation.mergeSpacePeople).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.logActivity).not.toHaveBeenCalled();
    });

    it('rejects missing target or source people before delegation', async () => {
      const identityMergePropagation = useIdentityMergePropagation(sut);
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Editor }));
      mocks.sharedSpace.getPersonById.mockResolvedValueOnce(void 0);

      await expect(
        sut.mergeSpacePeople(factory.auth(), 'space-1', 'target-person', { ids: ['source-person'] }),
      ).rejects.toThrow('Person not found');

      const spaceId = newUuid();
      const targetId = newUuid();
      const sourceId = newUuid();
      const target = factory.sharedSpacePerson({ id: targetId, spaceId });
      mocks.sharedSpace.getPersonById.mockReset();
      mocks.sharedSpace.getPersonById.mockResolvedValueOnce(target).mockResolvedValueOnce(void 0);

      await expect(sut.mergeSpacePeople(factory.auth(), spaceId, targetId, { ids: [sourceId] })).rejects.toThrow(
        'Source person not found in this space',
      );

      expect(identityMergePropagation.mergeSpacePeople).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.logActivity).not.toHaveBeenCalled();
    });

    // A mis-classified pet is corrected by merging it into the right person (and vice versa), with the
    // target's type surviving — the behaviour the classic merge has always had and that
    // pet-detection.e2e-spec.ts pins. The space endpoint used to be the odd one out and refused.
    it('delegates mixed person and pet space merges so the target type wins', async () => {
      const identityMergePropagation = useIdentityMergePropagation(sut);
      const auth = factory.auth();
      const spaceId = newUuid();
      const targetId = newUuid();
      const sourceId = newUuid();
      const target = factory.sharedSpacePerson({ id: targetId, spaceId, type: 'person' });
      const source = factory.sharedSpacePerson({ id: sourceId, spaceId, type: 'pet' });

      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Editor }));
      mocks.sharedSpace.getPersonById.mockResolvedValueOnce(target).mockResolvedValueOnce(source);

      await expect(sut.mergeSpacePeople(auth, spaceId, targetId, { ids: [sourceId] })).resolves.not.toThrow();

      expect(identityMergePropagation.mergeSpacePeople).toHaveBeenCalledWith(
        auth,
        spaceId,
        targetId,
        [sourceId],
        expect.any(Function),
      );
    });

    // #733 review H1: the cross-owner toggle must be resolved BEFORE the merge transaction opens. The authorizer
    // runs inside that transaction while it holds the instance-wide advisory lock, and a config read there needs a
    // second pool connection a saturated pool cannot grant — deadlocking every merge (#595). So the service reads
    // the config eagerly and hands the authorizer an already-resolved value; invoking it does no further config I/O.
    it('resolves the cross-owner toggle before delegating to the planner (not inside the merge transaction)', async () => {
      mocks.systemMetadata.get.mockResolvedValue({ server: { mergePeopleAcrossOwners: false } });
      const identityMergePropagation = useIdentityMergePropagation(sut);
      const auth = factory.auth();
      const spaceId = newUuid();
      const targetId = newUuid();
      const sourceId = newUuid();
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Editor }));
      mocks.sharedSpace.getPersonById
        .mockResolvedValueOnce(factory.sharedSpacePerson({ id: targetId, spaceId }))
        .mockResolvedValueOnce(factory.sharedSpacePerson({ id: sourceId, spaceId }));

      await sut.mergeSpacePeople(auth, spaceId, targetId, { ids: [sourceId] });

      expect(mocks.systemMetadata.get).toHaveBeenCalled();
      const readsBeforeAuthorize = mocks.systemMetadata.get.mock.calls.length;
      const authorize = identityMergePropagation.mergeSpacePeople.mock.calls[0][4] as SpaceMergeAuthorizerFn;
      await authorize({
        collapsedOwnerIds: ['owner-b'],
        repointedOwnerIds: [],
        unrepairableSpaceCollapseIds: [],
      }).catch(() => {});
      expect(mocks.systemMetadata.get).toHaveBeenCalledTimes(readsBeforeAuthorize);
    });

    // §5.4 parity: the in-space merge propagates out to every scope the identities are attached to, including
    // other users' libraries. Before #733 it could silently merge two of another user's people — no toggle, no
    // confirmation. It now hands the planner the same cross-owner authorizer every other merge path uses.
    it('does not gate an in-space merge that only re-points another owner’s person', async () => {
      mocks.systemMetadata.get.mockResolvedValue({ server: { mergePeopleAcrossOwners: false } });
      const identityMergePropagation = useIdentityMergePropagation(sut);
      const auth = factory.auth();
      const spaceId = newUuid();
      const targetId = newUuid();
      const sourceId = newUuid();
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Editor }));
      mocks.sharedSpace.getPersonById
        .mockResolvedValueOnce(factory.sharedSpacePerson({ id: targetId, spaceId }))
        .mockResolvedValueOnce(factory.sharedSpacePerson({ id: sourceId, spaceId }));
      await sut.mergeSpacePeople(auth, spaceId, targetId, { ids: [sourceId] });
      const authorize = identityMergePropagation.mergeSpacePeople.mock.calls[0][4] as SpaceMergeAuthorizerFn;

      await expect(
        authorize({ collapsedOwnerIds: [], repointedOwnerIds: ['owner-b'], unrepairableSpaceCollapseIds: [] }),
      ).resolves.toBeUndefined();
    });

    it('blocks an in-space merge that would combine two of another owner’s people when the toggle is off', async () => {
      mocks.systemMetadata.get.mockResolvedValue({ server: { mergePeopleAcrossOwners: false } });
      const identityMergePropagation = useIdentityMergePropagation(sut);
      const auth = factory.auth();
      const spaceId = newUuid();
      const targetId = newUuid();
      const sourceId = newUuid();
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Editor }));
      mocks.sharedSpace.getPersonById
        .mockResolvedValueOnce(factory.sharedSpacePerson({ id: targetId, spaceId }))
        .mockResolvedValueOnce(factory.sharedSpacePerson({ id: sourceId, spaceId }));
      await sut.mergeSpacePeople(auth, spaceId, targetId, { ids: [sourceId] });
      const authorize = identityMergePropagation.mergeSpacePeople.mock.calls[0][4] as SpaceMergeAuthorizerFn;

      await expect(
        authorize({ collapsedOwnerIds: ['owner-b'], repointedOwnerIds: [], unrepairableSpaceCollapseIds: [] }),
      ).rejects.toBeInstanceOf(ForbiddenException);
    });

    it('commits an in-space (b) collapse once the toggle is on and the merge is confirmed', async () => {
      mocks.systemMetadata.get.mockResolvedValue({ server: { mergePeopleAcrossOwners: true } });
      const identityMergePropagation = useIdentityMergePropagation(sut);
      const auth = factory.auth();
      const spaceId = newUuid();
      const targetId = newUuid();
      const sourceId = newUuid();
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Editor }));
      mocks.sharedSpace.getPersonById
        .mockResolvedValueOnce(factory.sharedSpacePerson({ id: targetId, spaceId }))
        .mockResolvedValueOnce(factory.sharedSpacePerson({ id: sourceId, spaceId }));
      await sut.mergeSpacePeople(auth, spaceId, targetId, { ids: [sourceId], confirmCrossOwner: true });
      const authorize = identityMergePropagation.mergeSpacePeople.mock.calls[0][4] as SpaceMergeAuthorizerFn;

      await expect(
        authorize({ collapsedOwnerIds: ['owner-b'], repointedOwnerIds: [], unrepairableSpaceCollapseIds: [] }),
      ).resolves.toBeUndefined();
    });

    // Parity with the scoped/classic 409 tests: the toggle is on but the merge is not confirmed, so the in-space
    // endpoint must surface the confirmation-required conflict rather than silently committing (#733).
    it('requires explicit confirmation for an in-space (b) collapse when the toggle is on but not confirmed', async () => {
      mocks.systemMetadata.get.mockResolvedValue({ server: { mergePeopleAcrossOwners: true } });
      const identityMergePropagation = useIdentityMergePropagation(sut);
      const auth = factory.auth();
      const spaceId = newUuid();
      const targetId = newUuid();
      const sourceId = newUuid();
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Editor }));
      mocks.sharedSpace.getPersonById
        .mockResolvedValueOnce(factory.sharedSpacePerson({ id: targetId, spaceId }))
        .mockResolvedValueOnce(factory.sharedSpacePerson({ id: sourceId, spaceId }));
      await sut.mergeSpacePeople(auth, spaceId, targetId, { ids: [sourceId] });
      const authorize = identityMergePropagation.mergeSpacePeople.mock.calls[0][4] as SpaceMergeAuthorizerFn;

      const error = await authorize({
        collapsedOwnerIds: ['owner-b'],
        repointedOwnerIds: [],
        unrepairableSpaceCollapseIds: [],
      }).catch((error_: unknown) => error_);

      expect(error).toBeInstanceOf(ConflictException);
      expect((error as ConflictException).getResponse()).toMatchObject({
        code: CROSS_OWNER_MERGE_ERROR_CODE.confirmationRequired,
      });
    });

    // #733 review P1: an in-space merge whose fan-out would collapse a *different* space the actor cannot edit is
    // now governed by the same admin toggle as an other-owner collapse — blocked when off, permitted (with
    // confirmation) when on — rather than a toggle-independent hard block.
    it('blocks an in-space merge whose fan-out collapses an un-editable space when the toggle is off', async () => {
      mocks.systemMetadata.get.mockResolvedValue({ server: { mergePeopleAcrossOwners: false } });
      const identityMergePropagation = useIdentityMergePropagation(sut);
      const auth = factory.auth();
      const spaceId = newUuid();
      const targetId = newUuid();
      const sourceId = newUuid();
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Editor }));
      mocks.sharedSpace.getPersonById
        .mockResolvedValueOnce(factory.sharedSpacePerson({ id: targetId, spaceId }))
        .mockResolvedValueOnce(factory.sharedSpacePerson({ id: sourceId, spaceId }));
      await sut.mergeSpacePeople(auth, spaceId, targetId, { ids: [sourceId] });
      const authorize = identityMergePropagation.mergeSpacePeople.mock.calls[0][4] as SpaceMergeAuthorizerFn;

      const error = await authorize({
        collapsedOwnerIds: [],
        repointedOwnerIds: [],
        unrepairableSpaceCollapseIds: ['other-space'],
      }).catch((error_: unknown) => error_);

      expect(error).toBeInstanceOf(ForbiddenException);
      expect((error as ForbiddenException).getResponse()).toMatchObject({
        code: CROSS_OWNER_MERGE_ERROR_CODE.blocked,
      });
    });

    it('commits an in-space merge whose fan-out collapses an un-editable space once the toggle is on and confirmed', async () => {
      mocks.systemMetadata.get.mockResolvedValue({ server: { mergePeopleAcrossOwners: true } });
      const identityMergePropagation = useIdentityMergePropagation(sut);
      const auth = factory.auth();
      const spaceId = newUuid();
      const targetId = newUuid();
      const sourceId = newUuid();
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Editor }));
      mocks.sharedSpace.getPersonById
        .mockResolvedValueOnce(factory.sharedSpacePerson({ id: targetId, spaceId }))
        .mockResolvedValueOnce(factory.sharedSpacePerson({ id: sourceId, spaceId }));
      await sut.mergeSpacePeople(auth, spaceId, targetId, { ids: [sourceId], confirmCrossOwner: true });
      const authorize = identityMergePropagation.mergeSpacePeople.mock.calls[0][4] as SpaceMergeAuthorizerFn;

      await expect(
        authorize({ collapsedOwnerIds: [], repointedOwnerIds: [], unrepairableSpaceCollapseIds: ['other-space'] }),
      ).resolves.toBeUndefined();
    });

    it('delegates editor-initiated merges after validating source people belong to the initiating space', async () => {
      const identityMergePropagation = useIdentityMergePropagation(sut);
      const auth = factory.auth();
      const spaceId = newUuid();
      const targetId = newUuid();
      const sourceId = newUuid();
      const target = factory.sharedSpacePerson({ id: targetId, spaceId });
      const source = factory.sharedSpacePerson({ id: sourceId, spaceId });

      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Editor }));
      mocks.sharedSpace.getPersonById.mockResolvedValueOnce(target).mockResolvedValueOnce(source);
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      await sut.mergeSpacePeople(auth, spaceId, targetId, { ids: [sourceId] });

      expect(identityMergePropagation.mergeSpacePeople).toHaveBeenCalledWith(
        auth,
        spaceId,
        targetId,
        [sourceId],
        expect.any(Function),
      );
      expect(mocks.sharedSpace.reassignPersonFaces).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.deletePerson).not.toHaveBeenCalled();
      expect(mocks.faceIdentity.mergeIdentities).not.toHaveBeenCalled();
      expect(mocks.job.queue).not.toHaveBeenCalledWith({ name: JobName.SharedSpacePersonDedup, data: { spaceId } });
      expect(mocks.sharedSpace.logActivity).toHaveBeenCalledWith(
        expect.objectContaining({ type: SharedSpaceActivityType.PersonMerge }),
      );
    });

    it('keeps automatic shared-space reconciliation conservative', async () => {
      const identityMergePropagation = useIdentityMergePropagation(sut);
      setupStrictReconciliationFixture(mocks);

      await sut.handleSharedSpaceIdentityReconciliation({ spaceId: 'space-1', userId: 'member-1' });

      expect(mocks.faceIdentity.getMergeConflicts).toHaveBeenCalledWith({
        targetIdentityId: 'space-identity',
        sourceIdentityIds: ['local-identity'],
      });
      expect(identityMergePropagation.mergeSpacePeople).not.toHaveBeenCalled();
      expect(mocks.faceIdentity.mergeIdentities).toHaveBeenCalledWith({
        targetIdentityId: 'space-identity',
        sourceIdentityIds: ['local-identity'],
        source: 'shared-space-evidence',
      });
    });

    it('rejects source people from other spaces before delegation', async () => {
      const identityMergePropagation = useIdentityMergePropagation(sut);
      const spaceId = newUuid();
      const otherSpaceId = newUuid();
      const targetId = newUuid();
      const sourceId = newUuid();
      const target = factory.sharedSpacePerson({ id: targetId, spaceId });
      const wrongSpaceSource = factory.sharedSpacePerson({ id: sourceId, spaceId: otherSpaceId });

      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Editor }));
      mocks.sharedSpace.getPersonById.mockResolvedValueOnce(target).mockResolvedValueOnce(wrongSpaceSource);

      await expect(sut.mergeSpacePeople(factory.auth(), spaceId, targetId, { ids: [sourceId] })).rejects.toThrow(
        BadRequestException,
      );

      expect(identityMergePropagation.mergeSpacePeople).not.toHaveBeenCalled();
    });
  });

  describe('setSpacePersonAlias', () => {
    it('should require membership', async () => {
      mocks.sharedSpace.getMember.mockResolvedValue(void 0);

      await expect(sut.setSpacePersonAlias(factory.auth(), 'space-1', 'person-1', { alias: 'Nick' })).rejects.toThrow(
        'Not a member',
      );
    });

    it('should throw when person not found', async () => {
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Viewer }));
      mocks.sharedSpace.getPersonById.mockResolvedValue(void 0);

      await expect(sut.setSpacePersonAlias(factory.auth(), 'space-1', 'person-1', { alias: 'Nick' })).rejects.toThrow(
        'Person not found',
      );
    });

    it('should upsert alias for user', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const personId = newUuid();
      const person = factory.sharedSpacePerson({ id: personId, spaceId });
      const aliasResult = factory.sharedSpacePersonAlias({ personId, userId: auth.user.id, alias: 'Nick' });

      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Viewer }));
      mocks.sharedSpace.getPersonById.mockResolvedValue(person);
      mocks.sharedSpace.upsertAlias.mockResolvedValue(aliasResult);

      await sut.setSpacePersonAlias(auth, spaceId, personId, { alias: 'Nick' });

      expect(mocks.sharedSpace.upsertAlias).toHaveBeenCalledWith({
        personId,
        userId: auth.user.id,
        alias: 'Nick',
      });
    });
  });

  describe('deleteSpacePersonAlias', () => {
    it('should require membership', async () => {
      mocks.sharedSpace.getMember.mockResolvedValue(void 0);

      await expect(sut.deleteSpacePersonAlias(factory.auth(), 'space-1', 'person-1')).rejects.toThrow('Not a member');
    });

    it('should delete alias for user', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const personId = newUuid();

      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Viewer }));
      mocks.sharedSpace.deleteAlias.mockResolvedValue(void 0);

      await sut.deleteSpacePersonAlias(auth, spaceId, personId);

      expect(mocks.sharedSpace.deleteAlias).toHaveBeenCalledWith(personId, auth.user.id);
    });
  });

  describe('getSpacePersonAssets', () => {
    it('should require membership', async () => {
      mocks.sharedSpace.getMember.mockResolvedValue(void 0);

      await expect(sut.getSpacePersonAssets(factory.auth(), 'space-1', 'person-1')).rejects.toThrow('Not a member');
    });

    it('should throw when person not found', async () => {
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Viewer }));
      mocks.sharedSpace.getPersonById.mockResolvedValue(void 0);

      await expect(sut.getSpacePersonAssets(factory.auth(), 'space-1', 'person-1')).rejects.toThrow('Person not found');
    });

    it('should return asset IDs for the person', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const personId = newUuid();
      const person = factory.sharedSpacePerson({ id: personId, spaceId });

      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Viewer }));
      mocks.sharedSpace.getPersonById.mockResolvedValue(person);
      mocks.sharedSpace.getPersonAssetIds.mockResolvedValue([{ assetId: 'a1' }, { assetId: 'a2' }]);

      const result = await sut.getSpacePersonAssets(auth, spaceId, personId);

      expect(result).toEqual(['a1', 'a2']);
    });
  });

  describe('response mapping', () => {
    it('should return ISO 8601 strings for member joinedAt', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const joinedDate = new Date('2024-06-15T10:30:00.000Z');
      const space = factory.sharedSpace({ id: spaceId });

      mocks.sharedSpace.getAllByUserId.mockResolvedValue([space]);
      mocks.sharedSpace.getMembers.mockResolvedValue([
        makeMemberResult({ spaceId, userId: auth.user.id, role: SharedSpaceRole.Owner, joinedAt: joinedDate }),
      ]);
      mocks.sharedSpace.getAssetSummary.mockResolvedValue({ count: 0, recentAssets: [] });
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ lastViewedAt: null }));

      const result = await sut.getAll(auth);

      expect(result[0]!.members![0]!.joinedAt).toBe('2024-06-15T10:30:00.000Z');
      expect(typeof result[0]!.members![0]!.joinedAt).toBe('string');
    });

    it('should return ISO 8601 strings for space createdAt', async () => {
      const auth = factory.auth();
      const createdDate = new Date('2024-01-01T00:00:00.000Z');
      const space = factory.sharedSpace({ createdAt: createdDate });

      mocks.sharedSpace.getAllByUserId.mockResolvedValue([space]);
      mocks.sharedSpace.getMembers.mockResolvedValue([
        makeMemberResult({ spaceId: space.id, userId: auth.user.id, role: SharedSpaceRole.Owner }),
      ]);
      mocks.sharedSpace.getAssetSummary.mockResolvedValue({ count: 0, recentAssets: [] });
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ lastViewedAt: null }));

      const result = await sut.getAll(auth);

      expect(result[0]!.createdAt).toBe('2024-01-01T00:00:00.000Z');
      expect(typeof result[0]!.createdAt).toBe('string');
    });
  });

  describe('getAssetCount (with library-linked assets)', () => {
    it('should call repository getAssetCount which includes library assets', async () => {
      const auth = factory.auth();
      const space = factory.sharedSpace();
      const member = makeMemberResult({ spaceId: space.id, userId: auth.user.id });

      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getMember.mockResolvedValue(member);
      mocks.sharedSpace.getMembers.mockResolvedValue([member]);
      mocks.sharedSpace.getAssetSummary.mockResolvedValue({ count: 117_000, recentAssets: [] });
      mocks.sharedSpace.getNewAssetCount.mockResolvedValue(0);

      const result = await sut.get(auth, space.id);

      expect(result.assetCount).toBe(117_000);
      expect(mocks.sharedSpace.getAssetSummary).toHaveBeenCalledWith(space.id);
    });
  });

  describe('isAssetInSpace (with library-linked assets)', () => {
    it('should validate thumbnail from library-linked asset', async () => {
      const auth = factory.auth();
      const space = factory.sharedSpace();
      const member = makeMemberResult({
        spaceId: space.id,
        userId: auth.user.id,
        role: SharedSpaceRole.Owner,
      });
      const thumbnailAssetId = newUuid();

      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getMember.mockResolvedValue(member);
      mocks.sharedSpace.isAssetInSpace.mockResolvedValue(true);
      mocks.sharedSpace.update.mockResolvedValue(space);
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0 as any);

      await sut.update(auth, space.id, { thumbnailAssetId });

      expect(mocks.sharedSpace.isAssetInSpace).toHaveBeenCalledWith(space.id, thumbnailAssetId);
    });

    it('should reject thumbnail not in space or linked library', async () => {
      const auth = factory.auth();
      const space = factory.sharedSpace();
      const member = makeMemberResult({
        spaceId: space.id,
        userId: auth.user.id,
        role: SharedSpaceRole.Owner,
      });

      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getMember.mockResolvedValue(member);
      mocks.sharedSpace.isAssetInSpace.mockResolvedValue(false);

      await expect(sut.update(auth, space.id, { thumbnailAssetId: newUuid() })).rejects.toThrow(BadRequestException);
    });
  });

  describe('linkLibrary', () => {
    it('should link a library when user is admin and space owner', async () => {
      const auth = factory.auth({ user: { isAdmin: true } });
      const space = factory.sharedSpace();
      const library = factory.library();
      const member = makeMemberResult({
        spaceId: space.id,
        userId: auth.user.id,
        role: SharedSpaceRole.Owner,
      });

      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getMember.mockResolvedValue(member);
      mocks.library.get.mockResolvedValue(library);
      mocks.sharedSpace.addLibrary.mockResolvedValue(
        factory.sharedSpaceLibrary({ spaceId: space.id, libraryId: library.id }),
      );

      await sut.linkLibrary(auth, space.id, { libraryId: library.id });

      expect(mocks.sharedSpace.addLibrary).toHaveBeenCalledWith({
        spaceId: space.id,
        libraryId: library.id,
        addedById: auth.user.id,
      });
    });

    it('should link a library when user is admin and space editor', async () => {
      const auth = factory.auth({ user: { isAdmin: true } });
      const space = factory.sharedSpace();
      const library = factory.library();
      const member = makeMemberResult({
        spaceId: space.id,
        userId: auth.user.id,
        role: SharedSpaceRole.Editor,
      });

      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getMember.mockResolvedValue(member);
      mocks.library.get.mockResolvedValue(library);
      mocks.sharedSpace.addLibrary.mockResolvedValue(
        factory.sharedSpaceLibrary({ spaceId: space.id, libraryId: library.id }),
      );

      await sut.linkLibrary(auth, space.id, { libraryId: library.id });

      expect(mocks.sharedSpace.addLibrary).toHaveBeenCalled();
    });

    it('should reject when user is not admin', async () => {
      const auth = factory.auth({ user: { isAdmin: false } });
      const space = factory.sharedSpace();

      await expect(sut.linkLibrary(auth, space.id, { libraryId: newUuid() })).rejects.toThrow(ForbiddenException);
    });

    it('should reject when user is admin but only a viewer', async () => {
      const auth = factory.auth({ user: { isAdmin: true } });
      const space = factory.sharedSpace();
      const member = makeMemberResult({
        spaceId: space.id,
        userId: auth.user.id,
        role: SharedSpaceRole.Viewer,
      });

      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getMember.mockResolvedValue(member);

      await expect(sut.linkLibrary(auth, space.id, { libraryId: newUuid() })).rejects.toThrow(ForbiddenException);
    });

    it('should reject when user is admin but not a space member', async () => {
      const auth = factory.auth({ user: { isAdmin: true } });
      const space = factory.sharedSpace();

      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getMember.mockResolvedValue(void 0);

      await expect(sut.linkLibrary(auth, space.id, { libraryId: newUuid() })).rejects.toThrow(ForbiddenException);
    });

    it('should reject linking a non-existent library', async () => {
      const auth = factory.auth({ user: { isAdmin: true } });
      const space = factory.sharedSpace();
      const member = makeMemberResult({
        spaceId: space.id,
        userId: auth.user.id,
        role: SharedSpaceRole.Owner,
      });

      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getMember.mockResolvedValue(member);
      mocks.library.get.mockResolvedValue(void 0);

      await expect(sut.linkLibrary(auth, space.id, { libraryId: newUuid() })).rejects.toThrow(BadRequestException);
    });

    it('should reject linking to a non-existent space', async () => {
      const auth = factory.auth({ user: { isAdmin: true } });

      mocks.sharedSpace.getById.mockResolvedValue(void 0);

      await expect(sut.linkLibrary(auth, newUuid(), { libraryId: newUuid() })).rejects.toThrow();
    });

    it('should silently no-op when linking the same library twice', async () => {
      const auth = factory.auth({ user: { isAdmin: true } });
      const space = factory.sharedSpace({ faceRecognitionEnabled: true });
      const library = factory.library();
      const member = makeMemberResult({
        spaceId: space.id,
        userId: auth.user.id,
        role: SharedSpaceRole.Owner,
      });

      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getMember.mockResolvedValue(member);
      mocks.library.get.mockResolvedValue(library);
      mocks.sharedSpace.addLibrary.mockResolvedValue(void 0 as any);

      await expect(sut.linkLibrary(auth, space.id, { libraryId: library.id })).resolves.not.toThrow();

      expect(mocks.job.queue).not.toHaveBeenCalled();
      expect(mocks.job.queue).not.toHaveBeenCalledWith(
        expect.objectContaining({ name: JobName.SharedSpaceLibraryFaceSync }),
      );
    });

    it('should allow linking the same library to different spaces', async () => {
      const auth = factory.auth({ user: { isAdmin: true } });
      const space1 = factory.sharedSpace();
      const space2 = factory.sharedSpace();
      const library = factory.library();

      for (const space of [space1, space2]) {
        const member = makeMemberResult({
          spaceId: space.id,
          userId: auth.user.id,
          role: SharedSpaceRole.Owner,
        });

        mocks.sharedSpace.getById.mockResolvedValue(space);
        mocks.sharedSpace.getMember.mockResolvedValue(member);
        mocks.library.get.mockResolvedValue(library);
        mocks.sharedSpace.addLibrary.mockResolvedValue(
          factory.sharedSpaceLibrary({ spaceId: space.id, libraryId: library.id }),
        );

        await sut.linkLibrary(auth, space.id, { libraryId: library.id });
      }

      expect(mocks.sharedSpace.addLibrary).toHaveBeenCalledTimes(2);
    });

    it('should allow linking different libraries to the same space', async () => {
      const auth = factory.auth({ user: { isAdmin: true } });
      const space = factory.sharedSpace();
      const lib1 = factory.library();
      const lib2 = factory.library();
      const member = makeMemberResult({
        spaceId: space.id,
        userId: auth.user.id,
        role: SharedSpaceRole.Owner,
      });

      for (const lib of [lib1, lib2]) {
        mocks.sharedSpace.getById.mockResolvedValue(space);
        mocks.sharedSpace.getMember.mockResolvedValue(member);
        mocks.library.get.mockResolvedValue(lib);
        mocks.sharedSpace.addLibrary.mockResolvedValue(
          factory.sharedSpaceLibrary({ spaceId: space.id, libraryId: lib.id }),
        );

        await sut.linkLibrary(auth, space.id, { libraryId: lib.id });
      }

      expect(mocks.sharedSpace.addLibrary).toHaveBeenCalledTimes(2);
    });

    it('should queue face sync job when space has face recognition enabled', async () => {
      const auth = factory.auth({ user: { isAdmin: true } });
      const space = factory.sharedSpace({ faceRecognitionEnabled: true });
      const library = factory.library();
      const member = makeMemberResult({
        spaceId: space.id,
        userId: auth.user.id,
        role: SharedSpaceRole.Owner,
      });

      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getMember.mockResolvedValue(member);
      mocks.library.get.mockResolvedValue(library);
      mocks.sharedSpace.addLibrary.mockResolvedValue(
        factory.sharedSpaceLibrary({ spaceId: space.id, libraryId: library.id }),
      );

      await sut.linkLibrary(auth, space.id, { libraryId: library.id });

      expect(mocks.job.queue).toHaveBeenCalledTimes(1);
      expect(mocks.job.queue).toHaveBeenCalledWith({
        name: JobName.SharedSpaceLibraryFaceSync,
        data: { spaceId: space.id, libraryId: library.id },
      });
    });

    it('should not queue face sync job when face recognition is disabled', async () => {
      const auth = factory.auth({ user: { isAdmin: true } });
      const space = factory.sharedSpace({ faceRecognitionEnabled: false });
      const library = factory.library();
      const member = makeMemberResult({
        spaceId: space.id,
        userId: auth.user.id,
        role: SharedSpaceRole.Owner,
      });

      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getMember.mockResolvedValue(member);
      mocks.library.get.mockResolvedValue(library);
      mocks.sharedSpace.addLibrary.mockResolvedValue(
        factory.sharedSpaceLibrary({ spaceId: space.id, libraryId: library.id }),
      );

      await sut.linkLibrary(auth, space.id, { libraryId: library.id });

      expect(mocks.job.queue).not.toHaveBeenCalled();
      expect(mocks.job.queue).not.toHaveBeenCalledWith(
        expect.objectContaining({ name: JobName.SharedSpaceLibraryFaceSync }),
      );
    });
  });

  describe('unlinkLibrary', () => {
    it('should unlink a library when user is admin and space owner', async () => {
      const auth = factory.auth({ user: { isAdmin: true } });
      const space = factory.sharedSpace();
      const libraryId = newUuid();
      const member = makeMemberResult({
        spaceId: space.id,
        userId: auth.user.id,
        role: SharedSpaceRole.Owner,
      });

      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getMember.mockResolvedValue(member);
      mocks.sharedSpace.removeLibrary.mockResolvedValue([] as any);
      mocks.sharedSpace.removePersonFacesByLibrary.mockResolvedValue(void 0 as any);
      mocks.sharedSpace.deleteOrphanedPersons.mockResolvedValue(void 0 as any);

      await sut.unlinkLibrary(auth, space.id, libraryId);

      expect(mocks.sharedSpace.removeLibrary).toHaveBeenCalledWith(space.id, libraryId);
    });

    it('should unlink a library when user is admin and space editor', async () => {
      const auth = factory.auth({ user: { isAdmin: true } });
      const space = factory.sharedSpace();
      const libraryId = newUuid();
      const member = makeMemberResult({
        spaceId: space.id,
        userId: auth.user.id,
        role: SharedSpaceRole.Editor,
      });

      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getMember.mockResolvedValue(member);
      mocks.sharedSpace.removeLibrary.mockResolvedValue([] as any);
      mocks.sharedSpace.removePersonFacesByLibrary.mockResolvedValue(void 0 as any);
      mocks.sharedSpace.deleteOrphanedPersons.mockResolvedValue(void 0 as any);

      await sut.unlinkLibrary(auth, space.id, libraryId);

      expect(mocks.sharedSpace.removeLibrary).toHaveBeenCalledWith(space.id, libraryId);
    });

    it('should reject when user is not admin', async () => {
      const auth = factory.auth({ user: { isAdmin: false } });

      await expect(sut.unlinkLibrary(auth, newUuid(), newUuid())).rejects.toThrow(ForbiddenException);
    });

    it('should reject when user is admin but only a viewer', async () => {
      const auth = factory.auth({ user: { isAdmin: true } });
      const space = factory.sharedSpace();
      const member = makeMemberResult({
        spaceId: space.id,
        userId: auth.user.id,
        role: SharedSpaceRole.Viewer,
      });

      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getMember.mockResolvedValue(member);

      await expect(sut.unlinkLibrary(auth, space.id, newUuid())).rejects.toThrow(ForbiddenException);
    });

    it('should reject when user is admin but not a space member', async () => {
      const auth = factory.auth({ user: { isAdmin: true } });
      const space = factory.sharedSpace();

      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getMember.mockResolvedValue(void 0);

      await expect(sut.unlinkLibrary(auth, space.id, newUuid())).rejects.toThrow(ForbiddenException);
    });

    it('should not fail when unlinking a library that is not linked', async () => {
      const auth = factory.auth({ user: { isAdmin: true } });
      const space = factory.sharedSpace();
      const member = makeMemberResult({
        spaceId: space.id,
        userId: auth.user.id,
        role: SharedSpaceRole.Owner,
      });

      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getMember.mockResolvedValue(member);
      mocks.sharedSpace.removeLibrary.mockResolvedValue([] as any);
      mocks.sharedSpace.removePersonFacesByLibrary.mockResolvedValue(void 0 as any);
      mocks.sharedSpace.deleteOrphanedPersons.mockResolvedValue(void 0 as any);

      await expect(sut.unlinkLibrary(auth, space.id, newUuid())).resolves.not.toThrow();
    });

    it('should not remove manually added assets from the same library', async () => {
      const auth = factory.auth({ user: { isAdmin: true } });
      const space = factory.sharedSpace();
      const member = makeMemberResult({
        spaceId: space.id,
        userId: auth.user.id,
        role: SharedSpaceRole.Owner,
      });

      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getMember.mockResolvedValue(member);
      mocks.sharedSpace.removeLibrary.mockResolvedValue([] as any);
      mocks.sharedSpace.removePersonFacesByLibrary.mockResolvedValue(void 0 as any);
      mocks.sharedSpace.deleteOrphanedPersons.mockResolvedValue(void 0 as any);

      await sut.unlinkLibrary(auth, space.id, newUuid());

      expect(mocks.sharedSpace.removeLibrary).toHaveBeenCalled();
      expect(mocks.sharedSpace.removeAssets).not.toHaveBeenCalled();
    });

    describe('unlinkLibrary cleanup', () => {
      it('should call removePersonFacesByLibrary and deleteOrphanedPersons after unlink', async () => {
        const spaceId = newUuid();
        const libraryId = newUuid();
        const auth = factory.auth({ user: { isAdmin: true } });
        const member = makeMemberResult({
          spaceId,
          userId: auth.user.id,
          role: SharedSpaceRole.Owner,
        });

        mocks.sharedSpace.getMember.mockResolvedValue(member);
        mocks.sharedSpace.removeLibrary.mockResolvedValue(void 0 as any);
        mocks.sharedSpace.removePersonFacesByLibrary.mockResolvedValue(void 0 as any);
        mocks.sharedSpace.deleteOrphanedPersons.mockResolvedValue(void 0 as any);

        await sut.unlinkLibrary(auth, spaceId, libraryId);

        expect(mocks.sharedSpace.removeLibrary).toHaveBeenCalledWith(spaceId, libraryId);
        expect(mocks.sharedSpace.removePersonFacesByLibrary).toHaveBeenCalledWith(spaceId, libraryId);
        expect(mocks.sharedSpace.deleteOrphanedPersons).toHaveBeenCalledWith(spaceId);
        expect(mocks.job.queue).toHaveBeenCalledTimes(1);
        expect(mocks.job.queue).toHaveBeenCalledWith({
          name: JobName.SharedSpacePersonMetadataBackfill,
          data: {},
        });
      });
    });
  });

  describe('linkAlbum', () => {
    it('should link an album when non-admin spaceOwner who owns the album', async () => {
      const auth = factory.auth({ user: { isAdmin: false } });
      const space = factory.sharedSpace({ faceRecognitionEnabled: false });
      const albumId = newUuid();
      const member = makeMemberResult({
        spaceId: space.id,
        userId: auth.user.id,
        role: SharedSpaceRole.Owner,
      });

      mocks.sharedSpace.getMember.mockResolvedValue(member);
      mocks.access.album.checkOwnerAccess.mockResolvedValue(new Set([albumId]));
      mocks.access.album.checkSharedAlbumAccess.mockResolvedValue(new Set());
      mocks.sharedSpace.addAlbum.mockResolvedValue({
        spaceId: space.id,
        albumId,
        addedById: auth.user.id,
        createdAt: new Date(),
        updatedAt: new Date(),
        createId: newUuid(),
        updateId: newUuid(),
      } as any);
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.update.mockResolvedValue(space);
      mocks.album.getById.mockResolvedValue({ albumName: 'Test Album' } as any);
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      await sut.linkAlbum(auth, space.id, albumId);

      expect(mocks.sharedSpace.addAlbum).toHaveBeenCalledWith({
        spaceId: space.id,
        albumId,
        addedById: auth.user.id,
        // No folder requested, so the link lands at the space root.
        folderId: null,
      });
    });

    it('should link album when actor is album_user editor (not owner)', async () => {
      const auth = factory.auth({ user: { isAdmin: false } });
      const space = factory.sharedSpace({ faceRecognitionEnabled: false });
      const albumId = newUuid();
      const member = makeMemberResult({
        spaceId: space.id,
        userId: auth.user.id,
        role: SharedSpaceRole.Editor,
      });

      mocks.sharedSpace.getMember.mockResolvedValue(member);
      // Actor is not the album owner but is a shared-album editor
      mocks.access.album.checkOwnerAccess.mockResolvedValue(new Set());
      mocks.access.album.checkSharedAlbumAccess.mockResolvedValue(new Set([albumId]));
      mocks.sharedSpace.addAlbum.mockResolvedValue({
        spaceId: space.id,
        albumId,
        addedById: auth.user.id,
        createdAt: new Date(),
        updatedAt: new Date(),
        createId: newUuid(),
        updateId: newUuid(),
      } as any);
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.update.mockResolvedValue(space);
      mocks.album.getById.mockResolvedValue({ albumName: 'Test Album' } as any);
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      await sut.linkAlbum(auth, space.id, albumId);

      expect(mocks.sharedSpace.addAlbum).toHaveBeenCalledWith({
        spaceId: space.id,
        albumId,
        addedById: auth.user.id,
        // No folder requested, so the link lands at the space root.
        folderId: null,
      });
    });

    it('should link an album when non-admin spaceEditor who owns the album (no admin gate)', async () => {
      const auth = factory.auth({ user: { isAdmin: false } });
      const space = factory.sharedSpace({ faceRecognitionEnabled: false });
      const albumId = newUuid();
      const member = makeMemberResult({
        spaceId: space.id,
        userId: auth.user.id,
        role: SharedSpaceRole.Editor,
      });

      mocks.sharedSpace.getMember.mockResolvedValue(member);
      mocks.access.album.checkOwnerAccess.mockResolvedValue(new Set([albumId]));
      mocks.access.album.checkSharedAlbumAccess.mockResolvedValue(new Set());
      mocks.sharedSpace.addAlbum.mockResolvedValue({
        spaceId: space.id,
        albumId,
        addedById: auth.user.id,
        createdAt: new Date(),
        updatedAt: new Date(),
        createId: newUuid(),
        updateId: newUuid(),
      } as any);
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.update.mockResolvedValue(space);
      mocks.album.getById.mockResolvedValue({ albumName: 'Test Album' } as any);
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      await sut.linkAlbum(auth, space.id, albumId);

      expect(mocks.sharedSpace.addAlbum).toHaveBeenCalled();
    });

    it('should reject when user is a Viewer (insufficient space role)', async () => {
      const auth = factory.auth({ user: { isAdmin: false } });
      const space = factory.sharedSpace();
      const member = makeMemberResult({
        spaceId: space.id,
        userId: auth.user.id,
        role: SharedSpaceRole.Viewer,
      });

      mocks.sharedSpace.getMember.mockResolvedValue(member);

      await expect(sut.linkAlbum(auth, space.id, newUuid())).rejects.toThrow(ForbiddenException);
    });

    it('should reject when user is not a space member', async () => {
      const auth = factory.auth({ user: { isAdmin: false } });

      mocks.sharedSpace.getMember.mockResolvedValue(void 0);

      await expect(sut.linkAlbum(auth, newUuid(), newUuid())).rejects.toThrow(ForbiddenException);
    });

    it('should reject when user is not album owner or editor (AlbumUpdate denied)', async () => {
      const auth = factory.auth({ user: { isAdmin: false } });
      const space = factory.sharedSpace();
      const albumId = newUuid();
      const member = makeMemberResult({
        spaceId: space.id,
        userId: auth.user.id,
        role: SharedSpaceRole.Editor,
      });

      mocks.sharedSpace.getMember.mockResolvedValue(member);
      // Neither owner nor album_user-editor → empty sets from both checks → requireAccess throws BadRequestException
      mocks.access.album.checkOwnerAccess.mockResolvedValue(new Set());
      mocks.access.album.checkSharedAlbumAccess.mockResolvedValue(new Set());

      await expect(sut.linkAlbum(auth, space.id, albumId)).rejects.toThrow(BadRequestException);
    });

    it('should call requireAccess with Permission.AlbumUpdate and the albumId', async () => {
      const auth = factory.auth({ user: { isAdmin: false } });
      const space = factory.sharedSpace({ faceRecognitionEnabled: false });
      const albumId = newUuid();
      const member = makeMemberResult({
        spaceId: space.id,
        userId: auth.user.id,
        role: SharedSpaceRole.Owner,
      });

      mocks.sharedSpace.getMember.mockResolvedValue(member);
      mocks.access.album.checkOwnerAccess.mockResolvedValue(new Set([albumId]));
      mocks.access.album.checkSharedAlbumAccess.mockResolvedValue(new Set());
      mocks.sharedSpace.addAlbum.mockResolvedValue({
        spaceId: space.id,
        albumId,
        addedById: auth.user.id,
        createdAt: new Date(),
        updatedAt: new Date(),
        createId: newUuid(),
        updateId: newUuid(),
      } as any);
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.update.mockResolvedValue(space);
      mocks.album.getById.mockResolvedValue({ albumName: 'Test Album' } as any);
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      await sut.linkAlbum(auth, space.id, albumId);

      expect(mocks.access.album.checkOwnerAccess).toHaveBeenCalledWith(auth.user.id, new Set([albumId]));
    });

    it('should queue AlbumFaceSync when addAlbum returns a row and face recognition is enabled', async () => {
      const auth = factory.auth({ user: { isAdmin: false } });
      const space = factory.sharedSpace({ faceRecognitionEnabled: true });
      const albumId = newUuid();
      const member = makeMemberResult({
        spaceId: space.id,
        userId: auth.user.id,
        role: SharedSpaceRole.Owner,
      });

      mocks.sharedSpace.getMember.mockResolvedValue(member);
      mocks.access.album.checkOwnerAccess.mockResolvedValue(new Set([albumId]));
      mocks.access.album.checkSharedAlbumAccess.mockResolvedValue(new Set());
      mocks.sharedSpace.addAlbum.mockResolvedValue({
        spaceId: space.id,
        albumId,
        addedById: auth.user.id,
        createdAt: new Date(),
        updatedAt: new Date(),
        createId: newUuid(),
        updateId: newUuid(),
      } as any);
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.update.mockResolvedValue(space);
      mocks.album.getById.mockResolvedValue({ albumName: 'Test Album' } as any);
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      await sut.linkAlbum(auth, space.id, albumId);

      expect(mocks.job.queue).toHaveBeenCalledWith({
        name: JobName.SharedSpaceAlbumFaceSync,
        data: { spaceId: space.id, albumId },
      });
      // M7: a genuine new link also enqueues the album-grant reconcile self-heal.
      expect(mocks.job.queue).toHaveBeenCalledWith({
        name: JobName.SharedSpaceAlbumGrantReconcile,
        data: { albumIds: [albumId] },
      });
    });

    it('should NOT queue AlbumFaceSync when face recognition is disabled', async () => {
      const auth = factory.auth({ user: { isAdmin: false } });
      const space = factory.sharedSpace({ faceRecognitionEnabled: false });
      const albumId = newUuid();
      const member = makeMemberResult({
        spaceId: space.id,
        userId: auth.user.id,
        role: SharedSpaceRole.Owner,
      });

      mocks.sharedSpace.getMember.mockResolvedValue(member);
      mocks.access.album.checkOwnerAccess.mockResolvedValue(new Set([albumId]));
      mocks.access.album.checkSharedAlbumAccess.mockResolvedValue(new Set());
      mocks.sharedSpace.addAlbum.mockResolvedValue({
        spaceId: space.id,
        albumId,
        addedById: auth.user.id,
        createdAt: new Date(),
        updatedAt: new Date(),
        createId: newUuid(),
        updateId: newUuid(),
      } as any);
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.update.mockResolvedValue(space);
      mocks.album.getById.mockResolvedValue({ albumName: 'Test Album' } as any);
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      await sut.linkAlbum(auth, space.id, albumId);

      // M7: a genuine new link still enqueues the album-grant reconcile self-heal even when
      // face recognition is disabled (grants are independent of face matching).
      expect(mocks.job.queue).toHaveBeenCalledWith({
        name: JobName.SharedSpaceAlbumGrantReconcile,
        data: { albumIds: [albumId] },
      });
      expect(mocks.job.queue).not.toHaveBeenCalledWith(
        expect.objectContaining({ name: JobName.SharedSpaceAlbumFaceSync }),
      );
    });

    it('should NOT queue AlbumFaceSync when addAlbum returns undefined (duplicate / idempotent re-link)', async () => {
      const auth = factory.auth({ user: { isAdmin: false } });
      const space = factory.sharedSpace({ faceRecognitionEnabled: true });
      const albumId = newUuid();
      const member = makeMemberResult({
        spaceId: space.id,
        userId: auth.user.id,
        role: SharedSpaceRole.Owner,
      });

      mocks.sharedSpace.getMember.mockResolvedValue(member);
      mocks.access.album.checkOwnerAccess.mockResolvedValue(new Set([albumId]));
      mocks.access.album.checkSharedAlbumAccess.mockResolvedValue(new Set());
      mocks.sharedSpace.addAlbum.mockResolvedValue(void 0 as any);

      await expect(sut.linkAlbum(auth, space.id, albumId)).resolves.not.toThrow();

      expect(mocks.job.queue).not.toHaveBeenCalled();
      expect(mocks.job.queue).not.toHaveBeenCalledWith(
        expect.objectContaining({ name: JobName.SharedSpaceAlbumFaceSync }),
      );
    });

    it('bumps lastActivityAt on a newly created link', async () => {
      const auth = factory.auth({ user: { isAdmin: false } });
      const space = factory.sharedSpace({ faceRecognitionEnabled: false });
      const albumId = newUuid();
      const member = makeMemberResult({ spaceId: space.id, userId: auth.user.id, role: SharedSpaceRole.Owner });

      mocks.sharedSpace.getMember.mockResolvedValue(member);
      mocks.access.album.checkOwnerAccess.mockResolvedValue(new Set([albumId]));
      mocks.access.album.checkSharedAlbumAccess.mockResolvedValue(new Set());
      mocks.sharedSpace.addAlbum.mockResolvedValue({
        spaceId: space.id,
        albumId,
        addedById: auth.user.id,
        createdAt: new Date(),
        updatedAt: new Date(),
        createId: newUuid(),
        updateId: newUuid(),
      } as any);
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.update.mockResolvedValue(space);
      mocks.album.getById.mockResolvedValue({ albumName: 'Test Album' } as any);
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      await sut.linkAlbum(auth, space.id, albumId);

      expect(mocks.sharedSpace.update).toHaveBeenCalledWith(space.id, { lastActivityAt: expect.any(Date) });
    });

    it('does NOT bump lastActivityAt on an idempotent re-link', async () => {
      const auth = factory.auth({ user: { isAdmin: false } });
      const space = factory.sharedSpace({ faceRecognitionEnabled: false });
      const albumId = newUuid();
      const member = makeMemberResult({ spaceId: space.id, userId: auth.user.id, role: SharedSpaceRole.Owner });

      mocks.sharedSpace.getMember.mockResolvedValue(member);
      mocks.access.album.checkOwnerAccess.mockResolvedValue(new Set([albumId]));
      mocks.access.album.checkSharedAlbumAccess.mockResolvedValue(new Set());
      mocks.sharedSpace.addAlbum.mockResolvedValue(void 0 as any);

      await sut.linkAlbum(auth, space.id, albumId);

      expect(mocks.sharedSpace.update).not.toHaveBeenCalled();
    });
  });

  describe('unlinkAlbum — owner arm (rbac-6)', () => {
    it('allows the album owner to unlink even without space membership', async () => {
      const auth = factory.auth({ user: { isAdmin: false } });
      const spaceId = newUuid();
      const albumId = newUuid();
      mocks.sharedSpace.getMember.mockResolvedValue(void 0); // not a space member
      mocks.access.album.checkOwnerAccess.mockResolvedValue(new Set([albumId])); // owns the album
      mocks.sharedSpace.hasAlbumLink.mockResolvedValue(true); // genuinely linked (M11 guard)
      mocks.album.getById.mockResolvedValue({ albumName: 'Trip' } as any);
      mocks.sharedSpace.getAlbumAssetIdsWithoutOtherSpacePath.mockResolvedValue([]);
      mocks.sharedSpace.removeAlbum.mockResolvedValue(void 0 as any);
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      await sut.unlinkAlbum(auth, spaceId, albumId);

      expect(mocks.sharedSpace.removeAlbum).toHaveBeenCalledWith(spaceId, albumId);
    });

    it('rejects unlink from a non-owner non-member', async () => {
      const auth = factory.auth({ user: { isAdmin: false } });
      mocks.sharedSpace.getMember.mockResolvedValue(void 0);
      mocks.access.album.checkOwnerAccess.mockResolvedValue(new Set());

      await expect(sut.unlinkAlbum(auth, newUuid(), newUuid())).rejects.toThrow(ForbiddenException);
      expect(mocks.sharedSpace.removeAlbum).not.toHaveBeenCalled();
    });

    it('rejects unlink from a space Viewer who does not own the album', async () => {
      const auth = factory.auth({ user: { isAdmin: false } });
      const spaceId = newUuid();
      const albumId = newUuid();
      mocks.sharedSpace.getMember.mockResolvedValue(
        makeMemberResult({ spaceId, userId: auth.user.id, role: SharedSpaceRole.Viewer }),
      );
      mocks.access.album.checkOwnerAccess.mockResolvedValue(new Set());

      await expect(sut.unlinkAlbum(auth, spaceId, albumId)).rejects.toThrow(ForbiddenException);
      expect(mocks.sharedSpace.removeAlbum).not.toHaveBeenCalled();
    });

    it('still allows a space Editor who is NOT the album owner to unlink (space-editor path not weakened)', async () => {
      const auth = factory.auth({ user: { isAdmin: false } });
      const spaceId = newUuid();
      const albumId = newUuid();
      mocks.sharedSpace.getMember.mockResolvedValue(
        makeMemberResult({ spaceId, userId: auth.user.id, role: SharedSpaceRole.Editor }),
      );
      mocks.sharedSpace.hasAlbumLink.mockResolvedValue(true); // genuinely linked (M11 guard)
      mocks.album.getById.mockResolvedValue({ albumName: 'Trip' } as any);
      mocks.sharedSpace.getAlbumAssetIdsWithoutOtherSpacePath.mockResolvedValue([]);
      mocks.sharedSpace.removeAlbum.mockResolvedValue(void 0 as any);
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      await sut.unlinkAlbum(auth, spaceId, albumId);

      expect(mocks.sharedSpace.removeAlbum).toHaveBeenCalledWith(spaceId, albumId);
      // Editor path short-circuits before the owner check.
      expect(mocks.access.album.checkOwnerAccess).not.toHaveBeenCalled();
    });

    it('enqueues album grant reconcile after unlink (correctness-4)', async () => {
      const auth = factory.auth({ user: { isAdmin: false } });
      const spaceId = newUuid();
      const albumId = newUuid();
      mocks.sharedSpace.getMember.mockResolvedValue(
        makeMemberResult({ spaceId, userId: auth.user.id, role: SharedSpaceRole.Editor }),
      );
      mocks.sharedSpace.hasAlbumLink.mockResolvedValue(true); // genuinely linked (M11 guard)
      mocks.album.getById.mockResolvedValue({ albumName: 'Trip' } as any);
      mocks.sharedSpace.getAlbumAssetIdsWithoutOtherSpacePath.mockResolvedValue([]);
      mocks.sharedSpace.removeAlbum.mockResolvedValue(void 0 as any);
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      await sut.unlinkAlbum(auth, spaceId, albumId);

      expect(mocks.job.queue).toHaveBeenCalledWith({
        name: JobName.SharedSpaceAlbumGrantReconcile,
        data: { albumIds: [albumId] },
      });
    });

    it('does NOT bump lastActivityAt when unlinking', async () => {
      const auth = factory.auth({ user: { isAdmin: false } });
      const space = factory.sharedSpace();
      const albumId = newUuid();
      const member = makeMemberResult({ spaceId: space.id, userId: auth.user.id, role: SharedSpaceRole.Editor });

      mocks.sharedSpace.getMember.mockResolvedValue(member);
      mocks.sharedSpace.hasAlbumLink.mockResolvedValue(true);
      mocks.album.getById.mockResolvedValue({ albumName: 'Test Album' } as any);
      mocks.sharedSpace.getAlbumAssetIdsWithoutOtherSpacePath.mockResolvedValue([]);
      mocks.sharedSpace.removeAlbum.mockResolvedValue(void 0);
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      await sut.unlinkAlbum(auth, space.id, albumId);

      expect(mocks.sharedSpace.update).not.toHaveBeenCalledWith(space.id, { lastActivityAt: expect.any(Date) });
    });
  });

  describe('unlinkAlbum — hasAlbumLink guard (M11)', () => {
    it('throws NotFoundException when the album is not linked to the space (owner path), with no side effects', async () => {
      const auth = factory.auth({ user: { isAdmin: false } });
      const spaceId = newUuid();
      const albumId = newUuid();
      mocks.sharedSpace.getMember.mockResolvedValue(void 0); // not a space member
      mocks.access.album.checkOwnerAccess.mockResolvedValue(new Set([albumId])); // owns the album
      mocks.sharedSpace.hasAlbumLink.mockResolvedValue(false); // never linked to this space

      await expect(sut.unlinkAlbum(auth, spaceId, albumId)).rejects.toThrow(NotFoundException);

      expect(mocks.sharedSpace.hasAlbumLink).toHaveBeenCalledWith(spaceId, albumId);
      expect(mocks.sharedSpace.removeAlbum).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.logActivity).not.toHaveBeenCalled();
      expect(mocks.job.queue).not.toHaveBeenCalled();
    });

    it('positive control: proceeds when the album is linked to the space (owner path)', async () => {
      const auth = factory.auth({ user: { isAdmin: false } });
      const spaceId = newUuid();
      const albumId = newUuid();
      mocks.sharedSpace.getMember.mockResolvedValue(void 0); // not a space member
      mocks.access.album.checkOwnerAccess.mockResolvedValue(new Set([albumId])); // owns the album
      mocks.sharedSpace.hasAlbumLink.mockResolvedValue(true); // genuinely linked
      mocks.album.getById.mockResolvedValue({ albumName: 'Trip' } as any);
      mocks.sharedSpace.getAlbumAssetIdsWithoutOtherSpacePath.mockResolvedValue([]);
      mocks.sharedSpace.removeAlbum.mockResolvedValue(void 0 as any);
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      await sut.unlinkAlbum(auth, spaceId, albumId);

      expect(mocks.sharedSpace.removeAlbum).toHaveBeenCalledWith(spaceId, albumId);
      expect(mocks.sharedSpace.logActivity).toHaveBeenCalledTimes(1);
    });

    it('throws NotFoundException when the album is not linked to the space (editor path)', async () => {
      const auth = factory.auth({ user: { isAdmin: false } });
      const spaceId = newUuid();
      const albumId = newUuid();
      mocks.sharedSpace.getMember.mockResolvedValue(
        makeMemberResult({ spaceId, userId: auth.user.id, role: SharedSpaceRole.Editor }),
      );
      mocks.sharedSpace.hasAlbumLink.mockResolvedValue(false); // never linked to this space

      await expect(sut.unlinkAlbum(auth, spaceId, albumId)).rejects.toThrow(NotFoundException);

      expect(mocks.sharedSpace.removeAlbum).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.logActivity).not.toHaveBeenCalled();
      expect(mocks.job.queue).not.toHaveBeenCalled();
    });
  });

  describe('updateAlbumLink', () => {
    it('should call setAlbumShowInTimeline with the dto value when user is Editor', async () => {
      const auth = factory.auth({ user: { isAdmin: false } });
      const space = factory.sharedSpace();
      const albumId = newUuid();
      const member = makeMemberResult({
        spaceId: space.id,
        userId: auth.user.id,
        role: SharedSpaceRole.Editor,
      });

      mocks.sharedSpace.getMember.mockResolvedValue(member);
      mocks.sharedSpace.setAlbumShowInTimeline.mockResolvedValue(void 0 as any);

      await sut.updateAlbumLink(auth, space.id, albumId, { showInTimeline: false });

      expect(mocks.sharedSpace.setAlbumShowInTimeline).toHaveBeenCalledWith(space.id, albumId, false);
    });

    it('should reject when user is a Viewer (insufficient space role)', async () => {
      const auth = factory.auth({ user: { isAdmin: false } });
      const space = factory.sharedSpace();
      const member = makeMemberResult({
        spaceId: space.id,
        userId: auth.user.id,
        role: SharedSpaceRole.Viewer,
      });

      mocks.sharedSpace.getMember.mockResolvedValue(member);

      await expect(sut.updateAlbumLink(auth, space.id, newUuid(), { showInTimeline: false })).rejects.toThrow(
        ForbiddenException,
      );
    });
  });

  // #1041 slice 12 (§8.1) — the two read-only preview endpoints behind the confirm dialogs.
  //
  // Both are implemented as a REAL write inside a transaction that `previewInRolledBackTransaction`
  // always rolls back (see the repository method's own comment for why an in-memory hypothetical
  // scope can't safely stand in for the real predicate). These unit tests mock that repository
  // method to just invoke `mutate` then `read` against a stub trx — proving the SERVICE wires the
  // right mutation and the right before/after reads — and leave proving the actual COUNT arithmetic
  // to the e2e specs (shared-space-timeline-hide-preview.e2e-spec.ts), which run against a real
  // Postgres and a real rolled-back transaction.
  const stubTrx = { __stub: 'trx' } as any;

  const setUpRolledBackTransaction = () => {
    vi.spyOn(sut, 'resolveViewerScope').mockResolvedValue({});
    mocks.sharedSpace.previewInRolledBackTransaction.mockImplementation(async (mutate: any, read: any) => {
      await mutate(stubTrx);
      return read(stubTrx);
    });
  };

  describe('getTimelineHidePreview', () => {
    it('rejects a non-member with ForbiddenException', async () => {
      const auth = factory.auth({ user: { isAdmin: false } });
      mocks.sharedSpace.getMember.mockResolvedValue(void 0 as any);

      await expect(sut.getTimelineHidePreview(auth, newUuid())).rejects.toThrow(ForbiddenException);
      expect(mocks.sharedSpace.previewInRolledBackTransaction).not.toHaveBeenCalled();
    });

    it('writes the hypothetical member-timeline flip inside the rolled-back transaction and diffs the before/after counts', async () => {
      const auth = factory.auth({ user: { isAdmin: false } });
      const space = factory.sharedSpace();
      mocks.sharedSpace.getMember.mockResolvedValue(
        makeMemberResult({ spaceId: space.id, userId: auth.user.id, role: SharedSpaceRole.Viewer }),
      );
      mocks.sharedSpace.updateMember.mockResolvedValue(void 0 as any);
      setUpRolledBackTransaction();
      mocks.galleryAsset.getTimelineAssetCount
        .mockResolvedValueOnce(100)
        .mockResolvedValueOnce(63)
        .mockResolvedValueOnce(12);

      const result = await sut.getTimelineHidePreview(auth, space.id);

      expect(result).toEqual({ hiddenAssetCount: 37, retainedAssetCount: 12 });
      expect(mocks.sharedSpace.updateMember).toHaveBeenCalledWith(
        space.id,
        auth.user.id,
        { showInTimeline: false },
        stubTrx,
      );
      // The "after" read is the one bound to the transaction — proves it runs INSIDE the same trx
      // as the write, not against a separate connection that wouldn't see the uncommitted flip.
      expect(sut.resolveViewerScope).toHaveBeenCalledWith(
        auth,
        'timeline',
        { userId: auth.user.id, withSharedSpaces: true },
        stubTrx,
      );

      // #1041 follow-up: the third count is the one narrowed to THIS space — it is what makes
      // "3 photos leave, 56,417 stay" explainable. Scoping it to the space is the whole point, so
      // assert the option rather than just the returned number.
      expect(mocks.galleryAsset.getTimelineAssetCount).toHaveBeenCalledTimes(3);
      expect(mocks.galleryAsset.getTimelineAssetCount).toHaveBeenNthCalledWith(
        3,
        expect.objectContaining({ callerId: auth.user.id, spaceId: space.id }),
        stubTrx,
      );
      // ...and the first two must NOT be space-scoped, or the diff would stop being the whole
      // timeline and hiddenAssetCount would silently become a per-space number.
      expect(mocks.galleryAsset.getTimelineAssetCount).toHaveBeenNthCalledWith(
        1,
        expect.objectContaining({ spaceId: undefined }),
        undefined,
      );
      expect(mocks.galleryAsset.getTimelineAssetCount).toHaveBeenNthCalledWith(
        2,
        expect.objectContaining({ spaceId: undefined }),
        stubTrx,
      );
    });

    // Worth showing, not suppressing — tells a user with a "dump everything" space why nothing
    // will change (#1041, the confusion behind the original report).
    it('the zero case returns 0 rather than erroring', async () => {
      const auth = factory.auth({ user: { isAdmin: false } });
      const space = factory.sharedSpace();
      mocks.sharedSpace.getMember.mockResolvedValue(
        makeMemberResult({ spaceId: space.id, userId: auth.user.id, role: SharedSpaceRole.Viewer }),
      );
      mocks.sharedSpace.updateMember.mockResolvedValue(void 0 as any);
      setUpRolledBackTransaction();
      mocks.galleryAsset.getTimelineAssetCount
        .mockResolvedValueOnce(50)
        .mockResolvedValueOnce(50)
        .mockResolvedValueOnce(50);

      await expect(sut.getTimelineHidePreview(auth, space.id)).resolves.toEqual({
        hiddenAssetCount: 0,
        retainedAssetCount: 50,
      });
    });

    // The exact shape behind the "why only 3 photos?" report: a 58,977-photo space where all but 3
    // also sit in a second space the caller still shows. The pair of numbers is the explanation —
    // hiddenAssetCount alone reads as broken.
    it('reports the rescued photos separately when another visible path holds most of them', async () => {
      const auth = factory.auth({ user: { isAdmin: false } });
      const space = factory.sharedSpace();
      mocks.sharedSpace.getMember.mockResolvedValue(
        makeMemberResult({ spaceId: space.id, userId: auth.user.id, role: SharedSpaceRole.Viewer }),
      );
      mocks.sharedSpace.updateMember.mockResolvedValue(void 0 as any);
      setUpRolledBackTransaction();
      mocks.galleryAsset.getTimelineAssetCount
        .mockResolvedValueOnce(66_413) // whole timeline before
        .mockResolvedValueOnce(66_410) // whole timeline after — only 3 actually leave
        .mockResolvedValueOnce(56_417); // of this space, still on the timeline via another space

      await expect(sut.getTimelineHidePreview(auth, space.id)).resolves.toEqual({
        hiddenAssetCount: 3,
        retainedAssetCount: 56_417,
      });
    });

    it('clamps at 0 rather than going negative', async () => {
      const auth = factory.auth({ user: { isAdmin: false } });
      const space = factory.sharedSpace();
      mocks.sharedSpace.getMember.mockResolvedValue(
        makeMemberResult({ spaceId: space.id, userId: auth.user.id, role: SharedSpaceRole.Viewer }),
      );
      mocks.sharedSpace.updateMember.mockResolvedValue(void 0 as any);
      setUpRolledBackTransaction();
      // Defensive only — "after" should never legitimately exceed "before".
      mocks.galleryAsset.getTimelineAssetCount.mockResolvedValueOnce(10).mockResolvedValueOnce(12);

      await expect(sut.getTimelineHidePreview(auth, space.id)).resolves.toEqual({ hiddenAssetCount: 0 });
    });
  });

  describe('getAlbumTimelineHidePreview', () => {
    it('rejects a non-member with ForbiddenException', async () => {
      const auth = factory.auth({ user: { isAdmin: false } });
      mocks.sharedSpace.getMember.mockResolvedValue(void 0 as any);

      await expect(sut.getAlbumTimelineHidePreview(auth, newUuid(), newUuid())).rejects.toThrow(ForbiddenException);
      expect(mocks.sharedSpace.previewInRolledBackTransaction).not.toHaveBeenCalled();
    });

    it('rejects an album not linked to the space with BadRequestException', async () => {
      const auth = factory.auth({ user: { isAdmin: false } });
      const space = factory.sharedSpace();
      mocks.sharedSpace.getMember.mockResolvedValue(
        makeMemberResult({ spaceId: space.id, userId: auth.user.id, role: SharedSpaceRole.Viewer }),
      );
      mocks.sharedSpace.hasAlbumLink.mockResolvedValue(false);

      await expect(sut.getAlbumTimelineHidePreview(auth, space.id, newUuid())).rejects.toThrow(BadRequestException);
      expect(mocks.sharedSpace.previewInRolledBackTransaction).not.toHaveBeenCalled();
    });

    it('writes the hypothetical shared_space_album_hidden row (own row only) inside the rolled-back transaction', async () => {
      const auth = factory.auth({ user: { isAdmin: false } });
      const space = factory.sharedSpace();
      const albumId = newUuid();
      mocks.sharedSpace.getMember.mockResolvedValue(
        makeMemberResult({ spaceId: space.id, userId: auth.user.id, role: SharedSpaceRole.Viewer }),
      );
      mocks.sharedSpace.hasAlbumLink.mockResolvedValue(true);
      mocks.sharedSpace.hideAlbumForUser.mockResolvedValue(void 0 as any);
      setUpRolledBackTransaction();
      mocks.galleryAsset.getTimelineAssetCount
        .mockResolvedValueOnce(20)
        .mockResolvedValueOnce(5)
        .mockResolvedValueOnce(0);

      const result = await sut.getAlbumTimelineHidePreview(auth, space.id, albumId);

      expect(result).toEqual({ hiddenAssetCount: 15, retainedAssetCount: 0 });
      expect(mocks.sharedSpace.hideAlbumForUser).toHaveBeenCalledWith(space.id, albumId, auth.user.id, stubTrx);
    });

    // #1041 follow-up: the album dialog said "This removes 0 photos" whenever the album's photos
    // ALSO reach the space another way — a direct add, or a linked external library. That is §3
    // working as designed, but with no explanation it reads as broken; it is the shape the #1041
    // reporter actually hit. The space-level preview already answers this with retainedAssetCount.
    it("reports how many of THIS ALBUM's photos stay on the timeline via another path", async () => {
      const auth = factory.auth({ user: { isAdmin: false } });
      const space = factory.sharedSpace();
      const albumId = newUuid();
      mocks.sharedSpace.getMember.mockResolvedValue(
        makeMemberResult({ spaceId: space.id, userId: auth.user.id, role: SharedSpaceRole.Viewer }),
      );
      mocks.sharedSpace.hasAlbumLink.mockResolvedValue(true);
      mocks.sharedSpace.hideAlbumForUser.mockResolvedValue(void 0 as any);
      setUpRolledBackTransaction();
      // before = 20, after = 20 (nothing actually leaves), retained-in-album = 3.
      mocks.galleryAsset.getTimelineAssetCount
        .mockResolvedValueOnce(20)
        .mockResolvedValueOnce(20)
        .mockResolvedValueOnce(3);

      const result = await sut.getAlbumTimelineHidePreview(auth, space.id, albumId);

      expect(result).toEqual({ hiddenAssetCount: 0, retainedAssetCount: 3 });
      // Scoped to the ALBUM, not the whole space — otherwise it would count photos that were never
      // in the album and the sentence would be wrong.
      expect(mocks.galleryAsset.getTimelineAssetCount).toHaveBeenNthCalledWith(
        3,
        expect.objectContaining({ albumId, albumSpaceIds: [space.id] }),
        stubTrx,
      );
    });

    it('the zero case returns 0 rather than erroring', async () => {
      const auth = factory.auth({ user: { isAdmin: false } });
      const space = factory.sharedSpace();
      const albumId = newUuid();
      mocks.sharedSpace.getMember.mockResolvedValue(
        makeMemberResult({ spaceId: space.id, userId: auth.user.id, role: SharedSpaceRole.Viewer }),
      );
      mocks.sharedSpace.hasAlbumLink.mockResolvedValue(true);
      mocks.sharedSpace.hideAlbumForUser.mockResolvedValue(void 0 as any);
      setUpRolledBackTransaction();
      mocks.galleryAsset.getTimelineAssetCount
        .mockResolvedValueOnce(8)
        .mockResolvedValueOnce(8)
        .mockResolvedValueOnce(0);

      await expect(sut.getAlbumTimelineHidePreview(auth, space.id, albumId)).resolves.toEqual({
        hiddenAssetCount: 0,
        retainedAssetCount: 0,
      });
    });
  });

  describe('getLinkedAlbums', () => {
    it('returns AlbumResponseDto-shaped data + space fields, with album createdAt distinct from linkedAt', async () => {
      const row = makeRichRow();
      const { auth, space } = arrange(
        mocks,
        [row],
        [
          {
            albumId: row.id,
            assetCount: 7,
            startDate: new Date('2024-06-01'),
            endDate: new Date('2024-06-30'),
            lastModifiedAssetTimestamp: new Date('2024-06-30'),
          },
        ],
      );

      const result = await sut.getLinkedAlbums(auth, space.id);

      expect(result).toHaveLength(1);
      expect(result[0]).toMatchObject({
        id: row.id,
        albumName: 'My Album',
        showInTimeline: true,
        addedById: row.addedById,
        assetCount: 7,
        albumThumbnailAssetId: null,
        linkedAt: (row.linkedAt as Date).toISOString(),
        createdAt: (row.createdAt as Date).toISOString(),
      });
      expect(result[0].createdAt).not.toEqual(result[0].linkedAt);
      // albumUsers must NOT appear in the linked-album DTO (Slice 7 PII strip)
      expect((result[0] as unknown as Record<string, unknown>)['albumUsers']).toBeUndefined();
    });

    it('bulk-fetches metadata once and never calls the per-album N+1 count', async () => {
      const rows = [makeRichRow(), makeRichRow()];
      const { auth, space } = arrange(
        mocks,
        rows,
        rows.map((r) => ({
          albumId: r.id,
          assetCount: 1,
          startDate: null,
          endDate: null,
          lastModifiedAssetTimestamp: null,
        })),
      );

      await sut.getLinkedAlbums(auth, space.id);

      expect(mocks.album.getMetadataForIds).toHaveBeenCalledTimes(1);
      expect(mocks.album.getMetadataForIds).toHaveBeenCalledWith(
        rows.map((r) => r.id),
        { forUserId: auth.user.id },
      );
      expect(mocks.sharedSpace.getAlbumAssetCount).not.toHaveBeenCalled();
    });

    it('returns [] for an empty space and skips the metadata query', async () => {
      const { auth, space } = arrange(mocks, []);
      const result = await sut.getLinkedAlbums(auth, space.id);
      expect(result).toEqual([]);
      expect(mocks.album.getMetadataForIds).not.toHaveBeenCalled();
    });

    it('reports 0 assetCount and null dates for an album with no assets', async () => {
      const row = makeRichRow();
      const { auth, space } = arrange(mocks, [row], []);
      const result = await sut.getLinkedAlbums(auth, space.id);
      expect(result[0].assetCount).toBe(0);
      expect(result[0].startDate).toBeUndefined();
      expect(result[0].endDate).toBeUndefined();
    });

    it('marks a multi-user album as shared and does NOT expose albumUsers (Slice 7)', async () => {
      const row = makeRichRow({
        albumUsers: [
          { role: AlbumUserRole.Owner, user: factory.user({ name: 'Owner' }) },
          { role: AlbumUserRole.Editor, user: factory.user({ name: 'Editor' }) },
        ],
      });
      const { auth, space } = arrange(
        mocks,
        [row],
        [{ albumId: row.id, assetCount: 3, startDate: null, endDate: null, lastModifiedAssetTimestamp: null }],
      );
      const result = await sut.getLinkedAlbums(auth, space.id);
      expect(result[0].shared).toBe(true);
      // albumUsers must NOT be present in the linked-album DTO (PII strip)
      expect((result[0] as unknown as Record<string, unknown>)['albumUsers']).toBeUndefined();
    });

    it('preserves null addedById, null thumbnail, and showInTimeline=false', async () => {
      const row = makeRichRow({ addedById: null, albumThumbnailAssetId: null, showInTimeline: false });
      const { auth, space } = arrange(
        mocks,
        [row],
        [{ albumId: row.id, assetCount: 0, startDate: null, endDate: null, lastModifiedAssetTimestamp: null }],
      );
      const result = await sut.getLinkedAlbums(auth, space.id);
      expect(result[0].addedById).toBeNull();
      expect(result[0].albumThumbnailAssetId).toBeNull();
      expect(result[0].showInTimeline).toBe(false);
    });

    it('exposes ownerId (album owner UUID) and does NOT expose email or albumUsers', async () => {
      const ownerUserId = newUuid();
      const row = makeRichRow({ ownerId: ownerUserId });
      const { auth, space } = arrange(
        mocks,
        [row],
        [{ albumId: row.id, assetCount: 1, startDate: null, endDate: null, lastModifiedAssetTimestamp: null }],
      );

      const result = await sut.getLinkedAlbums(auth, space.id);

      expect(result[0].ownerId).toBe(ownerUserId);
      expect((result[0] as unknown as Record<string, unknown>)['albumUsers']).toBeUndefined();
      // must not leak any user email
      const json = JSON.stringify(result[0]);
      expect(json).not.toContain('@');
    });

    it('rejects a non-member with ForbiddenException', async () => {
      const auth = factory.auth({ user: { isAdmin: false } });
      mocks.sharedSpace.getMember.mockResolvedValue(void 0 as any);
      await expect(sut.getLinkedAlbums(auth, newUuid())).rejects.toThrow(ForbiddenException);
    });

    // #1041 slice 11 — hiddenFromMyTimeline is the caller's OWN per-album hide, distinct from the
    // shared showInTimeline flag: an album can be showInTimeline=true (visible on the space's own
    // Photos tab for everyone) while still being hidden from THIS caller's personal timeline.
    it('marks an album hiddenFromMyTimeline when the caller has a shared_space_album_hidden row for it', async () => {
      const hiddenRow = makeRichRow();
      const visibleRow = makeRichRow();
      const { auth, space } = arrange(
        mocks,
        [hiddenRow, visibleRow],
        [hiddenRow, visibleRow].map((r) => ({
          albumId: r.id,
          assetCount: 1,
          startDate: null,
          endDate: null,
          lastModifiedAssetTimestamp: null,
        })),
      );
      mocks.sharedSpace.getHiddenAlbumIdsForUser.mockResolvedValue([hiddenRow.id as string]);

      const result = await sut.getLinkedAlbums(auth, space.id);

      expect(result.find((a) => a.id === hiddenRow.id)?.hiddenFromMyTimeline).toBe(true);
      expect(result.find((a) => a.id === visibleRow.id)?.hiddenFromMyTimeline).toBe(false);
      expect(mocks.sharedSpace.getHiddenAlbumIdsForUser).toHaveBeenCalledWith(space.id, auth.user.id);
    });
  });

  describe('get (linked libraries)', () => {
    it('should include linked libraries in response when user is admin', async () => {
      const auth = factory.auth({ user: { isAdmin: true } });
      const space = factory.sharedSpace();
      const member = makeMemberResult({
        spaceId: space.id,
        userId: auth.user.id,
        role: SharedSpaceRole.Owner,
      });
      const linkedLibrary = factory.sharedSpaceLibrary({
        spaceId: space.id,
        libraryId: newUuid(),
      });

      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getMember.mockResolvedValue(member);
      mocks.sharedSpace.getMembers.mockResolvedValue([member]);
      mocks.sharedSpace.getAssetSummary.mockResolvedValue({ count: 100, recentAssets: [] });
      mocks.sharedSpace.getNewAssetCount.mockResolvedValue(0);
      mocks.sharedSpace.getLinkedLibraries.mockResolvedValue([linkedLibrary]);
      mocks.library.get.mockResolvedValue(factory.library({ id: linkedLibrary.libraryId, name: 'Family Photos' }));

      const result = await sut.get(auth, space.id);

      expect(result.linkedLibraries).toHaveLength(1);
      expect(result.linkedLibraries![0].libraryId).toBe(linkedLibrary.libraryId);
      expect(result.linkedLibraries![0].libraryName).toBe('Family Photos');
    });

    it('should not include linked libraries for non-admin users', async () => {
      const auth = factory.auth({ user: { isAdmin: false } });
      const space = factory.sharedSpace();
      const member = makeMemberResult({
        spaceId: space.id,
        userId: auth.user.id,
        role: SharedSpaceRole.Owner,
      });

      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getMember.mockResolvedValue(member);
      mocks.sharedSpace.getMembers.mockResolvedValue([member]);
      mocks.sharedSpace.getAssetSummary.mockResolvedValue({ count: 0, recentAssets: [] });
      mocks.sharedSpace.getNewAssetCount.mockResolvedValue(0);

      const result = await sut.get(auth, space.id);

      expect(result.linkedLibraries).toBeUndefined();
      expect(mocks.sharedSpace.getLinkedLibraries).not.toHaveBeenCalled();
    });

    it('should return empty linkedLibraries array for admin with no links', async () => {
      const auth = factory.auth({ user: { isAdmin: true } });
      const space = factory.sharedSpace();
      const member = makeMemberResult({
        spaceId: space.id,
        userId: auth.user.id,
        role: SharedSpaceRole.Owner,
      });

      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.getMember.mockResolvedValue(member);
      mocks.sharedSpace.getMembers.mockResolvedValue([member]);
      mocks.sharedSpace.getAssetSummary.mockResolvedValue({ count: 0, recentAssets: [] });
      mocks.sharedSpace.getNewAssetCount.mockResolvedValue(0);
      mocks.sharedSpace.getLinkedLibraries.mockResolvedValue([]);

      const result = await sut.get(auth, space.id);

      expect(result.linkedLibraries).toEqual([]);
    });
  });

  describe('handleSharedSpaceLibraryFaceSync', () => {
    it('should process library assets with faces in batches', async () => {
      const spaceId = newUuid();
      const libraryId = newUuid();
      const assetId1 = newUuid();
      const assetId2 = newUuid();

      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true }));
      mocks.sharedSpace.hasLibraryLink.mockResolvedValue(true);
      mocks.galleryAsset.getByLibraryIdWithFaces
        .mockResolvedValueOnce([{ id: assetId1 }, { id: assetId2 }])
        .mockResolvedValueOnce([]);
      mocks.sharedSpace.getAssetFacesForMatching.mockResolvedValue([]);
      mocks.sharedSpace.getPetFacesForAsset.mockResolvedValue([]);

      const result = await sut.handleSharedSpaceLibraryFaceSync({ spaceId, libraryId });

      expect(result).toBe(JobStatus.Success);
      expect(mocks.galleryAsset.getByLibraryIdWithFaces).toHaveBeenCalledWith(libraryId, 1000, undefined);
      expect(mocks.galleryAsset.getByLibraryIdWithFaces).toHaveBeenCalledWith(libraryId, 1000, assetId2);
      expect(mocks.job.queue).toHaveBeenCalledWith({
        name: JobName.SharedSpacePersonDedup,
        data: { spaceId },
      });
    });

    it('does not queue identity reconciliation when library sync finds assets but changes no space people', async () => {
      const spaceId = newUuid();
      const libraryId = newUuid();
      const assetId = newUuid();

      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true }));
      mocks.sharedSpace.hasLibraryLink.mockResolvedValue(true);
      mocks.galleryAsset.getByLibraryIdWithFaces.mockResolvedValueOnce([{ id: assetId }]).mockResolvedValueOnce([]);
      mocks.sharedSpace.isAssetInSpace.mockResolvedValue(true);
      mocks.sharedSpace.getAssetFacesForMatching.mockResolvedValue([]);
      mocks.sharedSpace.getPetFacesForAsset.mockResolvedValue([]);

      const result = await sut.handleSharedSpaceLibraryFaceSync({ spaceId, libraryId });

      expect(result).toBe(JobStatus.Success);
      expect(mocks.sharedSpace.getAssetFacesForMatching).toHaveBeenCalledWith(assetId);
      expect(mocks.job.queue).toHaveBeenCalledTimes(1);
      expect(mocks.job.queue).toHaveBeenCalledWith({
        name: JobName.SharedSpacePersonDedup,
        data: { spaceId },
      });
      expect(mocks.job.queue).not.toHaveBeenCalledWith(
        expect.objectContaining({ name: JobName.SharedSpaceIdentityReconciliation }),
      );
    });

    it('should skip when space does not exist', async () => {
      mocks.sharedSpace.getById.mockResolvedValue(void 0);
      const result = await sut.handleSharedSpaceLibraryFaceSync({ spaceId: newUuid(), libraryId: newUuid() });
      expect(result).toBe(JobStatus.Skipped);
    });

    it('should skip when face recognition is disabled on the space', async () => {
      const spaceId = newUuid();
      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: false }));
      const result = await sut.handleSharedSpaceLibraryFaceSync({ spaceId, libraryId: newUuid() });
      expect(result).toBe(JobStatus.Skipped);
    });

    it('should skip when library link was removed before job runs', async () => {
      const spaceId = newUuid();
      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true }));
      mocks.sharedSpace.hasLibraryLink.mockResolvedValue(false);
      const result = await sut.handleSharedSpaceLibraryFaceSync({ spaceId, libraryId: newUuid() });
      expect(result).toBe(JobStatus.Skipped);
    });

    it('should succeed with no work when library has no assets with faces', async () => {
      const spaceId = newUuid();
      const libraryId = newUuid();
      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true }));
      mocks.sharedSpace.hasLibraryLink.mockResolvedValue(true);
      mocks.galleryAsset.getByLibraryIdWithFaces.mockResolvedValue([]);
      const result = await sut.handleSharedSpaceLibraryFaceSync({ spaceId, libraryId });
      expect(result).toBe(JobStatus.Success);
      expect(mocks.job.queue).toHaveBeenCalledTimes(1);
      expect(mocks.job.queue).toHaveBeenCalledWith({
        name: JobName.SharedSpacePersonDedup,
        data: { spaceId },
      });
      expect(mocks.job.queue).not.toHaveBeenCalledWith(
        expect.objectContaining({ name: JobName.SharedSpaceIdentityReconciliation }),
      );
    });

    it('should stop syncing when library is unlinked during iteration', async () => {
      const spaceId = newUuid();
      const libraryId = newUuid();
      const assetId1 = newUuid();
      const assetId2 = newUuid();

      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true }));
      mocks.sharedSpace.hasLibraryLink
        .mockResolvedValueOnce(true) // initial check
        .mockResolvedValueOnce(true) // first batch check inside loop
        .mockResolvedValueOnce(false); // second batch check — unlinked
      mocks.galleryAsset.getByLibraryIdWithFaces
        .mockResolvedValueOnce([{ id: assetId1 }])
        .mockResolvedValueOnce([{ id: assetId2 }]);
      mocks.sharedSpace.getAssetFacesForMatching.mockResolvedValue([]);
      mocks.sharedSpace.getPetFacesForAsset.mockResolvedValue([]);

      const result = await sut.handleSharedSpaceLibraryFaceSync({ spaceId, libraryId });

      expect(result).toBe(JobStatus.Success);
      // Only first batch should be processed
      expect(mocks.galleryAsset.getByLibraryIdWithFaces).toHaveBeenCalledTimes(1);
      expect(mocks.sharedSpace.getAssetFacesForMatching).toHaveBeenCalledTimes(1);
    });

    it('should call face matching for each asset with faces', async () => {
      const spaceId = newUuid();
      const libraryId = newUuid();
      const assetId = newUuid();
      const faceId = newUuid();
      const personalPersonId = newUuid();

      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true }));
      mocks.sharedSpace.hasLibraryLink.mockResolvedValue(true);
      mocks.galleryAsset.getByLibraryIdWithFaces.mockResolvedValueOnce([{ id: assetId }]).mockResolvedValueOnce([]);
      mocks.sharedSpace.getAssetFacesForMatching.mockResolvedValue([
        { id: faceId, assetId, personId: personalPersonId, embedding: '[0.1,0.2]' },
      ]);
      mocks.sharedSpace.isPersonFaceAssigned.mockResolvedValue(false);
      mocks.sharedSpace.findClosestSpacePerson.mockResolvedValue([]);
      mocks.sharedSpace.findSpacePersonByLinkedPersonId.mockResolvedValue(void 0 as any);
      mocks.sharedSpace.addPersonFaces.mockResolvedValue([]);
      mocks.sharedSpace.createPerson.mockResolvedValue(factory.sharedSpacePerson({ spaceId }));
      mocks.person.getByGroupIdOnly.mockResolvedValue(factory.person({ personGroupId: personalPersonId }));
      mocks.sharedSpace.getPetFacesForAsset.mockResolvedValue([]);

      const result = await sut.handleSharedSpaceLibraryFaceSync({ spaceId, libraryId });
      expect(result).toBe(JobStatus.Success);
      expect(mocks.sharedSpace.getAssetFacesForMatching).toHaveBeenCalledWith(assetId);
      expect(mocks.job.queue).toHaveBeenCalledWith({
        name: JobName.SharedSpacePersonDedup,
        data: { spaceId },
      });
    });

    it('should create new space person for unmatched face', async () => {
      const spaceId = newUuid();
      const libraryId = newUuid();
      const assetId = newUuid();
      const faceId = newUuid();
      const personalPersonId = newUuid();

      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true }));
      mocks.sharedSpace.hasLibraryLink.mockResolvedValue(true);
      mocks.galleryAsset.getByLibraryIdWithFaces.mockResolvedValueOnce([{ id: assetId }]).mockResolvedValueOnce([]);
      mocks.sharedSpace.getAssetFacesForMatching.mockResolvedValue([
        { id: faceId, assetId, personId: personalPersonId, embedding: '[0.1,0.2]' },
      ]);
      mocks.sharedSpace.isPersonFaceAssigned.mockResolvedValue(false);
      mocks.sharedSpace.findClosestSpacePerson.mockResolvedValue([]);
      mocks.sharedSpace.findSpacePersonByLinkedPersonId.mockResolvedValue(void 0 as any);
      mocks.sharedSpace.createPerson.mockResolvedValue(factory.sharedSpacePerson({ spaceId }));
      mocks.sharedSpace.addPersonFaces.mockResolvedValue([]);
      mocks.person.getByGroupIdOnly.mockResolvedValue(factory.person({ personGroupId: personalPersonId }));
      mocks.sharedSpace.getPetFacesForAsset.mockResolvedValue([]);

      await sut.handleSharedSpaceLibraryFaceSync({ spaceId, libraryId });
      expect(mocks.sharedSpace.createPerson).toHaveBeenCalled();
      expect(mocks.sharedSpace.addPersonFaces).toHaveBeenCalled();
      expect(mocks.job.queue).toHaveBeenCalledWith({
        name: JobName.SharedSpacePersonDedup,
        data: { spaceId },
      });
    });

    it('should match face to existing space person via Layer 2 when Layer 1 has no match', async () => {
      const spaceId = newUuid();
      const libraryId = newUuid();
      const assetId = newUuid();
      const faceId = newUuid();
      const personalPersonId = newUuid();
      const existingPersonId = newUuid();

      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true }));
      mocks.sharedSpace.hasLibraryLink.mockResolvedValue(true);
      mocks.galleryAsset.getByLibraryIdWithFaces.mockResolvedValueOnce([{ id: assetId }]).mockResolvedValueOnce([]);
      mocks.sharedSpace.getAssetFacesForMatching.mockResolvedValue([
        { id: faceId, assetId, personId: personalPersonId, embedding: '[0.1,0.2]' },
      ]);
      mocks.sharedSpace.isPersonFaceAssigned.mockResolvedValue(false);
      mocks.sharedSpace.findSpacePersonByLinkedPersonId.mockResolvedValue(void 0 as any);
      mocks.sharedSpace.findClosestSpacePerson.mockResolvedValue([
        { personId: existingPersonId, name: '', distance: 0.3 },
      ]);
      mocks.sharedSpace.addPersonFaces.mockResolvedValue([]);
      mocks.sharedSpace.getPetFacesForAsset.mockResolvedValue([]);

      await sut.handleSharedSpaceLibraryFaceSync({ spaceId, libraryId });
      expect(mocks.sharedSpace.addPersonFaces).toHaveBeenCalledWith(
        [{ personId: existingPersonId, assetFaceId: faceId }],
        { skipRecount: true },
      );
      expect(mocks.sharedSpace.createPerson).not.toHaveBeenCalled();
      expect(mocks.job.queue).toHaveBeenCalledWith({
        name: JobName.SharedSpacePersonDedup,
        data: { spaceId },
      });
    });

    it('should reuse existing space person when face personId matches (Layer 1 dedup)', async () => {
      const spaceId = newUuid();
      const libraryId = newUuid();
      const assetId = newUuid();
      const faceId = newUuid();
      const personalPersonId = newUuid();
      const existingSpacePersonId = newUuid();

      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true }));
      mocks.sharedSpace.hasLibraryLink.mockResolvedValue(true);
      mocks.galleryAsset.getByLibraryIdWithFaces.mockResolvedValueOnce([{ id: assetId }]).mockResolvedValueOnce([]);
      mocks.sharedSpace.getAssetFacesForMatching.mockResolvedValue([
        { id: faceId, assetId, personId: personalPersonId, embedding: '[0.1,0.2]' },
      ]);
      mocks.sharedSpace.isPersonFaceAssigned.mockResolvedValue(false);
      mocks.sharedSpace.findClosestSpacePerson.mockResolvedValue([]); // No embedding match
      mocks.sharedSpace.findSpacePersonByLinkedPersonId.mockResolvedValue(
        factory.sharedSpacePerson({ id: existingSpacePersonId, spaceId }),
      );
      mocks.sharedSpace.addPersonFaces.mockResolvedValue([]);
      mocks.sharedSpace.getPetFacesForAsset.mockResolvedValue([]);

      await sut.handleSharedSpaceLibraryFaceSync({ spaceId, libraryId });

      // Should NOT create a new person
      expect(mocks.sharedSpace.createPerson).not.toHaveBeenCalled();
      // Should assign face to the existing space person found by personId
      expect(mocks.sharedSpace.addPersonFaces).toHaveBeenCalledWith(
        [{ personId: existingSpacePersonId, assetFaceId: faceId }],
        { skipRecount: true },
      );
      expect(mocks.job.queue).toHaveBeenCalledWith({
        name: JobName.SharedSpacePersonDedup,
        data: { spaceId },
      });
    });

    it('should prefer Layer 1 personId match over Layer 2 embedding match', async () => {
      const spaceId = newUuid();
      const libraryId = newUuid();
      const assetId = newUuid();
      const faceId = newUuid();
      const personalPersonId = newUuid();
      const existingSpacePersonId = newUuid();

      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true }));
      mocks.sharedSpace.hasLibraryLink.mockResolvedValue(true);
      mocks.galleryAsset.getByLibraryIdWithFaces.mockResolvedValueOnce([{ id: assetId }]).mockResolvedValueOnce([]);
      mocks.sharedSpace.getAssetFacesForMatching.mockResolvedValue([
        { id: faceId, assetId, personId: personalPersonId, embedding: '[0.1,0.2]' },
      ]);
      mocks.sharedSpace.isPersonFaceAssigned.mockResolvedValue(false);
      mocks.sharedSpace.findSpacePersonByLinkedPersonId.mockResolvedValue(
        factory.sharedSpacePerson({ id: existingSpacePersonId, spaceId }),
      );
      mocks.sharedSpace.addPersonFaces.mockResolvedValue([]);
      mocks.sharedSpace.getPetFacesForAsset.mockResolvedValue([]);

      await sut.handleSharedSpaceLibraryFaceSync({ spaceId, libraryId });

      // Layer 1 hit — no embedding search should run
      expect(mocks.sharedSpace.findSpacePersonByLinkedPersonId).toHaveBeenCalledWith(spaceId, personalPersonId);
      expect(mocks.sharedSpace.findClosestSpacePerson).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.addPersonFaces).toHaveBeenCalledWith(
        [{ personId: existingSpacePersonId, assetFaceId: faceId }],
        { skipRecount: true },
      );
      expect(mocks.job.queue).toHaveBeenCalledWith({
        name: JobName.SharedSpacePersonDedup,
        data: { spaceId },
      });
    });

    it('should create new space person only when no personId match exists', async () => {
      const spaceId = newUuid();
      const libraryId = newUuid();
      const assetId = newUuid();
      const faceId = newUuid();
      const personalPersonId = newUuid();

      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true }));
      mocks.sharedSpace.hasLibraryLink.mockResolvedValue(true);
      mocks.galleryAsset.getByLibraryIdWithFaces.mockResolvedValueOnce([{ id: assetId }]).mockResolvedValueOnce([]);
      mocks.sharedSpace.getAssetFacesForMatching.mockResolvedValue([
        { id: faceId, assetId, personId: personalPersonId, embedding: '[0.1,0.2]' },
      ]);
      mocks.sharedSpace.isPersonFaceAssigned.mockResolvedValue(false);
      mocks.sharedSpace.findClosestSpacePerson.mockResolvedValue([]); // No embedding match
      mocks.sharedSpace.findSpacePersonByLinkedPersonId.mockResolvedValue(void 0 as any); // No personId match either
      mocks.sharedSpace.createPerson.mockResolvedValue(factory.sharedSpacePerson({ spaceId }));
      mocks.sharedSpace.addPersonFaces.mockResolvedValue([]);
      mocks.sharedSpace.getPetFacesForAsset.mockResolvedValue([]);

      await sut.handleSharedSpaceLibraryFaceSync({ spaceId, libraryId });

      expect(mocks.sharedSpace.createPerson).toHaveBeenCalled();
      expect(mocks.job.queue).toHaveBeenCalledWith({
        name: JobName.SharedSpacePersonDedup,
        data: { spaceId },
      });
    });

    it('should queue full-space identity reconciliation after linked library face sync changes space evidence', async () => {
      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: 'space-1', faceRecognitionEnabled: true }));
      mocks.sharedSpace.hasLibraryLink.mockResolvedValue(true);
      mocks.galleryAsset.getByLibraryIdWithFaces.mockResolvedValueOnce([{ id: 'asset-1' }]).mockResolvedValueOnce([]);
      mockOneAffectedSpacePerson();

      await sut.handleSharedSpaceLibraryFaceSync({ spaceId: 'space-1', libraryId: 'library-1' });

      expect(mocks.job.queue).toHaveBeenCalledWith({
        name: JobName.SharedSpaceIdentityReconciliation,
        data: { spaceId: 'space-1' },
      });
    });
  });

  describe('handleSharedSpaceAlbumFaceSync', () => {
    it('should skip when space does not exist', async () => {
      mocks.sharedSpace.getById.mockResolvedValue(void 0);
      const result = await sut.handleSharedSpaceAlbumFaceSync({ spaceId: newUuid(), albumId: newUuid() });
      expect(result).toBe(JobStatus.Skipped);
    });

    it('should skip when face recognition is disabled on the space', async () => {
      const spaceId = newUuid();
      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: false }));
      const result = await sut.handleSharedSpaceAlbumFaceSync({ spaceId, albumId: newUuid() });
      expect(result).toBe(JobStatus.Skipped);
    });

    it('should skip when album link was removed before job runs', async () => {
      const spaceId = newUuid();
      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true }));
      mocks.sharedSpace.hasAlbumLink.mockResolvedValue(false);
      const result = await sut.handleSharedSpaceAlbumFaceSync({ spaceId, albumId: newUuid() });
      expect(result).toBe(JobStatus.Skipped);
    });

    it('should succeed with no work when album has no assets with faces', async () => {
      const spaceId = newUuid();
      const albumId = newUuid();
      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true }));
      mocks.sharedSpace.hasAlbumLink.mockResolvedValue(true);
      mocks.galleryAsset.getByAlbumIdWithFaces.mockResolvedValue([]);
      const result = await sut.handleSharedSpaceAlbumFaceSync({ spaceId, albumId });
      expect(result).toBe(JobStatus.Success);
      expect(mocks.job.queue).toHaveBeenCalledTimes(1);
      expect(mocks.job.queue).toHaveBeenCalledWith({
        name: JobName.SharedSpacePersonDedup,
        data: { spaceId },
      });
      expect(mocks.job.queue).not.toHaveBeenCalledWith(
        expect.objectContaining({ name: JobName.SharedSpaceIdentityReconciliation }),
      );
    });

    it('should process album assets with faces in batches', async () => {
      const spaceId = newUuid();
      const albumId = newUuid();
      const assetId1 = newUuid();
      const assetId2 = newUuid();

      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true }));
      mocks.sharedSpace.hasAlbumLink.mockResolvedValue(true);
      mocks.galleryAsset.getByAlbumIdWithFaces
        .mockResolvedValueOnce([{ id: assetId1 }, { id: assetId2 }])
        .mockResolvedValueOnce([]);
      mocks.sharedSpace.getAssetFacesForMatching.mockResolvedValue([]);
      mocks.sharedSpace.getPetFacesForAsset.mockResolvedValue([]);

      const result = await sut.handleSharedSpaceAlbumFaceSync({ spaceId, albumId });

      expect(result).toBe(JobStatus.Success);
      expect(mocks.galleryAsset.getByAlbumIdWithFaces).toHaveBeenCalledWith(albumId, spaceId, 1000, undefined);
      expect(mocks.galleryAsset.getByAlbumIdWithFaces).toHaveBeenCalledWith(albumId, spaceId, 1000, assetId2);
      expect(mocks.job.queue).toHaveBeenCalledWith({
        name: JobName.SharedSpacePersonDedup,
        data: { spaceId },
      });
    });

    it('should stop syncing when album is unlinked during iteration', async () => {
      const spaceId = newUuid();
      const albumId = newUuid();
      const assetId1 = newUuid();
      const assetId2 = newUuid();

      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true }));
      mocks.sharedSpace.hasAlbumLink
        .mockResolvedValueOnce(true) // initial check
        .mockResolvedValueOnce(true) // first batch check inside loop
        .mockResolvedValueOnce(false); // second batch check — unlinked
      mocks.galleryAsset.getByAlbumIdWithFaces
        .mockResolvedValueOnce([{ id: assetId1 }])
        .mockResolvedValueOnce([{ id: assetId2 }]);
      mocks.sharedSpace.getAssetFacesForMatching.mockResolvedValue([]);
      mocks.sharedSpace.getPetFacesForAsset.mockResolvedValue([]);

      const result = await sut.handleSharedSpaceAlbumFaceSync({ spaceId, albumId });

      expect(result).toBe(JobStatus.Success);
      // Only first batch should be processed
      expect(mocks.galleryAsset.getByAlbumIdWithFaces).toHaveBeenCalledTimes(1);
      expect(mocks.sharedSpace.getAssetFacesForMatching).toHaveBeenCalledTimes(1);
    });
  });

  describe('handleSharedSpacePersonDedup', () => {
    beforeEach(() => {
      // No owner has both people. Two people of one space always count as a space conflict.
      mocks.faceIdentity.getMergeConflicts.mockResolvedValue({
        personalProfileConflictCount: 0,
        spaceProfileConflictCount: 1,
      });
      mocks.sharedSpace.recountPersons.mockResolvedValue(void 0 as any);
      mocks.sharedSpace.deleteOrphanedPersons.mockResolvedValue(void 0 as any);
      (mocks.sharedSpace as any).repairInvalidRepresentativeFaces = vi.fn().mockResolvedValue(void 0 as any);
      mocks.sharedSpace.repairOrphanedRepresentativeFaces.mockResolvedValue(void 0 as any);
      mocks.sharedSpace.getFirstFaceIdForPerson.mockResolvedValue(null);
      mocks.sharedSpace.getFaceIdsForPerson.mockResolvedValue([]);
    });

    it('should skip when space does not exist', async () => {
      mocks.sharedSpace.getById.mockResolvedValue(void 0);
      const result = await sut.handleSharedSpacePersonDedup({ spaceId: newUuid() });
      expect(result).toBe(JobStatus.Skipped);
    });

    it('should skip when face recognition is disabled', async () => {
      const spaceId = newUuid();
      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: false }));
      const result = await sut.handleSharedSpacePersonDedup({ spaceId });
      expect(result).toBe(JobStatus.Skipped);
    });

    it('should succeed with no merges when space has no people', async () => {
      const spaceId = newUuid();
      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true }));
      mocks.sharedSpace.getSpacePersonsWithEmbeddings.mockResolvedValue([]);

      const result = await sut.handleSharedSpacePersonDedup({ spaceId });
      expect(result).toBe(JobStatus.Success);
    });

    it('moves nothing when one owner has both people, and queues no further pass (#1227)', async () => {
      const spaceId = newUuid();
      const [personA, personB] = ['identity-a', 'identity-b'].map((identityId) => ({
        id: newUuid(),
        name: identityId,
        type: 'person',
        isHidden: false,
        faceCount: 1,
        identityId,
        representativeFaceId: null,
        embedding: '[0.1,0.2]',
      }));
      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true }));
      mocks.sharedSpace.getSpacePersonsWithEmbeddings.mockResolvedValue([personA, personB] as any);
      mocks.sharedSpace.findClosestSpacePerson.mockImplementation(
        (_spaceId: string, _embedding: string, options: { excludePersonIds?: string[] }) => {
          const other = options.excludePersonIds?.includes(personA.id) ? personB : personA;
          return Promise.resolve([{ personId: other.id, name: other.name, distance: 0.1 }]);
        },
      );
      mocks.sharedSpace.deleteOrphanedPersons.mockResolvedValue(void 0 as any);
      mocks.faceIdentity.getMergeConflicts.mockResolvedValue({
        personalProfileConflictCount: 1,
        spaceProfileConflictCount: 1,
      });

      const result = await sut.handleSharedSpacePersonDedup({ spaceId });

      expect(result).toBe(JobStatus.Success);
      expect(mocks.sharedSpace.reassignPersonFacesSafe).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.migrateAliases).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.deletePerson).not.toHaveBeenCalled();
      expect(mocks.faceIdentity.mergeIdentities).not.toHaveBeenCalled();
      expect(mocks.job.queue).not.toHaveBeenCalled();
    });

    it('should merge two people of the same type when embedding match found', async () => {
      const spaceId = newUuid();
      const personA = newUuid();
      const personB = newUuid();

      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true }));
      mocks.sharedSpace.getSpacePersonsWithEmbeddings
        .mockResolvedValueOnce([
          {
            id: personA,
            name: 'Alice',
            type: 'person',
            isHidden: false,
            faceCount: 5,
            representativeFaceId: null,
            embedding: '[0.1,0.2]',
          },
          {
            id: personB,
            name: '',
            type: 'person',
            isHidden: false,
            faceCount: 2,
            representativeFaceId: null,
            embedding: '[0.11,0.21]',
          },
        ])
        .mockResolvedValueOnce([
          {
            id: personA,
            name: 'Alice',
            type: 'person',
            isHidden: false,
            faceCount: 5,
            representativeFaceId: null,
            embedding: '[0.1,0.2]',
          },
        ]);
      mocks.sharedSpace.findClosestSpacePerson.mockImplementation(
        (_spaceId: string, _embedding: string, options: { excludePersonIds?: string[] }) => {
          if (options.excludePersonIds?.includes(personA)) {
            return Promise.resolve([{ personId: personB, name: '', distance: 0.1 }]);
          }
          if (options.excludePersonIds?.includes(personB)) {
            return Promise.resolve([{ personId: personA, name: 'Alice', distance: 0.1 }]);
          }
          return Promise.resolve([]);
        },
      );
      mocks.sharedSpace.reassignPersonFacesSafe.mockResolvedValue(void 0 as any);
      mocks.sharedSpace.migrateAliases.mockResolvedValue(void 0 as any);
      mocks.sharedSpace.updatePerson.mockResolvedValue(void 0 as any);
      mocks.sharedSpace.deletePerson.mockResolvedValue(void 0 as any);
      mocks.sharedSpace.getFaceIdsForPerson.mockResolvedValue([{ assetFaceId: 'moved-face' }]);

      const result = await sut.handleSharedSpacePersonDedup({ spaceId });
      expect(result).toBe(JobStatus.Success);
      expect(mocks.sharedSpace.reassignPersonFacesSafe).toHaveBeenCalledWith(personB, personA);
      expect(mocks.facePersonVerdict.drainPendingForFaces).toHaveBeenCalledWith(['moved-face']);
      expect(mocks.sharedSpace.deletePerson).toHaveBeenCalledWith(personB);
      expect(mocks.sharedSpace.recountPersons).toHaveBeenCalledWith([personA]);
      expect(mocks.sharedSpace.deleteOrphanedPersons).toHaveBeenCalledWith(spaceId);
    });

    it('runs a single pass and re-queues the next dedup pass after a merge (keeps each job short)', async () => {
      const spaceId = newUuid();
      const personA = newUuid();
      const personB = newUuid();
      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true }));
      mocks.sharedSpace.getSpacePersonsWithEmbeddings
        .mockResolvedValueOnce([
          {
            id: personA,
            name: 'Alice',
            type: 'person',
            isHidden: false,
            faceCount: 5,
            representativeFaceId: null,
            embedding: '[0.1,0.2]',
          },
          {
            id: personB,
            name: '',
            type: 'person',
            isHidden: false,
            faceCount: 2,
            representativeFaceId: null,
            embedding: '[0.11,0.21]',
          },
        ])
        .mockResolvedValueOnce([
          {
            id: personA,
            name: 'Alice',
            type: 'person',
            isHidden: false,
            faceCount: 7,
            representativeFaceId: null,
            embedding: '[0.1,0.2]',
          },
        ]);
      mocks.sharedSpace.findClosestSpacePerson.mockImplementation(
        (_spaceId: string, _embedding: string, options: { excludePersonIds?: string[] }) => {
          if (options.excludePersonIds?.includes(personA)) {
            return Promise.resolve([{ personId: personB, name: '', distance: 0.1 }]);
          }
          return Promise.resolve([]);
        },
      );
      mocks.sharedSpace.reassignPersonFacesSafe.mockResolvedValue(void 0 as any);
      mocks.sharedSpace.migrateAliases.mockResolvedValue(void 0 as any);
      mocks.sharedSpace.updatePerson.mockResolvedValue(void 0 as any);
      mocks.sharedSpace.deletePerson.mockResolvedValue(void 0 as any);

      const result = await sut.handleSharedSpacePersonDedup({ spaceId });

      expect(result).toBe(JobStatus.Success);
      // Exactly one pass per job — the in-process up-to-100-pass loop is gone, so the BullMQ lock
      // never expires under a long handler.
      expect(mocks.sharedSpace.getSpacePersonsWithEmbeddings).toHaveBeenCalledTimes(1);
      // A merge happened, so a fresh, short follow-up pass is queued to continue the work.
      expect(mocks.job.queue).toHaveBeenCalledWith({
        name: JobName.SharedSpacePersonDedup,
        data: { spaceId, pass: 2 },
      });
    });

    it('does not re-queue another dedup pass when nothing merged', async () => {
      const spaceId = newUuid();
      const personA = newUuid();
      const personB = newUuid();
      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true }));
      mocks.sharedSpace.getSpacePersonsWithEmbeddings.mockResolvedValue([
        {
          id: personA,
          name: 'Alice',
          type: 'person',
          isHidden: false,
          faceCount: 5,
          representativeFaceId: null,
          embedding: '[0.1,0.2]',
        },
        {
          id: personB,
          name: 'Bob',
          type: 'person',
          isHidden: false,
          faceCount: 2,
          representativeFaceId: null,
          embedding: '[9,9]',
        },
      ]);
      mocks.sharedSpace.findClosestSpacePerson.mockResolvedValue([]);

      const result = await sut.handleSharedSpacePersonDedup({ spaceId });

      expect(result).toBe(JobStatus.Success);
      expect(mocks.job.queue).not.toHaveBeenCalledWith(
        expect.objectContaining({ name: JobName.SharedSpacePersonDedup }),
      );
    });

    it('skips the initial pass when a dedup chain is already running for the space (prevents a 2nd chain)', async () => {
      const spaceId = newUuid();
      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true }));
      mocks.sharedSpace.getSpacePersonsWithEmbeddings.mockResolvedValue([]);
      mocks.queueMaintenance.hasInFlightDedupChain.mockResolvedValue(true);

      const result = await sut.handleSharedSpacePersonDedup({ spaceId });

      expect(result).toBe(JobStatus.Skipped);
      // Bails out before scanning persons and never starts a parallel chain.
      expect(mocks.sharedSpace.getSpacePersonsWithEmbeddings).not.toHaveBeenCalled();
      expect(mocks.job.queue).not.toHaveBeenCalledWith(
        expect.objectContaining({ name: JobName.SharedSpacePersonDedup }),
      );
    });

    it('does not gate follow-up passes (pass >= 2) even when a chain is reported in flight', async () => {
      const spaceId = newUuid();
      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true }));
      mocks.sharedSpace.getSpacePersonsWithEmbeddings.mockResolvedValue([]);
      // A follow-up IS the running chain; gating it would stall dedup forever.
      mocks.queueMaintenance.hasInFlightDedupChain.mockResolvedValue(true);

      const result = await sut.handleSharedSpacePersonDedup({ spaceId, pass: 2 });

      expect(result).toBe(JobStatus.Success);
      expect(mocks.sharedSpace.getSpacePersonsWithEmbeddings).toHaveBeenCalled();
    });

    it('should physically merge strict identity-backed space people before merging supporting identities', async () => {
      const spaceId = 'space-1';
      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true }));
      mocks.sharedSpace.getSpacePersonsWithEmbeddings.mockResolvedValueOnce([
        {
          id: 'target-space-person',
          name: '',
          type: 'person',
          identityId: 'target-identity',
          isHidden: false,
          faceCount: 2,
          representativeFaceId: 'face-target',
          representativeFaceSource: 'auto',
          embedding: '[1,2,3]',
        },
        {
          id: 'source-space-person',
          name: '',
          type: 'person',
          identityId: 'source-identity',
          isHidden: false,
          faceCount: 1,
          representativeFaceId: 'face-source',
          representativeFaceSource: 'auto',
          embedding: '[1,2,4]',
        },
      ] as any);
      mocks.sharedSpace.getSpacePersonsWithEmbeddings.mockResolvedValueOnce([
        {
          id: 'target-space-person',
          name: '',
          type: 'person',
          identityId: 'target-identity',
          isHidden: false,
          faceCount: 3,
          representativeFaceId: 'face-target',
          representativeFaceSource: 'auto',
          embedding: '[1,2,3]',
        },
      ] as any);
      mocks.sharedSpace.findClosestSpacePerson.mockImplementation((_spaceId, _embedding, { excludePersonIds = [] }) =>
        Promise.resolve(
          [
            { personId: 'target-space-person', name: '', distance: 0.2, identityId: 'target-identity', type: 'person' },
            { personId: 'source-space-person', name: '', distance: 0.2, identityId: 'source-identity', type: 'person' },
          ].filter(({ personId }) => !excludePersonIds.includes(personId)),
        ),
      );
      mocks.faceIdentity.getSpaceMergeConflictPairs.mockResolvedValueOnce([
        { spaceId, sourceId: 'source-space-person', targetId: 'target-space-person' },
      ] as any);
      mocks.faceIdentity.getSpaceMergeConflictPairs.mockResolvedValue([]);
      mocks.sharedSpace.getPersonById.mockResolvedValue({
        id: 'target-space-person',
        spaceId,
        identityId: 'target-identity',
      } as any);
      mocks.sharedSpace.getIdentityEvidenceForSpacePerson.mockResolvedValue([
        { identityId: 'target-identity', type: 'person', supportingFaceCount: 2 },
        { identityId: 'source-identity', type: 'person', supportingFaceCount: 1 },
      ] as any);
      mocks.sharedSpace.reassignPersonFacesSafe.mockResolvedValue(void 0 as any);
      mocks.sharedSpace.migrateAliases.mockResolvedValue(void 0 as any);
      mocks.sharedSpace.deletePerson.mockResolvedValue(void 0 as any);

      await sut.handleSharedSpacePersonDedup({ spaceId });

      expect(mocks.sharedSpace.reassignPersonFacesSafe).toHaveBeenCalledWith(
        'source-space-person',
        'target-space-person',
      );
      expect(mocks.sharedSpace.migrateAliases).toHaveBeenCalledWith('source-space-person', 'target-space-person');
      expect(mocks.sharedSpace.deletePerson).toHaveBeenCalledWith('source-space-person');
      expect(mocks.faceIdentity.mergeIdentities).toHaveBeenCalledWith({
        targetIdentityId: 'target-identity',
        sourceIdentityIds: ['source-identity'],
        source: 'shared-space-evidence',
      });
      // While the source is still in the space, mergeIdentities refuses the pair (#1682).
      expect(mocks.sharedSpace.deletePerson.mock.invocationCallOrder[0]).toBeLessThan(
        mocks.faceIdentity.mergeIdentities.mock.invocationCallOrder[0],
      );
    });

    it('should skip identity-backed dedup when more than one compatible space match exists', async () => {
      setupIdentityBackedDedupFixture(mocks, { includeThirdPerson: true });
      mocks.sharedSpace.findClosestSpacePerson.mockResolvedValue([
        { personId: 'source-space-person', name: '', distance: 0.2, identityId: 'source-identity', type: 'person' },
        { personId: 'third-space-person', name: '', distance: 0.21, identityId: 'third-identity', type: 'person' },
      ]);

      await sut.handleSharedSpacePersonDedup({ spaceId: 'space-1' });

      expect(mocks.sharedSpace.reassignPersonFacesSafe).not.toHaveBeenCalled();
      expect(mocks.faceIdentity.mergeIdentities).not.toHaveBeenCalled();
    });

    it('should skip automatic dedup for hidden space people', async () => {
      setupIdentityBackedDedupFixture(mocks, { sourceHidden: true });

      await sut.handleSharedSpacePersonDedup({ spaceId: 'space-1' });

      expect(mocks.sharedSpace.reassignPersonFacesSafe).not.toHaveBeenCalled();
    });

    it('should succeed with no merges when space has one person (self-exclusion)', async () => {
      const spaceId = newUuid();
      const personA = newUuid();

      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true }));
      mocks.sharedSpace.getSpacePersonsWithEmbeddings.mockResolvedValue([
        {
          id: personA,
          name: 'Alice',
          type: 'person',
          isHidden: false,
          faceCount: 1,
          representativeFaceId: null,
          embedding: '[0.1,0.2]',
        },
      ]);
      mocks.sharedSpace.findClosestSpacePerson.mockResolvedValue([]);

      const result = await sut.handleSharedSpacePersonDedup({ spaceId });
      expect(result).toBe(JobStatus.Success);
      expect(mocks.sharedSpace.reassignPersonFacesSafe).not.toHaveBeenCalled();
    });

    it('should succeed with no merges when all persons are unique', async () => {
      const spaceId = newUuid();

      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true }));
      mocks.sharedSpace.getSpacePersonsWithEmbeddings.mockResolvedValue([
        {
          id: newUuid(),
          name: 'Alice',
          type: 'person',
          isHidden: false,
          faceCount: 1,
          representativeFaceId: null,
          embedding: '[0.1,0.2]',
        },
        {
          id: newUuid(),
          name: 'Bob',
          type: 'person',
          isHidden: false,
          faceCount: 1,
          representativeFaceId: null,
          embedding: '[0.9,0.8]',
        },
      ]);
      mocks.sharedSpace.findClosestSpacePerson.mockResolvedValue([]);

      const result = await sut.handleSharedSpacePersonDedup({ spaceId });
      expect(result).toBe(JobStatus.Success);
      expect(mocks.sharedSpace.reassignPersonFacesSafe).not.toHaveBeenCalled();
    });

    it('should handle transitive merge chains (A matches B, B matches C)', async () => {
      const spaceId = newUuid();
      const personA = newUuid();
      const personB = newUuid();
      const personC = newUuid();

      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true }));
      mocks.sharedSpace.getSpacePersonsWithEmbeddings
        .mockResolvedValueOnce([
          {
            id: personA,
            name: '',
            type: 'person',
            isHidden: false,
            faceCount: 3,
            representativeFaceId: null,
            embedding: '[0.1,0.2]',
          },
          {
            id: personB,
            name: '',
            type: 'person',
            isHidden: false,
            faceCount: 3,
            representativeFaceId: null,
            embedding: '[0.11,0.21]',
          },
          {
            id: personC,
            name: '',
            type: 'person',
            isHidden: false,
            faceCount: 3,
            representativeFaceId: null,
            embedding: '[0.12,0.22]',
          },
        ])
        .mockResolvedValueOnce([
          {
            id: personA,
            name: '',
            type: 'person',
            isHidden: false,
            faceCount: 3,
            representativeFaceId: null,
            embedding: '[0.1,0.2]',
          },
          {
            id: personC,
            name: '',
            type: 'person',
            isHidden: false,
            faceCount: 3,
            representativeFaceId: null,
            embedding: '[0.12,0.22]',
          },
        ])
        .mockResolvedValueOnce([
          {
            id: personA,
            name: '',
            type: 'person',
            isHidden: false,
            faceCount: 3,
            representativeFaceId: null,
            embedding: '[0.1,0.2]',
          },
        ]);
      let callCount = 0;
      mocks.sharedSpace.findClosestSpacePerson.mockImplementation(() => {
        callCount++;
        if (callCount === 1) {
          return Promise.resolve([{ personId: personB, name: '', distance: 0.1 }]);
        }
        if (callCount === 2) {
          return Promise.resolve([]);
        }
        if (callCount === 3) {
          return Promise.resolve([{ personId: personC, name: '', distance: 0.15 }]);
        }
        return Promise.resolve([]);
      });
      mocks.sharedSpace.reassignPersonFacesSafe.mockResolvedValue(void 0 as any);
      mocks.sharedSpace.migrateAliases.mockResolvedValue(void 0 as any);
      mocks.sharedSpace.updatePerson.mockResolvedValue(void 0 as any);
      mocks.sharedSpace.deletePerson.mockResolvedValue(void 0 as any);

      // Each job now runs a single pass and re-queues the next, so a transitive chain spans multiple
      // jobs: pass 1 merges B, pass 2 merges C, pass 3 converges. Drain the chain explicitly.
      await sut.handleSharedSpacePersonDedup({ spaceId });
      expect(mocks.job.queue).toHaveBeenCalledWith({
        name: JobName.SharedSpacePersonDedup,
        data: { spaceId, pass: 2 },
      });
      await sut.handleSharedSpacePersonDedup({ spaceId, pass: 2 });
      const result = await sut.handleSharedSpacePersonDedup({ spaceId, pass: 3 });

      expect(result).toBe(JobStatus.Success);
      expect(mocks.sharedSpace.deletePerson).toHaveBeenCalledWith(personB);
      expect(mocks.sharedSpace.deletePerson).toHaveBeenCalledWith(personC);
    });

    it('should gracefully handle person deleted between fetch and merge (concurrent safety)', async () => {
      const spaceId = newUuid();
      const personA = newUuid();
      const personB = newUuid();

      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true }));
      mocks.sharedSpace.getSpacePersonsWithEmbeddings
        .mockResolvedValueOnce([
          {
            id: personA,
            name: '',
            type: 'person',
            isHidden: false,
            faceCount: 5,
            representativeFaceId: null,
            embedding: '[0.1,0.2]',
          },
          {
            id: personB,
            name: '',
            type: 'person',
            isHidden: false,
            faceCount: 2,
            representativeFaceId: null,
            embedding: '[0.11,0.21]',
          },
        ])
        .mockResolvedValueOnce([]);
      mocks.sharedSpace.findClosestSpacePerson.mockResolvedValueOnce([{ personId: personB, name: '', distance: 0.1 }]);
      mocks.sharedSpace.reassignPersonFacesSafe.mockResolvedValue(void 0 as any);
      mocks.sharedSpace.migrateAliases.mockResolvedValue(void 0 as any);
      mocks.sharedSpace.updatePerson.mockRejectedValue(new Error('no result'));
      mocks.sharedSpace.deletePerson.mockResolvedValue(void 0 as any);

      const result = await sut.handleSharedSpacePersonDedup({ spaceId });
      expect(result).toBe(JobStatus.Success);
      expect(mocks.sharedSpace.deletePerson).toHaveBeenCalledWith(personB);
    });

    it('should skip match when findClosestSpacePerson returns a person already merged in this pass', async () => {
      const spaceId = newUuid();
      const personA = newUuid();
      const personB = newUuid();
      const personC = newUuid();

      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true }));
      mocks.sharedSpace.getSpacePersonsWithEmbeddings
        .mockResolvedValueOnce([
          {
            id: personA,
            name: '',
            type: 'person',
            isHidden: false,
            faceCount: 3,
            representativeFaceId: null,
            embedding: '[0.1,0.2]',
          },
          {
            id: personB,
            name: '',
            type: 'person',
            isHidden: false,
            faceCount: 3,
            representativeFaceId: null,
            embedding: '[0.11,0.21]',
          },
          {
            id: personC,
            name: '',
            type: 'person',
            isHidden: false,
            faceCount: 3,
            representativeFaceId: null,
            embedding: '[0.12,0.22]',
          },
        ])
        .mockResolvedValueOnce([
          {
            id: personA,
            name: '',
            type: 'person',
            isHidden: false,
            faceCount: 3,
            representativeFaceId: null,
            embedding: '[0.1,0.2]',
          },
        ]);
      mocks.sharedSpace.findClosestSpacePerson
        .mockResolvedValueOnce([{ personId: personB, name: '', distance: 0.1 }])
        .mockResolvedValueOnce([{ personId: personB, name: '', distance: 0.1 }])
        .mockResolvedValue([]);
      mocks.sharedSpace.reassignPersonFacesSafe.mockResolvedValue(void 0 as any);
      mocks.sharedSpace.migrateAliases.mockResolvedValue(void 0 as any);
      mocks.sharedSpace.updatePerson.mockResolvedValue(void 0 as any);
      mocks.sharedSpace.deletePerson.mockResolvedValue(void 0 as any);

      const result = await sut.handleSharedSpacePersonDedup({ spaceId });
      expect(result).toBe(JobStatus.Success);
      expect(mocks.sharedSpace.deletePerson).toHaveBeenCalledTimes(1);
      expect(mocks.sharedSpace.deletePerson).toHaveBeenCalledWith(personB);
    });

    it('should skip person that was already merged as a source earlier in same pass', async () => {
      const spaceId = newUuid();
      const personA = newUuid();
      const personB = newUuid();

      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true }));
      mocks.sharedSpace.getSpacePersonsWithEmbeddings
        .mockResolvedValueOnce([
          {
            id: personA,
            name: '',
            type: 'person',
            isHidden: false,
            faceCount: 5,
            representativeFaceId: null,
            embedding: '[0.1,0.2]',
          },
          {
            id: personB,
            name: '',
            type: 'person',
            isHidden: false,
            faceCount: 2,
            representativeFaceId: null,
            embedding: '[0.11,0.21]',
          },
        ])
        .mockResolvedValueOnce([
          {
            id: personA,
            name: '',
            type: 'person',
            isHidden: false,
            faceCount: 5,
            representativeFaceId: null,
            embedding: '[0.1,0.2]',
          },
        ]);
      mocks.sharedSpace.findClosestSpacePerson
        .mockResolvedValueOnce([{ personId: personB, name: '', distance: 0.1 }])
        .mockResolvedValue([]);
      mocks.sharedSpace.reassignPersonFacesSafe.mockResolvedValue(void 0 as any);
      mocks.sharedSpace.migrateAliases.mockResolvedValue(void 0 as any);
      mocks.sharedSpace.updatePerson.mockResolvedValue(void 0 as any);
      mocks.sharedSpace.deletePerson.mockResolvedValue(void 0 as any);

      const result = await sut.handleSharedSpacePersonDedup({ spaceId });
      expect(result).toBe(JobStatus.Success);
      expect(mocks.sharedSpace.reassignPersonFacesSafe).toHaveBeenCalledTimes(1);
    });

    it('should not merge people of different types', async () => {
      const spaceId = newUuid();
      const personA = newUuid();
      const petB = newUuid();

      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true }));
      mocks.sharedSpace.getSpacePersonsWithEmbeddings.mockResolvedValue([
        {
          id: personA,
          name: '',
          type: 'person',
          isHidden: false,
          faceCount: 1,
          representativeFaceId: null,
          embedding: '[0.1,0.2]',
        },
        {
          id: petB,
          name: '',
          type: 'pet',
          isHidden: false,
          faceCount: 1,
          representativeFaceId: null,
          embedding: '[0.11,0.21]',
        },
      ]);
      mocks.sharedSpace.findClosestSpacePerson.mockResolvedValue([]);

      const result = await sut.handleSharedSpacePersonDedup({ spaceId });
      expect(result).toBe(JobStatus.Success);
      expect(mocks.sharedSpace.reassignPersonFacesSafe).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.findClosestSpacePerson).toHaveBeenCalledWith(
        spaceId,
        expect.any(String),
        expect.objectContaining({ type: 'person' }),
      );
      expect(mocks.sharedSpace.findClosestSpacePerson).toHaveBeenCalledWith(
        spaceId,
        expect.any(String),
        expect.objectContaining({ type: 'pet' }),
      );
    });

    it('should preserve non-empty name when merging', async () => {
      const spaceId = newUuid();
      const personA = newUuid();
      const personB = newUuid();

      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true }));
      mocks.sharedSpace.getSpacePersonsWithEmbeddings
        .mockResolvedValueOnce([
          {
            id: personA,
            name: '',
            type: 'person',
            isHidden: false,
            faceCount: 5,
            representativeFaceId: null,
            embedding: '[0.1,0.2]',
          },
          {
            id: personB,
            name: 'Alice',
            type: 'person',
            isHidden: false,
            faceCount: 2,
            representativeFaceId: null,
            embedding: '[0.11,0.21]',
          },
        ])
        .mockResolvedValueOnce([
          {
            id: personA,
            name: 'Alice',
            type: 'person',
            isHidden: false,
            faceCount: 5,
            representativeFaceId: null,
            embedding: '[0.1,0.2]',
          },
        ]);
      mocks.sharedSpace.findClosestSpacePerson.mockImplementation(
        (_spaceId: string, _embedding: string, options: { excludePersonIds?: string[] }) => {
          if (options.excludePersonIds?.includes(personA)) {
            return Promise.resolve([{ personId: personB, name: 'Alice', distance: 0.1 }]);
          }
          if (options.excludePersonIds?.includes(personB)) {
            return Promise.resolve([{ personId: personA, name: '', distance: 0.1 }]);
          }
          return Promise.resolve([]);
        },
      );
      mocks.sharedSpace.reassignPersonFacesSafe.mockResolvedValue(void 0 as any);
      mocks.sharedSpace.migrateAliases.mockResolvedValue(void 0 as any);
      mocks.sharedSpace.updatePerson.mockResolvedValue(void 0 as any);
      mocks.sharedSpace.deletePerson.mockResolvedValue(void 0 as any);

      await sut.handleSharedSpacePersonDedup({ spaceId });

      expect(mocks.sharedSpace.updatePerson).toHaveBeenCalledWith(personA, expect.objectContaining({ name: 'Alice' }));
    });

    it('should keep hidden identity-less space people out of automatic dedup', async () => {
      setupIdentityBackedDedupFixture(mocks, { sourceIdentityId: null, targetIdentityId: null, sourceHidden: true });

      await sut.handleSharedSpacePersonDedup({ spaceId: 'space-1' });

      expect(mocks.sharedSpace.reassignPersonFacesSafe).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.updatePerson).not.toHaveBeenCalledWith(
        expect.any(String),
        expect.objectContaining({ isHidden: false }),
      );
    });

    it('should stop re-queuing at the pass cap to prevent a runaway chain', async () => {
      const spaceId = newUuid();
      const personA = newUuid();
      const personB = newUuid();

      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true }));
      // Always return the same 2 persons — simulates the bug where a deleted person keeps reappearing
      // and every pass keeps merging, so only the cap can stop the chain.
      mocks.sharedSpace.getSpacePersonsWithEmbeddings.mockResolvedValue([
        {
          id: personA,
          name: '',
          type: 'person',
          isHidden: false,
          faceCount: 1,
          representativeFaceId: null,
          embedding: '[0.1,0.2]',
        },
        {
          id: personB,
          name: '',
          type: 'person',
          isHidden: false,
          faceCount: 1,
          representativeFaceId: null,
          embedding: '[0.11,0.21]',
        },
      ]);
      mocks.sharedSpace.findClosestSpacePerson.mockResolvedValue([{ personId: personB, name: '', distance: 0.1 }]);
      mocks.sharedSpace.reassignPersonFacesSafe.mockResolvedValue(void 0 as any);
      mocks.sharedSpace.migrateAliases.mockResolvedValue(void 0 as any);
      mocks.sharedSpace.updatePerson.mockResolvedValue(void 0 as any);
      mocks.sharedSpace.deletePerson.mockResolvedValue(void 0 as any);

      // Below the cap a merge re-queues the next pass.
      await sut.handleSharedSpacePersonDedup({ spaceId, pass: SHARED_SPACE_DEDUP_MAX_PASSES - 1 });
      expect(mocks.job.queue).toHaveBeenCalledWith({
        name: JobName.SharedSpacePersonDedup,
        data: { spaceId, pass: SHARED_SPACE_DEDUP_MAX_PASSES },
      });

      mocks.job.queue.mockClear();

      // At the cap the merge still happens but no further pass is queued.
      const result = await sut.handleSharedSpacePersonDedup({ spaceId, pass: SHARED_SPACE_DEDUP_MAX_PASSES });
      expect(result).toBe(JobStatus.Success);
      expect(mocks.sharedSpace.deletePerson).toHaveBeenCalled();
      expect(mocks.job.queue).not.toHaveBeenCalledWith(
        expect.objectContaining({ name: JobName.SharedSpacePersonDedup }),
      );
    });

    it('should clean up orphaned persons even with no merges', async () => {
      const spaceId = newUuid();
      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true }));
      mocks.sharedSpace.getSpacePersonsWithEmbeddings.mockResolvedValue([]);

      const result = await sut.handleSharedSpacePersonDedup({ spaceId });
      expect(result).toBe(JobStatus.Success);
      expect(mocks.sharedSpace.deleteOrphanedPersons).toHaveBeenCalledWith(spaceId);
    });

    it('should update representativeFaceId on target after merge', async () => {
      const spaceId = newUuid();
      const personA = newUuid();
      const personB = newUuid();
      const newFaceId = newUuid();

      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true }));
      mocks.sharedSpace.getSpacePersonsWithEmbeddings
        .mockResolvedValueOnce([
          {
            id: personA,
            name: 'Alice',
            type: 'person',
            isHidden: false,
            faceCount: 5,
            representativeFaceId: null,
            embedding: '[0.1,0.2]',
          },
          {
            id: personB,
            name: '',
            type: 'person',
            isHidden: false,
            faceCount: 2,
            representativeFaceId: null,
            embedding: '[0.11,0.21]',
          },
        ])
        .mockResolvedValueOnce([
          {
            id: personA,
            name: 'Alice',
            type: 'person',
            isHidden: false,
            faceCount: 7,
            representativeFaceId: null,
            embedding: '[0.1,0.2]',
          },
        ]);
      mocks.sharedSpace.findClosestSpacePerson.mockImplementation(
        (_spaceId: string, _embedding: string, options: { excludePersonIds?: string[] }) => {
          if (options.excludePersonIds?.includes(personA)) {
            return Promise.resolve([{ personId: personB, name: '', distance: 0.1 }]);
          }
          return Promise.resolve([]);
        },
      );
      mocks.sharedSpace.reassignPersonFacesSafe.mockResolvedValue(void 0 as any);
      mocks.sharedSpace.migrateAliases.mockResolvedValue(void 0 as any);
      mocks.sharedSpace.updatePerson.mockResolvedValue(void 0 as any);
      mocks.sharedSpace.deletePerson.mockResolvedValue(void 0 as any);
      mocks.sharedSpace.getFirstFaceIdForPerson.mockResolvedValue(newFaceId);

      const result = await sut.handleSharedSpacePersonDedup({ spaceId });
      expect(result).toBe(JobStatus.Success);
      expect(mocks.sharedSpace.getFirstFaceIdForPerson).toHaveBeenCalledWith(personA);
      expect(mocks.sharedSpace.updatePerson).toHaveBeenCalledWith(personA, { representativeFaceId: newFaceId });
    });

    it('should repair orphaned representativeFaceIds before dedup loop', async () => {
      const spaceId = newUuid();
      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true }));
      mocks.sharedSpace.getSpacePersonsWithEmbeddings.mockResolvedValue([]);
      mocks.sharedSpace.repairOrphanedRepresentativeFaces.mockResolvedValue(void 0 as any);

      const result = await sut.handleSharedSpacePersonDedup({ spaceId });
      expect(result).toBe(JobStatus.Success);
      expect(mocks.sharedSpace.repairOrphanedRepresentativeFaces).toHaveBeenCalledWith(spaceId);
      // Repair should be called BEFORE getSpacePersonsWithEmbeddings
      const repairOrder = mocks.sharedSpace.repairOrphanedRepresentativeFaces.mock.invocationCallOrder[0];
      const embeddingsOrder = mocks.sharedSpace.getSpacePersonsWithEmbeddings.mock.invocationCallOrder[0];
      expect(repairOrder).toBeLessThan(embeddingsOrder);
    });

    it('does not refresh a valid manual representative face during dedup', async () => {
      const spaceId = newUuid();
      const targetId = newUuid();
      const sourceId = newUuid();
      mocks.sharedSpace.getById.mockResolvedValue(factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true }));
      mocks.sharedSpace.getSpacePersonsWithEmbeddings
        .mockResolvedValueOnce([
          {
            ...factory.sharedSpacePerson({
              id: targetId,
              spaceId,
              representativeFaceId: 'manual-face',
              representativeFaceSource: 'manual',
            }),
            embedding: '[0.1,0.2]',
          },
          {
            ...factory.sharedSpacePerson({ id: sourceId, spaceId, representativeFaceId: 'source-face' }),
            embedding: '[0.11,0.21]',
          },
        ] as any)
        .mockResolvedValueOnce([
          {
            ...factory.sharedSpacePerson({
              id: targetId,
              spaceId,
              representativeFaceId: 'manual-face',
              representativeFaceSource: 'manual',
            }),
            embedding: '[0.1,0.2]',
          },
        ] as any);
      mocks.sharedSpace.findClosestSpacePerson.mockResolvedValue([
        { personId: sourceId, distance: 0.05, name: '' },
      ] as any);
      mocks.sharedSpace.reassignPersonFacesSafe.mockResolvedValue(void 0 as any);
      mocks.sharedSpace.migrateAliases.mockResolvedValue(void 0 as any);
      mocks.sharedSpace.deletePerson.mockResolvedValue(void 0 as any);

      await sut.handleSharedSpacePersonDedup({ spaceId });

      expect(mocks.sharedSpace.getFirstFaceIdForPerson).not.toHaveBeenCalledWith(targetId);
      expect(mocks.sharedSpace.updatePerson).not.toHaveBeenCalledWith(
        targetId,
        expect.objectContaining({ representativeFaceId: expect.any(String) }),
      );
    });
  });

  describe('handleSharedSpaceBulkAddAssets', () => {
    it('should skip when user is no longer a member', async () => {
      mocks.sharedSpace.getMember.mockResolvedValue(void 0);

      const result = await sut.handleSharedSpaceBulkAddAssets({ spaceId: newUuid(), userId: newUuid() });

      expect(result).toBe(JobStatus.Skipped);
      expect(mocks.sharedSpace.bulkAddUserAssets).not.toHaveBeenCalled();
      expect(mocks.job.queue).not.toHaveBeenCalled();
      expectNoSharedSpaceFaceIdentityRootJobs(mocks);
    });

    it('should skip when user has been demoted to viewer', async () => {
      const spaceId = newUuid();
      const userId = newUuid();
      const viewerMember = makeMemberResult({ spaceId, userId, role: SharedSpaceRole.Viewer });

      mocks.sharedSpace.getMember.mockResolvedValue(viewerMember);

      const result = await sut.handleSharedSpaceBulkAddAssets({ spaceId, userId });

      expect(result).toBe(JobStatus.Skipped);
      expect(mocks.sharedSpace.bulkAddUserAssets).not.toHaveBeenCalled();
      expect(mocks.job.queue).not.toHaveBeenCalled();
      expectNoSharedSpaceFaceIdentityRootJobs(mocks);
    });

    it('should skip when space is deleted', async () => {
      const spaceId = newUuid();
      const userId = newUuid();
      const editorMember = makeMemberResult({ spaceId, userId, role: SharedSpaceRole.Editor });

      mocks.sharedSpace.getMember.mockResolvedValue(editorMember);
      mocks.sharedSpace.getById.mockResolvedValue(void 0);

      const result = await sut.handleSharedSpaceBulkAddAssets({ spaceId, userId });

      expect(result).toBe(JobStatus.Skipped);
      expect(mocks.sharedSpace.bulkAddUserAssets).not.toHaveBeenCalled();
      expect(mocks.job.queue).not.toHaveBeenCalled();
      expectNoSharedSpaceFaceIdentityRootJobs(mocks);
    });

    it('should call bulkAddUserAssets with correct spaceId and userId', async () => {
      const spaceId = newUuid();
      const userId = newUuid();
      const editorMember = makeMemberResult({ spaceId, userId, role: SharedSpaceRole.Editor });
      const space = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: false });

      mocks.sharedSpace.getMember.mockResolvedValue(editorMember);
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.bulkAddUserAssets.mockResolvedValue(5);
      mocks.sharedSpace.update.mockResolvedValue(space);
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);
      mocks.notification.create.mockResolvedValue({
        id: 'n1',
        createdAt: new Date(),
        level: 'success',
        type: 'Custom',
        title: '',
        description: null,
        data: null,
        readAt: null,
      } as any);

      await sut.handleSharedSpaceBulkAddAssets({ spaceId, userId });

      expect(mocks.sharedSpace.bulkAddUserAssets).toHaveBeenCalledWith(spaceId, userId);
    });

    it('should update lastActivityAt on the space', async () => {
      const spaceId = newUuid();
      const userId = newUuid();
      const editorMember = makeMemberResult({ spaceId, userId, role: SharedSpaceRole.Editor });
      const space = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: false });

      mocks.sharedSpace.getMember.mockResolvedValue(editorMember);
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.bulkAddUserAssets.mockResolvedValue(10);
      mocks.sharedSpace.update.mockResolvedValue(space);
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);
      mocks.notification.create.mockResolvedValue({
        id: 'n1',
        createdAt: new Date(),
        level: 'success',
        type: 'Custom',
        title: '',
        description: null,
        data: null,
        readAt: null,
      } as any);

      await sut.handleSharedSpaceBulkAddAssets({ spaceId, userId });

      expect(mocks.sharedSpace.update).toHaveBeenCalledWith(spaceId, { lastActivityAt: expect.any(Date) });
    });

    it('should log activity with count and bulk flag', async () => {
      const spaceId = newUuid();
      const userId = newUuid();
      const editorMember = makeMemberResult({ spaceId, userId, role: SharedSpaceRole.Editor });
      const space = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: false });

      mocks.sharedSpace.getMember.mockResolvedValue(editorMember);
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.bulkAddUserAssets.mockResolvedValue(42);
      mocks.sharedSpace.update.mockResolvedValue(space);
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);
      mocks.notification.create.mockResolvedValue({
        id: 'n1',
        createdAt: new Date(),
        level: 'success',
        type: 'Custom',
        title: '',
        description: null,
        data: null,
        readAt: null,
      } as any);

      await sut.handleSharedSpaceBulkAddAssets({ spaceId, userId });

      expect(mocks.sharedSpace.logActivity).toHaveBeenCalledWith({
        spaceId,
        userId,
        type: SharedSpaceActivityType.AssetAdd,
        data: { count: 42, bulk: true },
      });
    });

    it('should NOT log activity when count is 0', async () => {
      const spaceId = newUuid();
      const userId = newUuid();
      const editorMember = makeMemberResult({ spaceId, userId, role: SharedSpaceRole.Editor });
      const space = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: false });

      mocks.sharedSpace.getMember.mockResolvedValue(editorMember);
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.bulkAddUserAssets.mockResolvedValue(0);

      await sut.handleSharedSpaceBulkAddAssets({ spaceId, userId });

      expect(mocks.sharedSpace.logActivity).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.update).not.toHaveBeenCalled();
      expect(mocks.job.queue).not.toHaveBeenCalledWith(
        expect.objectContaining({ name: JobName.SharedSpaceFaceMatchAll }),
      );
      expectNoSharedSpaceFaceIdentityRootJobs(mocks);
    });

    it('should NOT send notification when count is 0', async () => {
      const spaceId = newUuid();
      const userId = newUuid();
      const editorMember = makeMemberResult({ spaceId, userId, role: SharedSpaceRole.Editor });
      const space = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: false });

      mocks.sharedSpace.getMember.mockResolvedValue(editorMember);
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.bulkAddUserAssets.mockResolvedValue(0);

      await sut.handleSharedSpaceBulkAddAssets({ spaceId, userId });

      expect(mocks.notification.create).not.toHaveBeenCalled();
      expect(mocks.websocket.clientSend).not.toHaveBeenCalled();
    });

    it('should queue SharedSpaceFaceMatchAll when faceRecognitionEnabled', async () => {
      const spaceId = newUuid();
      const userId = newUuid();
      const editorMember = makeMemberResult({ spaceId, userId, role: SharedSpaceRole.Editor });
      const space = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: true });

      mocks.sharedSpace.getMember.mockResolvedValue(editorMember);
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.bulkAddUserAssets.mockResolvedValue(100);
      mocks.sharedSpace.update.mockResolvedValue(space);
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);
      mocks.notification.create.mockResolvedValue({
        id: 'n1',
        createdAt: new Date(),
        level: 'success',
        type: 'Custom',
        title: '',
        description: null,
        data: null,
        readAt: null,
      } as any);

      await sut.handleSharedSpaceBulkAddAssets({ spaceId, userId });

      expect(mocks.job.queue).toHaveBeenCalledTimes(1);
      expect(mocks.job.queue).toHaveBeenCalledWith({
        name: JobName.SharedSpaceFaceMatchAll,
        data: { spaceId },
      });
    });

    it('should NOT queue SharedSpaceFaceMatchAll when faceRecognitionEnabled is false', async () => {
      const spaceId = newUuid();
      const userId = newUuid();
      const editorMember = makeMemberResult({ spaceId, userId, role: SharedSpaceRole.Editor });
      const space = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: false });

      mocks.sharedSpace.getMember.mockResolvedValue(editorMember);
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.bulkAddUserAssets.mockResolvedValue(10);
      mocks.sharedSpace.update.mockResolvedValue(space);
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);
      mocks.notification.create.mockResolvedValue({
        id: 'n1',
        createdAt: new Date(),
        level: 'success',
        type: 'Custom',
        title: '',
        description: null,
        data: null,
        readAt: null,
      } as any);

      await sut.handleSharedSpaceBulkAddAssets({ spaceId, userId });

      expect(mocks.job.queue).not.toHaveBeenCalledWith(
        expect.objectContaining({ name: JobName.SharedSpaceFaceMatchAll }),
      );
      expectNoSharedSpaceFaceIdentityRootJobs(mocks);
    });

    it('should send websocket notification on completion', async () => {
      const spaceId = newUuid();
      const userId = newUuid();
      const editorMember = makeMemberResult({ spaceId, userId, role: SharedSpaceRole.Editor });
      const space = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: false });

      mocks.sharedSpace.getMember.mockResolvedValue(editorMember);
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.bulkAddUserAssets.mockResolvedValue(200);
      mocks.sharedSpace.update.mockResolvedValue(space);
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);
      mocks.notification.create.mockResolvedValue({
        id: 'n1',
        createdAt: new Date(),
        level: 'success',
        type: 'Custom',
        title: 'Bulk add complete',
        description: '200 photos added to space',
        data: null,
        readAt: null,
      } as any);

      await sut.handleSharedSpaceBulkAddAssets({ spaceId, userId });

      expect(mocks.notification.create).toHaveBeenCalledWith(
        expect.objectContaining({
          userId,
          type: NotificationType.Custom,
          level: NotificationLevel.Success,
        }),
      );
      expect(mocks.websocket.clientSend).toHaveBeenCalledWith('on_notification', userId, expect.any(Object));
    });

    it('should return JobStatus.Failed when bulkAddUserAssets throws', async () => {
      const spaceId = newUuid();
      const userId = newUuid();
      const editorMember = makeMemberResult({ spaceId, userId, role: SharedSpaceRole.Editor });
      const space = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: false });

      mocks.sharedSpace.getMember.mockResolvedValue(editorMember);
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.bulkAddUserAssets.mockRejectedValue(new Error('FK constraint violation'));

      const result = await sut.handleSharedSpaceBulkAddAssets({ spaceId, userId });

      expect(result).toBe(JobStatus.Failed);
      expect(mocks.job.queue).not.toHaveBeenCalled();
      expectNoSharedSpaceFaceIdentityRootJobs(mocks);
    });

    it('should return JobStatus.Success on happy path', async () => {
      const spaceId = newUuid();
      const userId = newUuid();
      const editorMember = makeMemberResult({ spaceId, userId, role: SharedSpaceRole.Editor });
      const space = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: false });

      mocks.sharedSpace.getMember.mockResolvedValue(editorMember);
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.bulkAddUserAssets.mockResolvedValue(5);
      mocks.sharedSpace.update.mockResolvedValue(space);
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);
      mocks.notification.create.mockResolvedValue({
        id: 'n1',
        createdAt: new Date(),
        level: 'success',
        type: 'Custom',
        title: '',
        description: null,
        data: null,
        readAt: null,
      } as any);

      const result = await sut.handleSharedSpaceBulkAddAssets({ spaceId, userId });

      expect(result).toBe(JobStatus.Success);
    });
  });

  describe('getFilteredMapMarkers', () => {
    it('should return filtered map markers for the authenticated user', async () => {
      const auth = factory.auth();
      mocks.sharedSpace.getFilteredMapMarkers.mockResolvedValue([
        { id: 'asset-1', lat: 48.8566, lon: 2.3522, city: 'Paris', state: 'Île-de-France', country: 'France' },
      ] as any);

      const result = await sut.getFilteredMapMarkers(auth, { personIds: ['person-1'] });

      expect(result).toEqual([
        { id: 'asset-1', lat: 48.8566, lon: 2.3522, city: 'Paris', state: 'Île-de-France', country: 'France' },
      ]);
      expect(mocks.sharedSpace.getFilteredMapMarkers).toHaveBeenCalledWith(
        expect.objectContaining({
          userIds: [auth.user.id],
          personIds: ['person-1'],
          visibility: expect.anything(),
        }),
      );
    });

    it('should scope to space when spaceId is provided', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();

      mocks.access.sharedSpace.checkMemberAccess.mockResolvedValue(new Set([spaceId]));
      mocks.sharedSpace.getFilteredMapMarkers.mockResolvedValue([]);

      await sut.getFilteredMapMarkers(auth, { spaceId });

      expect(mocks.sharedSpace.getFilteredMapMarkers).toHaveBeenCalledWith(
        expect.objectContaining({
          spaceId,
          userIds: undefined,
        }),
      );
    });

    it('should throw when user lacks space access', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();

      mocks.access.sharedSpace.checkMemberAccess.mockResolvedValue(new Set());

      await expect(sut.getFilteredMapMarkers(auth, { spaceId })).rejects.toThrow();
    });

    // D1: the map used to be the ONLY caller in the server that asked searchAssetBuilder for OR
    // matching (personMatchAny/tagMatchAny — database.ts:721,724). Every timeline path ANDs, so
    // filtering /photos by Alice AND Bob and then clicking the map icon (which carries the very same
    // ?people=alice,bob chips) showed every asset with EITHER — identical chips, roughly double the
    // pins, a cluster panel (which ANDs) contradicting its own pin count, and an "Add all N to…"
    // count taken from the OR set while the collection got the AND set. The flags must be ABSENT so
    // the repository takes its hasAllPeople/hasTags branch, exactly like the timeline.
    it('should NOT pass personMatchAny/tagMatchAny to the repository (people and tags AND, like every timeline path)', async () => {
      const auth = factory.auth();
      mocks.sharedSpace.getFilteredMapMarkers.mockResolvedValue([]);

      await sut.getFilteredMapMarkers(auth, {
        personIds: ['person-1', 'person-2'],
        tagIds: ['tag-1', 'tag-2'],
      });

      expect(mocks.sharedSpace.getFilteredMapMarkers).toHaveBeenCalledWith(
        expect.objectContaining({
          personIds: ['person-1', 'person-2'],
          tagIds: ['tag-1', 'tag-2'],
        }),
      );
      const args = mocks.sharedSpace.getFilteredMapMarkers.mock.calls[0][0];
      expect(args.personMatchAny).toBeUndefined();
      expect(args.tagMatchAny).toBeUndefined();
    });

    it('should NOT pass personMatchAny for space person IDs (a space map ANDs its people too)', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      mocks.access.sharedSpace.checkMemberAccess.mockResolvedValue(new Set([spaceId]));
      mocks.sharedSpace.getFilteredMapMarkers.mockResolvedValue([]);

      await sut.getFilteredMapMarkers(auth, { spaceId, personIds: ['person-1', 'person-2'] });

      expect(mocks.sharedSpace.getFilteredMapMarkers).toHaveBeenCalledWith(
        expect.objectContaining({
          spacePersonIds: ['person-1', 'person-2'],
        }),
      );
      const args = mocks.sharedSpace.getFilteredMapMarkers.mock.calls[0][0];
      expect(args.personMatchAny).toBeUndefined();
      expect(args.tagMatchAny).toBeUndefined();
    });

    // #802 — the Map filter panel gained the "Text" section, so markers must honour the same
    // three text predicates the map timeline already does. searchAssetBuilder already implements
    // all three; only this mapping was missing.
    it('should pass description, originalFileName and ocr to repository', async () => {
      const auth = factory.auth();
      mocks.sharedSpace.getFilteredMapMarkers.mockResolvedValue([]);

      await sut.getFilteredMapMarkers(auth, {
        description: 'birthday cake',
        originalFileName: 'IMG_1234.jpg',
        ocr: 'happy birthday',
      });

      expect(mocks.sharedSpace.getFilteredMapMarkers).toHaveBeenCalledWith(
        expect.objectContaining({
          description: 'birthday cake',
          originalFileName: 'IMG_1234.jpg',
          ocr: 'happy birthday',
        }),
      );
    });

    it('should pass text filters when scoped to a space', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      mocks.access.sharedSpace.checkMemberAccess.mockResolvedValue(new Set([spaceId]));
      mocks.sharedSpace.getFilteredMapMarkers.mockResolvedValue([]);

      await sut.getFilteredMapMarkers(auth, { spaceId, description: 'birthday cake', ocr: 'happy birthday' });

      expect(mocks.sharedSpace.getFilteredMapMarkers).toHaveBeenCalledWith(
        expect.objectContaining({
          spaceId,
          description: 'birthday cake',
          ocr: 'happy birthday',
        }),
      );
    });

    it('should leave text filters undefined when not provided', async () => {
      const auth = factory.auth();
      mocks.sharedSpace.getFilteredMapMarkers.mockResolvedValue([]);

      await sut.getFilteredMapMarkers(auth, {});

      expect(mocks.sharedSpace.getFilteredMapMarkers).toHaveBeenCalledWith(
        expect.objectContaining({
          description: undefined,
          originalFileName: undefined,
          ocr: undefined,
        }),
      );
    });

    it('should pass city and country to repository', async () => {
      const auth = factory.auth();
      mocks.sharedSpace.getFilteredMapMarkers.mockResolvedValue([]);

      await sut.getFilteredMapMarkers(auth, { city: 'Paris', country: 'France' });

      expect(mocks.sharedSpace.getFilteredMapMarkers).toHaveBeenCalledWith(
        expect.objectContaining({
          city: 'Paris',
          country: 'France',
        }),
      );
    });

    // Finding 2 (#767 fresh instance): a Space filtered by description/filename/OCR carries those
    // filters to the map (encodeFilterParams), which hydrates, counts, and shows a chip for each —
    // but the marker query silently dropped all three, so the map showed EVERY pin in the space
    // while claiming the filter was active. searchAssetBuilder already supports all three
    // (database.ts); this proves the DTO -> repository forwarding.
    it('should pass description/originalFileName/ocr to repository', async () => {
      const auth = factory.auth();
      mocks.sharedSpace.getFilteredMapMarkers.mockResolvedValue([]);

      await sut.getFilteredMapMarkers(auth, {
        description: 'sunset',
        originalFileName: 'IMG_1234',
        ocr: 'stop sign',
      });

      expect(mocks.sharedSpace.getFilteredMapMarkers).toHaveBeenCalledWith(
        expect.objectContaining({
          description: 'sunset',
          originalFileName: 'IMG_1234',
          ocr: 'stop sign',
        }),
      );
    });

    it('should pass all filters together to repository', async () => {
      const auth = factory.auth();
      mocks.sharedSpace.getFilteredMapMarkers.mockResolvedValue([]);

      await sut.getFilteredMapMarkers(auth, {
        personIds: ['person-1'],
        tagIds: ['tag-1'],
        city: 'Paris',
        country: 'France',
        rating: 4,
        make: 'Canon',
        isNotInAlbum: true,
      });

      expect(mocks.sharedSpace.getFilteredMapMarkers).toHaveBeenCalledWith(
        expect.objectContaining({
          personIds: ['person-1'],
          tagIds: ['tag-1'],
          city: 'Paris',
          country: 'France',
          rating: 4,
          make: 'Canon',
          isNotInAlbum: true,
        }),
      );
      // D1: no OR matching — see the dedicated test above.
      const args = mocks.sharedSpace.getFilteredMapMarkers.mock.calls[0][0];
      expect(args.personMatchAny).toBeUndefined();
      expect(args.tagMatchAny).toBeUndefined();
    });

    it('should pass false has-no-album to repository without enabling the filter', async () => {
      const auth = factory.auth();
      mocks.sharedSpace.getFilteredMapMarkers.mockResolvedValue([]);

      await sut.getFilteredMapMarkers(auth, { isNotInAlbum: false });

      expect(mocks.sharedSpace.getFilteredMapMarkers).toHaveBeenCalledWith(
        expect.objectContaining({
          isNotInAlbum: false,
        }),
      );
    });

    it('should pass has-album to repository', async () => {
      const auth = factory.auth();
      mocks.sharedSpace.getFilteredMapMarkers.mockResolvedValue([]);

      await sut.getFilteredMapMarkers(auth, { isInAlbum: true });

      expect(mocks.sharedSpace.getFilteredMapMarkers).toHaveBeenCalledWith(
        expect.objectContaining({
          isInAlbum: true,
        }),
      );
    });

    it('should map undefined city/state/country to null', async () => {
      const auth = factory.auth();

      mocks.sharedSpace.getFilteredMapMarkers.mockResolvedValue([
        { id: 'asset-1', lat: 0, lon: 0, city: null, state: null, country: null },
      ] as any);

      const result = await sut.getFilteredMapMarkers(auth, {});

      expect(result[0].city).toBeNull();
      expect(result[0].state).toBeNull();
      expect(result[0].country).toBeNull();
    });

    // Which spaces widen the query and how person tokens resolve is the `filtered-map` row of
    // src/utils/viewer-scope.ts (table-tested there, including 00a7fd6bac's two-consumer split).
    it('passes the viewer’s filtered-map scope through to the marker query', async () => {
      const auth = factory.auth();
      const scope = {
        timelineSpaceIds: [newUuid()],
        personIds: ['person-1'],
        identityIds: ['identity-1'],
        spacePersonIds: ['space-person-1'],
        forceEmptyResult: false,
      };
      vi.spyOn(sut, 'resolveViewerScope').mockResolvedValue(scope);
      mocks.sharedSpace.getFilteredMapMarkers.mockResolvedValue([]);

      await sut.getFilteredMapMarkers(auth, { withSharedSpaces: true, personIds: ['space-person:x'] });

      expect(sut.resolveViewerScope).toHaveBeenCalledWith(
        auth,
        'filtered-map',
        expect.objectContaining({ withSharedSpaces: true, personIds: ['space-person:x'], spacePersonIds: undefined }),
      );
      expect(mocks.sharedSpace.getFilteredMapMarkers).toHaveBeenCalledWith(
        expect.objectContaining({ ...scope, userIds: [auth.user.id] }),
      );
    });

    it('treats person ids under a space scope as that space’s people', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      mocks.access.sharedSpace.checkMemberAccess.mockResolvedValue(new Set([spaceId]));
      vi.spyOn(sut, 'resolveViewerScope').mockResolvedValue({});
      mocks.sharedSpace.getFilteredMapMarkers.mockResolvedValue([]);

      await sut.getFilteredMapMarkers(auth, { spaceId, personIds: ['space-person-1'] });

      expect(sut.resolveViewerScope).toHaveBeenCalledWith(
        auth,
        'filtered-map',
        expect.objectContaining({ spaceId, personIds: undefined, spacePersonIds: ['space-person-1'] }),
      );
    });

    it('should NOT leak other-space content when spaceId is set (row 19)', async () => {
      const auth = factory.auth();
      const spaceB = newUuid();

      mocks.access.sharedSpace.checkMemberAccess.mockResolvedValue(new Set([spaceB]));
      mocks.sharedSpace.getFilteredMapMarkers.mockResolvedValue([]);

      await sut.getFilteredMapMarkers(auth, { spaceId: spaceB, withSharedSpaces: true });

      // With spaceId set, the service must scope only to that space — no userIds, no timelineSpaceIds.
      expect(mocks.sharedSpace.getFilteredMapMarkers).toHaveBeenCalledWith(
        expect.objectContaining({
          spaceId: spaceB,
          userIds: undefined,
        }),
      );
      expect(mocks.sharedSpace.getFilteredMapMarkers).toHaveBeenCalledWith(
        expect.not.objectContaining({ timelineSpaceIds: expect.anything() }),
      );
    });

    it('forwards lensModel to the repository', async () => {
      const auth = factory.auth();
      mocks.sharedSpace.getFilteredMapMarkers.mockResolvedValue([]);

      await sut.getFilteredMapMarkers(auth, { lensModel: 'RF24-70mm F2.8 L IS USM' } as FilteredMapMarkerDto);

      expect(mocks.sharedSpace.getFilteredMapMarkers).toHaveBeenCalledWith(
        expect.objectContaining({ lensModel: 'RF24-70mm F2.8 L IS USM' }),
      );
    });

    it('forwards state to the repository', async () => {
      const auth = factory.auth();
      mocks.sharedSpace.getFilteredMapMarkers.mockResolvedValue([]);

      await sut.getFilteredMapMarkers(auth, { state: 'State of Berlin' } as FilteredMapMarkerDto);

      expect(mocks.sharedSpace.getFilteredMapMarkers).toHaveBeenCalledWith(
        expect.objectContaining({ state: 'State of Berlin' }),
      );
    });

    it('forwards ownerId as a contributor filter, NOT as userIds', async () => {
      const auth = factory.auth();
      mocks.sharedSpace.getFilteredMapMarkers.mockResolvedValue([]);
      const ownerId = 'aaaaaaaa-aaaa-4aaa-aaaa-aaaaaaaaaaaa';

      await sut.getFilteredMapMarkers(auth, { ownerId } as FilteredMapMarkerDto);

      const args = mocks.sharedSpace.getFilteredMapMarkers.mock.calls[0][0];
      expect(args.ownerId).toBe(ownerId);
      // The trap: userIds is the OWNER SCOPING predicate. A contributor filter must never be
      // merged into it, or it widens the result set instead of narrowing it. Pin the exact owner
      // scope rather than `not.toContain(ownerId)` — that passed near-trivially (it also passes for
      // an EMPTY userIds, i.e. no owner scope at all, which is the very leak this test guards).
      expect(args.userIds).toEqual([auth.user.id]);
    });

    // searchAssetBuilder already supports albums via inAlbums(), which takes an array (albumIds).
    // Without this, the map's timeline picker would honour ?albumId= while its pins ignored it —
    // a fresh instance of the #767 bug.
    it('forwards albumId to the repository as albumIds', async () => {
      const auth = factory.auth();
      const albumId = 'bbbbbbbb-bbbb-4bbb-bbbb-bbbbbbbbbbbb';
      mocks.access.album.checkOwnerAccess.mockResolvedValue(new Set([albumId]));
      mocks.sharedSpace.getFilteredMapMarkers.mockResolvedValue([]);

      await sut.getFilteredMapMarkers(auth, { albumId } as FilteredMapMarkerDto);

      expect(mocks.sharedSpace.getFilteredMapMarkers).toHaveBeenCalledWith(
        expect.objectContaining({ albumIds: [albumId] }),
      );
    });

    it('omits albumIds when albumId is not provided', async () => {
      const auth = factory.auth();
      mocks.sharedSpace.getFilteredMapMarkers.mockResolvedValue([]);

      await sut.getFilteredMapMarkers(auth, {});

      const args = mocks.sharedSpace.getFilteredMapMarkers.mock.calls[0][0];
      expect(args.albumIds).toBeUndefined();
    });

    it('scopes an albumId query by album ACCESS, not by asset owner (issue #656 class)', async () => {
      const albumId = factory.uuid();
      const auth = factory.auth();
      mocks.access.album.checkOwnerAccess.mockResolvedValue(new Set([albumId]));
      mocks.sharedSpace.getSpaceIdsForTimeline.mockResolvedValue([]);
      mocks.sharedSpace.getFilteredMapMarkers.mockResolvedValue([]);

      await sut.getFilteredMapMarkers(auth, { albumId, withSharedSpaces: true });

      expect(mocks.sharedSpace.getFilteredMapMarkers).toHaveBeenCalledWith(
        expect.objectContaining({
          albumIds: [albumId],
          // The whole point: with userIds unset, searchAssetBuilder takes its album branch
          // (`albumIds && !userIds` -> albumConfinedToViewer). Owner-scoping an album
          // query hides the album owner's pins from a viewer of a shared album — issue #656.
          userIds: undefined,
        }),
      );
    });

    // The album map matches the album grid (issue #656 follow-up): album ACCESS (AlbumRead) is the
    // whole boundary for an album query, so it must NOT be re-gated by the caller's shared-space
    // timeline preference. Before this fix, an album query computed timelineSpaceIds and
    // searchAssetBuilder fed it into albumConfinedToViewer, so a shared album asset lost its pin
    // whenever the caller wasn't a member of that space, or had simply toggled it out of their
    // timeline — even though the grid kept showing it. Now the album branch opts out entirely via
    // albumAccessIsBoundary, so getSpaceIdsForTimeline is never even called for an album query.
    // (The behaviour this protects is pinned by the e2e test in gallery-map.e2e-spec.ts.)
    it('does not space-gate an albumId query: no timelineSpaceIds is computed or forwarded', async () => {
      const albumId = factory.uuid();
      const spaceId = newUuid();
      const auth = factory.auth();
      mocks.access.album.checkOwnerAccess.mockResolvedValue(new Set([albumId]));
      mocks.sharedSpace.getSpaceIdsForTimeline.mockResolvedValue([{ spaceId }]);
      mocks.sharedSpace.getFilteredMapMarkers.mockResolvedValue([]);

      await sut.getFilteredMapMarkers(auth, { albumId });

      expect(mocks.sharedSpace.getSpaceIdsForTimeline).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.getFilteredMapMarkers).toHaveBeenCalledWith(
        expect.objectContaining({
          albumIds: [albumId],
          userIds: undefined,
          albumAccessIsBoundary: true,
          timelineSpaceIds: undefined,
        }),
      );
    });

    it('rejects an albumId the caller cannot read', async () => {
      const albumId = factory.uuid();
      const auth = factory.auth();
      mocks.access.album.checkOwnerAccess.mockResolvedValue(new Set());
      mocks.access.album.checkSharedAlbumAccess.mockResolvedValue(new Set());

      await expect(sut.getFilteredMapMarkers(auth, { albumId })).rejects.toThrow(BadRequestException);
      expect(mocks.sharedSpace.getFilteredMapMarkers).not.toHaveBeenCalled();
    });

    // spaceId ∩ albumId is unsatisfiable by construction (see the decision note above): the space scope
    // demands membership in shared_space_asset, albumConfinedToViewer (timelineSpaceIds unset under a
    // spaceId query) demands the opposite. Fail loudly instead of returning a silently empty map.
    //
    // Both access checks are armed to SUCCEED here so that the guard under test is the only thing that
    // can throw. Left at their auto-mocked (empty-Set) defaults, checkMemberAccess would reject the
    // spaceId first and the guard would never run — the test would stay green even if the guard were
    // deleted or reordered below the access checks.
    it('rejects spaceId together with albumId', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const albumId = factory.uuid();
      mocks.access.sharedSpace.checkMemberAccess.mockResolvedValue(new Set([spaceId]));
      mocks.access.album.checkOwnerAccess.mockResolvedValue(new Set([albumId]));
      mocks.sharedSpace.getFilteredMapMarkers.mockResolvedValue([]);

      await expect(sut.getFilteredMapMarkers(auth, { spaceId, albumId })).rejects.toThrow(BadRequestException);
      expect(mocks.sharedSpace.getFilteredMapMarkers).not.toHaveBeenCalled();
    });
  });

  describe('deduplicateSpacePeople', () => {
    it('should require owner role', async () => {
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Editor }));

      await expect(sut.deduplicateSpacePeople(factory.auth(), newUuid())).rejects.toThrow(ForbiddenException);
    });

    it('should queue dedup job for owner', async () => {
      const spaceId = newUuid();
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Owner }));

      await sut.deduplicateSpacePeople(factory.auth(), spaceId);

      expect(mocks.job.queue).toHaveBeenCalledWith({
        name: JobName.SharedSpacePersonDedup,
        data: { spaceId },
      });
    });
  });

  describe('onAlbumAssetsAdd', () => {
    it('queues SharedSpaceFaceMatch per asset only for face-enabled linked spaces', async () => {
      const albumId = newUuid();
      const spaceA = newUuid();
      const spaceB = newUuid();
      const a1 = newUuid();
      const a2 = newUuid();
      mocks.sharedSpace.getSpacesLinkedToAlbum.mockResolvedValue([
        { spaceId: spaceA, faceRecognitionEnabled: true },
        { spaceId: spaceB, faceRecognitionEnabled: false },
      ] as any);

      await sut.onAlbumAssetsAdd({ albumId, assetIds: [a1, a2] });

      expect(mocks.job.queueAll).toHaveBeenCalledWith([
        { name: JobName.SharedSpaceFaceMatch, data: { spaceId: spaceA, assetId: a1 } },
        { name: JobName.SharedSpaceFaceMatch, data: { spaceId: spaceA, assetId: a2 } },
      ]);
    });

    it('does nothing when there are no face-enabled linked spaces', async () => {
      mocks.sharedSpace.getSpacesLinkedToAlbum.mockResolvedValue([
        { spaceId: newUuid(), faceRecognitionEnabled: false },
      ] as any);
      await sut.onAlbumAssetsAdd({ albumId: newUuid(), assetIds: [newUuid()] });
      expect(mocks.job.queueAll).not.toHaveBeenCalled();
    });

    it('does nothing when the album is linked to no spaces', async () => {
      mocks.sharedSpace.getSpacesLinkedToAlbum.mockResolvedValue([]);
      await sut.onAlbumAssetsAdd({ albumId: newUuid(), assetIds: [newUuid()] });
      expect(mocks.job.queueAll).not.toHaveBeenCalled();
    });

    it('does nothing for an empty asset list', async () => {
      await sut.onAlbumAssetsAdd({ albumId: newUuid(), assetIds: [] });
      expect(mocks.sharedSpace.getSpacesLinkedToAlbum).not.toHaveBeenCalled();
      expect(mocks.job.queueAll).not.toHaveBeenCalled();
    });

    it('enqueues a SharedSpaceFaceMatchAll reconcile per face-enabled space when queueAll fails', async () => {
      const albumId = newUuid();
      const spaceA = newUuid();
      const spaceB = newUuid();
      mocks.sharedSpace.getSpacesLinkedToAlbum.mockResolvedValue([
        { spaceId: spaceA, faceRecognitionEnabled: true },
        { spaceId: spaceB, faceRecognitionEnabled: false },
      ] as any);
      // First queueAll (the face-match enqueue) throws; the reconcile enqueue (2nd call) succeeds.
      mocks.job.queueAll.mockRejectedValueOnce(new Error('transient'));

      await expect(sut.onAlbumAssetsAdd({ albumId, assetIds: [newUuid()] })).resolves.toBeUndefined();

      expect(mocks.job.queueAll).toHaveBeenLastCalledWith([
        { name: JobName.SharedSpaceFaceMatchAll, data: { spaceId: spaceA } },
      ]);
    });
  });

  describe('onLibraryAssetsCreate', () => {
    it('should queue face match jobs for spaces linked to the library', async () => {
      const libraryId = newUuid();
      const spaceId = newUuid();
      const assetId = newUuid();
      mocks.sharedSpace.getSpacesLinkedToLibrary.mockResolvedValue([
        {
          spaceId,
          libraryId,
          addedById: null,
          createdAt: newDate(),
          updatedAt: newDate(),
          createId: newUuid(),
          updateId: newUuid(),
          faceRecognitionEnabled: true,
        },
      ]);

      await sut.onLibraryAssetsCreate({ libraryId, assetIds: [assetId] });

      expect(mocks.sharedSpace.getSpacesLinkedToLibrary).toHaveBeenCalledWith(libraryId);
      expect(mocks.job.queue).toHaveBeenCalledTimes(1);
      expect(mocks.job.queue).toHaveBeenCalledWith({
        name: JobName.SharedSpaceFaceMatch,
        data: { spaceId, assetId },
      });
    });

    it('should queue jobs for multiple spaces if library is linked to more than one', async () => {
      const libraryId = newUuid();
      const space1 = newUuid();
      const space2 = newUuid();
      const assetId = newUuid();
      mocks.sharedSpace.getSpacesLinkedToLibrary.mockResolvedValue([
        {
          spaceId: space1,
          libraryId,
          addedById: null,
          createdAt: newDate(),
          updatedAt: newDate(),
          createId: newUuid(),
          updateId: newUuid(),
          faceRecognitionEnabled: true,
        },
        {
          spaceId: space2,
          libraryId,
          addedById: null,
          createdAt: newDate(),
          updatedAt: newDate(),
          createId: newUuid(),
          updateId: newUuid(),
          faceRecognitionEnabled: true,
        },
      ]);

      await sut.onLibraryAssetsCreate({ libraryId, assetIds: [assetId] });

      expect(mocks.job.queue).toHaveBeenCalledWith({
        name: JobName.SharedSpaceFaceMatch,
        data: { spaceId: space1, assetId },
      });
      expect(mocks.job.queue).toHaveBeenCalledWith({
        name: JobName.SharedSpaceFaceMatch,
        data: { spaceId: space2, assetId },
      });
    });

    it('should not queue face match jobs when library is not linked to any space', async () => {
      mocks.sharedSpace.getSpacesLinkedToLibrary.mockResolvedValue([]);

      await sut.onLibraryAssetsCreate({ libraryId: newUuid(), assetIds: [newUuid()] });

      expect(mocks.job.queue).not.toHaveBeenCalled();
    });

    it('should not queue face match jobs when linked space has face recognition disabled', async () => {
      const libraryId = newUuid();
      mocks.sharedSpace.getSpacesLinkedToLibrary.mockResolvedValue([
        {
          spaceId: newUuid(),
          libraryId,
          addedById: null,
          createdAt: newDate(),
          updatedAt: newDate(),
          createId: newUuid(),
          updateId: newUuid(),
          faceRecognitionEnabled: false,
        },
      ]);

      await sut.onLibraryAssetsCreate({ libraryId, assetIds: [newUuid()] });

      expect(mocks.job.queue).not.toHaveBeenCalled();
    });

    it('should do nothing when the import has no new assets', async () => {
      await sut.onLibraryAssetsCreate({ libraryId: newUuid(), assetIds: [] });

      expect(mocks.sharedSpace.getSpacesLinkedToLibrary).not.toHaveBeenCalled();
      expect(mocks.job.queue).not.toHaveBeenCalled();
    });
  });

  describe('onAlbumAssetsRemove', () => {
    it('removes orphaned faces + persons and queues metadata backfill', async () => {
      const albumId = newUuid();
      const space = newUuid();
      const a1 = newUuid();
      const a2 = newUuid();
      mocks.sharedSpace.getSpacesLinkedToAlbum.mockResolvedValue([
        { spaceId: space, faceRecognitionEnabled: true },
      ] as any);
      mocks.sharedSpace.getAssetIdsWithoutOtherSpacePath.mockResolvedValue([a1]);
      mocks.sharedSpace.removePersonFacesByAssetIds.mockResolvedValue();
      mocks.sharedSpace.deleteOrphanedPersons.mockResolvedValue();

      await sut.onAlbumAssetsRemove({ albumId, assetIds: [a1, a2] });

      expect(mocks.sharedSpace.getAssetIdsWithoutOtherSpacePath).toHaveBeenCalledWith(space, [a1, a2]);
      expect(mocks.sharedSpace.removePersonFacesByAssetIds).toHaveBeenCalledWith(space, [a1]);
      expect(mocks.sharedSpace.deleteOrphanedPersons).toHaveBeenCalledWith(space);
      expect(mocks.job.queue).toHaveBeenCalledWith({ name: JobName.SharedSpacePersonMetadataBackfill, data: {} });
    });

    it('queues the metadata backfill exactly once across multiple spaces with orphans', async () => {
      const spaceA = newUuid();
      const spaceB = newUuid();
      const a1 = newUuid();
      mocks.sharedSpace.getSpacesLinkedToAlbum.mockResolvedValue([
        { spaceId: spaceA, faceRecognitionEnabled: true },
        { spaceId: spaceB, faceRecognitionEnabled: true },
      ] as any);
      mocks.sharedSpace.getAssetIdsWithoutOtherSpacePath.mockResolvedValue([a1]);
      mocks.sharedSpace.removePersonFacesByAssetIds.mockResolvedValue();
      mocks.sharedSpace.deleteOrphanedPersons.mockResolvedValue();

      await sut.onAlbumAssetsRemove({ albumId: newUuid(), assetIds: [a1] });

      expect(mocks.sharedSpace.deleteOrphanedPersons).toHaveBeenCalledTimes(2);
      expect(mocks.job.queue).toHaveBeenCalledTimes(1);
      expect(mocks.job.queue).toHaveBeenCalledWith({ name: JobName.SharedSpacePersonMetadataBackfill, data: {} });
    });

    it('skips cleanup and backfill when nothing is orphaned', async () => {
      const space = newUuid();
      mocks.sharedSpace.getSpacesLinkedToAlbum.mockResolvedValue([
        { spaceId: space, faceRecognitionEnabled: true },
      ] as any);
      mocks.sharedSpace.getAssetIdsWithoutOtherSpacePath.mockResolvedValue([]);

      await sut.onAlbumAssetsRemove({ albumId: newUuid(), assetIds: [newUuid()] });

      expect(mocks.sharedSpace.removePersonFacesByAssetIds).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.deleteOrphanedPersons).not.toHaveBeenCalled();
      expect(mocks.job.queue).not.toHaveBeenCalledWith({ name: JobName.SharedSpacePersonMetadataBackfill, data: {} });
    });

    it('does nothing for an empty asset list', async () => {
      await sut.onAlbumAssetsRemove({ albumId: newUuid(), assetIds: [] });
      expect(mocks.sharedSpace.getSpacesLinkedToAlbum).not.toHaveBeenCalled();
    });
  });

  describe('handleSharedSpaceIdentityReconciliationSweep', () => {
    it('queues each space reconciliation, then the cross-owner repair when some person needs it (#1317)', async () => {
      mocks.sharedSpace.getFaceRecognitionEnabledSpaceIds.mockResolvedValue(['space-1']);
      mocks.faceIdentity.hasCrossOwnerRepairWork.mockResolvedValue(true);

      await expect(sut.handleSharedSpaceIdentityReconciliationSweep()).resolves.toBe(JobStatus.Success);

      const names = mocks.job.queue.mock.calls.map(([job]) => job.name);
      expect(names.at(-1)).toBe(JobName.FaceIdentityCrossOwnerRepair);
      expect(names).toContain(JobName.SharedSpaceIdentityReconciliation);
    });

    it('does not queue the cross-owner repair when no person needs it', async () => {
      mocks.sharedSpace.getFaceRecognitionEnabledSpaceIds.mockResolvedValue(['space-1']);
      mocks.faceIdentity.hasCrossOwnerRepairWork.mockResolvedValue(false);

      await sut.handleSharedSpaceIdentityReconciliationSweep();

      expect(mocks.job.queue).not.toHaveBeenCalledWith(
        expect.objectContaining({ name: JobName.FaceIdentityCrossOwnerRepair }),
      );
    });
  });

  describe('onAssetDelete', () => {
    it('recounts affected persons and deletes orphans for each impacted space', async () => {
      const spaceA = newUuid();
      const spaceB = newUuid();
      const p1 = newUuid();
      const p2 = newUuid();
      mocks.sharedSpace.recountPersons.mockResolvedValue(void 0);
      mocks.sharedSpace.deleteOrphanedPersons.mockResolvedValue();

      await sut.onAssetDelete({
        assetId: newUuid(),
        userId: newUuid(),
        affectedSpacePersons: [
          { spaceId: spaceA, personId: p1 },
          { spaceId: spaceA, personId: p2 },
          { spaceId: spaceB, personId: p1 },
        ],
      });

      expect(mocks.sharedSpace.recountPersons).toHaveBeenCalledWith([p1, p2]);
      expect(mocks.sharedSpace.recountPersons).toHaveBeenCalledWith([p1]);
      expect(mocks.sharedSpace.deleteOrphanedPersons).toHaveBeenCalledWith(spaceA);
      expect(mocks.sharedSpace.deleteOrphanedPersons).toHaveBeenCalledWith(spaceB);
    });

    it('does nothing when affectedSpacePersons is an empty array', async () => {
      await sut.onAssetDelete({ assetId: newUuid(), userId: newUuid(), affectedSpacePersons: [] });
      expect(mocks.sharedSpace.recountPersons).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.deleteOrphanedPersons).not.toHaveBeenCalled();
    });

    it('does nothing when affectedSpacePersons is absent from the payload', async () => {
      await sut.onAssetDelete({ assetId: newUuid(), userId: newUuid() });
      expect(mocks.sharedSpace.recountPersons).not.toHaveBeenCalled();
      expect(mocks.sharedSpace.deleteOrphanedPersons).not.toHaveBeenCalled();
    });

    it('enqueues a SharedSpaceFaceMatchAll reconcile per affected space when recount fails', async () => {
      const spaceA = newUuid();
      const spaceB = newUuid();
      mocks.sharedSpace.recountPersons.mockRejectedValueOnce(new Error('transient'));

      await expect(
        sut.onAssetDelete({
          assetId: newUuid(),
          userId: newUuid(),
          affectedSpacePersons: [
            { spaceId: spaceA, personId: newUuid() },
            { spaceId: spaceB, personId: newUuid() },
          ],
        }),
      ).resolves.toBeUndefined();

      expect(mocks.job.queueAll).toHaveBeenCalledWith([
        { name: JobName.SharedSpaceFaceMatchAll, data: { spaceId: spaceA } },
        { name: JobName.SharedSpaceFaceMatchAll, data: { spaceId: spaceB } },
      ]);
    });
  });

  describe('activity logging', () => {
    it('linkAlbum logs an album_link activity for a new link', async () => {
      const auth = factory.auth({ user: { isAdmin: false } });
      const spaceId = newUuid();
      const albumId = newUuid();
      const member = makeMemberResult({ spaceId, userId: auth.user.id, role: SharedSpaceRole.Owner });

      mocks.sharedSpace.getMember.mockResolvedValue(member);
      mocks.access.album.checkOwnerAccess.mockResolvedValue(new Set([albumId]));
      mocks.access.album.checkSharedAlbumAccess.mockResolvedValue(new Set());
      mocks.sharedSpace.addAlbum.mockResolvedValue({ spaceId, albumId, addedById: auth.user.id } as any);
      const space = factory.sharedSpace({ id: spaceId, faceRecognitionEnabled: false });
      mocks.sharedSpace.getById.mockResolvedValue(space);
      mocks.sharedSpace.update.mockResolvedValue(space);
      mocks.album.getById.mockResolvedValue({ albumName: 'Trip' } as any);
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      await sut.linkAlbum(auth, spaceId, albumId);

      expect(mocks.sharedSpace.logActivity).toHaveBeenCalledWith({
        spaceId,
        userId: auth.user.id,
        type: SharedSpaceActivityType.AlbumLink,
        data: { albumId, albumName: 'Trip' },
      });
    });

    it('linkAlbum does not log album_link on an idempotent re-link', async () => {
      const auth = factory.auth({ user: { isAdmin: false } });
      const spaceId = newUuid();
      const albumId = newUuid();
      const member = makeMemberResult({ spaceId, userId: auth.user.id, role: SharedSpaceRole.Owner });

      mocks.sharedSpace.getMember.mockResolvedValue(member);
      mocks.access.album.checkOwnerAccess.mockResolvedValue(new Set([albumId]));
      mocks.access.album.checkSharedAlbumAccess.mockResolvedValue(new Set());
      mocks.sharedSpace.addAlbum.mockResolvedValue(undefined as any);

      await sut.linkAlbum(auth, spaceId, albumId);

      expect(mocks.sharedSpace.logActivity).not.toHaveBeenCalledWith(
        expect.objectContaining({ type: SharedSpaceActivityType.AlbumLink }),
      );
    });

    it('unlinkAlbum logs an album_unlink activity with the album name', async () => {
      const auth = factory.auth({ user: { isAdmin: false } });
      const spaceId = newUuid();
      const albumId = newUuid();
      const member = makeMemberResult({ spaceId, userId: auth.user.id, role: SharedSpaceRole.Editor });

      mocks.sharedSpace.getMember.mockResolvedValue(member);
      mocks.sharedSpace.hasAlbumLink.mockResolvedValue(true); // genuinely linked (M11 guard)
      mocks.album.getById.mockResolvedValue({ albumName: 'Trip' } as any);
      mocks.sharedSpace.getAlbumAssetIdsWithoutOtherSpacePath.mockResolvedValue([]);
      mocks.sharedSpace.removeAlbum.mockResolvedValue(void 0 as any);
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      await sut.unlinkAlbum(auth, spaceId, albumId);

      expect(mocks.sharedSpace.logActivity).toHaveBeenCalledWith({
        spaceId,
        userId: auth.user.id,
        type: SharedSpaceActivityType.AlbumUnlink,
        data: { albumId, albumName: 'Trip' },
      });
    });

    it('updateSpacePerson logs person_update with the person name', async () => {
      const auth = factory.auth();
      const spaceId = newUuid();
      const personId = newUuid();
      const person = factory.sharedSpacePerson({ id: personId, spaceId, identityId: 'identity-1' });
      const enrichedPerson = factory.sharedSpacePerson({ id: personId, spaceId, name: 'Alice' });

      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Editor }));
      mocks.sharedSpace.getPersonById
        .mockResolvedValueOnce(person)
        .mockResolvedValueOnce({ ...enrichedPerson, name: 'Alice' });
      mocks.sharedSpace.updatePerson.mockResolvedValue(enrichedPerson);
      mocks.sharedSpace.getAlias.mockResolvedValue(void 0);
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      await sut.updateSpacePerson(auth, spaceId, personId, { name: 'Alice' });

      expect(mocks.sharedSpace.logActivity).toHaveBeenCalledWith({
        spaceId,
        userId: auth.user.id,
        type: SharedSpaceActivityType.PersonUpdate,
        data: { personId, personName: 'Alice' },
      });
    });

    it('mergeSpacePeople logs person_merge with the target name and count', async () => {
      const identityMergePropagation = useIdentityMergePropagation(sut);
      const auth = factory.auth();
      const spaceId = newUuid();
      const targetId = newUuid();
      const sourceId = newUuid();
      const target = factory.sharedSpacePerson({ id: targetId, spaceId, name: 'Alice' });
      const source = factory.sharedSpacePerson({ id: sourceId, spaceId });

      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Editor }));
      mocks.sharedSpace.getPersonById.mockResolvedValueOnce(target).mockResolvedValueOnce(source);
      mocks.sharedSpace.logActivity.mockResolvedValue(void 0);

      await sut.mergeSpacePeople(auth, spaceId, targetId, { ids: [sourceId] });

      expect(identityMergePropagation.mergeSpacePeople).toHaveBeenCalled();
      expect(mocks.sharedSpace.logActivity).toHaveBeenCalledWith({
        spaceId,
        userId: auth.user.id,
        type: SharedSpaceActivityType.PersonMerge,
        data: { personName: 'Alice', count: 1 },
      });
    });

    it('mergeSpacePeople does NOT log on a validation error (empty ids)', async () => {
      mocks.sharedSpace.getMember.mockResolvedValue(makeMemberResult({ role: SharedSpaceRole.Editor }));

      await expect(sut.mergeSpacePeople(factory.auth(), newUuid(), newUuid(), { ids: [] })).rejects.toThrow(
        BadRequestException,
      );

      expect(mocks.sharedSpace.logActivity).not.toHaveBeenCalledWith(
        expect.objectContaining({ type: SharedSpaceActivityType.PersonMerge }),
      );
    });
  });

  describe('album folders', () => {
    beforeEach(() => {
      mocks.sharedSpace.hasSiblingAlbumFolderName.mockResolvedValue(false);
      mocks.sharedSpace.getAlbumFolderAncestors.mockResolvedValue([]);
    });

    // The mobile client has no error codes to work with: `_folderErrorKey`
    // (mobile/lib/pages/library/spaces/space_albums.page.dart) substring-matches these messages
    // against the fragments in space_album_folder_errors.dart to pick a specific toast over a
    // generic "something went wrong". Nothing in either language enforces that coupling, so it
    // is asserted here — reword a message past its fragment and this fails, instead of mobile
    // silently degrading. Keep these fragments in step with SpaceAlbumFolderErrors.
    describe('error messages the mobile client substring-matches', () => {
      it.each([
        ['name conflict', SHARED_SPACE_ALBUM_FOLDER_NAME_CONFLICT_MESSAGE, 'already exists here'],
        ['folder cap', SHARED_SPACE_ALBUM_FOLDER_CAP_MESSAGE, 'is limited to'],
        ['folder cap', SHARED_SPACE_ALBUM_FOLDER_CAP_MESSAGE, 'folders'],
        ['depth cap', sharedSpaceAlbumFolderDepthMessage(11), 'nesting is limited to'],
      ])('the %s message still contains %p', (_label, message, fragment) => {
        expect(message).toContain(fragment);
      });

      // The cap fragment ('is limited to') is a SUBSTRING of the depth fragment's message, so
      // mobile tests depth first. If the depth message ever stopped containing 'folders', the
      // ordering would stop mattering — pin the property that makes the ordering necessary, so
      // a future reword cannot silently make the two messages ambiguous in the other direction.
      it('the depth message is not also matched by the folder-cap fragments', () => {
        const depthMessage = sharedSpaceAlbumFolderDepthMessage(11);

        expect(depthMessage.includes('is limited to') && depthMessage.includes('folders')).toBe(false);
      });
    });

    describe('getAlbumFolders', () => {
      it('returns the space folders for a member', async () => {
        const { auth, space } = setupAlbumFolderEditor(mocks, SharedSpaceRole.Viewer);
        const row = albumFolderRow({ spaceId: space.id });
        mocks.sharedSpace.getAlbumFoldersBySpace.mockResolvedValue([row]);

        const result = await sut.getAlbumFolders(auth, space.id);

        expect(result).toEqual([
          expect.objectContaining({ id: row.id, spaceId: space.id, parentId: null, name: 'Trips' }),
        ]);
      });

      // R-06: a folder name is itself information ("Divorce", "Medical"), so a non-member must be
      // refused outright rather than handed an empty list that confirms the space exists.
      it('R-06: throws for a non-member instead of returning an empty list', async () => {
        const auth = factory.auth({ user: { isAdmin: false } });
        const space = factory.sharedSpace({ faceRecognitionEnabled: false });
        mocks.sharedSpace.getMember.mockResolvedValue(void 0 as any);

        await expect(sut.getAlbumFolders(auth, space.id)).rejects.toBeInstanceOf(ForbiddenException);
        expect(mocks.sharedSpace.getAlbumFoldersBySpace).not.toHaveBeenCalled();
      });
    });

    describe('createAlbumFolder', () => {
      // F-01
      it('F-01: creates a root folder', async () => {
        const { auth, space } = setupAlbumFolderEditor(mocks);
        const created = albumFolderRow({ spaceId: space.id });
        mocks.sharedSpace.createAlbumFolder.mockResolvedValue({ outcome: 'ok', folder: created });

        const result = await sut.createAlbumFolder(auth, space.id, { name: 'Trips' } as any);

        expect(mocks.sharedSpace.createAlbumFolder).toHaveBeenCalledWith(
          {
            spaceId: space.id,
            parentId: null,
            name: 'Trips',
            createdById: auth.user.id,
          },
          SHARED_SPACE_ALBUM_FOLDER_MAX_PER_SPACE,
        );
        expect(result).toEqual(expect.objectContaining({ id: created.id, parentId: null }));
      });

      // F-02
      it('F-02: creates a nested folder under an existing parent', async () => {
        const { auth, space } = setupAlbumFolderEditor(mocks);
        const parent = albumFolderRow({ spaceId: space.id });
        mocks.sharedSpace.getAlbumFolderById.mockResolvedValue(parent);
        mocks.sharedSpace.getAlbumFolderAncestors.mockResolvedValue([{ id: parent.id, parentId: null, name: 'Trips' }]);
        mocks.sharedSpace.createAlbumFolder.mockResolvedValue({
          outcome: 'ok',
          folder: albumFolderRow({ spaceId: space.id, parentId: parent.id, name: '2026' }),
        });

        await sut.createAlbumFolder(auth, space.id, { name: '2026', parentId: parent.id } as any);

        expect(mocks.sharedSpace.createAlbumFolder).toHaveBeenCalledWith(
          expect.objectContaining({ parentId: parent.id, name: '2026' }),
          SHARED_SPACE_ALBUM_FOLDER_MAX_PER_SPACE,
        );
      });

      // F-03 — 400, not 409. shared-space.service.ts never throws ConflictException; that is
      // reserved codebase-wide for merge-policy's structured cross-owner conflict.
      it('F-03: rejects a case-insensitive sibling collision', async () => {
        const { auth, space } = setupAlbumFolderEditor(mocks);
        mocks.sharedSpace.hasSiblingAlbumFolderName.mockResolvedValue(true);

        await expect(sut.createAlbumFolder(auth, space.id, { name: 'trips' } as any)).rejects.toBeInstanceOf(
          BadRequestException,
        );
        expect(mocks.sharedSpace.createAlbumFolder).not.toHaveBeenCalled();
      });

      // F-04: the collision check is scoped to the destination parent, so the same name may
      // legitimately exist elsewhere in the tree.
      it('F-04: scopes the collision check to the target parent', async () => {
        const { auth, space } = setupAlbumFolderEditor(mocks);
        mocks.sharedSpace.createAlbumFolder.mockResolvedValue({
          outcome: 'ok',
          folder: albumFolderRow({ spaceId: space.id, name: '2026' }),
        });

        await sut.createAlbumFolder(auth, space.id, { name: '2026' } as any);

        expect(mocks.sharedSpace.hasSiblingAlbumFolderName).toHaveBeenCalledWith(space.id, null, '2026', null);
      });

      // F-05
      it('F-05: trims the stored name', async () => {
        const { auth, space } = setupAlbumFolderEditor(mocks);
        mocks.sharedSpace.createAlbumFolder.mockResolvedValue({
          outcome: 'ok',
          folder: albumFolderRow({ spaceId: space.id }),
        });

        await sut.createAlbumFolder(auth, space.id, { name: '  Trips  ' } as any);

        expect(mocks.sharedSpace.createAlbumFolder).toHaveBeenCalledWith(
          expect.objectContaining({ name: 'Trips' }),
          SHARED_SPACE_ALBUM_FOLDER_MAX_PER_SPACE,
        );
      });

      // F-06 / F-07 — the service re-validates rather than trusting zod, so these hold for any
      // caller and are provable at this layer.
      it.each([
        ['F-06', ' '.repeat(3)],
        ['F-06', ''],
        ['F-07', 'x'.repeat(129)],
      ])('%s: rejects an invalid name', async (_id, name) => {
        const { auth, space } = setupAlbumFolderEditor(mocks);

        await expect(sut.createAlbumFolder(auth, space.id, { name } as any)).rejects.toBeInstanceOf(
          BadRequestException,
        );
        expect(mocks.sharedSpace.createAlbumFolder).not.toHaveBeenCalled();
      });

      it('F-07: accepts a name of exactly the maximum length', async () => {
        const { auth, space } = setupAlbumFolderEditor(mocks);
        mocks.sharedSpace.createAlbumFolder.mockResolvedValue({
          outcome: 'ok',
          folder: albumFolderRow({ spaceId: space.id }),
        });

        await sut.createAlbumFolder(auth, space.id, { name: 'x'.repeat(128) } as any);

        expect(mocks.sharedSpace.createAlbumFolder).toHaveBeenCalled();
      });

      // F-08 / F-10 — getAlbumFolderById is space-scoped, so a parent from another space and a
      // parent that does not exist are DELIBERATELY indistinguishable: neither response confirms
      // the other space's contents. One behaviour, one test.
      it('F-08/F-10: rejects a parent that is missing or belongs to another space', async () => {
        const { auth, space } = setupAlbumFolderEditor(mocks);
        mocks.sharedSpace.getAlbumFolderById.mockResolvedValue(void 0 as any);

        await expect(
          sut.createAlbumFolder(auth, space.id, { name: '2026', parentId: newUuid() } as any),
        ).rejects.toBeInstanceOf(BadRequestException);
        expect(mocks.sharedSpace.createAlbumFolder).not.toHaveBeenCalled();
      });

      // F-09: root is depth 1, so a parent with a 10-element ancestor chain is at depth 10 and
      // cannot take a child.
      it('F-09: rejects a create that would exceed the depth cap', async () => {
        const { auth, space } = setupAlbumFolderEditor(mocks);
        const parent = albumFolderRow({ spaceId: space.id });
        mocks.sharedSpace.getAlbumFolderById.mockResolvedValue(parent);
        mocks.sharedSpace.getAlbumFolderAncestors.mockResolvedValue(
          Array.from({ length: 10 }, () => ({ id: newUuid(), parentId: null, name: 'x' })),
        );

        await expect(
          sut.createAlbumFolder(auth, space.id, { name: 'too deep', parentId: parent.id } as any),
        ).rejects.toThrow(/11/);
        expect(mocks.sharedSpace.createAlbumFolder).not.toHaveBeenCalled();
      });

      // F-11: the cap is inclusive — depth 10 itself is allowed.
      it('F-11: allows a create that lands exactly at the depth cap', async () => {
        const { auth, space } = setupAlbumFolderEditor(mocks);
        const parent = albumFolderRow({ spaceId: space.id });
        mocks.sharedSpace.getAlbumFolderById.mockResolvedValue(parent);
        mocks.sharedSpace.getAlbumFolderAncestors.mockResolvedValue(
          Array.from({ length: 9 }, () => ({ id: newUuid(), parentId: null, name: 'x' })),
        );
        mocks.sharedSpace.createAlbumFolder.mockResolvedValue({
          outcome: 'ok',
          folder: albumFolderRow({ spaceId: space.id, parentId: parent.id }),
        });

        await sut.createAlbumFolder(auth, space.id, { name: 'depth ten', parentId: parent.id } as any);

        expect(mocks.sharedSpace.createAlbumFolder).toHaveBeenCalled();
      });

      // F-12: the cap is what makes the web client's whole-space folder fetch safe. It is
      // enforced inside the repository's locked transaction (the service counting first and
      // inserting after was a TOCTOU), so at this layer the contract is: pass the cap down, and
      // turn a 'cap' outcome into the 400.
      it('F-12: passes the per-space cap down to the repository', async () => {
        const { auth, space } = setupAlbumFolderEditor(mocks);
        mocks.sharedSpace.createAlbumFolder.mockResolvedValue({
          outcome: 'ok',
          folder: albumFolderRow({ spaceId: space.id }),
        });

        await sut.createAlbumFolder(auth, space.id, { name: 'Trips' } as any);

        expect(mocks.sharedSpace.createAlbumFolder).toHaveBeenCalledWith(
          expect.anything(),
          SHARED_SPACE_ALBUM_FOLDER_MAX_PER_SPACE,
        );
      });

      it('F-12: rejects a create the repository refused for the cap', async () => {
        const { auth, space } = setupAlbumFolderEditor(mocks);
        mocks.sharedSpace.createAlbumFolder.mockResolvedValue({ outcome: 'cap' });

        await expect(sut.createAlbumFolder(auth, space.id, { name: 'one too many' } as any)).rejects.toThrow(
          new BadRequestException(SHARED_SPACE_ALBUM_FOLDER_CAP_MESSAGE),
        );
      });

      // R-03 / R-09: the role gate runs FIRST, so an unauthorised actor learns nothing about
      // whether their payload was otherwise valid.
      it('R-09: refuses a viewer before validating the payload', async () => {
        const { auth, space } = setupAlbumFolderEditor(mocks, SharedSpaceRole.Viewer);

        await expect(
          sut.createAlbumFolder(auth, space.id, { name: '', parentId: newUuid() } as any),
        ).rejects.toBeInstanceOf(ForbiddenException);
        expect(mocks.sharedSpace.getAlbumFolderById).not.toHaveBeenCalled();
        expect(mocks.sharedSpace.createAlbumFolder).not.toHaveBeenCalled();
      });

      // Task 3 review, Part A (path 1/3): the name pre-check (F-03) is optimistic — a concurrent
      // create can still race past it and hit the partial unique index, which Postgres reports as
      // error 23505. That must map to the same 400 the pre-check throws, not escape as a raw 500.
      it('maps a raced unique-violation (23505) on the insert to a 400 with the pre-check message', async () => {
        const { auth, space } = setupAlbumFolderEditor(mocks);
        mocks.sharedSpace.createAlbumFolder.mockRejectedValue(
          Object.assign(
            new Error('duplicate key value violates unique constraint "shared_space_album_folder_root_name_key"'),
            { code: '23505' },
          ),
        );

        const promise = sut.createAlbumFolder(auth, space.id, { name: 'Trips' } as any);

        await expect(promise).rejects.toBeInstanceOf(BadRequestException);
        await expect(promise).rejects.toThrow(SHARED_SPACE_ALBUM_FOLDER_NAME_CONFLICT_MESSAGE);
      });

      // Task 3 review, Part A: only code 23505 is mapped — any other repository error (a
      // different constraint, a connection failure, …) must propagate unchanged, same error
      // object, not rewrapped.
      it('propagates a non-23505 repository error unchanged', async () => {
        const { auth, space } = setupAlbumFolderEditor(mocks);
        const error = Object.assign(new Error('violates foreign key constraint'), { code: '23503' });
        mocks.sharedSpace.createAlbumFolder.mockRejectedValue(error);

        await expect(sut.createAlbumFolder(auth, space.id, { name: 'Trips' } as any)).rejects.toBe(error);
      });
    });

    describe('updateAlbumFolder (rename)', () => {
      // N-01
      it('N-01: renames a folder', async () => {
        const { auth, space } = setupAlbumFolderEditor(mocks);
        const folder = albumFolderRow({ spaceId: space.id });
        mocks.sharedSpace.getAlbumFolderById.mockResolvedValue(folder);
        mocks.sharedSpace.updateAlbumFolder.mockResolvedValue(true);

        await sut.updateAlbumFolder(auth, space.id, folder.id, { name: 'Travel' } as any);

        expect(mocks.sharedSpace.updateAlbumFolder).toHaveBeenCalledWith(space.id, folder.id, { name: 'Travel' });
      });

      // N-02
      it('N-02: rejects renaming onto a sibling name', async () => {
        const { auth, space } = setupAlbumFolderEditor(mocks);
        const folder = albumFolderRow({ spaceId: space.id, name: 'Family' });
        mocks.sharedSpace.getAlbumFolderById.mockResolvedValue(folder);
        mocks.sharedSpace.hasSiblingAlbumFolderName.mockResolvedValue(true);

        const promise = sut.updateAlbumFolder(auth, space.id, folder.id, { name: 'trips' } as any);

        // Asserts the shared const, not just the exception type: the pre-check
        // (assertNoAlbumFolderNameConflict) and the raced-23505 mapper
        // (withAlbumFolderNameConflictMapped) both throw SHARED_SPACE_ALBUM_FOLDER_NAME_CONFLICT_MESSAGE,
        // and mobile substring-matches that exact text to choose its specific toast — a reword of one
        // throw site alone must fail this test, not just leave it green on the exception class.
        await expect(promise).rejects.toBeInstanceOf(BadRequestException);
        await expect(promise).rejects.toThrow(SHARED_SPACE_ALBUM_FOLDER_NAME_CONFLICT_MESSAGE);
        expect(mocks.sharedSpace.updateAlbumFolder).not.toHaveBeenCalled();
      });

      // N-03: the collision pre-check must exclude the row being renamed, or renaming a folder
      // to its own name would find itself and 400.
      it('N-03: renaming to the same name is a no-op, not a collision', async () => {
        const { auth, space } = setupAlbumFolderEditor(mocks);
        const folder = albumFolderRow({ spaceId: space.id, name: 'Trips' });
        mocks.sharedSpace.getAlbumFolderById.mockResolvedValue(folder);
        mocks.sharedSpace.updateAlbumFolder.mockResolvedValue(true);

        await sut.updateAlbumFolder(auth, space.id, folder.id, { name: 'Trips' } as any);

        expect(mocks.sharedSpace.hasSiblingAlbumFolderName).toHaveBeenCalledWith(
          space.id,
          folder.parentId,
          'Trips',
          folder.id,
        );
        expect(mocks.sharedSpace.updateAlbumFolder).toHaveBeenCalled();
      });

      // N-04
      it('N-04: trims the new name', async () => {
        const { auth, space } = setupAlbumFolderEditor(mocks);
        const folder = albumFolderRow({ spaceId: space.id });
        mocks.sharedSpace.getAlbumFolderById.mockResolvedValue(folder);
        mocks.sharedSpace.updateAlbumFolder.mockResolvedValue(true);

        await sut.updateAlbumFolder(auth, space.id, folder.id, { name: '  Travel  ' } as any);

        expect(mocks.sharedSpace.updateAlbumFolder).toHaveBeenCalledWith(space.id, folder.id, { name: 'Travel' });
      });

      it('rejects renaming a folder that does not exist in this space', async () => {
        const { auth, space } = setupAlbumFolderEditor(mocks);
        mocks.sharedSpace.getAlbumFolderById.mockResolvedValue(void 0 as any);

        await expect(
          sut.updateAlbumFolder(auth, space.id, newUuid(), { name: 'Travel' } as any),
        ).rejects.toBeInstanceOf(BadRequestException);
      });

      it('rejects an empty update payload', async () => {
        const { auth, space } = setupAlbumFolderEditor(mocks);
        const folder = albumFolderRow({ spaceId: space.id });
        mocks.sharedSpace.getAlbumFolderById.mockResolvedValue(folder);

        await expect(sut.updateAlbumFolder(auth, space.id, folder.id, {} as any)).rejects.toBeInstanceOf(
          BadRequestException,
        );
      });

      // Task 3 review, Part A (path 2/3): the rename pre-check (N-02) is optimistic — a
      // concurrent rename to the same target name can still race past it, and the UPDATE itself
      // raises Postgres 23505. Map it to the same 400 the pre-check throws.
      it('maps a raced unique-violation (23505) on the rename UPDATE to a 400', async () => {
        const { auth, space } = setupAlbumFolderEditor(mocks);
        const folder = albumFolderRow({ spaceId: space.id });
        mocks.sharedSpace.getAlbumFolderById.mockResolvedValue(folder);
        mocks.sharedSpace.updateAlbumFolder.mockRejectedValue(
          Object.assign(new Error('duplicate key value violates unique constraint'), { code: '23505' }),
        );

        const promise = sut.updateAlbumFolder(auth, space.id, folder.id, { name: 'Travel' } as any);

        await expect(promise).rejects.toBeInstanceOf(BadRequestException);
        await expect(promise).rejects.toThrow(SHARED_SPACE_ALBUM_FOLDER_NAME_CONFLICT_MESSAGE);
      });

      // The rename is check-then-write like every other folder path: another editor can delete the
      // folder between getAlbumFolderById and the UPDATE. A rename touches no foreign key, so the
      // 23503 arm never fires — the UPDATE simply matches zero rows. Without this the caller gets
      // 204 for a rename that did not happen. setAlbumFolder and the move branch both already 400.
      it('rejects a rename whose folder vanished before the UPDATE', async () => {
        const { auth, space } = setupAlbumFolderEditor(mocks);
        const folder = albumFolderRow({ spaceId: space.id });
        mocks.sharedSpace.getAlbumFolderById.mockResolvedValue(folder);
        mocks.sharedSpace.updateAlbumFolder.mockResolvedValue(false);

        await expect(sut.updateAlbumFolder(auth, space.id, folder.id, { name: 'Travel' } as any)).rejects.toThrow(
          BadRequestException,
        );
      });
    });

    describe('updateAlbumFolder (move)', () => {
      // M-01: move-only — no rename, so the 4th (name) arg to moveAlbumFolderChecked is undefined.
      it('M-01: moves a folder under another folder', async () => {
        const { auth, space, folder, target } = setupAlbumFolderMove(mocks);

        await sut.updateAlbumFolder(auth, space.id, folder.id, { parentId: target.id } as any);

        expect(mocks.sharedSpace.moveAlbumFolderChecked).toHaveBeenCalledWith(
          space.id,
          folder.id,
          target.id,
          undefined,
        );
      });

      // M-02
      it('M-02: moves a folder back to the space root', async () => {
        const { auth, space, folder } = setupAlbumFolderMove(mocks, { parentId: newUuid() });

        await sut.updateAlbumFolder(auth, space.id, folder.id, { parentId: null } as any);

        expect(mocks.sharedSpace.moveAlbumFolderChecked).toHaveBeenCalledWith(space.id, folder.id, null, undefined);
      });

      // M-03: caught before any query — a folder is trivially its own descendant.
      it('M-03: rejects moving a folder into itself', async () => {
        const { auth, space, folder } = setupAlbumFolderMove(mocks);

        await expect(
          sut.updateAlbumFolder(auth, space.id, folder.id, { parentId: folder.id } as any),
        ).rejects.toBeInstanceOf(BadRequestException);
        expect(mocks.sharedSpace.moveAlbumFolderChecked).not.toHaveBeenCalled();
      });

      // M-04: the target's ancestor chain contains the moved folder ONE level up — the target is
      // folder's direct child.
      it('M-04: rejects moving a folder into a direct child', async () => {
        const { auth, space, folder, target } = setupAlbumFolderMove(mocks);
        mocks.sharedSpace.getAlbumFolderAncestors.mockResolvedValue([
          { id: target.id, parentId: folder.id, name: 'Archive' },
          { id: folder.id, parentId: null, name: 'Trips' },
        ]);

        await expect(
          sut.updateAlbumFolder(auth, space.id, folder.id, { parentId: target.id } as any),
        ).rejects.toBeInstanceOf(BadRequestException);
        expect(mocks.sharedSpace.moveAlbumFolderChecked).not.toHaveBeenCalled();
      });

      // M-05: same guard, but several levels down — folder is a distant ancestor of the target,
      // not its immediate parent, so the check has to walk the WHOLE chain, not just the first
      // link. A 2-element chain (as M-04 uses) can't distinguish "walks the chain" from "checks
      // only the immediate parent"; this one is 4 elements deep with folder at the far end.
      it('M-05: rejects moving a folder into a deep descendant', async () => {
        const { auth, space, folder, target } = setupAlbumFolderMove(mocks);
        const mid1 = newUuid();
        const mid2 = newUuid();
        mocks.sharedSpace.getAlbumFolderAncestors.mockResolvedValue([
          { id: target.id, parentId: mid2, name: 'Archive' },
          { id: mid2, parentId: mid1, name: 'Mid2' },
          { id: mid1, parentId: folder.id, name: 'Mid1' },
          { id: folder.id, parentId: null, name: 'Trips' },
        ]);

        await expect(
          sut.updateAlbumFolder(auth, space.id, folder.id, { parentId: target.id } as any),
        ).rejects.toBeInstanceOf(BadRequestException);
        expect(mocks.sharedSpace.moveAlbumFolderChecked).not.toHaveBeenCalled();
      });

      // M-06: depth(target) + 1 + height(subtree) = 7 + 1 + 3 = 11 > 10. Pinned to land EXACTLY
      // one over the cap (11), not merely "over" (the previous fixture computed 12): a mutation
      // that widens the guard from `> MAX_DEPTH` to `> MAX_DEPTH + 1` (i.e. effectively `> 11`)
      // would still reject 12, leaving that mutation undetected. 11 is the only value that
      // distinguishes the two.
      it('M-06: rejects a move whose combined depth exceeds the cap', async () => {
        const { auth, space, folder, target } = setupAlbumFolderMove(mocks);
        mocks.sharedSpace.getAlbumFolderAncestors.mockResolvedValue(
          Array.from({ length: 7 }, () => ({ id: newUuid(), parentId: null, name: 'x' })),
        );
        mocks.sharedSpace.getAlbumFolderSubtree.mockResolvedValue([
          { id: folder.id, depth: 0 },
          { id: newUuid(), depth: 1 },
          { id: newUuid(), depth: 2 },
          { id: newUuid(), depth: 3 },
        ]);

        await expect(sut.updateAlbumFolder(auth, space.id, folder.id, { parentId: target.id } as any)).rejects.toThrow(
          /11/,
        );
        expect(mocks.sharedSpace.moveAlbumFolderChecked).not.toHaveBeenCalled();
      });

      it('M-06: allows a move that lands exactly at the depth cap', async () => {
        const { auth, space, folder, target } = setupAlbumFolderMove(mocks);
        mocks.sharedSpace.getAlbumFolderAncestors.mockResolvedValue(
          Array.from({ length: 7 }, () => ({ id: newUuid(), parentId: null, name: 'x' })),
        );
        mocks.sharedSpace.getAlbumFolderSubtree.mockResolvedValue([
          { id: folder.id, depth: 0 },
          { id: newUuid(), depth: 1 },
          { id: newUuid(), depth: 2 },
        ]);

        await sut.updateAlbumFolder(auth, space.id, folder.id, { parentId: target.id } as any);

        expect(mocks.sharedSpace.moveAlbumFolderChecked).toHaveBeenCalled();
      });

      // M-07: the collision check runs against the DESTINATION parent, not the current one.
      it('M-07: rejects a move that collides with a name at the destination', async () => {
        const { auth, space, folder, target } = setupAlbumFolderMove(mocks);
        mocks.sharedSpace.hasSiblingAlbumFolderName.mockResolvedValue(true);

        await expect(
          sut.updateAlbumFolder(auth, space.id, folder.id, { parentId: target.id } as any),
        ).rejects.toBeInstanceOf(BadRequestException);
        expect(mocks.sharedSpace.hasSiblingAlbumFolderName).toHaveBeenCalledWith(
          space.id,
          target.id,
          folder.name,
          folder.id,
        );
      });

      // M-08: getAlbumFolderById is space-scoped, so a target in another space reads as absent.
      it('M-08: rejects a move to a folder in another space', async () => {
        const { auth, space, folder } = setupAlbumFolderMove(mocks);
        mocks.sharedSpace.getAlbumFolderById.mockImplementation((_s: string, id: string) =>
          Promise.resolve(id === folder.id ? folder : undefined),
        );

        await expect(
          sut.updateAlbumFolder(auth, space.id, folder.id, { parentId: newUuid() } as any),
        ).rejects.toBeInstanceOf(BadRequestException);
        expect(mocks.sharedSpace.moveAlbumFolderChecked).not.toHaveBeenCalled();
      });

      // M-09: moving into the parent it already has must be a no-op, which only works because
      // the name pre-check excludes the row itself.
      it('M-09: moving into the current parent is idempotent', async () => {
        const { auth, space, target } = setupAlbumFolderMove(mocks);
        const folder = albumFolderRow({ spaceId: space.id, name: 'Trips', parentId: target.id });
        mocks.sharedSpace.getAlbumFolderById.mockImplementation((_s: string, id: string) =>
          Promise.resolve(id === folder.id ? folder : id === target.id ? target : undefined),
        );
        mocks.sharedSpace.getAlbumFolderSubtree.mockResolvedValue([{ id: folder.id, depth: 0 }]);

        await sut.updateAlbumFolder(auth, space.id, folder.id, { parentId: target.id } as any);

        expect(mocks.sharedSpace.hasSiblingAlbumFolderName).toHaveBeenCalledWith(
          space.id,
          target.id,
          folder.name,
          folder.id,
        );
        expect(mocks.sharedSpace.moveAlbumFolderChecked).toHaveBeenCalled();
      });

      // C-01, service half: the repository re-checks under lock and can still report a cycle
      // that the optimistic pre-check missed. That verdict must surface as a 400.
      it('C-01: surfaces a cycle detected inside the repository transaction', async () => {
        const { auth, space, folder, target } = setupAlbumFolderMove(mocks);
        mocks.sharedSpace.moveAlbumFolderChecked.mockResolvedValue('cycle');

        await expect(
          sut.updateAlbumFolder(auth, space.id, folder.id, { parentId: target.id } as any),
        ).rejects.toBeInstanceOf(BadRequestException);
      });

      // B-1: the rename must travel through the SAME repository call as the reparent — not a
      // separate updateAlbumFolder statement afterwards — or the row is briefly persisted at the
      // destination under its OLD name, which can collide there even when the new name is fine.
      it('renames and moves in a single call', async () => {
        const { auth, space, folder, target } = setupAlbumFolderMove(mocks);

        await sut.updateAlbumFolder(auth, space.id, folder.id, { name: 'Travel', parentId: target.id } as any);

        expect(mocks.sharedSpace.moveAlbumFolderChecked).toHaveBeenCalledWith(space.id, folder.id, target.id, 'Travel');
        expect(mocks.sharedSpace.updateAlbumFolder).not.toHaveBeenCalled();
      });

      // The depth cap is re-checked under the advisory lock, because the pre-check above runs
      // outside it: two moves that each pass their own pre-check against a still-shallow tree can
      // serialise on the lock and compose past the cap. When the locked re-check refuses, the
      // service must report the depth the REPOSITORY computed — the pre-check's number is stale by
      // definition in that race.
      it('maps a locked-in depth refusal to a 400 quoting the repository’s depth', async () => {
        const { auth, space, folder, target } = setupAlbumFolderMove(mocks);
        mocks.sharedSpace.moveAlbumFolderChecked.mockResolvedValue({ depth: 12 });

        const promise = sut.updateAlbumFolder(auth, space.id, folder.id, { parentId: target.id } as any);

        await expect(promise).rejects.toBeInstanceOf(BadRequestException);
        await expect(promise).rejects.toThrow(/this would be 12/);
      });

      // Task 3 review, Part A (path 3/3): same race, but through the move path's final UPDATE
      // inside moveAlbumFolderChecked's own transaction — the rejection propagates out of
      // db.transaction().execute and must still map to the same 400, not escape as a raw 500.
      it('maps a raced unique-violation (23505) on the move to a 400', async () => {
        const { auth, space, folder, target } = setupAlbumFolderMove(mocks);
        mocks.sharedSpace.moveAlbumFolderChecked.mockRejectedValue(
          Object.assign(new Error('duplicate key value violates unique constraint'), { code: '23505' }),
        );

        const promise = sut.updateAlbumFolder(auth, space.id, folder.id, { parentId: target.id } as any);

        await expect(promise).rejects.toBeInstanceOf(BadRequestException);
        await expect(promise).rejects.toThrow(SHARED_SPACE_ALBUM_FOLDER_NAME_CONFLICT_MESSAGE);
      });

      // The destination can be deleted between this service's own target lookup and the reparent
      // UPDATE inside moveAlbumFolderChecked's transaction. Its own message names the
      // destination, so a raced delete reads the same as a destination that was already gone.
      it('maps a raced foreign-key violation (23503) on the move to a 400', async () => {
        const { auth, space, folder, target } = setupAlbumFolderMove(mocks);
        mocks.sharedSpace.moveAlbumFolderChecked.mockRejectedValue(
          Object.assign(new Error('violates foreign key constraint'), {
            code: '23503',
            constraint: 'shared_space_album_folder_parentId_fkey',
          }),
        );

        await expect(sut.updateAlbumFolder(auth, space.id, folder.id, { parentId: target.id } as any)).rejects.toThrow(
          new BadRequestException('Destination folder not found'),
        );
      });
    });

    describe('deleteAlbumFolder', () => {
      // D-01–D-05 are PROMOTION SEMANTICS, owned by Task 2's P-05 medium tests, which prove
      // them against a real database — including the load-bearing D-03 case that grandchildren
      // keep their parents. At this layer the delete is a single delegation, so the only thing
      // worth asserting is that it delegates with the right arguments. Five identical it.each
      // cases would assert nothing five times over.
      it('delegates to the promoting repository call (D-01–D-05 semantics live in P-05)', async () => {
        const { auth, space } = setupAlbumFolderEditor(mocks);
        const folder = albumFolderRow({ spaceId: space.id });
        mocks.sharedSpace.deleteAlbumFolderPromotingChildren.mockResolvedValue({ outcome: 'ok' });

        await sut.deleteAlbumFolder(auth, space.id, folder.id);

        expect(mocks.sharedSpace.deleteAlbumFolderPromotingChildren).toHaveBeenCalledWith(space.id, folder.id);
      });

      // D-06
      it('D-06: rejects deleting a folder that is already gone', async () => {
        const { auth, space } = setupAlbumFolderEditor(mocks);
        mocks.sharedSpace.deleteAlbumFolderPromotingChildren.mockResolvedValue({ outcome: 'notfound' });

        await expect(sut.deleteAlbumFolder(auth, space.id, newUuid())).rejects.toBeInstanceOf(BadRequestException);
      });

      // CRITICAL fix: a promote whose destination already has a same-named folder must 400, not
      // 500. The repository detects this and reports 'conflict' rather than throwing.
      it('maps a promote name collision to a 400 naming the colliding folder', async () => {
        const { auth, space } = setupAlbumFolderEditor(mocks);
        mocks.sharedSpace.deleteAlbumFolderPromotingChildren.mockResolvedValue({
          outcome: 'conflict',
          name: '2026',
          reason: 'sibling',
        });

        await expect(sut.deleteAlbumFolder(auth, space.id, newUuid())).rejects.toBeInstanceOf(BadRequestException);
        await expect(sut.deleteAlbumFolder(auth, space.id, newUuid())).rejects.toThrow(/2026/);
      });

      // The other way a promote collides: the child is named like the folder being DELETED, which
      // is still alive when the promote UPDATE runs (it is dropped a few statements later). Spec
      // F-04 permits that name pair, so this is reachable. Reporting it as a collision "at the
      // destination" sends the user to look at a parent where nothing is wrong — the fix is to
      // rename the child, and the message has to say so.
      it('maps a collision with the deleted folder itself to a 400 that names the real cause', async () => {
        const { auth, space } = setupAlbumFolderEditor(mocks);
        mocks.sharedSpace.deleteAlbumFolderPromotingChildren.mockResolvedValue({
          outcome: 'conflict',
          name: 'Trips',
          reason: 'parent',
        });

        const promise = sut.deleteAlbumFolder(auth, space.id, newUuid());

        await expect(promise).rejects.toBeInstanceOf(BadRequestException);
        await expect(promise).rejects.toThrow(/same name as the folder you are deleting/);
        await expect(promise).rejects.not.toThrow(/at the destination/);
      });

      // The raced 23505 backstop has no name to report. It must still not claim the collision is
      // "at the destination" — it has no idea where it was.
      it('does not blame the destination when the raced backstop reports no name', async () => {
        const { auth, space } = setupAlbumFolderEditor(mocks);
        mocks.sharedSpace.deleteAlbumFolderPromotingChildren.mockResolvedValue({
          outcome: 'conflict',
          name: '',
          reason: 'unknown',
        });

        await expect(sut.deleteAlbumFolder(auth, space.id, newUuid())).rejects.not.toThrow(/at the destination/);
      });

      it('R-03: refuses a viewer', async () => {
        const { auth, space } = setupAlbumFolderEditor(mocks, SharedSpaceRole.Viewer);

        await expect(sut.deleteAlbumFolder(auth, space.id, newUuid())).rejects.toBeInstanceOf(ForbiddenException);
        expect(mocks.sharedSpace.deleteAlbumFolderPromotingChildren).not.toHaveBeenCalled();
      });
    });

    describe('setAlbumFolder', () => {
      // A-01
      it('A-01: moves an album into a folder', async () => {
        const { auth, space } = setupAlbumFolderEditor(mocks);
        const folder = albumFolderRow({ spaceId: space.id });
        const albumId = newUuid();
        mocks.sharedSpace.getAlbumFolderById.mockResolvedValue(folder);
        mocks.sharedSpace.setAlbumLinkFolder.mockResolvedValue(true);

        await sut.setAlbumFolder(auth, space.id, albumId, { folderId: folder.id } as any);

        expect(mocks.sharedSpace.setAlbumLinkFolder).toHaveBeenCalledWith(space.id, albumId, folder.id);
      });

      // A-02 — moving to the root needs no folder lookup at all.
      it('A-02: moves an album to the space root', async () => {
        const { auth, space } = setupAlbumFolderEditor(mocks);
        const albumId = newUuid();
        mocks.sharedSpace.setAlbumLinkFolder.mockResolvedValue(true);

        await sut.setAlbumFolder(auth, space.id, albumId, { folderId: null } as any);

        expect(mocks.sharedSpace.setAlbumLinkFolder).toHaveBeenCalledWith(space.id, albumId, null);
        expect(mocks.sharedSpace.getAlbumFolderById).not.toHaveBeenCalled();
      });

      // A-03 / A-04 / C-02: the write is an unconditional UPDATE, so repeating it or racing it is
      // last-write-wins with no conflict detection — deliberate for placement metadata. These were
      // previously pinned by mocked unit tests that could not fail (Task 3 review): A-03 asserted
      // only that setAlbumLinkFolder was CALLED twice, true of any non-throwing implementation, and
      // A-04 was byte-identical to A-01's arrange/act/assert above. The real idempotency and
      // per-space-scoping properties now live as medium tests against a real database in
      // shared-space-album-folder.repository.spec.ts (A-03, A-04).

      // A-05: the cross-space invariant that PG14 cannot express as a composite FK. This test
      // and the medium test P-07 are the only things enforcing it.
      it('A-05: rejects a folder belonging to another space', async () => {
        const { auth, space } = setupAlbumFolderEditor(mocks);
        mocks.sharedSpace.getAlbumFolderById.mockResolvedValue(void 0 as any);

        await expect(
          sut.setAlbumFolder(auth, space.id, newUuid(), { folderId: newUuid() } as any),
        ).rejects.toBeInstanceOf(BadRequestException);
        expect(mocks.sharedSpace.setAlbumLinkFolder).not.toHaveBeenCalled();
      });

      // A-06: no link row means nothing to place. The repository returning false is what makes
      // this a 400 rather than a silent success.
      it('A-06: rejects an album that is not linked to the space', async () => {
        const { auth, space } = setupAlbumFolderEditor(mocks);
        const folder = albumFolderRow({ spaceId: space.id });
        mocks.sharedSpace.getAlbumFolderById.mockResolvedValue(folder);
        mocks.sharedSpace.setAlbumLinkFolder.mockResolvedValue(false);

        await expect(
          sut.setAlbumFolder(auth, space.id, newUuid(), { folderId: folder.id } as any),
        ).rejects.toBeInstanceOf(BadRequestException);
      });

      // A-08
      it('A-08: rejects a folder id that does not exist', async () => {
        const { auth, space } = setupAlbumFolderEditor(mocks);
        mocks.sharedSpace.getAlbumFolderById.mockResolvedValue(void 0 as any);

        await expect(
          sut.setAlbumFolder(auth, space.id, newUuid(), { folderId: newUuid() } as any),
        ).rejects.toBeInstanceOf(BadRequestException);
      });

      // R-07: space Editor alone is sufficient — album ownership is deliberately NOT required,
      // matching updateAlbumLink. Folders are space-scoped metadata.
      it('R-07: allows an editor to move an album they do not own', async () => {
        const { auth, space } = setupAlbumFolderEditor(mocks);
        const folder = albumFolderRow({ spaceId: space.id });
        mocks.sharedSpace.getAlbumFolderById.mockResolvedValue(folder);
        mocks.sharedSpace.setAlbumLinkFolder.mockResolvedValue(true);

        await sut.setAlbumFolder(auth, space.id, newUuid(), { folderId: folder.id } as any);

        expect(mocks.access.album.checkOwnerAccess).not.toHaveBeenCalled();
        expect(mocks.sharedSpace.setAlbumLinkFolder).toHaveBeenCalled();
      });

      it('R-03: refuses a viewer', async () => {
        const { auth, space } = setupAlbumFolderEditor(mocks, SharedSpaceRole.Viewer);

        await expect(sut.setAlbumFolder(auth, space.id, newUuid(), { folderId: null } as any)).rejects.toBeInstanceOf(
          ForbiddenException,
        );
        expect(mocks.sharedSpace.setAlbumLinkFolder).not.toHaveBeenCalled();
      });

      // C-03: another editor deletes the folder between the existence check and the write. The
      // repository surfaces Postgres's raw foreign-key violation — pinned by the medium test
      // C-03b — and the design promises the move 400s, not 500s.
      it('C-03: maps a raced foreign-key violation to a 400 rather than letting a 500 escape', async () => {
        const { auth, space } = setupAlbumFolderEditor(mocks);
        const folder = albumFolderRow({ spaceId: space.id });
        mocks.sharedSpace.getAlbumFolderById.mockResolvedValue(folder);
        mocks.sharedSpace.setAlbumLinkFolder.mockRejectedValue(
          // `constraint_name`, the spelling Kysely's postgres.js dialect actually produces and
          // which the medium test C-03b pins — node-postgres's `constraint` is covered by the
          // linkAlbum insert test below. Both are read, because reading only the wrong one makes
          // the mapping a no-op in production while every hand-rolled unit test still passes.
          Object.assign(new Error('violates foreign key constraint'), {
            code: '23503',
            constraint_name: 'shared_space_album_folderId_fkey',
          }),
        );

        await expect(sut.setAlbumFolder(auth, space.id, newUuid(), { folderId: folder.id } as any)).rejects.toThrow(
          new BadRequestException('Folder not found'),
        );
      });

      it('propagates a non-constraint repository error unchanged', async () => {
        const { auth, space } = setupAlbumFolderEditor(mocks);
        const folder = albumFolderRow({ spaceId: space.id });
        mocks.sharedSpace.getAlbumFolderById.mockResolvedValue(folder);
        const error = new Error('connection terminated');
        mocks.sharedSpace.setAlbumLinkFolder.mockRejectedValue(error);

        await expect(sut.setAlbumFolder(auth, space.id, newUuid(), { folderId: folder.id } as any)).rejects.toBe(error);
      });
    });

    describe('linkAlbum with a folder', () => {
      // A-10: one request, not link-then-move — otherwise a bulk link doubles its round-trips
      // and every album visibly flashes at the root first.
      it('A-10: links and places the album in a single INSERT, with no follow-up write', async () => {
        const { auth, space, albumId } = setupAlbumLink(mocks);
        const folder = albumFolderRow({ spaceId: space.id });
        mocks.sharedSpace.getAlbumFolderById.mockResolvedValue(folder);

        await sut.linkAlbum(auth, space.id, albumId, folder.id);

        expect(mocks.sharedSpace.addAlbum).toHaveBeenCalledWith(
          expect.objectContaining({ spaceId: space.id, albumId, folderId: folder.id }),
        );
        // The placement rides on the insert, so a first-time link never briefly exists at the
        // root and can never half-succeed. A second write here would reopen both.
        expect(mocks.sharedSpace.setAlbumLinkFolder).not.toHaveBeenCalled();
      });

      // A-09: the folder is validated BEFORE the link is created, so a bad folderId never
      // leaves a half-finished link behind.
      it('A-09: rejects an invalid folderId without creating the link', async () => {
        const { auth, space, albumId } = setupAlbumLink(mocks);
        mocks.sharedSpace.getAlbumFolderById.mockResolvedValue(void 0 as any);

        await expect(sut.linkAlbum(auth, space.id, albumId, newUuid())).rejects.toBeInstanceOf(BadRequestException);
        expect(mocks.sharedSpace.addAlbum).not.toHaveBeenCalled();
      });

      it('links to the space root when no folder is given, exactly as before', async () => {
        const { auth, space, albumId } = setupAlbumLink(mocks);

        await sut.linkAlbum(auth, space.id, albumId);

        expect(mocks.sharedSpace.addAlbum).toHaveBeenCalledWith(expect.objectContaining({ folderId: null }));
        expect(mocks.sharedSpace.getAlbumFolderById).not.toHaveBeenCalled();
        expect(mocks.sharedSpace.setAlbumLinkFolder).not.toHaveBeenCalled();
      });

      // Regression guard for A-10's placement: addAlbum is `onConflict doNothing`, so on an
      // idempotent re-link (addAlbum resolves falsy because the row already exists) the folderId
      // it carried was discarded along with the insert. That is the one case that still needs
      // the follow-up UPDATE — drop it and re-linking silently leaves the album where it was.
      it('re-links an already-linked album and still places it, via the follow-up UPDATE', async () => {
        const { auth, space, albumId } = setupAlbumLink(mocks);
        mocks.sharedSpace.addAlbum.mockResolvedValue(void 0 as any);
        const folder = albumFolderRow({ spaceId: space.id });
        mocks.sharedSpace.getAlbumFolderById.mockResolvedValue(folder);
        mocks.sharedSpace.setAlbumLinkFolder.mockResolvedValue(true);

        await sut.linkAlbum(auth, space.id, albumId, folder.id);

        expect(mocks.sharedSpace.setAlbumLinkFolder).toHaveBeenCalledWith(space.id, albumId, folder.id);
      });

      // C-03: the folder can be deleted between the getAlbumFolderById check above and the
      // insert. Postgres refuses the write with a foreign-key violation; that must read as the
      // same 400 the check itself produces, not as a 500.
      it('maps a raced foreign-key violation on the insert to a 400', async () => {
        const { auth, space, albumId } = setupAlbumLink(mocks);
        const folder = albumFolderRow({ spaceId: space.id });
        mocks.sharedSpace.getAlbumFolderById.mockResolvedValue(folder);
        mocks.sharedSpace.addAlbum.mockRejectedValue(
          Object.assign(new Error('violates foreign key constraint'), {
            code: '23503',
            constraint: 'shared_space_album_folderId_fkey',
          }),
        );

        await expect(sut.linkAlbum(auth, space.id, albumId, folder.id)).rejects.toThrow(
          new BadRequestException('Folder not found'),
        );
      });

      // The same insert also references the album and the space. A foreign-key violation on one
      // of THOSE must not be reported as a missing folder — it propagates untouched.
      it('propagates a foreign-key violation on an unrelated constraint unchanged', async () => {
        const { auth, space, albumId } = setupAlbumLink(mocks);
        const folder = albumFolderRow({ spaceId: space.id });
        mocks.sharedSpace.getAlbumFolderById.mockResolvedValue(folder);
        const error = Object.assign(new Error('violates foreign key constraint'), {
          code: '23503',
          constraint: 'shared_space_album_albumId_fkey',
        });
        mocks.sharedSpace.addAlbum.mockRejectedValue(error);

        await expect(sut.linkAlbum(auth, space.id, albumId, folder.id)).rejects.toBe(error);
      });

      // The 23505 arm needs the SAME narrowing as the 23503 arm directly above, for the same
      // reason: this insert's transaction touches more than the folder's two name indexes, so a
      // unique violation from anywhere else in it must not be reported as a folder-name clash.
      // Without the narrowing, re-linking an album reads as "A folder with that name already
      // exists here" — a message about a folder the caller never named.
      it('propagates a unique violation on an unrelated constraint unchanged', async () => {
        const { auth, space, albumId } = setupAlbumLink(mocks);
        const folder = albumFolderRow({ spaceId: space.id });
        mocks.sharedSpace.getAlbumFolderById.mockResolvedValue(folder);
        const error = Object.assign(new Error('duplicate key value violates unique constraint'), {
          code: '23505',
          constraint: 'shared_space_album_pkey',
        });
        mocks.sharedSpace.addAlbum.mockRejectedValue(error);

        await expect(sut.linkAlbum(auth, space.id, albumId, folder.id)).rejects.toBe(error);
      });
    });
  });
});
