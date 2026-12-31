import { authManager } from '#lib/managers/auth-manager.svelte.ts';
import type {
  AssetApiGetTimeBucketRequest,
  TimelineManagerOptions,
  TimelineTemporalAnchor,
} from '#lib/managers/timeline-manager/types.ts';
import { getTimelineManagerTimeBuckets } from '#lib/utils/timeline-zoom-navigation.ts';
import { TimeBucketSize, getTimeBucket, type TimeBucketAssetResponseDto } from '@immich/sdk';
import { hashKey } from '@tanstack/svelte-query';
import { toTimeBucketRequest } from './request-options';

/**
Going to All, the timeline first asks which days there are and only then for the photos of the month it opens at.
The view the user comes from already knows its months, so those photos are asked for at once, and the timeline picks
the answer up when it gets there.
*/

/** About a screen: a month with fewer photos leaves room for the one after it. */
const SCREEN_PHOTOS = 60;
const MAX_MONTHS = 3;
/** An answer nobody picked up is not kept: photos may have changed since. */
const MAX_AGE_MS = 5000;

type Early = { at: number; response: Promise<TimeBucketAssetResponseDto | undefined> };
const early = new Map<string, Early>();

type Buckets = Parameters<typeof getTimelineManagerTimeBuckets>[0];

/** The months on the first screen of All when it opens at `anchor`, or at the top without one. */
export const getOpeningMonths = (source: Buckets, anchor?: TimelineTemporalAnchor) => {
  const buckets = getTimelineManagerTimeBuckets(source);
  const start = anchor
    ? buckets.findIndex(({ timeBucket }) => {
        const [year, month] = timeBucket.split('-').map(Number);
        return year === anchor.year && (anchor.month === undefined || month === anchor.month);
      })
    : 0;
  const months: string[] = [];
  let photos = 0;
  for (const { timeBucket, count } of start === -1 ? [] : buckets.slice(start, start + MAX_MONTHS)) {
    months.push(timeBucket);
    photos += count;
    if (photos >= SCREEN_PHOTOS) {
      break;
    }
  }
  return months;
};

export const requestEarly = (options: TimelineManagerOptions, months: string[]) => {
  early.clear();
  for (const month of months) {
    const params = { ...authManager.params, ...toTimeBucketRequest(options, month, TimeBucketSize.Month) };
    // A failure is left to the timeline's own request.
    const response = getTimeBucket(params).catch(() => undefined);
    early.set(hashKey([params]), { at: performance.now(), response });
  }
};

/** Once the timeline is open: what it did not need by then may be out of date when it does. */
export const dropEarly = () => early.clear();

/** The answer to exactly this request, once. */
export const takeEarly = async (params: AssetApiGetTimeBucketRequest) => {
  const key = hashKey([params]);
  const found = early.get(key);
  early.delete(key);
  return found && performance.now() - found.at < MAX_AGE_MS ? found.response : undefined;
};
