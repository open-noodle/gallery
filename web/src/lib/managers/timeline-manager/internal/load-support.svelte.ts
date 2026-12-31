import { getTimelineAlbumQueryOptions, mergeTimeBucketAssets } from '#lib/gallery/timeline/album-picker-support.ts';
import { takeEarly } from '#lib/gallery/timeline/early-months.ts';
import { toTimeBucketRequest } from '#lib/gallery/timeline/request-options.ts';
import { authManager } from '#lib/managers/auth-manager.svelte.ts';
import { queryClient } from '#lib/queries/client.ts';
import { getTimeBucketQuery } from '#lib/queries/timeline.query.ts';
import { toISOYearMonthUTC } from '#lib/utils/timeline-util.ts';
import { TimeBucketSize } from '@immich/sdk';
import { TimelineManager } from '../timeline-manager.svelte';
import type { TimelineMonth } from '../timeline-month.svelte';
import type { TimelineManagerOptions } from '../types';

export async function loadFromTimeBuckets(
  timelineManager: TimelineManager,
  timelineMonth: TimelineMonth,
  options: TimelineManagerOptions,
  signal: AbortSignal,
): Promise<void> {
  if (timelineMonth.getFirstAsset()) {
    return;
  }

  const timeBucket = toISOYearMonthUTC(timelineMonth.yearMonth);
  const albumQueryOptions = getTimelineAlbumQueryOptions(options, TimeBucketSize.Month);
  const bucketResponse = await queryTimeBucket(
    { ...authManager.params, ...toTimeBucketRequest(options, timeBucket, TimeBucketSize.Month) },
    signal,
  );

  if (!bucketResponse || signal.aborted) {
    return;
  }

  let mergedBucketResponse = bucketResponse;
  let isMergedBucket = false;

  if (albumQueryOptions) {
    const albumAssets = await queryTimeBucket(
      {
        ...authManager.params,
        ...albumQueryOptions,
        timeBucket,
      },
      signal,
    );
    if (!albumAssets || signal.aborted) {
      return;
    }
    for (const id of albumAssets.id) {
      timelineManager.albumAssets.add(id);
    }
    if (albumAssets.id.length > 0) {
      mergedBucketResponse = mergeTimeBucketAssets(bucketResponse, albumAssets);
      isMergedBucket = mergedBucketResponse.id.length !== bucketResponse.id.length;
    }
  }

  if (options.timelineSpaceId) {
    const spaceAssets = await queryTimeBucket(
      {
        ...authManager.params,
        ...toTimeBucketRequest(
          {
            ...options,
            spaceId: options.timelineSpaceId,
          },
          timeBucket,
          TimeBucketSize.Month,
        ),
      },
      signal,
    );
    if (!spaceAssets) {
      return;
    }
    for (const id of spaceAssets.id) {
      timelineManager.albumAssets.add(id);
    }
  }

  const unprocessedAssets = timelineMonth.addAssets(mergedBucketResponse, !isMergedBucket);
  if (unprocessedAssets.length > 0) {
    console.error(
      `Warning: getTimeBucket API returning assets not in requested month: ${timelineMonth.yearMonth.month}, ${JSON.stringify(
        unprocessedAssets.map((unprocessed) => ({
          id: unprocessed.id,
          localDateTime: unprocessed.localDateTime,
        })),
      )}`,
    );
  }
}

async function queryTimeBucket(params: Parameters<typeof getTimeBucketQuery>[0], signal: AbortSignal) {
  const query = getTimeBucketQuery(params);
  const cancel = () => void queryClient.cancelQueries({ queryKey: query.queryKey, exact: true });
  signal.addEventListener('abort', cancel);
  try {
    return (await takeEarly(params)) ?? (await queryClient.query(query));
  } finally {
    signal.removeEventListener('abort', cancel);
  }
}
