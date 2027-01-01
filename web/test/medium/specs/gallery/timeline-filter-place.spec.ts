import { Route } from '#lib/route.ts';
import { MockData } from '#test/common/data.ts';
import { factory } from '#test/common/factories.ts';
import { galleryTimeBucketHandlers } from '#test/common/gallery/time-buckets.ts';
import { expect, test } from '#test/medium/fixtures.ts';
import { AssetTypeEnum, type AssetResponseDto } from '@immich/sdk';
import type { Page } from '@playwright/test';

/** Six photos a day in five months, and in every month but October a video on five days. */
const library = () => {
  const assets: AssetResponseDto[] = [];
  for (const month of ['2026-12', '2026-11', '2026-10', '2026-09', '2026-08']) {
    for (let day = 1; day <= 25; day++) {
      const date = `${month}-${String(day).padStart(2, '0')}`;
      for (let hour = 10; hour < 16; hour++) {
        assets.push(factory.asset({ fileCreatedAt: `${date}T${hour}:00:00.000Z`, width: 800, height: 600 }));
      }
      if (month !== '2026-10' && day <= 5) {
        for (let minute = 10; minute < 16; minute++) {
          const fileCreatedAt = `${date}T20:${minute}:00.000Z`;
          assets.push(factory.asset({ fileCreatedAt, type: AssetTypeEnum.Video, width: 800, height: 600 }));
        }
      }
    }
  }
  return assets;
};

const offsetOf = (page: Page, { id }: { id: string }) =>
  page.evaluate((id) => {
    const grid = document.querySelector('#asset-grid')?.getBoundingClientRect();
    const photo = document.querySelector(`#asset-grid [data-asset="${CSS.escape(id)}"]`)?.getBoundingClientRect();
    return grid && photo && photo.bottom > grid.top && photo.top < grid.bottom
      ? Math.round(photo.top - grid.top)
      : undefined;
  }, id);

test.describe('the place in the timeline when the filters change', () => {
  let assets: AssetResponseDto[];
  const at = (date: string) => assets.find(({ fileCreatedAt }) => fileCreatedAt.startsWith(date))!;

  test.beforeEach(({ data, api }) => {
    assets = library();
    data.addAssets(assets);
    // The mock server knows no media type: it answers from a library of the photos or the videos alone.
    const answerFor = (type?: AssetTypeEnum) =>
      galleryTimeBucketHandlers(type ? new MockData().addAssets(assets.filter((asset) => asset.type === type)) : data);
    api.on({
      getTimeBuckets: (call) => answerFor(call.params?.$type).getTimeBuckets!(call),
      getTimeBucket: (call) => answerFor(call.params.$type).getTimeBucket!(call),
      getFilterSuggestions: () => ({
        json: {
          cameraMakes: [],
          countries: [],
          hasAssetsInAlbum: false,
          hasAssetsNotInAlbum: false,
          hasFavorites: false,
          hasUnnamedPeople: false,
          mediaTypes: ['IMAGE', 'VIDEO'],
          people: [],
          ratings: [],
          tags: [],
        },
      }),
    });
  });

  test('goes to the nearest match, names it in the address and comes back', async ({ page }) => {
    const photo = at('2026-10-23T12');
    const video = at('2026-11-01T20:10');
    await page.goto(Route.photos({ at: photo.id }));
    await expect.poll(() => offsetOf(page, photo)).toBeDefined();
    await page.getByTestId('filter-toggle-btn').click();
    await expect(page.getByTestId('media-type-video')).toBeVisible();
    // The panel slides in and narrows the timeline: wait until the photo stands still.
    let before: number | undefined;
    await expect
      .poll(
        async () => {
          const previous = before;
          before = await offsetOf(page, photo);
          return before !== undefined && before === previous;
        },
        { intervals: [300] },
      )
      .toBe(true);

    await page.getByTestId('media-type-video').click();
    await expect(page).toHaveURL(new RegExp(`type=video&at=${video.id}`));
    await expect.poll(() => offsetOf(page, video)).toBeDefined();

    await page.getByTestId('media-type-all').click();
    await expect.poll(() => offsetOf(page, photo)).toBe(before);
    await expect(page).toHaveURL(new RegExp(String.raw`/photos\?at=${photo.id}$`));

    await page.getByTestId('media-type-video').click();
    await expect.poll(() => offsetOf(page, video)).toBeDefined();
    await page.reload();
    await expect.poll(() => offsetOf(page, video)).toBeDefined();
  });

  test('comes back from a filter that matches nothing', async ({ page, data, api }) => {
    const answerFor = (type?: AssetTypeEnum) => galleryTimeBucketHandlers(type ? new MockData() : data);
    api.on({
      getTimeBuckets: (call) => answerFor(call.params?.$type).getTimeBuckets!(call),
      getTimeBucket: (call) => answerFor(call.params.$type).getTimeBucket!(call),
    });
    const photo = at('2026-10-23T12');
    await page.goto(Route.photos({ at: photo.id }));
    await expect.poll(() => offsetOf(page, photo)).toBeDefined();
    await page.getByTestId('filter-toggle-btn').click();
    await page.getByTestId('media-type-video').click();
    await page.getByTestId('empty-state-clear').click();

    await expect.poll(() => offsetOf(page, photo)).toBeDefined();
  });

  test('stays at the top when it is there', async ({ page }) => {
    await page.goto(Route.photos());
    await expect.poll(() => offsetOf(page, at('2026-12-25T15'))).toBeDefined();
    await page.getByTestId('filter-toggle-btn').click();

    await page.getByTestId('media-type-video').click();

    await expect.poll(() => offsetOf(page, at('2026-12-05T20:15'))).toBeDefined();
    expect(await page.locator('#asset-grid').evaluate((grid) => grid.scrollTop)).toBe(0);
    await expect(page).toHaveURL(/type=video$/);
  });
});
