import { Kysely } from 'kysely';
import { DateTime } from 'luxon';
import { AssetFileType, AssetVisibility, JobName, MemoryType } from 'src/enum.js';
import { GalleryPersonRepository } from 'src/gallery/repositories/gallery-person.repository.js';
import { MemoryRuleAssetRepository } from 'src/gallery/repositories/memory-rule-asset.repository.js';
import { RuleMemoryService } from 'src/gallery/services/rule-memory.service.js';
import { AssetRepository } from 'src/repositories/asset.repository.js';
import { ConfigRepository } from 'src/repositories/config.repository.js';
import { DatabaseRepository } from 'src/repositories/database.repository.js';
import { JobRepository } from 'src/repositories/job.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { MemoryRepository } from 'src/repositories/memory.repository.js';
import { ResourceRepository } from 'src/repositories/resource.repository.js';
import { SystemMetadataRepository } from 'src/repositories/system-metadata.repository.js';
import { UserRepository } from 'src/repositories/user.repository.js';
import { DB } from 'src/schema/index.js';
import { MemoryService } from 'src/services/memory.service.js';
import { newMediumService } from 'test/medium.factory.js';
import { getKyselyDB } from 'test/utils.js';

const setup = async () => {
  // A database of its own: the nightly job keeps one cursor for everybody.
  const database: Kysely<DB> = await getKyselyDB();
  const { sut, ctx } = newMediumService(MemoryService, {
    database,
    real: [
      AssetRepository,
      ConfigRepository,
      DatabaseRepository,
      GalleryPersonRepository,
      MemoryRepository,
      MemoryRuleAssetRepository,
      SystemMetadataRepository,
      UserRepository,
    ],
    mock: [ResourceRepository, JobRepository, LoggingRepository],
  });
  const rules = ctx.getService(RuleMemoryService);
  ctx.getMock(JobRepository).queue.mockImplementation(async (item) => {
    if (item.name === JobName.MemoryRuleGenerate) {
      await rules.onRuleMemoriesCreate();
    }
  });
  const { user } = await ctx.newUser();
  return { sut, ctx, user };
};

type Ctx = Awaited<ReturnType<typeof setup>>['ctx'];

/** `count` photos of one day, an hour apart, in a place and of somebody if given. */
const photos = async (
  ctx: Ctx,
  ownerId: string,
  day: string,
  count: number,
  {
    place,
    personGroupId,
    visibility = AssetVisibility.Timeline,
    withPreview = true,
  }: {
    place?: [country: string, city: string];
    personGroupId?: string;
    visibility?: AssetVisibility;
    withPreview?: boolean;
  } = {},
) => {
  const ids: string[] = [];
  for (let index = 0; index < count; index++) {
    const localDateTime = `${day}T${String(index).padStart(2, '0')}:00:00.000Z`;
    const { asset } = await ctx.newAsset({ ownerId, localDateTime, visibility });
    await ctx.newExif({ assetId: asset.id, country: place?.[0] ?? null, city: place?.[1] ?? null });
    if (withPreview) {
      await ctx
        .get(AssetRepository)
        .upsertFiles([{ assetId: asset.id, type: AssetFileType.Preview, path: `/preview-${asset.id}.jpg` }]);
    }
    if (personGroupId) {
      await ctx.newAssetFace({ assetId: asset.id, personGroupId, isVisible: true });
    }
    ids.push(asset.id);
  }
  return ids;
};

const generate = async ({ sut, ctx, user }: Awaited<ReturnType<typeof setup>>, target: DateTime, ruleId: string) => {
  vi.setSystemTime(target.toJSDate());
  await sut.onMemoriesCreate();
  const memories = await ctx.get(MemoryRepository).search(user.id, { type: MemoryType.Rule, for: target.toJSDate() });
  return memories.filter((memory) => (memory.data as { ruleId?: string }).ruleId === ruleId);
};

const contextOf = (memory: { data: unknown } | undefined) => (memory?.data as { context?: unknown })?.context;

const HOME: [string, string] = ['Germany', 'Cologne'];

describe('memory rules that look over the years', () => {
  beforeEach(() => {
    vi.useFakeTimers({ toFake: ['Date'] });
  });

  afterEach(() => {
    vi.useRealTimers();
    vi.unstubAllEnvs();
  });

  describe('person_over_years', () => {
    const target = DateTime.utc(2026, 6, 4);

    it.each([
      ['a person', {}, true],
      ['a pet', { type: 'pet' }, true],
      ['somebody hidden', { isHidden: true }, false],
      ['nobody with a name', { name: '' }, false],
    ])('for %s', async (_, overrides, isShown) => {
      const world = await setup();
      const { ctx, user } = world;
      const { person } = await ctx.newPerson({ ownerId: user.id, name: 'Anna', ...overrides });
      if ('name' in overrides) {
        await ctx.database
          .updateTable('person')
          .set({ name: '' })
          .where('personGroupId', '=', person.personGroupId)
          .execute();
      }
      for (const year of [2018, 2021, 2024]) {
        await photos(ctx, user.id, `${year}-03-05`, 5, { personGroupId: person.personGroupId });
      }

      const memories = await generate(world, target, 'person_over_years');

      const shown = {
        personId: person.personGroupId,
        personName: 'Anna',
        firstYear: 2018,
        lastYear: 2024,
        count: 15,
      };
      expect(memories.map((memory) => contextOf(memory))).toEqual(isShown ? [shown] : []);
      const years = memories.flatMap(({ assets }) =>
        assets.map(({ localDateTime }) => new Date(localDateTime).getUTCFullYear()),
      );
      expect(new Set(years)).toEqual(new Set(isShown ? [2018, 2021, 2024] : []));
    });

    it('needs three years of photos that can be shown, all of them the owner’s', async () => {
      const world = await setup();
      const { ctx, user } = world;
      const { user: other } = await ctx.newUser();
      const { person } = await ctx.newPerson({ ownerId: user.id, name: 'Anna' });
      const { personGroupId } = person;
      await photos(ctx, user.id, '2018-03-05', 10, { personGroupId });
      await photos(ctx, user.id, '2021-03-05', 10, { personGroupId });
      await photos(ctx, user.id, '2022-03-05', 5, { personGroupId, visibility: AssetVisibility.Archive });
      await photos(ctx, user.id, '2023-03-05', 5, { personGroupId, withPreview: false });
      await photos(ctx, other.id, '2024-03-05', 5, { personGroupId });

      await expect(generate(world, target, 'person_over_years')).resolves.toEqual([]);
    });

    it('goes back to before 1970', async () => {
      const world = await setup();
      const { ctx, user } = world;
      const { person } = await ctx.newPerson({ ownerId: user.id, name: 'Anna' });
      for (const year of [1948, 1955, 1961, 1968]) {
        await photos(ctx, user.id, `${year}-03-05`, 5, { personGroupId: person.personGroupId });
      }

      const [memory, ...others] = await generate(world, target, 'person_over_years');

      expect(others).toEqual([]);
      expect(contextOf(memory)).toMatchObject({ firstYear: 1948, lastYear: 1968, count: 20 });
    });
  });

  // The days are UTC days, whatever zone the server runs in.
  describe.each(['UTC', 'Europe/Berlin', 'America/New_York', 'Pacific/Auckland'])('on a server in %s', (zone) => {
    beforeEach(() => {
      vi.stubEnv('TZ', zone);
    });

    it('random_day names the day its photos are from, and shows all of them', async () => {
      const world = await setup();
      const { ctx, user } = world;
      const day = await photos(ctx, user.id, '2019-03-15', 24);
      await photos(ctx, user.id, '2019-03-14', 1);
      await photos(ctx, user.id, '2019-03-16', 1);

      const [memory] = await generate(world, DateTime.utc(2026, 6, 2), 'random_day');

      expect(contextOf(memory)).toEqual({ year: 2019, month: 3, day: 15, count: 24 });
      expect(day).toEqual(expect.arrayContaining(memory!.assets.map(({ id }) => id)));
    });

    it('back_in_the_day keeps to its month and shows its first and last day whole', async () => {
      const world = await setup();
      const { ctx, user } = world;
      await photos(ctx, user.id, '2014-03-01', 24);
      await photos(ctx, user.id, '2014-03-07', 24);

      const memories = await generate(world, DateTime.utc(2026, 6, 27), 'back_in_the_day');

      expect(memories.map((memory) => contextOf(memory))).toEqual([{ year: 2014, month: 3, count: 48 }]);
    });

    it('counts the days of a person as the days their photos are from', async () => {
      const { ctx, user } = await setup();
      const { person } = await ctx.newPerson({ ownerId: user.id, name: 'Anna' });
      const { personGroupId } = person;
      await photos(ctx, user.id, '2019-03-15', 3, { personGroupId });

      await expect(
        ctx
          .get(MemoryRuleAssetRepository)
          .getMemoryPersonDailyCounts(user.id, [personGroupId], { takenBefore: new Date('2020-01-01T00:00:00.000Z') }),
      ).resolves.toEqual([{ personId: personGroupId, day: new Date('2019-03-15T00:00:00.000Z'), count: 3 }]);
    });
  });

  it('place_over_years shows a place of three years and not home', async () => {
    const world = await setup();
    const { ctx, user } = world;
    for (const year of [2019, 2021, 2023]) {
      await photos(ctx, user.id, `${year}-02-01`, 12, { place: HOME });
      await photos(ctx, user.id, `${year}-07-10`, 5, { place: ['Portugal', 'Lisbon'] });
    }
    // A country alone, or an empty city, is no place to name.
    await photos(ctx, user.id, '2020-07-10', 5, { place: ['Portugal', ''] });

    const memories = await generate(world, DateTime.utc(2026, 6, 10), 'place_over_years');

    expect(memories.map((memory) => contextOf(memory))).toEqual([
      { country: 'Portugal', city: 'Lisbon', firstYear: 2019, lastYear: 2023, count: 15 },
    ]);
  });

  it('back_in_the_day shows a full week of five years ago or more', async () => {
    const world = await setup();
    const { ctx, user } = world;
    const week = [...(await photos(ctx, user.id, '2014-03-10', 6)), ...(await photos(ctx, user.id, '2014-03-12', 6))];
    await photos(ctx, user.id, '2014-03-28', 2);
    await photos(ctx, user.id, '2023-05-05', 20);

    const [memory, ...others] = await generate(world, DateTime.utc(2026, 6, 27), 'back_in_the_day');

    expect(others).toEqual([]);
    expect(contextOf(memory)).toEqual({ year: 2014, month: 3, count: 12 });
    expect(memory!.assets.map(({ id }) => id).toSorted()).toEqual(week.toSorted());
  });

  it('random_day shows a day more than a year ago, whole in UTC', async () => {
    const world = await setup();
    const { ctx, user } = world;
    const day = await photos(ctx, user.id, '2019-10-03', 9, { place: ['Portugal', 'Porto'] });
    await photos(ctx, user.id, '2019-10-02', 7);
    await photos(ctx, user.id, '2026-01-10', 20);

    // A Tuesday.
    const [memory, ...others] = await generate(world, DateTime.utc(2026, 6, 2), 'random_day');

    expect(others).toEqual([]);
    expect(contextOf(memory)).toEqual({ year: 2019, month: 10, day: 3, count: 9, city: 'Porto' });
    expect(memory!.assets.map(({ id }) => id).toSorted()).toEqual(day.toSorted());
  });

  it('random_place shows a place not visited for a year, and never one visited since', async () => {
    const world = await setup();
    const { ctx, user } = world;
    await photos(ctx, user.id, '2024-02-01', 24, { place: HOME });
    await photos(ctx, user.id, '2024-02-02', 24, { place: HOME });
    await photos(ctx, user.id, '2019-09-01', 9, { place: ['Portugal', 'Porto'] });
    await photos(ctx, user.id, '2019-04-01', 9, { place: ['France', 'Paris'] });
    await photos(ctx, user.id, '2025-12-01', 1, { place: ['France', 'Paris'] });

    // A Friday.
    const memories = await generate(world, DateTime.utc(2026, 6, 5), 'random_place');

    expect(memories.map((memory) => contextOf(memory))).toEqual([
      { country: 'Portugal', city: 'Porto', year: 2019, month: 9, count: 9 },
    ]);
  });
});
