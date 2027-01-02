import { DateTime } from 'luxon';
import { MemoryRuleAssetRepository } from 'src/gallery/repositories/memory-rule-asset.repository.js';
import { dominantBy, medianTime, sampleAssetsByTime } from 'src/gallery/services/memory-rules/curation.util.js';
import {
  MemoryRule,
  MemoryRuleCandidate,
  MemoryRuleContext,
} from 'src/gallery/services/memory-rules/memory-rule.interface.js';
import { shuffleBySeed } from 'src/gallery/services/memory-rules/pick.util.js';
import { placeKeyOf } from 'src/gallery/services/memory-rules/trip.util.js';

/** Tuesday, as luxon counts. */
export const TRIGGER_WEEKDAY = 2;
export const MIN_ASSETS = 8;
/** This close to today's date, in any year, "On this day" has it or is about to. */
export const ANNIVERSARY_MARGIN_DAYS = 7;
export const MIN_PLACE_DOMINANCE = 0.6;
export const ASSET_CAP = 10;
export const VISIBLE_FOR_DAYS = 2;
export const SCORE_BASE = 40;

/** Days between two dates of the year, the short way round. */
const daysApartInYear = (left: DateTime, right: DateTime): number => {
  const apart = Math.abs(left.ordinal - right.ordinal);
  return Math.min(apart, 365 - apart);
};

/** "Remember 3 June 2019?": any well photographed day more than a year ago, for no reason at all. */
export class RandomDayMemoryRule implements MemoryRule {
  readonly id = 'random_day';

  constructor(
    private assetRepository: Pick<
      MemoryRuleAssetRepository,
      'getMemoryDailyCounts' | 'getMemoryAssetsForDays' | 'hasRuleMemory'
    >,
  ) {}

  async evaluate({ ownerId, target }: MemoryRuleContext): Promise<MemoryRuleCandidate[]> {
    if (target.weekday !== TRIGGER_WEEKDAY) {
      return [];
    }

    const counts = await this.assetRepository.getMemoryDailyCounts(ownerId, {
      takenBefore: target.minus({ years: 1 }).endOf('day').toJSDate(),
    });
    const days = counts
      .filter(({ count }) => count >= MIN_ASSETS)
      .map(({ day }) => DateTime.fromJSDate(day, { zone: 'utc' }))
      .filter((day) => daysApartInYear(day, target) > ANNIVERSARY_MARGIN_DAYS);

    for (const day of shuffleBySeed(days, `${ownerId}:${target.toISODate()}`, (item) => item.toISODate()!)) {
      const dedupeKey = `${this.id}:${day.toISODate()}`;
      if (await this.assetRepository.hasRuleMemory(ownerId, this.id, dedupeKey)) {
        continue;
      }

      const date = day.toJSDate();
      const assets = await this.assetRepository.getMemoryAssetsForDays(ownerId, { from: date, to: date });
      if (assets.length < MIN_ASSETS) {
        return [];
      }

      // Of all the day's photos, so that a place is named only when it is what most of them show.
      const place = dominantBy(assets, ({ country, city }) => (city?.trim() ? placeKeyOf(country, city) : ''));
      const city = place.key !== '' && place.ratio >= MIN_PLACE_DOMINANCE ? place.items[0]!.city : null;
      return [
        {
          ruleId: this.id,
          dedupeKey,
          score: SCORE_BASE + Math.min(assets.length, 20),
          assetIds: sampleAssetsByTime(assets, ASSET_CAP),
          memoryAt: DateTime.fromJSDate(medianTime(assets), { zone: 'utc' }),
          visibleForDays: VISIBLE_FOR_DAYS,
          context: { year: day.year, month: day.month, day: day.day, count: assets.length, ...(city && { city }) },
        },
      ];
    }

    return [];
  }
}
