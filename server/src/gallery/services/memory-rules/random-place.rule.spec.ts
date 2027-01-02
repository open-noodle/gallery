import { DateTime } from 'luxon';
import { MemoryPlaceYear } from 'src/gallery/repositories/memory-rule-asset.repository.js';
import { MIN_ASSETS, RandomPlaceMemoryRule } from 'src/gallery/services/memory-rules/random-place.rule.js';

/** A Friday. */
const target = DateTime.utc(2026, 6, 5);
const row = (city: string, country: string, year: number, assetCount: number, dayCount = 3): MemoryPlaceYear => ({
  city,
  country,
  year,
  assetCount,
  dayCount,
  firstDate: new Date(Date.UTC(year, 8, 1)),
  lastDate: new Date(Date.UTC(year, 8, 10)),
});
const home = row('Cologne', 'Germany', 2024, 900, 200);

const setup = (rows: MemoryPlaceYear[]) => {
  const assetRepository = {
    getMemoryPlaceYears: vi.fn().mockResolvedValue(rows),
    getMemoryAssetsForLocation: vi.fn((_owner: string, options: { city: string | null; takenAfter: Date }) => {
      const found = rows.find(({ city, firstDate }) => city === options.city && firstDate === options.takenAfter);
      return Promise.resolve(
        Array.from({ length: found?.assetCount ?? 0 }, (_, index) => ({
          id: `${found!.year}-${index}`,
          localDateTime: new Date(found!.firstDate.getTime() + index * 60_000),
        })),
      );
    }),
    hasRuleMemory: vi.fn().mockResolvedValue(false),
  };
  return { rule: new RandomPlaceMemoryRule(assetRepository), assetRepository };
};

describe(RandomPlaceMemoryRule.name, () => {
  it('asks nothing on any other weekday', async () => {
    const { rule, assetRepository } = setup([home, row('Porto', 'Portugal', 2019, 20)]);
    await expect(rule.evaluate({ ownerId: 'user-1', target: target.plus({ days: 1 }) })).resolves.toEqual([]);
    expect(assetRepository.getMemoryPlaceYears).not.toHaveBeenCalled();
  });

  it('shows the year with most photos there', async () => {
    const { rule } = setup([home, row('Porto', 'Portugal', 2017, 9), row('Porto', 'Portugal', 2019, 20)]);
    const [candidate] = await rule.evaluate({ ownerId: 'user-1', target });
    expect(candidate).toMatchObject({
      ruleId: 'random_place',
      dedupeKey: 'random_place:portugal:porto',
      visibleForDays: 3,
      context: { city: 'Porto', country: 'Portugal', year: 2019, month: 9, count: 20 },
    });
  });

  it('leaves out home, a place of the last twelve months, and one with too few photos', async () => {
    const rows = [home, row('Paris', 'France', 2025, 40), row('Vienna', 'Austria', 2019, MIN_ASSETS - 1)];
    await expect(setup(rows).rule.evaluate({ ownerId: 'user-1', target })).resolves.toEqual([]);
  });

  it('goes on to another place when one had its turn', async () => {
    const { rule, assetRepository } = setup([
      home,
      row('Porto', 'Portugal', 2019, 20),
      row('Vienna', 'Austria', 2018, 20),
    ]);
    const [first] = await rule.evaluate({ ownerId: 'user-1', target });
    assetRepository.hasRuleMemory.mockImplementation((_owner, _rule, key) => Promise.resolve(key === first!.dedupeKey));
    const [second] = await rule.evaluate({ ownerId: 'user-1', target });
    expect(second!.dedupeKey).not.toBe(first!.dedupeKey);
  });
});
