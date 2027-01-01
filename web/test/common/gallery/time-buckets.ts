import type { MockData } from '#test/common/data.ts';
import type { Handlers } from '#test/common/types.ts';
import { AssetTypeEnum, TimeBucketSize, type TimeBucketAssetResponseDto } from '@immich/sdk';
import { sortBy } from 'lodash-es';

// Gallery's timeline groups by year, month or day (`bucketSize`); upstream's mock always groups by month. Month
// requests go straight to upstream's implementation; year and day buckets are built from its monthly answers.

const datePart = (iso: string) => iso.slice(0, 10);

const bucketKey = (iso: string, size: TimeBucketSize) => {
  const date = datePart(iso);
  if (size === TimeBucketSize.Year) {
    return `${date.slice(0, 4)}-01-01`;
  }
  if (size === TimeBucketSize.Month) {
    return `${date.slice(0, 7)}-01`;
  }
  return date;
};

const pick = (bucket: TimeBucketAssetResponseDto, keep: (index: number) => boolean): TimeBucketAssetResponseDto =>
  Object.fromEntries(
    Object.entries(bucket).map(([key, values]) => [
      key,
      Array.isArray(values) ? values.filter((_, index) => keep(index)) : values,
    ]),
  ) as TimeBucketAssetResponseDto;

const concat = (buckets: TimeBucketAssetResponseDto[]): TimeBucketAssetResponseDto => {
  const [first, ...rest] = buckets;
  const merged = structuredClone(first);
  for (const bucket of rest) {
    for (const [key, values] of Object.entries(bucket)) {
      if (Array.isArray(values)) {
        (merged as Record<string, unknown[]>)[key].push(...values);
      }
    }
  }
  return merged;
};

export const galleryTimeBucketHandlers = (data: MockData): Handlers => ({
  getTimeBuckets: ({ params = {} }) => {
    const size = params.bucketSize ?? TimeBucketSize.Month;
    if (size === TimeBucketSize.Month) {
      return { json: data.timeBuckets(params) };
    }
    const counts = new Map<string, number>();
    for (const asset of data.timelineAssets(params)) {
      const key = bucketKey(asset.fileCreatedAt, size);
      counts.set(key, (counts.get(key) ?? 0) + 1);
    }
    // A plain date, as the server sends it.
    return { json: Array.from(counts, ([timeBucket, count]) => ({ timeBucket, count })) };
  },

  getTimeBucket: ({ params }) => {
    const size = params.bucketSize ?? TimeBucketSize.Month;
    if (size === TimeBucketSize.Month) {
      return { json: data.timeBucket(params.timeBucket, params) };
    }
    const key = bucketKey(params.timeBucket, size);
    const months = [
      ...new Set(
        data
          .timelineAssets(params)
          .filter((asset) => bucketKey(asset.fileCreatedAt, size) === key)
          .map((asset) => bucketKey(asset.fileCreatedAt, TimeBucketSize.Month)),
      ),
    ];
    if (months.length === 0) {
      return { json: data.timeBucket(params.timeBucket, params) };
    }
    const bucket = concat(months.map((month) => data.timeBucket(`${month}T00:00:00.000Z`, params)));
    return { json: pick(bucket, (index) => bucketKey(bucket.fileCreatedAt[index], size) === key) };
  },

  // Every asset of each requested bucket, oldest first.
  getTimeBucketHighlights: ({ params }) => {
    const size = params?.bucketSize ?? TimeBucketSize.Month;
    const assets = sortBy(data.timelineAssets(params), 'fileCreatedAt');
    return {
      json: (params?.timeBuckets ?? []).map((timeBucket) => ({
        timeBucket,
        places: [],
        assets: assets
          .filter((asset) => bucketKey(asset.fileCreatedAt, size) === bucketKey(timeBucket, size))
          .map((asset) => ({
            id: asset.id,
            date: datePart(asset.fileCreatedAt),
            ratio: asset.width && asset.height ? asset.width / asset.height : 1,
            thumbhash: asset.thumbhash,
            isVideo: asset.type === AssetTypeEnum.Video,
          })),
      })),
    };
  },
});
