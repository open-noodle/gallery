import type { TimelineManager } from '#lib/managers/timeline-manager/timeline-manager.svelte.ts';
import type { TimelineAsset, TimelineBucketDate } from '#lib/managers/timeline-manager/types.ts';
import type { TimelineDateTime } from '#lib/utils/timeline-util.ts';

/** Keeps the day title above a photo in view. */
export const PHOTO_MARGIN = 72;

/** The bucket (day, month or year) closest in time to `date`. */
export const nearestBucketDate = (
  buckets: readonly { date: TimelineBucketDate }[],
  { year, month = 1, day = 1 }: TimelineBucketDate,
): TimelineBucketDate | undefined => {
  let nearest: TimelineBucketDate | undefined;
  let smallest = Infinity;
  for (const { date } of buckets) {
    // As precise as the bucket is: a year holds all of its months.
    const wanted = Date.UTC(year, date.month === undefined ? 0 : month - 1, date.day === undefined ? 1 : day);
    const distance = Math.abs(Date.UTC(date.year, (date.month ?? 1) - 1, date.day ?? 1) - wanted);
    if (distance >= smallest) {
      continue;
    }
    smallest = distance;
    nearest = date;
  }
  return nearest;
};

/** Among the photos of the months that are loaded: `assetId`, or the one closest to `date`. */
export const findNearestLoaded = (
  timelineManager: TimelineManager,
  date: TimelineDateTime,
  assetId?: string,
): TimelineAsset | undefined => {
  const bucket = nearestBucketDate(timelineManager.timelineBuckets, date);
  const month = timelineManager.months.find(
    ({ yearMonth }) => yearMonth.year === bucket?.year && yearMonth.month === bucket.month,
  );
  return (assetId && month?.findAssetById({ id: assetId })) || month?.findClosest(date);
};
