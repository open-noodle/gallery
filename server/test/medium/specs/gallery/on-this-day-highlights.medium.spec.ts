import { Kysely } from 'kysely';
import { DateTime } from 'luxon';
import { AssetFileType, AssetType, AssetVisibility, MemoryType, SystemMetadataKey } from 'src/enum.js';
import { MemoryRuleAssetRepository } from 'src/gallery/repositories/memory-rule-asset.repository.js';
import { RuleMemoryService } from 'src/gallery/services/rule-memory.service.js';
import { AssetRepository } from 'src/repositories/asset.repository.js';
import { ConfigRepository } from 'src/repositories/config.repository.js';
import { DatabaseRepository } from 'src/repositories/database.repository.js';
import { JobRepository } from 'src/repositories/job.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { MemoryRepository } from 'src/repositories/memory.repository.js';
import { PersonRepository } from 'src/repositories/person.repository.js';
import { SystemMetadataRepository } from 'src/repositories/system-metadata.repository.js';
import { UserRepository } from 'src/repositories/user.repository.js';
import { DB } from 'src/schema/index.js';
import { MemoryService } from 'src/services/memory.service.js';
import { newMediumService } from 'test/medium.factory.js';
import { getKyselyDB } from 'test/utils.js';

let database: Kysely<DB>;

const setup = () => {
  const { sut, ctx } = newMediumService(MemoryService, {
    database,
    real: [
      AssetRepository,
      ConfigRepository,
      DatabaseRepository,
      MemoryRepository,
      MemoryRuleAssetRepository,
      PersonRepository,
      SystemMetadataRepository,
      UserRepository,
    ],
    mock: [JobRepository, LoggingRepository],
  });
  ctx.getMock(JobRepository).queue.mockResolvedValue();
  return { sut, ctx };
};

type Context = ReturnType<typeof setup>['ctx'];

const quality = (ctx: Context, assetId: string, ownerId: string, sharpness: number | null, isScreenshot = false) =>
  ctx.database
    .insertInto('asset_quality')
    .values({ assetId, ownerId, sharpness, isScreenshot, version: 1, screenshotVersion: 1 })
    .execute();

const newPhoto = async (
  ctx: Context,
  ownerId: string,
  localDateTime: string,
  dto: { type?: AssetType; visibility?: AssetVisibility } = {},
) => {
  const { asset } = await ctx.newAsset({ ownerId, localDateTime, ...dto });
  await ctx.newJobStatus({ assetId: asset.id });
  await ctx.newAssetFile({ assetId: asset.id, type: AssetFileType.Preview, path: `/preview-${asset.id}.jpg` });
  return asset.id;
};

beforeAll(async () => {
  database = await getKyselyDB();
});

beforeEach(async () => {
  // How far cards are made is remembered here.
  await database.deleteFrom('system_metadata').where('key', '=', SystemMetadataKey.MemoriesState).execute();
});

afterEach(() => {
  vi.useRealTimers();
});

describe('on-this-day highlights', () => {
  it('reads what the choice needs, for the owner and that day only', async () => {
    const { ctx } = setup();
    const { user } = await ctx.newUser();
    const { user: other } = await ctx.newUser();
    const { person: named } = await ctx.newPerson({ ownerId: user.id, name: 'Ada' });
    const { person: nameless } = await ctx.newPerson({ ownerId: user.id, name: '' });
    const { person: hidden } = await ctx.newPerson({ ownerId: user.id, name: 'Bob', isHidden: true });

    const first = await newPhoto(ctx, user.id, '2020-06-15T00:00:00.000Z');
    const favorite = await newPhoto(ctx, user.id, '2020-06-15T09:00:00.000Z');
    const theirs = await newPhoto(ctx, user.id, '2020-06-15T10:00:00.000Z');
    const face = await newPhoto(ctx, user.id, '2020-06-15T11:00:00.000Z');
    const stranger = await newPhoto(ctx, user.id, '2020-06-15T12:00:00.000Z');
    const unseen = await newPhoto(ctx, user.id, '2020-06-15T13:00:00.000Z');
    const last = await newPhoto(ctx, user.id, '2020-06-15T23:59:59.000Z', { type: AssetType.Video });

    await newPhoto(ctx, user.id, '2020-06-14T23:59:59.000Z');
    await newPhoto(ctx, user.id, '2020-06-16T00:00:00.000Z');
    await newPhoto(ctx, user.id, '2020-06-15T14:00:00.000Z', { visibility: AssetVisibility.Archive });
    await newPhoto(ctx, other.id, '2020-06-15T14:00:00.000Z');

    await ctx.database
      .insertInto('asset_favorite')
      .values([
        { assetId: favorite, userId: user.id },
        { assetId: theirs, userId: other.id },
      ])
      .execute();
    await ctx.newAssetFace({ assetId: face, personGroupId: named.personGroupId });
    await ctx.newAssetFace({ assetId: stranger, personGroupId: nameless.personGroupId });
    await ctx.newAssetFace({ assetId: unseen, personGroupId: hidden.personGroupId });
    await quality(ctx, favorite, user.id, 120);
    await quality(ctx, theirs, user.id, 80, true);
    await quality(ctx, last, user.id, null);

    const rows = await ctx
      .get(MemoryRuleAssetRepository)
      .getOnThisDayAssets(user.id, { year: 2020, month: 6, day: 15 });
    const nothing = {
      isFavorite: false,
      hasNamedPerson: false,
      hasHiddenPerson: false,
      isScreenshot: false,
      sharpness: null,
    };
    expect(rows.map(({ localDateTime: _, ...row }) => row)).toEqual([
      { ...nothing, id: first },
      { ...nothing, id: favorite, isFavorite: true, sharpness: 120 },
      { ...nothing, id: theirs, isScreenshot: true, sharpness: 80 },
      { ...nothing, id: face, hasNamedPerson: true },
      { ...nothing, id: stranger },
      { ...nothing, id: unseen, hasHiddenPerson: true },
      { ...nothing, id: last },
    ]);
  });

  it('makes one card per year with the best photos of a day of more than 20', async () => {
    const { sut, ctx } = setup();
    const { user } = await ctx.newUser();
    const now = DateTime.fromObject({ year: 2031, month: 6, day: 15 }, { zone: 'utc' });

    // 2030: 30 moments, five minutes apart, each a blurry shot followed by a sharp one. The last moment is a favorite.
    const sharp: string[] = [];
    let favorite = '';
    for (let index = 0; index < 30; index++) {
      const at = DateTime.fromISO('2030-06-15T10:00:00Z', { zone: 'utc' }).plus({ minutes: index * 5 });
      const blurry = await newPhoto(ctx, user.id, at.toISO()!);
      await quality(ctx, blurry, user.id, 10);
      const good = await newPhoto(ctx, user.id, at.plus({ seconds: 20 }).toISO()!);
      await quality(ctx, good, user.id, 500);
      sharp.push(good);
      favorite = blurry;
    }
    await ctx.database.insertInto('asset_favorite').values({ assetId: favorite, userId: user.id }).execute();

    // 2029: a small day nobody analysed.
    const small = [
      await newPhoto(ctx, user.id, '2029-06-15T09:00:00.000Z'),
      await newPhoto(ctx, user.id, '2029-06-15T12:00:00.000Z'),
      await newPhoto(ctx, user.id, '2029-06-15T18:00:00.000Z'),
    ];

    vi.useFakeTimers({ now: now.toJSDate(), toFake: ['Date'] });
    await sut.onMemoriesCreate();

    const memories = await ctx.get(MemoryRepository).search(user.id, { type: MemoryType.OnThisDay });
    const idsOf = (year: number) =>
      memories.find(({ data }) => (data as { year: number }).year === year)?.assets.map(({ id }) => id);

    expect(memories).toHaveLength(2);
    expect(idsOf(2029)).toEqual(small);
    const best = idsOf(2030)!;
    expect(best).toHaveLength(20);
    expect(best.at(-1)).toBe(favorite);
    expect(best.slice(0, -1).every((id) => sharp.includes(id))).toBe(true);
  });

  it('chooses again, instead of losing the card, when other cards show its photos', async () => {
    const { sut, ctx } = setup();
    const { user } = await ctx.newUser();
    const showAt = new Date('2031-06-15T00:00:00.000Z');
    const hideAt = new Date('2031-06-15T23:59:59.999Z');

    // Three moments of four shots each: the card starts with the sharp one of each.
    const day: string[] = [];
    for (const time of ['09:00', '12:00', '18:00']) {
      for (let shot = 0; shot < 4; shot++) {
        const id = await newPhoto(ctx, user.id, `2030-06-15T${time}:0${shot}.000Z`);
        await quality(ctx, id, user.id, shot === 2 ? 900 : 100);
        day.push(id);
      }
    }

    vi.useFakeTimers({ now: new Date('2031-06-15T02:00:00Z'), toFake: ['Date'] });
    await sut.onMemoriesCreate();
    const card = async () => {
      const [memory] = await ctx.get(MemoryRepository).search(user.id, { type: MemoryType.OnThisDay });
      return memory?.assets.map(({ id }) => id);
    };
    expect(await card()).toEqual([day[2], day[6], day[10]]);

    const claim = async (assetIds: string[]) =>
      ctx.get(MemoryRepository).create(
        {
          ownerId: user.id,
          type: MemoryType.Rule,
          data: { ruleId: 'month_recap', dedupeKey: assetIds[0], title: 'Recap', score: 1 } as never,
          memoryAt: showAt,
          showAt,
          hideAt,
          isSaved: true,
        },
        new Set(assetIds),
      );

    await claim([day[2]!, day[6]!]);
    await ctx.getService(RuleMemoryService).onRuleMemoriesCreate();
    expect(await card()).toEqual([day[0], day[4], day[10]]);

    // Nothing changes on the next night.
    await ctx.getService(RuleMemoryService).onRuleMemoriesCreate();
    expect(await card()).toEqual([day[0], day[4], day[10]]);

    // Fewer than three photos left that no other card shows: now the card goes.
    await claim(day.slice(0, 10));
    await ctx.getService(RuleMemoryService).onRuleMemoriesCreate();
    expect(await card()).toBeUndefined();
  });
});
