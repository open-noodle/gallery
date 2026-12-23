import { DateTime } from 'luxon';
import { MemoryRuleAssetRepository } from 'src/gallery/repositories/memory-rule-asset.repository.js';
import { medianTime, sampleAssetsAcrossGroups } from 'src/gallery/services/memory-rules/curation.util.js';
import {
  MemoryRule,
  MemoryRuleCandidate,
  MemoryRuleContext,
} from 'src/gallery/services/memory-rules/memory-rule.interface.js';
import { groupByYear } from 'src/gallery/services/memory-rules/person-over-years.rule.js';
import { placesWorthRemembering } from 'src/gallery/services/memory-rules/place-years.util.js';

export const TRIGGER_DAY = 10;
export const MIN_YEARS = 3;
/** A year counts with at least this many photos there: one photo from a train window is not a visit. */
export const MIN_ASSETS_PER_YEAR = 4;
export const ASSET_CAP = 16;
export const VISIBLE_FOR_DAYS = 3;
export const SCORE_BASE = 90;
export const MAX_YEAR_BONUS = 30;

/** "Lisbon over the years": a place you keep going back to, a few photos from every visit. */
export class PlaceOverYearsMemoryRule implements MemoryRule {
  readonly id = 'place_over_years';

  constructor(
    private assetRepository: Pick<
      MemoryRuleAssetRepository,
      'getMemoryPlaceYears' | 'getMemoryAssetsForLocation' | 'hasRuleMemory'
    >,
  ) {}

  async evaluate({ ownerId, target }: MemoryRuleContext): Promise<MemoryRuleCandidate[]> {
    if (target.day !== TRIGGER_DAY) {
      return [];
    }

    const takenBefore = target.endOf('day').toJSDate();
    const rows = await this.assetRepository.getMemoryPlaceYears(ownerId, { takenBefore });
    const places = placesWorthRemembering(rows)
      .map((place) => ({ ...place, years: place.years.filter((year) => year.assetCount >= MIN_ASSETS_PER_YEAR) }))
      .filter(({ years }) => years.length >= MIN_YEARS)
      // Stable: places with as many years stay in order of photos.
      .toSorted((left, right) => right.years.length - left.years.length);

    for (const place of places) {
      const dedupeKey = `${this.id}:${place.key}:${target.year}`;
      if (await this.assetRepository.hasRuleMemory(ownerId, this.id, dedupeKey)) {
        continue;
      }

      const visits = new Set(place.years.map(({ year }) => year));
      const all = await this.assetRepository.getMemoryAssetsForLocation(ownerId, {
        country: place.country,
        city: place.city,
        takenAfter: place.cluster.firstDate,
        takenBefore,
      });
      const byYear = groupByYear(all.filter(({ localDateTime }) => visits.has(localDateTime.getUTCFullYear())));
      if (byYear.size < MIN_YEARS) {
        continue;
      }

      const years = byYear
        .keys()
        .toArray()
        .toSorted((left, right) => left - right);
      const groups = years.map((year) => byYear.get(year)!);
      const assets = groups.flat();
      return [
        {
          ruleId: this.id,
          dedupeKey,
          score: SCORE_BASE + Math.min(years.length * 3, MAX_YEAR_BONUS),
          assetIds: sampleAssetsAcrossGroups(groups, ASSET_CAP),
          memoryAt: DateTime.fromJSDate(medianTime(assets), { zone: 'utc' }),
          visibleForDays: VISIBLE_FOR_DAYS,
          context: {
            country: place.country,
            city: place.city,
            firstYear: years[0],
            lastYear: years.at(-1),
            count: assets.length,
          },
        },
      ];
    }

    return [];
  }
}
