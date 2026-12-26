import { DateTime } from 'luxon';
import { MemoryDayCount } from 'src/gallery/repositories/memory-rule-asset.repository.js';
import {
  BackInTheDayMemoryRule,
  MIN_ASSETS,
  TRIGGER_DAY,
} from 'src/gallery/services/memory-rules/back-in-the-day.rule.js';

const target = DateTime.utc(2026, 6, TRIGGER_DAY);
const day = (iso: string, count: number): MemoryDayCount => ({ day: new Date(`${iso}T00:00:00Z`), count });

const setup = (days: MemoryDayCount[]) => {
  const assetRepository = {
    getMemoryDailyCounts: vi.fn().mockResolvedValue(days),
    getMemoryAssetsForDays: vi.fn((_owner: string, { from, to }: { from: Date; to: Date }) =>
      Promise.resolve(
        days
          .filter((item) => item.day >= from && item.day <= to)
          .flatMap(({ day, count }) =>
            Array.from({ length: count }, (_, index) => ({
              id: `${day.toISOString().slice(0, 10)}-${index}`,
              localDateTime: new Date(day.getTime() + index * 60_000),
              country: null,
              city: null,
            })),
          ),
      ),
    ),
    hasRuleMemory: vi.fn().mockResolvedValue(false),
  };
  return { rule: new BackInTheDayMemoryRule(assetRepository), assetRepository };
};

describe(BackInTheDayMemoryRule.name, () => {
  it('asks nothing on any other day', async () => {
    const { rule, assetRepository } = setup([day('2014-03-04', 30)]);
    await expect(rule.evaluate({ ownerId: 'user-1', target: target.plus({ days: 1 }) })).resolves.toEqual([]);
    expect(assetRepository.getMemoryDailyCounts).not.toHaveBeenCalled();
  });

  it('looks only at what is five years old or more', async () => {
    const { rule, assetRepository } = setup([]);
    await expect(rule.evaluate({ ownerId: 'user-1', target })).resolves.toEqual([]);
    expect(assetRepository.getMemoryDailyCounts).toHaveBeenCalledWith('user-1', {
      takenBefore: DateTime.utc(2021, 6, TRIGGER_DAY).endOf('day').toJSDate(),
    });
  });

  it('shows the fullest week of the month, not all of it', async () => {
    const { rule } = setup([day('2014-03-01', 2), day('2014-03-10', 8), day('2014-03-12', 6), day('2014-03-30', 3)]);
    const [candidate] = await rule.evaluate({ ownerId: 'user-1', target });

    expect(candidate).toMatchObject({
      ruleId: 'back_in_the_day',
      dedupeKey: 'back_in_the_day:2014-03',
      visibleForDays: 5,
      context: { year: 2014, month: 3, count: 14 },
    });
    expect(candidate!.assetIds.every((id) => id.startsWith('2014-03-1'))).toBe(true);
  });

  it('never shows a month twice, and gives nothing once all had their turn or none has enough', async () => {
    const days = [day('2012-05-05', 20), day('2015-08-08', 20)];
    const { rule, assetRepository } = setup(days);
    const [first] = await rule.evaluate({ ownerId: 'user-1', target });
    assetRepository.hasRuleMemory.mockImplementation((_owner, _rule, key) => Promise.resolve(key === first!.dedupeKey));
    const [second] = await rule.evaluate({ ownerId: 'user-1', target });
    expect(new Set([first!.dedupeKey, second!.dedupeKey])).toEqual(
      new Set(['back_in_the_day:2012-05', 'back_in_the_day:2015-08']),
    );

    assetRepository.hasRuleMemory.mockResolvedValue(true);
    await expect(rule.evaluate({ ownerId: 'user-1', target })).resolves.toEqual([]);
    await expect(
      setup([day('2012-05-05', MIN_ASSETS - 1)]).rule.evaluate({ ownerId: 'user-1', target }),
    ).resolves.toEqual([]);
  });
});
