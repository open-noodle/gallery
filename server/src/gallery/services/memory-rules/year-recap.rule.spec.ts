import { DateTime } from 'luxon';
import { AssetType } from 'src/enum.js';
import type { RecapPickRow } from 'src/gallery/repositories/recap.repository.js';
import { ASSET_CAP, YearRecapMemoryRule } from 'src/gallery/services/memory-rules/year-recap.rule.js';

const pick = (id: string, period: number, day = 1): RecapPickRow & { period: number } => ({
  id,
  type: AssetType.Image,
  localDateTime: new Date(Date.UTC(2025, period - 1, day, 12)),
  thumbhash: null,
  duplicateId: null,
  period,
});

describe(YearRecapMemoryRule.name, () => {
  const getDays = vi.fn();
  const getPicks = vi.fn();
  const owner = { id: 'user', visibleSpaceIds: ['space'] };
  const sut = new YearRecapMemoryRule({ getDays, getPicks }, () => Promise.resolve(owner));
  const evaluate = (day = '2026-01-01') =>
    sut.evaluate({ ownerId: 'user', target: DateTime.fromISO(day, { zone: 'utc' }) });

  beforeEach(() => {
    getDays.mockReset().mockResolvedValue([{ day: '2025-03-01', count: 10 }]);
    getPicks.mockReset().mockResolvedValue([pick('march', 3)]);
  });

  it.each(['2026-01-01', '2026-12-26'])('is about the last finished year on %s', async (day) => {
    const [memory] = await evaluate(day);
    expect(memory).toMatchObject({
      ruleId: 'year_recap',
      dedupeKey: 'year_recap:2025',
      context: { year: 2025, count: 10 },
      assetIds: ['march'],
    });
    const range = { from: new Date('2025-01-01Z'), before: new Date('2026-01-01Z') };
    expect(getDays).toHaveBeenCalledWith(owner, range);
    expect(getPicks).toHaveBeenCalledWith(owner, range);
  });

  it('has nothing for a year with a handful of photos, or with none to show', async () => {
    getDays.mockResolvedValue([{ day: '2025-03-01', count: 9 }]);
    await expect(evaluate()).resolves.toEqual([]);
    getDays.mockResolvedValue([{ day: '2025-03-01', count: 90 }]);
    getPicks.mockResolvedValue([]);
    await expect(evaluate()).resolves.toEqual([]);
  });

  it('takes the best of every month, then the next ones, and none twice', async () => {
    getPicks.mockResolvedValue([
      pick('jan-1', 1, 1),
      { ...pick('jan-burst', 1, 1) },
      pick('jan-2', 1, 9),
      pick('feb-1', 2),
    ]);
    const [memory] = await evaluate();
    expect(memory!.assetIds).toEqual(['jan-1', 'feb-1', 'jan-2']);
  });

  it('stops at the cap', async () => {
    getPicks.mockResolvedValue(
      Array.from({ length: 12 * 12 }, (_, k) => pick(String(k), (k % 12) + 1, 1 + Math.floor(k / 12))),
    );
    const [memory] = await evaluate();
    expect(memory!.assetIds).toHaveLength(ASSET_CAP);
  });
});
