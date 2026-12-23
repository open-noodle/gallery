import { DateTime } from 'luxon';
import {
  ASSET_CAP,
  MIN_ASSETS,
  PersonOverYearsMemoryRule,
  TRIGGER_DAY,
} from 'src/gallery/services/memory-rules/person-over-years.rule.js';

const target = DateTime.utc(2026, 6, TRIGGER_DAY);
const photos = (year: number, count: number) =>
  Array.from({ length: count }, (_, index) => ({
    id: `${year}-${index}`,
    localDateTime: new Date(Date.UTC(year, 3, 1 + index)),
  }));

const setup = (
  people: { id: string; name: string }[],
  assets = [2019, 2022, 2025].flatMap((year) => photos(year, 10)),
) => {
  const personRepository = { getPeopleAcrossYears: vi.fn().mockResolvedValue(people) };
  const assetRepository = {
    getMemoryAssetsForPersonWindow: vi.fn().mockResolvedValue(assets),
    hasRuleMemory: vi.fn().mockResolvedValue(false),
  };
  return { rule: new PersonOverYearsMemoryRule(personRepository, assetRepository), personRepository, assetRepository };
};

describe(PersonOverYearsMemoryRule.name, () => {
  const anna = { id: 'p1', name: 'Anna' };
  const ben = { id: 'p2', name: 'Ben' };

  it('asks nothing on any other day', async () => {
    const { rule, personRepository } = setup([anna]);
    await expect(rule.evaluate({ ownerId: 'user-1', target: target.plus({ days: 1 }) })).resolves.toEqual([]);
    expect(personRepository.getPeopleAcrossYears).not.toHaveBeenCalled();
  });

  it('shows photos of every year, with the facts its card is worded from', async () => {
    const { rule } = setup([anna]);
    const [candidate, ...others] = await rule.evaluate({ ownerId: 'user-1', target });

    expect(others).toEqual([]);
    expect(candidate).toMatchObject({
      ruleId: 'person_over_years',
      dedupeKey: 'person_over_years:p1:2026',
      visibleForDays: 4,
      context: { personId: 'p1', personName: 'Anna', firstYear: 2019, lastYear: 2025, count: 30 },
    });
    expect(candidate!.title).toBeUndefined();
    expect(candidate!.assetIds).toHaveLength(ASSET_CAP);
    expect(new Set(candidate!.assetIds.map((id) => id.slice(0, 4)))).toEqual(new Set(['2019', '2022', '2025']));
  });

  it('goes on to the next person when one had their turn this year, reading only the photos of who is shown', async () => {
    const { rule, assetRepository } = setup([anna, ben]);
    assetRepository.hasRuleMemory.mockImplementation((_owner, _rule, key) =>
      Promise.resolve(key === 'person_over_years:p1:2026'),
    );

    const [candidate] = await rule.evaluate({ ownerId: 'user-1', target });

    expect(candidate!.context).toMatchObject({ personId: 'p2' });
    expect(assetRepository.getMemoryAssetsForPersonWindow).toHaveBeenCalledTimes(1);
  });

  it('gives nothing for two years, or for too few photos', async () => {
    const twoYears = setup([anna], [...photos(2019, 10), ...photos(2025, 10)]);
    await expect(twoYears.rule.evaluate({ ownerId: 'user-1', target })).resolves.toEqual([]);

    const few = [...photos(2019, 1), ...photos(2022, 1), ...photos(2025, MIN_ASSETS - 3)];
    await expect(setup([anna], few).rule.evaluate({ ownerId: 'user-1', target })).resolves.toEqual([]);
    await expect(setup([]).rule.evaluate({ ownerId: 'user-1', target })).resolves.toEqual([]);
  });
});
