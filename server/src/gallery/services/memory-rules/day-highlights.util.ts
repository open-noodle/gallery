import type {
  MemoryRuleAssetRepository,
  OnThisDayAsset,
} from 'src/gallery/repositories/memory-rule-asset.repository.js';
import { getMemoryTypeFloor } from 'src/gallery/services/memory-rules/memory-type.metadata.js';
import { BURST_WINDOW_MS } from 'src/gallery/services/memory-rules/trip.util.js';
import type { YearMonthDay } from 'src/repositories/asset.repository.js';

/** Most photos on a "N years ago" card. */
export const DAY_HIGHLIGHTS_CAP = 20;

const byTime = (left: OnThisDayAsset, right: OnThisDayAsset) =>
  left.localDateTime.getTime() - right.localDateTime.getTime();

/**
Best first. A photo of a hidden person goes last, because the card does not show it. Whatever has no sharpness (a
video, a photo not analysed yet) counts as the middle one of `group`, so it is neither preferred nor pushed out.
*/
const byQuality = (group: OnThisDayAsset[]) => {
  const known = group.flatMap(({ sharpness }) => sharpness ?? []).toSorted((left, right) => left - right);
  const middle = known[Math.floor(known.length / 2)] ?? 0;
  return (left: OnThisDayAsset, right: OnThisDayAsset) =>
    Number(left.hasHiddenPerson) - Number(right.hasHiddenPerson) ||
    Number(right.isFavorite) - Number(left.isFavorite) ||
    Number(right.hasNamedPerson) - Number(left.hasNamedPerson) ||
    (right.sharpness ?? middle) - (left.sharpness ?? middle) ||
    byTime(left, right);
};

/**
The best photo of each moment, a stretch of at most two minutes. It is measured from its first photo, so an hour of
steady shooting is not one moment. A pose that runs over the two minutes would then be there twice, so of two picks
that are still that close the better one stays.
*/
const bestOfEachMoment = (sorted: OnThisDayAsset[]): OnThisDayAsset[] => {
  const isClose = (left: OnThisDayAsset, right: OnThisDayAsset) =>
    right.localDateTime.getTime() - left.localDateTime.getTime() <= BURST_WINDOW_MS;

  const moments: OnThisDayAsset[][] = [];
  for (const asset of sorted) {
    const moment = moments.at(-1);
    if (moment && isClose(moment[0]!, asset)) {
      moment.push(asset);
    } else {
      moments.push([asset]);
    }
  }

  const best: OnThisDayAsset[] = [];
  for (const moment of moments) {
    const pick = moment.toSorted(byQuality(moment))[0]!;
    const previous = best.at(-1);
    if (previous && isClose(previous, pick)) {
      best[best.length - 1] = [previous, pick].toSorted(byQuality(sorted))[0]!;
    } else {
      best.push(pick);
    }
  }
  return best;
};

/** Cut `sorted` into `count` stretches of the day and take the best of each. */
const bestAcrossDay = (
  sorted: OnThisDayAsset[],
  count: number,
  compare: (left: OnThisDayAsset, right: OnThisDayAsset) => number,
): OnThisDayAsset[] => {
  if (sorted.length <= count) {
    return sorted;
  }
  return Array.from({ length: count }, (_, index) => {
    const from = Math.floor((index * sorted.length) / count);
    const to = Math.floor(((index + 1) * sorted.length) / count);
    return sorted.slice(from, to).toSorted(compare)[0]!;
  });
};

/**
The photos of one past day worth a card, in time order: the best of each moment, favorites first, the rest spread over
the day. Screenshots are left out unless they are a favorite.
*/
export const pickDayHighlights = (assets: OnThisDayAsset[]): string[] => {
  const day = assets.toSorted(byTime);
  const compare = byQuality(day);
  const photos = day.filter(({ isScreenshot, isFavorite }) => !isScreenshot || isFavorite);

  const moments = bestOfEachMoment(photos);
  const chosen = new Set<OnThisDayAsset>();
  const firstToLast = [({ isFavorite, hasHiddenPerson }: OnThisDayAsset) => isFavorite && !hasHiddenPerson, () => true];
  for (const isNext of firstToLast) {
    const next = moments.filter((asset) => !chosen.has(asset) && isNext(asset));
    for (const asset of bestAcrossDay(next, DAY_HIGHLIGHTS_CAP - chosen.size, compare)) {
      chosen.add(asset);
    }
  }

  // The overlap pass deletes a card with fewer photos than the floor, so a small day gets similar shots back, and only
  // then its screenshots.
  for (const asset of [...photos.toSorted(compare), ...day]) {
    if (chosen.size >= getMemoryTypeFloor('on_this_day')) {
      break;
    }
    chosen.add(asset);
  }

  return [...chosen].toSorted(byTime).map(({ id }) => id);
};

/** Gallery hook in upstream's on-this-day generation: swaps each year's arbitrary photos for the day's best. */
export const withDayHighlights = (
  repository: Pick<MemoryRuleAssetRepository, 'getOnThisDayAssets'>,
  ownerId: string,
  { month, day }: YearMonthDay,
  years: { year: number }[],
): Promise<{ year: number; assets: { id: string }[] }[]> =>
  Promise.all(
    years.map(async ({ year }) => {
      const assets = await repository.getOnThisDayAssets(ownerId, { year, month, day });
      return { year, assets: pickDayHighlights(assets).map((id) => ({ id })) };
    }),
  );
