import type { TimelineGrouping, TimelineTemporalAnchor } from '#lib/managers/timeline-manager/types.ts';

export type ActivatableTimelineBucket = {
  grouping: TimelineGrouping;
  date: {
    year: number;
    month?: number;
    day?: number;
  };
  /** A photo of the bucket: zooms to the photo rather than to the start of the bucket. */
  assetId?: string;
};

export type TimelineZoomActivationResult = {
  grouping: TimelineGrouping;
  anchor: TimelineTemporalAnchor;
};

type TemporalBucketSource = {
  timelineBuckets?: Array<{
    timeBucket: string;
    count: number;
    months?: readonly { month: number; count: number }[];
  }>;
  months?: Array<{ yearMonth: { year: number; month: number }; assetsCount: number }>;
};

export function getTimelineBucketZoomTarget(
  bucket: ActivatableTimelineBucket,
): TimelineZoomActivationResult | undefined {
  if (bucket.grouping === 'year') {
    const { year, month } = bucket.date;
    return {
      grouping: 'month',
      anchor: month === undefined ? { year } : { year, month, mark: true },
    };
  }

  if (bucket.grouping === 'month') {
    if (bucket.date.month === undefined) {
      return;
    }

    return {
      grouping: 'day',
      anchor: {
        year: bucket.date.year,
        month: bucket.date.month,
        ...(bucket.assetId && { assetId: bucket.assetId }),
      },
    };
  }
}

export function getTimelineManagerTimeBuckets(source: TemporalBucketSource | undefined) {
  if (!source) {
    return [];
  }

  if (source.timelineBuckets && source.timelineBuckets.length > 0) {
    // A year stands for its months: a date picker fed whole years would count them all as January.
    return source.timelineBuckets.flatMap(({ timeBucket, count, months }) =>
      months
        ? months.map(({ month, count }) => ({
            timeBucket: `${timeBucket.slice(0, 5)}${String(month).padStart(2, '0')}-01`,
            count,
          }))
        : { timeBucket, count },
    );
  }

  return (
    source.months?.map((month) => ({
      timeBucket: `${String(month.yearMonth.year).padStart(4, '0')}-${String(month.yearMonth.month).padStart(2, '0')}-01`,
      count: month.assetsCount,
    })) ?? []
  );
}
