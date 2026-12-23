import { DateTime } from 'luxon';
import { GalleryPersonRepository } from 'src/gallery/repositories/gallery-person.repository.js';
import { MemoryAsset, MemoryRuleAssetRepository } from 'src/gallery/repositories/memory-rule-asset.repository.js';
import { medianTime, sampleAssetsAcrossGroups } from 'src/gallery/services/memory-rules/curation.util.js';
import {
  MemoryRule,
  MemoryRuleCandidate,
  MemoryRuleContext,
} from 'src/gallery/services/memory-rules/memory-rule.interface.js';

export const TRIGGER_DAY = 4;
export const MIN_YEARS = 3;
export const MIN_ASSETS = 12;
export const CANDIDATE_POOL = 30;
export const ASSET_CAP = 16;
export const VISIBLE_FOR_DAYS = 4;
export const SCORE_BASE = 95;
export const MAX_YEAR_BONUS = 30;
/** Not the epoch: scans carry the date the picture was taken. */
export const BEFORE_PHOTOGRAPHY = new Date(Date.UTC(1800, 0, 1));

/**
"Anna over the years": one person or pet, a few photos from every year they are in. Each comes round once a calendar
year, the most photographed first, so a year of months shows up to twelve different faces.
*/
export class PersonOverYearsMemoryRule implements MemoryRule {
  readonly id = 'person_over_years';

  constructor(
    private personRepository: Pick<GalleryPersonRepository, 'getPeopleAcrossYears'>,
    private assetRepository: Pick<MemoryRuleAssetRepository, 'getMemoryAssetsForPersonWindow' | 'hasRuleMemory'>,
  ) {}

  async evaluate({ ownerId, target }: MemoryRuleContext): Promise<MemoryRuleCandidate[]> {
    if (target.day !== TRIGGER_DAY) {
      return [];
    }

    const takenBefore = target.endOf('day').toJSDate();
    const people = await this.personRepository.getPeopleAcrossYears(ownerId, {
      takenBefore,
      minYears: MIN_YEARS,
      minAssets: MIN_ASSETS,
      limit: CANDIDATE_POOL,
    });

    for (const person of people) {
      const dedupeKey = `${this.id}:${person.id}:${target.year}`;
      // Asked here as well as in the engine, so that only the person who is next has their photos read.
      if (await this.assetRepository.hasRuleMemory(ownerId, this.id, dedupeKey)) {
        continue;
      }

      const assets = await this.assetRepository.getMemoryAssetsForPersonWindow(ownerId, person.id, {
        from: BEFORE_PHOTOGRAPHY,
        to: target.startOf('day').toJSDate(),
      });
      const byYear = groupByYear(assets);
      if (byYear.size < MIN_YEARS || assets.length < MIN_ASSETS) {
        continue;
      }

      const years = byYear
        .keys()
        .toArray()
        .toSorted((left, right) => left - right);
      const groups = years.map((year) => byYear.get(year)!);
      return [
        {
          ruleId: this.id,
          dedupeKey,
          score: SCORE_BASE + Math.min(years.length * 3, MAX_YEAR_BONUS),
          assetIds: sampleAssetsAcrossGroups(groups, ASSET_CAP),
          memoryAt: DateTime.fromJSDate(medianTime(assets), { zone: 'utc' }),
          visibleForDays: VISIBLE_FOR_DAYS,
          context: {
            personId: person.id,
            personName: person.name,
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

export const groupByYear = <T extends MemoryAsset>(assets: T[]): Map<number, T[]> =>
  Map.groupBy(assets, ({ localDateTime }) => localDateTime.getUTCFullYear());
