import { DateTime } from 'luxon';
import type { RecapOwner, RecapRepository } from 'src/gallery/repositories/recap.repository.js';
import type {
  MemoryRule,
  MemoryRuleCandidate,
  MemoryRuleContext,
} from 'src/gallery/services/memory-rules/memory-rule.interface.js';
import { YEAR_RECAP_RULE } from 'src/gallery/services/memory-rules/memory-type.metadata.js';
import { PhotoPicker, RECAP_MIN_COUNT, yearRange } from 'src/gallery/utils/recap.js';

export const ASSET_CAP = 24;
export const VISIBLE_FOR_DAYS = 14;

/**
"Your 2025": last year in one card, whose recap pages open from it. The photos on the card are what an app without
those pages plays, so they are the best of every month in turn, as on the recap's own cover.

Unlike the other rules it is not tied to a date: `RuleMemoryService.createYearRecaps` asks once a year for every user.
*/
export class YearRecapMemoryRule implements MemoryRule {
  readonly id = YEAR_RECAP_RULE;

  constructor(
    private recapRepository: Pick<RecapRepository, 'getDays' | 'getPicks'>,
    private getOwner: (ownerId: string) => Promise<RecapOwner>,
  ) {}

  async evaluate({ ownerId, target }: MemoryRuleContext): Promise<MemoryRuleCandidate[]> {
    const year = target.year - 1;
    const range = yearRange(year);
    const owner = await this.getOwner(ownerId);
    const days = await this.recapRepository.getDays(owner, range);
    const count = days.reduce((sum, day) => sum + day.count, 0);
    if (count < RECAP_MIN_COUNT) {
      return [];
    }

    const assetIds = this.choose(await this.recapRepository.getPicks(owner, range));
    if (assetIds.length === 0) {
      return [];
    }

    return [
      {
        ruleId: this.id,
        dedupeKey: `${this.id}:${year}`,
        score: 0,
        assetIds,
        memoryAt: DateTime.utc(year, 12, 31),
        context: { year, count },
        visibleForDays: VISIBLE_FOR_DAYS,
      },
    ];
  }

  private choose(candidates: Awaited<ReturnType<RecapRepository['getPicks']>>) {
    const months = Map.groupBy(candidates, ({ period }) => period)
      .values()
      .toArray();
    const picker = new PhotoPicker();
    const chosen: string[] = [];
    for (;;) {
      const round = months.flatMap((month) => picker.chooseNew(month)?.id ?? []);
      chosen.push(...round);
      if (round.length === 0 || chosen.length >= ASSET_CAP) {
        return chosen.slice(0, ASSET_CAP);
      }
    }
  }
}
