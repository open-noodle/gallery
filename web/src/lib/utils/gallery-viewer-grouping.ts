import type { OverviewGrouping } from '#lib/gallery/timeline/overview/overview-layout.ts';
import type { OverviewPeriod } from '#lib/gallery/timeline/overview/overview-period.ts';
import type { OverviewPhoto } from '#lib/gallery/timeline/overview/overview-picks.ts';
import { AssetTypeEnum, type AssetResponseDto } from '@immich/sdk';
import { countBy, groupBy, orderBy, sortBy } from 'lodash-es';

export type GalleryViewerBucket = OverviewPeriod & { grouping: OverviewGrouping };

export type GalleryViewerAssetDate = {
  year: number;
  month: number;
  day: number;
};

const galleryViewerDatePattern = /^(\d{4})-(\d{2})-(\d{2})(?:$|T\d{2}:\d{2}:\d{2}(?:\.\d+)?(?:Z|[+-]\d{2}:\d{2})?)$/;

export function getGalleryViewerAssetDate(asset: AssetResponseDto): GalleryViewerAssetDate | undefined {
  const value = asset.localDateTime || asset.fileCreatedAt;
  const match = value?.match(galleryViewerDatePattern);
  if (!match) {
    return;
  }

  const [, yearValue, monthValue, dayValue] = match;
  const [year, month, day] = [yearValue, monthValue, dayValue].map(Number);

  if (!year || !month || !day) {
    return;
  }

  const date = new Date(Date.UTC(year, month - 1, day));
  if (date.getUTCFullYear() !== year || date.getUTCMonth() !== month - 1 || date.getUTCDate() !== day) {
    return;
  }

  return { year, month, day };
}

const toOverviewPhoto = (asset: AssetResponseDto, { year, month, day }: GalleryViewerAssetDate): OverviewPhoto => ({
  id: asset.id,
  date: [String(year).padStart(4, '0'), String(month).padStart(2, '0'), String(day).padStart(2, '0')].join('-'),
  ratio: asset.width && asset.height ? asset.width / asset.height : 1,
  thumbhash: asset.thumbhash,
  isVideo: asset.type === AssetTypeEnum.Video,
});

const mostCommon = (names: string[], wanted: number) =>
  orderBy(Object.entries(countBy(names)), [([, count]) => count, ([name]) => name], ['desc', 'asc'])
    .slice(0, wanted)
    .map(([name]) => name);

/**
The years or months of an already loaded list. In the direction of the list where it is sorted by date, newest first
where it is not: search results come by relevance.
*/
export function buildGalleryViewerBuckets(
  assets: AssetResponseDto[],
  grouping: OverviewGrouping,
): GalleryViewerBucket[] {
  const dated: { asset: AssetResponseDto; date: GalleryViewerAssetDate; at: string }[] = [];
  for (const asset of assets) {
    const date = getGalleryViewerAssetDate(asset);
    if (date) {
      dated.push({ asset, date, at: asset.localDateTime || asset.fileCreatedAt });
    }
  }
  const ascending = dated.every(({ at }, index) => index === 0 || dated[index - 1].at <= at);
  const sorted = ascending ? dated : sortBy(dated, 'at');

  const byPeriod = Object.values(
    groupBy(sorted, ({ date: { year, month } }) =>
      grouping === 'year' ? `y${year}` : `${year}-${String(month).padStart(2, '0')}`,
    ),
  );
  const buckets = byPeriod.map((entries) => {
    const { year, month } = entries[0].date;
    const key = grouping === 'year' ? String(year) : `${year}-${String(month).padStart(2, '0')}`;
    const photos = entries.map(({ asset, date }) => toOverviewPhoto(asset, date));
    return {
      viewId: `${grouping}:${key}`,
      timeBucket: `${key}${grouping === 'year' ? '-01' : ''}-01T00:00:00.000Z`,
      grouping,
      date: grouping === 'year' ? { year } : { year, month },
      count: entries.length,
      photos,
      places: mostCommon(
        entries.flatMap(({ asset }) => asset.exifInfo?.city ?? []),
        2,
      ),
      ...(grouping === 'year' && {
        months: Object.values(groupBy(photos, ({ date }) => date.slice(0, 7))).map((photos) => ({
          month: Number(photos[0].date.slice(5, 7)),
          count: photos.length,
          photos,
        })),
      }),
    };
  });
  return ascending ? buckets : buckets.reverse();
}
