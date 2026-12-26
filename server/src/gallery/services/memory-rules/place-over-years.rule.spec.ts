import { DateTime } from 'luxon';
import { MemoryPlaceYear } from 'src/gallery/repositories/memory-rule-asset.repository.js';
import {
  MIN_ASSETS_PER_YEAR,
  PlaceOverYearsMemoryRule,
  TRIGGER_DAY,
} from 'src/gallery/services/memory-rules/place-over-years.rule.js';

const target = DateTime.utc(2026, 6, TRIGGER_DAY);
const row = (city: string, country: string, year: number, assetCount: number, dayCount = 3): MemoryPlaceYear => ({
  city,
  country,
  year,
  assetCount,
  dayCount,
  firstDate: new Date(Date.UTC(year, 5, 1)),
  lastDate: new Date(Date.UTC(year, 5, 10)),
});
const home = row('Cologne', 'Germany', 2024, 900, 200);
const photos = (year: number, count: number) =>
  Array.from({ length: count }, (_, index) => ({
    id: `${year}-${index}`,
    localDateTime: new Date(Date.UTC(year, 5, 1, index)),
  }));

const setup = (rows: MemoryPlaceYear[]) => {
  const assetRepository = {
    getMemoryPlaceYears: vi.fn().mockResolvedValue(rows),
    getMemoryAssetsForLocation: vi.fn((_owner: string, { city }: { city: string | null }) =>
      Promise.resolve(
        rows.filter((item) => item.city === city).flatMap(({ year, assetCount }) => photos(year, assetCount)),
      ),
    ),
    hasRuleMemory: vi.fn().mockResolvedValue(false),
  };
  return { rule: new PlaceOverYearsMemoryRule(assetRepository), assetRepository };
};

describe(PlaceOverYearsMemoryRule.name, () => {
  const lisbon = [2019, 2021, 2024].map((year) => row('Lisbon', 'Portugal', year, 10));

  it('asks nothing on any other day', async () => {
    const { rule, assetRepository } = setup([home, ...lisbon]);
    await expect(rule.evaluate({ ownerId: 'user-1', target: target.minus({ days: 1 }) })).resolves.toEqual([]);
    expect(assetRepository.getMemoryPlaceYears).not.toHaveBeenCalled();
  });

  it('shows a place of three years or more, and never home', async () => {
    const { rule } = setup([home, ...lisbon, row('Paris', 'France', 2022, 200)]);
    const candidates = await rule.evaluate({ ownerId: 'user-1', target });

    expect(candidates).toHaveLength(1);
    expect(candidates[0]).toMatchObject({
      ruleId: 'place_over_years',
      dedupeKey: 'place_over_years:portugal:lisbon:2026',
      context: { city: 'Lisbon', country: 'Portugal', firstYear: 2019, lastYear: 2024, count: 30 },
    });
  });

  it('counts only years with enough photos, and leaves the photos of the others out', async () => {
    const passing = row('Lisbon', 'Portugal', 2017, MIN_ASSETS_PER_YEAR - 1);
    const [candidate] = await setup([home, ...lisbon, passing]).rule.evaluate({ ownerId: 'user-1', target });
    expect(candidate!.context).toMatchObject({ firstYear: 2019, count: 30 });

    await expect(
      setup([home, ...lisbon.slice(1), passing]).rule.evaluate({ ownerId: 'user-1', target }),
    ).resolves.toEqual([]);
  });

  it('grows to show every year, the newest too, with other photos the next year', async () => {
    const years = Array.from({ length: 18 }, (_, index) => 2009 + index);
    const { rule } = setup([home, ...years.map((year) => row('Lisbon', 'Portugal', year, 5))]);
    const idsOn = async (date: DateTime) => {
      const [candidate] = await rule.evaluate({ ownerId: 'user-1', target: date as DateTime<true> });
      return candidate!.assetIds;
    };

    const ids = await idsOn(target);
    expect(ids.map((id) => Number(id.slice(0, 4)))).toEqual(years);
    await expect(idsOn(target)).resolves.toEqual(ids);
    await expect(idsOn(target.plus({ years: 1 }))).resolves.not.toEqual(ids);
  });

  it('goes on to the next place when one had its turn this year', async () => {
    const porto = [2018, 2020, 2022].map((year) => row('Porto', 'Portugal', year, 5));
    const { rule, assetRepository } = setup([home, ...lisbon, ...porto]);
    assetRepository.hasRuleMemory.mockImplementation((_owner, _rule, key) =>
      Promise.resolve(key === 'place_over_years:portugal:lisbon:2026'),
    );
    const [candidate] = await rule.evaluate({ ownerId: 'user-1', target });
    expect(candidate!.context).toMatchObject({ city: 'Porto' });
  });
});
