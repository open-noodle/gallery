import { DateTime } from 'luxon';
import { MemoryRuleAssetRepository } from 'src/gallery/repositories/memory-rule-asset.repository.js';
import { medianTime, sampleAssetsByTime } from 'src/gallery/services/memory-rules/curation.util.js';
import {
  MemoryRule,
  MemoryRuleCandidate,
  MemoryRuleContext,
} from 'src/gallery/services/memory-rules/memory-rule.interface.js';
import { shuffleBySeed } from 'src/gallery/services/memory-rules/pick.util.js';
import { placesWorthRemembering } from 'src/gallery/services/memory-rules/place-years.util.js';

/** Friday, as luxon counts: it stays over the weekend. */
export const TRIGGER_WEEKDAY = 5;
export const MIN_ASSETS = 8;
export const MIN_MONTHS_AWAY = 12;
export const ASSET_CAP = 12;
export const VISIBLE_FOR_DAYS = 3;
export const SCORE_BASE = 45;

/** "Remember Porto?": somewhere you have not been for a year or more, as it was the year you took most photos there. */
export class RandomPlaceMemoryRule implements MemoryRule {
  readonly id = 'random_place';

  constructor(
    private assetRepository: Pick<
      MemoryRuleAssetRepository,
      'getMemoryPlaceYears' | 'getMemoryAssetsForLocation' | 'hasRuleMemory'
    >,
  ) {}

  async evaluate({ ownerId, target }: MemoryRuleContext): Promise<MemoryRuleCandidate[]> {
    if (target.weekday !== TRIGGER_WEEKDAY) {
      return [];
    }

    const lastVisitBefore = target.minus({ months: MIN_MONTHS_AWAY }).startOf('day').toJSDate();
    const rows = await this.assetRepository.getMemoryPlaceYears(ownerId, {
      takenBefore: target.endOf('day').toJSDate(),
    });
    const places = placesWorthRemembering(rows).flatMap((place) => {
      // On a tie the later year, whose photos are better.
      const best = place.years.toSorted(
        (left, right) => right.assetCount - left.assetCount || right.year - left.year,
      )[0]!;
      return place.cluster.lastDate < lastVisitBefore && best.assetCount >= MIN_ASSETS ? { ...place, best } : [];
    });

    for (const place of shuffleBySeed(places, `${ownerId}:${target.toISODate()}`, ({ key }) => key)) {
      const dedupeKey = `${this.id}:${place.key}`;
      if (await this.assetRepository.hasRuleMemory(ownerId, this.id, dedupeKey)) {
        continue;
      }

      const assets = await this.assetRepository.getMemoryAssetsForLocation(ownerId, {
        country: place.country,
        city: place.city,
        takenAfter: place.best.firstDate,
        takenBefore: place.best.lastDate,
      });
      if (assets.length < MIN_ASSETS) {
        return [];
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
          context: {
            country: place.country,
            city: place.city,
            year: memoryAt.year,
            month: memoryAt.month,
            count: assets.length,
          },
        },
      ];
    }

    return [];
  }
}
