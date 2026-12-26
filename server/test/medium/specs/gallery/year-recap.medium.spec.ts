import { Kysely } from 'kysely';
import {
  AssetFileType,
  AssetOrderWithRandom,
  AssetVisibility,
  MemoryType,
  SystemMetadataKey,
  UserMetadataKey,
} from 'src/enum.js';
import { MemoryRuleAssetRepository } from 'src/gallery/repositories/memory-rule-asset.repository.js';
import { RecapRepository } from 'src/gallery/repositories/recap.repository.js';
import { RuleMemoryService } from 'src/gallery/services/rule-memory.service.js';
import { AssetRepository } from 'src/repositories/asset.repository.js';
import { ConfigRepository } from 'src/repositories/config.repository.js';
import { DatabaseRepository } from 'src/repositories/database.repository.js';
import { FaceIdentityRepository } from 'src/repositories/face-identity.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { MemoryRepository } from 'src/repositories/memory.repository.js';
import { PartnerRepository } from 'src/repositories/partner.repository.js';
import { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';
import { SystemMetadataRepository } from 'src/repositories/system-metadata.repository.js';
import { UserRepository } from 'src/repositories/user.repository.js';
import { DB } from 'src/schema/index.js';
import { newMediumService } from 'test/medium.factory.js';
import { getKyselyDB } from 'test/utils.js';

let database: Kysely<DB>;

const setup = () =>
  newMediumService(RuleMemoryService, {
    database,
    real: [
      AssetRepository,
      ConfigRepository,
      DatabaseRepository,
      FaceIdentityRepository,
      MemoryRepository,
      MemoryRuleAssetRepository,
      PartnerRepository,
      RecapRepository,
      SharedSpaceRepository,
      SystemMetadataRepository,
      UserRepository,
    ],
    mock: [LoggingRepository],
  });
type Context = ReturnType<typeof setup>['ctx'];

const newPhoto = async (ctx: Context, ownerId: string, day: string, visibility = AssetVisibility.Timeline) => {
  const localDateTime = new Date(`${day}T12:00:00Z`);
  const { asset } = await ctx.newAsset({ ownerId, localDateTime, fileCreatedAt: localDateTime, visibility });
  await ctx.newAssetFile({ assetId: asset.id, type: AssetFileType.Preview, path: `/preview/${asset.id}.jpg` });
  return asset.id;
};
/** One photo in each month but the last two: exactly enough for a recap. */
const newYear = async (ctx: Context, ownerId: string, year = 2025) => {
  const ids: string[] = [];
  for (let month = 1; month <= 10; month++) {
    ids.push(await newPhoto(ctx, ownerId, `${year}-${String(month).padStart(2, '0')}-05`));
  }
  return ids;
};

const all = (ctx: Context, userId: string) =>
  ctx.database.selectFrom('memory').selectAll().where('ownerId', '=', userId).execute();
const recapsOf = async (ctx: Context, userId: string) => {
  const memories = await all(ctx, userId);
  return memories.filter(({ data }) => (data as { ruleId?: string }).ruleId === 'year_recap');
};
const runOn = async (sut: RuleMemoryService, day: string) => {
  vi.setSystemTime(new Date(`${day}T02:00:00Z`));
  await sut.onRuleMemoriesCreate();
};

const listOn = async (now: string, recapSeenAt?: Date, order = AssetOrderWithRandom.Desc) => {
  const { ctx } = setup();
  const { user } = await ctx.newUser();
  const names = new Map<string, string>();
  const add = async (name: string, showAt: string, data?: Record<string, unknown>, seenAt?: Date) => {
    const type = data ? MemoryType.Rule : MemoryType.OnThisDay;
    const { memory } = await ctx.newMemory({
      ownerId: user.id,
      type,
      data: data ?? { year: 2020 },
      showAt: new Date(showAt),
      seenAt,
    });
    await ctx.newMemoryAsset({ memoryId: memory.id, assetId: await newPhoto(ctx, user.id, '2020-01-01') });
    names.set(memory.id, name);
  };
  await add('recap', '2026-01-01', { ruleId: 'year_recap', dedupeKey: 'k' }, recapSeenAt);
  await add('before', '2025-12-31');
  await add('later', '2026-01-03');
  await add('upcoming', '2026-01-20');
  vi.setSystemTime(new Date(now));
  const memories = await ctx.get(MemoryRepository).searchAccessible(user.id, { order });
  return memories.map(({ id }) => names.get(id));
};

describe('the year recap', () => {
  // a database of its own: the job runs for every user there is, and keeps one state for them all
  beforeEach(async () => {
    database = await getKyselyDB();
    vi.useFakeTimers({ toFake: ['Date'] });
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  it('is made the first night after an update, for the last finished year only, and again on 1 January', async () => {
    const { ctx, sut } = setup();
    const { user } = await ctx.newUser();
    await newYear(ctx, user.id, 2024);
    const ids = await newYear(ctx, user.id, 2025);
    await newYear(ctx, user.id, 2026);

    await runOn(sut, '2026-12-26');
    await runOn(sut, '2026-12-27');

    const [memory, ...others] = await recapsOf(ctx, user.id);
    expect(others).toEqual([]);
    expect(memory).toMatchObject({
      data: { dedupeKey: 'year_recap:2025', context: { year: 2025, count: 10 } },
      showAt: new Date('2026-12-26T00:00:00.000Z'),
      hideAt: new Date('2027-01-08T23:59:59.999Z'),
      seenAt: null,
    });
    await expect(ctx.get(MemoryRepository).getAssetIds(memory!.id, ids)).resolves.toEqual(new Set(ids));

    await runOn(sut, '2027-01-01');
    const recaps = await recapsOf(ctx, user.id);
    expect(recaps.map(({ data }) => (data as { dedupeKey: string }).dedupeKey).toSorted()).toEqual([
      'year_recap:2025',
      'year_recap:2026',
    ]);
  });

  it('does not come back once it is deleted', async () => {
    const { ctx, sut } = setup();
    const { user } = await ctx.newUser();
    await newYear(ctx, user.id);
    await runOn(sut, '2026-01-01');
    const [memory] = await recapsOf(ctx, user.id);
    await ctx.get(MemoryRepository).delete(memory!.id);

    await runOn(sut, '2026-01-02');

    expect(await recapsOf(ctx, user.id)).toEqual([]);
  });

  it('waits for a library that is imported later', async () => {
    const { ctx, sut } = setup();
    const { user } = await ctx.newUser();
    await runOn(sut, '2026-01-01');
    expect(await recapsOf(ctx, user.id)).toEqual([]);
    await newYear(ctx, user.id);
    await runOn(sut, '2026-03-01');
    expect(await recapsOf(ctx, user.id)).toHaveLength(1);
  });

  it('is not made for a user who turned it off, or when the administrator did', async () => {
    const { ctx, sut } = setup();
    const { user } = await ctx.newUser();
    const { user: off } = await ctx.newUser();
    await newYear(ctx, user.id);
    await newYear(ctx, off.id);
    await ctx.get(UserRepository).upsertMetadata(off.id, {
      key: UserMetadataKey.Preferences,
      value: { memories: { types: { year_recap: false } } },
    });
    const metadata = ctx.get(SystemMetadataRepository);

    await metadata.set(SystemMetadataKey.SystemConfig, { memories: { types: { year_recap: false } } });
    await runOn(sut, '2026-01-01');
    expect(await recapsOf(ctx, user.id)).toEqual([]);

    await metadata.set(SystemMetadataKey.SystemConfig, {});
    await runOn(sut, '2026-01-02');
    expect(await recapsOf(ctx, user.id)).toHaveLength(1);
    expect(await recapsOf(ctx, off.id)).toEqual([]);
  });

  it('leaves out other people’s, archived and locked photos and those kept off the timeline', async () => {
    const { ctx, sut } = setup();
    const { user } = await ctx.newUser();
    const { user: other } = await ctx.newUser();
    await ctx.newPartner({ sharedById: other.id, sharedWithId: user.id });
    const own = await newYear(ctx, user.id);
    await newPhoto(ctx, other.id, '2025-11-05');
    await newPhoto(ctx, user.id, '2025-11-06', AssetVisibility.Archive);
    await newPhoto(ctx, user.id, '2025-11-07', AssetVisibility.Locked);
    const hidden = await newPhoto(ctx, user.id, '2025-11-08');
    const { space } = await ctx.newSharedSpace({ createdById: user.id });
    await ctx.newSharedSpaceMember({ spaceId: space.id, userId: user.id, role: 'owner', showInTimeline: false });
    await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: hidden });

    await runOn(sut, '2026-01-01');

    const [memory] = await recapsOf(ctx, user.id);
    expect((memory!.data as { context: unknown }).context).toEqual({ year: 2025, count: 10 });
    const assets = await ctx.database
      .selectFrom('memory_asset')
      .select('assetId')
      .where('memoriesId', '=', memory!.id)
      .execute();
    expect(assets.map(({ assetId }) => assetId).toSorted()).toEqual(own.toSorted());
  });

  it.each([false, true])('neither takes a photo from another memory nor gives one up (saved: %s)', async (isSaved) => {
    const { ctx, sut } = setup();
    const { user } = await ctx.newUser();
    const ids = await newYear(ctx, user.id);
    const { memory: other } = await ctx.newMemory({
      ownerId: user.id,
      type: MemoryType.OnThisDay,
      data: { year: 2025 },
      showAt: new Date('2026-01-02T00:00:00Z'),
      hideAt: new Date('2026-01-02T23:59:59Z'),
    });
    for (const assetId of ids) {
      await ctx.newMemoryAsset({ memoryId: other.id, assetId });
    }
    await runOn(sut, '2026-01-01');
    const [recap] = await recapsOf(ctx, user.id);
    await ctx.get(MemoryRepository).update(recap!.id, { isSaved });

    await runOn(sut, '2026-01-02');

    const memories = ctx.get(MemoryRepository);
    await expect(memories.getAssetIds(other.id, ids)).resolves.toEqual(new Set(ids));
    await expect(memories.getAssetIds(recap!.id, ids)).resolves.toEqual(new Set(ids));
  });

  it('is listed to its owner alone, not to a partner who sees the photos', async () => {
    const { ctx, sut } = setup();
    const { user } = await ctx.newUser();
    const { user: partner } = await ctx.newUser();
    await ctx.newPartner({ sharedById: user.id, sharedWithId: partner.id });
    await newYear(ctx, user.id);
    await runOn(sut, '2026-01-01');
    const [recap] = await recapsOf(ctx, user.id);
    const { memory: shared } = await ctx.newMemory({ ownerId: user.id, showAt: new Date('2026-01-01T00:00:00Z') });
    await ctx.newMemoryAsset({ memoryId: shared.id, assetId: await newPhoto(ctx, user.id, '2020-01-01') });

    const memories = ctx.get(MemoryRepository);
    const own = await memories.searchAccessible(user.id, {});
    const theirs = await memories.searchAccessible(partner.id, {});

    expect(own.map(({ id }) => id).toSorted()).toEqual([recap!.id, shared.id].toSorted());
    expect(theirs.map(({ id }) => id)).toEqual([shared.id]);
    await expect(memories.statisticsAccessible(partner.id, {}, Object.values(MemoryType))).resolves.toEqual({
      total: 1,
    });
  });

  describe('order', () => {
    it('shows a new one before everything already shown, but after what is still to come', async () => {
      await expect(listOn('2026-01-07T12:00:00Z')).resolves.toEqual(['upcoming', 'recap', 'later', 'before']);
    });

    it('sorts it like any other once it is opened, or after a week', async () => {
      const usual = ['upcoming', 'later', 'recap', 'before'];
      await expect(listOn('2026-01-07T12:00:00Z', new Date('2026-01-02'))).resolves.toEqual(usual);
      await expect(listOn('2026-01-09T12:00:00Z')).resolves.toEqual(usual);
    });

    it('leaves oldest first alone', async () => {
      await expect(listOn('2026-01-07T12:00:00Z', undefined, AssetOrderWithRandom.Asc)).resolves.toEqual([
        'before',
        'recap',
        'later',
        'upcoming',
      ]);
    });
  });
});
