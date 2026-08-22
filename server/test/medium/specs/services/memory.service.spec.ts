import { Kysely } from 'kysely';
import { DateTime } from 'luxon';
import { BulkIdErrorReason } from 'src/dtos/asset-ids.response.dto.js';
import { AssetFileType, MemoryType } from 'src/enum.js';
import { AccessRepository } from 'src/repositories/access.repository.js';
import { AssetRepository } from 'src/repositories/asset.repository.js';
import { ConfigRepository } from 'src/repositories/config.repository.js';
import { DatabaseRepository } from 'src/repositories/database.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { MemoryRepository } from 'src/repositories/memory.repository.js';
import { PartnerRepository } from 'src/repositories/partner.repository.js';
import { PersonRepository } from 'src/repositories/person.repository.js';
import { ResourceRepository } from 'src/repositories/resource.repository.js';
import { SystemMetadataRepository } from 'src/repositories/system-metadata.repository.js';
import { UserRepository } from 'src/repositories/user.repository.js';
import { DB } from 'src/schema/index.js';
import { MemoryService } from 'src/services/memory.service.js';
import { newMediumService } from 'test/medium.factory.js';
import { factory } from 'test/small.factory.js';
import { getKyselyDB } from 'test/utils.js';

let defaultDatabase: Kysely<DB>;

// eslint-disable-next-line unicorn/no-unnecessary-parameters
const setup = (db?: Kysely<DB>) => {
  return newMediumService(MemoryService, {
    database: db || defaultDatabase,
    real: [
      AccessRepository,
      AssetRepository,
      ConfigRepository,
      DatabaseRepository,
      MemoryRepository,
      PersonRepository,
      UserRepository,
      SystemMetadataRepository,
      UserRepository,
      PartnerRepository,
      PersonRepository,
    ],
    mock: [ResourceRepository, LoggingRepository],
  });
};

const create = async (ctx: ReturnType<typeof setup>['ctx']) => {
  const { user } = await ctx.newUser();
  const { memory } = await ctx.newMemory({ ownerId: user.id });
  const { asset } = await ctx.newAsset({ ownerId: user.id });

  return { memory, asset, user };
};

const newPersonAsset = async (
  ctx: ReturnType<typeof setup>['ctx'],
  {
    ownerId,
    personGroupId,
    localDateTime = '2024-06-13T12:00:00.000Z',
  }: { ownerId: string; personGroupId: string; localDateTime?: string },
) => {
  const assetRepo = ctx.get(AssetRepository);
  const { asset } = await ctx.newAsset({ ownerId, localDateTime });
  await Promise.all([
    ctx.newExif({ assetId: asset.id, make: 'Canon' }),
    ctx.newJobStatus({ assetId: asset.id }),
    ctx.newAssetFace({ assetId: asset.id, personGroupId }),
    assetRepo.upsertFiles([
      { assetId: asset.id, type: AssetFileType.Preview, path: '/path/to/preview.jpg' },
      { assetId: asset.id, type: AssetFileType.Thumbnail, path: '/path/to/thumbnail.jpg' },
    ]),
  ]);
  return asset;
};

describe(MemoryService.name, () => {
  describe('get', () => {
    it('should return the memory', async () => {
      const { sut, ctx } = setup();
      const { memory, user } = await create(ctx);
      const auth = factory.auth({ user });

      await expect(sut.get(auth, memory.id)).resolves.toEqual(expect.objectContaining({ id: memory.id }));
    });

    it('should not return a memory of another user', async () => {
      const { sut, ctx } = setup();
      const { memory } = await create(ctx);
      const { user: otherUser } = await ctx.newUser();
      const otherAuth = factory.auth({ user: otherUser });

      await expect(sut.get(otherAuth, memory.id)).rejects.toThrow('Not found or no memory.read access');
    });
  });

  describe('update', () => {
    it('should update the memory', async () => {
      const { sut, ctx } = setup();
      const { memory, user } = await create(ctx);
      const auth = factory.auth({ user });

      await expect(sut.get(auth, memory.id)).resolves.toEqual(expect.objectContaining({ isSaved: false }));
      await expect(sut.update(auth, memory.id, { isSaved: true })).resolves.toEqual(
        expect.objectContaining({ id: memory.id, isSaved: true }),
      );
    });

    it('should not update a memory of another user', async () => {
      const { sut, ctx } = setup();
      const { memory } = await create(ctx);
      const { user: otherUser } = await ctx.newUser();
      const otherAuth = factory.auth({ user: otherUser });

      await expect(sut.update(otherAuth, memory.id, { isSaved: true })).rejects.toThrow(
        'Not found or no memory.update access',
      );
    });
  });

  describe('remove', () => {
    it('should remove the memory', async () => {
      const { sut, ctx } = setup();
      const { memory, user } = await create(ctx);
      const auth = factory.auth({ user });

      await expect(sut.remove(auth, memory.id)).resolves.toBeUndefined();
      await expect(sut.get(auth, memory.id)).rejects.toThrow('Not found or no memory.read access');
    });

    it('should not remove a memory of another user', async () => {
      const { sut, ctx } = setup();
      const { memory, user } = await create(ctx);
      const auth = factory.auth({ user });
      const { user: otherUser } = await ctx.newUser();
      const otherAuth = factory.auth({ user: otherUser });

      await expect(sut.remove(otherAuth, memory.id)).rejects.toThrow('Not found or no memory.delete access');
      await expect(sut.get(auth, memory.id)).resolves.toEqual(expect.objectContaining({ id: memory.id }));
    });
  });

  describe('addAssets', () => {
    it('should add assets to the memory', async () => {
      const { sut, ctx } = setup();
      const { memory, asset, user } = await create(ctx);
      const auth = factory.auth({ user });

      await expect(sut.addAssets(auth, memory.id, { ids: [asset.id] })).resolves.toEqual([
        { id: asset.id, success: true },
      ]);
    });

    it('should require access to the asset', async () => {
      const { sut, ctx } = setup();
      const { memory, user } = await create(ctx);
      const auth = factory.auth({ user });
      const { user: other } = await ctx.newUser();
      const { asset: otherAsset } = await ctx.newAsset({ ownerId: other.id });

      await expect(sut.addAssets(auth, memory.id, { ids: [otherAsset.id] })).resolves.toEqual([
        { id: otherAsset.id, success: false, error: BulkIdErrorReason.NO_PERMISSION },
      ]);
    });

    it('should not add assets to a memory of another user', async () => {
      const { sut, ctx } = setup();
      const { memory, asset } = await create(ctx);
      const { user: otherUser } = await ctx.newUser();
      const otherAuth = factory.auth({ user: otherUser });

      await expect(sut.addAssets(otherAuth, memory.id, { ids: [asset.id] })).rejects.toThrow(
        'Not found or no memory.read access',
      );
    });
  });

  describe('removeAssets', () => {
    it('should remove assets from the memory', async () => {
      const { sut, ctx } = setup();
      const { memory, asset, user } = await create(ctx);
      const auth = factory.auth({ user });
      await ctx.newMemoryAsset({ memoryId: memory.id, assetId: asset.id });

      await expect(sut.removeAssets(auth, memory.id, { ids: [asset.id] })).resolves.toEqual([
        { id: asset.id, success: true },
      ]);
    });

    it('should only remove assets that are in the memory', async () => {
      const { sut, ctx } = setup();
      const { memory, asset, user } = await create(ctx);
      const auth = factory.auth({ user });

      await expect(sut.removeAssets(auth, memory.id, { ids: [asset.id] })).resolves.toEqual([
        { id: asset.id, success: false, error: BulkIdErrorReason.NOT_FOUND },
      ]);
    });

    it('should not remove assets from a memory of another user', async () => {
      const { sut, ctx } = setup();
      const { memory, asset } = await create(ctx);
      const { user: otherUser } = await ctx.newUser();
      const otherAuth = factory.auth({ user: otherUser });
      await ctx.newMemoryAsset({ memoryId: memory.id, assetId: asset.id });

      await expect(sut.removeAssets(otherAuth, memory.id, { ids: [asset.id] })).rejects.toThrow(
        'Not found or no memory.update access',
      );
    });
  });

  beforeEach(async () => {
    defaultDatabase = await getKyselyDB();
  });

  afterEach(async () => {
    await defaultDatabase.destroy();
  });

  describe('create', () => {
    it('should create a new memory', async () => {
      const { sut, ctx } = setup();
      const { user } = await ctx.newUser();
      const auth = factory.auth({ user });
      const dto = {
        type: MemoryType.OnThisDay as const,
        data: { year: 2021 },
        memoryAt: new Date(2021),
      };

      await expect(sut.create(auth, dto)).resolves.toEqual({
        id: expect.any(String),
        type: dto.type,
        data: dto.data,
        createdAt: expect.any(Date),
        updatedAt: expect.any(Date),
        isSaved: false,
        memoryAt: dto.memoryAt,
        ownerId: user.id,
        assets: [],
      });
    });

    it('should create a new memory (with assets)', async () => {
      const { sut, ctx } = setup();
      const { user } = await ctx.newUser();
      const { asset: asset1 } = await ctx.newAsset({ ownerId: user.id });
      const { asset: asset2 } = await ctx.newAsset({ ownerId: user.id });
      const auth = factory.auth({ user });
      const dto = {
        type: MemoryType.OnThisDay as const,
        data: { year: 2021 },
        memoryAt: new Date(2021),
        assetIds: [asset1.id, asset2.id],
      };

      await expect(sut.create(auth, dto)).resolves.toEqual(
        expect.objectContaining({
          id: expect.any(String),
          assets: [expect.objectContaining({ id: asset1.id }), expect.objectContaining({ id: asset2.id })],
        }),
      );
    });

    it('should create a new birthday memory', async () => {
      const { sut, ctx } = setup();
      const { user } = await ctx.newUser();
      const { person } = await ctx.newPerson({ ownerId: user.id, name: 'Alice' });
      const auth = factory.auth({ user });
      const dto = {
        type: MemoryType.Birthday as const,
        data: { personId: person.personGroupId, personName: 'Alice', year: 1990 },
        memoryAt: new Date(2025, 5, 13),
      };

      await expect(sut.create(auth, dto)).resolves.toEqual(
        expect.objectContaining({
          id: expect.any(String),
          type: MemoryType.Birthday,
          data: dto.data,
        }),
      );
    });

    it('should create a new memory and ignore assets the user does not have access to', async () => {
      const { sut, ctx } = setup();
      const { user: user1 } = await ctx.newUser();
      const { user: user2 } = await ctx.newUser();
      const { asset: asset1 } = await ctx.newAsset({ ownerId: user1.id });
      const { asset: asset2 } = await ctx.newAsset({ ownerId: user2.id });
      const auth = factory.auth({ user: user1 });
      const dto = {
        type: MemoryType.OnThisDay as const,
        data: { year: 2021 },
        memoryAt: new Date(2021),
        assetIds: [asset1.id, asset2.id],
      };

      await expect(sut.create(auth, dto)).resolves.toEqual(
        expect.objectContaining({
          id: expect.any(String),
          assets: [expect.objectContaining({ id: asset1.id })],
        }),
      );
    });

    it('should not link a partner asset', async () => {
      const { sut, ctx } = setup();
      const { user: owner } = await ctx.newUser();
      const { user: partner } = await ctx.newUser();
      await ctx.newPartner({ sharedById: partner.id, sharedWithId: owner.id, inTimeline: true });
      const { asset } = await ctx.newAsset({ ownerId: partner.id });
      const auth = factory.auth({ user: owner });
      const dto = {
        type: MemoryType.OnThisDay,
        data: { year: 2021 },
        memoryAt: new Date(2021),
        assetIds: [asset.id],
      };

      await expect(sut.create(auth, dto)).resolves.toEqual(expect.objectContaining({ assets: [] }));
    });
  });

  describe('addAssets', () => {
    it('should not link a partner asset', async () => {
      const { sut, ctx } = setup();
      const { user: owner } = await ctx.newUser();
      const { user: partner } = await ctx.newUser();
      await ctx.newPartner({ sharedById: partner.id, sharedWithId: owner.id, inTimeline: true });
      const { asset } = await ctx.newAsset({ ownerId: partner.id });
      const auth = factory.auth({ user: owner });
      const memory = await sut.create(auth, {
        type: MemoryType.OnThisDay,
        data: { year: 2021 },
        memoryAt: new Date(2021),
      });

      await expect(sut.addAssets(auth, memory.id, { ids: [asset.id] })).resolves.toEqual([
        { id: asset.id, success: false, error: BulkIdErrorReason.NO_PERMISSION },
      ]);
    });
  });

  describe('search', () => {
    it('should return memories containing assets visible through an album linked to a shared space', async () => {
      const { sut, ctx } = setup();
      const { user: owner } = await ctx.newUser();
      const { user: member } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: owner.id });
      const { result: album } = await ctx.newAlbum({ ownerId: owner.id, albumName: 'MemoryAlbum' });
      await ctx.newSharedSpaceAlbum({ spaceId: space.id, albumId: album.id });
      const { asset } = await ctx.newAsset({ ownerId: owner.id });
      await ctx.newAlbumAsset({ albumId: album.id, assetId: asset.id });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: member.id });
      const { memory } = await ctx.newMemory({ ownerId: owner.id });
      await ctx.newMemoryAsset({ memoryId: memory.id, assetId: asset.id });

      await expect(sut.search(factory.auth({ user: member }), {})).resolves.toEqual([
        expect.objectContaining({
          id: memory.id,
          assets: [expect.objectContaining({ id: asset.id })],
        }),
      ]);
    });

    it('should return memories containing assets visible through a shared space', async () => {
      const { sut, ctx } = setup();
      const { user: owner } = await ctx.newUser();
      const { user: member } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: owner.id });
      const { asset } = await ctx.newAsset({ ownerId: owner.id });
      const { memory } = await ctx.newMemory({ ownerId: owner.id });
      await ctx.newMemoryAsset({ memoryId: memory.id, assetId: asset.id });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id, addedById: owner.id });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: member.id });

      await expect(sut.search(factory.auth({ user: member }), {})).resolves.toEqual([
        expect.objectContaining({
          id: memory.id,
          assets: [expect.objectContaining({ id: asset.id })],
        }),
      ]);
    });
  });

  describe('onMemoryCreate', () => {
    it('should work on an empty database', async () => {
      const { sut } = setup();
      await expect(sut.onMemoriesCreate()).resolves.not.toThrow();
    });

    it('should create a memory from an asset', async () => {
      const { sut, ctx } = setup();
      const assetRepo = ctx.get(AssetRepository);
      const memoryRepo = ctx.get(MemoryRepository);
      const now = DateTime.fromObject({ year: 2025, month: 2, day: 25 }, { zone: 'utc' }) as DateTime<true>;
      const { user } = await ctx.newUser();
      const { asset } = await ctx.newAsset({ ownerId: user.id, localDateTime: now.minus({ years: 1 }).toISO() });
      await Promise.all([
        ctx.newExif({ assetId: asset.id, make: 'Canon' }),
        ctx.newJobStatus({ assetId: asset.id }),
        assetRepo.upsertFiles([
          { assetId: asset.id, type: AssetFileType.Preview, path: '/path/to/preview.jpg' },
          { assetId: asset.id, type: AssetFileType.Thumbnail, path: '/path/to/thumbnail.jpg' },
        ]),
      ]);

      vi.setSystemTime(now.toJSDate());
      await sut.onMemoriesCreate();

      const memories = await memoryRepo.search(user.id, {});
      expect(memories.length).toBe(1);
      expect(memories[0]).toEqual(
        expect.objectContaining({
          id: expect.any(String),
          createdAt: expect.any(Date),
          memoryAt: expect.any(Date),
          updatedAt: expect.any(Date),
          deletedAt: null,
          ownerId: user.id,
          assets: expect.arrayContaining([expect.objectContaining({ id: asset.id })]),
          isSaved: false,
          showAt: now.startOf('day').toJSDate(),
          hideAt: now.endOf('day').toJSDate(),
          seenAt: null,
          type: 'on_this_day',
          data: { year: 2024 },
        }),
      );
    });

    it('should create a memory from an asset - in advance', async () => {
      const { sut, ctx } = setup();
      const assetRepo = ctx.get(AssetRepository);
      const memoryRepo = ctx.get(MemoryRepository);
      const now = DateTime.fromObject({ year: 2035, month: 2, day: 26 }, { zone: 'utc' }) as DateTime<true>;
      const { user } = await ctx.newUser();
      const { asset } = await ctx.newAsset({ ownerId: user.id, localDateTime: now.minus({ years: 1 }).toISO() });
      await Promise.all([
        ctx.newExif({ assetId: asset.id, make: 'Canon' }),
        ctx.newJobStatus({ assetId: asset.id }),
        assetRepo.upsertFiles([
          { assetId: asset.id, type: AssetFileType.Preview, path: '/path/to/preview.jpg' },
          { assetId: asset.id, type: AssetFileType.Thumbnail, path: '/path/to/thumbnail.jpg' },
        ]),
      ]);

      vi.setSystemTime(now.toJSDate());
      await sut.onMemoriesCreate();

      const memories = await memoryRepo.search(user.id, {});
      expect(memories.length).toBe(1);
      expect(memories[0]).toEqual(
        expect.objectContaining({
          id: expect.any(String),
          createdAt: expect.any(Date),
          memoryAt: expect.any(Date),
          updatedAt: expect.any(Date),
          deletedAt: null,
          ownerId: user.id,
          assets: expect.arrayContaining([expect.objectContaining({ id: asset.id })]),
          isSaved: false,
          showAt: now.startOf('day').toJSDate(),
          hideAt: now.endOf('day').toJSDate(),
          seenAt: null,
          type: 'on_this_day',
          data: { year: 2034 },
        }),
      );
    });

    it('should not generate a memory twice for the same day', async () => {
      const { sut, ctx } = setup();
      const assetRepo = ctx.get(AssetRepository);
      const memoryRepo = ctx.get(MemoryRepository);
      const now = DateTime.fromObject({ year: 2025, month: 2, day: 20 }, { zone: 'utc' }) as DateTime<true>;
      const { user } = await ctx.newUser();
      for (const dto of [
        {
          ownerId: user.id,
          localDateTime: now.minus({ year: 1 }).plus({ days: 3 }).toISO(),
        },
        {
          ownerId: user.id,
          localDateTime: now.minus({ year: 1 }).plus({ days: 4 }).toISO(),
        },
        {
          ownerId: user.id,
          localDateTime: now.minus({ year: 1 }).plus({ days: 5 }).toISO(),
        },
      ]) {
        const { asset } = await ctx.newAsset(dto);
        await Promise.all([
          ctx.newExif({ assetId: asset.id, make: 'Canon' }),
          ctx.newJobStatus({ assetId: asset.id }),
          assetRepo.upsertFiles([
            { assetId: asset.id, type: AssetFileType.Preview, path: '/path/to/preview.jpg' },
            { assetId: asset.id, type: AssetFileType.Thumbnail, path: '/path/to/thumbnail.jpg' },
          ]),
        ]);
      }

      vi.setSystemTime(now.toJSDate());
      await sut.onMemoriesCreate();

      const defaultMemories = await memoryRepo.search(user.id, {});
      expect(defaultMemories.length).toBe(0);

      const memories = await memoryRepo.search(user.id, { for: now.plus({ days: 3 }).toJSDate() });
      expect(memories.length).toBe(1);

      await sut.onMemoriesCreate();

      const memoriesAfter = await memoryRepo.search(user.id, { for: now.plus({ days: 3 }).toJSDate() });
      expect(memoriesAfter.length).toBe(1);
    });

    it('creates a birthday rule memory on the birthday itself', async () => {
      const { sut, ctx } = setup();
      const assetRepo = ctx.get(AssetRepository);
      const memoryRepo = ctx.get(MemoryRepository);
      const now = DateTime.fromObject({ year: 2026, month: 4, day: 23 }, { zone: 'utc' }) as DateTime<true>;
      const { user } = await ctx.newUser();
      const { person } = await ctx.newPerson({
        ownerId: user.id,
        name: 'Alice',
        birthDate: new Date('1990-04-23T00:00:00Z'),
      });

      const addBirthdayAsset = async (localDateTime: string) => {
        const { asset } = await ctx.newAsset({ ownerId: user.id, localDateTime });
        await Promise.all([
          ctx.newExif({ assetId: asset.id, city: 'Berlin', country: 'Germany' }),
          ctx.newJobStatus({ assetId: asset.id }),
          ctx.newAssetFace({ assetId: asset.id, personGroupId: person.personGroupId }),
          assetRepo.upsertFiles([
            { assetId: asset.id, type: AssetFileType.Preview, path: `/preview-${asset.id}.jpg` },
            { assetId: asset.id, type: AssetFileType.Thumbnail, path: `/thumb-${asset.id}.jpg` },
          ]),
        ]);
      };

      await addBirthdayAsset('2025-04-01T12:00:00Z');
      await addBirthdayAsset('2024-04-01T12:00:00Z');
      await addBirthdayAsset('2023-04-01T12:00:00Z');
      await addBirthdayAsset('2022-04-01T12:00:00Z');
      await addBirthdayAsset('2021-04-01T12:00:00Z');
      await addBirthdayAsset('2020-04-01T12:00:00Z');

      vi.setSystemTime(now.toJSDate());
      await sut.onMemoriesCreate();

      const memories = await memoryRepo.search(user.id, { type: MemoryType.Rule, for: now.toJSDate() });
      expect(memories).toEqual([
        expect.objectContaining({
          type: MemoryType.Rule,
          data: expect.objectContaining({
            ruleId: 'birthday',
            title: 'Happy birthday, Alice',
            subtitle: 'Photos from different years',
          }),
        }),
      ]);
    });

    it('creates a fallback birthday memory from four single-year Pierre photos', async () => {
      const { sut, ctx } = setup();
      const assetRepo = ctx.get(AssetRepository);
      const memoryRepo = ctx.get(MemoryRepository);
      const now = DateTime.fromObject({ year: 2026, month: 4, day: 24 }, { zone: 'utc' }) as DateTime<true>;
      const { user } = await ctx.newUser();
      const { person } = await ctx.newPerson({
        ownerId: user.id,
        name: 'Pierre',
        birthDate: new Date('2025-04-24T00:00:00Z'),
      });
      const pierreAssetIds: string[] = [];

      const addPierreAsset = async (localDateTime: string) => {
        const { asset } = await ctx.newAsset({ ownerId: user.id, localDateTime });
        pierreAssetIds.push(asset.id);
        await Promise.all([
          ctx.newExif({ assetId: asset.id, city: 'Berlin', country: 'Germany' }),
          ctx.newJobStatus({ assetId: asset.id }),
          ctx.newAssetFace({ assetId: asset.id, personGroupId: person.personGroupId }),
          assetRepo.upsertFiles([
            { assetId: asset.id, type: AssetFileType.Preview, path: `/preview-${asset.id}.jpg` },
            { assetId: asset.id, type: AssetFileType.Thumbnail, path: `/thumb-${asset.id}.jpg` },
          ]),
        ]);
      };

      await addPierreAsset('2026-04-18T15:25:07.335Z');
      await addPierreAsset('2026-04-18T15:25:08.244Z');
      await addPierreAsset('2026-04-18T15:25:09.803Z');
      await addPierreAsset('2026-04-18T15:25:11.543Z');

      vi.setSystemTime(now.toJSDate());
      await sut.onMemoriesCreate();

      const memories = await memoryRepo.search(user.id, { type: MemoryType.Rule, for: now.toJSDate() });
      expect(memories).toEqual([
        expect.objectContaining({
          type: MemoryType.Rule,
          data: expect.objectContaining({
            ruleId: 'birthday',
            title: 'Happy birthday, Pierre',
            subtitle: 'Recent photos of Pierre',
          }),
        }),
      ]);
      expect(memories[0]?.assets).toHaveLength(4);
      expect(memories[0]?.assets.map(({ id }) => id).toSorted()).toEqual([...pierreAssetIds].toSorted());
    });

    it('creates a recent-trip rule memory for a dense non-home cluster', async () => {
      const { sut, ctx } = setup();
      const assetRepo = ctx.get(AssetRepository);
      const memoryRepo = ctx.get(MemoryRepository);
      const now = DateTime.fromObject({ year: 2026, month: 4, day: 23 }, { zone: 'utc' }) as DateTime<true>;
      const { user } = await ctx.newUser();

      const addTripAsset = async ({
        localDateTime,
        city,
        country,
      }: {
        localDateTime: string;
        city: string;
        country: string;
      }) => {
        const { asset } = await ctx.newAsset({ ownerId: user.id, localDateTime });
        await Promise.all([
          ctx.newExif({ assetId: asset.id, city, country }),
          ctx.newJobStatus({ assetId: asset.id }),
          assetRepo.upsertFiles([
            { assetId: asset.id, type: AssetFileType.Preview, path: `/preview-${asset.id}.jpg` },
            { assetId: asset.id, type: AssetFileType.Thumbnail, path: `/thumb-${asset.id}.jpg` },
          ]),
        ]);
      };

      await addTripAsset({ localDateTime: '2026-01-15T12:00:00Z', city: 'Berlin', country: 'Germany' });
      await addTripAsset({ localDateTime: '2026-01-22T12:00:00Z', city: 'Berlin', country: 'Germany' });
      await addTripAsset({ localDateTime: '2026-02-01T12:00:00Z', city: 'Berlin', country: 'Germany' });
      await addTripAsset({ localDateTime: '2026-02-10T12:00:00Z', city: 'Berlin', country: 'Germany' });
      await addTripAsset({ localDateTime: '2026-02-18T12:00:00Z', city: 'Berlin', country: 'Germany' });
      await addTripAsset({ localDateTime: '2026-03-01T12:00:00Z', city: 'Berlin', country: 'Germany' });
      await addTripAsset({ localDateTime: '2026-03-12T12:00:00Z', city: 'Berlin', country: 'Germany' });
      await addTripAsset({ localDateTime: '2026-04-15T10:00:00Z', city: 'Paris', country: 'France' });
      await addTripAsset({ localDateTime: '2026-04-15T18:00:00Z', city: 'Paris', country: 'France' });
      await addTripAsset({ localDateTime: '2026-04-16T10:00:00Z', city: 'Paris', country: 'France' });
      await addTripAsset({ localDateTime: '2026-04-16T18:00:00Z', city: 'Paris', country: 'France' });
      await addTripAsset({ localDateTime: '2026-04-17T10:00:00Z', city: 'Paris', country: 'France' });
      await addTripAsset({ localDateTime: '2026-04-17T18:00:00Z', city: 'Paris', country: 'France' });
      await addTripAsset({ localDateTime: '2026-04-18T10:00:00Z', city: 'Paris', country: 'France' });

      vi.setSystemTime(now.toJSDate());
      await sut.onMemoriesCreate();

      const memories = await memoryRepo.search(user.id, { type: MemoryType.Rule, for: now.toJSDate() });
      expect(memories).toEqual(
        expect.arrayContaining([
          expect.objectContaining({
            type: MemoryType.Rule,
            data: expect.objectContaining({
              ruleId: 'recent_trip',
              title: 'Recent trip to Paris, France',
            }),
          }),
        ]),
      );
    });

    it('reads back curated recent-trip assets in chronological localDateTime order', async () => {
      const { sut, ctx } = setup();
      const assetRepo = ctx.get(AssetRepository);
      const memoryRepo = ctx.get(MemoryRepository);
      const now = DateTime.fromObject({ year: 2026, month: 4, day: 23 }, { zone: 'utc' }) as DateTime<true>;
      const { user } = await ctx.newUser();

      const addTripAsset = async ({
        localDateTime,
        fileCreatedAt,
        city,
        country,
      }: {
        localDateTime: string;
        fileCreatedAt: string;
        city: string;
        country: string;
      }) => {
        const { asset } = await ctx.newAsset({
          ownerId: user.id,
          localDateTime: new Date(localDateTime),
          fileCreatedAt: new Date(fileCreatedAt),
        });
        await Promise.all([
          ctx.newExif({ assetId: asset.id, city, country }),
          ctx.newJobStatus({ assetId: asset.id }),
          assetRepo.upsertFiles([
            { assetId: asset.id, type: AssetFileType.Preview, path: `/preview-${asset.id}.jpg` },
            { assetId: asset.id, type: AssetFileType.Thumbnail, path: `/thumb-${asset.id}.jpg` },
          ]),
        ]);
        return asset.id;
      };

      await addTripAsset({
        localDateTime: '2026-01-15T12:00:00Z',
        fileCreatedAt: '2026-01-15T12:00:00Z',
        city: 'Berlin',
        country: 'Germany',
      });
      await addTripAsset({
        localDateTime: '2026-01-22T12:00:00Z',
        fileCreatedAt: '2026-01-22T12:00:00Z',
        city: 'Berlin',
        country: 'Germany',
      });
      await addTripAsset({
        localDateTime: '2026-02-01T12:00:00Z',
        fileCreatedAt: '2026-02-01T12:00:00Z',
        city: 'Berlin',
        country: 'Germany',
      });
      await addTripAsset({
        localDateTime: '2026-02-10T12:00:00Z',
        fileCreatedAt: '2026-02-10T12:00:00Z',
        city: 'Berlin',
        country: 'Germany',
      });
      await addTripAsset({
        localDateTime: '2026-02-18T12:00:00Z',
        fileCreatedAt: '2026-02-18T12:00:00Z',
        city: 'Berlin',
        country: 'Germany',
      });
      await addTripAsset({
        localDateTime: '2026-03-01T12:00:00Z',
        fileCreatedAt: '2026-03-01T12:00:00Z',
        city: 'Berlin',
        country: 'Germany',
      });
      await addTripAsset({
        localDateTime: '2026-03-12T12:00:00Z',
        fileCreatedAt: '2026-03-12T12:00:00Z',
        city: 'Berlin',
        country: 'Germany',
      });

      const expectedTripIds = [
        await addTripAsset({
          localDateTime: '2026-04-15T10:00:00Z',
          fileCreatedAt: '2026-04-16T20:00:00Z',
          city: 'Paris',
          country: 'France',
        }),
        await addTripAsset({
          localDateTime: '2026-04-15T10:01:00Z',
          fileCreatedAt: '2026-04-16T19:59:00Z',
          city: 'Paris',
          country: 'France',
        }),
        await addTripAsset({
          localDateTime: '2026-04-15T12:00:00Z',
          fileCreatedAt: '2026-04-16T19:58:00Z',
          city: 'Paris',
          country: 'France',
        }),
        await addTripAsset({
          localDateTime: '2026-04-15T12:01:00Z',
          fileCreatedAt: '2026-04-16T19:57:00Z',
          city: 'Paris',
          country: 'France',
        }),
        await addTripAsset({
          localDateTime: '2026-04-15T16:00:00Z',
          fileCreatedAt: '2026-04-16T19:56:00Z',
          city: 'Paris',
          country: 'France',
        }),
        await addTripAsset({
          localDateTime: '2026-04-16T09:00:00Z',
          fileCreatedAt: '2026-04-16T19:55:00Z',
          city: 'Paris',
          country: 'France',
        }),
        await addTripAsset({
          localDateTime: '2026-04-16T09:01:00Z',
          fileCreatedAt: '2026-04-16T19:54:00Z',
          city: 'Paris',
          country: 'France',
        }),
        await addTripAsset({
          localDateTime: '2026-04-16T13:00:00Z',
          fileCreatedAt: '2026-04-16T19:53:00Z',
          city: 'Paris',
          country: 'France',
        }),
        await addTripAsset({
          localDateTime: '2026-04-16T17:00:00Z',
          fileCreatedAt: '2026-04-16T19:52:00Z',
          city: 'Paris',
          country: 'France',
        }),
        await addTripAsset({
          localDateTime: '2026-04-16T20:00:00Z',
          fileCreatedAt: '2026-04-16T19:51:00Z',
          city: 'Paris',
          country: 'France',
        }),
      ];

      vi.setSystemTime(now.toJSDate());
      await sut.onMemoriesCreate();

      const [memory] = await memoryRepo.search(user.id, { type: MemoryType.Rule, for: now.toJSDate() });
      expect(memory?.data).toMatchObject({
        ruleId: 'recent_trip',
        title: 'Recent trip to Paris, France',
      });
      expect(memory?.assets).toHaveLength(7);
      expect(memory?.assets.map(({ id }) => id)).toEqual([
        expectedTripIds[0],
        expectedTripIds[2],
        expectedTripIds[4],
        expectedTripIds[5],
        expectedTripIds[7],
        expectedTripIds[8],
        expectedTripIds[9],
      ]);
      expect(memory?.assets.map(({ localDateTime }) => new Date(localDateTime).toISOString())).toEqual([
        '2026-04-15T10:00:00.000Z',
        '2026-04-15T12:00:00.000Z',
        '2026-04-15T16:00:00.000Z',
        '2026-04-16T09:00:00.000Z',
        '2026-04-16T13:00:00.000Z',
        '2026-04-16T17:00:00.000Z',
        '2026-04-16T20:00:00.000Z',
      ]);
    });

    it('does not create a recent-trip rule memory for weak signals', async () => {
      const { sut, ctx } = setup();
      const assetRepo = ctx.get(AssetRepository);
      const memoryRepo = ctx.get(MemoryRepository);
      const now = DateTime.fromObject({ year: 2026, month: 4, day: 23 }, { zone: 'utc' }) as DateTime<true>;
      const { user } = await ctx.newUser();

      const addWeakAsset = async (localDateTime: string, city: string, country: string) => {
        const { asset } = await ctx.newAsset({ ownerId: user.id, localDateTime });
        await Promise.all([
          ctx.newExif({ assetId: asset.id, city, country }),
          ctx.newJobStatus({ assetId: asset.id }),
          assetRepo.upsertFiles([
            { assetId: asset.id, type: AssetFileType.Preview, path: `/preview-${asset.id}.jpg` },
            { assetId: asset.id, type: AssetFileType.Thumbnail, path: `/thumb-${asset.id}.jpg` },
          ]),
        ]);
      };

      await addWeakAsset('2026-02-01T12:00:00Z', 'Berlin', 'Germany');
      await addWeakAsset('2026-03-01T12:00:00Z', 'Berlin', 'Germany');
      await addWeakAsset('2026-04-15T10:00:00Z', 'Paris', 'France');
      await addWeakAsset('2026-04-15T18:00:00Z', 'Paris', 'France');
      await addWeakAsset('2026-04-16T10:00:00Z', 'Paris', 'France');

      vi.setSystemTime(now.toJSDate());
      await sut.onMemoriesCreate();

      const memories = await memoryRepo.search(user.id, { type: MemoryType.Rule, for: now.toJSDate() });
      expect(memories).toEqual([]);
    });
  });

  describe('onMemoryCreate (birthday)', () => {
    it('should create a memory for the 3 days leading up to a birthday', async () => {
      const { sut, ctx } = setup();
      const memoryRepo = ctx.get(MemoryRepository);
      const now = DateTime.fromObject({ year: 2025, month: 6, day: 10 }, { zone: 'utc' }) as DateTime<true>;
      const birthday = DateTime.fromObject({ year: 2025, month: 6, day: 13 }, { zone: 'utc' }) as DateTime<true>;
      const { user } = await ctx.newUser();
      const { person } = await ctx.newPerson({ ownerId: user.id, name: 'Alice', birthDate: '1990-06-13' });
      const asset = await newPersonAsset(ctx, { ownerId: user.id, personGroupId: person.personGroupId });

      vi.setSystemTime(now.toJSDate());
      await sut.onMemoriesCreate();

      const memories = await memoryRepo.search(user.id, { type: MemoryType.Birthday });
      expect(memories.length).toBe(1);
      expect(memories[0]).toEqual(
        expect.objectContaining({
          id: expect.any(String),
          ownerId: user.id,
          type: 'birthday',
          data: { personId: person.personGroupId, personName: 'Alice', year: 1990 },
          memoryAt: birthday.startOf('day').toJSDate(),
          showAt: birthday.minus({ days: 3 }).startOf('day').toJSDate(),
          hideAt: birthday.endOf('day').toJSDate(),
          assets: [expect.objectContaining({ id: asset.id })],
        }),
      );
    });

    it('should create a memory on the birthday itself', async () => {
      const { sut, ctx } = setup();
      const memoryRepo = ctx.get(MemoryRepository);
      const now = DateTime.fromObject({ year: 2025, month: 6, day: 13 }, { zone: 'utc' }) as DateTime<true>;
      const { user } = await ctx.newUser();
      const { person } = await ctx.newPerson({ ownerId: user.id, name: 'Alice', birthDate: '1990-06-13' });
      await newPersonAsset(ctx, { ownerId: user.id, personGroupId: person.personGroupId });

      vi.setSystemTime(now.toJSDate());
      await sut.onMemoriesCreate();

      const memories = await memoryRepo.search(user.id, { type: MemoryType.Birthday });
      expect(memories.length).toBe(1);
      expect(memories[0]).toEqual(
        expect.objectContaining({
          showAt: now.minus({ days: 3 }).startOf('day').toJSDate(),
          hideAt: now.endOf('day').toJSDate(),
        }),
      );
    });

    it('should not create a birthday memory twice for the same birthday', async () => {
      const { sut, ctx } = setup();
      const memoryRepo = ctx.get(MemoryRepository);
      const now = DateTime.fromObject({ year: 2025, month: 6, day: 10 }, { zone: 'utc' }) as DateTime<true>;
      const { user } = await ctx.newUser();
      const { person } = await ctx.newPerson({ ownerId: user.id, name: 'Alice', birthDate: '1990-06-13' });
      await newPersonAsset(ctx, { ownerId: user.id, personGroupId: person.personGroupId });

      vi.setSystemTime(now.toJSDate());
      await sut.onMemoriesCreate();
      await sut.onMemoriesCreate();

      const memories = await memoryRepo.search(user.id, { type: MemoryType.Birthday });
      expect(memories.length).toBe(1);
    });

    it('should not create a birthday memory for a hidden person', async () => {
      const { sut, ctx } = setup();
      const memoryRepo = ctx.get(MemoryRepository);
      const now = DateTime.fromObject({ year: 2025, month: 6, day: 10 }, { zone: 'utc' }) as DateTime<true>;
      const { user } = await ctx.newUser();
      const { person } = await ctx.newPerson({
        ownerId: user.id,
        name: 'Alice',
        birthDate: '1990-06-13',
        isHidden: true,
      });
      await newPersonAsset(ctx, { ownerId: user.id, personGroupId: person.personGroupId });

      vi.setSystemTime(now.toJSDate());
      await sut.onMemoriesCreate();

      const memories = await memoryRepo.search(user.id, { type: MemoryType.Birthday });
      expect(memories.length).toBe(0);
    });

    it('should not create a birthday memory for an unnamed person', async () => {
      const { sut, ctx } = setup();
      const memoryRepo = ctx.get(MemoryRepository);
      const now = DateTime.fromObject({ year: 2025, month: 6, day: 10 }, { zone: 'utc' }) as DateTime<true>;
      const { user } = await ctx.newUser();
      const { person } = await ctx.newPerson({ ownerId: user.id, name: '', birthDate: '1990-06-13' });
      await newPersonAsset(ctx, { ownerId: user.id, personGroupId: person.personGroupId });

      vi.setSystemTime(now.toJSDate());
      await sut.onMemoriesCreate();

      const memories = await memoryRepo.search(user.id, { type: MemoryType.Birthday });
      expect(memories.length).toBe(0);
    });

    it('should only include assets taken on the birthday itself', async () => {
      const { sut, ctx } = setup();
      const memoryRepo = ctx.get(MemoryRepository);
      const now = DateTime.fromObject({ year: 2025, month: 6, day: 10 }, { zone: 'utc' }) as DateTime<true>;
      const { user } = await ctx.newUser();
      const { person } = await ctx.newPerson({ ownerId: user.id, name: 'Alice', birthDate: '1990-06-13' });
      const onBirthday = await newPersonAsset(ctx, {
        ownerId: user.id,
        personGroupId: person.personGroupId,
        localDateTime: '2024-06-13T12:00:00.000Z',
      });
      await newPersonAsset(ctx, {
        ownerId: user.id,
        personGroupId: person.personGroupId,
        localDateTime: '2024-06-12T12:00:00.000Z',
      });

      vi.setSystemTime(now.toJSDate());
      await sut.onMemoriesCreate();

      const memories = await memoryRepo.search(user.id, { type: MemoryType.Birthday });
      expect(memories.length).toBe(1);
      expect(memories[0].assets.map(({ id }) => id)).toEqual([onBirthday.id]);
    });

    it('should not create a birthday memory for a person without any assets', async () => {
      const { sut, ctx } = setup();
      const memoryRepo = ctx.get(MemoryRepository);
      const now = DateTime.fromObject({ year: 2025, month: 6, day: 10 }, { zone: 'utc' }) as DateTime<true>;
      const { user } = await ctx.newUser();
      await ctx.newPerson({ ownerId: user.id, name: 'Alice', birthDate: '1990-06-13' });

      vi.setSystemTime(now.toJSDate());
      await sut.onMemoriesCreate();

      const memories = await memoryRepo.search(user.id, { type: MemoryType.Birthday });
      expect(memories.length).toBe(0);
    });

    it('should include at most 5 assets from a single year, newest first', async () => {
      const { sut, ctx } = setup();
      const memoryRepo = ctx.get(MemoryRepository);
      const now = DateTime.fromObject({ year: 2025, month: 6, day: 10 }, { zone: 'utc' }) as DateTime<true>;
      const { user } = await ctx.newUser();
      const { person } = await ctx.newPerson({ ownerId: user.id, name: 'Alice', birthDate: '1990-06-13' });

      const assetIds: string[] = [];
      for (let hour = 1; hour <= 7; hour++) {
        const asset = await newPersonAsset(ctx, {
          ownerId: user.id,
          personGroupId: person.personGroupId,
          localDateTime: `2024-06-13T${hour.toString().padStart(2, '0')}:00:00.000Z`,
        });
        assetIds.push(asset.id);
      }

      vi.setSystemTime(now.toJSDate());
      await sut.onMemoriesCreate();

      const memories = await memoryRepo.search(user.id, { type: MemoryType.Birthday });
      expect(memories.length).toBe(1);
      const memoryAssetIds = memories[0].assets.map(({ id }) => id).sort();
      expect(memoryAssetIds).toEqual(assetIds.slice(-5).sort());
    });

    it('should split the asset budget evenly across years, keeping the newest assets of each year', async () => {
      const { sut, ctx } = setup();
      const memoryRepo = ctx.get(MemoryRepository);
      const now = DateTime.fromObject({ year: 2025, month: 6, day: 10 }, { zone: 'utc' }) as DateTime<true>;
      const { user } = await ctx.newUser();
      const { person } = await ctx.newPerson({ ownerId: user.id, name: 'Alice', birthDate: '1990-06-13' });

      const assetIdsByYear: Record<number, string[]> = {};
      for (let year = 2019; year <= 2024; year++) {
        assetIdsByYear[year] = [];
        for (let hour = 1; hour <= 5; hour++) {
          const asset = await newPersonAsset(ctx, {
            ownerId: user.id,
            personGroupId: person.personGroupId,
            localDateTime: `${year}-06-13T${hour.toString().padStart(2, '0')}:00:00.000Z`,
          });
          assetIdsByYear[year].push(asset.id);
        }
      }

      vi.setSystemTime(now.toJSDate());
      await sut.onMemoriesCreate();

      const memories = await memoryRepo.search(user.id, { type: MemoryType.Birthday });
      expect(memories.length).toBe(1);
      // 6 birthdays share the budget of 25 assets, so each birthday includes its 4 newest assets
      expect(memories[0].assets.length).toBe(24);
      const memoryAssetIds = new Set(memories[0].assets.map(({ id }) => id));
      for (let year = 2019; year <= 2024; year++) {
        const [oldest, ...newest] = assetIdsByYear[year];
        for (const assetId of newest) {
          expect(memoryAssetIds.has(assetId)).toBe(true);
        }
        expect(memoryAssetIds.has(oldest)).toBe(false);
      }
    });

    it('should include one asset from each of 25 random birthdays when there are more than 25', async () => {
      const { sut, ctx } = setup();
      const memoryRepo = ctx.get(MemoryRepository);
      const now = DateTime.fromObject({ year: 2025, month: 6, day: 10 }, { zone: 'utc' }) as DateTime<true>;
      const { user } = await ctx.newUser();
      const { person } = await ctx.newPerson({ ownerId: user.id, name: 'Alice', birthDate: '1990-06-13' });

      for (let year = 1997; year <= 2024; year++) {
        await newPersonAsset(ctx, {
          ownerId: user.id,
          personGroupId: person.personGroupId,
          localDateTime: `${year}-06-13T12:00:00.000Z`,
        });
        await newPersonAsset(ctx, {
          ownerId: user.id,
          personGroupId: person.personGroupId,
          localDateTime: `${year}-06-13T08:00:00.000Z`,
        });
      }

      vi.setSystemTime(now.toJSDate());
      await sut.onMemoriesCreate();

      const memories = await memoryRepo.search(user.id, { type: MemoryType.Birthday });
      expect(memories.length).toBe(1);
      // 28 birthdays exist, so 25 of them are sampled with one asset each
      expect(memories[0].assets.length).toBe(25);
      const years = new Set(memories[0].assets.map(({ localDateTime }) => new Date(localDateTime).getUTCFullYear()));
      expect(years.size).toBe(25);
    });

    it('should celebrate a leap-day birthday on February 28th in non-leap years', async () => {
      const { sut, ctx } = setup();
      const memoryRepo = ctx.get(MemoryRepository);
      const now = DateTime.fromObject({ year: 2025, month: 2, day: 25 }, { zone: 'utc' }) as DateTime<true>;
      const { user } = await ctx.newUser();
      const { person } = await ctx.newPerson({ ownerId: user.id, name: 'Alice', birthDate: '1992-02-29' });
      await newPersonAsset(ctx, {
        ownerId: user.id,
        personGroupId: person.personGroupId,
        localDateTime: '2024-02-29T12:00:00.000Z',
      });

      vi.setSystemTime(now.toJSDate());
      await sut.onMemoriesCreate();

      const memories = await memoryRepo.search(user.id, { type: MemoryType.Birthday });
      expect(memories.length).toBe(1);
      expect(memories[0]).toEqual(
        expect.objectContaining({
          data: { personId: person.personGroupId, personName: 'Alice', year: 1992 },
          memoryAt: DateTime.fromObject({ year: 2025, month: 2, day: 28 }, { zone: 'utc' }).toJSDate(),
        }),
      );
    });

    it('should not create a birthday memory when the birthday is more than 3 days away', async () => {
      const { sut, ctx } = setup();
      const memoryRepo = ctx.get(MemoryRepository);
      const now = DateTime.fromObject({ year: 2025, month: 6, day: 10 }, { zone: 'utc' }) as DateTime<true>;
      const { user } = await ctx.newUser();
      const { person } = await ctx.newPerson({ ownerId: user.id, name: 'Alice', birthDate: '1990-06-20' });
      await newPersonAsset(ctx, {
        ownerId: user.id,
        personGroupId: person.personGroupId,
        localDateTime: '2024-06-20T12:00:00.000Z',
      });

      vi.setSystemTime(now.toJSDate());
      await sut.onMemoriesCreate();

      const memories = await memoryRepo.search(user.id, { type: MemoryType.Birthday });
      expect(memories.length).toBe(0);
    });
  });

  describe('onMemoriesCleanup', () => {
    it('should run without error', async () => {
      const { sut } = setup();
      await expect(sut.onMemoriesCleanup()).resolves.not.toThrow();
    });
  });
});
