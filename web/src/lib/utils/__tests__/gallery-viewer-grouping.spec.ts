import { AssetTypeEnum, AssetVisibility, type AssetResponseDto } from '@immich/sdk';
import { buildGalleryViewerBuckets, getGalleryViewerAssetDate } from '../gallery-viewer-grouping';

function asset(id: string, localDateTime: string, overrides: Partial<AssetResponseDto> = {}): AssetResponseDto {
  return {
    id,
    ownerId: 'user-1',
    type: AssetTypeEnum.Image,
    originalFileName: `${id}.jpg`,
    visibility: AssetVisibility.Timeline,
    isFavorite: false,
    isTrashed: false,
    fileCreatedAt: localDateTime,
    localDateTime,
    thumbhash: `${id}-thumbhash`,
    width: 1600,
    height: 900,
    ...overrides,
  } as AssetResponseDto;
}

describe('gallery viewer grouping helpers', () => {
  it('reads localDateTime before fileCreatedAt for bucket dates', () => {
    const result = getGalleryViewerAssetDate(
      asset('asset-1', '2015-12-31T23:30:00.000Z', { fileCreatedAt: '2016-01-01T00:30:00.000Z' }),
    );

    expect(result).toEqual({ year: 2015, month: 12, day: 31 });
  });

  it('falls back to fileCreatedAt when localDateTime is missing', () => {
    const result = getGalleryViewerAssetDate(
      asset('asset-1', '2015-01-01T00:00:00.000Z', {
        localDateTime: undefined as unknown as string,
        fileCreatedAt: '2016-02-29T10:00:00.000Z',
      }),
    );

    expect(result).toEqual({ year: 2016, month: 2, day: 29 });
  });

  it('rejects malformed and out-of-range bucket dates', () => {
    expect(getGalleryViewerAssetDate(asset('malformed', 'not-a-date'))).toBeUndefined();
    expect(getGalleryViewerAssetDate(asset('bad-month', '2024-99-01T00:00:00.000Z'))).toBeUndefined();
    expect(getGalleryViewerAssetDate(asset('bad-day', '2024-02-30T00:00:00.000Z'))).toBeUndefined();
    expect(getGalleryViewerAssetDate(asset('prefixed-junk', '2024-02-29not-a-date'))).toBeUndefined();
    expect(getGalleryViewerAssetDate(asset('bad-timestamp', '2024-02-29Tbad'))).toBeUndefined();
  });

  it('builds years with their months, photos from first to last, and their most common places', () => {
    const city = (name: string) => ({ exifInfo: { city: name } }) as Partial<AssetResponseDto>;
    const buckets = buildGalleryViewerBuckets(
      [
        asset('2016-a', '2016-01-02T00:00:00.000Z'),
        asset('2015-c', '2015-08-03T09:00:00.000Z', city('Rome')),
        asset('2015-b', '2015-08-03T08:00:00.000Z', city('Rome')),
        asset('2015-a', '2015-01-01T00:00:00.000Z', { ...city('Berlin'), type: AssetTypeEnum.Video }),
      ],
      'year',
    );

    expect(buckets.map(({ viewId, count }) => [viewId, count])).toEqual([
      ['year:2016', 1],
      ['year:2015', 3],
    ]);
    expect(buckets[1]).toMatchObject({
      timeBucket: '2015-01-01T00:00:00.000Z',
      date: { year: 2015 },
      places: ['Rome', 'Berlin'],
    });
    expect(buckets[1].photos?.map(({ id }) => id)).toEqual(['2015-a', '2015-b', '2015-c']);
    expect(buckets[1].photos?.[0]).toEqual({
      id: '2015-a',
      date: '2015-01-01',
      ratio: 1600 / 900,
      thumbhash: '2015-a-thumbhash',
      isVideo: true,
    });
    expect(buckets[1].months?.map(({ month, count }) => [month, count])).toEqual([
      [1, 1],
      [8, 2],
    ]);
  });

  const july = asset('july', '2015-07-01T00:00:00.000Z');
  const august = asset('august', '2015-08-01T00:00:00.000Z');
  const next = asset('next', '2016-01-01T00:00:00.000Z');

  it.each([
    ['newest first', [next, august, july], ['month:2016-01', 'month:2015-08', 'month:2015-07']],
    ['oldest first', [july, august, next], ['month:2015-07', 'month:2015-08', 'month:2016-01']],
    // The pinned years would break on a year that comes back later in the list.
    ['by relevance', [july, next, august], ['month:2016-01', 'month:2015-08', 'month:2015-07']],
  ])('keeps the direction of a list sorted %s', (_, assets, expected) => {
    expect(buildGalleryViewerBuckets(assets, 'month').map(({ viewId }) => viewId)).toEqual(expected);
  });

  it('skips assets with invalid dates', () => {
    const buckets = buildGalleryViewerBuckets(
      [asset('valid', '2024-02-29T00:00:00.000Z'), asset('bad-month', '2024-99-01T00:00:00.000Z')],
      'month',
    );
    expect(buckets.map(({ viewId, count }) => [viewId, count])).toEqual([['month:2024-02', 1]]);
  });
});
