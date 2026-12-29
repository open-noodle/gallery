import { Route } from '#lib/route.ts';
import { factory } from '#test/common/factories.ts';
import { expect, test } from '#test/medium/fixtures.ts';
import { restoreViewport } from '#test/medium/gallery/viewport.ts';

// Other specs change the window, and the factory's own sizes depend on the photos made before: what is on screen must
// not depend on either.
test.beforeEach(({ page }) => page.setViewportSize({ width: 1280, height: 720 }));
test.afterEach(restoreViewport);
const photo = () => factory.asset({ width: 3000, height: 2000 });

const facets = {
  cameraMakes: [],
  cities: [],
  countries: [],
  hasAssetsInAlbum: false,
  hasAssetsNotInAlbum: false,
  hasFavorites: false,
  hasUnnamedPeople: false,
  mediaTypes: ['IMAGE'],
  people: [],
  ratings: [4],
  tags: [],
  timeBuckets: [],
  total: 2,
};

test('similar photos open in the Photos timeline, with its filters', async ({ page, data, api, app }) => {
  data.userConfig.machineLearning.enabled = true;
  data.setPreferences(factory.preferences({ ratings: { enabled: true } }));
  const [source, other, ...rest] = Array.from({ length: 6 }, photo);
  data.addAssets([source, other, ...rest]);
  api.on({ searchSmartFacets: () => ({ json: facets }) });

  await page.goto(Route.viewAsset({ id: source.id }));
  await app.viewer.waitForAsset(source);
  await page.getByRole('button', { name: 'more' }).click();
  await page.getByRole('menuitem', { name: 'view_similar_photos' }).click();

  await expect(page).toHaveURL(`/photos?similar=${source.id}`);
  await expect(page.getByTestId('search-chip')).toHaveText('search_mode_similar_to');
  await expect(page.locator(`[data-asset="${other.id}"]`).first()).toBeVisible();
  await expect(page.getByTestId('result-count')).toHaveCount(1);
  expect(api.searchSmart).toHaveBeenCalledWith({ body: expect.objectContaining({ queryAssetId: source.id }) });

  await page.getByTestId('filter-toggle-btn').click();
  const narrowed = page.waitForRequest(
    (request) => request.url().endsWith('/search/smart') && request.postDataJSON().rating === 4,
  );
  await page.getByTestId('rating-star-4').click();
  const request = await narrowed;
  expect(request.postDataJSON()).toMatchObject({ queryAssetId: source.id, rating: 4 });
  await expect(page.getByTestId('active-chip')).toBeVisible();

  await page.getByTestId('search-chip-close').click();
  await expect(page).toHaveURL('/photos?rating=4');
  await expect(page.getByTestId('search-chip')).toBeHidden();
});

test('similar photos of a search result replace the results and close the photo', async ({ page, data, api, app }) => {
  api.on({ searchSmartFacets: () => ({ json: facets }) });
  data.userConfig.machineLearning.enabled = true;
  const [first, second, ...rest] = Array.from({ length: 6 }, photo);
  data.addAssets([first, second, ...rest]);
  const viewer = page.locator('#immich-asset-viewer');
  const openSimilarOf = async (asset: typeof first) => {
    await page.getByTestId(`gallery-viewer-asset-anchor-${asset.id}`).click();
    await app.viewer.waitForAsset(asset);
    await page.getByRole('button', { name: 'more' }).click();
    await page.getByRole('menuitem', { name: 'view_similar_photos' }).click();
    await expect(page).toHaveURL(`/photos?similar=${asset.id}`);
    await expect(viewer).toBeHidden();
    await expect(page.getByTestId('search-chip')).toHaveText('search_mode_similar_to');
    expect(api.searchSmart).toHaveBeenCalledWith({ body: expect.objectContaining({ queryAssetId: asset.id }) });
  };

  await page.goto('/photos?q=beach');
  await openSimilarOf(first);
  await openSimilarOf(second);
  // The photo the results are already about: same address, but the photo still closes.
  await openSimilarOf(second);
});

test('a saved link to the former similar photos page opens them in Photos', async ({ page, data, api }) => {
  api.on({ searchSmartFacets: () => ({ json: facets }) });
  data.userConfig.machineLearning.enabled = true;
  const [source, ...rest] = Array.from({ length: 4 }, photo);
  data.addAssets([source, ...rest]);

  await page.goto(`/search?query=${encodeURIComponent(JSON.stringify({ queryAssetId: source.id }))}`);

  await expect(page).toHaveURL(`/photos?similar=${source.id}`);
  await expect(page.getByTestId('search-chip')).toHaveText('search_mode_similar_to');
});

test('the photos in search results change size as in Photos', async ({ page, data, api }) => {
  api.on({ searchSmartFacets: () => ({ json: facets }) });
  data.userConfig.machineLearning.enabled = true;
  data.addAssets(Array.from({ length: 90 }, photo));
  await page.goto('/photos?q=beach');

  const scroller = page.getByTestId('search-results-scroller');
  const first = page.locator('[data-testid^="gallery-viewer-asset-anchor-"]').first();
  const heightOf = async () => (await first.boundingBox())!.height;
  await expect(first).toBeVisible();
  const usual = await heightOf();

  await page.getByTestId('overview-size-larger').click();
  await expect.poll(heightOf).toBeGreaterThan(usual * 1.1);
  await page.getByTestId('overview-size-smaller').click();
  await expect.poll(heightOf).toBeCloseTo(usual, 0);

  // Pinched further down, the photo under the fingers stays there.
  await scroller.evaluate((element) => element.scrollTo({ top: 900 }));
  const box = (await scroller.boundingBox())!;
  const at = { x: box.x + box.width / 2, y: box.y + box.height / 2 };
  const pinched = async () =>
    page.evaluate(({ x, y }) => {
      const anchor = document
        .elementFromPoint(x, y)
        ?.closest<HTMLElement>('[data-testid^="gallery-viewer-asset-anchor-"]');
      return anchor?.dataset.testid;
    }, at);
  await expect.poll(pinched).toBeTruthy();
  const kept = page.getByTestId((await pinched())!);
  const before = (await kept.boundingBox())!;
  await page.mouse.move(at.x, at.y);
  await page.keyboard.down('Control');
  await page.mouse.wheel(0, 40);
  await page.keyboard.up('Control');
  await expect
    .poll(async () => {
      const box = await kept.boundingBox();
      return box?.height;
    })
    .toBeLessThan(before.height * 0.9);
  const after = (await kept.boundingBox())!;
  expect(Math.abs(after.y + after.height / 2 - before.y - before.height / 2)).toBeLessThan(3);
});
