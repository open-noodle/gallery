import { Route } from '#lib/route.ts';
import { factory } from '#test/common/factories.ts';
import { expect, test } from '#test/medium/fixtures.ts';

test('similar photos open in the Photos timeline, with its filters', async ({ page, data, api, app }) => {
  data.userConfig.machineLearning.enabled = true;
  data.setPreferences(factory.preferences({ ratings: { enabled: true } }));
  const [source, other, ...rest] = Array.from({ length: 24 }, () => factory.asset());
  data.addAssets([source, other, ...rest]);
  api.on({
    searchSmartFacets: () => ({
      json: {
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
      },
    }),
  });

  await page.goto(Route.viewAsset({ id: source.id }));
  await app.viewer.waitForAsset(source);
  await page.getByRole('button', { name: 'more' }).click();
  await page.getByRole('menuitem', { name: 'view_similar_photos' }).click();

  await expect(page).toHaveURL(`/photos?similar=${source.id}`);
  await expect(page.getByTestId('search-chip')).toHaveText('search_mode_similar_to');
  await expect(page.locator(`[data-asset="${other.id}"]`).first()).toBeVisible();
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
