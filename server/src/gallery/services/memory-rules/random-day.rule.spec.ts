import { DateTime } from 'luxon';
import { MemoryDayCount } from 'src/gallery/repositories/memory-rule-asset.repository.js';
import { MIN_ASSETS, RandomDayMemoryRule } from 'src/gallery/services/memory-rules/random-day.rule.js';

/** A Tuesday. */
const target = DateTime.utc(2026, 6, 2);
const day = (iso: string, count = 10): MemoryDayCount => ({ day: new Date(`${iso}T00:00:00Z`), count });

const setup = (days: MemoryDayCount[], cities: (string | null)[] = [null]) => {
  const assetRepository = {
    getMemoryDailyCounts: vi.fn().mockResolvedValue(days),
    getMemoryAssetsForDays: vi.fn((_owner: string, { from }: { from: Date; to: Date }) =>
      Promise.resolve(
        Array.from({ length: days.find((item) => item.day.getTime() === from.getTime())?.count ?? 0 }, (_, index) => ({
          id: `asset-${index}`,
          localDateTime: new Date(from.getTime() + index * 60_000),
          country: 'Portugal',
          city: cities[index % cities.length]!,
        })),
      ),
    ),
    hasRuleMemory: vi.fn().mockResolvedValue(false),
  };
  return { rule: new RandomDayMemoryRule(assetRepository), assetRepository };
};

describe(RandomDayMemoryRule.name, () => {
  it('asks nothing on any other weekday', async () => {
    const { rule, assetRepository } = setup([day('2019-10-03')]);
    await expect(rule.evaluate({ ownerId: 'user-1', target: target.plus({ days: 1 }) })).resolves.toEqual([]);
    expect(assetRepository.getMemoryDailyCounts).not.toHaveBeenCalled();
  });

  it('shows a day, and its place when most of its photos are there', async () => {
    const [plain] = await setup([day('2019-10-03')]).rule.evaluate({ ownerId: 'user-1', target });
    expect(plain).toMatchObject({
      ruleId: 'random_day',
      dedupeKey: 'random_day:2019-10-03',
      visibleForDays: 2,
      context: { year: 2019, month: 10, day: 3, count: 10 },
    });
    expect(plain!.context).not.toHaveProperty('city');

    const [placed] = await setup([day('2019-10-03')], ['Lisbon']).rule.evaluate({ ownerId: 'user-1', target });
    expect(placed!.context).toMatchObject({ city: 'Lisbon' });

    const [split] = await setup([day('2019-10-03')], ['Lisbon', 'Porto']).rule.evaluate({ ownerId: 'user-1', target });
    expect(split!.context).not.toHaveProperty('city');
  });

  it.each([
    ['the same date', '2019-06-02'],
    ['a few days off', '2020-06-08'],
    ['too few photos', '2019-10-03', MIN_ASSETS - 1],
  ])('leaves out %s', async (_, iso, count = 10) => {
    await expect(setup([day(iso, count)]).rule.evaluate({ ownerId: 'user-1', target })).resolves.toEqual([]);
  });

  it('knows that the end of December is close to the start of January', async () => {
    const newYear = DateTime.utc(2027, 1, 5);
    expect(newYear.weekday).toBe(2);
    await expect(setup([day('2019-12-31')]).rule.evaluate({ ownerId: 'user-1', target: newYear })).resolves.toEqual([]);
  });

  it('picks the same day when the night is run again, and another one another week', async () => {
    const days = Array.from({ length: 28 }, (_, index) => day(`2019-10-${String(index + 1).padStart(2, '0')}`));
    const { rule } = setup(days);
    const [first] = await rule.evaluate({ ownerId: 'user-1', target });
    const [again] = await rule.evaluate({ ownerId: 'user-1', target });
    expect(again!.dedupeKey).toBe(first!.dedupeKey);

    const weeks = await Promise.all(
      [1, 2, 3, 4].map((weeks) => rule.evaluate({ ownerId: 'user-1', target: target.plus({ weeks }) })),
    );
    expect(new Set(weeks.map(([candidate]) => candidate!.dedupeKey)).size).toBeGreaterThan(1);
  });
});
