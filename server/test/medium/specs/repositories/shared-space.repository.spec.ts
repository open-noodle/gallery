import { Kysely } from 'kysely';
import { AssetType, AssetVisibility, SharedSpaceActivityType, SharedSpaceRole, SourceType } from 'src/enum.js';
import { personSidecarColumns } from 'src/gallery/utils/person-sidecar.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';
import { DB } from 'src/schema/index.js';
import { BaseService } from 'src/services/base.service.js';
import { newMediumService, updatePersonForTest } from 'test/medium.factory.js';
import { newEmbedding, newUuid } from 'test/small.factory.js';
import { getKyselyDB } from 'test/utils.js';

let defaultDatabase: Kysely<DB>;

// eslint-disable-next-line unicorn/no-unnecessary-parameters
const setup = (db?: Kysely<DB>) => {
  const { ctx } = newMediumService(BaseService, {
    database: db || defaultDatabase,
    real: [],
    mock: [LoggingRepository],
  });
  return { ctx, sut: ctx.get(SharedSpaceRepository) };
};

beforeAll(async () => {
  defaultDatabase = await getKyselyDB();
});

/**
Anna views; Bob owns both the space and the asset. Anna is only ever a member -- used by the
`findSpaceForAssetAndUser` block, where the point is which reach paths resolve for a member.
*/
const newSpaceWithViewer = async (ctx: ReturnType<typeof setup>['ctx']) => {
  const { user: anna } = await ctx.newUser();
  const { user: bob } = await ctx.newUser();
  const { space } = await ctx.newSharedSpace({ createdById: bob.id });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: bob.id, role: 'owner' });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: anna.id, role: 'editor' });
  return { anna, bob, space };
};

const expectStats = (
  result: {
    detectedFaceCount: number;
    assignedVisibleFaceCount: number;
    namedVisiblePersonCount?: number;
    assignedHiddenFaceCount: number;
    unassignedFaceCount: number;
  },
  expected: {
    detectedFaceCount: number;
    assignedVisibleFaceCount: number;
    namedVisiblePersonCount?: number;
    assignedHiddenFaceCount: number;
    unassignedFaceCount: number;
  },
) => {
  expect(result.detectedFaceCount).toBe(expected.detectedFaceCount);
  expect(result.assignedVisibleFaceCount).toBe(expected.assignedVisibleFaceCount);
  if (expected.namedVisiblePersonCount !== undefined) {
    expect(Number(result.namedVisiblePersonCount)).toBe(expected.namedVisiblePersonCount);
  }
  expect(result.assignedHiddenFaceCount).toBe(expected.assignedHiddenFaceCount);
  expect(result.unassignedFaceCount).toBe(expected.unassignedFaceCount);
};

const createIdentityBackedFace = async (
  ctx: ReturnType<typeof setup>['ctx'],
  input: {
    ownerId: string;
    libraryId?: string;
    identityId?: string;
    personId?: string;
    visibility?: AssetVisibility;
    name?: string;
  },
) => {
  const { result: person } = input.personId
    ? {
        result: await ctx.database
          .selectFrom('person')
          .selectAll()
          .select(personSidecarColumns())
          .where('personGroupId', '=', input.personId)
          .executeTakeFirstOrThrow(),
      }
    : await ctx.newPerson({ ownerId: input.ownerId, name: input.name ?? 'Person' });
  let identityId = input.identityId ?? person.identityId;
  if (!identityId) {
    const identity = await ctx.database
      .insertInto('face_identity')
      .values({ type: 'person' })
      .returning('id')
      .executeTakeFirstOrThrow();
    identityId = identity.id;
  }

  if (!person.identityId) {
    await updatePersonForTest(ctx.database, person.personGroupId, { identityId });
  }

  const { asset } = await ctx.newAsset({
    ownerId: input.ownerId,
    libraryId: input.libraryId,
    visibility: input.visibility ?? AssetVisibility.Timeline,
  });
  const { assetFace } = await ctx.newAssetFace({ assetId: asset.id, personGroupId: person.personGroupId });
  await ctx.database.insertInto('face_search').values({ faceId: assetFace.id, embedding: newEmbedding() }).execute();
  await ctx.database
    .insertInto('face_identity_face')
    .values({ assetFaceId: assetFace.id, identityId, source: 'owner-person' })
    .onConflict((oc) => oc.doNothing())
    .execute();

  return { asset, assetFace, identityId, person };
};

// Every map marker needs GPS: getFilteredMapMarkers inner-joins asset_exif and requires lat/lon.
const newGeotaggedAsset = async (
  ctx: ReturnType<typeof setup>['ctx'],
  dto: { ownerId: string; visibility?: AssetVisibility; deletedAt?: Date; originalFileName?: string },
) => {
  const { asset } = await ctx.newAsset({
    ownerId: dto.ownerId,
    visibility: dto.visibility ?? AssetVisibility.Timeline,
    deletedAt: dto.deletedAt,
    originalFileName: dto.originalFileName ?? 'marker.jpg',
  });
  await ctx.newExif({ assetId: asset.id, latitude: 48.86, longitude: 2.35 });
  return asset;
};

const createSpaceIdentityPerson = async (
  sut: SharedSpaceRepository,
  input: { spaceId: string; identityId: string; representativeFaceId: string; name?: string; isHidden?: boolean },
) => {
  return sut.createPerson({
    spaceId: input.spaceId,
    identityId: input.identityId,
    name: input.name ?? 'Alice',
    representativeFaceId: input.representativeFaceId,
    isHidden: input.isHidden ?? false,
    type: 'person',
  });
};

// Seed a face-enabled space with an album-only person P whose only face is on a
// linked-album asset (not direct-added, not in any linked library).
const seedAlbumPerson = async (
  ctx: ReturnType<typeof setup>['ctx'],
  sut: SharedSpaceRepository,
  opts: { localDateTime?: Date; representative?: boolean } = {},
) => {
  const { user } = await ctx.newUser();
  const { space } = await ctx.newSharedSpace({ createdById: user.id, faceRecognitionEnabled: true });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: user.id, role: 'owner' });
  const { result: album } = await ctx.newAlbum({ ownerId: user.id, albumName: 'AlbumPeople' });
  const { asset } = await ctx.newAsset({
    ownerId: user.id,
    visibility: AssetVisibility.Timeline,
    ...(opts.localDateTime && { localDateTime: opts.localDateTime }),
  });
  await ctx.newAlbumAsset({ albumId: album.id, assetId: asset.id });
  await sut.addAlbum({ spaceId: space.id, albumId: album.id, addedById: user.id });
  const { assetFace } = await ctx.newAssetFace({ assetId: asset.id });
  const person = await sut.createPerson({
    spaceId: space.id,
    name: 'Album Alice',
    representativeFaceId: opts.representative ? assetFace.id : null,
  });
  await sut.addPersonFaces([{ personId: person.id, assetFaceId: assetFace.id }], { skipRecount: true });
  return { user, space, album, asset, assetFace, person };
};

// Helper: create a user + space with a directly-added asset with a face
const seedDirectFace = async (
  ctx: ReturnType<typeof setup>['ctx'],
  sut: SharedSpaceRepository,
  visibility: AssetVisibility,
  softDelete = false,
) => {
  const { user } = await ctx.newUser();
  const { space } = await ctx.newSharedSpace({ createdById: user.id, faceRecognitionEnabled: true });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: user.id, role: 'owner' });
  const { asset } = await ctx.newAsset({ ownerId: user.id, visibility });
  if (softDelete) {
    await ctx.softDeleteAsset(asset.id);
  }
  await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id });
  const { assetFace } = await ctx.newAssetFace({ assetId: asset.id });
  return { space, asset, assetFace };
};

// Helper: create a library-linked asset with a face
const seedLibraryFace = async (
  ctx: ReturnType<typeof setup>['ctx'],
  sut: SharedSpaceRepository,
  visibility: AssetVisibility,
) => {
  const { user } = await ctx.newUser();
  const { space } = await ctx.newSharedSpace({ createdById: user.id, faceRecognitionEnabled: true });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: user.id, role: 'owner' });
  const { library } = await ctx.newLibrary({ ownerId: user.id });
  const { asset } = await ctx.newAsset({ ownerId: user.id, libraryId: library.id, visibility });
  await ctx.newSharedSpaceLibrary({ spaceId: space.id, libraryId: library.id });
  const { assetFace } = await ctx.newAssetFace({ assetId: asset.id });
  return { space, asset, assetFace };
};

// Helper: create an album-linked asset with a face
const seedAlbumFace = async (
  ctx: ReturnType<typeof setup>['ctx'],
  sut: SharedSpaceRepository,
  opts: { visibility?: AssetVisibility; showInTimeline?: boolean; softDeleteAlbum?: boolean } = {},
) => {
  const { user } = await ctx.newUser();
  const { space } = await ctx.newSharedSpace({ createdById: user.id, faceRecognitionEnabled: true });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: user.id, role: 'owner' });
  const { result: album } = await ctx.newAlbum({ ownerId: user.id, albumName: 'FaceAlbum' });
  const { asset } = await ctx.newAsset({
    ownerId: user.id,
    visibility: opts.visibility ?? AssetVisibility.Timeline,
  });
  await ctx.newAlbumAsset({ albumId: album.id, assetId: asset.id });
  await ctx.newSharedSpaceAlbum({
    spaceId: space.id,
    albumId: album.id,
    showInTimeline: opts.showInTimeline ?? true,
  });
  if (opts.softDeleteAlbum) {
    await ctx.softDeleteAlbum(album.id);
  }
  const { assetFace } = await ctx.newAssetFace({ assetId: asset.id });
  return { space, album, asset, assetFace };
};

// getPersonsBySpaceId type filter (people/pets parity, sibling of #1065's global filter). Mirrors
// person.repository.spec.ts's seedTypedPerson: an `embedded` face gets a pet_search row, which is
// what makes a `type: 'pet'` space person the *individual* re-ID identified rather than a
// pure-detector species bucket. pet_search.faceId IS an asset_face.id, and
// shared_space_person_face.assetFaceId already holds that id — no asset_face hop, unlike the
// global query (see Trap 2, specs/2026-09-04-people-pets-filter-parity-design.md). `assetCount`,
// when given, is written directly rather than derived from `recountPersons`, so a test can pin the
// minimumFaceCount boundary precisely regardless of how many faces were actually attached.
// Module scope: eslint's consistent-function-scoping rejects helpers defined in a describe.
const seedSpacePerson = async (
  ctx: ReturnType<typeof setup>['ctx'],
  sut: SharedSpaceRepository,
  input: {
    spaceId: string;
    assetIds: string[];
    type?: string;
    name?: string;
    isHidden?: boolean;
    embedded?: boolean | boolean[];
    assetCount?: number;
  },
) => {
  const person = await sut.createPerson({
    spaceId: input.spaceId,
    name: input.name ?? '',
    type: input.type ?? 'person',
    representativeFaceId: null,
    isHidden: input.isHidden ?? false,
  });

  for (const [index, assetId] of input.assetIds.entries()) {
    const { assetFace } = await ctx.newAssetFace({ assetId });
    await sut.addPersonFaces([{ personId: person.id, assetFaceId: assetFace.id }], { skipRecount: true });
    const embed = Array.isArray(input.embedded) ? input.embedded[index] : input.embedded;
    if (embed) {
      await ctx.database.insertInto('pet_search').values({ faceId: assetFace.id, embedding: newEmbedding() }).execute();
    }
  }

  if (input.assetCount === undefined) {
    await sut.recountPersons([person.id]);
    return person;
  }

  return ctx.database
    .updateTable('shared_space_person')
    .set({ assetCount: input.assetCount })
    .where('id', '=', person.id)
    .returningAll()
    .executeTakeFirstOrThrow();
};

describe(SharedSpaceRepository.name, () => {
  // ==========================================
  // Space CRUD
  // ==========================================

  describe('create', () => {
    it('should create a space and return it', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();

      const result = await sut.create({ name: 'My Space', createdById: user.id });

      expect(result).toMatchObject({
        name: 'My Space',
        createdById: user.id,
      });
      expect(result.id).toBeDefined();
      expect(result.createdAt).toBeDefined();
    });
  });

  describe('getById', () => {
    it('should return a space by id', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id, name: 'Find Me' });

      const result = await sut.getById(space.id);

      expect(result).toMatchObject({
        id: space.id,
        name: 'Find Me',
        createdById: user.id,
      });
    });

    it('should return undefined for non-existent id', async () => {
      const { sut } = setup();

      const result = await sut.getById('00000000-0000-4000-8000-000000000000');

      expect(result).toBeUndefined();
    });
  });

  describe('update', () => {
    it('should update space name', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id, name: 'Original' });

      const result = await sut.update(space.id, { name: 'Updated' });

      expect(result.name).toBe('Updated');
      expect(result.id).toBe(space.id);
    });
  });

  describe('remove', () => {
    it('should delete a space', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });

      await sut.remove(space.id);

      const result = await sut.getById(space.id);
      expect(result).toBeUndefined();
    });
  });

  // ==========================================
  // Member Management
  // ==========================================

  describe('addMember', () => {
    it('should add a member to a space', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });

      const result = await sut.addMember({ spaceId: space.id, userId: user.id, role: 'editor' });

      expect(result).toMatchObject({
        spaceId: space.id,
        userId: user.id,
        role: 'editor',
      });
    });
  });

  describe('getMembers', () => {
    it('should return members with user data', async () => {
      const { ctx, sut } = setup();
      const { user: owner } = await ctx.newUser({ name: 'Owner', email: 'owner@test.com' });
      const { user: member } = await ctx.newUser({ name: 'Member', email: 'member@test.com' });
      const { space } = await ctx.newSharedSpace({ createdById: owner.id });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: owner.id, role: 'editor' });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: member.id, role: 'viewer' });

      const members = await sut.getMembers(space.id);

      expect(members).toHaveLength(2);
      const emails = members.map((m) => m.email);
      expect(emails).toContain('owner@test.com');
      expect(emails).toContain('member@test.com');
      expect(members[0]).toHaveProperty('name');
      expect(members[0]).toHaveProperty('profileImagePath');
    });

    it('should exclude soft-deleted users', async () => {
      const { ctx, sut } = setup();
      const { user: owner } = await ctx.newUser();
      const { user: deleted } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: owner.id });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: owner.id, role: 'editor' });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: deleted.id, role: 'viewer' });

      await ctx.database.updateTable('user').set({ deletedAt: new Date() }).where('id', '=', deleted.id).execute();

      const members = await sut.getMembers(space.id);

      expect(members).toHaveLength(1);
      expect(members[0].userId).toBe(owner.id);
    });
  });

  describe('getMember', () => {
    it('should return a specific member', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser({ name: 'Alice' });
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: user.id, role: 'editor' });

      const result = await sut.getMember(space.id, user.id);

      expect(result).toMatchObject({
        spaceId: space.id,
        userId: user.id,
        role: 'editor',
        name: 'Alice',
      });
    });

    it('should return undefined for non-member', async () => {
      const { ctx, sut } = setup();
      const { user: owner } = await ctx.newUser();
      const { user: stranger } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: owner.id });

      const result = await sut.getMember(space.id, stranger.id);

      expect(result).toBeUndefined();
    });
  });

  describe('updateMember', () => {
    it('should update member role', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: user.id, role: 'viewer' });

      const result = await sut.updateMember(space.id, user.id, { role: 'editor' });

      expect(result.role).toBe('editor');
    });

    it('should update showInTimeline', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: user.id, role: 'editor' });

      const result = await sut.updateMember(space.id, user.id, { showInTimeline: false });

      expect(result.showInTimeline).toBe(false);
    });
  });

  describe('removeMember', () => {
    it('should remove a member', async () => {
      const { ctx, sut } = setup();
      const { user: owner } = await ctx.newUser();
      const { user: member } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: owner.id });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: owner.id, role: 'editor' });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: member.id, role: 'viewer' });

      await sut.removeMember(space.id, member.id);

      const result = await sut.getMember(space.id, member.id);
      expect(result).toBeUndefined();

      // Owner should still be there
      const ownerMember = await sut.getMember(space.id, owner.id);
      expect(ownerMember).toBeDefined();
    });
  });

  // ==========================================
  // Asset Management
  // ==========================================

  describe('addAssets', () => {
    it('should add assets to a space', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      const { asset: asset1 } = await ctx.newAsset({ ownerId: user.id });
      const { asset: asset2 } = await ctx.newAsset({ ownerId: user.id });

      const result = await sut.addAssets([
        { spaceId: space.id, assetId: asset1.id, addedById: user.id },
        { spaceId: space.id, assetId: asset2.id, addedById: user.id },
      ]);

      expect(result).toHaveLength(2);
      const assetIds = result.map((r) => r.assetId);
      expect(assetIds).toContain(asset1.id);
      expect(assetIds).toContain(asset2.id);
    });

    it('should handle empty array', async () => {
      const { sut } = setup();

      const result = await sut.addAssets([]);

      expect(result).toEqual([]);
    });

    it('should handle duplicate assets (onConflict doNothing)', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      const { asset } = await ctx.newAsset({ ownerId: user.id });

      await sut.addAssets([{ spaceId: space.id, assetId: asset.id, addedById: user.id }]);

      // Adding the same asset again should not throw
      const result = await sut.addAssets([{ spaceId: space.id, assetId: asset.id, addedById: user.id }]);

      // onConflict doNothing returns empty for duplicates
      expect(result).toHaveLength(0);

      // Still only one record in the table
      const count = await sut.getAssetCount(space.id);
      expect(count).toBe(1);
    });
  });

  describe('bulkAddUserAssets', () => {
    it('should insert all non-deleted, non-offline assets owned by the user', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      await ctx.newAsset({ ownerId: user.id });
      await ctx.newAsset({ ownerId: user.id });

      const count = await sut.bulkAddUserAssets(space.id, user.id);

      expect(count).toBe(2);
    });

    it('should return correct inserted row count', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      await ctx.newAsset({ ownerId: user.id });
      await ctx.newAsset({ ownerId: user.id });
      await ctx.newAsset({ ownerId: user.id });

      const count = await sut.bulkAddUserAssets(space.id, user.id);

      expect(count).toBe(3);
    });

    it('should skip soft-deleted assets', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      await ctx.newAsset({ ownerId: user.id });
      await ctx.newAsset({ ownerId: user.id, deletedAt: new Date() });

      const count = await sut.bulkAddUserAssets(space.id, user.id);

      expect(count).toBe(1);
    });

    it('should skip offline assets', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      await ctx.newAsset({ ownerId: user.id });
      await ctx.newAsset({ ownerId: user.id, isOffline: true });

      const count = await sut.bulkAddUserAssets(space.id, user.id);

      expect(count).toBe(1);
    });

    it('should skip hidden and locked assets', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      await ctx.newAsset({ ownerId: user.id, visibility: AssetVisibility.Timeline });
      await ctx.newAsset({ ownerId: user.id, visibility: AssetVisibility.Archive });
      await ctx.newAsset({ ownerId: user.id, visibility: AssetVisibility.Hidden });
      await ctx.newAsset({ ownerId: user.id, visibility: AssetVisibility.Locked });

      const count = await sut.bulkAddUserAssets(space.id, user.id);

      expect(count).toBe(2);
      const assets = await ctx.database
        .selectFrom('shared_space_asset')
        .innerJoin('asset', 'asset.id', 'shared_space_asset.assetId')
        .select('asset.visibility')
        .where('shared_space_asset.spaceId', '=', space.id)
        .execute();
      expect(assets.map(({ visibility }) => visibility).toSorted()).toEqual([
        AssetVisibility.Archive,
        AssetVisibility.Timeline,
      ]);
    });

    it('should not insert assets owned by other users', async () => {
      const { ctx, sut } = setup();
      const { user: owner } = await ctx.newUser();
      const { user: other } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: owner.id });
      await ctx.newAsset({ ownerId: owner.id });
      await ctx.newAsset({ ownerId: other.id });

      const count = await sut.bulkAddUserAssets(space.id, owner.id);

      expect(count).toBe(1);
    });

    it('should handle ON CONFLICT when some assets already exist', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      const { asset: existing } = await ctx.newAsset({ ownerId: user.id });
      await ctx.newAsset({ ownerId: user.id });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: existing.id, addedById: user.id });

      const count = await sut.bulkAddUserAssets(space.id, user.id);

      expect(count).toBe(1);
    });

    it('should return 0 when all assets already in space', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      const { asset } = await ctx.newAsset({ ownerId: user.id });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id, addedById: user.id });

      const count = await sut.bulkAddUserAssets(space.id, user.id);

      expect(count).toBe(0);
    });

    it('should return 0 when user has no assets', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });

      const count = await sut.bulkAddUserAssets(space.id, user.id);

      expect(count).toBe(0);
    });

    it('should set addedById to the userId', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      await ctx.newAsset({ ownerId: user.id });

      await sut.bulkAddUserAssets(space.id, user.id);

      const rows = await ctx.database
        .selectFrom('shared_space_asset')
        .selectAll()
        .where('spaceId', '=', space.id)
        .execute();
      expect(rows).toHaveLength(1);
      expect(rows[0].addedById).toBe(user.id);
    });

    it('should set spaceId correctly on all inserted rows', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space: space1 } = await ctx.newSharedSpace({ createdById: user.id });
      const { space: space2 } = await ctx.newSharedSpace({ createdById: user.id });
      await ctx.newAsset({ ownerId: user.id });

      await sut.bulkAddUserAssets(space1.id, user.id);

      const space1Assets = await sut.getAssetIdsInSpace(space1.id);
      const space2Assets = await sut.getAssetIdsInSpace(space2.id);
      expect(space1Assets).toHaveLength(1);
      expect(space2Assets).toHaveLength(0);
    });

    it('should not affect other spaces assets', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space: space1 } = await ctx.newSharedSpace({ createdById: user.id });
      const { space: space2 } = await ctx.newSharedSpace({ createdById: user.id });
      const { asset: existingAsset } = await ctx.newAsset({ ownerId: user.id });
      await ctx.newSharedSpaceAsset({ spaceId: space2.id, assetId: existingAsset.id, addedById: user.id });

      await ctx.newAsset({ ownerId: user.id });
      await sut.bulkAddUserAssets(space1.id, user.id);

      const space2Assets = await sut.getAssetIdsInSpace(space2.id);
      expect(space2Assets).toHaveLength(1);
    });
  });

  describe('getAssetIdsInSpacePage', () => {
    it('returns direct and linked-library assets in stable id order with keyset pagination', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      const { library } = await ctx.newLibrary({ ownerId: user.id });
      await ctx.newSharedSpaceLibrary({ spaceId: space.id, libraryId: library.id });

      const { asset: directB } = await ctx.newAsset({
        ownerId: user.id,
        id: '00000000-0000-4000-a000-000000000020',
      });
      const { asset: directA } = await ctx.newAsset({
        ownerId: user.id,
        id: '00000000-0000-4000-a000-000000000010',
      });
      const { asset: libraryAsset } = await ctx.newAsset({
        ownerId: user.id,
        libraryId: library.id,
        id: '00000000-0000-4000-a000-000000000030',
      });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: directB.id, addedById: user.id });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: directA.id, addedById: user.id });

      const firstPage = await sut.getAssetIdsInSpacePage(space.id, { limit: 2 });
      const secondPage = await sut.getAssetIdsInSpacePage(space.id, {
        limit: 2,
        afterAssetId: firstPage.at(-1)?.assetId,
      });

      expect(firstPage.map(({ assetId }) => assetId)).toEqual([directA.id, directB.id]);
      expect(secondPage.map(({ assetId }) => assetId)).toEqual([libraryAsset.id]);
    });

    it('deduplicates assets reachable directly and through a linked library', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      const { library } = await ctx.newLibrary({ ownerId: user.id });
      await ctx.newSharedSpaceLibrary({ spaceId: space.id, libraryId: library.id });
      const { asset } = await ctx.newAsset({ ownerId: user.id, libraryId: library.id });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id, addedById: user.id });

      const page = await sut.getAssetIdsInSpacePage(space.id, { limit: 10 });

      expect(page).toEqual([{ assetId: asset.id }]);
    });

    it('filters deleted and offline linked-library assets', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      const { library } = await ctx.newLibrary({ ownerId: user.id });
      await ctx.newSharedSpaceLibrary({ spaceId: space.id, libraryId: library.id });
      const { asset: visible } = await ctx.newAsset({ ownerId: user.id, libraryId: library.id });
      await ctx.newAsset({ ownerId: user.id, libraryId: library.id, deletedAt: new Date() });
      await ctx.newAsset({ ownerId: user.id, libraryId: library.id, isOffline: true });

      const page = await sut.getAssetIdsInSpacePage(space.id, { limit: 10 });

      expect(page).toEqual([{ assetId: visible.id }]);
    });

    it('filters hidden and locked assets from face-match pagination', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      const { library } = await ctx.newLibrary({ ownerId: user.id });
      await ctx.newSharedSpaceLibrary({ spaceId: space.id, libraryId: library.id });

      const { asset: directVisible } = await ctx.newAsset({
        ownerId: user.id,
        id: '00000000-0000-4000-a000-000000000011',
        visibility: AssetVisibility.Timeline,
      });
      const { asset: directHidden } = await ctx.newAsset({
        ownerId: user.id,
        id: '00000000-0000-4000-a000-000000000012',
        visibility: AssetVisibility.Hidden,
      });
      const { asset: directLocked } = await ctx.newAsset({
        ownerId: user.id,
        id: '00000000-0000-4000-a000-000000000013',
        visibility: AssetVisibility.Locked,
      });
      const { asset: linkedVisible } = await ctx.newAsset({
        ownerId: user.id,
        libraryId: library.id,
        id: '00000000-0000-4000-a000-000000000014',
        visibility: AssetVisibility.Archive,
      });
      await ctx.newAsset({
        ownerId: user.id,
        libraryId: library.id,
        id: '00000000-0000-4000-a000-000000000015',
        visibility: AssetVisibility.Hidden,
      });

      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: directVisible.id, addedById: user.id });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: directHidden.id, addedById: user.id });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: directLocked.id, addedById: user.id });

      const page = await sut.getAssetIdsInSpacePage(space.id, { limit: 10 });

      expect(page.map(({ assetId }) => assetId)).toEqual([directVisible.id, linkedVisible.id]);
    });

    it('returns an empty page after the last asset id', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      const { asset } = await ctx.newAsset({ ownerId: user.id });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id, addedById: user.id });

      const page = await sut.getAssetIdsInSpacePage(space.id, { limit: 10, afterAssetId: asset.id });

      expect(page).toEqual([]);
    });
  });

  describe('space activity from direct asset links', () => {
    it('should exclude hidden assets from member contribution and recent activity', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      const { asset: visibleAsset } = await ctx.newAsset({
        ownerId: user.id,
        visibility: AssetVisibility.Timeline,
      });
      const { asset: hiddenAsset } = await ctx.newAsset({
        ownerId: user.id,
        visibility: AssetVisibility.Hidden,
      });

      const visibleAddedAt = new Date('2026-01-01T00:00:00.000Z');
      const hiddenAddedAt = new Date('2026-01-02T00:00:00.000Z');
      await ctx.database
        .insertInto('shared_space_asset')
        .values([
          { spaceId: space.id, assetId: visibleAsset.id, addedById: user.id, addedAt: visibleAddedAt },
          { spaceId: space.id, assetId: hiddenAsset.id, addedById: user.id, addedAt: hiddenAddedAt },
        ])
        .execute();

      const [contribution] = await sut.getContributionCounts(space.id);
      const [activity] = await sut.getMemberActivity(space.id);
      const lastAddedAt = await sut.getLastAssetAddedAt(space.id);

      expect(Number(contribution.count)).toBe(1);
      expect(activity.recentAssetId).toBe(visibleAsset.id);
      expect(activity.lastAddedAt).toEqual(visibleAddedAt);
      expect(lastAddedAt).toEqual(visibleAddedAt);
    });

    it('should exclude hidden assets from last contributor', async () => {
      const { ctx, sut } = setup();
      const { user: visibleContributor } = await ctx.newUser({ name: 'Visible Contributor' });
      const { user: hiddenContributor } = await ctx.newUser({ name: 'Hidden Contributor' });
      const { space } = await ctx.newSharedSpace({ createdById: visibleContributor.id });
      const { asset: visibleAsset } = await ctx.newAsset({
        ownerId: visibleContributor.id,
        visibility: AssetVisibility.Timeline,
      });
      const { asset: hiddenAsset } = await ctx.newAsset({
        ownerId: hiddenContributor.id,
        visibility: AssetVisibility.Hidden,
      });

      await ctx.database
        .insertInto('shared_space_asset')
        .values([
          {
            spaceId: space.id,
            assetId: visibleAsset.id,
            addedById: visibleContributor.id,
            addedAt: new Date('2026-01-01T00:00:00.000Z'),
          },
          {
            spaceId: space.id,
            assetId: hiddenAsset.id,
            addedById: hiddenContributor.id,
            addedAt: new Date('2026-01-02T00:00:00.000Z'),
          },
        ])
        .execute();

      const contributor = await sut.getLastContributor(space.id, new Date('2025-01-01T00:00:00.000Z'));

      expect(contributor).toEqual({ id: visibleContributor.id, name: 'Visible Contributor' });
    });
  });

  // albums-7: getLastAssetAddedAt / getLastContributor must also reflect album (and library)
  // driven space activity, not just direct shared_space_asset adds — otherwise a space whose
  // only activity is via a linked, on-timeline album never updates its "last activity" card.
  describe('space activity from album links (albums-7)', () => {
    it('getLastAssetAddedAt reflects the most recent album asset createdAt for an on-timeline album', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      const { result: album } = await ctx.newAlbum({ ownerId: user.id, albumName: 'RecencyAlbum' });
      const createdAt = new Date('2025-06-01T00:00:00.000Z');
      const { asset } = await ctx.newAsset({ ownerId: user.id, createdAt });
      await ctx.newAlbumAsset({ albumId: album.id, assetId: asset.id });
      await sut.addAlbum({ spaceId: space.id, albumId: album.id, addedById: user.id, showInTimeline: true });

      const lastAddedAt = await sut.getLastAssetAddedAt(space.id);

      expect(lastAddedAt?.toISOString()).toBe(createdAt.toISOString());
    });

    it('ignores album asset activity when the album link is off-timeline', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      const { result: album } = await ctx.newAlbum({ ownerId: user.id, albumName: 'OffTimelineRecency' });
      const { asset } = await ctx.newAsset({ ownerId: user.id, createdAt: new Date('2025-06-01T00:00:00.000Z') });
      await ctx.newAlbumAsset({ albumId: album.id, assetId: asset.id });
      await sut.addAlbum({ spaceId: space.id, albumId: album.id, addedById: user.id, showInTimeline: false });

      const lastAddedAt = await sut.getLastAssetAddedAt(space.id);

      expect(lastAddedAt).toBeUndefined();
    });

    it('getLastContributor attributes an album asset to the asset owner', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      const { result: album } = await ctx.newAlbum({ ownerId: user.id, albumName: 'ContributorAlbum' });
      const { asset } = await ctx.newAsset({ ownerId: user.id, createdAt: new Date('2025-06-01T00:00:00.000Z') });
      await ctx.newAlbumAsset({ albumId: album.id, assetId: asset.id });
      await sut.addAlbum({ spaceId: space.id, albumId: album.id, addedById: user.id, showInTimeline: true });

      const contributor = await sut.getLastContributor(space.id, new Date('2025-01-01T00:00:00.000Z'));

      expect(contributor?.id).toBe(user.id);
    });
  });

  // A member's "N Photos" on the Members page must reflect every way that member brought assets
  // into the space — direct adds, on-timeline linked albums, linked libraries, and cross-owner
  // contributions — attributed by who performed the action (addedById), matching getAssetCount's
  // source composition. Historically it only counted the direct shared_space_asset pool.
  describe('getContributionCounts — attribution across all space sources', () => {
    it('counts assets from an on-timeline album linked by the member', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      const { result: album } = await ctx.newAlbum({ ownerId: user.id, albumName: 'MemberAlbum' });
      const { asset } = await ctx.newAsset({ ownerId: user.id, visibility: AssetVisibility.Timeline });
      await ctx.newAlbumAsset({ albumId: album.id, assetId: asset.id });
      await sut.addAlbum({ spaceId: space.id, albumId: album.id, addedById: user.id, showInTimeline: true });

      const counts = await sut.getContributionCounts(space.id);
      expect(Number(counts.find((c) => c.addedById === user.id)?.count ?? 0)).toBe(1);
    });

    it('does not count assets from an off-timeline linked album', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      const { result: album } = await ctx.newAlbum({ ownerId: user.id, albumName: 'OffTimelineAlbum' });
      const { asset } = await ctx.newAsset({ ownerId: user.id, visibility: AssetVisibility.Timeline });
      await ctx.newAlbumAsset({ albumId: album.id, assetId: asset.id });
      await sut.addAlbum({ spaceId: space.id, albumId: album.id, addedById: user.id, showInTimeline: false });

      const counts = await sut.getContributionCounts(space.id);
      expect(Number(counts.find((c) => c.addedById === user.id)?.count ?? 0)).toBe(0);
    });

    it('counts assets from a library linked by the member', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      const { library } = await ctx.newLibrary({ ownerId: user.id });
      await ctx.newSharedSpaceLibrary({ spaceId: space.id, libraryId: library.id, addedById: user.id });
      await ctx.newAsset({ ownerId: user.id, libraryId: library.id, visibility: AssetVisibility.Timeline });

      const counts = await sut.getContributionCounts(space.id);
      expect(Number(counts.find((c) => c.addedById === user.id)?.count ?? 0)).toBe(1);
    });

    it('counts a cross-owner contribution for the contributing member, not the album owner', async () => {
      const { ctx, sut } = setup();
      const { user: owner } = await ctx.newUser();
      const { user: contributor } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: owner.id });
      const { result: album } = await ctx.newAlbum({ ownerId: owner.id, albumName: 'ContribAlbum' });
      await sut.addAlbum({ spaceId: space.id, albumId: album.id, addedById: owner.id, showInTimeline: true });
      const { asset } = await ctx.newAsset({ ownerId: contributor.id, visibility: AssetVisibility.Timeline });
      await ctx.newAlbumSpaceAsset({
        albumId: album.id,
        assetId: asset.id,
        spaceId: space.id,
        addedById: contributor.id,
      });

      const counts = await sut.getContributionCounts(space.id);
      expect(Number(counts.find((c) => c.addedById === contributor.id)?.count ?? 0)).toBe(1);
      expect(Number(counts.find((c) => c.addedById === owner.id)?.count ?? 0)).toBe(0);
    });

    it('counts an asset added both directly and via a linked album only once for the member', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      const { asset } = await ctx.newAsset({ ownerId: user.id, visibility: AssetVisibility.Timeline });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id, addedById: user.id });
      const { result: album } = await ctx.newAlbum({ ownerId: user.id, albumName: 'DedupAlbum' });
      await ctx.newAlbumAsset({ albumId: album.id, assetId: asset.id });
      await sut.addAlbum({ spaceId: space.id, albumId: album.id, addedById: user.id, showInTimeline: true });

      const counts = await sut.getContributionCounts(space.id);
      expect(Number(counts.find((c) => c.addedById === user.id)?.count ?? 0)).toBe(1);
    });
  });

  describe('getAssetCount', () => {
    it('should count non-deleted assets', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      const { asset: asset1 } = await ctx.newAsset({ ownerId: user.id });
      const { asset: asset2 } = await ctx.newAsset({ ownerId: user.id });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset1.id });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset2.id });

      const count = await sut.getAssetCount(space.id);

      expect(count).toBe(2);
    });

    it('should exclude soft-deleted assets', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      const { asset: alive } = await ctx.newAsset({ ownerId: user.id });
      const { asset: deleted } = await ctx.newAsset({ ownerId: user.id });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: alive.id });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: deleted.id });

      await ctx.softDeleteAsset(deleted.id);

      const count = await sut.getAssetCount(space.id);

      expect(count).toBe(1);
    });

    it('should exclude hidden and locked assets from the visible asset count', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      const { library } = await ctx.newLibrary({ ownerId: user.id });

      const { asset: timelineAsset } = await ctx.newAsset({
        ownerId: user.id,
        visibility: AssetVisibility.Timeline,
      });
      const { asset: archivedAsset } = await ctx.newAsset({
        ownerId: user.id,
        visibility: AssetVisibility.Archive,
      });
      const { asset: hiddenAsset } = await ctx.newAsset({
        ownerId: user.id,
        visibility: AssetVisibility.Hidden,
      });
      const { asset: lockedAsset } = await ctx.newAsset({
        ownerId: user.id,
        visibility: AssetVisibility.Locked,
      });
      const { asset: linkedTimelineAsset } = await ctx.newAsset({
        ownerId: user.id,
        libraryId: library.id,
        visibility: AssetVisibility.Timeline,
      });
      await ctx.newAsset({
        ownerId: user.id,
        libraryId: library.id,
        visibility: AssetVisibility.Hidden,
      });

      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: timelineAsset.id });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: archivedAsset.id });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: hiddenAsset.id });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: lockedAsset.id });
      await ctx.newSharedSpaceLibrary({ spaceId: space.id, libraryId: library.id });

      const count = await sut.getAssetCount(space.id);

      expect(count).toBe(3);
      expect(linkedTimelineAsset.id).toBeDefined();
    });
  });

  describe('removeAssets', () => {
    it('should remove assets from a space', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      const { asset: asset1 } = await ctx.newAsset({ ownerId: user.id });
      const { asset: asset2 } = await ctx.newAsset({ ownerId: user.id });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset1.id });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset2.id });

      await sut.removeAssets(space.id, [asset1.id]);

      const count = await sut.getAssetCount(space.id);
      expect(count).toBe(1);
    });
  });

  // ==========================================
  // Timeline & Queries
  // ==========================================

  describe('getAllByUserId', () => {
    it('should return spaces where user is a member', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space: space1 } = await ctx.newSharedSpace({ createdById: user.id, name: 'Space 1' });
      const { space: space2 } = await ctx.newSharedSpace({ createdById: user.id, name: 'Space 2' });
      await ctx.newSharedSpaceMember({ spaceId: space1.id, userId: user.id, role: 'editor' });
      await ctx.newSharedSpaceMember({ spaceId: space2.id, userId: user.id, role: 'viewer' });

      const spaces = await sut.getAllByUserId(user.id);

      expect(spaces).toHaveLength(2);
      const names = spaces.map((s) => s.name);
      expect(names).toContain('Space 1');
      expect(names).toContain('Space 2');
    });

    it('should not return spaces where user is not a member', async () => {
      const { ctx, sut } = setup();
      const { user: owner } = await ctx.newUser();
      const { user: stranger } = await ctx.newUser();
      await ctx.newSharedSpace({ createdById: owner.id, name: 'Private Space' });

      const spaces = await sut.getAllByUserId(stranger.id);

      expect(spaces).toHaveLength(0);
    });
  });

  describe('getSpaceIdsForTimeline', () => {
    it('should return space ids where showInTimeline is true', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: user.id, role: 'editor' });

      const result = await sut.getSpaceIdsForTimeline(user.id);

      expect(result).toHaveLength(1);
      expect(result[0].spaceId).toBe(space.id);
    });

    it('should exclude spaces where showInTimeline is false', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space: visible } = await ctx.newSharedSpace({ createdById: user.id, name: 'Visible' });
      const { space: hidden } = await ctx.newSharedSpace({ createdById: user.id, name: 'Hidden' });
      await ctx.newSharedSpaceMember({ spaceId: visible.id, userId: user.id, role: 'editor' });
      await ctx.newSharedSpaceMember({ spaceId: hidden.id, userId: user.id, role: 'editor' });

      // Set showInTimeline to false for the hidden space
      await sut.updateMember(hidden.id, user.id, { showInTimeline: false });

      const result = await sut.getSpaceIdsForTimeline(user.id);

      expect(result).toHaveLength(1);
      expect(result[0].spaceId).toBe(visible.id);
    });
  });

  describe('getAssetSummary', () => {
    it('counts every path once and takes the covers from the newest images', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { user: partner } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      const { space: otherSpace } = await ctx.newSharedSpace({ createdById: user.id });
      const { library } = await ctx.newLibrary({ ownerId: user.id });
      const { result: album } = await ctx.newAlbum({ ownerId: user.id, albumName: 'SummaryAlbum' });
      await sut.addAlbum({ spaceId: space.id, albumId: album.id, addedById: user.id, showInTimeline: true });
      await ctx.newSharedSpaceLibrary({ spaceId: space.id, libraryId: library.id });
      const image = (day: number, extra: object = {}) =>
        ctx.newAsset({
          ownerId: user.id,
          thumbhash: Buffer.from(`t${day}`),
          fileCreatedAt: new Date(Date.UTC(2026, 0, day)),
          ...extra,
        });

      // Direct and in the linked album: one asset, counted once.
      const { asset: both } = await image(1);
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: both.id });
      await ctx.newAlbumAsset({ albumId: album.id, assetId: both.id });
      const { asset: fromLibrary } = await image(2, { libraryId: library.id });
      const { asset: fromAlbum } = await image(3);
      await ctx.newAlbumAsset({ albumId: album.id, assetId: fromAlbum.id });
      const { asset: contributed } = await ctx.newAsset({
        ownerId: partner.id,
        thumbhash: Buffer.from('t4'),
        fileCreatedAt: new Date(Date.UTC(2026, 0, 4)),
      });
      await defaultDatabase
        .insertInto('album_space_asset')
        .values({ albumId: album.id, assetId: contributed.id, spaceId: space.id, addedById: partner.id })
        .execute();
      // The newest asset is a video: counted, never a cover.
      const { asset: video } = await image(5, { type: AssetType.Video });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: video.id });
      // Another space's asset and a trashed one stay out.
      const { asset: elsewhere } = await image(6);
      await ctx.newSharedSpaceAsset({ spaceId: otherSpace.id, assetId: elsewhere.id });
      const { asset: trashed } = await image(7);
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: trashed.id });
      await ctx.softDeleteAsset(trashed.id);

      const summary = await sut.getAssetSummary(space.id, 3);

      expect(summary.count).toBe(5);
      expect(summary.count).toBe(await sut.getAssetCount(space.id));
      expect(summary.recentAssets.map((asset) => asset.id)).toEqual([contributed.id, fromAlbum.id, fromLibrary.id]);
      expect(summary.recentAssets[0].thumbhash).toEqual(Buffer.from('t4'));
    });

    it('returns the count when no asset can be a cover', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      const { asset } = await ctx.newAsset({ ownerId: user.id, thumbhash: null });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id });

      await expect(sut.getAssetSummary(space.id)).resolves.toEqual({ count: 1, recentAssets: [] });
    });

    it('returns nothing for an empty space', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });

      await expect(sut.getAssetSummary(space.id)).resolves.toEqual({ count: 0, recentAssets: [] });
    });

    it('should return recent assets ordered by addedAt desc', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      const { asset: asset1 } = await ctx.newAsset({
        ownerId: user.id,
        thumbhash: Buffer.from('thumb1'),
        fileCreatedAt: new Date('2026-01-01T00:00:00.000Z'),
      });
      const { asset: asset2 } = await ctx.newAsset({
        ownerId: user.id,
        thumbhash: Buffer.from('thumb2'),
        fileCreatedAt: new Date('2026-01-02T00:00:00.000Z'),
      });
      const { asset: asset3 } = await ctx.newAsset({
        ownerId: user.id,
        thumbhash: Buffer.from('thumb3'),
        fileCreatedAt: new Date('2026-01-03T00:00:00.000Z'),
      });

      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset1.id });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset2.id });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset3.id });

      const { recentAssets: result } = await sut.getAssetSummary(space.id, 2);

      expect(result).toHaveLength(2);
      // Most recent first (asset3 added last)
      expect(result[0].id).toBe(asset3.id);
      expect(result[1].id).toBe(asset2.id);
      expect(result[0]).toHaveProperty('thumbhash');
    });

    it('should exclude assets without a thumbhash', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      const { asset: withThumb } = await ctx.newAsset({ ownerId: user.id, thumbhash: Buffer.from('thumb1') });
      const { asset: withoutThumb } = await ctx.newAsset({ ownerId: user.id, thumbhash: null });

      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: withoutThumb.id });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: withThumb.id });

      const { recentAssets: result } = await sut.getAssetSummary(space.id, 4);

      expect(result).toHaveLength(1);
      expect(result[0].id).toBe(withThumb.id);
    });

    it('excludes album assets whose link is off-timeline (showInTimeline = false)', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      const { result: album } = await ctx.newAlbum({ ownerId: user.id, albumName: 'OffTimelineRecent' });
      const { asset } = await ctx.newAsset({ ownerId: user.id, thumbhash: Buffer.from('thumb1') });
      await ctx.newAlbumAsset({ albumId: album.id, assetId: asset.id });
      await sut.addAlbum({ spaceId: space.id, albumId: album.id, addedById: user.id, showInTimeline: false });

      const { recentAssets: result } = await sut.getAssetSummary(space.id, 4);

      expect(result).toEqual([]);
    });
  });

  describe('getNewAssetCount', () => {
    it('should count assets added after given date', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      const { asset: oldAsset } = await ctx.newAsset({ ownerId: user.id });
      const { asset: newAsset } = await ctx.newAsset({ ownerId: user.id });

      // Insert old asset with a past addedAt
      const pastDate = new Date('2020-01-01T00:00:00.000Z');
      await ctx.database
        .insertInto('shared_space_asset')
        .values({ spaceId: space.id, assetId: oldAsset.id, addedById: null, addedAt: pastDate })
        .execute();

      // Insert new asset (default addedAt is now)
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: newAsset.id });

      const since = new Date('2023-01-01T00:00:00.000Z');
      const count = await sut.getNewAssetCount(space.id, since);

      expect(count).toBe(1);
    });

    it('should exclude hidden assets from new asset count', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      const { library } = await ctx.newLibrary({ ownerId: user.id });
      const { asset: timelineAsset } = await ctx.newAsset({
        ownerId: user.id,
        visibility: AssetVisibility.Timeline,
      });
      const { asset: hiddenAsset } = await ctx.newAsset({
        ownerId: user.id,
        visibility: AssetVisibility.Hidden,
      });
      await ctx.newAsset({
        ownerId: user.id,
        libraryId: library.id,
        visibility: AssetVisibility.Hidden,
      });

      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: timelineAsset.id });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: hiddenAsset.id });
      await ctx.newSharedSpaceLibrary({ spaceId: space.id, libraryId: library.id });

      const count = await sut.getNewAssetCount(space.id, new Date('2023-01-01T00:00:00.000Z'));

      expect(count).toBe(1);
    });

    it('excludes album assets whose link is off-timeline (showInTimeline = false)', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      const { result: album } = await ctx.newAlbum({ ownerId: user.id, albumName: 'OffTimelineNewCount' });
      const { asset } = await ctx.newAsset({ ownerId: user.id, createdAt: new Date('2026-01-01T00:00:00.000Z') });
      await ctx.newAlbumAsset({ albumId: album.id, assetId: asset.id });
      await sut.addAlbum({ spaceId: space.id, albumId: album.id, addedById: user.id, showInTimeline: false });

      const count = await sut.getNewAssetCount(space.id, new Date('2023-01-01T00:00:00.000Z'));

      expect(count).toBe(0);
    });
  });

  // ==========================================
  // Activity (existing tests)
  // ==========================================

  describe('logActivity', () => {
    it('should log an activity record', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: user.id, role: 'editor' });

      await sut.logActivity({ spaceId: space.id, userId: user.id, type: 'asset_add' });

      const rows = await ctx.database
        .selectFrom('shared_space_activity')
        .selectAll()
        .where('spaceId', '=', space.id)
        .execute();

      expect(rows).toHaveLength(1);
      expect(rows[0]).toMatchObject({
        spaceId: space.id,
        userId: user.id,
        type: 'asset_add',
      });
    });

    it('should default data to empty object when not provided', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: user.id, role: 'editor' });

      await sut.logActivity({ spaceId: space.id, userId: user.id, type: 'member_join' });

      const rows = await ctx.database
        .selectFrom('shared_space_activity')
        .selectAll()
        .where('spaceId', '=', space.id)
        .execute();

      expect(rows).toHaveLength(1);
      expect(rows[0].data).toEqual({});
    });

    it('should store activity metadata', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: user.id, role: 'editor' });

      await sut.logActivity({
        spaceId: space.id,
        userId: user.id,
        type: 'asset_add',
        data: { assetCount: 5 },
      });

      const rows = await ctx.database
        .selectFrom('shared_space_activity')
        .selectAll()
        .where('spaceId', '=', space.id)
        .execute();

      expect(rows).toHaveLength(1);
      expect(rows[0].data).toEqual({ assetCount: 5 });
    });
  });

  describe('getActivities', () => {
    it('should return activities ordered by createdAt desc', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: user.id, role: 'editor' });

      await sut.logActivity({ spaceId: space.id, userId: user.id, type: 'first' });
      await sut.logActivity({ spaceId: space.id, userId: user.id, type: 'second' });
      await sut.logActivity({ spaceId: space.id, userId: user.id, type: 'third' });

      const activities = await sut.getActivities(space.id);

      expect(activities).toHaveLength(3);
      expect(activities[0].type).toBe('third');
      expect(activities[1].type).toBe('second');
      expect(activities[2].type).toBe('first');
    });

    it('should return user data with activities', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser({ name: 'Test User', email: 'testuser@example.com' });
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: user.id, role: 'editor' });

      await sut.logActivity({ spaceId: space.id, userId: user.id, type: 'asset_add' });

      const activities = await sut.getActivities(space.id);

      expect(activities).toHaveLength(1);
      expect(activities[0]).toMatchObject({
        userId: user.id,
        name: 'Test User',
        email: 'testuser@example.com',
      });
    });

    it('should resolve the inviter name for member_join rows', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser({ name: 'Joiner' });
      const { user: inviter } = await ctx.newUser({ name: 'Anna Inviter' });
      const { space } = await ctx.newSharedSpace({ createdById: inviter.id });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: inviter.id, role: 'editor' });

      await sut.logActivity({
        spaceId: space.id,
        userId: user.id,
        type: 'member_join',
        data: { role: 'viewer', invitedById: inviter.id },
      });

      const [activity] = await sut.getActivities(space.id);

      expect(activity.invitedByName).toBe('Anna Inviter');
    });

    it('should resolve the member a removal or role change is about', async () => {
      const { ctx, sut } = setup();
      const { user: owner } = await ctx.newUser({ name: 'Olga Owner' });
      const { user: member } = await ctx.newUser({ name: 'Anna Member' });
      const { space } = await ctx.newSharedSpace({ createdById: owner.id });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: owner.id, role: 'owner' });

      const log = (type: string, data: Record<string, unknown>) =>
        sut.logActivity({ spaceId: space.id, userId: owner.id, type, data });
      await log('member_role_change', { targetUserId: member.id, oldRole: 'viewer', newRole: 'editor' });
      await log('member_remove', { removedUserId: member.id });
      await log('member_remove', { removedUserId: 'not-a-uuid' });

      const activities = await sut.getActivities(space.id);

      expect(activities.map(({ name }) => name)).toEqual(['Olga Owner', 'Olga Owner', 'Olga Owner']);
      expect(activities.map(({ memberName }) => memberName)).toEqual([null, 'Anna Member', 'Anna Member']);
    });

    it('should return a null inviter name without invitedById or for an unknown id', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: user.id, role: 'editor' });

      await sut.logActivity({ spaceId: space.id, userId: user.id, type: 'member_join', data: { role: 'viewer' } });
      await sut.logActivity({
        spaceId: space.id,
        userId: user.id,
        type: 'member_join',
        data: { role: 'viewer', invitedById: 'not-a-uuid' },
      });
      await sut.logActivity({
        spaceId: space.id,
        userId: user.id,
        type: 'member_join',
        data: { role: 'viewer', invitedById: '00000000-0000-4000-8000-000000000000' },
      });

      const activities = await sut.getActivities(space.id);

      expect(activities).toHaveLength(3);
      for (const activity of activities) {
        expect(activity.invitedByName).toBeNull();
      }
    });

    it('should paginate with limit and offset', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: user.id, role: 'editor' });

      await sut.logActivity({ spaceId: space.id, userId: user.id, type: 'type_1' });
      await sut.logActivity({ spaceId: space.id, userId: user.id, type: 'type_2' });
      await sut.logActivity({ spaceId: space.id, userId: user.id, type: 'type_3' });
      await sut.logActivity({ spaceId: space.id, userId: user.id, type: 'type_4' });
      await sut.logActivity({ spaceId: space.id, userId: user.id, type: 'type_5' });

      // Order is desc by createdAt: type_5, type_4, type_3, type_2, type_1
      const activities = await sut.getActivities(space.id, 2, 1);

      expect(activities).toHaveLength(2);
      expect(activities[0].type).toBe('type_4');
      expect(activities[1].type).toBe('type_3');
    });

    // `createdAt` alone is not a total order: rows written inside ONE transaction all take that
    // transaction's `now()`, so they tie. Without a tiebreaker Postgres may return a tie in any
    // order, and it need not be the SAME order for the next page's query -- so OFFSET paging can
    // hand the client a row it already has (the feed's keyed list then throws each_key_duplicate)
    // or skip one entirely. Asserted as a defined order, not merely "no duplicates", because a
    // duplicate-free result proves nothing about a plan that happened to be stable this run.
    it('orders activities sharing a createdAt by id, so paging cannot repeat or skip one', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: user.id, role: 'editor' });

      const createdAt = new Date('2026-08-26T10:00:00.000Z');
      for (const type of ['tied_1', 'tied_2', 'tied_3']) {
        await ctx.database
          .insertInto('shared_space_activity')
          .values({ spaceId: space.id, userId: user.id, type, data: {}, createdAt })
          .execute();
      }

      const activities = await sut.getActivities(space.id);
      const expectedOrder = [...activities].map((activity) => activity.id).sort((a, b) => b.localeCompare(a));
      expect(activities.map((activity) => activity.id)).toEqual(expectedOrder);

      const firstPage = await sut.getActivities(space.id, 2, 0);
      const secondPage = await sut.getActivities(space.id, 2, 2);
      expect([...firstPage, ...secondPage].map((activity) => activity.id)).toEqual(expectedOrder);
    });

    it('should handle activities from deleted users', async () => {
      const { ctx, sut } = setup();
      const { user: owner } = await ctx.newUser();
      const { user: deletedUser } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: owner.id });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: owner.id, role: 'editor' });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: deletedUser.id, role: 'editor' });

      await sut.logActivity({ spaceId: space.id, userId: deletedUser.id, type: 'asset_add' });

      // Hard-delete the user (FK ON DELETE SET NULL sets userId to null)
      await ctx.database.deleteFrom('shared_space_member').where('userId', '=', deletedUser.id).execute();
      await ctx.database.deleteFrom('user').where('id', '=', deletedUser.id).execute();

      const activities = await sut.getActivities(space.id);

      expect(activities).toHaveLength(1);
      expect(activities[0].userId).toBeNull();
      expect(activities[0].name).toBeNull();
      expect(activities[0].email).toBeNull();
    });
  });

  // #752 F4: getActivities must filter dead-album link/unlink rows IN SQL, not post-hoc — a
  // post-SQL filter (the service-level pass) shrinks pages below LIMIT, which dead-ends the
  // client's hasMore/offset pagination and makes older activity unreachable.
  describe('getActivities — dead-album entries are filtered in SQL (full pages)', () => {
    it('returns a full page even when deleted-album link entries fall inside it', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: user.id, role: 'editor' });

      const { result: liveAlbum } = await ctx.newAlbum({ ownerId: user.id, albumName: 'LiveAlbum' });
      const { result: deadAlbum } = await ctx.newAlbum({ ownerId: user.id, albumName: 'DeadAlbum' });

      // 10 live-album link activities, then the dead-album one, then 12 more live — enough padding
      // past the dead entry that a full second page of live rows still remains, so the test also
      // pins the pagination-offset side of the bug (not just "no dead row on page 1").
      for (let i = 0; i < 10; i++) {
        await sut.logActivity({
          spaceId: space.id,
          userId: user.id,
          type: SharedSpaceActivityType.AlbumLink,
          data: { albumId: liveAlbum.id },
        });
      }
      await sut.logActivity({
        spaceId: space.id,
        userId: user.id,
        type: SharedSpaceActivityType.AlbumLink,
        data: { albumId: deadAlbum.id },
      });
      await ctx.softDeleteAlbum(deadAlbum.id);
      for (let i = 0; i < 12; i++) {
        await sut.logActivity({
          spaceId: space.id,
          userId: user.id,
          type: SharedSpaceActivityType.AlbumLink,
          data: { albumId: liveAlbum.id },
        });
      }

      const page = await sut.getActivities(space.id, 20, 0);

      expect(page).toHaveLength(20);
      expect(page.every((a) => (a.data as { albumId?: string }).albumId !== deadAlbum.id)).toBe(true);

      // Older activity stays reachable: the second page delivers the remaining live rows.
      const rest = await sut.getActivities(space.id, 20, 20);
      expect(rest.length).toBeGreaterThan(0);
      expect(rest.every((a) => (a.data as { albumId?: string }).albumId !== deadAlbum.id)).toBe(true);
    });

    it('excludes album link entries whose album was hard-deleted', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: user.id, role: 'editor' });

      const { result: album } = await ctx.newAlbum({ ownerId: user.id, albumName: 'HardDeletedAlbum' });
      await sut.logActivity({
        spaceId: space.id,
        userId: user.id,
        type: SharedSpaceActivityType.AlbumLink,
        data: { albumId: album.id },
      });
      await ctx.database.deleteFrom('album').where('id', '=', album.id).execute();

      const page = await sut.getActivities(space.id, 20, 0);

      expect(page).toHaveLength(0);
    });

    it('keeps non-album activity types regardless of their data payload', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: user.id, role: 'editor' });

      // A non-album activity carrying an albumId-shaped payload (or none) must never be
      // filtered — the exists() check only applies to album_link/album_unlink rows.
      await sut.logActivity({
        spaceId: space.id,
        userId: user.id,
        type: SharedSpaceActivityType.MemberJoin,
        data: { albumId: 'not-a-real-album-id' },
      });

      const page = await sut.getActivities(space.id, 20, 0);

      expect(page.some((a) => a.type === SharedSpaceActivityType.MemberJoin)).toBe(true);
    });
  });

  describe('getAssetFacesForMatching', () => {
    it('should exclude faces with isVisible = false', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { asset } = await ctx.newAsset({ ownerId: user.id });
      const { assetFace: visibleFace } = await ctx.newAssetFace({ assetId: asset.id, isVisible: true });
      const { assetFace: invisibleFace } = await ctx.newAssetFace({ assetId: asset.id, isVisible: false });

      // getAssetFacesForMatching inner-joins face_search, so both faces need
      // face_search rows or they will be excluded independently of the isVisible
      // filter. Seed them directly.
      await ctx.database
        .insertInto('face_search')
        .values([
          { faceId: visibleFace.id, embedding: newEmbedding() },
          { faceId: invisibleFace.id, embedding: newEmbedding() },
        ])
        .execute();

      const result = await sut.getAssetFacesForMatching(asset.id);

      expect(result.map((f) => f.id)).toEqual([visibleFace.id]);
    });

    it('returns the face identity link instead of a stale person identity', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const [staleIdentity, currentFaceIdentity] = await ctx.database
        .insertInto('face_identity')
        .values([{ type: 'person' }, { type: 'person' }])
        .returningAll()
        .execute();
      const { person } = await ctx.newPerson({ ownerId: user.id });
      await updatePersonForTest(ctx.database, person.personGroupId, { identityId: staleIdentity.id });
      const { asset } = await ctx.newAsset({ ownerId: user.id });
      const { assetFace } = await ctx.newAssetFace({
        assetId: asset.id,
        personGroupId: person.personGroupId,
        isVisible: true,
      });
      await ctx.database
        .insertInto('face_search')
        .values({ faceId: assetFace.id, embedding: newEmbedding() })
        .execute();
      await ctx.database
        .insertInto('face_identity_face')
        .values({ assetFaceId: assetFace.id, identityId: currentFaceIdentity.id, source: 'owner-person' })
        .execute();

      const result = await sut.getAssetFacesForMatching(asset.id);

      expect(result).toEqual([
        expect.objectContaining({
          id: assetFace.id,
          personId: person.personGroupId,
          identityId: currentFaceIdentity.id,
        }),
      ]);
    });
  });

  describe('recountPersons with filters', () => {
    it('should exclude trashed, archived, invisible, and deleted-face rows from counts', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      const spacePerson = await sut.createPerson({
        spaceId: space.id,
        name: 'Test',
        representativeFaceId: null,
        type: 'person',
      });

      // Visible, timeline, not trashed — should count
      const { asset: assetA } = await ctx.newAsset({ ownerId: user.id, visibility: AssetVisibility.Timeline });
      const { assetFace: faceA } = await ctx.newAssetFace({ assetId: assetA.id, isVisible: true });
      // Trashed asset — should NOT count
      const { asset: assetB } = await ctx.newAsset({ ownerId: user.id, deletedAt: new Date() });
      const { assetFace: faceB } = await ctx.newAssetFace({ assetId: assetB.id, isVisible: true });
      // Archived asset — should NOT count
      const { asset: assetC } = await ctx.newAsset({ ownerId: user.id, visibility: AssetVisibility.Archive });
      const { assetFace: faceC } = await ctx.newAssetFace({ assetId: assetC.id, isVisible: true });
      // Invisible face — should NOT count
      const { asset: assetD } = await ctx.newAsset({ ownerId: user.id, visibility: AssetVisibility.Timeline });
      const { assetFace: faceD } = await ctx.newAssetFace({ assetId: assetD.id, isVisible: false });

      await sut.addPersonFaces(
        [faceA, faceB, faceC, faceD].map((f) => ({ personId: spacePerson.id, assetFaceId: f.id })),
        { skipRecount: true },
      );

      await sut.recountPersons([spacePerson.id]);

      const after = await sut.getPersonById(spacePerson.id);
      expect(after?.assetCount).toBe(1);
      expect(after?.faceCount).toBe(1);
    });
  });

  describe('removePersonFacesByLibrary', () => {
    it('should delete space-person mappings for all assets in the given library and recount', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { library } = await ctx.newLibrary({ ownerId: user.id });
      const { space } = await ctx.newSharedSpace({ createdById: user.id });

      // 2 assets in the target library and 1 directly added to the space (no libraryId)
      const { asset: libAsset1 } = await ctx.newAsset({ ownerId: user.id, libraryId: library.id });
      const { asset: libAsset2 } = await ctx.newAsset({ ownerId: user.id, libraryId: library.id });
      const { asset: otherAsset } = await ctx.newAsset({ ownerId: user.id });
      // Library assets are scoped via the linked library; otherAsset must be a direct space asset
      await ctx.newSharedSpaceLibrary({ spaceId: space.id, libraryId: library.id });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: otherAsset.id });
      const { assetFace: f1 } = await ctx.newAssetFace({ assetId: libAsset1.id });
      const { assetFace: f2 } = await ctx.newAssetFace({ assetId: libAsset2.id });
      const { assetFace: f3 } = await ctx.newAssetFace({ assetId: otherAsset.id });

      const spacePerson = await sut.createPerson({
        spaceId: space.id,
        name: '',
        representativeFaceId: null,
        type: 'person',
      });
      await sut.addPersonFaces(
        [f1, f2, f3].map((f) => ({ personId: spacePerson.id, assetFaceId: f.id })),
        { skipRecount: false },
      );

      await sut.removePersonFacesByLibrary(space.id, library.id);

      const remaining = await sut.getPersonAssetIds(spacePerson.id);
      expect(remaining.map((r) => r.assetId).toSorted()).toEqual([otherAsset.id]);
      const after = await sut.getPersonById(spacePerson.id);
      expect(after?.assetCount).toBe(1);
    });
  });

  describe('getEditableByAssetIds', () => {
    it('returns spaces containing the asset where the user is Editor', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: user.id, role: 'editor' });

      const { asset } = await ctx.newAsset({ ownerId: user.id });
      await sut.addAssets([{ spaceId: space.id, assetId: asset.id, addedById: user.id }]);

      const result = await sut.getEditableByAssetIds(user.id, new Set([asset.id]));

      expect(result).toEqual(new Set([space.id]));
    });

    it('returns spaces containing the asset where the user is Owner', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: user.id, role: 'owner' });

      const { asset } = await ctx.newAsset({ ownerId: user.id });
      await sut.addAssets([{ spaceId: space.id, assetId: asset.id, addedById: user.id }]);

      const result = await sut.getEditableByAssetIds(user.id, new Set([asset.id]));

      expect(result).toEqual(new Set([space.id]));
    });

    it('excludes spaces where the user is only a Viewer', async () => {
      const { ctx, sut } = setup();
      const { user: owner } = await ctx.newUser();
      const { user: viewer } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: owner.id });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: owner.id, role: 'owner' });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: viewer.id, role: 'viewer' });

      const { asset } = await ctx.newAsset({ ownerId: owner.id });
      await sut.addAssets([{ spaceId: space.id, assetId: asset.id, addedById: owner.id }]);

      const result = await sut.getEditableByAssetIds(viewer.id, new Set([asset.id]));

      expect(result).toEqual(new Set());
    });

    it('excludes spaces where the user is not a member', async () => {
      const { ctx, sut } = setup();
      const { user: owner } = await ctx.newUser();
      const { user: stranger } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: owner.id });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: owner.id, role: 'owner' });

      const { asset } = await ctx.newAsset({ ownerId: owner.id });
      await sut.addAssets([{ spaceId: space.id, assetId: asset.id, addedById: owner.id }]);

      const result = await sut.getEditableByAssetIds(stranger.id, new Set([asset.id]));

      expect(result).toEqual(new Set());
    });

    it('returns multiple spaces when the asset is in several editable ones', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space: spaceA } = await ctx.newSharedSpace({ createdById: user.id });
      const { space: spaceB } = await ctx.newSharedSpace({ createdById: user.id });
      await ctx.newSharedSpaceMember({ spaceId: spaceA.id, userId: user.id, role: 'editor' });
      await ctx.newSharedSpaceMember({ spaceId: spaceB.id, userId: user.id, role: 'owner' });

      const { asset } = await ctx.newAsset({ ownerId: user.id });
      await sut.addAssets([
        { spaceId: spaceA.id, assetId: asset.id, addedById: user.id },
        { spaceId: spaceB.id, assetId: asset.id, addedById: user.id },
      ]);

      const result = await sut.getEditableByAssetIds(user.id, new Set([asset.id]));

      expect(result).toEqual(new Set([spaceA.id, spaceB.id]));
    });

    it('returns spaces containing ANY of the given asset ids', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: user.id, role: 'editor' });

      const { asset: asset1 } = await ctx.newAsset({ ownerId: user.id });
      const { asset: asset2 } = await ctx.newAsset({ ownerId: user.id });
      // Only asset1 is in the space; asset2 is loose.
      await sut.addAssets([{ spaceId: space.id, assetId: asset1.id, addedById: user.id }]);

      const result = await sut.getEditableByAssetIds(user.id, new Set([asset1.id, asset2.id]));

      expect(result).toEqual(new Set([space.id]));
    });

    it('returns empty set when input is empty', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();

      const result = await sut.getEditableByAssetIds(user.id, new Set());

      expect(result).toEqual(new Set());
    });
  });

  // ==========================================
  // getPersonsBySpaceId
  // ==========================================

  describe('getPersonsBySpaceId', () => {
    describe('getPersonalThumbnailForSpacePerson', () => {
      it('returns a linked personal thumbnail when its feature face asset is in the space', async () => {
        const { ctx, sut } = setup();
        const { user: owner } = await ctx.newUser();
        const { user: viewer } = await ctx.newUser();
        const { space } = await ctx.newSharedSpace({ createdById: owner.id });
        await ctx.newSharedSpaceMember({ spaceId: space.id, userId: viewer.id });
        const { asset } = await ctx.newAsset({ ownerId: owner.id, visibility: AssetVisibility.Timeline });
        await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id, addedById: owner.id });
        const identity = await ctx.database
          .insertInto('face_identity')
          .values({ type: 'person' })
          .returningAll()
          .executeTakeFirstOrThrow();
        const { result: person } = await ctx.newPerson({ ownerId: owner.id, thumbnailPath: '/owner-thumb.jpg' });
        const { assetFace } = await ctx.newAssetFace({ assetId: asset.id, personGroupId: person.personGroupId });
        await updatePersonForTest(ctx.database, person.personGroupId, {
          identityId: identity.id,
          faceAssetId: assetFace.id,
        });

        const result = await sut.getPersonalThumbnailForSpacePerson({
          userId: viewer.id,
          spaceId: space.id,
          identityId: identity.id,
        });

        expect(result).toEqual({ personId: person.personGroupId, thumbnailPath: '/owner-thumb.jpg' });
      });

      it('does not return another user thumbnail when its feature face asset is outside the space', async () => {
        const { ctx, sut } = setup();
        const { user: owner } = await ctx.newUser();
        const { user: viewer } = await ctx.newUser();
        const { space } = await ctx.newSharedSpace({ createdById: owner.id });
        await ctx.newSharedSpaceMember({ spaceId: space.id, userId: viewer.id });
        const { asset } = await ctx.newAsset({ ownerId: owner.id, visibility: AssetVisibility.Timeline });
        const identity = await ctx.database
          .insertInto('face_identity')
          .values({ type: 'person' })
          .returningAll()
          .executeTakeFirstOrThrow();
        const { result: person } = await ctx.newPerson({ ownerId: owner.id, thumbnailPath: '/private-thumb.jpg' });
        const { assetFace } = await ctx.newAssetFace({ assetId: asset.id, personGroupId: person.personGroupId });
        await updatePersonForTest(ctx.database, person.personGroupId, {
          identityId: identity.id,
          faceAssetId: assetFace.id,
        });

        const result = await sut.getPersonalThumbnailForSpacePerson({
          userId: viewer.id,
          spaceId: space.id,
          identityId: identity.id,
        });

        expect(result).toBeUndefined();
      });

      it('prefers the viewer-owned personal thumbnail', async () => {
        const { ctx, sut } = setup();
        const { user: owner } = await ctx.newUser();
        const { user: viewer } = await ctx.newUser();
        const { space } = await ctx.newSharedSpace({ createdById: owner.id });
        await ctx.newSharedSpaceMember({ spaceId: space.id, userId: viewer.id });
        const identity = await ctx.database
          .insertInto('face_identity')
          .values({ type: 'person' })
          .returningAll()
          .executeTakeFirstOrThrow();

        const { asset: ownerAsset } = await ctx.newAsset({ ownerId: owner.id, visibility: AssetVisibility.Timeline });
        await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: ownerAsset.id, addedById: owner.id });
        const { result: ownerPerson } = await ctx.newPerson({
          ownerId: owner.id,
          thumbnailPath: '/owner-thumb.jpg',
        });
        const { assetFace: ownerFace } = await ctx.newAssetFace({
          assetId: ownerAsset.id,
          personGroupId: ownerPerson.personGroupId,
        });
        await updatePersonForTest(ctx.database, ownerPerson.personGroupId, {
          identityId: identity.id,
          faceAssetId: ownerFace.id,
        });

        const { asset: viewerAsset } = await ctx.newAsset({
          ownerId: viewer.id,
          visibility: AssetVisibility.Timeline,
        });
        const { result: viewerPerson } = await ctx.newPerson({
          ownerId: viewer.id,
          thumbnailPath: '/viewer-thumb.jpg',
        });
        const { assetFace: viewerFace } = await ctx.newAssetFace({
          assetId: viewerAsset.id,
          personGroupId: viewerPerson.personGroupId,
        });
        await updatePersonForTest(ctx.database, viewerPerson.personGroupId, {
          identityId: identity.id,
          faceAssetId: viewerFace.id,
        });

        const result = await sut.getPersonalThumbnailForSpacePerson({
          userId: viewer.id,
          spaceId: space.id,
          identityId: identity.id,
        });

        expect(result).toEqual({ personId: viewerPerson.personGroupId, thumbnailPath: '/viewer-thumb.jpg' });
      });
    });

    it('should return space persons whose global person has no thumbnail', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      const { asset } = await ctx.newAsset({ ownerId: user.id });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id });

      // Create a global person with empty thumbnailPath
      const { result: person } = await ctx.newPerson({ ownerId: user.id, thumbnailPath: '' });
      const { assetFace: face } = await ctx.newAssetFace({ assetId: asset.id, personGroupId: person.personGroupId });

      const spacePerson = await sut.createPerson({
        spaceId: space.id,
        name: 'No Thumbnail Person',
        representativeFaceId: face.id,
        type: 'person',
      });
      await sut.addPersonFaces([{ personId: spacePerson.id, assetFaceId: face.id }], { skipRecount: true });
      await sut.recountPersons([spacePerson.id]);

      const result = await sut.getPersonsBySpaceId(space.id, {});

      expect(result).toHaveLength(1);
      expect(result[0].id).toBe(spacePerson.id);
      expect(result[0].name).toBe('No Thumbnail Person');
    });

    it('should exclude unnamed space persons below the minimum face count', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      const assets = await Promise.all(
        Array.from({ length: 6 }, () => ctx.newAsset({ ownerId: user.id, visibility: AssetVisibility.Timeline })),
      );
      for (const { asset } of assets) {
        await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id });
      }
      const faces = [];
      for (const { asset } of assets) {
        const { assetFace } = await ctx.newAssetFace({ assetId: asset.id });
        faces.push(assetFace);
      }

      const namedSingleFace = await sut.createPerson({
        spaceId: space.id,
        name: 'Named',
        representativeFaceId: faces[0].id,
      });
      const unnamedLowEvidence = await sut.createPerson({
        spaceId: space.id,
        name: '',
        representativeFaceId: faces[1].id,
      });
      const unnamedEnoughEvidence = await sut.createPerson({
        spaceId: space.id,
        name: '',
        representativeFaceId: faces[3].id,
      });
      await sut.addPersonFaces([
        { personId: namedSingleFace.id, assetFaceId: faces[0].id },
        { personId: unnamedLowEvidence.id, assetFaceId: faces[1].id },
        { personId: unnamedLowEvidence.id, assetFaceId: faces[2].id },
        { personId: unnamedEnoughEvidence.id, assetFaceId: faces[3].id },
        { personId: unnamedEnoughEvidence.id, assetFaceId: faces[4].id },
        { personId: unnamedEnoughEvidence.id, assetFaceId: faces[5].id },
      ]);

      const result = await sut.getPersonsBySpaceId(space.id, { minimumFaceCount: 3 });

      expect(result.map((person) => person.id)).toEqual([namedSingleFace.id, unnamedEnoughEvidence.id]);
    });

    it('should return space persons whose representativeFace has no global personId', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      const { asset } = await ctx.newAsset({ ownerId: user.id });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id });

      // Create a face with no personId (default is null)
      const { assetFace: face } = await ctx.newAssetFace({ assetId: asset.id });

      const spacePerson = await sut.createPerson({
        spaceId: space.id,
        name: 'Orphan Face Person',
        representativeFaceId: face.id,
        type: 'person',
      });
      await sut.addPersonFaces([{ personId: spacePerson.id, assetFaceId: face.id }], { skipRecount: true });
      await sut.recountPersons([spacePerson.id]);

      const result = await sut.getPersonsBySpaceId(space.id, {});

      expect(result).toHaveLength(1);
      expect(result[0].id).toBe(spacePerson.id);
    });

    it('should return space persons whose representative face was deleted (but has a second visible face)', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      const { asset } = await ctx.newAsset({ ownerId: user.id });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id });

      const { result: person } = await ctx.newPerson({ ownerId: user.id, thumbnailPath: '/thumb.jpg' });
      const { assetFace: representativeFace } = await ctx.newAssetFace({
        assetId: asset.id,
        personGroupId: person.personGroupId,
      });
      // Second face on the same in-scope asset — will remain visible after the representative is deleted
      const { assetFace: secondFace } = await ctx.newAssetFace({ assetId: asset.id });

      const spacePerson = await sut.createPerson({
        spaceId: space.id,
        name: 'Deleted Face Person',
        representativeFaceId: representativeFace.id,
        type: 'person',
      });
      await sut.addPersonFaces(
        [
          { personId: spacePerson.id, assetFaceId: representativeFace.id },
          { personId: spacePerson.id, assetFaceId: secondFace.id },
        ],
        { skipRecount: true },
      );
      await sut.recountPersons([spacePerson.id]);

      // Soft-delete the representative face; second face keeps the person visible
      await ctx.database
        .updateTable('asset_face')
        .set({ deletedAt: new Date() })
        .where('id', '=', representativeFace.id)
        .execute();

      const result = await sut.getPersonsBySpaceId(space.id, {});

      expect(result).toHaveLength(1);
      expect(result[0].id).toBe(spacePerson.id);
    });

    it('should not fall back to private global person metadata when space person has no name', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      const { asset } = await ctx.newAsset({ ownerId: user.id });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id });

      const { result: person } = await ctx.newPerson({
        ownerId: user.id,
        name: 'Global Name',
        thumbnailPath: '/path/to/thumbnail.jpg',
      });
      const { assetFace: face } = await ctx.newAssetFace({ assetId: asset.id, personGroupId: person.personGroupId });

      const spacePerson = await sut.createPerson({
        spaceId: space.id,
        name: '',
        representativeFaceId: face.id,
        type: 'person',
      });
      await sut.addPersonFaces([{ personId: spacePerson.id, assetFaceId: face.id }], { skipRecount: true });
      await sut.recountPersons([spacePerson.id]);

      const result = await sut.getPersonsBySpaceId(space.id, {});

      expect(result).toHaveLength(1);
      expect(result[0].name).toBe('');
    });

    it('should sort space persons alphabetically by name', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });

      // Shared asset in the space — all three persons get a face on it so they pass the visibility gate
      const { asset } = await ctx.newAsset({ ownerId: user.id });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id });

      const createPersonWithFace = async (name: string, assetCount: number) => {
        const { assetFace: face } = await ctx.newAssetFace({ assetId: asset.id });
        const p = await sut.createPerson({
          spaceId: space.id,
          name,
          representativeFaceId: face.id,
          type: 'person',
          assetCount,
        });
        await sut.addPersonFaces([{ personId: p.id, assetFaceId: face.id }], { skipRecount: true });
        return p;
      };

      const charlie = await createPersonWithFace('Charlie', 10);
      const alice = await createPersonWithFace('Alice', 1);
      const bob = await createPersonWithFace('Bob', 5);

      const result = await sut.getPersonsBySpaceId(space.id, {});

      expect(result.map((p) => p.id)).toEqual([alice.id, bob.id, charlie.id]);
    });

    it('should sort visible space persons by name, then unnamed rows by asset count without private global fallback', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });

      // Each person needs at least one visible face on an in-space asset.
      // We use a shared asset so all persons pass the visibility gate.
      const { asset } = await ctx.newAsset({ ownerId: user.id });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id });

      const { result: globalBob } = await ctx.newPerson({ ownerId: user.id, name: 'Bob' });
      const { assetFace: bobFace } = await ctx.newAssetFace({
        assetId: asset.id,
        personGroupId: globalBob.personGroupId,
      });

      const addFace = async (personId: string) => {
        const { assetFace: f } = await ctx.newAssetFace({ assetId: asset.id });
        await sut.addPersonFaces([{ personId, assetFaceId: f.id }], { skipRecount: true });
      };

      const charlie = await sut.createPerson({
        spaceId: space.id,
        name: 'Charlie',
        representativeFaceId: null,
        type: 'person',
        assetCount: 5,
      });
      await addFace(charlie.id);

      const hiddenAlice = await sut.createPerson({
        spaceId: space.id,
        name: 'Alice Hidden',
        representativeFaceId: null,
        type: 'person',
        assetCount: 50,
        isHidden: true,
      });
      await addFace(hiddenAlice.id);

      const bob = await sut.createPerson({
        id: '00000000-0000-4000-8000-000000000001',
        spaceId: space.id,
        name: '',
        representativeFaceId: bobFace.id,
        type: 'person',
        assetCount: 1,
      });
      await sut.addPersonFaces([{ personId: bob.id, assetFaceId: bobFace.id }], { skipRecount: true });

      const whitespaceName = await sut.createPerson({
        spaceId: space.id,
        name: ' '.repeat(3),
        representativeFaceId: null,
        type: 'person',
        assetCount: 20,
      });
      await addFace(whitespaceName.id);

      const unnamedMany = await sut.createPerson({
        id: 'ffffffff-ffff-4fff-bfff-ffffffffffff',
        spaceId: space.id,
        name: '',
        representativeFaceId: null,
        type: 'person',
        assetCount: 10,
      });
      await addFace(unnamedMany.id);

      const alice = await sut.createPerson({
        spaceId: space.id,
        name: 'Alice',
        representativeFaceId: null,
        type: 'person',
        assetCount: 5,
      });
      await addFace(alice.id);

      const result = await sut.getPersonsBySpaceId(space.id, { withHidden: true });

      expect(result.map((p) => p.id)).toEqual([
        alice.id,
        charlie.id,
        whitespaceName.id,
        unnamedMany.id,
        bob.id,
        hiddenAlice.id,
      ]);
    });

    it('should ignore stale off-scope face links when applying taken-date filters', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space: targetSpace } = await ctx.newSharedSpace({ createdById: user.id });
      const { space: otherSpace } = await ctx.newSharedSpace({ createdById: user.id });
      const { asset: targetAsset } = await ctx.newAsset({
        ownerId: user.id,
        visibility: AssetVisibility.Timeline,
        localDateTime: new Date('2024-02-15T00:00:00.000Z'),
      });
      const { asset: otherSpaceAsset } = await ctx.newAsset({
        ownerId: user.id,
        visibility: AssetVisibility.Timeline,
        localDateTime: new Date('2024-03-15T00:00:00.000Z'),
      });
      await ctx.newSharedSpaceAsset({ spaceId: targetSpace.id, assetId: targetAsset.id });
      await ctx.newSharedSpaceAsset({ spaceId: otherSpace.id, assetId: otherSpaceAsset.id });
      const { assetFace: targetFace } = await ctx.newAssetFace({ assetId: targetAsset.id });
      const { assetFace: offScopeMatchingDateFace } = await ctx.newAssetFace({ assetId: otherSpaceAsset.id });
      const person = await sut.createPerson({
        spaceId: targetSpace.id,
        name: 'Alice',
        representativeFaceId: targetFace.id,
        type: 'person',
      });
      await sut.addPersonFaces(
        [
          { personId: person.id, assetFaceId: targetFace.id },
          { personId: person.id, assetFaceId: offScopeMatchingDateFace.id },
        ],
        { skipRecount: true },
      );

      const query = {
        takenAfter: new Date('2024-03-01T00:00:00.000Z'),
        takenBefore: new Date('2024-04-01T00:00:00.000Z'),
      };

      await expect(sut.getPersonsBySpaceId(targetSpace.id, query)).resolves.toEqual([]);
      await expect(sut.countPersonsBySpaceId(targetSpace.id, query)).resolves.toEqual({
        total: 0,
        hidden: 0,
        detectedFaceCount: 0,
      });
    });

    // rbac-7 regression: getPersonsBySpaceId already gates on the shareable visibility set
    // (Archive + Timeline) — this pins that Hidden/Locked-only faces stay excluded from the space
    // people grid, so PersonRead (widened in access.repository.ts) never grants more than the grid shows.
    it('excludes a person whose only face is on a Hidden or Locked space asset (rbac-7 regression)', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });

      const { asset: hiddenAsset } = await ctx.newAsset({ ownerId: user.id, visibility: AssetVisibility.Hidden });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: hiddenAsset.id });
      const { assetFace: hiddenFace } = await ctx.newAssetFace({ assetId: hiddenAsset.id });
      const hiddenPerson = await sut.createPerson({
        spaceId: space.id,
        name: 'Hidden Asset Person',
        representativeFaceId: hiddenFace.id,
      });
      await sut.addPersonFaces([{ personId: hiddenPerson.id, assetFaceId: hiddenFace.id }], { skipRecount: true });

      const { asset: lockedAsset } = await ctx.newAsset({ ownerId: user.id, visibility: AssetVisibility.Locked });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: lockedAsset.id });
      const { assetFace: lockedFace } = await ctx.newAssetFace({ assetId: lockedAsset.id });
      const lockedPerson = await sut.createPerson({
        spaceId: space.id,
        name: 'Locked Asset Person',
        representativeFaceId: lockedFace.id,
      });
      await sut.addPersonFaces([{ personId: lockedPerson.id, assetFaceId: lockedFace.id }], { skipRecount: true });

      const result = await sut.getPersonsBySpaceId(space.id, {});
      const ids = result.map((p) => p.id);

      expect(ids).not.toContain(hiddenPerson.id);
      expect(ids).not.toContain(lockedPerson.id);
    });

    // The space People tab's All/People/Pets filter (parity with #1065's global filter). S-numbers
    // reference specs/2026-09-04-people-pets-filter-parity-design.md's TDD plan.
    describe('type filter', () => {
      it('returns only humans when type is person (S1)', async () => {
        const { ctx, sut } = setup();
        const { user } = await ctx.newUser();
        const { space } = await ctx.newSharedSpace({ createdById: user.id });
        const { asset } = await ctx.newAsset({ ownerId: user.id });
        await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id });

        const human = await seedSpacePerson(ctx, sut, {
          spaceId: space.id,
          assetIds: [asset.id],
          type: 'person',
          name: 'Alice',
        });
        const pet = await seedSpacePerson(ctx, sut, {
          spaceId: space.id,
          assetIds: [asset.id],
          type: 'pet',
          name: 'Rex',
          embedded: true,
        });

        const result = await sut.getPersonsBySpaceId(space.id, { petsEnabled: true, type: 'person' });

        const ids = result.map((p) => p.id);
        expect(ids).toContain(human.id);
        expect(ids).not.toContain(pet.id);
      });

      it('returns only pets when type is pet (S2)', async () => {
        // fixture: one human space person, one pet space person, both named, both above minFaces
        const { ctx, sut } = setup();
        const { user } = await ctx.newUser();
        const { space } = await ctx.newSharedSpace({ createdById: user.id });
        const { asset } = await ctx.newAsset({ ownerId: user.id });
        await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id });

        await seedSpacePerson(ctx, sut, { spaceId: space.id, assetIds: [asset.id], type: 'person', name: 'Alice' });
        const pet = await seedSpacePerson(ctx, sut, {
          spaceId: space.id,
          assetIds: [asset.id],
          type: 'pet',
          name: 'Rex',
          embedded: true,
        });

        const result = await sut.getPersonsBySpaceId(space.id, { petsEnabled: true, type: 'pet' });

        expect(result.map((p) => p.id)).toEqual([pet.id]);
      });

      it('returns both humans and pets when type is omitted (S3)', async () => {
        const { ctx, sut } = setup();
        const { user } = await ctx.newUser();
        const { space } = await ctx.newSharedSpace({ createdById: user.id });
        const { asset } = await ctx.newAsset({ ownerId: user.id });
        await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id });

        const human = await seedSpacePerson(ctx, sut, {
          spaceId: space.id,
          assetIds: [asset.id],
          type: 'person',
          name: 'Alice',
        });
        const pet = await seedSpacePerson(ctx, sut, {
          spaceId: space.id,
          assetIds: [asset.id],
          type: 'pet',
          name: 'Rex',
          embedded: true,
        });

        const result = await sut.getPersonsBySpaceId(space.id, { petsEnabled: true });

        expect(result.map((p) => p.id)).toEqual(expect.arrayContaining([human.id, pet.id]));
      });

      it('excludes a species bucket from the pets view (S4)', async () => {
        // fixture: pet space person whose faces have NO pet_search row
        const { ctx, sut } = setup();
        const { user } = await ctx.newUser();
        const { space } = await ctx.newSharedSpace({ createdById: user.id });
        const { asset } = await ctx.newAsset({ ownerId: user.id });
        await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id });

        const bucket = await seedSpacePerson(ctx, sut, {
          spaceId: space.id,
          assetIds: [asset.id],
          type: 'pet',
          name: 'bird',
        });
        const individual = await seedSpacePerson(ctx, sut, {
          spaceId: space.id,
          assetIds: [asset.id],
          type: 'pet',
          name: 'Rex',
          embedded: true,
        });

        const result = await sut.getPersonsBySpaceId(space.id, { petsEnabled: true, type: 'pet' });

        const ids = result.map((p) => p.id);
        expect(ids).not.toContain(bucket.id);
        expect(ids).toContain(individual.id);
      });

      it('keeps a species bucket on the unfiltered list (S5)', async () => {
        const { ctx, sut } = setup();
        const { user } = await ctx.newUser();
        const { space } = await ctx.newSharedSpace({ createdById: user.id });
        const { asset } = await ctx.newAsset({ ownerId: user.id });
        await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id });

        const bucket = await seedSpacePerson(ctx, sut, {
          spaceId: space.id,
          assetIds: [asset.id],
          type: 'pet',
          name: 'bird',
        });

        const result = await sut.getPersonsBySpaceId(space.id, { petsEnabled: true });

        expect(result.map((p) => p.id)).toContain(bucket.id);
      });

      it('keeps a pet whose faces carry a face embedding in the pets view and its count', async () => {
        // a human cluster reclassified as a pet: face_search rows, no pet_search row
        const { ctx, sut } = setup();
        const { user } = await ctx.newUser();
        const { space } = await ctx.newSharedSpace({ createdById: user.id });
        const { asset } = await ctx.newAsset({ ownerId: user.id, visibility: AssetVisibility.Timeline });
        await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id });

        const reclassified = await seedSpacePerson(ctx, sut, {
          spaceId: space.id,
          assetIds: [asset.id],
          type: 'pet',
          name: 'Rex',
        });
        const faces = await ctx.database
          .selectFrom('shared_space_person_face')
          .select('assetFaceId')
          .where('personId', '=', reclassified.id)
          .execute();
        await ctx.database
          .insertInto('face_search')
          .values(faces.map(({ assetFaceId }) => ({ faceId: assetFaceId, embedding: newEmbedding() })))
          .execute();

        const list = await sut.getPersonsBySpaceId(space.id, { petsEnabled: true, type: 'pet' });
        const counts = await sut.countPersonsBySpaceId(space.id, { petsEnabled: true, type: 'pet' });

        expect(list.map((p) => p.id)).toEqual([reclassified.id]);
        expect(counts.total).toBe(1);
      });

      it('returns an unnamed single-face pet under the pets view despite minimumFaceCount (S6)', async () => {
        const { ctx, sut } = setup();
        const { user } = await ctx.newUser();
        const { space } = await ctx.newSharedSpace({ createdById: user.id });
        const { asset } = await ctx.newAsset({ ownerId: user.id });
        await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id });

        const pet = await seedSpacePerson(ctx, sut, {
          spaceId: space.id,
          assetIds: [asset.id],
          type: 'pet',
          name: '',
          embedded: true,
          assetCount: 1,
        });

        const result = await sut.getPersonsBySpaceId(space.id, {
          petsEnabled: true,
          type: 'pet',
          minimumFaceCount: 3,
        });

        expect(result.map((p) => p.id)).toContain(pet.id);
      });

      it('still hides an unnamed single-face pet on the unfiltered list under minimumFaceCount (S8)', async () => {
        const { ctx, sut } = setup();
        const { user } = await ctx.newUser();
        const { space } = await ctx.newSharedSpace({ createdById: user.id });
        const { asset } = await ctx.newAsset({ ownerId: user.id });
        await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id });

        const pet = await seedSpacePerson(ctx, sut, {
          spaceId: space.id,
          assetIds: [asset.id],
          type: 'pet',
          name: '',
          embedded: true,
          assetCount: 1,
        });

        const result = await sut.getPersonsBySpaceId(space.id, { petsEnabled: true, minimumFaceCount: 3 });

        expect(result.map((p) => p.id)).not.toContain(pet.id);
      });

      it('still hides an unnamed single-face human under minimumFaceCount, filtered and unfiltered (S7)', async () => {
        // Sibling of S6/S8, human side: the pets waiver (the `type === 'pet'` OR arm) must not leak
        // to humans — the exact regression #1065 shipped and had to revert.
        const { ctx, sut } = setup();
        const { user } = await ctx.newUser();
        const { space } = await ctx.newSharedSpace({ createdById: user.id });
        const { asset } = await ctx.newAsset({ ownerId: user.id });
        await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id });

        const human = await seedSpacePerson(ctx, sut, {
          spaceId: space.id,
          assetIds: [asset.id],
          type: 'person',
          name: '',
          assetCount: 1,
        });

        const filtered = await sut.getPersonsBySpaceId(space.id, {
          petsEnabled: true,
          type: 'person',
          minimumFaceCount: 3,
        });
        expect(filtered.map((p) => p.id)).not.toContain(human.id);

        const unfiltered = await sut.getPersonsBySpaceId(space.id, { petsEnabled: true, minimumFaceCount: 3 });
        expect(unfiltered.map((p) => p.id)).not.toContain(human.id);
      });

      it('returns nothing for type=pet when the space has pets disabled (S9)', async () => {
        // A human co-exists so this proves the AND: petsEnabled's existing `type != 'pet'` guard
        // alone would let the human through untouched — only the new type='pet' predicate excludes
        // it too. A pet-only fixture can't tell "empty because AND" from "empty because
        // petsEnabled already excluded every pet, with type ignored" (design doc's "empty, not
        // everything").
        const { ctx, sut } = setup();
        const { user } = await ctx.newUser();
        const { space } = await ctx.newSharedSpace({ createdById: user.id });
        const { asset } = await ctx.newAsset({ ownerId: user.id });
        await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id });

        await seedSpacePerson(ctx, sut, { spaceId: space.id, assetIds: [asset.id], type: 'person', name: 'Alice' });
        await seedSpacePerson(ctx, sut, {
          spaceId: space.id,
          assetIds: [asset.id],
          type: 'pet',
          name: 'Rex',
          embedded: true,
        });

        const result = await sut.getPersonsBySpaceId(space.id, { petsEnabled: false, type: 'pet' });

        expect(result).toEqual([]);
      });

      it('behaves exactly as today when petsEnabled is false and type is person (S10)', async () => {
        const { ctx, sut } = setup();
        const { user } = await ctx.newUser();
        const { space } = await ctx.newSharedSpace({ createdById: user.id });
        const { asset } = await ctx.newAsset({ ownerId: user.id });
        await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id });

        const human = await seedSpacePerson(ctx, sut, {
          spaceId: space.id,
          assetIds: [asset.id],
          type: 'person',
          name: 'Alice',
        });
        await seedSpacePerson(ctx, sut, {
          spaceId: space.id,
          assetIds: [asset.id],
          type: 'pet',
          name: 'Rex',
          embedded: true,
        });

        const result = await sut.getPersonsBySpaceId(space.id, { petsEnabled: false, type: 'person' });

        expect(result.map((p) => p.id)).toEqual([human.id]);
      });

      it('includes a pet whose faces are a mix of embedded and bucket faces (S11)', async () => {
        // A human co-exists and must be excluded by the same query: nothing in an unimplemented
        // type filter would otherwise exclude the mixed pet either (EXISTS only needs one matching
        // face), so a pet-only fixture can't fail before the type predicate exists.
        const { ctx, sut } = setup();
        const { user } = await ctx.newUser();
        const { space } = await ctx.newSharedSpace({ createdById: user.id });
        const { asset: assetA } = await ctx.newAsset({ ownerId: user.id });
        const { asset: assetB } = await ctx.newAsset({ ownerId: user.id });
        await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: assetA.id });
        await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: assetB.id });

        const mixed = await seedSpacePerson(ctx, sut, {
          spaceId: space.id,
          assetIds: [assetA.id, assetB.id],
          type: 'pet',
          name: 'Mixed',
          embedded: [true, false],
        });
        const human = await seedSpacePerson(ctx, sut, {
          spaceId: space.id,
          assetIds: [assetA.id],
          type: 'person',
          name: 'Human',
        });

        const result = await sut.getPersonsBySpaceId(space.id, { petsEnabled: true, type: 'pet' });

        const ids = result.map((p) => p.id);
        expect(ids).toContain(mixed.id);
        expect(ids).not.toContain(human.id);
      });

      it('composes with named (S12)', async () => {
        // namedHuman is the discriminator: `named` alone (pre-existing, unrelated to this task)
        // already excludes unnamedPet, so a fixture without a same-named human can't fail before
        // the type predicate exists.
        const { ctx, sut } = setup();
        const { user } = await ctx.newUser();
        const { space } = await ctx.newSharedSpace({ createdById: user.id });
        const { asset } = await ctx.newAsset({ ownerId: user.id });
        await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id });

        const namedPet = await seedSpacePerson(ctx, sut, {
          spaceId: space.id,
          assetIds: [asset.id],
          type: 'pet',
          name: 'Rex',
          embedded: true,
        });
        const unnamedPet = await seedSpacePerson(ctx, sut, {
          spaceId: space.id,
          assetIds: [asset.id],
          type: 'pet',
          name: '',
          embedded: true,
          assetCount: 5,
        });
        const namedHuman = await seedSpacePerson(ctx, sut, {
          spaceId: space.id,
          assetIds: [asset.id],
          type: 'person',
          name: 'Bob',
        });

        const result = await sut.getPersonsBySpaceId(space.id, { petsEnabled: true, type: 'pet', named: true });

        const ids = result.map((p) => p.id);
        expect(ids).toContain(namedPet.id);
        expect(ids).not.toContain(unnamedPet.id);
        expect(ids).not.toContain(namedHuman.id);
      });

      it('composes with name search (S13)', async () => {
        // humanRex carries the SAME name as the pet, so the pre-existing `name` ILIKE filter alone
        // cannot tell them apart — only the new type predicate excludes it. A differently-named
        // human wouldn't discriminate: the name filter would exclude it on its own.
        const { ctx, sut } = setup();
        const { user } = await ctx.newUser();
        const { space } = await ctx.newSharedSpace({ createdById: user.id });
        const { asset } = await ctx.newAsset({ ownerId: user.id });
        await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id });

        const rex = await seedSpacePerson(ctx, sut, {
          spaceId: space.id,
          assetIds: [asset.id],
          type: 'pet',
          name: 'Rex',
          embedded: true,
        });
        const mochi = await seedSpacePerson(ctx, sut, {
          spaceId: space.id,
          assetIds: [asset.id],
          type: 'pet',
          name: 'Mochi',
          embedded: true,
        });
        const humanRex = await seedSpacePerson(ctx, sut, {
          spaceId: space.id,
          assetIds: [asset.id],
          type: 'person',
          name: 'Rex Owner',
        });

        const result = await sut.getPersonsBySpaceId(space.id, { petsEnabled: true, type: 'pet', name: 'Rex' });

        const ids = result.map((p) => p.id);
        expect(ids).toContain(rex.id);
        expect(ids).not.toContain(mochi.id);
        expect(ids).not.toContain(humanRex.id);
      });

      it('composes with withHidden (S14)', async () => {
        // hiddenHuman is the discriminator for the withHidden:true call: withHidden alone
        // (pre-existing, unrelated to this task) already includes every hidden row regardless of
        // type, so only the new type predicate excludes the human once hidden rows are let through.
        const { ctx, sut } = setup();
        const { user } = await ctx.newUser();
        const { space } = await ctx.newSharedSpace({ createdById: user.id });
        const { asset } = await ctx.newAsset({ ownerId: user.id });
        await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id });

        const hiddenPet = await seedSpacePerson(ctx, sut, {
          spaceId: space.id,
          assetIds: [asset.id],
          type: 'pet',
          name: 'Rex',
          embedded: true,
          isHidden: true,
        });
        const hiddenHuman = await seedSpacePerson(ctx, sut, {
          spaceId: space.id,
          assetIds: [asset.id],
          type: 'person',
          name: 'Bob',
          isHidden: true,
        });

        const hiddenExcluded = await sut.getPersonsBySpaceId(space.id, { petsEnabled: true, type: 'pet' });
        expect(hiddenExcluded.map((p) => p.id)).not.toContain(hiddenPet.id);

        const hiddenIncluded = await sut.getPersonsBySpaceId(space.id, {
          petsEnabled: true,
          type: 'pet',
          withHidden: true,
        });
        const ids = hiddenIncluded.map((p) => p.id);
        expect(ids).toContain(hiddenPet.id);
        expect(ids).not.toContain(hiddenHuman.id);
      });

      it('composes with takenAfter and takenBefore (S15)', async () => {
        // inRangeHuman is the discriminator: the date-range EXISTS filter alone (pre-existing,
        // unrelated to this task) already excludes outOfRangePet, so a fixture without an in-range
        // human of the other type can't fail before the type predicate exists.
        const { ctx, sut } = setup();
        const { user } = await ctx.newUser();
        const { space } = await ctx.newSharedSpace({ createdById: user.id });
        const { asset: inRangeAsset } = await ctx.newAsset({
          ownerId: user.id,
          localDateTime: new Date('2024-02-15T00:00:00.000Z'),
        });
        const { asset: outOfRangeAsset } = await ctx.newAsset({
          ownerId: user.id,
          localDateTime: new Date('2024-05-15T00:00:00.000Z'),
        });
        await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: inRangeAsset.id });
        await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: outOfRangeAsset.id });

        const inRangePet = await seedSpacePerson(ctx, sut, {
          spaceId: space.id,
          assetIds: [inRangeAsset.id],
          type: 'pet',
          name: 'Rex',
          embedded: true,
        });
        const outOfRangePet = await seedSpacePerson(ctx, sut, {
          spaceId: space.id,
          assetIds: [outOfRangeAsset.id],
          type: 'pet',
          name: 'Mochi',
          embedded: true,
        });
        const inRangeHuman = await seedSpacePerson(ctx, sut, {
          spaceId: space.id,
          assetIds: [inRangeAsset.id],
          type: 'person',
          name: 'Bob',
        });

        const result = await sut.getPersonsBySpaceId(space.id, {
          petsEnabled: true,
          type: 'pet',
          takenAfter: new Date('2024-02-01T00:00:00.000Z'),
          takenBefore: new Date('2024-03-01T00:00:00.000Z'),
        });

        const ids = result.map((p) => p.id);
        expect(ids).toContain(inRangePet.id);
        expect(ids).not.toContain(outOfRangePet.id);
        expect(ids).not.toContain(inRangeHuman.id);
      });

      it('composes with limit and offset, and page 2 of a filtered list excludes the other type (S16)', async () => {
        // The human is named to sort FIRST alphabetically (before both pets). With type ignored,
        // page 1 (offset 0, limit 1) would be the human, not petBravo — so this fails before the
        // type predicate exists, rather than passing by coincidence of name ordering.
        const { ctx, sut } = setup();
        const { user } = await ctx.newUser();
        const { space } = await ctx.newSharedSpace({ createdById: user.id });
        const { asset } = await ctx.newAsset({ ownerId: user.id });
        await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id });

        const petBravo = await seedSpacePerson(ctx, sut, {
          spaceId: space.id,
          assetIds: [asset.id],
          type: 'pet',
          name: 'Bravo',
          embedded: true,
        });
        const petCharlie = await seedSpacePerson(ctx, sut, {
          spaceId: space.id,
          assetIds: [asset.id],
          type: 'pet',
          name: 'Charlie',
          embedded: true,
        });
        await seedSpacePerson(ctx, sut, { spaceId: space.id, assetIds: [asset.id], type: 'person', name: 'Alpha' });

        const page1 = await sut.getPersonsBySpaceId(space.id, { petsEnabled: true, type: 'pet', limit: 1, offset: 0 });
        const page2 = await sut.getPersonsBySpaceId(space.id, { petsEnabled: true, type: 'pet', limit: 1, offset: 1 });

        expect(page1.map((p) => p.id)).toEqual([petBravo.id]);
        expect(page2.map((p) => p.id)).toEqual([petCharlie.id]);
      });

      it('keeps the 4-key ordering under a type filter (S17)', async () => {
        const { ctx, sut } = setup();
        const { user } = await ctx.newUser();
        const { space } = await ctx.newSharedSpace({ createdById: user.id });
        const { asset } = await ctx.newAsset({ ownerId: user.id });
        await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id });

        const charlie = await seedSpacePerson(ctx, sut, {
          spaceId: space.id,
          assetIds: [asset.id],
          type: 'pet',
          name: 'Charlie',
          embedded: true,
          assetCount: 10,
        });
        const alice = await seedSpacePerson(ctx, sut, {
          spaceId: space.id,
          assetIds: [asset.id],
          type: 'pet',
          name: 'Alice',
          embedded: true,
          assetCount: 1,
        });
        const unnamedMany = await seedSpacePerson(ctx, sut, {
          spaceId: space.id,
          assetIds: [asset.id],
          type: 'pet',
          name: '',
          embedded: true,
          assetCount: 10,
        });
        const unnamedFew = await seedSpacePerson(ctx, sut, {
          spaceId: space.id,
          assetIds: [asset.id],
          type: 'pet',
          name: '',
          embedded: true,
          assetCount: 2,
        });
        const hiddenPet = await seedSpacePerson(ctx, sut, {
          spaceId: space.id,
          assetIds: [asset.id],
          type: 'pet',
          name: 'Hidden',
          embedded: true,
          isHidden: true,
        });

        const result = await sut.getPersonsBySpaceId(space.id, {
          petsEnabled: true,
          type: 'pet',
          withHidden: true,
        });

        expect(result.map((p) => p.id)).toEqual([alice.id, charlie.id, unnamedMany.id, unnamedFew.id, hiddenPet.id]);
      });
    });
  });

  describe('countPersonsBySpaceId', () => {
    it('should count total and hidden people with name and pet filters', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      const { asset } = await ctx.newAsset({ ownerId: user.id, visibility: AssetVisibility.Timeline });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id });

      const { assetFace: aliceFace } = await ctx.newAssetFace({ assetId: asset.id });
      const { assetFace: aliciaFace } = await ctx.newAssetFace({ assetId: asset.id });
      const { assetFace: petFace } = await ctx.newAssetFace({ assetId: asset.id });
      const { assetFace: bobFace } = await ctx.newAssetFace({ assetId: asset.id });

      const alice = await sut.createPerson({
        spaceId: space.id,
        name: 'Alice',
        representativeFaceId: null,
        type: 'person',
      });
      const alicia = await sut.createPerson({
        spaceId: space.id,
        name: 'Alicia',
        representativeFaceId: null,
        isHidden: true,
        type: 'person',
      });
      const alicePet = await sut.createPerson({
        spaceId: space.id,
        name: 'Alice Pet',
        representativeFaceId: null,
        isHidden: true,
        type: 'pet',
      });
      const bob = await sut.createPerson({
        spaceId: space.id,
        name: 'Bob',
        representativeFaceId: null,
        type: 'person',
      });
      await sut.addPersonFaces(
        [
          { personId: alice.id, assetFaceId: aliceFace.id },
          { personId: alicia.id, assetFaceId: aliciaFace.id },
          { personId: alicePet.id, assetFaceId: petFace.id },
          { personId: bob.id, assetFaceId: bobFace.id },
        ],
        { skipRecount: true },
      );

      const result = await sut.countPersonsBySpaceId(space.id, { name: 'Ali', petsEnabled: false });

      expect(result.total).toBe(2);
      expect(result.hidden).toBe(1);
      expect(result.detectedFaceCount).toBe(2);
    });

    it('should return zero counts for an empty shared space', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });

      const result = await sut.countPersonsBySpaceId(space.id, {});

      expect(result.total).toBe(0);
      expect(result.hidden).toBe(0);
      expect(result.detectedFaceCount).toBe(0);
    });

    it('should isolate people and faces to the selected shared space', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space: targetSpace } = await ctx.newSharedSpace({ createdById: user.id });
      const { space: otherSpace } = await ctx.newSharedSpace({ createdById: user.id });
      const { asset: targetAsset } = await ctx.newAsset({ ownerId: user.id, visibility: AssetVisibility.Timeline });
      const { asset: otherAsset } = await ctx.newAsset({ ownerId: user.id, visibility: AssetVisibility.Timeline });
      await ctx.newSharedSpaceAsset({ spaceId: targetSpace.id, assetId: targetAsset.id });
      await ctx.newSharedSpaceAsset({ spaceId: otherSpace.id, assetId: otherAsset.id });
      const { assetFace: targetFace } = await ctx.newAssetFace({ assetId: targetAsset.id });
      const { assetFace: otherFace } = await ctx.newAssetFace({ assetId: otherAsset.id });
      const targetPerson = await sut.createPerson({
        spaceId: targetSpace.id,
        name: 'Target',
        representativeFaceId: null,
      });
      const otherPerson = await sut.createPerson({ spaceId: otherSpace.id, name: 'Other', representativeFaceId: null });
      await sut.addPersonFaces(
        [
          { personId: targetPerson.id, assetFaceId: targetFace.id },
          { personId: otherPerson.id, assetFaceId: otherFace.id },
        ],
        { skipRecount: true },
      );

      const result = await sut.countPersonsBySpaceId(targetSpace.id, {});

      expect(result.total).toBe(1);
      expect(result.hidden).toBe(0);
      expect(result.detectedFaceCount).toBe(1);
    });

    it('should count direct and linked-library asset faces in the selected space', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      const { library } = await ctx.newLibrary({ ownerId: user.id });
      await ctx.newSharedSpaceLibrary({ spaceId: space.id, libraryId: library.id, addedById: user.id });
      const { asset: directAsset } = await ctx.newAsset({ ownerId: user.id, visibility: AssetVisibility.Timeline });
      const { asset: linkedAsset } = await ctx.newAsset({
        ownerId: user.id,
        libraryId: library.id,
        visibility: AssetVisibility.Archive,
      });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: directAsset.id });
      const { assetFace: directFace } = await ctx.newAssetFace({ assetId: directAsset.id });
      const { assetFace: linkedFace } = await ctx.newAssetFace({ assetId: linkedAsset.id });
      const person = await sut.createPerson({ spaceId: space.id, name: 'Alice', representativeFaceId: null });
      await sut.addPersonFaces(
        [
          { personId: person.id, assetFaceId: directFace.id },
          { personId: person.id, assetFaceId: linkedFace.id },
        ],
        { skipRecount: true },
      );

      const result = await sut.countPersonsBySpaceId(space.id, {});

      expect(result.total).toBe(1);
      expect(result.hidden).toBe(0);
      expect(result.detectedFaceCount).toBe(2);
    });

    it('should count one identity person and two faces from multiple space assets', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      const { asset: firstAsset } = await ctx.newAsset({ ownerId: user.id, visibility: AssetVisibility.Timeline });
      const { asset: secondAsset } = await ctx.newAsset({ ownerId: user.id, visibility: AssetVisibility.Timeline });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: firstAsset.id });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: secondAsset.id });
      const { assetFace: firstFace } = await ctx.newAssetFace({ assetId: firstAsset.id });
      const { assetFace: secondFace } = await ctx.newAssetFace({ assetId: secondAsset.id });
      const identity = await ctx.database
        .insertInto('face_identity')
        .values({ representativeFaceId: firstFace.id })
        .returningAll()
        .executeTakeFirstOrThrow();
      const person = await sut.createPerson({
        spaceId: space.id,
        name: 'Alice',
        representativeFaceId: firstFace.id,
        identityId: identity.id,
      });
      await sut.addPersonFaces(
        [
          { personId: person.id, assetFaceId: firstFace.id },
          { personId: person.id, assetFaceId: secondFace.id },
        ],
        { skipRecount: true },
      );

      const result = await sut.countPersonsBySpaceId(space.id, {});

      expect(result.total).toBe(1);
      expect(result.hidden).toBe(0);
      expect(result.detectedFaceCount).toBe(2);
    });

    it('should count unnamed space persons only when they meet the minimum face count', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      const assets = await Promise.all(
        Array.from({ length: 6 }, () => ctx.newAsset({ ownerId: user.id, visibility: AssetVisibility.Timeline })),
      );
      for (const { asset } of assets) {
        await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id });
      }
      const faces = [];
      for (const { asset } of assets) {
        const { assetFace } = await ctx.newAssetFace({ assetId: asset.id });
        faces.push(assetFace);
      }
      const namedSingleFace = await sut.createPerson({
        spaceId: space.id,
        name: 'Named',
        representativeFaceId: faces[0].id,
      });
      const unnamedLowEvidence = await sut.createPerson({
        spaceId: space.id,
        name: '',
        representativeFaceId: faces[1].id,
      });
      const unnamedEnoughEvidence = await sut.createPerson({
        spaceId: space.id,
        name: '',
        representativeFaceId: faces[3].id,
      });
      await sut.addPersonFaces([
        { personId: namedSingleFace.id, assetFaceId: faces[0].id },
        { personId: unnamedLowEvidence.id, assetFaceId: faces[1].id },
        { personId: unnamedLowEvidence.id, assetFaceId: faces[2].id },
        { personId: unnamedEnoughEvidence.id, assetFaceId: faces[3].id },
        { personId: unnamedEnoughEvidence.id, assetFaceId: faces[4].id },
        { personId: unnamedEnoughEvidence.id, assetFaceId: faces[5].id },
      ]);

      const result = await sut.countPersonsBySpaceId(space.id, { minimumFaceCount: 3 });

      expect(result.total).toBe(2);
      expect(result.hidden).toBe(0);
      expect(result.detectedFaceCount).toBe(6);
    });

    it('should count a face reachable directly and through a linked library once', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      const { library } = await ctx.newLibrary({ ownerId: user.id });
      await ctx.newSharedSpaceLibrary({ spaceId: space.id, libraryId: library.id, addedById: user.id });
      const { asset } = await ctx.newAsset({
        ownerId: user.id,
        libraryId: library.id,
        visibility: AssetVisibility.Timeline,
      });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id });
      const { assetFace } = await ctx.newAssetFace({ assetId: asset.id });
      const person = await sut.createPerson({ spaceId: space.id, name: 'Alice', representativeFaceId: assetFace.id });
      await sut.addPersonFaces([{ personId: person.id, assetFaceId: assetFace.id }], { skipRecount: true });

      const result = await sut.countPersonsBySpaceId(space.id, {});

      expect(result.total).toBe(1);
      expect(result.hidden).toBe(0);
      expect(result.detectedFaceCount).toBe(1);
    });

    it('should exclude invalid assets and non-visible or deleted face rows from detected face count', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      const assets = await Promise.all([
        ctx.newAsset({ ownerId: user.id, visibility: AssetVisibility.Timeline }),
        ctx.newAsset({ ownerId: user.id, deletedAt: new Date(), visibility: AssetVisibility.Timeline }),
        ctx.newAsset({ ownerId: user.id, isOffline: true, visibility: AssetVisibility.Timeline }),
        ctx.newAsset({ ownerId: user.id, visibility: AssetVisibility.Locked }),
        ctx.newAsset({ ownerId: user.id, visibility: AssetVisibility.Timeline }),
        ctx.newAsset({ ownerId: user.id, visibility: AssetVisibility.Timeline }),
      ]);
      for (const { asset } of assets) {
        await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id });
      }
      const { assetFace: validFace } = await ctx.newAssetFace({ assetId: assets[0].asset.id });
      await ctx.newAssetFace({ assetId: assets[1].asset.id });
      await ctx.newAssetFace({ assetId: assets[2].asset.id });
      await ctx.newAssetFace({ assetId: assets[3].asset.id });
      await ctx.newAssetFace({ assetId: assets[4].asset.id, isVisible: false });
      const { assetFace: deletedFace } = await ctx.newAssetFace({ assetId: assets[5].asset.id });
      await ctx.database
        .updateTable('asset_face')
        .set({ deletedAt: new Date() })
        .where('id', '=', deletedFace.id)
        .execute();
      const person = await sut.createPerson({ spaceId: space.id, name: 'Alice', representativeFaceId: validFace.id });
      await sut.addPersonFaces([{ personId: person.id, assetFaceId: validFace.id }], { skipRecount: true });

      const result = await sut.countPersonsBySpaceId(space.id, {});

      expect(result.total).toBe(1);
      expect(result.hidden).toBe(0);
      expect(result.detectedFaceCount).toBe(1);
    });

    it('should count only assigned matching-person faces for a name filter', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      const { asset } = await ctx.newAsset({ ownerId: user.id, visibility: AssetVisibility.Timeline });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id });
      const { assetFace: aliceFace } = await ctx.newAssetFace({ assetId: asset.id });
      const { assetFace: bobFace } = await ctx.newAssetFace({ assetId: asset.id });
      await ctx.newAssetFace({ assetId: asset.id });
      const alice = await sut.createPerson({ spaceId: space.id, name: 'Alice', representativeFaceId: aliceFace.id });
      const bob = await sut.createPerson({ spaceId: space.id, name: 'Bob', representativeFaceId: bobFace.id });
      await sut.addPersonFaces(
        [
          { personId: alice.id, assetFaceId: aliceFace.id },
          { personId: bob.id, assetFaceId: bobFace.id },
        ],
        { skipRecount: true },
      );

      const result = await sut.countPersonsBySpaceId(space.id, { name: 'Ali' });

      expect(result.total).toBe(1);
      expect(result.hidden).toBe(0);
      expect(result.detectedFaceCount).toBe(1);
    });

    it('should count assigned and unassigned faces on assets matching a taken-date filter', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      const { asset: matchingAsset } = await ctx.newAsset({
        ownerId: user.id,
        visibility: AssetVisibility.Timeline,
        fileCreatedAt: new Date('2024-03-15T12:00:00.000Z'),
        localDateTime: new Date('2024-03-15T12:00:00.000Z'),
      });
      const { asset: nonMatchingAsset } = await ctx.newAsset({
        ownerId: user.id,
        visibility: AssetVisibility.Timeline,
        fileCreatedAt: new Date('2024-04-15T12:00:00.000Z'),
        localDateTime: new Date('2024-04-15T12:00:00.000Z'),
      });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: matchingAsset.id });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: nonMatchingAsset.id });
      const { assetFace: assignedFace } = await ctx.newAssetFace({ assetId: matchingAsset.id });
      await ctx.newAssetFace({ assetId: matchingAsset.id });
      const { assetFace: nonMatchingFace } = await ctx.newAssetFace({ assetId: nonMatchingAsset.id });
      const person = await sut.createPerson({
        spaceId: space.id,
        name: 'Alice',
        representativeFaceId: assignedFace.id,
      });
      await sut.addPersonFaces(
        [
          { personId: person.id, assetFaceId: assignedFace.id },
          { personId: person.id, assetFaceId: nonMatchingFace.id },
        ],
        { skipRecount: true },
      );

      const result = await sut.countPersonsBySpaceId(space.id, {
        takenAfter: new Date('2024-03-01T00:00:00.000Z'),
        takenBefore: new Date('2024-04-01T00:00:00.000Z'),
      });

      expect(result.total).toBe(1);
      expect(result.hidden).toBe(0);
      expect(result.detectedFaceCount).toBe(2);
    });

    // countPersonsBySpaceId type filter — the count arm's raw-SQL twin of the getPersonsBySpaceId
    // type-filter tests above (S1-S17). Mirrors #1065: the header count must never disagree with
    // the grid it sits above. tsc cannot see inside these sql`` templates, so these tests are the
    // only gate on the predicates.
    describe('type filter', () => {
      it('reports a total matching the length of the filtered list for type person (S18)', async () => {
        // Fixture precondition: every space person here has a distinct or NULL identityId (none is
        // set), so the count arm's COALESCE(identityId, id) collapse is a no-op and the two arms
        // are directly comparable.
        const { ctx, sut } = setup();
        const { user } = await ctx.newUser();
        const { space } = await ctx.newSharedSpace({ createdById: user.id });
        const { asset } = await ctx.newAsset({ ownerId: user.id, visibility: AssetVisibility.Timeline });
        await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id });

        await seedSpacePerson(ctx, sut, { spaceId: space.id, assetIds: [asset.id], type: 'person', name: 'Alice' });
        await seedSpacePerson(ctx, sut, { spaceId: space.id, assetIds: [asset.id], type: 'person', name: 'Bob' });
        await seedSpacePerson(ctx, sut, {
          spaceId: space.id,
          assetIds: [asset.id],
          type: 'pet',
          name: 'Rex',
          embedded: true,
        });

        const list = await sut.getPersonsBySpaceId(space.id, { petsEnabled: true, type: 'person' });
        const counts = await sut.countPersonsBySpaceId(space.id, { petsEnabled: true, type: 'person' });

        expect(counts.total).toBe(list.length);
      });

      it('reports a total matching the length of the filtered list for type pet (S19)', async () => {
        // Fixture precondition: every space person here has a distinct or NULL identityId (none is
        // set), so the count arm's COALESCE(identityId, id) collapse is a no-op and the two arms
        // are directly comparable.
        const { ctx, sut } = setup();
        const { user } = await ctx.newUser();
        const { space } = await ctx.newSharedSpace({ createdById: user.id });
        const { asset } = await ctx.newAsset({ ownerId: user.id, visibility: AssetVisibility.Timeline });
        await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id });

        await seedSpacePerson(ctx, sut, { spaceId: space.id, assetIds: [asset.id], type: 'person', name: 'Alice' });
        await seedSpacePerson(ctx, sut, {
          spaceId: space.id,
          assetIds: [asset.id],
          type: 'pet',
          name: 'Rex',
          embedded: true,
        });
        await seedSpacePerson(ctx, sut, {
          spaceId: space.id,
          assetIds: [asset.id],
          type: 'pet',
          name: 'Fido',
          embedded: true,
        });

        const list = await sut.getPersonsBySpaceId(space.id, { petsEnabled: true, type: 'pet' });
        const counts = await sut.countPersonsBySpaceId(space.id, { petsEnabled: true, type: 'pet' });

        expect(counts.total).toBe(list.length);
      });

      it('scopes hidden to the type filter (S20)', async () => {
        const { ctx, sut } = setup();
        const { user } = await ctx.newUser();
        const { space } = await ctx.newSharedSpace({ createdById: user.id });
        const { asset } = await ctx.newAsset({ ownerId: user.id, visibility: AssetVisibility.Timeline });
        await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id });

        // A hidden human co-exists so the assertion proves the type filter actually narrows
        // `hidden`, rather than `hidden` happening to be 1 regardless of type.
        await seedSpacePerson(ctx, sut, {
          spaceId: space.id,
          assetIds: [asset.id],
          type: 'person',
          name: 'Hidden Alice',
          isHidden: true,
        });
        await seedSpacePerson(ctx, sut, {
          spaceId: space.id,
          assetIds: [asset.id],
          type: 'person',
          name: 'Visible Bob',
        });
        await seedSpacePerson(ctx, sut, {
          spaceId: space.id,
          assetIds: [asset.id],
          type: 'pet',
          name: 'Hidden Rex',
          embedded: true,
          isHidden: true,
        });
        await seedSpacePerson(ctx, sut, {
          spaceId: space.id,
          assetIds: [asset.id],
          type: 'pet',
          name: 'Visible Fido',
          embedded: true,
        });

        const counts = await sut.countPersonsBySpaceId(space.id, { petsEnabled: true, type: 'pet' });

        expect(counts.total).toBe(2);
        expect(counts.hidden).toBe(1);
      });

      it('excludes a species bucket from the count under type pet (S21)', async () => {
        const { ctx, sut } = setup();
        const { user } = await ctx.newUser();
        const { space } = await ctx.newSharedSpace({ createdById: user.id });
        const { asset } = await ctx.newAsset({ ownerId: user.id, visibility: AssetVisibility.Timeline });
        await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id });

        await seedSpacePerson(ctx, sut, { spaceId: space.id, assetIds: [asset.id], type: 'pet', name: 'bird' });
        await seedSpacePerson(ctx, sut, {
          spaceId: space.id,
          assetIds: [asset.id],
          type: 'pet',
          name: 'Rex',
          embedded: true,
        });

        const list = await sut.getPersonsBySpaceId(space.id, { petsEnabled: true, type: 'pet' });
        const counts = await sut.countPersonsBySpaceId(space.id, { petsEnabled: true, type: 'pet' });

        expect(counts.total).toBe(list.length);
        expect(counts.total).toBe(1);
      });

      it('applies the minimumFaces waiver under type pet (S22)', async () => {
        const { ctx, sut } = setup();
        const { user } = await ctx.newUser();
        const { space } = await ctx.newSharedSpace({ createdById: user.id });
        const { asset } = await ctx.newAsset({ ownerId: user.id, visibility: AssetVisibility.Timeline });
        await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id });

        await seedSpacePerson(ctx, sut, {
          spaceId: space.id,
          assetIds: [asset.id],
          type: 'pet',
          name: '',
          embedded: true,
          assetCount: 1,
        });

        const list = await sut.getPersonsBySpaceId(space.id, {
          petsEnabled: true,
          type: 'pet',
          minimumFaceCount: 3,
        });
        const counts = await sut.countPersonsBySpaceId(space.id, {
          petsEnabled: true,
          type: 'pet',
          minimumFaceCount: 3,
        });

        expect(counts.total).toBe(list.length);
        expect(counts.total).toBe(1);
      });

      // Kind B guard: the waiver above is Pets-view-only (mirrors S8) — proven meaningful by
      // temporarily removing the `options.type === 'pet'` condition from minimumPersonFilter (S23).
      it('does not waive minimumFaces on the unfiltered list (S23)', async () => {
        const { ctx, sut } = setup();
        const { user } = await ctx.newUser();
        const { space } = await ctx.newSharedSpace({ createdById: user.id });
        const { asset } = await ctx.newAsset({ ownerId: user.id, visibility: AssetVisibility.Timeline });
        await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id });

        await seedSpacePerson(ctx, sut, {
          spaceId: space.id,
          assetIds: [asset.id],
          type: 'pet',
          name: '',
          embedded: true,
          assetCount: 1,
        });

        const counts = await sut.countPersonsBySpaceId(space.id, { petsEnabled: true, minimumFaceCount: 3 });

        expect(counts.total).toBe(0);
      });

      it('leaves detectedFaceCount unchanged by the type filter (S24)', async () => {
        // detectedFaceCount is computed from `face_counts`, which reads `assignedPersonFaceFilter`
        // (Trap #1) rather than `person_rows`. Force the `hasAssignedPersonFaceFilter` branch (via
        // `named: true`) so a regression that mistakenly splices typePersonFilter/petIndividualFilter
        // into assignedPersonFaceFilter, instead of person_rows only, would show up here.
        const { ctx, sut } = setup();
        const { user } = await ctx.newUser();
        const { space } = await ctx.newSharedSpace({ createdById: user.id });
        const { asset } = await ctx.newAsset({ ownerId: user.id, visibility: AssetVisibility.Timeline });
        await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id });

        await seedSpacePerson(ctx, sut, { spaceId: space.id, assetIds: [asset.id], type: 'person', name: 'Alice' });
        await seedSpacePerson(ctx, sut, {
          spaceId: space.id,
          assetIds: [asset.id],
          type: 'pet',
          name: 'Rex',
          embedded: true,
        });

        const unfiltered = await sut.countPersonsBySpaceId(space.id, { petsEnabled: true, named: true });
        const filtered = await sut.countPersonsBySpaceId(space.id, { petsEnabled: true, named: true, type: 'pet' });

        expect(filtered.detectedFaceCount).toBe(unfiltered.detectedFaceCount);
      });

      it('counts zero when petsEnabled is false and type is pet (S25)', async () => {
        // A human co-exists so this proves the AND: petsEnabled's existing `type != 'pet'` guard
        // alone already excludes the pet — only the new type='pet' predicate additionally excludes
        // the human, which is what makes the total zero rather than 1 (design doc's "empty, not
        // everything").
        const { ctx, sut } = setup();
        const { user } = await ctx.newUser();
        const { space } = await ctx.newSharedSpace({ createdById: user.id });
        const { asset } = await ctx.newAsset({ ownerId: user.id, visibility: AssetVisibility.Timeline });
        await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id });

        await seedSpacePerson(ctx, sut, { spaceId: space.id, assetIds: [asset.id], type: 'person', name: 'Alice' });
        await seedSpacePerson(ctx, sut, {
          spaceId: space.id,
          assetIds: [asset.id],
          type: 'pet',
          name: 'Rex',
          embedded: true,
        });

        const counts = await sut.countPersonsBySpaceId(space.id, { petsEnabled: false, type: 'pet' });

        expect(counts.total).toBe(0);
      });

      it('keeps counting an identity-linked pet as one despite two qualifying faces under the type filter (S33)', async () => {
        // Design intent (S33): "two same-identity pet rows still collapse to one counted person
        // under a filter." Literally two `shared_space_person` rows sharing a non-null identityId
        // in the SAME space is impossible here: `shared_space_person_spaceId_identityId_key` is a
        // real unique index on (spaceId, identityId) WHERE identityId IS NOT NULL (verified against
        // Postgres directly — a second insert throws `23505 duplicate key value`). The reachable
        // equivalent is one identity-linked shared_space_person row backed by two qualifying faces
        // (both carrying pet_search rows): person_rows' COALESCE(identityId, id) grouping must still
        // yield exactly one counted person for it, and the type/pet-individual predicates must not
        // fan that single row out via a join instead of the EXISTS clauses Step 3 uses. A co-existing
        // human proves the type filter is actually doing the excluding, not petsEnabled alone.
        const { ctx, sut } = setup();
        const { user } = await ctx.newUser();
        const { space } = await ctx.newSharedSpace({ createdById: user.id });
        const { asset: assetA } = await ctx.newAsset({ ownerId: user.id, visibility: AssetVisibility.Timeline });
        const { asset: assetB } = await ctx.newAsset({ ownerId: user.id, visibility: AssetVisibility.Timeline });
        await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: assetA.id });
        await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: assetB.id });

        await seedSpacePerson(ctx, sut, { spaceId: space.id, assetIds: [assetA.id], type: 'person', name: 'Alice' });

        const { assetFace: firstFace } = await ctx.newAssetFace({ assetId: assetA.id });
        const { assetFace: secondFace } = await ctx.newAssetFace({ assetId: assetB.id });
        const identity = await ctx.database
          .insertInto('face_identity')
          .values({ type: 'pet' })
          .returningAll()
          .executeTakeFirstOrThrow();
        const pet = await sut.createPerson({
          spaceId: space.id,
          name: 'Rex',
          type: 'pet',
          identityId: identity.id,
          representativeFaceId: null,
        });
        await sut.addPersonFaces(
          [
            { personId: pet.id, assetFaceId: firstFace.id },
            { personId: pet.id, assetFaceId: secondFace.id },
          ],
          { skipRecount: true },
        );
        await ctx.database
          .insertInto('pet_search')
          .values([
            { faceId: firstFace.id, embedding: newEmbedding() },
            { faceId: secondFace.id, embedding: newEmbedding() },
          ])
          .execute();

        const counts = await sut.countPersonsBySpaceId(space.id, { petsEnabled: true, type: 'pet' });

        expect(counts.total).toBe(1);
      });
    });
  });

  describe('getSpacePersonStatistics', () => {
    it('counts direct shared-space assets and visible faces for the selected person', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      const person = await sut.createPerson({ spaceId: space.id, name: 'Alice', representativeFaceId: null });
      const { asset } = await ctx.newAsset({ ownerId: user.id, visibility: AssetVisibility.Timeline });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id, addedById: user.id });
      const { assetFace: firstFace } = await ctx.newAssetFace({ assetId: asset.id });
      const { assetFace: secondFace } = await ctx.newAssetFace({ assetId: asset.id });
      await sut.addPersonFaces(
        [
          { personId: person.id, assetFaceId: firstFace.id },
          { personId: person.id, assetFaceId: secondFace.id },
        ],
        { skipRecount: true },
      );

      await expect(sut.getSpacePersonStatistics(space.id, person.id)).resolves.toEqual({ assets: 1, faces: 2 });
    });

    it('counts linked-library assets only when the library is linked to the selected space', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      const { space: otherSpace } = await ctx.newSharedSpace({ createdById: user.id });
      const { library } = await ctx.newLibrary({ ownerId: user.id });
      await ctx.newSharedSpaceLibrary({ spaceId: space.id, libraryId: library.id, addedById: user.id });

      const person = await sut.createPerson({ spaceId: space.id, name: 'Alice', representativeFaceId: null });
      const { asset: linkedAsset } = await ctx.newAsset({
        ownerId: user.id,
        libraryId: library.id,
        visibility: AssetVisibility.Timeline,
      });
      const { assetFace: linkedFace } = await ctx.newAssetFace({ assetId: linkedAsset.id });
      await sut.addPersonFaces([{ personId: person.id, assetFaceId: linkedFace.id }], { skipRecount: true });

      await expect(sut.getSpacePersonStatistics(space.id, person.id)).resolves.toEqual({ assets: 1, faces: 1 });
      await expect(sut.getSpacePersonStatistics(otherSpace.id, person.id)).resolves.toEqual({ assets: 0, faces: 0 });
    });

    it('counts a selected-space face once when it is reachable directly and through a linked library', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      const { library } = await ctx.newLibrary({ ownerId: user.id });
      await ctx.newSharedSpaceLibrary({ spaceId: space.id, libraryId: library.id, addedById: user.id });
      const { asset } = await ctx.newAsset({
        ownerId: user.id,
        libraryId: library.id,
        visibility: AssetVisibility.Timeline,
      });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id, addedById: user.id });
      const { assetFace } = await ctx.newAssetFace({ assetId: asset.id });
      const person = await sut.createPerson({ spaceId: space.id, name: 'Alice', representativeFaceId: assetFace.id });
      await sut.addPersonFaces([{ personId: person.id, assetFaceId: assetFace.id }], { skipRecount: true });

      await expect(sut.getSpacePersonStatistics(space.id, person.id)).resolves.toEqual({ assets: 1, faces: 1 });
    });

    it('does not count identity-linked faces that are not assigned to the selected space person', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      const identity = await ctx.database
        .insertInto('face_identity')
        .values({ type: 'person' })
        .returningAll()
        .executeTakeFirstOrThrow();
      const person = await ctx.database
        .insertInto('shared_space_person')
        .values({ spaceId: space.id, identityId: identity.id, name: 'Alice', type: 'person' })
        .returningAll()
        .executeTakeFirstOrThrow();

      const { asset: assignedAsset } = await ctx.newAsset({ ownerId: user.id, visibility: AssetVisibility.Timeline });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: assignedAsset.id, addedById: user.id });
      const { assetFace: assignedFace } = await ctx.newAssetFace({ assetId: assignedAsset.id });
      await sut.addPersonFaces([{ personId: person.id, assetFaceId: assignedFace.id }], { skipRecount: true });

      const { asset: identityOnlyAsset } = await ctx.newAsset({
        ownerId: user.id,
        visibility: AssetVisibility.Timeline,
      });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: identityOnlyAsset.id, addedById: user.id });
      const { assetFace: identityOnlyFace } = await ctx.newAssetFace({ assetId: identityOnlyAsset.id });
      await ctx.database
        .insertInto('face_identity_face')
        .values({ identityId: identity.id, assetFaceId: identityOnlyFace.id, source: 'shared-space-evidence' })
        .execute();

      await expect(sut.getSpacePersonStatistics(space.id, person.id)).resolves.toEqual({ assets: 1, faces: 1 });
    });

    it('keeps space person detail statistics stable across asset and face materialization order', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      const { asset: assetBeforePerson } = await ctx.newAsset({
        ownerId: user.id,
        visibility: AssetVisibility.Timeline,
      });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: assetBeforePerson.id, addedById: user.id });
      const { assetFace: faceBeforePerson } = await ctx.newAssetFace({ assetId: assetBeforePerson.id });
      const personCreatedAfterAsset = await sut.createPerson({
        spaceId: space.id,
        name: 'After Asset',
        representativeFaceId: faceBeforePerson.id,
      });
      await sut.addPersonFaces([{ personId: personCreatedAfterAsset.id, assetFaceId: faceBeforePerson.id }], {
        skipRecount: true,
      });

      const personCreatedBeforeAsset = await sut.createPerson({
        spaceId: space.id,
        name: 'Before Asset',
        representativeFaceId: null,
      });
      const { asset: assetAfterPerson } = await ctx.newAsset({
        ownerId: user.id,
        visibility: AssetVisibility.Timeline,
      });
      const { assetFace: faceAfterPerson } = await ctx.newAssetFace({ assetId: assetAfterPerson.id });
      await sut.addPersonFaces([{ personId: personCreatedBeforeAsset.id, assetFaceId: faceAfterPerson.id }], {
        skipRecount: true,
      });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: assetAfterPerson.id, addedById: user.id });

      await expect(sut.getSpacePersonStatistics(space.id, personCreatedAfterAsset.id)).resolves.toEqual({
        assets: 1,
        faces: 1,
      });
      await expect(sut.getSpacePersonStatistics(space.id, personCreatedBeforeAsset.id)).resolves.toEqual({
        assets: 1,
        faces: 1,
      });
    });
  });

  describe('selected-space face assignment repair helpers', () => {
    it('reads only assignments for the selected space and face', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      const { space: otherSpace } = await ctx.newSharedSpace({ createdById: user.id });
      const { asset } = await ctx.newAsset({ ownerId: user.id, visibility: AssetVisibility.Timeline });
      const { assetFace } = await ctx.newAssetFace({ assetId: asset.id });
      const { assetFace: otherFace } = await ctx.newAssetFace({ assetId: asset.id });
      const target = await sut.createPerson({
        spaceId: space.id,
        identityId: null,
        name: '',
        representativeFaceId: null,
      });
      const sameSpaceSecond = await sut.createPerson({
        spaceId: space.id,
        identityId: null,
        name: '',
        representativeFaceId: null,
        type: 'pet',
      });
      const sameSpaceOtherFace = await sut.createPerson({
        spaceId: space.id,
        identityId: null,
        name: '',
        representativeFaceId: null,
      });
      const other = await sut.createPerson({
        spaceId: otherSpace.id,
        identityId: null,
        name: '',
        representativeFaceId: null,
      });
      await sut.addPersonFaces(
        [
          { personId: target.id, assetFaceId: assetFace.id },
          { personId: sameSpaceSecond.id, assetFaceId: assetFace.id },
          { personId: sameSpaceOtherFace.id, assetFaceId: otherFace.id },
          { personId: other.id, assetFaceId: assetFace.id },
        ],
        { skipRecount: true },
      );

      const expected = [
        { personId: target.id, identityId: null, type: 'person' },
        { personId: sameSpaceSecond.id, identityId: null, type: 'pet' },
      ].toSorted((left, right) => left.personId.localeCompare(right.personId));
      await expect(sut.getPersonFaceAssignmentsForSpace(assetFace.id, space.id)).resolves.toEqual(expected);
    });

    it('removes only selected-space assignments for one face and returns affected people', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      const { space: otherSpace } = await ctx.newSharedSpace({ createdById: user.id });
      const { asset } = await ctx.newAsset({ ownerId: user.id, visibility: AssetVisibility.Timeline });
      const { assetFace } = await ctx.newAssetFace({ assetId: asset.id });
      const { assetFace: otherFace } = await ctx.newAssetFace({ assetId: asset.id });
      const selectedPerson = await sut.createPerson({ spaceId: space.id, name: '', representativeFaceId: null });
      const sameSpaceOtherFacePerson = await sut.createPerson({
        spaceId: space.id,
        name: '',
        representativeFaceId: null,
      });
      const otherSpacePerson = await sut.createPerson({ spaceId: otherSpace.id, name: '', representativeFaceId: null });
      await sut.addPersonFaces(
        [
          { personId: selectedPerson.id, assetFaceId: assetFace.id },
          { personId: sameSpaceOtherFacePerson.id, assetFaceId: otherFace.id },
          { personId: otherSpacePerson.id, assetFaceId: assetFace.id },
        ],
        { skipRecount: true },
      );

      await expect(sut.removePersonFaceAssignmentsForSpaceFace(space.id, assetFace.id)).resolves.toEqual([
        selectedPerson.id,
      ]);
      await expect(sut.getPersonFaceAssignmentsForSpace(assetFace.id, space.id)).resolves.toEqual([]);
      await expect(sut.getPersonFaceAssignmentsForSpace(otherFace.id, space.id)).resolves.toEqual([
        { personId: sameSpaceOtherFacePerson.id, identityId: null, type: 'person' },
      ]);
      await expect(sut.getPersonFaceAssignmentsForSpace(assetFace.id, otherSpace.id)).resolves.toEqual([
        { personId: otherSpacePerson.id, identityId: null, type: 'person' },
      ]);
    });

    it('deletes only orphaned people from the provided selected-space person ids', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      const { space: otherSpace } = await ctx.newSharedSpace({ createdById: user.id });
      const { asset } = await ctx.newAsset({ ownerId: user.id, visibility: AssetVisibility.Timeline });
      const { assetFace } = await ctx.newAssetFace({ assetId: asset.id });
      const orphan = await sut.createPerson({ spaceId: space.id, name: '', representativeFaceId: null });
      const nonOrphan = await sut.createPerson({ spaceId: space.id, name: '', representativeFaceId: null });
      const otherSpaceOrphan = await sut.createPerson({ spaceId: otherSpace.id, name: '', representativeFaceId: null });
      await sut.addPersonFaces([{ personId: nonOrphan.id, assetFaceId: assetFace.id }], { skipRecount: true });

      await sut.deleteOrphanedPersonsByIds(space.id, [orphan.id, nonOrphan.id, otherSpaceOrphan.id]);

      await expect(sut.getPersonById(orphan.id)).resolves.toBeUndefined();
      await expect(sut.getPersonById(nonOrphan.id)).resolves.toBeDefined();
      await expect(sut.getPersonById(otherSpaceOrphan.id)).resolves.toBeDefined();
    });

    it('does not delete people when deleting orphaned people with an empty id list', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      const orphan = await sut.createPerson({ spaceId: space.id, name: '', representativeFaceId: null });

      await sut.deleteOrphanedPersonsByIds(space.id, []);

      await expect(sut.getPersonById(orphan.id)).resolves.toBeDefined();
    });
  });

  describe('getPeopleFaceStatisticsBySpaceId', () => {
    it('getPeopleFaceStatisticsBySpaceId counts one identity across multiple linked libraries once', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      const { library: library1 } = await ctx.newLibrary({ ownerId: user.id });
      const { library: library2 } = await ctx.newLibrary({ ownerId: user.id });
      await ctx.newSharedSpaceLibrary({ spaceId: space.id, libraryId: library1.id, addedById: user.id });
      await ctx.newSharedSpaceLibrary({ spaceId: space.id, libraryId: library2.id, addedById: user.id });

      const first = await createIdentityBackedFace(ctx, { ownerId: user.id, libraryId: library1.id, name: 'Alice' });
      const second = await createIdentityBackedFace(ctx, {
        ownerId: user.id,
        libraryId: library2.id,
        personId: first.person.personGroupId,
        identityId: first.identityId,
      });
      const spacePerson = await createSpaceIdentityPerson(sut, {
        spaceId: space.id,
        identityId: first.identityId,
        representativeFaceId: first.assetFace.id,
        name: 'Alice',
      });
      await sut.addPersonFaces(
        [
          { personId: spacePerson.id, assetFaceId: first.assetFace.id },
          { personId: spacePerson.id, assetFaceId: second.assetFace.id },
        ],
        { skipRecount: true },
      );
      await sut.recountPersons([spacePerson.id]);

      expectStats(await sut.getPeopleFaceStatisticsBySpaceId(space.id, { minimumFaceCount: 1 }), {
        detectedFaceCount: 2,
        assignedVisibleFaceCount: 2,
        namedVisiblePersonCount: 1,
        assignedHiddenFaceCount: 0,
        unassignedFaceCount: 0,
      });
    });

    it('getPeopleFaceStatisticsBySpaceId preserves assigned and unassigned buckets across multiple linked libraries', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      const { library: library1 } = await ctx.newLibrary({ ownerId: user.id });
      const { library: library2 } = await ctx.newLibrary({ ownerId: user.id });
      await ctx.newSharedSpaceLibrary({ spaceId: space.id, libraryId: library1.id, addedById: user.id });
      await ctx.newSharedSpaceLibrary({ spaceId: space.id, libraryId: library2.id, addedById: user.id });

      const visible = await createIdentityBackedFace(ctx, {
        ownerId: user.id,
        libraryId: library1.id,
        name: 'Visible',
      });
      const visibleSecondLibrary = await createIdentityBackedFace(ctx, {
        ownerId: user.id,
        libraryId: library2.id,
        personId: visible.person.personGroupId,
        identityId: visible.identityId,
      });
      const hidden = await createIdentityBackedFace(ctx, { ownerId: user.id, libraryId: library2.id, name: 'Hidden' });
      const { asset: unassignedAsset } = await ctx.newAsset({
        ownerId: user.id,
        libraryId: library2.id,
        visibility: AssetVisibility.Timeline,
      });
      await ctx.newAssetFace({ assetId: unassignedAsset.id });

      const visibleSpacePerson = await createSpaceIdentityPerson(sut, {
        spaceId: space.id,
        identityId: visible.identityId,
        representativeFaceId: visible.assetFace.id,
        name: 'Visible',
      });
      const hiddenSpacePerson = await createSpaceIdentityPerson(sut, {
        spaceId: space.id,
        identityId: hidden.identityId,
        representativeFaceId: hidden.assetFace.id,
        name: 'Hidden',
        isHidden: true,
      });
      await sut.addPersonFaces(
        [
          { personId: visibleSpacePerson.id, assetFaceId: visible.assetFace.id },
          { personId: visibleSpacePerson.id, assetFaceId: visibleSecondLibrary.assetFace.id },
          { personId: hiddenSpacePerson.id, assetFaceId: hidden.assetFace.id },
        ],
        { skipRecount: true },
      );
      await sut.recountPersons([visibleSpacePerson.id, hiddenSpacePerson.id]);

      const result = await sut.getPeopleFaceStatisticsBySpaceId(space.id, { minimumFaceCount: 1 });

      expectStats(result, {
        detectedFaceCount: 4,
        assignedVisibleFaceCount: 2,
        namedVisiblePersonCount: 1,
        assignedHiddenFaceCount: 1,
        unassignedFaceCount: 1,
      });
      expect(result.assignedVisibleFaceCount + result.assignedHiddenFaceCount + result.unassignedFaceCount).toBe(
        result.detectedFaceCount,
      );
    });

    it('getPeopleFaceStatisticsBySpaceId splits selected-space faces into visible, hidden, and unassigned buckets', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      const { asset } = await ctx.newAsset({ ownerId: user.id, visibility: AssetVisibility.Timeline });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id });
      const { assetFace: visibleFace } = await ctx.newAssetFace({ assetId: asset.id });
      const { assetFace: hiddenFace } = await ctx.newAssetFace({ assetId: asset.id });
      await ctx.newAssetFace({ assetId: asset.id });
      const visiblePerson = await sut.createPerson({ spaceId: space.id, name: 'Alice', representativeFaceId: null });
      const hiddenPerson = await sut.createPerson({
        spaceId: space.id,
        name: 'Bob',
        isHidden: true,
        representativeFaceId: null,
      });
      await sut.addPersonFaces(
        [
          { personId: visiblePerson.id, assetFaceId: visibleFace.id },
          { personId: hiddenPerson.id, assetFaceId: hiddenFace.id },
        ],
        { skipRecount: true },
      );

      const result = await sut.getPeopleFaceStatisticsBySpaceId(space.id, {});
      const overview = await sut.countPersonsBySpaceId(space.id, {});

      expect(result.detectedFaceCount).toBe(overview.detectedFaceCount);
      expectStats(result, {
        detectedFaceCount: 3,
        assignedVisibleFaceCount: 1,
        assignedHiddenFaceCount: 1,
        unassignedFaceCount: 1,
      });
      expect(result.assignedVisibleFaceCount + result.assignedHiddenFaceCount + result.unassignedFaceCount).toBe(
        result.detectedFaceCount,
      );
    });

    it('getPeopleFaceStatisticsBySpaceId returns zeroes for an empty shared space', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });

      expectStats(await sut.getPeopleFaceStatisticsBySpaceId(space.id, {}), {
        detectedFaceCount: 0,
        assignedVisibleFaceCount: 0,
        assignedHiddenFaceCount: 0,
        unassignedFaceCount: 0,
      });
    });

    it('getPeopleFaceStatisticsBySpaceId isolates detailed counts to the selected shared space', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      const { space: otherSpace } = await ctx.newSharedSpace({ createdById: user.id });
      const { asset } = await ctx.newAsset({ ownerId: user.id, visibility: AssetVisibility.Timeline });
      const { asset: otherAsset } = await ctx.newAsset({ ownerId: user.id, visibility: AssetVisibility.Timeline });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id });
      await ctx.newSharedSpaceAsset({ spaceId: otherSpace.id, assetId: otherAsset.id });
      const { assetFace } = await ctx.newAssetFace({ assetId: asset.id });
      const { assetFace: otherFace } = await ctx.newAssetFace({ assetId: otherAsset.id });
      const person = await sut.createPerson({ spaceId: space.id, name: 'Target', representativeFaceId: null });
      const otherPerson = await sut.createPerson({ spaceId: otherSpace.id, name: 'Other', representativeFaceId: null });
      await sut.addPersonFaces(
        [
          { personId: person.id, assetFaceId: assetFace.id },
          { personId: otherPerson.id, assetFaceId: otherFace.id },
        ],
        { skipRecount: true },
      );

      expectStats(await sut.getPeopleFaceStatisticsBySpaceId(space.id, {}), {
        detectedFaceCount: 1,
        assignedVisibleFaceCount: 1,
        assignedHiddenFaceCount: 0,
        unassignedFaceCount: 0,
      });
    });

    it('getPeopleFaceStatisticsBySpaceId counts direct and linked-library faces once in selected space', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      const { library } = await ctx.newLibrary({ ownerId: user.id });
      await ctx.newSharedSpaceLibrary({ spaceId: space.id, libraryId: library.id, addedById: user.id });
      const { asset: directAsset } = await ctx.newAsset({ ownerId: user.id, visibility: AssetVisibility.Timeline });
      const { asset: linkedAsset } = await ctx.newAsset({
        ownerId: user.id,
        libraryId: library.id,
        visibility: AssetVisibility.Archive,
      });
      const { asset: duplicateAsset } = await ctx.newAsset({
        ownerId: user.id,
        libraryId: library.id,
        visibility: AssetVisibility.Timeline,
      });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: directAsset.id });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: duplicateAsset.id });
      const { assetFace: directFace } = await ctx.newAssetFace({ assetId: directAsset.id });
      const { assetFace: linkedFace } = await ctx.newAssetFace({ assetId: linkedAsset.id });
      const { assetFace: duplicateFace } = await ctx.newAssetFace({ assetId: duplicateAsset.id });
      const visiblePerson = await sut.createPerson({ spaceId: space.id, name: 'Alice', representativeFaceId: null });
      const hiddenPerson = await sut.createPerson({
        spaceId: space.id,
        name: 'Bob',
        isHidden: true,
        representativeFaceId: null,
      });
      await sut.addPersonFaces(
        [
          { personId: visiblePerson.id, assetFaceId: directFace.id },
          { personId: visiblePerson.id, assetFaceId: linkedFace.id },
          { personId: hiddenPerson.id, assetFaceId: duplicateFace.id },
        ],
        { skipRecount: true },
      );

      expectStats(await sut.getPeopleFaceStatisticsBySpaceId(space.id, {}), {
        detectedFaceCount: 3,
        assignedVisibleFaceCount: 2,
        assignedHiddenFaceCount: 1,
        unassignedFaceCount: 0,
      });
    });

    it('getPeopleFaceStatisticsBySpaceId includes archived linked-library faces in selected-space stats', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      const { library } = await ctx.newLibrary({ ownerId: user.id });
      await ctx.newSharedSpaceLibrary({ spaceId: space.id, libraryId: library.id, addedById: user.id });
      const face = await createIdentityBackedFace(ctx, {
        ownerId: user.id,
        libraryId: library.id,
        visibility: AssetVisibility.Archive,
        name: 'Archived Alice',
      });
      const spacePerson = await createSpaceIdentityPerson(sut, {
        spaceId: space.id,
        identityId: face.identityId,
        representativeFaceId: face.assetFace.id,
        name: 'Archived Alice',
      });
      await sut.addPersonFaces([{ personId: spacePerson.id, assetFaceId: face.assetFace.id }], { skipRecount: true });

      expectStats(await sut.getPeopleFaceStatisticsBySpaceId(space.id, { minimumFaceCount: 1 }), {
        detectedFaceCount: 1,
        assignedVisibleFaceCount: 1,
        namedVisiblePersonCount: 1,
        assignedHiddenFaceCount: 0,
        unassignedFaceCount: 0,
      });
    });

    it('getPeopleFaceStatisticsBySpaceId counts linked-library faces when a member hides the space from global timeline', async () => {
      const { ctx, sut } = setup();
      const { user: owner } = await ctx.newUser();
      const { user: member } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: owner.id });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: member.id, role: SharedSpaceRole.Viewer });
      await sut.updateMember(space.id, member.id, { showInTimeline: false });
      const { library } = await ctx.newLibrary({ ownerId: owner.id });
      await ctx.newSharedSpaceLibrary({ spaceId: space.id, libraryId: library.id, addedById: owner.id });
      const face = await createIdentityBackedFace(ctx, {
        ownerId: owner.id,
        libraryId: library.id,
        name: 'Timeline Hidden Alice',
      });
      const spacePerson = await createSpaceIdentityPerson(sut, {
        spaceId: space.id,
        identityId: face.identityId,
        representativeFaceId: face.assetFace.id,
        name: 'Timeline Hidden Alice',
      });
      await sut.addPersonFaces([{ personId: spacePerson.id, assetFaceId: face.assetFace.id }], { skipRecount: true });

      expectStats(await sut.getPeopleFaceStatisticsBySpaceId(space.id, { minimumFaceCount: 1 }), {
        detectedFaceCount: 1,
        assignedVisibleFaceCount: 1,
        namedVisiblePersonCount: 1,
        assignedHiddenFaceCount: 0,
        unassignedFaceCount: 0,
      });
    });

    it('getPeopleFaceStatisticsBySpaceId ignores assignments for an unlinked library after unlink', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      const { library } = await ctx.newLibrary({ ownerId: user.id });
      await ctx.newSharedSpaceLibrary({ spaceId: space.id, libraryId: library.id, addedById: user.id });
      const face = await createIdentityBackedFace(ctx, { ownerId: user.id, libraryId: library.id, name: 'Alice' });
      const spacePerson = await createSpaceIdentityPerson(sut, {
        spaceId: space.id,
        identityId: face.identityId,
        representativeFaceId: face.assetFace.id,
        name: 'Alice',
      });
      await sut.addPersonFaces([{ personId: spacePerson.id, assetFaceId: face.assetFace.id }], { skipRecount: true });

      await sut.removeLibrary(space.id, library.id);

      expectStats(await sut.getPeopleFaceStatisticsBySpaceId(space.id, { minimumFaceCount: 1 }), {
        detectedFaceCount: 0,
        assignedVisibleFaceCount: 0,
        namedVisiblePersonCount: 0,
        assignedHiddenFaceCount: 0,
        unassignedFaceCount: 0,
      });
    });

    it('getPersonFaceAssignmentsForSpace keeps two spaces linking the same library isolated', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      const { space: otherSpace } = await ctx.newSharedSpace({ createdById: user.id });
      const { library } = await ctx.newLibrary({ ownerId: user.id });
      await ctx.newSharedSpaceLibrary({ spaceId: space.id, libraryId: library.id, addedById: user.id });
      await ctx.newSharedSpaceLibrary({ spaceId: otherSpace.id, libraryId: library.id, addedById: user.id });
      const face = await createIdentityBackedFace(ctx, { ownerId: user.id, libraryId: library.id, name: 'Alice' });
      const spacePerson = await createSpaceIdentityPerson(sut, {
        spaceId: space.id,
        identityId: face.identityId,
        representativeFaceId: face.assetFace.id,
        name: 'Alice',
      });
      const otherSpacePerson = await createSpaceIdentityPerson(sut, {
        spaceId: otherSpace.id,
        identityId: face.identityId,
        representativeFaceId: face.assetFace.id,
        name: 'Alice',
      });
      await sut.addPersonFaces(
        [
          { personId: spacePerson.id, assetFaceId: face.assetFace.id },
          { personId: otherSpacePerson.id, assetFaceId: face.assetFace.id },
        ],
        { skipRecount: true },
      );

      await expect(sut.getPersonFaceAssignmentsForSpace(face.assetFace.id, space.id)).resolves.toEqual([
        { personId: spacePerson.id, identityId: face.identityId, type: 'person' },
      ]);
      await expect(sut.getPersonFaceAssignmentsForSpace(face.assetFace.id, otherSpace.id)).resolves.toEqual([
        { personId: otherSpacePerson.id, identityId: face.identityId, type: 'person' },
      ]);
    });

    it('getPeopleFaceStatisticsBySpaceId excludes invalid selected-space assets and face rows', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      const assets = await Promise.all([
        ctx.newAsset({ ownerId: user.id, visibility: AssetVisibility.Timeline }),
        ctx.newAsset({ ownerId: user.id, deletedAt: new Date(), visibility: AssetVisibility.Timeline }),
        ctx.newAsset({ ownerId: user.id, isOffline: true, visibility: AssetVisibility.Timeline }),
        ctx.newAsset({ ownerId: user.id, visibility: AssetVisibility.Locked }),
        ctx.newAsset({ ownerId: user.id, visibility: AssetVisibility.Timeline }),
        ctx.newAsset({ ownerId: user.id, visibility: AssetVisibility.Timeline }),
      ]);
      for (const { asset } of assets) {
        await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id });
      }
      const { assetFace: validFace } = await ctx.newAssetFace({ assetId: assets[0].asset.id });
      await ctx.newAssetFace({ assetId: assets[1].asset.id });
      await ctx.newAssetFace({ assetId: assets[2].asset.id });
      await ctx.newAssetFace({ assetId: assets[3].asset.id });
      await ctx.newAssetFace({ assetId: assets[4].asset.id, isVisible: false });
      await ctx.newAssetFace({ assetId: assets[5].asset.id, deletedAt: new Date() });
      const person = await sut.createPerson({ spaceId: space.id, name: 'Alice', representativeFaceId: validFace.id });
      await sut.addPersonFaces([{ personId: person.id, assetFaceId: validFace.id }], { skipRecount: true });

      expectStats(await sut.getPeopleFaceStatisticsBySpaceId(space.id, {}), {
        detectedFaceCount: 1,
        assignedVisibleFaceCount: 1,
        assignedHiddenFaceCount: 0,
        unassignedFaceCount: 0,
      });
    });

    it('getPeopleFaceStatisticsBySpaceId name filter counts only assigned matching-person faces', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      const { asset } = await ctx.newAsset({ ownerId: user.id, visibility: AssetVisibility.Timeline });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id });
      const { assetFace: aliceFace } = await ctx.newAssetFace({ assetId: asset.id });
      const { assetFace: bobFace } = await ctx.newAssetFace({ assetId: asset.id });
      await ctx.newAssetFace({ assetId: asset.id });
      const alice = await sut.createPerson({ spaceId: space.id, name: 'Alice', representativeFaceId: aliceFace.id });
      const bob = await sut.createPerson({ spaceId: space.id, name: 'Bob', representativeFaceId: bobFace.id });
      await sut.addPersonFaces(
        [
          { personId: alice.id, assetFaceId: aliceFace.id },
          { personId: bob.id, assetFaceId: bobFace.id },
        ],
        { skipRecount: true },
      );

      expectStats(await sut.getPeopleFaceStatisticsBySpaceId(space.id, { name: 'Ali' }), {
        detectedFaceCount: 1,
        assignedVisibleFaceCount: 1,
        assignedHiddenFaceCount: 0,
        unassignedFaceCount: 0,
      });
    });

    it('getPeopleFaceStatisticsBySpaceId named filter counts only assigned named-person faces', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      const { asset } = await ctx.newAsset({ ownerId: user.id, visibility: AssetVisibility.Timeline });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id });
      const { assetFace: namedFace } = await ctx.newAssetFace({ assetId: asset.id });
      const { assetFace: unnamedFace } = await ctx.newAssetFace({ assetId: asset.id });
      await ctx.newAssetFace({ assetId: asset.id });
      const namedPerson = await sut.createPerson({ spaceId: space.id, name: 'Alice', representativeFaceId: null });
      const unnamedPerson = await sut.createPerson({ spaceId: space.id, name: '', representativeFaceId: null });
      await sut.addPersonFaces(
        [
          { personId: namedPerson.id, assetFaceId: namedFace.id },
          { personId: unnamedPerson.id, assetFaceId: unnamedFace.id },
        ],
        { skipRecount: true },
      );

      expectStats(await sut.getPeopleFaceStatisticsBySpaceId(space.id, { named: true }), {
        detectedFaceCount: 1,
        assignedVisibleFaceCount: 1,
        assignedHiddenFaceCount: 0,
        unassignedFaceCount: 0,
      });
    });

    it('getPeopleFaceStatisticsBySpaceId counts distinct named visible people in the selected space scope', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { user: otherUser } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      const { space: otherSpace } = await ctx.newSharedSpace({ createdById: user.id });
      const { asset } = await ctx.newAsset({ ownerId: user.id, visibility: AssetVisibility.Timeline });
      const { asset: otherAsset } = await ctx.newAsset({ ownerId: otherUser.id, visibility: AssetVisibility.Timeline });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id });
      await ctx.newSharedSpaceAsset({ spaceId: otherSpace.id, assetId: otherAsset.id });

      const { assetFace: namedFaceA } = await ctx.newAssetFace({ assetId: asset.id });
      const { assetFace: namedFaceB } = await ctx.newAssetFace({ assetId: asset.id });
      const { assetFace: hiddenFace } = await ctx.newAssetFace({ assetId: asset.id });
      const { assetFace: unnamedFace } = await ctx.newAssetFace({ assetId: asset.id });
      const { assetFace: whitespaceFace } = await ctx.newAssetFace({ assetId: asset.id });
      const { assetFace: otherSpaceFace } = await ctx.newAssetFace({ assetId: otherAsset.id });
      const namedPerson = await sut.createPerson({ spaceId: space.id, name: 'Alice', representativeFaceId: null });
      const otherNamedPerson = await sut.createPerson({ spaceId: space.id, name: 'Bob', representativeFaceId: null });
      const hiddenPerson = await sut.createPerson({
        spaceId: space.id,
        name: 'Hidden',
        isHidden: true,
        representativeFaceId: null,
      });
      const unnamedPerson = await sut.createPerson({ spaceId: space.id, name: '', representativeFaceId: null });
      const whitespacePerson = await sut.createPerson({
        spaceId: space.id,
        name: ' '.repeat(3),
        representativeFaceId: null,
      });
      const outOfScopePerson = await sut.createPerson({
        spaceId: otherSpace.id,
        name: 'Other Space',
        representativeFaceId: null,
      });
      await sut.addPersonFaces(
        [
          { personId: namedPerson.id, assetFaceId: namedFaceA.id },
          { personId: namedPerson.id, assetFaceId: namedFaceB.id },
          { personId: otherNamedPerson.id, assetFaceId: namedFaceB.id },
          { personId: hiddenPerson.id, assetFaceId: hiddenFace.id },
          { personId: unnamedPerson.id, assetFaceId: unnamedFace.id },
          { personId: whitespacePerson.id, assetFaceId: whitespaceFace.id },
          { personId: outOfScopePerson.id, assetFaceId: otherSpaceFace.id },
        ],
        { skipRecount: true },
      );

      expectStats(await sut.getPeopleFaceStatisticsBySpaceId(space.id, {}), {
        detectedFaceCount: 5,
        assignedVisibleFaceCount: 4,
        namedVisiblePersonCount: 2,
        assignedHiddenFaceCount: 1,
        unassignedFaceCount: 0,
      });
    });

    it('getPeopleFaceStatisticsBySpaceId taken-date filter counts assigned and unassigned matching-date faces', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      const { asset: matchingAsset } = await ctx.newAsset({
        ownerId: user.id,
        visibility: AssetVisibility.Timeline,
        fileCreatedAt: new Date('2024-03-15T12:00:00.000Z'),
        localDateTime: new Date('2024-03-15T12:00:00.000Z'),
      });
      const { asset: nonMatchingAsset } = await ctx.newAsset({
        ownerId: user.id,
        visibility: AssetVisibility.Timeline,
        fileCreatedAt: new Date('2024-04-15T12:00:00.000Z'),
        localDateTime: new Date('2024-04-15T12:00:00.000Z'),
      });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: matchingAsset.id });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: nonMatchingAsset.id });
      const { assetFace: assignedFace } = await ctx.newAssetFace({ assetId: matchingAsset.id });
      await ctx.newAssetFace({ assetId: matchingAsset.id });
      const { assetFace: nonMatchingFace } = await ctx.newAssetFace({ assetId: nonMatchingAsset.id });
      const person = await sut.createPerson({
        spaceId: space.id,
        name: 'Alice',
        representativeFaceId: assignedFace.id,
      });
      await sut.addPersonFaces(
        [
          { personId: person.id, assetFaceId: assignedFace.id },
          { personId: person.id, assetFaceId: nonMatchingFace.id },
        ],
        { skipRecount: true },
      );

      expectStats(
        await sut.getPeopleFaceStatisticsBySpaceId(space.id, {
          takenAfter: new Date('2024-03-01T00:00:00.000Z'),
          takenBefore: new Date('2024-04-01T00:00:00.000Z'),
        }),
        { detectedFaceCount: 2, assignedVisibleFaceCount: 1, assignedHiddenFaceCount: 0, unassignedFaceCount: 1 },
      );
    });

    it('getPeopleFaceStatisticsBySpaceId ignores stale off-scope face links when applying taken-date filters', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      const { space: otherSpace } = await ctx.newSharedSpace({ createdById: user.id });
      const { asset } = await ctx.newAsset({
        ownerId: user.id,
        visibility: AssetVisibility.Timeline,
        localDateTime: new Date('2024-02-15T00:00:00.000Z'),
      });
      const { asset: otherAsset } = await ctx.newAsset({
        ownerId: user.id,
        visibility: AssetVisibility.Timeline,
        localDateTime: new Date('2024-03-15T00:00:00.000Z'),
      });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id });
      await ctx.newSharedSpaceAsset({ spaceId: otherSpace.id, assetId: otherAsset.id });
      const { assetFace: face } = await ctx.newAssetFace({ assetId: asset.id });
      const { assetFace: offScopeMatchingDateFace } = await ctx.newAssetFace({ assetId: otherAsset.id });
      const person = await sut.createPerson({ spaceId: space.id, name: 'Alice', representativeFaceId: face.id });
      await sut.addPersonFaces(
        [
          { personId: person.id, assetFaceId: face.id },
          { personId: person.id, assetFaceId: offScopeMatchingDateFace.id },
        ],
        { skipRecount: true },
      );

      expectStats(
        await sut.getPeopleFaceStatisticsBySpaceId(space.id, {
          takenAfter: new Date('2024-03-01T00:00:00.000Z'),
          takenBefore: new Date('2024-04-01T00:00:00.000Z'),
        }),
        { detectedFaceCount: 0, assignedVisibleFaceCount: 0, assignedHiddenFaceCount: 0, unassignedFaceCount: 0 },
      );
    });

    it('getPeopleFaceStatisticsBySpaceId pets disabled excludes pet-assigned faces and preserves unassigned faces', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      const { asset } = await ctx.newAsset({ ownerId: user.id, visibility: AssetVisibility.Timeline });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id });
      const { assetFace: personFace } = await ctx.newAssetFace({ assetId: asset.id });
      const { assetFace: petFace } = await ctx.newAssetFace({ assetId: asset.id });
      await ctx.newAssetFace({ assetId: asset.id });
      const person = await sut.createPerson({ spaceId: space.id, name: 'Alice', representativeFaceId: null });
      const pet = await sut.createPerson({ spaceId: space.id, name: 'Fido', type: 'pet', representativeFaceId: null });
      await sut.addPersonFaces(
        [
          { personId: person.id, assetFaceId: personFace.id },
          { personId: pet.id, assetFaceId: petFace.id },
        ],
        { skipRecount: true },
      );

      expectStats(await sut.getPeopleFaceStatisticsBySpaceId(space.id, { petsEnabled: false }), {
        detectedFaceCount: 2,
        assignedVisibleFaceCount: 1,
        assignedHiddenFaceCount: 0,
        unassignedFaceCount: 1,
      });
    });

    it('getPeopleFaceStatisticsBySpaceId treats below-threshold unnamed assignments as unassigned', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      const assets = await Promise.all(
        Array.from({ length: 6 }, () => ctx.newAsset({ ownerId: user.id, visibility: AssetVisibility.Timeline })),
      );
      for (const { asset } of assets) {
        await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id });
      }
      const faces = [];
      for (const { asset } of assets) {
        const { assetFace } = await ctx.newAssetFace({ assetId: asset.id });
        faces.push(assetFace);
      }

      const namedSingleFace = await sut.createPerson({
        spaceId: space.id,
        name: 'Named',
        representativeFaceId: faces[0].id,
      });
      const unnamedLowEvidence = await sut.createPerson({
        spaceId: space.id,
        name: '',
        representativeFaceId: faces[1].id,
      });
      const unnamedEnoughEvidence = await sut.createPerson({
        spaceId: space.id,
        name: '',
        representativeFaceId: faces[3].id,
      });
      await sut.addPersonFaces([
        { personId: namedSingleFace.id, assetFaceId: faces[0].id },
        { personId: unnamedLowEvidence.id, assetFaceId: faces[1].id },
        { personId: unnamedLowEvidence.id, assetFaceId: faces[2].id },
        { personId: unnamedEnoughEvidence.id, assetFaceId: faces[3].id },
        { personId: unnamedEnoughEvidence.id, assetFaceId: faces[4].id },
        { personId: unnamedEnoughEvidence.id, assetFaceId: faces[5].id },
      ]);

      expectStats(await sut.getPeopleFaceStatisticsBySpaceId(space.id, { minimumFaceCount: 3 }), {
        detectedFaceCount: 6,
        assignedVisibleFaceCount: 4,
        assignedHiddenFaceCount: 0,
        unassignedFaceCount: 2,
      });
    });
  });

  describe('representative face picker queries', () => {
    it('does not repair valid manual representative faces', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      const { asset } = await ctx.newAsset({ ownerId: user.id });
      const { result: faceId } = await ctx.newAssetFace({ assetId: asset.id });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id });
      const person = await sut.createPerson({
        spaceId: space.id,
        representativeFaceId: faceId,
        representativeFaceSource: 'manual',
        type: 'person',
      });
      await sut.addPersonFaces([{ personId: person.id, assetFaceId: faceId }]);

      await sut.repairInvalidRepresentativeFaces(space.id);

      await expect(sut.getPersonById(person.id)).resolves.toMatchObject({
        representativeFaceId: faceId,
        representativeFaceSource: 'manual',
      });
    });

    it('requires representative picker faces to belong to assets in the space', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      const { asset } = await ctx.newAsset({ ownerId: user.id });
      const { result: faceId } = await ctx.newAssetFace({ assetId: asset.id });
      const person = await sut.createPerson({ spaceId: space.id, type: 'person', representativeFaceId: faceId });
      await sut.addPersonFaces([{ personId: person.id, assetFaceId: faceId }]);

      await expect(
        sut.getSpaceRepresentativeFaceForUpdate({ spaceId: space.id, personId: person.id, assetFaceId: faceId }),
      ).resolves.toBeUndefined();

      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id });

      await expect(
        sut.getSpaceRepresentativeFaceForUpdate({ spaceId: space.id, personId: person.id, assetFaceId: faceId }),
      ).resolves.toMatchObject({ id: faceId, assetId: asset.id });
    });

    it('includes library-backed space assets in the representative face list', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      const { library } = await ctx.newLibrary({ ownerId: user.id });
      await ctx.newSharedSpaceLibrary({ spaceId: space.id, libraryId: library.id, addedById: user.id });
      const { asset } = await ctx.newAsset({ ownerId: user.id, libraryId: library.id });
      const { result: faceId } = await ctx.newAssetFace({ assetId: asset.id });
      const person = await sut.createPerson({ spaceId: space.id, type: 'person', representativeFaceId: faceId });
      await sut.addPersonFaces([{ personId: person.id, assetFaceId: faceId }]);

      const rows = await sut.getSpaceRepresentativeFaces({ spaceId: space.id, personId: person.id, take: 10, skip: 0 });

      expect(rows).toEqual([expect.objectContaining({ id: faceId, assetId: asset.id })]);
    });

    const invalidators: Array<
      [string, (ctx: any, faceId: string, assetId: string, spaceId: string, personId: string) => Promise<void>]
    > = [
      [
        'hidden face',
        async (ctx, faceId) => {
          await ctx.database.updateTable('asset_face').set({ isVisible: false }).where('id', '=', faceId).execute();
        },
      ],
      [
        'deleted face',
        async (ctx, faceId) => {
          await ctx.database
            .updateTable('asset_face')
            .set({ deletedAt: new Date() })
            .where('id', '=', faceId)
            .execute();
        },
      ],
      [
        'offline asset',
        async (ctx, _faceId, assetId) => {
          await ctx.database.updateTable('asset').set({ isOffline: true }).where('id', '=', assetId).execute();
        },
      ],
      [
        'deleted asset',
        async (ctx, _faceId, assetId) => {
          await ctx.database.updateTable('asset').set({ deletedAt: new Date() }).where('id', '=', assetId).execute();
        },
      ],
      [
        'hidden asset',
        async (ctx, _faceId, assetId) => {
          await ctx.database
            .updateTable('asset')
            .set({ visibility: AssetVisibility.Hidden })
            .where('id', '=', assetId)
            .execute();
        },
      ],
      [
        'asset removed from space',
        async (ctx, _faceId, assetId, spaceId) => {
          await ctx.database
            .deleteFrom('shared_space_asset')
            .where('spaceId', '=', spaceId)
            .where('assetId', '=', assetId)
            .execute();
        },
      ],
      [
        'face no longer assigned to the space person',
        async (ctx, faceId, _assetId, _spaceId, personId) => {
          await ctx.database
            .deleteFrom('shared_space_person_face')
            .where('personId', '=', personId)
            .where('assetFaceId', '=', faceId)
            .execute();
        },
      ],
    ];

    it.each(invalidators)('clears invalid manual representative face when %s', async (_label, invalidate) => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      const { asset } = await ctx.newAsset({ ownerId: user.id });
      const { result: faceId } = await ctx.newAssetFace({ assetId: asset.id });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id });
      const person = await sut.createPerson({
        spaceId: space.id,
        representativeFaceId: faceId,
        representativeFaceSource: 'manual',
        type: 'person',
      });
      await sut.addPersonFaces([{ personId: person.id, assetFaceId: faceId }]);
      await invalidate(ctx, faceId, asset.id, space.id, person.id);

      await sut.repairInvalidRepresentativeFaces(space.id);

      await expect(sut.getPersonById(person.id)).resolves.toMatchObject({
        representativeFaceId: null,
        representativeFaceSource: 'auto',
      });
    });
  });

  describe('space face suggestion scan helpers', () => {
    it('gets assigned face embeddings for a shared-space person', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      const { asset } = await ctx.newAsset({ ownerId: user.id });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id, addedById: user.id });
      const { assetFace: linkedFace } = await ctx.newAssetFace({ assetId: asset.id, personGroupId: null });
      const { assetFace: unlinkedFace } = await ctx.newAssetFace({ assetId: asset.id, personGroupId: null });
      const hiddenFace = await ctx.newAssetFace({ assetId: asset.id, personGroupId: null });
      await ctx.database
        .updateTable('asset_face')
        .set({ isVisible: false })
        .where('id', '=', hiddenFace.assetFace.id)
        .execute();
      const spacePerson = await sut.createPerson({
        spaceId: space.id,
        name: 'Alice',
        representativeFaceId: linkedFace.id,
      });
      await sut.addPersonFaces([
        { personId: spacePerson.id, assetFaceId: linkedFace.id },
        { personId: spacePerson.id, assetFaceId: hiddenFace.assetFace.id },
      ]);
      await ctx.database
        .insertInto('face_search')
        .values([
          { faceId: linkedFace.id, embedding: newEmbedding() },
          { faceId: unlinkedFace.id, embedding: newEmbedding() },
          { faceId: hiddenFace.assetFace.id, embedding: newEmbedding() },
        ])
        .execute();

      const rows = await sut.getSpacePersonAssignedFaceEmbeddings(spacePerson.id, 20);

      expect(rows).toHaveLength(1);
      expect(rows[0].embedding).toEqual(expect.any(String));
    });

    it('samples assigned face embeddings in deterministic face id order', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      const { asset } = await ctx.newAsset({ ownerId: user.id });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id, addedById: user.id });
      const spacePerson = await sut.createPerson({ spaceId: space.id, name: 'Alice', representativeFaceId: null });
      const faces: Array<{ id: string; embedding: string }> = [];

      for (let i = 0; i < 4; i++) {
        const { assetFace } = await ctx.newAssetFace({ assetId: asset.id, personGroupId: null });
        const embedding = newEmbedding();
        faces.push({ id: assetFace.id, embedding });
        await ctx.database.insertInto('face_search').values({ faceId: assetFace.id, embedding }).execute();
        await sut.addPersonFaces([{ personId: spacePerson.id, assetFaceId: assetFace.id }]);
      }

      const rows = await sut.getSpacePersonAssignedFaceEmbeddings(spacePerson.id, 2);
      const expected = await ctx.database
        .selectFrom('face_search')
        .select('embedding')
        .where(
          'faceId',
          'in',
          faces
            .toSorted((a, b) => a.id.localeCompare(b.id))
            .slice(0, 2)
            .map((face) => face.id),
        )
        .orderBy('faceId', 'asc')
        .execute();

      expect(rows.map((row) => row.embedding)).toEqual(expected.map((row) => row.embedding));
    });

    it('gets assigned face ids scoped to the requested shared space', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      const { space: otherSpace } = await ctx.newSharedSpace({ createdById: user.id });
      const { asset } = await ctx.newAsset({ ownerId: user.id });
      const { assetFace: assignedFace } = await ctx.newAssetFace({ assetId: asset.id, personGroupId: null });
      const { assetFace: otherSpaceFace } = await ctx.newAssetFace({ assetId: asset.id, personGroupId: null });
      const { assetFace: unassignedFace } = await ctx.newAssetFace({ assetId: asset.id, personGroupId: null });
      const person = await sut.createPerson({ spaceId: space.id, name: 'Alice', representativeFaceId: null });
      const otherPerson = await sut.createPerson({ spaceId: otherSpace.id, name: 'Bob', representativeFaceId: null });
      await sut.addPersonFaces([
        { personId: person.id, assetFaceId: assignedFace.id },
        { personId: otherPerson.id, assetFaceId: otherSpaceFace.id },
      ]);

      const rows = await sut.getAssignedFaceIdsForSpace(space.id, [
        assignedFace.id,
        otherSpaceFace.id,
        unassignedFace.id,
      ]);

      expect(rows).toEqual([{ assetFaceId: assignedFace.id }]);
    });

    it('gets face ids linked to a shared-space person', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      const { asset } = await ctx.newAsset({ ownerId: user.id });
      const { assetFace: first } = await ctx.newAssetFace({ assetId: asset.id, personGroupId: null });
      const { assetFace: second } = await ctx.newAssetFace({ assetId: asset.id, personGroupId: null });
      const person = await sut.createPerson({ spaceId: space.id, name: 'Alice', representativeFaceId: first.id });
      await sut.addPersonFaces([
        { personId: person.id, assetFaceId: first.id },
        { personId: person.id, assetFaceId: second.id },
      ]);

      await expect(sut.getFaceIdsForPerson(person.id)).resolves.toEqual(
        expect.arrayContaining([{ assetFaceId: first.id }, { assetFaceId: second.id }]),
      );
    });

    it('streams only eligible named people in face-recognition-enabled spaces with direct unassigned ML faces', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id, faceRecognitionEnabled: true });
      const { space: disabledSpace } = await ctx.newSharedSpace({
        createdById: user.id,
        faceRecognitionEnabled: false,
      });
      const { asset } = await ctx.newAsset({ ownerId: user.id });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id, addedById: user.id });
      const { assetFace } = await ctx.newAssetFace({ assetId: asset.id, personGroupId: null });
      await ctx.database
        .insertInto('face_search')
        .values({ faceId: assetFace.id, embedding: newEmbedding() })
        .execute();

      const included = await sut.createPerson({
        spaceId: space.id,
        name: '  Alice  ',
        type: 'person',
        isHidden: false,
      });
      const whitespace = await sut.createPerson({
        spaceId: space.id,
        name: ' '.repeat(3),
        type: 'person',
        isHidden: false,
      });
      const hidden = await sut.createPerson({ spaceId: space.id, name: 'Hidden', type: 'person', isHidden: true });
      const pet = await sut.createPerson({ spaceId: space.id, name: 'Pet', type: 'pet', isHidden: false });
      const disabled = await sut.createPerson({
        spaceId: disabledSpace.id,
        name: 'Disabled',
        type: 'person',
        isHidden: false,
      });

      const ids: string[] = [];
      for await (const row of sut.getScannableSpacePeopleWithUnassignedFaces()) {
        ids.push(row.id);
      }

      expect(ids).toContain(included.id);
      expect(ids).not.toContain(whitespace.id);
      expect(ids).not.toContain(hidden.id);
      expect(ids).not.toContain(pet.id);
      expect(ids).not.toContain(disabled.id);
    });

    it('treats linked-library unassigned ML faces as scannable space scope', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id, faceRecognitionEnabled: true });
      const { library } = await ctx.newLibrary({ ownerId: user.id });
      await ctx.newSharedSpaceLibrary({ spaceId: space.id, libraryId: library.id, addedById: user.id });
      const { asset } = await ctx.newAsset({ ownerId: user.id, libraryId: library.id });
      const { assetFace } = await ctx.newAssetFace({ assetId: asset.id, personGroupId: null });
      await ctx.database
        .insertInto('face_search')
        .values({ faceId: assetFace.id, embedding: newEmbedding() })
        .execute();
      const linkedLibraryPerson = await sut.createPerson({
        spaceId: space.id,
        name: 'Library Alice',
        type: 'person',
        isHidden: false,
      });

      const ids: string[] = [];
      for await (const row of sut.getScannableSpacePeopleWithUnassignedFaces()) {
        ids.push(row.id);
      }

      expect(ids).toContain(linkedLibraryPerson.id);
    });

    it('does not scan spaces that only have assigned, manual, invisible, deleted, deleted-asset, or non-searchable faces', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id, faceRecognitionEnabled: true });
      const { asset: assignedAsset } = await ctx.newAsset({ ownerId: user.id });
      const { asset: manualAsset } = await ctx.newAsset({ ownerId: user.id });
      const { asset: invisibleFaceAsset } = await ctx.newAsset({ ownerId: user.id });
      const { asset: deletedFaceAsset } = await ctx.newAsset({ ownerId: user.id });
      const { asset: deletedAsset } = await ctx.newAsset({ ownerId: user.id, deletedAt: new Date() });
      const { asset: personallyAssignedAsset } = await ctx.newAsset({ ownerId: user.id });
      const { asset: nonSearchableAsset } = await ctx.newAsset({ ownerId: user.id });
      for (const asset of [
        assignedAsset,
        manualAsset,
        invisibleFaceAsset,
        deletedFaceAsset,
        deletedAsset,
        personallyAssignedAsset,
        nonSearchableAsset,
      ]) {
        await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id, addedById: user.id });
      }

      const assignedFace = await ctx.newAssetFace({ assetId: assignedAsset.id, personGroupId: null });
      await ctx.database
        .insertInto('face_search')
        .values({ faceId: assignedFace.assetFace.id, embedding: newEmbedding() })
        .execute();
      const manualFace = await ctx.newAssetFace({
        assetId: manualAsset.id,
        personGroupId: null,
        sourceType: SourceType.Exif,
      });
      await ctx.database
        .insertInto('face_search')
        .values({ faceId: manualFace.assetFace.id, embedding: newEmbedding() })
        .execute();
      const invisibleFace = await ctx.newAssetFace({ assetId: invisibleFaceAsset.id, personGroupId: null });
      await ctx.database
        .insertInto('face_search')
        .values({ faceId: invisibleFace.assetFace.id, embedding: newEmbedding() })
        .execute();
      await ctx.database
        .updateTable('asset_face')
        .set({ isVisible: false })
        .where('id', '=', invisibleFace.assetFace.id)
        .execute();
      const deletedFace = await ctx.newAssetFace({ assetId: deletedFaceAsset.id, personGroupId: null });
      await ctx.database
        .insertInto('face_search')
        .values({ faceId: deletedFace.assetFace.id, embedding: newEmbedding() })
        .execute();
      await ctx.database
        .updateTable('asset_face')
        .set({ deletedAt: new Date() })
        .where('id', '=', deletedFace.assetFace.id)
        .execute();
      const deletedAssetFace = await ctx.newAssetFace({ assetId: deletedAsset.id, personGroupId: null });
      await ctx.database
        .insertInto('face_search')
        .values({ faceId: deletedAssetFace.assetFace.id, embedding: newEmbedding() })
        .execute();
      const personalPerson = await ctx.newPerson({ ownerId: user.id });
      const personallyAssignedFace = await ctx.newAssetFace({
        assetId: personallyAssignedAsset.id,
        personGroupId: personalPerson.result.personGroupId,
      });
      await ctx.database
        .insertInto('face_search')
        .values({ faceId: personallyAssignedFace.assetFace.id, embedding: newEmbedding() })
        .execute();
      await ctx.newAssetFace({ assetId: nonSearchableAsset.id, personGroupId: null });
      const person = await sut.createPerson({
        spaceId: space.id,
        name: 'No Candidates',
        type: 'person',
        isHidden: false,
      });
      await sut.addPersonFaces([{ personId: person.id, assetFaceId: assignedFace.assetFace.id }]);

      const ids: string[] = [];
      for await (const row of sut.getScannableSpacePeopleWithUnassignedFaces()) {
        ids.push(row.id);
      }

      expect(ids).not.toContain(person.id);
    });

    it('treats another space assignment as unassigned in the current space', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id, faceRecognitionEnabled: true });
      const { space: otherSpace } = await ctx.newSharedSpace({ createdById: user.id, faceRecognitionEnabled: true });
      const { asset } = await ctx.newAsset({ ownerId: user.id });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id, addedById: user.id });
      await ctx.newSharedSpaceAsset({ spaceId: otherSpace.id, assetId: asset.id, addedById: user.id });
      const { assetFace } = await ctx.newAssetFace({ assetId: asset.id, personGroupId: null });
      await ctx.database
        .insertInto('face_search')
        .values({ faceId: assetFace.id, embedding: newEmbedding() })
        .execute();
      const included = await sut.createPerson({ spaceId: space.id, name: 'Current', type: 'person', isHidden: false });
      const otherPerson = await sut.createPerson({
        spaceId: otherSpace.id,
        name: 'Other',
        type: 'person',
        isHidden: false,
      });
      await sut.addPersonFaces([{ personId: otherPerson.id, assetFaceId: assetFace.id }]);

      const ids: string[] = [];
      for await (const row of sut.getScannableSpacePeopleWithUnassignedFaces()) {
        ids.push(row.id);
      }

      expect(ids).toContain(included.id);
    });

    // S9.7 (pin — verified already correct against Slice 9's plan; see Implementation step 2). The
    // reachability EXISTS is already scoped per-space via `spaceAssetPathBranches(..., { scope: {
    // spaceIdRef: 'shared_space_person.spaceId' } })`, so a candidate asset added to one space does
    // not make a person of a sibling space scannable, even though both spaces share an owner and a
    // face-recognition-enabled flag.
    it('S9.7 (pin): yields only space people whose candidate is reachable in that space, not merely present in a sibling space', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space: spaceA } = await ctx.newSharedSpace({ createdById: user.id, faceRecognitionEnabled: true });
      const { space: spaceB } = await ctx.newSharedSpace({ createdById: user.id, faceRecognitionEnabled: true });

      // The candidate asset is reachable ONLY from space A (never added to space B).
      const { asset } = await ctx.newAsset({ ownerId: user.id });
      await ctx.newSharedSpaceAsset({ spaceId: spaceA.id, assetId: asset.id, addedById: user.id });
      const { assetFace } = await ctx.newAssetFace({ assetId: asset.id, personGroupId: null });
      await ctx.database
        .insertInto('face_search')
        .values({ faceId: assetFace.id, embedding: newEmbedding() })
        .execute();

      const reachable = await sut.createPerson({
        spaceId: spaceA.id,
        name: 'Reachable',
        type: 'person',
        isHidden: false,
      });
      const notReachable = await sut.createPerson({
        spaceId: spaceB.id,
        name: 'Not Reachable',
        type: 'person',
        isHidden: false,
      });

      const ids: string[] = [];
      for await (const row of sut.getScannableSpacePeopleWithUnassignedFaces()) {
        ids.push(row.id);
      }

      expect(ids).toContain(reachable.id);
      expect(ids).not.toContain(notReachable.id);
    });
  });

  describe('getFilteredMapMarkers — space filter interaction', () => {
    it('should include tagged space assets when tagIds filter is applied with timelineSpaceIds', async () => {
      const { ctx, sut } = setup();
      const { user: owner } = await ctx.newUser();
      const { user: member } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: owner.id });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: member.id });
      const { asset } = await ctx.newAsset({ ownerId: owner.id, visibility: AssetVisibility.Timeline });
      await ctx.database.insertInto('asset_exif').values({ assetId: asset.id, latitude: 10, longitude: 10 }).execute();
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id });

      // Create a tag owned by the owner and attach it to the asset
      const tag = await ctx.database
        .insertInto('tag')
        .values({ value: 'landscape', userId: owner.id, parentId: null })
        .returningAll()
        .executeTakeFirstOrThrow();
      await ctx.database.insertInto('tag_closure').values({ id_ancestor: tag.id, id_descendant: tag.id }).execute();
      await ctx.database.insertInto('tag_asset').values({ tagId: tag.id, assetId: asset.id }).execute();

      const results = await sut.getFilteredMapMarkers({
        userIds: [member.id],
        timelineSpaceIds: [space.id],
        tagIds: [tag.id],
        tagMatchAny: true,
        visibility: AssetVisibility.Timeline,
      });

      expect(results.find((r) => r.id === asset.id)).toBeDefined();
    });

    it('should filter space assets by owner-set rating', async () => {
      const { ctx, sut } = setup();
      const { user: owner } = await ctx.newUser();
      const { user: member } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: owner.id });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: member.id });
      const { asset } = await ctx.newAsset({ ownerId: owner.id, visibility: AssetVisibility.Timeline });
      await ctx.database
        .insertInto('asset_exif')
        .values({ assetId: asset.id, latitude: 11, longitude: 11, rating: 3 })
        .execute();
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id });

      const matching = await sut.getFilteredMapMarkers({
        userIds: [member.id],
        timelineSpaceIds: [space.id],
        rating: 3,
        visibility: AssetVisibility.Timeline,
      });
      expect(matching.find((r) => r.id === asset.id)).toBeDefined();

      const nonMatching = await sut.getFilteredMapMarkers({
        userIds: [member.id],
        timelineSpaceIds: [space.id],
        rating: 4,
        visibility: AssetVisibility.Timeline,
      });
      expect(nonMatching.find((r) => r.id === asset.id)).toBeUndefined();
    });
  });

  describe('getFilteredMapMarkers — space membership inclusion', () => {
    it('should include a direct shared_space_asset via timelineSpaceIds (row 2)', async () => {
      const { ctx, sut } = setup();
      const { user: owner } = await ctx.newUser();
      const { user: member } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: owner.id });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: member.id });
      const { asset } = await ctx.newAsset({ ownerId: owner.id, visibility: AssetVisibility.Timeline });
      await ctx.database.insertInto('asset_exif').values({ assetId: asset.id, latitude: 20, longitude: 20 }).execute();
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id });

      const results = await sut.getFilteredMapMarkers({
        userIds: [member.id],
        timelineSpaceIds: [space.id],
        visibility: AssetVisibility.Timeline,
      });

      expect(results.find((r) => r.id === asset.id)).toBeDefined();
    });

    it('should include a library-linked asset via timelineSpaceIds (row 4)', async () => {
      const { ctx, sut } = setup();
      const { user: owner } = await ctx.newUser();
      const { user: member } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: owner.id });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: member.id });
      const { library } = await ctx.newLibrary({ ownerId: owner.id });
      await ctx.newSharedSpaceLibrary({ spaceId: space.id, libraryId: library.id });
      const { asset } = await ctx.newAsset({
        ownerId: owner.id,
        libraryId: library.id,
        visibility: AssetVisibility.Timeline,
      });
      await ctx.database.insertInto('asset_exif').values({ assetId: asset.id, latitude: 21, longitude: 21 }).execute();

      const results = await sut.getFilteredMapMarkers({
        userIds: [member.id],
        timelineSpaceIds: [space.id],
        visibility: AssetVisibility.Timeline,
      });

      expect(results.find((r) => r.id === asset.id)).toBeDefined();
    });
  });

  describe('deleteAllPets', () => {
    it('deletes pet space people and their faces while preserving human space people and faces', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      const { asset } = await ctx.newAsset({ ownerId: user.id, visibility: AssetVisibility.Timeline });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id, addedById: user.id });

      // A pet space person (propagated from pet detection) with a detected face.
      const { assetFace: petFace } = await ctx.newAssetFace({ assetId: asset.id });
      const petPerson = await ctx.database
        .insertInto('shared_space_person')
        .values({ spaceId: space.id, name: 'dog', type: 'pet' })
        .returningAll()
        .executeTakeFirstOrThrow();
      await sut.addPersonFaces([{ personId: petPerson.id, assetFaceId: petFace.id }], { skipRecount: true });

      // A human space person with a face — a pet reset must leave it untouched.
      const { assetFace: humanFace } = await ctx.newAssetFace({ assetId: asset.id });
      const humanPerson = await ctx.database
        .insertInto('shared_space_person')
        .values({ spaceId: space.id, name: 'Alice', type: 'person' })
        .returningAll()
        .executeTakeFirstOrThrow();
      await sut.addPersonFaces([{ personId: humanPerson.id, assetFaceId: humanFace.id }], { skipRecount: true });

      await sut.deleteAllPets();

      const people = await ctx.database
        .selectFrom('shared_space_person')
        .select(['id', 'type'])
        .where('spaceId', '=', space.id)
        .execute();
      // shared_space_person_face cascades on the pet person delete, so only the human link remains.
      // Scope to this space's persons — the medium DB is shared across tests, so an unfiltered
      // query would pick up face links created by other specs.
      const faces = await ctx.database
        .selectFrom('shared_space_person_face')
        .innerJoin('shared_space_person', 'shared_space_person.id', 'shared_space_person_face.personId')
        .select(['shared_space_person_face.personId', 'shared_space_person_face.assetFaceId'])
        .where('shared_space_person.spaceId', '=', space.id)
        .execute();

      expect(people).toEqual([expect.objectContaining({ id: humanPerson.id, type: 'person' })]);
      expect(faces).toEqual([expect.objectContaining({ personId: humanPerson.id, assetFaceId: humanFace.id })]);
    });
  });

  describe('getAssetIdsWithoutOtherSpacePath', () => {
    it('returns only assets with no remaining path into the space', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id, faceRecognitionEnabled: true });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: user.id, role: 'owner' });

      const { result: albumA } = await ctx.newAlbum({ ownerId: user.id, albumName: 'A' });
      const { result: albumB } = await ctx.newAlbum({ ownerId: user.id, albumName: 'B' });

      // orphan: only ever in albumA (which we treat as already-removed below)
      const { asset: orphan } = await ctx.newAsset({ ownerId: user.id });
      // direct: also directly added to the space
      const { asset: direct } = await ctx.newAsset({ ownerId: user.id });
      // otherAlbum: also in albumB which is linked to the space
      const { asset: otherAlbum } = await ctx.newAsset({ ownerId: user.id });

      await sut.addAlbum({ spaceId: space.id, albumId: albumA.id, addedById: user.id });
      await sut.addAlbum({ spaceId: space.id, albumId: albumB.id, addedById: user.id });

      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: direct.id });
      await ctx.newAlbumAsset({ albumId: albumB.id, assetId: otherAlbum.id });

      // Simulate "removed from albumA": none of the three are in albumA anymore.
      const result = await sut.getAssetIdsWithoutOtherSpacePath(space.id, [orphan.id, direct.id, otherAlbum.id]);

      expect(result).toEqual([orphan.id]);
    });

    it('returns [] for an empty asset list', async () => {
      const { sut } = setup();
      await expect(sut.getAssetIdsWithoutOtherSpacePath('00000000-0000-0000-0000-000000000000', [])).resolves.toEqual(
        [],
      );
    });
  });

  // Two things resolve "which space am I seeing this asset through" from here: `resolvedSpaceId` on
  // a single-asset read (which gates the space face affordances) and the cross-owner edit
  // attribution that writes the owner's `asset_edit` activity row. The PERMISSION to make that edit
  // is resolved elsewhere, by `checkSpaceEditAccess`, which #992 gave a linked-album arm. This had
  // no such arm, so an album-reached member asset was editable while resolving to no space at all:
  // the metadata affordances appeared, the face affordances silently did not, and the edit that
  // followed was never attributed in the owner's feed. Every path that grants the edit must resolve
  // here too, so the matrix below is the reach-path set, not a single case.
  describe('findSpaceForAssetAndUser', () => {
    it('resolves an asset added directly to the space', async () => {
      const { ctx, sut } = setup();
      const { anna, bob, space } = await newSpaceWithViewer(ctx);
      const { asset } = await ctx.newAsset({ ownerId: bob.id, visibility: AssetVisibility.Timeline });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id });

      await expect(sut.findSpaceForAssetAndUser(asset.id, anna.id)).resolves.toEqual({ spaceId: space.id });
    });

    it('resolves an asset reachable through a linked library', async () => {
      const { ctx, sut } = setup();
      const { anna, bob, space } = await newSpaceWithViewer(ctx);
      const { library } = await ctx.newLibrary({ ownerId: bob.id });
      const { asset } = await ctx.newAsset({
        ownerId: bob.id,
        libraryId: library.id,
        visibility: AssetVisibility.Timeline,
      });
      await ctx.newSharedSpaceLibrary({ spaceId: space.id, libraryId: library.id });

      await expect(sut.findSpaceForAssetAndUser(asset.id, anna.id)).resolves.toEqual({ spaceId: space.id });
    });

    it('resolves an asset reachable through a linked album', async () => {
      const { ctx, sut } = setup();
      const { anna, bob, space } = await newSpaceWithViewer(ctx);
      const { result: album } = await ctx.newAlbum({ ownerId: bob.id, albumName: 'Linked' });
      const { asset } = await ctx.newAsset({ ownerId: bob.id, visibility: AssetVisibility.Timeline });
      await ctx.newAlbumAsset({ albumId: album.id, assetId: asset.id });
      await ctx.newSharedSpaceAlbum({ spaceId: space.id, albumId: album.id });

      await expect(sut.findSpaceForAssetAndUser(asset.id, anna.id)).resolves.toEqual({ spaceId: space.id });
    });

    it('resolves a cross-owner contribution to a linked album', async () => {
      const { ctx, sut } = setup();
      const { anna, bob, space } = await newSpaceWithViewer(ctx);
      const { user: carol } = await ctx.newUser();
      const { result: album } = await ctx.newAlbum({ ownerId: bob.id, albumName: 'Linked' });
      const { asset } = await ctx.newAsset({ ownerId: carol.id, visibility: AssetVisibility.Timeline });
      await ctx.newSharedSpaceAlbum({ spaceId: space.id, albumId: album.id });
      await ctx.newAlbumSpaceAsset({ albumId: album.id, assetId: asset.id, spaceId: space.id });

      await expect(sut.findSpaceForAssetAndUser(asset.id, anna.id)).resolves.toEqual({ spaceId: space.id });
    });

    // Non-vacuity for the whole block: the album fixture above resolves only because Anna is a
    // member. A stranger gets nothing from the identical fixture.
    it('resolves nothing for a user who is not a member of the space', async () => {
      const { ctx, sut } = setup();
      const { bob, space } = await newSpaceWithViewer(ctx);
      const { user: stranger } = await ctx.newUser();
      const { result: album } = await ctx.newAlbum({ ownerId: bob.id, albumName: 'Linked' });
      const { asset } = await ctx.newAsset({ ownerId: bob.id, visibility: AssetVisibility.Timeline });
      await ctx.newAlbumAsset({ albumId: album.id, assetId: asset.id });
      await ctx.newSharedSpaceAlbum({ spaceId: space.id, albumId: album.id });

      await expect(sut.findSpaceForAssetAndUser(asset.id, stranger.id)).resolves.toBeUndefined();
    });

    it('resolves nothing for a soft-deleted asset', async () => {
      const { ctx, sut } = setup();
      const { anna, bob, space } = await newSpaceWithViewer(ctx);
      const { result: album } = await ctx.newAlbum({ ownerId: bob.id, albumName: 'Linked' });
      const { asset } = await ctx.newAsset({ ownerId: bob.id, visibility: AssetVisibility.Timeline });
      await ctx.newAlbumAsset({ albumId: album.id, assetId: asset.id });
      await ctx.newSharedSpaceAlbum({ spaceId: space.id, albumId: album.id });

      await expect(sut.findSpaceForAssetAndUser(asset.id, anna.id)).resolves.toEqual({ spaceId: space.id });

      await defaultDatabase.updateTable('asset').set({ deletedAt: new Date() }).where('id', '=', asset.id).execute();
      await expect(sut.findSpaceForAssetAndUser(asset.id, anna.id)).resolves.toBeUndefined();
    });
  });

  describe('getSpaceIdsForAsset (album path)', () => {
    it('returns a face-enabled space reachable only via a linked album', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id, faceRecognitionEnabled: true });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: user.id, role: 'owner' });
      const { result: album } = await ctx.newAlbum({ ownerId: user.id, albumName: 'BackfillAlbum' });
      const { asset } = await ctx.newAsset({ ownerId: user.id });
      await ctx.newAlbumAsset({ albumId: album.id, assetId: asset.id });
      await sut.addAlbum({ spaceId: space.id, albumId: album.id, addedById: user.id });

      const rows = await sut.getSpaceIdsForAsset(asset.id);
      expect(rows.map((r) => r.spaceId)).toEqual([space.id]);
    });

    it('excludes a linked album whose space has face recognition disabled', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id, faceRecognitionEnabled: false });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: user.id, role: 'owner' });
      const { result: album } = await ctx.newAlbum({ ownerId: user.id, albumName: 'NoFaceAlbum' });
      const { asset } = await ctx.newAsset({ ownerId: user.id });
      await ctx.newAlbumAsset({ albumId: album.id, assetId: asset.id });
      await sut.addAlbum({ spaceId: space.id, albumId: album.id, addedById: user.id });

      await expect(sut.getSpaceIdsForAsset(asset.id)).resolves.toEqual([]);
    });

    it('dedupes a space reached via both a linked album and a direct add', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id, faceRecognitionEnabled: true });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: user.id, role: 'owner' });
      const { result: album } = await ctx.newAlbum({ ownerId: user.id, albumName: 'DupAlbum' });
      const { asset } = await ctx.newAsset({ ownerId: user.id });
      await ctx.newAlbumAsset({ albumId: album.id, assetId: asset.id });
      await sut.addAlbum({ spaceId: space.id, albumId: album.id, addedById: user.id });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id });

      const rows = await sut.getSpaceIdsForAsset(asset.id);
      expect(rows.map((r) => r.spaceId)).toEqual([space.id]);
    });

    it('does not return a space for an asset whose album is not linked', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      await ctx.newSharedSpace({ createdById: user.id, faceRecognitionEnabled: true });
      const { result: album } = await ctx.newAlbum({ ownerId: user.id, albumName: 'UnlinkedAlbum' });
      const { asset } = await ctx.newAsset({ ownerId: user.id });
      await ctx.newAlbumAsset({ albumId: album.id, assetId: asset.id });

      await expect(sut.getSpaceIdsForAsset(asset.id)).resolves.toEqual([]);
    });
  });

  describe('getAssetCount (album path)', () => {
    it('counts assets reachable via a linked album', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      const { result: album } = await ctx.newAlbum({ ownerId: user.id, albumName: 'CountAlbum' });
      const { asset: a1 } = await ctx.newAsset({ ownerId: user.id });
      const { asset: a2 } = await ctx.newAsset({ ownerId: user.id });
      await ctx.newAlbumAsset({ albumId: album.id, assetId: a1.id });
      await ctx.newAlbumAsset({ albumId: album.id, assetId: a2.id });
      await sut.addAlbum({ spaceId: space.id, albumId: album.id, addedById: user.id });

      await expect(sut.getAssetCount(space.id)).resolves.toBe(2);
    });

    it('dedupes an asset that is both directly added and album-linked', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      const { result: album } = await ctx.newAlbum({ ownerId: user.id, albumName: 'DedupCount' });
      const { asset: shared } = await ctx.newAsset({ ownerId: user.id });
      const { asset: albumOnly } = await ctx.newAsset({ ownerId: user.id });
      await ctx.newAlbumAsset({ albumId: album.id, assetId: shared.id });
      await ctx.newAlbumAsset({ albumId: album.id, assetId: albumOnly.id });
      await sut.addAlbum({ spaceId: space.id, albumId: album.id, addedById: user.id });
      await sut.addAssets([{ spaceId: space.id, assetId: shared.id, addedById: user.id }]);

      // `shared` is reachable two ways but must count once (union dedup) → 2 total.
      await expect(sut.getAssetCount(space.id)).resolves.toBe(2);
    });

    it('excludes deleted album assets', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      const { result: album } = await ctx.newAlbum({ ownerId: user.id, albumName: 'FilterCount' });
      const { asset: ok } = await ctx.newAsset({ ownerId: user.id });
      const { asset: gone } = await ctx.newAsset({ ownerId: user.id, deletedAt: new Date() });
      await ctx.newAlbumAsset({ albumId: album.id, assetId: ok.id });
      await ctx.newAlbumAsset({ albumId: album.id, assetId: gone.id });
      await sut.addAlbum({ spaceId: space.id, albumId: album.id, addedById: user.id });

      await expect(sut.getAssetCount(space.id)).resolves.toBe(1);
    });

    // albums-7: card metrics must match the timeline — an album linked with showInTimeline=false
    // must NOT inflate the space-card asset count (the space timeline never surfaces it).
    it('excludes album assets whose link is off-timeline (showInTimeline = false)', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      const { result: album } = await ctx.newAlbum({ ownerId: user.id, albumName: 'OffTimelineCount' });
      const { asset } = await ctx.newAsset({ ownerId: user.id });
      await ctx.newAlbumAsset({ albumId: album.id, assetId: asset.id });
      await sut.addAlbum({ spaceId: space.id, albumId: album.id, addedById: user.id, showInTimeline: false });

      await expect(sut.getAssetCount(space.id)).resolves.toBe(0);
    });
  });

  // C5 investigation resolved SAFE: the album arm carries the same trash (asset.deletedAt IS NULL)
  // and visibility predicates as the direct/library arms, symmetrically, on every count/preview
  // query. Pin it so a future album-arm rewrite can't silently start over/under-surfacing trashed
  // album assets.
  describe('C5 album-arm trash parity', () => {
    it('a soft-deleted album asset drops out of getAssetCount / getAssetSummary / isAssetInSpace', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      const { result: album } = await ctx.newAlbum({ ownerId: user.id, albumName: 'C5TrashParity' });
      const { asset } = await ctx.newAsset({ ownerId: user.id, thumbhash: Buffer.from('thumb1') });
      await ctx.newAlbumAsset({ albumId: album.id, assetId: asset.id });
      await sut.addAlbum({ spaceId: space.id, albumId: album.id, addedById: user.id, showInTimeline: true });

      await expect(sut.getAssetCount(space.id)).resolves.toBe(1);
      await expect(sut.isAssetInSpace(space.id, asset.id)).resolves.toBe(true);

      await ctx.softDeleteAsset(asset.id);

      await expect(sut.getAssetCount(space.id)).resolves.toBe(0);
      await expect(sut.isAssetInSpace(space.id, asset.id)).resolves.toBe(false);
      await expect(sut.getAssetSummary(space.id, 4)).resolves.toEqual({ count: 0, recentAssets: [] });
    });
  });

  describe('people projection — album-linked space', () => {
    it('getSpaceRepresentativeFaces returns album-linked faces', async () => {
      const { ctx, sut } = setup();
      const { space, person, assetFace } = await seedAlbumPerson(ctx, sut);

      const faces = await sut.getSpaceRepresentativeFaces({
        spaceId: space.id,
        personId: person.id,
        take: 50,
        skip: 0,
      });

      expect(faces.map((f) => f.id)).toContain(assetFace.id);
    });

    it('getSpacePersonStatistics counts album-linked assets and faces', async () => {
      const { ctx, sut } = setup();
      const { space, person } = await seedAlbumPerson(ctx, sut);

      await expect(sut.getSpacePersonStatistics(space.id, person.id)).resolves.toEqual({ assets: 1, faces: 1 });
    });

    it('countPersonsBySpaceId includes album faces in detectedFaceCount and date-filtered totals', async () => {
      const { ctx, sut } = setup();
      const takenAt = new Date('2024-06-15T12:00:00.000Z');
      const { space, person } = await seedAlbumPerson(ctx, sut, { localDateTime: takenAt });

      const base = await sut.countPersonsBySpaceId(space.id, {});
      expect(base.total).toBeGreaterThanOrEqual(1);
      expect(base.detectedFaceCount).toBe(1);

      const inRange = await sut.countPersonsBySpaceId(space.id, {
        takenAfter: new Date('2024-06-01T00:00:00.000Z'),
        takenBefore: new Date('2024-07-01T00:00:00.000Z'),
      });
      expect(inRange.total).toBe(1);

      const outOfRange = await sut.countPersonsBySpaceId(space.id, {
        takenAfter: new Date('2025-01-01T00:00:00.000Z'),
        takenBefore: new Date('2025-02-01T00:00:00.000Z'),
      });
      expect(outOfRange.total).toBe(0);
      expect(person.id).toBeDefined();
    });

    it('getPeopleFaceStatisticsBySpaceId includes album-linked faces', async () => {
      const { ctx, sut } = setup();
      const { space } = await seedAlbumPerson(ctx, sut);

      const stats = await sut.getPeopleFaceStatisticsBySpaceId(space.id, {});
      expect(stats.detectedFaceCount).toBe(1);
      expect(stats.assignedVisibleFaceCount).toBe(1);
    });

    it('getPersonsBySpaceId lists an album-only person, honoring date filters', async () => {
      const { ctx, sut } = setup();
      const takenAt = new Date('2024-06-15T12:00:00.000Z');
      const { space, person } = await seedAlbumPerson(ctx, sut, { localDateTime: takenAt });

      const all = await sut.getPersonsBySpaceId(space.id, {});
      expect(all.map((p) => p.id)).toContain(person.id);

      const inRange = await sut.getPersonsBySpaceId(space.id, {
        takenAfter: new Date('2024-06-01T00:00:00.000Z'),
        takenBefore: new Date('2024-07-01T00:00:00.000Z'),
      });
      expect(inRange.map((p) => p.id)).toContain(person.id);

      const outOfRange = await sut.getPersonsBySpaceId(space.id, {
        takenAfter: new Date('2025-01-01T00:00:00.000Z'),
        takenBefore: new Date('2025-02-01T00:00:00.000Z'),
      });
      expect(outOfRange.map((p) => p.id)).not.toContain(person.id);
    });

    it('getSpaceRepresentativeFaceForUpdate can select an album-linked face', async () => {
      const { ctx, sut } = setup();
      const { space, person, assetFace } = await seedAlbumPerson(ctx, sut);

      const result = await sut.getSpaceRepresentativeFaceForUpdate({
        spaceId: space.id,
        personId: person.id,
        assetFaceId: assetFace.id,
      });

      expect(result?.id).toBe(assetFace.id);
    });

    it('getIdentityEvidenceForSpacePerson includes album-linked faces', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id, faceRecognitionEnabled: true });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: user.id, role: 'owner' });
      const { result: album } = await ctx.newAlbum({ ownerId: user.id, albumName: 'EvidenceAlbum' });
      const { asset } = await ctx.newAsset({ ownerId: user.id, visibility: AssetVisibility.Timeline });
      await ctx.newAlbumAsset({ albumId: album.id, assetId: asset.id });
      await sut.addAlbum({ spaceId: space.id, albumId: album.id, addedById: user.id });

      const identity = await ctx.database
        .insertInto('face_identity')
        .values({ type: 'person' })
        .returningAll()
        .executeTakeFirstOrThrow();
      const { result: immichPerson } = await ctx.newPerson({ ownerId: user.id, identityId: identity.id });
      const { assetFace } = await ctx.newAssetFace({ assetId: asset.id, personGroupId: immichPerson.personGroupId });
      const spacePerson = await sut.createPerson({
        spaceId: space.id,
        name: 'Album Alice',
        representativeFaceId: null,
      });
      await sut.addPersonFaces([{ personId: spacePerson.id, assetFaceId: assetFace.id }], { skipRecount: true });

      const evidence = await sut.getIdentityEvidenceForSpacePerson(space.id, spacePerson.id);
      expect(evidence.map((e) => e.identityId)).toContain(identity.id);
    });

    it('does not double-count a person whose asset is both album-linked and direct-added', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id, faceRecognitionEnabled: true });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: user.id, role: 'owner' });
      const { result: album } = await ctx.newAlbum({ ownerId: user.id, albumName: 'MultiPath' });
      const { asset } = await ctx.newAsset({ ownerId: user.id, visibility: AssetVisibility.Timeline });
      await ctx.newAlbumAsset({ albumId: album.id, assetId: asset.id });
      await sut.addAlbum({ spaceId: space.id, albumId: album.id, addedById: user.id });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id, addedById: user.id });
      const { assetFace } = await ctx.newAssetFace({ assetId: asset.id });
      const q = await sut.createPerson({ spaceId: space.id, name: 'Multi Q', representativeFaceId: null });
      await sut.addPersonFaces([{ personId: q.id, assetFaceId: assetFace.id }], { skipRecount: true });

      await expect(sut.getSpacePersonStatistics(space.id, q.id)).resolves.toEqual({ assets: 1, faces: 1 });
      const people = await sut.getPersonsBySpaceId(space.id, {});
      expect(people.filter((p) => p.id === q.id)).toHaveLength(1);
    });

    it('hides an album-only person when the linked album is soft-deleted', async () => {
      const { ctx, sut } = setup();
      const takenAt = new Date('2024-06-15T12:00:00.000Z');
      const { space, person, album } = await seedAlbumPerson(ctx, sut, { localDateTime: takenAt });

      await ctx.softDeleteAlbum(album.id);

      await expect(sut.getSpacePersonStatistics(space.id, person.id)).resolves.toEqual({ assets: 0, faces: 0 });
      const dated = await sut.getPersonsBySpaceId(space.id, {
        takenAfter: new Date('2024-06-01T00:00:00.000Z'),
        takenBefore: new Date('2024-07-01T00:00:00.000Z'),
      });
      expect(dated.map((p) => p.id)).not.toContain(person.id);
      await expect(
        sut.getSpaceRepresentativeFaces({ spaceId: space.id, personId: person.id, take: 50, skip: 0 }),
      ).resolves.toEqual([]);
    });
  });

  // ==========================================
  // getSpacePersonAssetAdderIds — faces F4
  // ==========================================

  describe('getSpacePersonAssetAdderIds — album adder (faces F4)', () => {
    it('includes the album-linker as an asset adder for an album-only space person', async () => {
      const { ctx, sut } = setup();
      const { user, space, person } = await seedAlbumPerson(ctx, sut);

      const result = await sut.getSpacePersonAssetAdderIds(space.id, person.id);

      expect(result).toContain(user.id);
    });

    it('does not surface a different space album-linker for an unrelated space person', async () => {
      const { ctx, sut } = setup();
      // seed two independent album-linked spaces
      const { user: user1, space: space1, person: person1 } = await seedAlbumPerson(ctx, sut);
      const { user: user2, space: space2, person: person2 } = await seedAlbumPerson(ctx, sut);

      const result1 = await sut.getSpacePersonAssetAdderIds(space1.id, person1.id);
      const result2 = await sut.getSpacePersonAssetAdderIds(space2.id, person2.id);

      expect(result1).toContain(user1.id);
      expect(result1).not.toContain(user2.id);
      expect(result2).toContain(user2.id);
      expect(result2).not.toContain(user1.id);
    });
  });

  // ==========================================
  // isFaceInSpace — rep-face thumbnail guards
  // ==========================================

  describe('isFaceInSpace — visibility guards', () => {
    // -- direct arm --

    it('direct arm: returns true for a Timeline asset face', async () => {
      const { ctx, sut } = setup();
      const { space, assetFace } = await seedDirectFace(ctx, sut, AssetVisibility.Timeline);
      await expect(sut.isFaceInSpace(space.id, assetFace.id)).resolves.toBe(true);
    });

    it('direct arm: returns true for an Archive asset face (Archive is shareable)', async () => {
      const { ctx, sut } = setup();
      const { space, assetFace } = await seedDirectFace(ctx, sut, AssetVisibility.Archive);
      await expect(sut.isFaceInSpace(space.id, assetFace.id)).resolves.toBe(true);
    });

    it('direct arm: returns false for a Hidden asset face', async () => {
      const { ctx, sut } = setup();
      const { space, assetFace } = await seedDirectFace(ctx, sut, AssetVisibility.Hidden);
      await expect(sut.isFaceInSpace(space.id, assetFace.id)).resolves.toBe(false);
    });

    it('direct arm: returns false for a Locked asset face', async () => {
      const { ctx, sut } = setup();
      const { space, assetFace } = await seedDirectFace(ctx, sut, AssetVisibility.Locked);
      await expect(sut.isFaceInSpace(space.id, assetFace.id)).resolves.toBe(false);
    });

    it('direct arm: returns false for a soft-deleted asset face', async () => {
      const { ctx, sut } = setup();
      const { space, assetFace } = await seedDirectFace(ctx, sut, AssetVisibility.Timeline, /* softDelete */ true);
      await expect(sut.isFaceInSpace(space.id, assetFace.id)).resolves.toBe(false);
    });

    it('direct arm: added-then-flipped — face no longer served after asset flips Hidden', async () => {
      const { ctx, sut } = setup();
      const { space, asset, assetFace } = await seedDirectFace(ctx, sut, AssetVisibility.Timeline);

      // Confirm it's initially accessible
      await expect(sut.isFaceInSpace(space.id, assetFace.id)).resolves.toBe(true);

      // Flip asset to Hidden
      await ctx.database
        .updateTable('asset')
        .set({ visibility: AssetVisibility.Hidden })
        .where('id', '=', asset.id)
        .execute();

      await expect(sut.isFaceInSpace(space.id, assetFace.id)).resolves.toBe(false);
    });

    // -- library arm --

    it('library arm: returns true for a Timeline asset face', async () => {
      const { ctx, sut } = setup();
      const { space, assetFace } = await seedLibraryFace(ctx, sut, AssetVisibility.Timeline);
      await expect(sut.isFaceInSpace(space.id, assetFace.id)).resolves.toBe(true);
    });

    it('library arm: returns true for an Archive asset face', async () => {
      const { ctx, sut } = setup();
      const { space, assetFace } = await seedLibraryFace(ctx, sut, AssetVisibility.Archive);
      await expect(sut.isFaceInSpace(space.id, assetFace.id)).resolves.toBe(true);
    });

    it('library arm: returns false for a Hidden asset face', async () => {
      const { ctx, sut } = setup();
      const { space, assetFace } = await seedLibraryFace(ctx, sut, AssetVisibility.Hidden);
      await expect(sut.isFaceInSpace(space.id, assetFace.id)).resolves.toBe(false);
    });

    it('library arm: returns false for a Locked asset face', async () => {
      const { ctx, sut } = setup();
      const { space, assetFace } = await seedLibraryFace(ctx, sut, AssetVisibility.Locked);
      await expect(sut.isFaceInSpace(space.id, assetFace.id)).resolves.toBe(false);
    });

    // -- album arm --

    it('album arm: returns true for a Timeline asset face in a showInTimeline album', async () => {
      const { ctx, sut } = setup();
      const { space, assetFace } = await seedAlbumFace(ctx, sut, {
        visibility: AssetVisibility.Timeline,
        showInTimeline: true,
      });
      await expect(sut.isFaceInSpace(space.id, assetFace.id)).resolves.toBe(true);
    });

    it('album arm: returns true for an Archive asset face in a showInTimeline album', async () => {
      const { ctx, sut } = setup();
      const { space, assetFace } = await seedAlbumFace(ctx, sut, {
        visibility: AssetVisibility.Archive,
        showInTimeline: true,
      });
      await expect(sut.isFaceInSpace(space.id, assetFace.id)).resolves.toBe(true);
    });

    it('album arm: returns false for a Hidden asset face in a showInTimeline album', async () => {
      const { ctx, sut } = setup();
      const { space, assetFace } = await seedAlbumFace(ctx, sut, {
        visibility: AssetVisibility.Hidden,
        showInTimeline: true,
      });
      await expect(sut.isFaceInSpace(space.id, assetFace.id)).resolves.toBe(false);
    });

    it('album arm: returns false for a Locked asset face in a showInTimeline album', async () => {
      const { ctx, sut } = setup();
      const { space, assetFace } = await seedAlbumFace(ctx, sut, {
        visibility: AssetVisibility.Locked,
        showInTimeline: true,
      });
      await expect(sut.isFaceInSpace(space.id, assetFace.id)).resolves.toBe(false);
    });

    it('album arm: returns false for a showInTimeline=false album asset face', async () => {
      const { ctx, sut } = setup();
      const { space, assetFace } = await seedAlbumFace(ctx, sut, {
        visibility: AssetVisibility.Timeline,
        showInTimeline: false,
      });
      await expect(sut.isFaceInSpace(space.id, assetFace.id)).resolves.toBe(false);
    });

    it('album arm: returns false for a soft-deleted album asset face', async () => {
      const { ctx, sut } = setup();
      const { space, assetFace } = await seedAlbumFace(ctx, sut, {
        visibility: AssetVisibility.Timeline,
        showInTimeline: true,
        softDeleteAlbum: true,
      });
      await expect(sut.isFaceInSpace(space.id, assetFace.id)).resolves.toBe(false);
    });

    // -- regression: manual rep-face path (getSpaceRepresentativeFaceForUpdate) still works --

    it('regression: getSpaceRepresentativeFaceForUpdate still returns a face (manual path unaffected)', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id, faceRecognitionEnabled: true });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: user.id, role: 'owner' });
      const { asset } = await ctx.newAsset({ ownerId: user.id, visibility: AssetVisibility.Timeline });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id });
      // assetFace isVisible defaults to true; getSpaceRepresentativeFaceForUpdate requires it
      const { assetFace } = await ctx.newAssetFace({ assetId: asset.id });
      const person = await sut.createPerson({
        spaceId: space.id,
        name: 'Manual Rep',
        representativeFaceId: assetFace.id,
        representativeFaceSource: 'manual',
      });
      // getSpaceRepresentativeFaceForUpdate joins shared_space_person_face — register the face
      await sut.addPersonFaces([{ personId: person.id, assetFaceId: assetFace.id }], { skipRecount: true });

      const face = await sut.getSpaceRepresentativeFaceForUpdate({
        spaceId: space.id,
        personId: person.id,
        assetFaceId: assetFace.id,
      });

      expect(face).not.toBeNull();
      expect(face?.id).toBe(assetFace.id);
    });
  });
});

// ---------------------------------------------------------------------------
// getPersonAssetIds — visibility scoping (Slice 8)
// ---------------------------------------------------------------------------

describe('getPersonAssetIds — visibility scoping', () => {
  it('returns Timeline and Archive asset ids; excludes Hidden and Locked', async () => {
    const { ctx, sut } = setup();
    const { user: owner } = await ctx.newUser();
    const { space } = await ctx.newSharedSpace({ createdById: owner.id });

    const { asset: timeline } = await ctx.newAsset({ ownerId: owner.id, visibility: AssetVisibility.Timeline });
    const { asset: archive } = await ctx.newAsset({ ownerId: owner.id, visibility: AssetVisibility.Archive });
    const { asset: hidden } = await ctx.newAsset({ ownerId: owner.id, visibility: AssetVisibility.Hidden });
    const { asset: locked } = await ctx.newAsset({ ownerId: owner.id, visibility: AssetVisibility.Locked });

    for (const assetId of [timeline.id, archive.id, hidden.id, locked.id]) {
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId });
    }

    const { assetFace: faceTimeline } = await ctx.newAssetFace({ assetId: timeline.id });
    const { assetFace: faceArchive } = await ctx.newAssetFace({ assetId: archive.id });
    const { assetFace: faceHidden } = await ctx.newAssetFace({ assetId: hidden.id });
    const { assetFace: faceLocked } = await ctx.newAssetFace({ assetId: locked.id });

    const spacePerson = await sut.createPerson({
      spaceId: space.id,
      name: '',
      representativeFaceId: null,
      type: 'person',
    });
    await sut.addPersonFaces(
      [faceTimeline, faceArchive, faceHidden, faceLocked].map((f) => ({ personId: spacePerson.id, assetFaceId: f.id })),
      { skipRecount: true },
    );

    const result = await sut.getPersonAssetIds(spacePerson.id);
    const ids = result.map((r) => r.assetId);

    expect(ids).toContain(timeline.id);
    expect(ids).toContain(archive.id);
    expect(ids).not.toContain(hidden.id);
    expect(ids).not.toContain(locked.id);
  });

  it('excludes soft-deleted assets', async () => {
    const { ctx, sut } = setup();
    const { user: owner } = await ctx.newUser();
    const { space } = await ctx.newSharedSpace({ createdById: owner.id });

    const { asset } = await ctx.newAsset({ ownerId: owner.id, visibility: AssetVisibility.Timeline });
    await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id });

    const { assetFace } = await ctx.newAssetFace({ assetId: asset.id });
    const spacePerson = await sut.createPerson({
      spaceId: space.id,
      name: '',
      representativeFaceId: null,
      type: 'person',
    });
    await sut.addPersonFaces([{ personId: spacePerson.id, assetFaceId: assetFace.id }], { skipRecount: true });

    // Before: present
    const before = await sut.getPersonAssetIds(spacePerson.id);
    expect(before.map((r) => r.assetId)).toContain(asset.id);

    await ctx.softDeleteAsset(asset.id);

    // After: gone
    const after = await sut.getPersonAssetIds(spacePerson.id);
    expect(after.map((r) => r.assetId)).not.toContain(asset.id);
  });

  it('excludes asset in showInTimeline=false album (album path)', async () => {
    const { ctx, sut } = setup();
    const { user: owner } = await ctx.newUser();
    const { space } = await ctx.newSharedSpace({ createdById: owner.id });

    const { result: album } = await ctx.newAlbum({ ownerId: owner.id, albumName: 'NoShowAlbum' });
    await ctx.newSharedSpaceAlbum({ spaceId: space.id, albumId: album.id, showInTimeline: false });

    const { asset } = await ctx.newAsset({ ownerId: owner.id, visibility: AssetVisibility.Timeline });
    await ctx.newAlbumAsset({ albumId: album.id, assetId: asset.id });

    const { assetFace } = await ctx.newAssetFace({ assetId: asset.id });
    const spacePerson = await sut.createPerson({
      spaceId: space.id,
      name: '',
      representativeFaceId: null,
      type: 'person',
    });
    await sut.addPersonFaces([{ personId: spacePerson.id, assetFaceId: assetFace.id }], { skipRecount: true });

    const result = await sut.getPersonAssetIds(spacePerson.id);
    expect(result.map((r) => r.assetId)).not.toContain(asset.id);
  });

  it('excludes asset in soft-deleted album (album path)', async () => {
    const { ctx, sut } = setup();
    const { user: owner } = await ctx.newUser();
    const { space } = await ctx.newSharedSpace({ createdById: owner.id });

    const { result: album } = await ctx.newAlbum({ ownerId: owner.id, albumName: 'DeletedAlbumPerson' });
    await ctx.newSharedSpaceAlbum({ spaceId: space.id, albumId: album.id, showInTimeline: true });

    const { asset } = await ctx.newAsset({ ownerId: owner.id, visibility: AssetVisibility.Timeline });
    await ctx.newAlbumAsset({ albumId: album.id, assetId: asset.id });

    const { assetFace } = await ctx.newAssetFace({ assetId: asset.id });
    const spacePerson = await sut.createPerson({
      spaceId: space.id,
      name: '',
      representativeFaceId: null,
      type: 'person',
    });
    await sut.addPersonFaces([{ personId: spacePerson.id, assetFaceId: assetFace.id }], { skipRecount: true });

    await ctx.softDeleteAlbum(album.id);

    const result = await sut.getPersonAssetIds(spacePerson.id);
    expect(result.map((r) => r.assetId)).not.toContain(asset.id);
  });

  it('excludes isOffline=true library asset', async () => {
    const { ctx, sut } = setup();
    const { user: owner } = await ctx.newUser();
    const { space } = await ctx.newSharedSpace({ createdById: owner.id });
    const { library } = await ctx.newLibrary({ ownerId: owner.id });
    await ctx.newSharedSpaceLibrary({ spaceId: space.id, libraryId: library.id });

    const { asset } = await ctx.newAsset({
      ownerId: owner.id,
      libraryId: library.id,
      visibility: AssetVisibility.Timeline,
      isOffline: true,
    });

    const { assetFace } = await ctx.newAssetFace({ assetId: asset.id });
    const spacePerson = await sut.createPerson({
      spaceId: space.id,
      name: '',
      representativeFaceId: null,
      type: 'person',
    });
    await sut.addPersonFaces([{ personId: spacePerson.id, assetFaceId: assetFace.id }], { skipRecount: true });

    const result = await sut.getPersonAssetIds(spacePerson.id);
    expect(result.map((r) => r.assetId)).not.toContain(asset.id);
  });

  it('added-then-flipped: asset id disappears after flip to Hidden', async () => {
    const { ctx, sut } = setup();
    const { user: owner } = await ctx.newUser();
    const { space } = await ctx.newSharedSpace({ createdById: owner.id });

    const { asset } = await ctx.newAsset({ ownerId: owner.id, visibility: AssetVisibility.Timeline });
    await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id });

    const { assetFace } = await ctx.newAssetFace({ assetId: asset.id });
    const spacePerson = await sut.createPerson({
      spaceId: space.id,
      name: '',
      representativeFaceId: null,
      type: 'person',
    });
    await sut.addPersonFaces([{ personId: spacePerson.id, assetFaceId: assetFace.id }], { skipRecount: true });

    const before = await sut.getPersonAssetIds(spacePerson.id);
    expect(before.map((r) => r.assetId)).toContain(asset.id);

    await defaultDatabase
      .updateTable('asset')
      .set({ visibility: AssetVisibility.Hidden })
      .where('id', '=', asset.id)
      .execute();

    const after = await sut.getPersonAssetIds(spacePerson.id);
    expect(after.map((r) => r.assetId)).not.toContain(asset.id);
  });

  describe('getFilteredMapMarkers', () => {
    // D4: the album map matches the album GRID, which uses withDefaultVisibility
    // (Archive | Timeline). An archived, geotagged album asset must therefore be pinned —
    // and NOTHING else may be widened in with it.
    describe("visibility parity with the album grid ('timeline-or-archive')", () => {
      it('pins Timeline and Archive album assets and excludes Hidden, Locked and Trashed ones', async () => {
        const { ctx, sut } = setup();
        const { user } = await ctx.newUser();

        const timeline = await newGeotaggedAsset(ctx, { ownerId: user.id, visibility: AssetVisibility.Timeline });
        const archived = await newGeotaggedAsset(ctx, { ownerId: user.id, visibility: AssetVisibility.Archive });
        const hidden = await newGeotaggedAsset(ctx, { ownerId: user.id, visibility: AssetVisibility.Hidden });
        const locked = await newGeotaggedAsset(ctx, { ownerId: user.id, visibility: AssetVisibility.Locked });
        const trashed = await newGeotaggedAsset(ctx, { ownerId: user.id, deletedAt: new Date() });

        const { album } = await ctx.newAlbum({ ownerId: user.id }, [
          timeline.id,
          archived.id,
          hidden.id,
          locked.id,
          trashed.id,
        ]);

        // The album-boundary shape used by shared-space.service.ts getFilteredMapMarkers:
        // album ACCESS is the scope (no userIds), visibility matches the grid.
        const markers = await sut.getFilteredMapMarkers({
          albumIds: [album.id],
          albumAccessIsBoundary: true,
          visibility: 'timeline-or-archive',
        });

        const ids = markers.map(({ id }) => id);
        expect(ids).toContain(timeline.id);
        expect(ids).toContain(archived.id);
        expect(ids).not.toContain(hidden.id);
        expect(ids).not.toContain(locked.id);
        expect(ids).not.toContain(trashed.id);
      });

      it('keeps a concrete Timeline visibility exact (the non-album map branch is unchanged)', async () => {
        const { ctx, sut } = setup();
        const { user } = await ctx.newUser();

        const timeline = await newGeotaggedAsset(ctx, { ownerId: user.id, visibility: AssetVisibility.Timeline });
        const archived = await newGeotaggedAsset(ctx, { ownerId: user.id, visibility: AssetVisibility.Archive });

        const markers = await sut.getFilteredMapMarkers({
          userIds: [user.id],
          visibility: AssetVisibility.Timeline,
        });

        const ids = markers.map(({ id }) => id);
        expect(ids).toContain(timeline.id);
        expect(ids).not.toContain(archived.id);
      });
    });

    // ILIKE wildcard escaping: `_` and `%` in a user-supplied filter must match literally,
    // exactly as they do on the time-bucket/timeline path (asset.repository.ts).
    describe('text filters treat ILIKE wildcards literally', () => {
      it('does not let `_` in an originalFileName filter act as a single-char wildcard', async () => {
        const { ctx, sut } = setup();
        const { user } = await ctx.newUser();

        const underscore = await newGeotaggedAsset(ctx, { ownerId: user.id, originalFileName: 'IMG_0001.jpg' });
        const dash = await newGeotaggedAsset(ctx, { ownerId: user.id, originalFileName: 'IMG-0001.jpg' });

        const markers = await sut.getFilteredMapMarkers({
          userIds: [user.id],
          visibility: AssetVisibility.Timeline,
          originalFileName: 'IMG_0001',
        });

        const ids = markers.map(({ id }) => id);
        expect(ids).toContain(underscore.id);
        expect(ids).not.toContain(dash.id);
      });

      it('treats `%` in a filter value as a literal instead of matching everything', async () => {
        const { ctx, sut } = setup();
        const { user } = await ctx.newUser();

        const percent = await newGeotaggedAsset(ctx, { ownerId: user.id, originalFileName: 'battery-100%.jpg' });
        const plain = await newGeotaggedAsset(ctx, { ownerId: user.id, originalFileName: 'battery-full.jpg' });

        const markers = await sut.getFilteredMapMarkers({
          userIds: [user.id],
          visibility: AssetVisibility.Timeline,
          originalFileName: '%',
        });

        const ids = markers.map(({ id }) => id);
        expect(ids).toContain(percent.id);
        expect(ids).not.toContain(plain.id);
      });

      it('does not let `_` in a description filter act as a single-char wildcard', async () => {
        const { ctx, sut } = setup();
        const { user } = await ctx.newUser();

        const { asset: underscore } = await ctx.newAsset({ ownerId: user.id });
        await ctx.newExif({
          assetId: underscore.id,
          latitude: 48.86,
          longitude: 2.35,
          description: 'trip_2024',
        });
        const { asset: dash } = await ctx.newAsset({ ownerId: user.id });
        await ctx.newExif({ assetId: dash.id, latitude: 48.86, longitude: 2.35, description: 'trip-2024' });

        const markers = await sut.getFilteredMapMarkers({
          userIds: [user.id],
          visibility: AssetVisibility.Timeline,
          description: 'trip_2024',
        });

        const ids = markers.map(({ id }) => id);
        expect(ids).toContain(underscore.id);
        expect(ids).not.toContain(dash.id);
      });
    });
  });

  // #1115: AssetService.get resolves an asset with no space context through this lookup, and the Info
  // panel's person chip then filters /photos by the resolved space's `space-person:` token. /photos
  // only honours tokens from spaces the viewer shows on their timeline, so the pick must prefer those.
  // A space reaches an asset through three arms here (a direct shared_space_asset row, a linked
  // library, or a linked album); every case runs through the first two, and the album arm has its own.
  describe('findSpaceForAssetAndUser', () => {
    type Arm = 'direct' | 'library' | 'album';

    // Ascending ids, so a case can decide which space sorts first independently of insertion order.
    const sortedIds = (count: number) => Array.from({ length: count }, () => newUuid()).sort();

    const setupAsset = async (assetOverrides: { isOffline?: boolean } = {}) => {
      const { ctx, sut } = setup();
      const { user: owner } = await ctx.newUser();
      const { user: viewer } = await ctx.newUser();
      const { library } = await ctx.newLibrary({ ownerId: owner.id });
      const { asset } = await ctx.newAsset({ ownerId: owner.id, libraryId: library.id, ...assetOverrides });

      const addSpace = async (input: {
        id: string;
        arms: Arm[];
        viewerTimeline?: boolean;
        ownerTimeline?: boolean;
        viewerIsMember?: boolean;
      }) => {
        const { space } = await ctx.newSharedSpace({ id: input.id, createdById: owner.id });
        await ctx.newSharedSpaceMember({
          spaceId: space.id,
          userId: owner.id,
          role: SharedSpaceRole.Owner,
          showInTimeline: input.ownerTimeline ?? true,
        });
        if (input.viewerIsMember ?? true) {
          await ctx.newSharedSpaceMember({
            spaceId: space.id,
            userId: viewer.id,
            role: SharedSpaceRole.Viewer,
            showInTimeline: input.viewerTimeline ?? true,
          });
        }
        if (input.arms.includes('direct')) {
          await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id, addedById: owner.id });
        }
        if (input.arms.includes('library')) {
          await ctx.newSharedSpaceLibrary({ spaceId: space.id, libraryId: library.id, addedById: owner.id });
        }
        if (input.arms.includes('album')) {
          const { result: album } = await ctx.newAlbum({ ownerId: owner.id, albumName: 'Linked' });
          await ctx.newAlbumAsset({ albumId: album.id, assetId: asset.id });
          await ctx.newSharedSpaceAlbum({ spaceId: space.id, albumId: album.id, addedById: owner.id });
        }
        return space;
      };

      return { ctx, sut, owner, viewer, asset, addSpace };
    };

    it('returns undefined when the asset is in no space', async () => {
      const { sut, viewer, asset } = await setupAsset();

      await expect(sut.findSpaceForAssetAndUser(asset.id, viewer.id)).resolves.toBeUndefined();
    });

    it.each<Arm>(['direct', 'library'])(
      'returns undefined when the viewer is not a member of the space holding the asset (%s)',
      async (arm) => {
        const { sut, viewer, asset, addSpace } = await setupAsset();
        await addSpace({ id: newUuid(), arms: [arm], viewerIsMember: false });

        await expect(sut.findSpaceForAssetAndUser(asset.id, viewer.id)).resolves.toBeUndefined();
      },
    );

    it.each<Arm>(['direct', 'library'])(
      'still resolves a sole space the viewer hides from their timeline (%s)',
      async (arm) => {
        const { sut, viewer, asset, addSpace } = await setupAsset();
        const space = await addSpace({ id: newUuid(), arms: [arm], viewerTimeline: false });

        // The preference is an ordering, not a filter: space people must still resolve for the asset.
        await expect(sut.findSpaceForAssetAndUser(asset.id, viewer.id)).resolves.toEqual({ spaceId: space.id });
      },
    );

    const armPairs: Array<{ hiddenArm: Arm; timelineArm: Arm }> = [
      { hiddenArm: 'direct', timelineArm: 'direct' },
      { hiddenArm: 'library', timelineArm: 'library' },
      { hiddenArm: 'direct', timelineArm: 'library' },
      { hiddenArm: 'library', timelineArm: 'direct' },
    ];

    it.each(
      armPairs.flatMap((pair) => [
        { ...pair, hiddenIdIsLower: true },
        { ...pair, hiddenIdIsLower: false },
      ]),
    )(
      'prefers the timeline-enabled space (hidden via $hiddenArm, timeline via $timelineArm, hidden id lower: $hiddenIdIsLower)',
      async ({ hiddenArm, timelineArm, hiddenIdIsLower }) => {
        const { sut, viewer, asset, addSpace } = await setupAsset();
        const [lowerId, higherId] = sortedIds(2);

        await addSpace({ id: hiddenIdIsLower ? lowerId : higherId, arms: [hiddenArm], viewerTimeline: false });
        const timelineSpace = await addSpace({ id: hiddenIdIsLower ? higherId : lowerId, arms: [timelineArm] });

        await expect(sut.findSpaceForAssetAndUser(asset.id, viewer.id)).resolves.toEqual({
          spaceId: timelineSpace.id,
        });
      },
    );

    it.each([
      { label: 'all timeline-enabled', viewerTimeline: true },
      { label: 'all hidden from the timeline', viewerTimeline: false },
    ])('breaks a tie on the lowest space id, whatever the insertion order ($label)', async ({ viewerTimeline }) => {
      const { sut, viewer, asset, addSpace } = await setupAsset();
      const [lowestId, middleId, highestId] = sortedIds(3);

      // Inserted highest-first, across both arms, so neither insertion order nor arm can explain the pick.
      await addSpace({ id: highestId, arms: ['direct'], viewerTimeline });
      await addSpace({ id: middleId, arms: ['library'], viewerTimeline });
      await addSpace({ id: lowestId, arms: ['direct'], viewerTimeline });

      for (let attempt = 0; attempt < 3; attempt++) {
        await expect(sut.findSpaceForAssetAndUser(asset.id, viewer.id)).resolves.toEqual({ spaceId: lowestId });
      }
    });

    it.each([
      { hiddenArm: 'direct' as Arm, timelineArm: 'album' as Arm },
      { hiddenArm: 'album' as Arm, timelineArm: 'library' as Arm },
    ])(
      'prefers the timeline-enabled space across the linked-album arm (hidden via $hiddenArm, timeline via $timelineArm)',
      async ({ hiddenArm, timelineArm }) => {
        const { sut, viewer, asset, addSpace } = await setupAsset();
        const [lowerId, higherId] = sortedIds(2);

        await addSpace({ id: lowerId, arms: [hiddenArm], viewerTimeline: false });
        const timelineSpace = await addSpace({ id: higherId, arms: [timelineArm] });

        await expect(sut.findSpaceForAssetAndUser(asset.id, viewer.id)).resolves.toEqual({
          spaceId: timelineSpace.id,
        });
      },
    );

    it('prefers the timeline-enabled space among several hidden ones', async () => {
      const { sut, viewer, asset, addSpace } = await setupAsset();
      const [firstId, secondId, thirdId, fourthId] = sortedIds(4);

      await addSpace({ id: firstId, arms: ['direct'], viewerTimeline: false });
      await addSpace({ id: secondId, arms: ['library'], viewerTimeline: false });
      await addSpace({ id: fourthId, arms: ['direct'], viewerTimeline: false });
      const timelineSpace = await addSpace({ id: thirdId, arms: ['library'] });

      await expect(sut.findSpaceForAssetAndUser(asset.id, viewer.id)).resolves.toEqual({ spaceId: timelineSpace.id });
    });

    it('orders by the requesting member’s own timeline flag, not another member’s', async () => {
      const { sut, owner, viewer, asset, addSpace } = await setupAsset();
      const [lowerId, higherId] = sortedIds(2);

      // Opposite preferences: the viewer hides the lower space, the owner hides the higher one.
      await addSpace({ id: lowerId, arms: ['direct'], viewerTimeline: false, ownerTimeline: true });
      await addSpace({ id: higherId, arms: ['library'], viewerTimeline: true, ownerTimeline: false });

      await expect(sut.findSpaceForAssetAndUser(asset.id, viewer.id)).resolves.toEqual({ spaceId: higherId });
      await expect(sut.findSpaceForAssetAndUser(asset.id, owner.id)).resolves.toEqual({ spaceId: lowerId });
    });

    it('does not pick a timeline-enabled space the viewer is not a member of', async () => {
      const { sut, viewer, asset, addSpace } = await setupAsset();
      const [lowerId, higherId] = sortedIds(2);

      // The owner shows the lower space on their timeline, but the viewer has no row in it at all.
      await addSpace({ id: lowerId, arms: ['direct'], viewerIsMember: false });
      const memberSpace = await addSpace({ id: higherId, arms: ['library'], viewerTimeline: false });

      await expect(sut.findSpaceForAssetAndUser(asset.id, viewer.id)).resolves.toEqual({ spaceId: memberSpace.id });
    });

    it('counts a space reaching the asset through both arms once, with its own timeline flag', async () => {
      const { sut, viewer, asset, addSpace } = await setupAsset();
      const [lowerId, higherId] = sortedIds(2);

      await addSpace({ id: lowerId, arms: ['direct', 'library'], viewerTimeline: false });
      const timelineSpace = await addSpace({ id: higherId, arms: ['direct', 'library'] });

      await expect(sut.findSpaceForAssetAndUser(asset.id, viewer.id)).resolves.toEqual({ spaceId: timelineSpace.id });
    });

    it('ignores a library link for an offline asset, even when that space is timeline-enabled', async () => {
      const { sut, viewer, asset, addSpace } = await setupAsset({ isOffline: true });
      const [lowerId, higherId] = sortedIds(2);

      await addSpace({ id: lowerId, arms: ['library'] });
      const directSpace = await addSpace({ id: higherId, arms: ['direct'], viewerTimeline: false });

      await expect(sut.findSpaceForAssetAndUser(asset.id, viewer.id)).resolves.toEqual({ spaceId: directSpace.id });
    });

    it('returns undefined for a trashed asset through either arm', async () => {
      const { ctx, sut, viewer, asset, addSpace } = await setupAsset();
      const [lowerId, higherId] = sortedIds(2);
      await addSpace({ id: lowerId, arms: ['direct'] });
      await addSpace({ id: higherId, arms: ['library'] });

      await ctx.softDeleteAsset(asset.id);

      await expect(sut.findSpaceForAssetAndUser(asset.id, viewer.id)).resolves.toBeUndefined();
    });
  });
});
