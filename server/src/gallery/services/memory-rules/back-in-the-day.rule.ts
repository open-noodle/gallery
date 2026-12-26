import { DateTime } from 'luxon';
import { MemoryRuleAssetRepository } from 'src/gallery/repositories/memory-rule-asset.repository.js';
import { densestChapter } from 'src/gallery/services/memory-rules/chapter.util.js';
import { medianTime, sampleAssetsByTime } from 'src/gallery/services/memory-rules/curation.util.js';
import {
  MemoryRule,
  MemoryRuleCandidate,
  MemoryRuleContext,
} from 'src/gallery/services/memory-rules/memory-rule.interface.js';
import { shuffleBySeed } from 'src/gallery/services/memory-rules/pick.util.js';

export const TRIGGER_DAY = 27;
export const MIN_YEARS_AGO = 5;
export const SPAN_DAYS = 7;
export const MIN_ASSETS = 10;
export const MAX_TRIES = 5;
export const ASSET_CAP = 12;
export const VISIBLE_FOR_DAYS = 5;
export const SCORE_BASE = 65;

/**
"Back in the day": the fullest week of some month at least five years ago. Every month of the past has the same
chance, so the years with fewer photos come up too.
*/
export class BackInTheDayMemoryRule implements MemoryRule {
  readonly id = 'back_in_the_day';

  constructor(
    private assetRepository: Pick<
      MemoryRuleAssetRepository,
      'getMemoryDailyCounts' | 'getMemoryAssetsForDays' | 'hasRuleMemory'
    >,
  ) {}

  async evaluate({ ownerId, target }: MemoryRuleContext): Promise<MemoryRuleCandidate[]> {
    if (target.day !== TRIGGER_DAY) {
      return [];
    }

    const takenBefore = target.minus({ years: MIN_YEARS_AGO }).endOf('day').toJSDate();
    const counts = await this.assetRepository.getMemoryDailyCounts(ownerId, { takenBefore });
    const byMonth = Map.groupBy(counts, ({ day }) => day.toISOString().slice(0, 7));

    const weeks = [...byMonth].flatMap(([month, days]) => {
      const week = densestChapter(days, SPAN_DAYS);
      return week && week.count >= MIN_ASSETS ? { month, week } : [];
    });

    const order = shuffleBySeed(weeks, `${ownerId}:${target.toISODate()}`, ({ month }) => month);
    let tries = 0;
    for (const { month, week } of order) {
      const dedupeKey = `${this.id}:${month}`;
      if (await this.assetRepository.hasRuleMemory(ownerId, this.id, dedupeKey)) {
        continue;
      }

      const assets = await this.assetRepository.getMemoryAssetsForDays(ownerId, week);
      if (assets.length < MIN_ASSETS) {
        if (++tries >= MAX_TRIES) {
          break;
        }
        continue;
      }

      const memoryAt = DateTime.fromJSDate(medianTime(assets), { zone: 'utc' });
      return [
        {
          ruleId: this.id,
          dedupeKey,
          score: SCORE_BASE + Math.min(assets.length, 20),
          assetIds: sampleAssetsByTime(assets, ASSET_CAP),
          memoryAt,
          visibleForDays: VISIBLE_FOR_DAYS,
          context: { year: memoryAt.year, month: memoryAt.month, count: assets.length },
        },
      ];
    }

    return [];
  }
}
