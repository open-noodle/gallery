import { Route } from '#lib/route.ts';
import { factory } from '#test/common/factories.ts';
import { expect, test } from '#test/medium/fixtures.ts';
import { AssetTypeEnum } from '@immich/sdk';

test.describe('similar photos', () => {
  test.beforeEach(({ api, data }) => {
    data.userConfig.machineLearning.enabled = true;
    api.on({
      getSearchOptions: () => ({
        json: {
          countries: [{ country: 'Japan', count: 2, cities: [] }],
          mediaTypes: [
            { type: AssetTypeEnum.Image, count: 2 },
            { type: AssetTypeEnum.Video, count: 1 },
          ],
          total: 3,
          timeBuckets: [{ timeBucket: '2025-06-01', count: 3 }],
        },
      }),
    });
  });

  test('filters survive opening the source photo, going back and reloading', async ({ page, data, app }) => {
    const [source, other] = [factory.asset(), factory.asset()];
    data.addAssets([source, other]);
    const filters = () => new URL(page.url()).searchParams.get('type');

    await page.goto(Route.search({ queryAssetId: source.id }));
    await page.getByTestId('filter-toggle-btn').click();
    await page.getByTestId('media-type-image').click();
    await expect.poll(filters).toBe('image');

    // The button and the grouping control sit in the same toolbar, as on every page with this panel.
    await page.getByTestId('collapse-panel-btn').click();
    const toolbar = page.getByTestId('filter-toolbar-root');
    await expect(toolbar.getByTestId('filter-toggle-btn')).toBeVisible();
    await expect(toolbar.getByTestId('timeline-desktop-grouping-control')).toBeVisible();

    await page.getByRole('button', { name: 'similar_photos_open_source' }).click();
    await app.viewer.waitForAsset(source);
    expect(filters()).toBe('image');

    await page.reload();
    await app.viewer.waitForAsset(source);

    await app.viewer.backButton.click();
    await expect(page).toHaveURL(/\/search\?/);
    await expect(page.getByTestId('pinned-chip')).toBeVisible();
    expect(filters()).toBe('image');

    await page.reload();
    await expect(page.getByTestId('active-chip')).toHaveText('photos_only');
    expect(filters()).toBe('image');
  });

  test('the source photo opens when the filters match nothing', async ({ page, data, api, app }) => {
    const source = factory.asset();
    const other = factory.asset();
    data.addAssets([source, other]);
    api.on({
      searchSmart: ({ body }) =>
        body.rating
          ? {
              json: {
                albums: { total: 0, count: 0, items: [], facets: [] },
                assets: { total: 0, count: 0, items: [], facets: [], nextPage: null, nextCursor: null },
              },
            }
          : { json: data.searchAssets(body) },
    });

    await page.goto(`${Route.search({ queryAssetId: source.id })}&rating=5`);
    const clear = page.getByRole('button', { name: 'timeline_empty_clear_filters' });
    await expect(page.getByTestId('empty-state-message')).toContainText('space_album_no_photos_match_filters');
    await expect(clear).toBeVisible();
    await page.getByRole('button', { name: 'similar_photos_open_source' }).click();
    await app.viewer.waitForAsset(source);
    await app.viewer.backButton.click();
    await expect(clear).toBeVisible();

    await clear.click();
    await expect(page.getByTestId('empty-state-message')).toBeHidden();
    await expect(page.locator(`[data-thumbnail-focus-container][data-asset="${other.id}"]`)).toBeVisible();
  });

  test('the chosen filters stay on one line beside the open panel', async ({ page, data }) => {
    const [source, other] = [factory.asset(), factory.asset()];
    data.addAssets([source, other]);
    await page.setViewportSize({ width: 1400, height: 700 });
    await page.goto(`${Route.search({ queryAssetId: source.id })}&type=image&country=Japan&rating=4&aspect=landscape`);

    const chips = page.getByTestId('active-filters-chips');
    await page.getByTestId('filter-toggle-btn').click();
    await expect(page.getByTestId('discovery-panel')).toBeVisible();
    await expect(page.getByTestId('active-chip')).toHaveCount(4);
    const bar = (await page.getByTestId('active-filters-bar').boundingBox())!;
    expect(bar.height).toBeLessThan(40);

    // The chips scroll; Clear all does not move and stays in view.
    const clear = page.getByTestId('clear-all-btn');
    const place = (await clear.boundingBox())!;
    expect(place.x + place.width).toBeLessThanOrEqual(1400);
    await chips.hover();
    await page.mouse.wheel(0, 60);
    await expect.poll(() => chips.evaluate((element) => element.scrollLeft)).toBeGreaterThan(0);
    expect(await clear.boundingBox()).toEqual(place);
  });
});
